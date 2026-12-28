package com.westplay.tablet;

import android.content.*;
import android.content.pm.*;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.provider.OpenableColumns;
import java.io.*;
import java.util.Arrays;

public final class UpdateProvider extends ContentProvider {
    static final Uri URI=Uri.parse("content://com.westplay.tablet.update/CarPlayOS.apk");
    static final String TYPE="application/vnd.android.package-archive";
    static File apk(Context c){return new File(c.getFilesDir(),"CarPlayOS.apk");}
    static String receive(Context c,byte[] bytes,int n) throws IOException, PackageManager.NameNotFoundException {
        if(n==0) throw new IOException("PC klasöründe APK bulunamadı.");
        File temp=new File(c.getFilesDir(),"candidate.apk");
        try {
            try(FileOutputStream out=new FileOutputStream(temp)){out.write(bytes,0,n);}
            PackageManager pm=c.getPackageManager();
            PackageInfo next=pm.getPackageArchiveInfo(temp.getPath(),PackageManager.GET_SIGNATURES);
            PackageInfo current=pm.getPackageInfo(c.getPackageName(),PackageManager.GET_SIGNATURES);
            if(next==null || !current.packageName.equals(next.packageName) || next.signatures==null ||
                    next.signatures.length==0 || !Arrays.equals(current.signatures,next.signatures))
                throw new IOException("Paket veya imza eşleşmedi.");
            if(next.versionCode<=current.versionCode)return null;
            if(!temp.renameTo(apk(c)))throw new IOException("Güncelleme kaydedilemedi.");
            return next.versionName;
        } finally {temp.delete();}
    }
    public boolean onCreate(){return true;}
    public String getType(Uri u){return TYPE;}
    public ParcelFileDescriptor openFile(Uri u,String mode)throws FileNotFoundException{
        if(!URI.equals(u)||!"r".equals(mode))throw new FileNotFoundException();
        return ParcelFileDescriptor.open(apk(getContext()),ParcelFileDescriptor.MODE_READ_ONLY);
    }
    public Cursor query(Uri u,String[] p,String s,String[] a,String o){
        File f=apk(getContext());
        MatrixCursor cursor=new MatrixCursor(new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE});
        cursor.addRow(new Object[]{f.getName(),f.length()});
        return cursor;
    }
    public int delete(Uri u,String s,String[] a){return 0;}
    public int update(Uri u,ContentValues v,String s,String[] a){return 0;}
    public Uri insert(Uri u,ContentValues v){return null;}
}
