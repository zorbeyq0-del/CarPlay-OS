package com.westplay.tablet;

import android.content.Context;
import android.graphics.*;
import android.view.View;
import java.nio.ByteBuffer;
import java.util.Locale;

final class Cluster extends View {
    private final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int white=0xfff4f8ff, muted=0xff9cacc0, mint=0xff5af1cb;
    float speed,rpm,fuel,range,distance,remaining,limit;
    int gear,minutes;
    boolean valid,night,parking;
    Cluster(Context c){super(c); setClickable(true);setVisibility(GONE);}
    void read(byte[] bytes){
        valid=bytes.length==40;
        if(valid){
            ByteBuffer b=ByteBuffer.wrap(bytes);
            speed=Math.abs(b.getFloat()*3.6f);rpm=b.getFloat();gear=b.getInt();
            fuel=b.getFloat();range=b.getFloat();distance=b.getFloat()/1000;
            remaining=b.getFloat()/60;limit=b.getFloat()*3.6f;
            minutes=Math.floorMod(b.getInt(),1440);
            b.get(); b.get(); parking=b.get()==1;
            night=b.get()==1 || minutes<360 || minutes>=1200;
            valid=speed>=0 && speed<500 && rpm>=0 && rpm<15000 && Math.abs((long)gear)<100;
        }
        if(getVisibility()==VISIBLE)invalidate();
    }
    void label(Canvas c,String s,float x,float y,float size,int color,boolean bold){
        p.setStyle(Paint.Style.FILL);p.setColor(color);p.setTextSize(size);
        p.setTypeface(bold?Typeface.DEFAULT_BOLD:Typeface.DEFAULT);
        p.setTextAlign(Paint.Align.CENTER);c.drawText(s,x,y,p);
    }
    void tile(Canvas c,int x,int y,String title,String value){
        p.setStyle(Paint.Style.FILL);p.setColor(0xff162236);
        c.drawRoundRect(x-119,y-53,x+119,y+53,22,22,p);
        label(c,title,x,y-14,16,muted,false);label(c,value,x,y+27,30,white,true);
    }
    String unit(float n,String suffix){return n>0 && n<99999 ? Math.round(n)+suffix:"—";}
    protected void onDraw(Canvas c){
        c.drawColor(0xff09111f);
        float scale=Math.min(getWidth()/1100f,getHeight()/540f);
        c.translate(getWidth()/2f,getHeight()/2f);c.scale(scale,scale);
        label(c,"CARPLAY OS   /   SÜRÜŞ",-390,-219,19,mint,true);
        label(c,"‹   Sola kaydırarak geri dön",378,-219,18,muted,false);
        if(!valid){label(c,"Araç verisi bekleniyor…",0,0,28,white,false);return;}
        p.setStyle(Paint.Style.STROKE);p.setStrokeCap(Paint.Cap.ROUND);p.setStrokeWidth(16);
        p.setColor(0xff223149);c.drawArc(-197,-184,197,210,140,260,false,p);
        p.setColor(rpm>2200?0xffffae52:mint);c.drawArc(-197,-184,197,210,140,260*Math.min(1,rpm/3000),false,p);
        label(c,String.valueOf(Math.round(speed)),0,27,115,limit>0 && speed>limit+1?0xffff946e:white,true);
        label(c,"km/sa",0,66,22,muted,false);
        label(c,gear<0?"R"+(-gear):gear==0?"N":String.valueOf(gear),0,132,42,mint,true);
        label(c,Math.round(rpm)+" dev/dk",0,179,20,muted,false);
        label(c,parking?"Park freni":String.format(Locale.ROOT,"%02d:%02d",minutes/60,minutes%60),0,-98,21,parking?0xffffae52:muted,true);
        tile(c,-376,-118,"YAKIT",unit(fuel," L"));tile(c,-376,9,"MENZİL",unit(range," km"));
        tile(c,-376,136,"HIZ SINIRI",unit(limit," km/sa"));
        tile(c,376,-118,"KALAN YOL",unit(distance," km"));
        int m=Math.round(remaining);tile(c,376,9,"YOLCULUK",m>0?m/60+" sa "+m%60+" dk":"—");
        int eta=(minutes+m)%1440;
        tile(c,376,136,"VARIŞ",m>0?String.format(Locale.ROOT,"%02d:%02d",eta/60,eta%60):"—");
    }
}
