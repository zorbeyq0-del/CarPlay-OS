package com.westplay.tablet;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.TextureView;
import android.view.HapticFeedbackConstants;
import android.widget.SeekBar;
import android.widget.ScrollView;
import android.widget.Switch;
import android.content.Intent;
import android.provider.Settings;
import android.net.Uri;
import java.util.Arrays;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;

public class MainActivity extends Activity {
    private static final String PREFS_NAME = "westplay_tablet";
    private static final String KEY_HOST = "host";
    private static final String KEY_PORT = "port";
    private static final String KEY_FILL = "fill_screen_v2";
    private static final String KEY_SHOW_FPS = "show_fps";

    private static final int DEFAULT_PORT = 8787;
    private static final int DISCOVERY_PORT = 8786;

    private static final int PKT_FRAME = 1;
    private static final int PKT_STATUS = 2;

    private static final byte INPUT_DOWN = 1;
    private static final byte INPUT_MOVE = 2;
    private static final byte INPUT_UP = 3;
    private static final byte INPUT_WHEEL = 4;
    private static final byte INPUT_RESET = 5;
    private static final byte INPUT_RIGHT_CLICK = 6;
    private static final byte INPUT_VOLUME = 7;

    private static final byte[] CLIENT_MAGIC = new byte[]{'W', 'P', 'I', '1'};

    private SharedPreferences prefs;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private CarPlaySurfaceView surfaceView;
    private CategoryView waitingOverlay;
    private TextView fpsBadge;
    private Button menuBtn;

    private volatile String targetHost = "";
    private volatile boolean automatic;
    private volatile int targetPort = DEFAULT_PORT;
    private volatile boolean fillScreen = true;
    private volatile boolean remoteVolume;
    private volatile boolean extensions;
    private volatile boolean panelVisible;
    private volatile boolean waitingRequested;
    private Cluster cluster;
    private TextureView video;
    private boolean dark, trackSent, intercept;
    private float startX,startY;
    private int edge;
    private MotionEvent heldDown;
    private volatile long lastUpdateRequest;
    private boolean pendingInstall;
    private boolean option(String key) {
        return prefs.getBoolean(key,key.equals("adaptive") || key.equals("haptic") || key.equals("night"));
    }
    private long lastVolumeMs;
    private boolean showFps = false;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean connected = new AtomicBoolean(false);
    private volatile boolean westplayAlive = false;
    private volatile boolean gameAlive = false;
    private volatile int remoteFps = 0;
    private volatile int pageWidth = 1280;
    private volatile int pageHeight = 720;

    private volatile Socket activeSocket = null;
    private volatile Thread netThread = null;
    private volatile Thread senderThread = null;
    private final BlockingQueue<InputPacket> inputQueue = new LinkedBlockingQueue<>(256);

    private long fpsWindowStart = 0;
    private int fpsCounter = 0;

    private static final class InputPacket {
        final Socket session;
        final byte kind;
        final float nx;
        final float ny;
        final short delta;

        InputPacket(Socket session,byte kind, float nx, float ny, short delta) {
            this.session=session;
            this.kind = kind;
            this.nx = nx;
            this.ny = ny;
            this.delta = delta;
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        requestWindowFeature(Window.FEATURE_NO_TITLE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            getWindow().setAttributes(lp);
        }

        prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        targetHost = prefs.getString(KEY_HOST, "");
        automatic = targetHost.isEmpty();
        targetPort = prefs.getInt(KEY_PORT, DEFAULT_PORT);
        fillScreen = prefs.getBoolean(KEY_FILL, true);
        showFps = prefs.getBoolean(KEY_SHOW_FPS, false);

        buildUi();
        brightness();
        enterImmersive();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if(pendingInstall){
            pendingInstall=false;
            if(getPackageManager().canRequestPackageInstalls())install();
        }
        enterImmersive();
        startNetworking();
    }

    @Override
    protected void onPause() {
        stopNetworking();
        super.onPause();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            enterImmersive();
        }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int key = event.getKeyCode();
        if ((key == KeyEvent.KEYCODE_VOLUME_UP || key == KeyEvent.KEYCODE_VOLUME_DOWN)
                && connected.get() && remoteVolume && westplayAlive) {
            if(extensions && option("tracks")){
                short step=(short)(key==KeyEvent.KEYCODE_VOLUME_UP?1:-1);
                if(event.getAction()==KeyEvent.ACTION_DOWN){
                    if(event.getRepeatCount()==0)trackSent=false;
                    if(!trackSent && event.getEventTime()-event.getDownTime()>=600){
                        sendInput((byte)11,0,0,step);trackSent=true;
                    }
                } else if(event.getAction()==KeyEvent.ACTION_UP && !event.isCanceled() && !trackSent){
                    sendInput((byte)(event.getEventTime()-event.getDownTime()>=600?11:7),0,0,step);
                }
                return true;
            }
            if (event.getAction() == KeyEvent.ACTION_DOWN
                    && (event.getRepeatCount() == 0 || event.getEventTime() - lastVolumeMs >= 140)) {
                lastVolumeMs = event.getEventTime();
                sendInput(INPUT_VOLUME, 0f, 0f, (short) (key == KeyEvent.KEYCODE_VOLUME_UP ? 1 : -1));
            }
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    private void enterImmersive() {
        View decor = getWindow().getDecorView();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            getWindow().setDecorFitsSystemWindows(false);
            WindowInsetsController ctrl = decor.getWindowInsetsController();
            if (ctrl != null) {
                ctrl.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
                ctrl.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        } else {
            decor.setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                            | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            );
        }
    }

    private void notice(String s){ui.post(()->Toast.makeText(this,s,Toast.LENGTH_SHORT).show());}

