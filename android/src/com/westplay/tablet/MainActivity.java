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
import java.io.DataOutputStream;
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
    private LinearLayout waitingOverlay;
    private TextView waitingTitle;
    private TextView waitingSubtitle;
    private TextView fpsBadge;
    private Button menuBtn;

    private String targetHost = "";
    private int targetPort = DEFAULT_PORT;
    private volatile boolean fillScreen = true;
    private volatile boolean remoteVolume;
    private volatile boolean extensions;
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
    private Thread senderThread = null;
    private final BlockingQueue<InputPacket> inputQueue = new LinkedBlockingQueue<>(256);

    private long fpsWindowStart = 0;
    private int fpsCounter = 0;

    private static final class InputPacket {
        final byte kind;
        final float nx;
        final float ny;
        final short delta;

        InputPacket(byte kind, float nx, float ny, short delta) {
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
        int mode=(option("avc")?2:0)|(option("adaptive")?4:0)|(option("sharp")?8:0);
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
        if(cluster.getVisibility()==View.VISIBLE){cluster.setVisibility(View.GONE);return;}
        cluster.setVisibility(View.VISIBLE);cluster.setTranslationX(-cluster.getWidth());
        cluster.animate().translationX(0).setDuration(190).start();
    }
    @Override public boolean dispatchTouchEvent(MotionEvent e){
        int action=e.getActionMasked();
        if(action==MotionEvent.ACTION_DOWN){
            if(heldDown!=null){heldDown.recycle();heldDown=null;}
            intercept=false;startX=e.getX();startY=e.getY();
            edge=startY<dp(32)?1:cluster.getVisibility()==View.VISIBLE?3:startX<dp(28)?2:0;
            if((edge==1 || edge==2) && waitingOverlay.getVisibility()!=View.VISIBLE){
                heldDown=MotionEvent.obtain(e);
                return true;
            }
        }
        if(intercept)return true;
        boolean three=action==MotionEvent.ACTION_POINTER_DOWN && e.getPointerCount()==3;
        float dx=e.getX()-startX,dy=e.getY()-startY;
        boolean pull=edge==1 && dy>dp(62) && dy>Math.abs(dx);
        boolean slide=(edge==2 && dx>dp(78) || edge==3 && dx< -dp(78)) && Math.abs(dx)>Math.abs(dy);
        if(three || (action==MotionEvent.ACTION_MOVE && e.getPointerCount()==1 && (pull||slide))){
            if(heldDown!=null){heldDown.recycle();heldDown=null;}
            else {
                MotionEvent cancel=MotionEvent.obtain(e);
                cancel.setAction(MotionEvent.ACTION_CANCEL);super.dispatchTouchEvent(cancel);cancel.recycle();
            }
            intercept=true;
            if(three||pull)quickSettings();else togglePanel();
            return true;
        }
        if(heldDown!=null){
            if(action==MotionEvent.ACTION_MOVE && (edge==1?dy>=Math.abs(dx):dx>=Math.abs(dy)))return true;
            if(action!=MotionEvent.ACTION_CANCEL)super.dispatchTouchEvent(heldDown);
            heldDown.recycle();heldDown=null;edge=0;
        }
        return super.dispatchTouchEvent(e);
    }
    @Override public void onBackPressed(){
        if(cluster.getVisibility()==View.VISIBLE)togglePanel();else quickSettings();
    }
    private void quickSettings(){
        LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(22),dp(10),dp(22),dp(12));
        ScrollView scroll=new ScrollView(this);scroll.addView(box);
        AlertDialog dialog=new AlertDialog.Builder(this,AlertDialog.THEME_DEVICE_DEFAULT_DARK)
            .setTitle("Hızlı ayarlar   ·   CarPlay OS 2.2").setView(scroll)
            .setPositiveButton("Bitti",null).setNeutralButton("Bağlantı ve ekran",(d,w)->showMenuDialog())
            .setOnDismissListener(d->enterImmersive()).create();
        Button panel=makeButton(cluster.getVisibility()==View.VISIBLE?"CarPlay’e dön":"Araç göstergeleri","#175652");
        panel.setOnClickListener(v->{dialog.dismiss();togglePanel();});box.addView(panel);
        TextView light=new TextView(this);light.setTextColor(Color.WHITE);light.setPadding(0,dp(16),0,0);
        box.addView(light);
        SeekBar bar=new SeekBar(this);bar.setMax(100);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onProgressChanged(SeekBar b,int n,boolean user){
                light.setText(n==0?"Parlaklık · Sistem":"Parlaklık · %"+n);
                if(user){prefs.edit().putInt("light",n).apply();brightness();}
            }
            public void onStartTrackingTouch(SeekBar b){}
            public void onStopTrackingTouch(SeekBar b){}
        });
        int level=prefs.getInt("light",0);light.setText("Parlaklık · Sistem");bar.setProgress(level);box.addView(bar);
        String[][] switches={{"night","Farlar ve oyun saatine göre karart"},{"haptic","Dokunma titreşimi"},
            {"tracks","Ses tuşuna uzun basınca şarkı değiştir"},{"sharp","Kenarları keskinleştir"},
            {"adaptive","JPEG kalitesini ağa göre ayarla"},{"avc","H.264 · NVIDIA ile aktarım"}};
        for(String[] item:switches){
            Switch sw=new Switch(this);sw.setText(item[1]);sw.setTextColor(Color.WHITE);
            sw.setMinHeight(dp(50));sw.setChecked(option(item[0]));box.addView(sw);
            sw.setOnCheckedChangeListener((button,on)->{
                prefs.edit().putBoolean(item[0],on).apply();
                if(item[0].equals("avc")){dialog.dismiss();restartNetworking();}
                else if(item[0].equals("night"))brightness();
                else if(extensions && connected.get())sendOptions();
            });
        }
        Button update=makeButton("PC’den güncelleme denetle","#334155");
        update.setOnClickListener(v->{
            if(!extensions||!connected.get()){notice("Önce güncel PC köprüsüne bağlan.");return;}
            dialog.dismiss();lastUpdateRequest=android.os.SystemClock.elapsedRealtime();
            sendInput((byte)10,0,0,(short)0);
            notice("PC’deki sürüm kontrol ediliyor…");
            ui.postDelayed(()->{if(lastUpdateRequest!=0 && android.os.SystemClock.elapsedRealtime()-lastUpdateRequest>=15000){
                lastUpdateRequest=0;notice("PC yanıt vermedi. Yeniden dene.");
            }},15100);
        });
        box.addView(update);dialog.show();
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
        // Waiting / Connecting overlay
        waitingOverlay = new LinearLayout(this);
        waitingOverlay.setOrientation(LinearLayout.VERTICAL);
        waitingOverlay.setGravity(Gravity.CENTER);
        waitingOverlay.setBackgroundColor(Color.parseColor("#E60A0C10"));
        int pad = dp(32);
        waitingOverlay.setPadding(pad, pad, pad, pad);

        TextView brand = new TextView(this);
        brand.setText("CarPlay OS");
        brand.setTextColor(Color.WHITE);
        brand.setTextSize(30);
        brand.setTypeface(Typeface.DEFAULT_BOLD);
        brand.setGravity(Gravity.CENTER);
        waitingOverlay.addView(brand);

        waitingTitle = new TextView(this);
        waitingTitle.setText("Bilgisayar aranıyor...");
        waitingTitle.setTextColor(Color.parseColor("#CBD5E1"));
        waitingTitle.setTextSize(17);
        waitingTitle.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tp.topMargin = dp(12);
        waitingOverlay.addView(waitingTitle, tp);

        waitingSubtitle = new TextView(this);
        waitingSubtitle.setText("PC'de baslat.bat dosyasını ve WestPlay'i çalıştırın.\nTablet ve PC aynı Wi-Fi'da olmalı veya USB ile bağlanın.");
        waitingSubtitle.setTextColor(Color.parseColor("#64748B"));
        waitingSubtitle.setTextSize(13);
        waitingSubtitle.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        sp.topMargin = dp(8);
        waitingOverlay.addView(waitingSubtitle, sp);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams brp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        brp.topMargin = dp(24);

        Button autoBtn = makeButton("Otomatik Bul", "#2563EB");
        autoBtn.setOnClickListener(v -> {
            targetHost = "";
            prefs.edit().putString(KEY_HOST, "").apply();
            restartNetworking();
        });
        btnRow.addView(autoBtn);

        Button ipBtn = makeButton("IP / USB Ayarla", "#334155");
        LinearLayout.LayoutParams ipLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        ipLp.leftMargin = dp(12);
        ipBtn.setOnClickListener(v -> showConnectionDialog());
        btnRow.addView(ipBtn, ipLp);

        Button usbBtn = makeButton("USB (127.0.0.1)", "#0F766E");
        LinearLayout.LayoutParams usbLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        usbLp.leftMargin = dp(12);
        usbBtn.setOnClickListener(v -> {
            saveTarget("127.0.0.1", DEFAULT_PORT);
            restartNetworking();
        });
        btnRow.addView(usbBtn, usbLp);

        waitingOverlay.addView(btnRow, brp);
        root.addView(waitingOverlay, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
        ));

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
        splash.setBackgroundColor(0xff061020);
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

    private void saveTarget(String host, int port) {
        targetHost = host.trim();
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

    private void showConnectionDialog() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        int p = dp(20);
        layout.setPadding(p, dp(10), p, dp(10));

        TextView hint = new TextView(this);
        hint.setText("Bilgisayar IP adresi (boş bırakırsanız otomatik aranır)\nUSB için: 127.0.0.1");
        hint.setTextColor(Color.parseColor("#CBD5E1"));
        hint.setTextSize(13);
        layout.addView(hint);

        EditText hostInput = new EditText(this);
        hostInput.setHint("örn: 192.168.1.25 veya 127.0.0.1");
        hostInput.setText(targetHost);
        hostInput.setSingleLine(true);
        layout.addView(hostInput);

        EditText portInput = new EditText(this);
        portInput.setHint("Port (8787)");
        portInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        portInput.setText(String.valueOf(targetPort));
        portInput.setSingleLine(true);
        layout.addView(portInput);

        new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                .setTitle("Bağlantı Ayarları")
                .setView(layout)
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
                .show();
    }

    private void startNetworking() {
        if (running.getAndSet(true)) return;

        senderThread = new Thread(this::senderLoop, "wp-sender");
        senderThread.start();

        netThread = new Thread(this::networkLoop, "wp-net");
        netThread.start();
    }

    private void stopNetworking() {
        ui.removeCallbacks(reconnect);
        video.setAlpha(0f);
        extensions=false;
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
        if (!connected.get()) return;
        if (kind == INPUT_MOVE && inputQueue.size() > 8) {
            // Avoid building move lag
            return;
        }
        inputQueue.offer(new InputPacket(kind, nx, ny, delta));
    }

    private void senderLoop() {
        byte[] packet = new byte[16];
        packet[0] = CLIENT_MAGIC[0];
        packet[1] = CLIENT_MAGIC[1];
        packet[2] = CLIENT_MAGIC[2];
        packet[3] = CLIENT_MAGIC[3];

        while (running.get()) {
            try {
                InputPacket p = inputQueue.take();
                Socket s = activeSocket;
                if (s == null || s.isClosed()) continue;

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
                    DataOutputStream out = new DataOutputStream(s.getOutputStream());
                    out.write(packet);
                    out.flush();
                }
            } catch (InterruptedException e) {
                break;
            } catch (Exception ignored) {
                closeActiveSocket();
            }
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
                setWaiting("Bilgisayar aranıyor...", "PC'de baslat.bat çalışıyorsa otomatik bağlanacaktır.");
                String[] found = discoverPc();
                if (!running.get() || netThread != owner) break;
                if (found != null) {
                    host = found[0];
                    port = Integer.parseInt(found[1]);
                    targetHost = host;
                    targetPort = port;
                } else {
                    sleepQuiet(600);
                    continue;
                }
            }

            setWaiting("Bağlanılıyor: " + host + ":" + port, "Bağlantı kuruluyor...");
            Socket socket = null;
            try {
                socket = new Socket();
                socket.setTcpNoDelay(true);
                socket.connect(new InetSocketAddress(host, port), 2500);
                if (!running.get() || netThread != owner) break;
                socket.setSoTimeout(5000);
                activeSocket = socket;
                remoteVolume = false;
                connected.set(true);
                inputQueue.clear();
                fpsWindowStart = System.currentTimeMillis();
                fpsCounter = 0;

                setWaiting("WestPlay bekleniyor...", "PC bağlantısı kuruldu. WestPlay uygulamasını başlatın.");

                DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream(), 256 * 1024));
                byte[] header = new byte[16];
                byte[] jpegBuf = new byte[256 * 1024];

                extensions=false;
                VideoDecoder decoder=null;
                try {
                while (running.get() && netThread == owner && !socket.isClosed()) {
                    in.readFully(header);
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

                    if(pktType==3){
                        byte[] sample=Arrays.copyOf(jpegBuf,len==40?40:0);
                        ui.post(()->{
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
                        ui.post(()->video.setAlpha(0f));
                        notice("PC kodlayıcısı hazır değil. JPEG etkin.");
                    } else if ((pktType == PKT_FRAME || pktType==5) && len > 0) {
                        if(pktType==5){
                            try {
                                if(decoder==null){
                                    decoder=new VideoDecoder(video);
                                    ui.post(()->{fitVideo();video.setAlpha(1f);});
                                }
                                decoder.feed(jpegBuf,len);
                            } catch(Exception failure){
                                prefs.edit().putBoolean("avc",false).apply();
                                notice("H.264 açılamadı. JPEG ile bağlanılıyor.");
                                throw failure;
                            }
                        } else surfaceView.renderJpeg(jpegBuf, len, pw, ph);
                        if ((flags & 8) != 0) {
                            synchronized (socket) {
                                socket.getOutputStream().write(receipt);
                            }
                        }
                        hideWaiting();
                        tickFps();
                    } else if (pktType == PKT_STATUS) {
                        if (!westplayAlive) {
                            setWaiting("WestPlay bekleniyor...", "PC'ye bağlandı. WestPlay'i başlatın.");
                        } else {
                            hideWaiting();
                        }
                    }
                }
                } finally {
                    if(decoder!=null)decoder.close();
                    if(netThread==owner)ui.post(()->video.setAlpha(0f));
                }
            } catch (Exception e) {
                if (netThread != owner) break;
                connected.set(false);
                closeActiveSocket();
                if (running.get()) {
                    android.util.Log.w("CarPlayOS", "Görüntü bağlantısı kesildi", e);
                    setWaiting("Bağlantı koptu", "Yeniden bağlanılıyor • " + e.getClass().getSimpleName());
                    sleepQuiet(200);
                }
            } finally {
                if (netThread == owner) connected.set(false);
                if (socket != null) {
                    try {
                        socket.close();
                    } catch (IOException ignored) {
                    }
                }
            }
        }
    }

    private String[] discoverPc() {
        DatagramSocket sock = null;
        try {
            sock = new DatagramSocket(null);
            sock.setReuseAddress(true);
            sock.bind(new InetSocketAddress(DISCOVERY_PORT));
            sock.setBroadcast(true);
            sock.setSoTimeout(1200);

            byte[] probe = "WESTPLAY_FIND".getBytes(StandardCharsets.UTF_8);
            DatagramPacket out = new DatagramPacket(
                    probe, probe.length, InetAddress.getByName("255.255.255.255"), DISCOVERY_PORT);
            sock.send(out);

            byte[] buf = new byte[128];
            long deadline = System.currentTimeMillis() + 2000;
            while (running.get() && System.currentTimeMillis() < deadline) {
                DatagramPacket in = new DatagramPacket(buf, buf.length);
                sock.receive(in);
                String text = new String(in.getData(), 0, in.getLength(), StandardCharsets.UTF_8).trim();
                if (text.startsWith("WESTPLAY_TABLET:")) {
                    String portStr = text.substring("WESTPLAY_TABLET:".length()).trim();
                    return new String[]{in.getAddress().getHostAddress(), portStr};
                }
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
        ui.post(() -> {
            if (waitingOverlay != null) {
                if(dark){dark=false;brightness();}
                cluster.read(new byte[0]);
                waitingTitle.setText(title);
                waitingSubtitle.setText(subtitle);
                waitingOverlay.setVisibility(View.VISIBLE);
            }
        });
    }

    private void hideWaiting() {
        if (waitingOverlay.getVisibility() == View.VISIBLE) {
            ui.post(() -> {
                if (waitingOverlay != null) waitingOverlay.setVisibility(View.GONE);
            });
        }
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
        private Bitmap lastBmp = null;
        private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final Rect srcRect = new Rect();
        private final RectF dstRect = new RectF();
        private volatile boolean surfaceReady = false;
        private volatile int viewW = 1;
        private volatile int viewH = 1;

        // Touch / gesture state
        private boolean singleActive = false;
        private boolean pinchActive = false;
        private long lastMoveSentMs = 0;
        private float lastPinchDist = 0f;
        private float wheelAccum = 0f;

        CarPlaySurfaceView(Context ctx) {
            super(ctx);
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
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inMutable = true;
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            Bitmap decoded;
            synchronized (bmpLock) {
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
                singleActive = true;
                pinchActive = false;
                wheelAccum = 0f;
                float nx = toNormX(e.getX(0));
                float ny = toNormY(e.getY(0));
                sendInput(INPUT_DOWN, nx, ny, (short) 0);
                return true;
            }

            if (action == MotionEvent.ACTION_POINTER_DOWN && pointers == 2) {
                if (singleActive) {
                    // Release single press so pinch only zooms the map cleanly
                    sendInput(INPUT_UP, toNormX(e.getX(0)), toNormY(e.getY(0)), (short) 0);
                    singleActive = false;
                }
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
                        sendInput(INPUT_WHEEL, toNormX(cx), toNormY(cy), (short) notches);
                    }
                    return true;
                }
                if (singleActive && pointers == 1) {
                    long now = System.currentTimeMillis();
                    if (now - lastMoveSentMs >= 16) {
                        lastMoveSentMs = now;
                        sendInput(INPUT_MOVE, toNormX(e.getX(0)), toNormY(e.getY(0)), (short) 0);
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
                if (singleActive) {
                    sendInput(INPUT_UP, toNormX(e.getX(0)), toNormY(e.getY(0)), (short) 0);
                }
                singleActive = false;
                pinchActive = false;
                return true;
            }
            return super.onTouchEvent(e);
        }
    }
}