    private void sendOptions(){
        int mode=16|(option("avc")?2:0)|(option("adaptive")?4:0)|(option("sharp")?8:0);
        sendInput((byte)9,0,0,(short)mode);
    }
    private void brightness(){
        int value=prefs.getInt("light",0);
        WindowManager.LayoutParams lp=getWindow().getAttributes();
        float level=value==0?-1:Math.max(.06f,value/100f);
        if(dark && option("night")){
            if(level<0)level=Settings.System.getInt(getContentResolver(),Settings.System.SCREEN_BRIGHTNESS,150)/255f;
            level=Math.max(.06f,Math.min(.45f,level*.55f));
        }
        lp.screenBrightness=level;getWindow().setAttributes(lp);
    }
    private void fitVideo(){
        int w=surfaceView.getWidth(),h=surfaceView.getHeight();
        if(w<=0 || h<=0)return;
        if(!fillScreen){
            float ratio=pageWidth/(float)pageHeight;
            if(w>h*ratio)w=Math.round(h*ratio);else h=Math.round(w/ratio);
        }
        video.setLayoutParams(new FrameLayout.LayoutParams(w,h,Gravity.CENTER));
        surfaceView.updateDstRect(pageWidth,pageHeight);
    }
    private void togglePanel(){
        if(cluster.getVisibility()==View.VISIBLE){
            panelVisible=false;
            cluster.animate().cancel();
            cluster.setAlpha(1f);
            cluster.setVisibility(View.GONE);
            // Ask the bridge for a fresh frame even if the map is stationary.
            if(connected.get() && extensions)sendOptions();
            return;
        }
        panelVisible=true;
        cluster.setVisibility(View.VISIBLE);cluster.setTranslationX(-getWindow().getDecorView().getWidth());
        cluster.animate().translationX(0).setDuration(190).start();
    }
    @Override public boolean dispatchTouchEvent(MotionEvent e){
        int action=e.getActionMasked();
        if(action==MotionEvent.ACTION_DOWN){
            if(heldDown!=null){heldDown.recycle();heldDown=null;}
            intercept=false;startX=e.getX();startY=e.getY();
            edge=cluster.getVisibility()==View.VISIBLE?3:startX<dp(28)?2:0;
            if(waitingOverlay.getVisibility()==View.VISIBLE)edge=0;
            if(edge==2){
                heldDown=MotionEvent.obtain(e);
                return true;
            }
        }
        if(intercept)return true;
        if(action==MotionEvent.ACTION_POINTER_DOWN)edge=0;
        boolean three=action==MotionEvent.ACTION_POINTER_DOWN && e.getPointerCount()==3;
        float dx=e.getX()-startX,dy=e.getY()-startY;
        boolean slide=(edge==2 && dx>dp(78) || edge==3 && dx< -dp(78)) && Math.abs(dx)>Math.abs(dy);
        if(three || ((action==MotionEvent.ACTION_MOVE || action==MotionEvent.ACTION_UP) && e.getPointerCount()==1 && slide)){
            if(heldDown!=null){heldDown.recycle();heldDown=null;}
            else {
                MotionEvent cancel=MotionEvent.obtain(e);
                cancel.setAction(MotionEvent.ACTION_CANCEL);super.dispatchTouchEvent(cancel);cancel.recycle();
            }
            intercept=true;
            if(three)quickSettings();else togglePanel();
            return true;
        }
        if(heldDown!=null){
            if(action==MotionEvent.ACTION_MOVE && dx>=Math.abs(dy))return true;
            if(action!=MotionEvent.ACTION_CANCEL)super.dispatchTouchEvent(heldDown);
            heldDown.recycle();heldDown=null;edge=0;
        }
        return super.dispatchTouchEvent(e);
    }
    @Override public void onBackPressed(){
        if(waitingOverlay.getVisibility()==View.VISIBLE && waitingOverlay.home())return;
        if(cluster.getVisibility()==View.VISIBLE)togglePanel();else quickSettings();
    }
    private void quickSettings(){
        if(waitingOverlay.getVisibility()==View.VISIBLE){waitingOverlay.select(1);return;}
        android.app.Dialog dialog=new android.app.Dialog(this,android.R.style.Theme_Material_Light_NoActionBar_Fullscreen);
        CategoryView settings=new CategoryView(this,null,this::settingsPage,dialog::dismiss);
        dialog.setContentView(settings);
        dialog.setOnDismissListener(d->enterImmersive());
        dialog.show();
        dialog.getWindow().setLayout(-1,-1);
        dialog.getWindow().getDecorView().setSystemUiVisibility(getWindow().getDecorView().getSystemUiVisibility());
    }
    private void settingsPage(CategoryView page,int tab){
        if(tab==0){
            page.note((connected.get()?"PC bağlı · "+targetHost+":"+targetPort:"PC bekleniyor")+
                "\nWestPlay "+(westplayAlive?"açık":"kapalı")+"  ·  Oyun "+(gameAlive?"açık":"kapalı"));
            page.action("Bağlantı ayarları",()->{page.dismiss();showConnectionDialog();});
            page.action("Yeniden bağlan",()->{page.dismiss();restartNetworking();});
            page.action("Otomatik bul",()->{page.dismiss();saveTarget("",DEFAULT_PORT);restartNetworking();});
            page.action("USB modu",()->{page.dismiss();saveTarget("127.0.0.1",DEFAULT_PORT);restartNetworking();});
        }else if(tab==1){
            int level=prefs.getInt("light",0);
            TextView light=page.note(level==0?"Parlaklık · Sistem":"Parlaklık · %"+level);
            SeekBar bar=new SeekBar(new android.view.ContextThemeWrapper(this,android.R.style.Theme_Material_Light));bar.setMax(100);bar.setProgress(level);
            bar.setProgressTintList(android.content.res.ColorStateList.valueOf(0xff118af3));
            bar.setThumbTintList(android.content.res.ColorStateList.valueOf(0xff1268cb));
            bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
                public void onProgressChanged(SeekBar b,int n,boolean user){
                    light.setText(n==0?"Parlaklık · Sistem":"Parlaklık · %"+n);
                    if(user){prefs.edit().putInt("light",n).apply();brightness();}
                }
                public void onStartTrackingTouch(SeekBar b){}
                public void onStopTrackingTouch(SeekBar b){}
            });
            page.row(bar,55);
            page.toggle("Tam ekran",fillScreen,on->{
                fillScreen=on;prefs.edit().putBoolean(KEY_FILL,on).apply();
                surfaceView.redrawLast();fitVideo();
            });
            page.toggle("FPS göstergesi",showFps,on->{
                showFps=on;prefs.edit().putBoolean(KEY_SHOW_FPS,on).apply();
                fpsBadge.setVisibility(on?View.VISIBLE:View.GONE);
            });
            preference(page,"night","Farlar ve oyun saatine göre karart");
            preference(page,"sharp","Kenarları keskinleştir");
            preference(page,"adaptive","JPEG kalitesini ağa göre ayarla");
            preference(page,"avc","H.264 · NVIDIA ile aktarım");
        }else if(tab==2){
            page.action(panelVisible?"CarPlay’e dön":"Yol bilgisayarı",()->{
                if(waitingOverlay.getVisibility()==View.VISIBLE){notice("Önce PC’ye bağlan.");return;}
                page.dismiss();togglePanel();
            });
            preference(page,"haptic","Dokunma titreşimi");
            preference(page,"tracks","Ses tuşuna uzun basınca şarkı değiştir");
            page.action("İmleci sıfırla",()->{
                if(!connected.get()){notice("Önce PC’ye bağlan.");return;}
                sendInput(INPUT_RESET,0,0,(short)0);notice("İmleç sıfırlandı");
            });
            page.note("Menü için üç parmakla dokun. Yol bilgisayarını açmak için sol kenardan sağa kaydır.");
        }else if(tab==3){
            page.note("1   PC’de WestPlay ve CarPlay OS’u aç. Köprüyü başlat.");
            page.note("2   Tableti aynı ağa bağla. Bağlantı bölümünde Otomatik bul’u seç.");
            page.note("3   PC bulunamazsa IP ile bağlan’ı seçip bilgisayarın adresini gir.");
            page.action("USB kurulumu ve bağlantı yardımı",this::showGuide);
        }else{
            page.note("CarPlay OS 2.4.0 Beta\nETS2 ve ATS için Android tablet ekranı.");
            page.note("Kabin ekranı ve harita enes-less tarafından geliştirilen WestPlay’e aittir. CarPlay OS bağımsız bir topluluk projesidir.");
            page.action("PC’den güncelleme denetle",()->{
            if(!extensions||!connected.get()){notice("Önce güncel PC köprüsüne bağlan.");return;}
            page.dismiss();lastUpdateRequest=android.os.SystemClock.elapsedRealtime();
            sendInput((byte)10,0,0,(short)0);
            notice("PC’deki sürüm kontrol ediliyor…");
            ui.postDelayed(()->{if(lastUpdateRequest!=0 && android.os.SystemClock.elapsedRealtime()-lastUpdateRequest>=15000){
                lastUpdateRequest=0;notice("PC yanıt vermedi. Yeniden dene.");
            }},15100);
        });
        }
    }
    private void preference(CategoryView page,String key,String label){
        page.toggle(label,option(key),on->{
            prefs.edit().putBoolean(key,on).apply();
            if(key.equals("avc")){page.dismiss();restartNetworking();}
            else if(key.equals("night"))brightness();
            else if(extensions && connected.get())sendOptions();
        });
    }
    private void receiveUpdate(byte[] data,int len){
        try {
            String version=UpdateProvider.receive(this,data,len);
            if(version==null){notice("Uygulama güncel.");return;}
            ui.post(()->new AlertDialog.Builder(this).setTitle("CarPlay OS "+version)
                .setMessage("PC’den alınan güncelleme kurulsun mu?")
                .setNegativeButton("Şimdi değil",null).setPositiveButton("Güncelle",(d,w)->install()).show());
        } catch(Exception e){notice("Güncelleme alınamadı. "+e.getMessage());}
    }
    private void install(){
        try{
            if(!getPackageManager().canRequestPackageInstalls()){
                pendingInstall=true;
                startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:"+getPackageName())));
            }else startActivity(new Intent(Intent.ACTION_VIEW).setDataAndType(UpdateProvider.URI,UpdateProvider.TYPE)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
        }catch(RuntimeException e){notice("Android yükleyicisi açılamadı.");}
    }
    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        surfaceView = new CarPlaySurfaceView(this);
        root.addView(surfaceView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
        ));

        video=new TextureView(this);
        video.setAlpha(0f);
        root.addView(video,new FrameLayout.LayoutParams(-1,-1,Gravity.CENTER));
        cluster=new Cluster(this);
        root.addView(cluster,new FrameLayout.LayoutParams(-1,-1));
        ConnectionView home = new ConnectionView(this,
                () -> {saveTarget("", DEFAULT_PORT); restartNetworking();},
                this::showConnectionDialog,
                () -> {saveTarget("127.0.0.1", DEFAULT_PORT); restartNetworking();},
                this::showGuide);
        waitingOverlay=new CategoryView(this,home,this::settingsPage,null);
        root.addView(waitingOverlay, new FrameLayout.LayoutParams(-1,-1));

        // Optional FPS badge
        fpsBadge = new TextView(this);
        fpsBadge.setTextColor(Color.parseColor("#E2E8F0"));
        fpsBadge.setBackgroundColor(Color.parseColor("#88000000"));
        fpsBadge.setTextSize(11);
        fpsBadge.setPadding(dp(8), dp(4), dp(8), dp(4));
        fpsBadge.setVisibility(showFps ? View.VISIBLE : View.GONE);
        FrameLayout.LayoutParams fpsLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.START);
        fpsLp.setMargins(dp(12), dp(12), 0, 0);
        root.addView(fpsBadge, fpsLp);

        // Subtle floating menu pill
        menuBtn = new Button(this);
        menuBtn.setText("\u2699");
        menuBtn.setTextColor(Color.WHITE);
        menuBtn.setTextSize(18);
        menuBtn.setPadding(0, 0, 0, 0);
        menuBtn.setBackgroundResource(R.drawable.pill_bg);
        menuBtn.setAlpha(0.28f);
        menuBtn.setOnClickListener(v -> {
            menuBtn.setAlpha(0.9f);
            showMenuDialog();
            ui.postDelayed(() -> {
                if (menuBtn != null) menuBtn.animate().alpha(0.28f).setDuration(600).start();
            }, 3000);
        });
        FrameLayout.LayoutParams menuLp = new FrameLayout.LayoutParams(dp(40), dp(40), Gravity.TOP | Gravity.END);
        menuLp.setMargins(0, dp(10), dp(10), 0);
        root.addView(menuBtn, menuLp);
        menuBtn.setVisibility(View.GONE);
        LinearLayout splash=new LinearLayout(this);
        splash.setOrientation(LinearLayout.VERTICAL);
        splash.setBackgroundColor(0xffe4f5ff);
        android.widget.ImageView mark=new android.widget.ImageView(this);
        mark.setImageResource(R.drawable.carplay_logo);
        splash.addView(mark,new LinearLayout.LayoutParams(dp(156),dp(156)));
        TextView title=new TextView(this);
        title.setText(R.string.app_name);
        title.setTextSize(34);
        title.setTextColor(Color.WHITE);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        splash.addView(title);
        splash.setGravity(Gravity.CENTER);
        root.addView(splash,new FrameLayout.LayoutParams(-1,-1));
        splash.setScaleX(.9f);splash.setScaleY(.9f);
        splash.animate().scaleX(1f).scaleY(1f).setDuration(520).withEndAction(()->
            splash.animate().alpha(0f).setDuration(220).withEndAction(()->root.removeView(splash)).start()).start();

        setContentView(root);
    }

    private Button makeButton(String text, String colorHex) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(Color.WHITE);
        b.setAllCaps(false);
        b.setTextSize(14);
        b.setBackgroundColor(Color.parseColor(colorHex));
        b.setPadding(dp(18), dp(10), dp(18), dp(10));
        return b;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private synchronized void saveTarget(String host, int port) {
        targetHost = host.trim();
        automatic = targetHost.isEmpty();
        targetPort = port;
        prefs.edit()
                .putString(KEY_HOST, targetHost)
                .putInt(KEY_PORT, targetPort)
                .apply();
    }

    private void showMenuDialog() {
        String aspectLabel = fillScreen ? "Ekran Modu: Tam Ekran (Doldur)" : "Ekran Modu: Oranlı (Gerçek Boyut)";
        String fpsLabel = showFps ? "FPS Göstergesi: Açık" : "FPS Göstergesi: Kapalı";
        String statusText = (connected.get() ? "Bağlı (" + targetHost + ":" + targetPort + ")" : "Bağlı değil")
                + " | WestPlay: " + (westplayAlive ? "Açık" : "Kapalı")
                + " | Oyun: " + (gameAlive ? "Açık" : "Kapalı");

        String[] items = new String[]{
                aspectLabel,
                fpsLabel,
                "İmleci Sıfırla",
                "Bağlantı Ayarları (IP / USB)",
                "Yeniden Bağlan"
        };

        new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                .setTitle("CarPlay OS\n" + statusText)
                .setItems(items, (d, which) -> {
                    if (which == 0) {
                        fillScreen = !fillScreen;
                        prefs.edit().putBoolean(KEY_FILL, fillScreen).apply();
                        surfaceView.redrawLast();
                        fitVideo();
                    } else if (which == 1) {
                        showFps = !showFps;
                        prefs.edit().putBoolean(KEY_SHOW_FPS, showFps).apply();
                        fpsBadge.setVisibility(showFps ? View.VISIBLE : View.GONE);
                    } else if (which == 2) {
                        sendInput(INPUT_RESET, 0f, 0f, (short) 0);
                        Toast.makeText(this, "İmleç sıfırlandı", Toast.LENGTH_SHORT).show();
                    } else if (which == 3) {
                        showConnectionDialog();
                    } else if (which == 4) {
                        restartNetworking();
                    }
                    enterImmersive();
                })
                .setOnCancelListener(d -> enterImmersive())
                .show();
    }

    private void glassDialog(AlertDialog dialog) {
        dialog.setOnDismissListener(d -> enterImmersive());
        dialog.show();
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                new int[]{0xfffcfeff,0xffe1f4ff});
        bg.setCornerRadius(dp(26));
        bg.setStroke(dp(1),Color.WHITE);
        dialog.getWindow().setBackgroundDrawable(bg);
        for(int id:new int[]{-1,-2,-3}){
            Button button=dialog.getButton(id);
            button.setAllCaps(false);
            button.setTextColor(0xff1268cb);
        }
    }

    private void showGuide() {
        glassDialog(new AlertDialog.Builder(this,AlertDialog.THEME_DEVICE_DEFAULT_LIGHT)
                .setTitle("Nasıl bağlanırım?")
                .setMessage("1. PC’de WestPlay ve CarPlay OS’u aç. Köprüyü başlat.\n\n"
                        +"2. Tableti PC ile aynı ağa bağla. Otomatik bul’a dokun.\n\n"
                        +"3. PC bulunamazsa IP ile bağlan’ı seç ve PC panelinde görünen adresi gir.\n\n"
                        +"USB için tableti kabloyla bağla, PC’de usb-baglan.bat dosyasını çalıştır ve USB modunu seç.")
                .setPositiveButton("Tamam",null).create());
    }

    private void showConnectionDialog() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        int p = dp(20);
        layout.setPadding(p, dp(10), p, dp(10));

        TextView hint = new TextView(this);
        hint.setText("PC adresi · Otomatik arama için boş bırak");
        hint.setTextColor(Color.parseColor("#405D78"));
        hint.setTextSize(13);
        layout.addView(hint);

        EditText hostInput = new EditText(new android.view.ContextThemeWrapper(this, android.R.style.Theme_Material_Light));
        hostInput.setTextColor(0xff112c48);
        hostInput.setHintTextColor(0xff58728a);
        hostInput.setHint("192.168.1.25");
        hostInput.setText(targetHost);
        hostInput.setSingleLine(true);
        layout.addView(hostInput);

        EditText portInput = new EditText(new android.view.ContextThemeWrapper(this, android.R.style.Theme_Material_Light));
        TextView portLabel = new TextView(this);
        portLabel.setText("Port");
        portLabel.setTextSize(13);
        portLabel.setTextColor(0xff405D78);
        portLabel.setPadding(0,dp(8),0,0);
        layout.addView(portLabel);
        portInput.setTextColor(0xff112c48);
        portInput.setHint("Port (8787)");
        portInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        portInput.setText(String.valueOf(targetPort));
        portInput.setSingleLine(true);
        layout.addView(portInput);

        ScrollView scroll=new ScrollView(this);
        scroll.addView(layout);
        glassDialog(new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_LIGHT)
                .setTitle("Bağlantı Ayarları")
                .setView(scroll)
                .setPositiveButton("Bağlan", (d, w) -> {
                    String h = hostInput.getText().toString().trim();
                    int port = DEFAULT_PORT;
                    try {
                        port = Integer.parseInt(portInput.getText().toString().trim());
                    } catch (Exception ignored) {
                    }
                    if (port < 1 || port > 65535) port = DEFAULT_PORT;
                    saveTarget(h, port);
                    restartNetworking();
                    enterImmersive();
                })
                .setNeutralButton("USB Modu", (d, w) -> {
                    saveTarget("127.0.0.1", DEFAULT_PORT);
                    restartNetworking();
                    enterImmersive();
                })
                .setNegativeButton("İptal", (d, w) -> enterImmersive())
                .setOnCancelListener(d -> enterImmersive())
                .create());
    }

    private synchronized void startNetworking() {
        if (running.getAndSet(true)) return;
        waitingRequested=false;

        senderThread = new Thread(this::senderLoop, "wp-sender");
        senderThread.start();

        netThread = new Thread(this::networkLoop, "wp-net");
        netThread.start();
    }

    private synchronized void stopNetworking() {
        ui.removeCallbacks(reconnect);
        surfaceView.clearGesture();
        if(heldDown!=null){heldDown.recycle();heldDown=null;}
        edge=0;
        video.setAlpha(0f);
        extensions=false;
        remoteVolume=false;
        running.set(false);
        connected.set(false);
        closeActiveSocket();
        if (netThread != null) {
            netThread.interrupt();
            netThread = null;
        }
        if (senderThread != null) {
            senderThread.interrupt();
            senderThread = null;
        }
        inputQueue.clear();
    }

    private final Runnable reconnect=this::startNetworking;
    private void restartNetworking() {
        stopNetworking();
        ui.postDelayed(reconnect, 200);
    }

    private void closeActiveSocket() {
        Socket s = activeSocket;
        activeSocket = null;
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
    }

    private void sendInput(byte kind, float nx, float ny, short delta) {
        enqueueInput(activeSocket, kind, nx, ny, delta);
    }

    private boolean enqueueInput(Socket session, byte kind, float nx, float ny, short delta) {
        if (session==null || session!=activeSocket || !connected.get()) return false;
        // Leave space to release a pressed pointer even during a stalled write.
        if (kind!=INPUT_UP && kind!=INPUT_RESET && inputQueue.remainingCapacity()<=1) return false;
        if (kind == INPUT_MOVE && inputQueue.size() > 8) {
            return false;
        }
        return inputQueue.offer(new InputPacket(session,kind, nx, ny, delta));
    }

    private void senderLoop() {
        byte[] packet = new byte[16];
        packet[0] = CLIENT_MAGIC[0];
        packet[1] = CLIENT_MAGIC[1];
        packet[2] = CLIENT_MAGIC[2];
        packet[3] = CLIENT_MAGIC[3];

        while (running.get() && Thread.currentThread()==senderThread) {
            Socket s=null;
            try {
                InputPacket p = inputQueue.take();
                s = p.session;
                if (s != activeSocket || s.isClosed() || Thread.currentThread()!=senderThread) continue;

                packet[4] = p.kind;
                packet[5] = 0;
                int xb = Float.floatToRawIntBits(p.nx);
                int yb = Float.floatToRawIntBits(p.ny);
                packet[6] = (byte) (xb >>> 24);
                packet[7] = (byte) (xb >>> 16);
                packet[8] = (byte) (xb >>> 8);
                packet[9] = (byte) xb;
                packet[10] = (byte) (yb >>> 24);
                packet[11] = (byte) (yb >>> 16);
                packet[12] = (byte) (yb >>> 8);
                packet[13] = (byte) yb;
                packet[14] = (byte) (p.delta >>> 8);
                packet[15] = (byte) p.delta;

                synchronized (s) {
                    s.getOutputStream().write(packet);
                }
            } catch (InterruptedException e) {
                break;
            } catch (Exception ignored) {
                // A late write failure must never close a replacement connection.
                if(s!=null)try{s.close();}catch(IOException closeFailure){}
            }
        }
    }

    private void showConnecting(String host,int port) {
        if("127.0.0.1".equals(host)) {
            setWaiting("USB bekleniyor…", "Tableti kabloyla PC’ye bağla ve PC’de\nusb-baglan.bat dosyasını çalıştır.");
        } else {
            setWaiting("Bağlantı kuruluyor…", host + ":" + port + "\nPC’de köprünün açık olduğundan emin ol.");
        }
    }

    private void networkLoop() {
        final Thread owner = Thread.currentThread();
        final byte[] receipt = new byte[16];
        System.arraycopy(CLIENT_MAGIC, 0, receipt, 0, 4);
        receipt[4] = 8;
        while (running.get() && netThread == owner) {
            String host = targetHost;
            int port = targetPort;

            if (host == null || host.isEmpty()) {
                setWaiting("Bilgisayar aranıyor…", "PC’de CarPlay OS’u açıp köprüyü başlat.\nİki cihaz da aynı Wi-Fi ağına bağlı olmalı.");
                InetSocketAddress found = discoverPc();
                if (!running.get() || netThread != owner) break;
                if (found != null) {
                    host = found.getAddress().getHostAddress();
                    port = found.getPort();
                    synchronized(this){
                        if(netThread!=owner || !automatic)break;
                        targetHost = host;
                        targetPort = port;
                    }
                } else {
                    sleepQuiet(600);
                    continue;
                }
            }

            showConnecting(host,port);
            Socket socket = null;
            try {
                socket = new Socket();
                socket.setTcpNoDelay(true);
                synchronized(this){
                    if(!running.get() || netThread!=owner)break;
                    activeSocket=socket;
                }
                socket.connect(new InetSocketAddress(host, port), 2500);
                if (!running.get() || netThread != owner) break;
                socket.setSoTimeout(5000);
                synchronized(this){
                    if(!running.get() || netThread!=owner || activeSocket!=socket)break;
                    inputQueue.clear();
                    remoteVolume=false;
                    connected.set(true);
                }
                final Socket session=socket;
                fpsWindowStart = System.currentTimeMillis();
                fpsCounter = 0;

                setWaiting("WestPlay bekleniyor…", "PC bağlantısı kuruldu. WestPlay uygulamasını başlatın.");

                DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream(), 256 * 1024));
                byte[] header = new byte[16];
                byte[] jpegBuf = new byte[256 * 1024];

                extensions=false;
                VideoDecoder decoder=null;
                long lastJpeg=0;
                try {
                while (running.get() && netThread == owner && !socket.isClosed()) {
                    in.readFully(header);
                    if(netThread!=owner || !running.get())break;
                    if (header[0] != 'W' || header[1] != 'P' || header[2] != 'T' || header[3] != '1') {
                        throw new IOException("Bad packet magic");
                    }
                    int pktType = header[4] & 0xFF;
                    int flags = header[5] & 0xFF;
                    int pw = ((header[6] & 0xFF) << 8) | (header[7] & 0xFF);
                    int ph = ((header[8] & 0xFF) << 8) | (header[9] & 0xFF);
                    int len = ((header[12] & 0xFF) << 24)
                            | ((header[13] & 0xFF) << 16)
                            | ((header[14] & 0xFF) << 8)
                            | (header[15] & 0xFF);

                    if (pw > 0 && ph > 0) {
                        boolean resized=pageWidth!=pw || pageHeight!=ph;
                        pageWidth = pw;
                        pageHeight = ph;
                        if(resized)ui.post(this::fitVideo);
                    }
                    westplayAlive = (flags & 1) != 0;
                    remoteVolume = (flags & 4) != 0;
                    gameAlive = (flags & 2) != 0;
                    if(!extensions && (flags&16)!=0){
                        extensions=true;
                        sendOptions();
                    }

                    if (len < 0 || len > 8 * 1024 * 1024) {
                        throw new IOException("Invalid payload length: " + len);
                    }
                    if (len > 0) {
                        if (jpegBuf.length < len) {
                            jpegBuf = new byte[len + 65536];
                        }
                        in.readFully(jpegBuf, 0, len);
                    }

                    if(netThread!=owner || !running.get())break;
                    if(pktType==3){
                        byte[] sample=Arrays.copyOf(jpegBuf,len>=40 && len<=4096?len:0);
                        ui.post(()->{
                            if(netThread!=owner || activeSocket!=session)return;
                            cluster.read(sample);
                            boolean night=cluster.valid && cluster.night;
                            if(dark!=night){dark=night;brightness();}
                        });
                    } else if(pktType==4){
                        if(lastUpdateRequest!=0 && android.os.SystemClock.elapsedRealtime()-lastUpdateRequest<15000){
                            lastUpdateRequest=0;
                            receiveUpdate(jpegBuf,len);
                        }
                    } else if(pktType==6){
                        prefs.edit().putBoolean("avc",false).apply();
                        if(decoder!=null){decoder.close();decoder=null;}
                        ui.post(()->{if(activeSocket==session)video.setAlpha(0f);});
                        notice("PC kodlayıcısı hazır değil. JPEG etkin.");
                    } else if ((pktType == PKT_FRAME || pktType==5) && len > 0) {
                        if(pktType==5){
                            try {
                                if(decoder==null){
                                    decoder=new VideoDecoder(video, () -> panelVisible && extensions);
                                    ui.post(()->{if(activeSocket==session){fitVideo();video.setAlpha(1f);}});
                                }
                                decoder.feed(jpegBuf,len);
                            } catch(Exception failure){
                                prefs.edit().putBoolean("avc",false).apply();
                                notice("H.264 açılamadı. JPEG ile bağlanılıyor.");
                                throw failure;
                            }
                        } else {
                            // Also support a stream switching formats without a type 6 notice.
                            if(decoder!=null){
                                decoder.close();
                                decoder=null;
                                ui.post(()->{if(activeSocket==session)video.setAlpha(0f);});
                                lastJpeg=0;
                            }
                            // JPEG frames are independent. Always acknowledge, even while covered.
                            long now=android.os.SystemClock.elapsedRealtime();
                            if(!panelVisible || !extensions || now-lastJpeg>=200){
                                surfaceView.renderJpeg(jpegBuf,len,pw,ph);
                                lastJpeg=now;
                            }
                        }
                        if ((flags & 8) != 0) {
                            synchronized (socket) {
                                socket.getOutputStream().write(receipt);
                            }
                        }
                        hideWaiting();
                        tickFps();
                    } else if (pktType == PKT_STATUS) {
                        if (!westplayAlive) {
                            setWaiting("WestPlay bekleniyor…", "PC'ye bağlandı. WestPlay'i başlatın.");
                        } else {
                            hideWaiting();
                        }
                    }
                }
                } finally {
                    if(decoder!=null)decoder.close();
                    ui.post(()->{if(netThread==owner)video.setAlpha(0f);});
                }
            } catch (Exception e) {
                // Never let a failed connection tear down its replacement.
                synchronized(this){
                    if (netThread != owner) break;
                    // Retry an established session once, then rediscover a changed LAN address.
                    if (automatic && !connected.get()) {
                        targetHost = "";
                        targetPort = DEFAULT_PORT;
                    }
                    connected.set(false);
                    if(activeSocket==socket)activeSocket=null;
                    remoteVolume=false;
                    extensions=false;
                }
                if(socket!=null)try{socket.close();}catch(IOException ignored){}
                if (running.get()) {
                    android.util.Log.w("CarPlayOS", "Görüntü bağlantısı kesildi", e);
                    showConnecting(host,port);
                    sleepQuiet(200);
                }
            } finally {
                synchronized(this){
                    if(netThread==owner){
                        connected.set(false);
                        if(activeSocket==socket)activeSocket=null;
                    }
                }
                if (socket != null) {
                    try {
                        socket.close();
                    } catch (IOException ignored) {
                    }
                }
            }
        }
    }

    private static int discoveryPort(String message) {
        String prefix="WESTPLAY_TABLET:";
        if (!message.startsWith(prefix)) return -1;
        try {
            int port=Integer.parseInt(message.substring(prefix.length()).trim());
            return port > 0 && port <= 65535 ? port : -1;
        } catch (NumberFormatException ignored) {
            return -1;
        }
    }

    private InetSocketAddress discoverPc() {
        DatagramSocket sock = null;
        try {
            sock = new DatagramSocket(null);
            sock.setReuseAddress(true);
            sock.bind(new InetSocketAddress(DISCOVERY_PORT));
            sock.setBroadcast(true);


            byte[] probe = "WESTPLAY_FIND".getBytes(StandardCharsets.UTF_8);
            DatagramPacket out = new DatagramPacket(
                    probe, probe.length, InetAddress.getByName("255.255.255.255"), DISCOVERY_PORT);
            sock.send(out);

            byte[] buf = new byte[128];
            long deadline = android.os.SystemClock.elapsedRealtime() + 2000;
            DatagramPacket in = new DatagramPacket(buf, buf.length);
            while (running.get() && Thread.currentThread()==netThread) {
                long remaining = deadline - android.os.SystemClock.elapsedRealtime();
                if (remaining <= 0) break;
                sock.setSoTimeout((int)remaining);
                in.setLength(buf.length);
                sock.receive(in);
                int port = discoveryPort(new String(buf, 0, in.getLength(), StandardCharsets.UTF_8).trim());
                if (port > 0) return new InetSocketAddress(in.getAddress(), port);
            }
        } catch (Exception ignored) {
        } finally {
            if (sock != null) sock.close();
        }
        return null;
    }

    private void tickFps() {
        fpsCounter++;
        long now = System.currentTimeMillis();
        long elapsed = now - fpsWindowStart;
        if (elapsed >= 1000) {
            remoteFps = Math.round(fpsCounter * 1000f / elapsed);
            fpsCounter = 0;
            fpsWindowStart = now;
            if (showFps) {
                final String txt = remoteFps + " FPS | " + pageWidth + "x" + pageHeight
                        + (gameAlive ? " | Oyun Açık" : " | Masaüstü");
                ui.post(() -> {
                    if (fpsBadge != null) fpsBadge.setText(txt);
                });
            }
        }
    }

    private void setWaiting(final String title, final String subtitle) {
        Thread owner=Thread.currentThread();
        if(owner!=netThread)return;
        waitingRequested=true;
        ui.post(() -> {
            if (owner==netThread && waitingOverlay != null) {
                if(dark){dark=false;brightness();}
                cluster.read(new byte[0]);
                waitingOverlay.update(title,subtitle);
                waitingOverlay.setVisibility(View.VISIBLE);
            }
        });
    }

    private void hideWaiting() {
        Thread owner=Thread.currentThread();
        if(owner!=netThread || !waitingRequested)return;
        waitingRequested=false;
        ui.post(()->{
            if(owner==netThread && waitingOverlay!=null){waitingOverlay.setVisibility(View.GONE);waitingOverlay.home();}
        });
    }

    private static void sleepQuiet(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }

    private final class CarPlaySurfaceView extends SurfaceView implements SurfaceHolder.Callback {
        private final Object bmpLock = new Object();
        private Bitmap reusableBmp = null;
        private final BitmapFactory.Options jpegOptions = new BitmapFactory.Options();
        private Bitmap lastBmp = null;
        private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final Rect srcRect = new Rect();
        private final RectF dstRect = new RectF();
        private volatile boolean surfaceReady = false;
        private volatile int viewW = 1;
        private volatile int viewH = 1;

        // Touch / gesture state
        private Socket gestureSession;
        private boolean singleActive, pressed;
        private float downX, downY;
        private final int slop;
        private final Runnable delayedPress = this::beginPress;

        private void beginPress() {
            if (singleActive && !pressed) {
                pressed = enqueueInput(gestureSession, INPUT_DOWN, toNormX(downX), toNormY(downY), (short)0);
                if (!pressed) singleActive = false;
            }
        }

        private void endPress(MotionEvent e) {
            ui.removeCallbacks(delayedPress);
            if (pressed) enqueueInput(gestureSession, INPUT_UP, toNormX(e.getX()), toNormY(e.getY()), (short)0);
            pressed = singleActive = false;
        }

        private void clearGesture() {
            ui.removeCallbacks(delayedPress);
            gestureSession = null;
            pressed = singleActive = pinchActive = false;
        }
        private boolean pinchActive = false;
        private long lastMoveSentMs = 0;
        private float lastPinchDist = 0f;
        private float wheelAccum = 0f;

        CarPlaySurfaceView(Context ctx) {
            super(ctx);
            slop = android.view.ViewConfiguration.get(ctx).getScaledTouchSlop();
            getHolder().addCallback(this);
            setFocusable(true);
            setFocusableInTouchMode(true);
        }

        @Override
        public void surfaceCreated(SurfaceHolder holder) {
            surfaceReady = true;
            redrawLast();
        }

        @Override
        public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
            post(MainActivity.this::fitVideo);
            viewW = Math.max(1, width);
            viewH = Math.max(1, height);
            updateDstRect(pageWidth, pageHeight);
            redrawLast();
        }

        @Override
        public void surfaceDestroyed(SurfaceHolder holder) {
            surfaceReady = false;
        }

        private void updateDstRect(int pw, int ph) {
            float vw = viewW;
            float vh = viewH;
            if (fillScreen || pw <= 0 || ph <= 0) {
                dstRect.set(0f, 0f, vw, vh);
                return;
            }
            float srcAspect = (float) pw / (float) ph;
            float viewAspect = vw / vh;
            if (srcAspect > viewAspect) {
                float drawH = vw / srcAspect;
                float top = (vh - drawH) * 0.5f;
                dstRect.set(0f, top, vw, top + drawH);
            } else {
                float drawW = vh * srcAspect;
                float left = (vw - drawW) * 0.5f;
                dstRect.set(left, 0f, left + drawW, vh);
            }
        }

        void renderJpeg(byte[] data, int len, int pw, int ph) {
            Bitmap decoded;
            synchronized (bmpLock) {
                BitmapFactory.Options opts=jpegOptions;
                opts.inMutable=true;
                opts.inPreferredConfig=Bitmap.Config.ARGB_8888;
                opts.inBitmap = reusableBmp;
                try {
                    decoded = BitmapFactory.decodeByteArray(data, 0, len, opts);
                } catch (IllegalArgumentException e) {
                    opts.inBitmap = null;
                    decoded = BitmapFactory.decodeByteArray(data, 0, len, opts);
                }
                if (decoded == null) return;
                reusableBmp = decoded;
                lastBmp = decoded;
            }
            drawBitmap(decoded, pw, ph);
        }

        void redrawLast() {
            Bitmap b;
            synchronized (bmpLock) {
                b = lastBmp;
            }
            if (b != null && !b.isRecycled()) {
                drawBitmap(b, pageWidth, pageHeight);
            }
        }

        private void drawBitmap(Bitmap bmp, int pw, int ph) {
            if (!surfaceReady) return;
            Canvas canvas = null;
            try {
                canvas = getHolder().lockCanvas();
                if (canvas == null) return;
                viewW = Math.max(1, canvas.getWidth());
                viewH = Math.max(1, canvas.getHeight());
                updateDstRect(pw, ph);
                canvas.drawColor(Color.BLACK);
                synchronized (bmpLock) {
                    if (!bmp.isRecycled()) {
                        srcRect.set(0, 0, bmp.getWidth(), bmp.getHeight());
                        canvas.drawBitmap(bmp, srcRect, dstRect, paint);
                    }
                }
            } finally {
                if (canvas != null) {
                    try {
                        getHolder().unlockCanvasAndPost(canvas);
                    } catch (Exception ignored) {
                    }
                }
            }
        }

        private float toNormX(float x) {
            float w = Math.max(1f, dstRect.width());
            return Math.max(0f, Math.min(1f, (x - dstRect.left) / w));
        }

        private float toNormY(float y) {
            float h = Math.max(1f, dstRect.height());
            return Math.max(0f, Math.min(1f, (y - dstRect.top) / h));
        }

        private float pinchDistance(MotionEvent e) {
            float dx = e.getX(0) - e.getX(1);
            float dy = e.getY(0) - e.getY(1);
            return (float) Math.hypot(dx, dy);
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            int action = e.getActionMasked();
            int pointers = e.getPointerCount();

            if (action == MotionEvent.ACTION_DOWN) {
                if(option("haptic"))performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                endPress(e);
                gestureSession = activeSocket;
                singleActive = true;
                pinchActive = false;
                wheelAccum = 0f;
                downX = e.getX();
                downY = e.getY();
                lastMoveSentMs = 0;
                // Allow a second finger to arrive. Taps and drags flush immediately.
                ui.postDelayed(delayedPress, 75);
                return true;
            }

            if (action == MotionEvent.ACTION_POINTER_DOWN && pointers == 2) {
                endPress(e);
                pinchActive = true;
                lastPinchDist = pinchDistance(e);
                wheelAccum = 0f;
                return true;
            }

            if (action == MotionEvent.ACTION_MOVE) {
                if (pinchActive && pointers >= 2) {
                    float dist = pinchDistance(e);
                    float diff = dist - lastPinchDist;
                    lastPinchDist = dist;
                    wheelAccum += diff;
                    float step = dp(24);
                    int notches = (int) (wheelAccum / step);
                    if (notches != 0) {
                        wheelAccum -= notches * step;
                        float cx = (e.getX(0) + e.getX(1)) * 0.5f;
                        float cy = (e.getY(0) + e.getY(1)) * 0.5f;
                        enqueueInput(gestureSession, INPUT_WHEEL, toNormX(cx), toNormY(cy), (short) notches);
                    }
                    return true;
                }
                if (singleActive && pointers == 1) {
                    if (!pressed) {
                        float dx=e.getX()-downX, dy=e.getY()-downY;
                        if (dx*dx+dy*dy <= slop*slop) return true;
                        ui.removeCallbacks(delayedPress);
                        beginPress();
                        if (!pressed) return true;
                    }
                    long now = android.os.SystemClock.uptimeMillis();
                    if (now - lastMoveSentMs >= 16) {
                        lastMoveSentMs = now;
                        enqueueInput(gestureSession, INPUT_MOVE, toNormX(e.getX(0)), toNormY(e.getY(0)), (short) 0);
                    }
                    return true;
                }
            }

            if (action == MotionEvent.ACTION_POINTER_UP) {
                if (pinchActive && pointers <= 2) {
                    pinchActive = false;
                }
                return true;
            }

            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                if (action == MotionEvent.ACTION_UP) beginPress();
                endPress(e);
                gestureSession = null;
                pinchActive = false;
                return true;
            }
            return super.onTouchEvent(e);
        }
    }
}
