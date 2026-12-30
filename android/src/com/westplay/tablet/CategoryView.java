package com.westplay.tablet;

import android.animation.*;
import android.content.*;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.*;
import android.os.Build;
import android.util.TypedValue;
import android.view.*;
import android.view.animation.PathInterpolator;
import android.widget.*;

final class CategoryView extends FrameLayout {
    interface Content { void fill(CategoryView view,int tab); }
    private static final String[] NAMES={"Bağlantı","Görüntü","Kontroller","Kurulum","Hakkında"};
    private static final int[] COLORS={0xff93e5ef,0xffb3bcff,0xff9aead7,0xffffd7ab,0xffdbc2ff};
    private static final int INK=0xff142e49,BLUE=0xff1262ca;
    private final FrameLayout grid,host;
    private final View cursor;
    private final TextView[] links=new TextView[NAMES.length];
    private final Content content;
    private final ConnectionView connection;
    private final GradientDrawable gradient=new GradientDrawable();
    private final PathInterpolator curve=new PathInterpolator(.22f,.76f,.24f,1f);
    private LinearLayout rows;
    private int active=-1,tone=COLORS[0];
    private ValueAnimator color;
    private final Runnable close;

    CategoryView(Context ctx, ConnectionView home,Content content,Runnable close){
        super(ctx);
        this.content=content;this.connection=home;this.close=close;
        setClickable(true);
        setBackground(gradient);
        gradient.setOrientation(GradientDrawable.Orientation.TL_BR);
        paintTone(tone);
        grid=new FrameLayout(ctx);
        addView(grid,new LayoutParams(1280,720,Gravity.CENTER));
        grid.setClipChildren(false);
        View side=new View(ctx);
        side.setBackground(glass(0xbfffffff,34));
        put(grid,side,28,28,280,664);
        ImageView logo=new ImageView(ctx);logo.setImageResource(R.drawable.carplay_logo);
        put(grid,logo,53,65,60,60);
        put(grid,text("CarPlay OS",27,INK,true),127,55,170,53);
        put(grid,text("2.4.0  BETA",16,0xff56718b,true),129,96,156,32);
        cursor=new View(ctx);cursor.setBackground(glass(Color.WHITE,21));
        cursor.setElevation(5);
        put(grid,cursor,43,174,250,69);
        for(int i=0;i<NAMES.length;i++){
            final int index=i;
            TextView v=links[i]=text(NAMES[i],24,INK,true);
            v.setPadding(21,0,0,0);
            v.setTranslationZ(6);
            v.setBackground(new RippleDrawable(ColorStateList.valueOf(0x302b8be7),null,glass(Color.WHITE,21)));
            v.setFocusable(true);
            v.setOnClickListener(b->select(index));
            put(grid,v,43,174+i*81,250,69);
        }
        TextView bottom=text(close==null?"Android tablet":"CarPlay’e dön",21,close==null?0xff526e89:BLUE,true);
        bottom.setGravity(Gravity.CENTER);
        if(close!=null){
            bottom.setBackground(glass(0xceffffff,21));
            bottom.setOnClickListener(v->close.run());
        }
        put(grid,bottom,44,601,248,65);
        host=new FrameLayout(ctx);
        put(grid,host,321,28,939,664);
        select(home==null?1:0);
    }
    private void paintTone(int tint){
        tone=tint;
        gradient.setColors(new int[]{0xffd4edff,0xfff5fbff,tint});
    }
    private static void put(FrameLayout parent,View v,int x,int y,int w,int h){
        LayoutParams p=new LayoutParams(w,h);
        p.leftMargin=x;p.topMargin=y;
        parent.addView(v,p);
    }
    private static GradientDrawable glass(int fill,int r){
        GradientDrawable g=new GradientDrawable();
        g.setColor(fill);g.setCornerRadius(r);g.setStroke(2,0xeaffffff);return g;
    }
    private TextView text(String s,int size,int color,boolean strong){
        TextView t=new TextView(getContext());
        t.setText(s);t.setTextColor(color);t.setGravity(Gravity.CENTER_VERTICAL);
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX,size);
        t.setTypeface(Typeface.create(strong?"sans-serif-medium":"sans-serif",Typeface.NORMAL));
        return t;
    }
    @Override protected void onMeasure(int w,int h){
        super.onMeasure(w,h);
        float s=Math.min(getMeasuredWidth()/1280f,getMeasuredHeight()/720f);
        grid.setScaleX(s);grid.setScaleY(s);
    }
    void update(String title,String body){connection.update(title,body);}
    boolean home(){
        if(active==0)return false;
        select(0);return true;
    }
    void dismiss(){if(close!=null)close.run();else select(0);}
    void select(int n){
        if(active==n)return;
        boolean animate=active>=0 && ValueAnimator.areAnimatorsEnabled();
        active=n;
        for(int i=0;i<links.length;i++){
            links[i].setSelected(n==i);
            links[i].setTextColor(n==i?BLUE:0xff415872);
        }
        cursor.animate().cancel();
        cursor.animate().translationY(81*n).setDuration(animate?365:0).setInterpolator(curve).start();
        if(color!=null)color.cancel();
        if(animate){
            color=ValueAnimator.ofArgb(tone,COLORS[n]);
            color.setDuration(540);
            color.addUpdateListener(v->paintTone((int)v.getAnimatedValue()));
            color.start();
        }else paintTone(COLORS[n]);
        View old=host.getChildCount()==0?null:host.getChildAt(host.getChildCount()-1);
        while(host.getChildCount()>1)host.removeViewAt(0);
        if(old!=null){
            old.animate().cancel();
            old.setClickable(true);
            old.animate().alpha(0).setStartDelay(0).setDuration(animate?125:0).withEndAction(()->host.removeView(old)).start();
        }
        View page;
        if(n==0 && connection!=null){
            connection.animate().cancel();
            if(connection.getParent()!=null)host.removeView(connection);
            page=connection;
        }else{
            FrameLayout pane=new FrameLayout(getContext());
            TextView heading=text(NAMES[n],47,INK,true);
            put(pane,heading,36,17,800,84);
            ScrollView scroll=new ScrollView(getContext());
            rows=new LinearLayout(getContext());rows.setOrientation(LinearLayout.VERTICAL);
            scroll.addView(rows);
            put(pane,scroll,36,120,540,524);
            content.fill(this,n);
            ImageView preview=new ImageView(getContext());
            preview.setImageResource(n==1 || n==2?R.drawable.trip_preview:R.drawable.carplay_logo);
            boolean wide=n==1 || n==2;
            int width=wide?301:170;
            if(wide){preview.setBackground(glass(0xff142943,18));preview.setPadding(8,8,8,8);}
            preview.setRotation(n==2?5:-5);
            preview.setElevation(10);
            put(pane,preview,751-width/2,228,width,wide?176:170);
            TextView note=text(new String[]{"PC bağlantısı","Ekran önizlemesi","Yol bilgisayarı","Tablet kurulumu","CarPlay OS  2.4.0"}[n],20,0xff496580,true);
            note.setGravity(Gravity.CENTER);
            put(pane,note,594,437,314,54);
            if(animate){
                enter(heading,125);enter(scroll,210);enter(preview,105);enter(note,200);
            }
            page=pane;
        }
        host.addView(page,new LayoutParams(-1,-1));
        page.setAlpha(1f);
        if(page==connection && animate)enter(page,135);
    }
    private void enter(View v,int delay){
        v.setAlpha(0);v.setTranslationY(18);
        v.animate().alpha(1).translationY(0).setInterpolator(curve).setStartDelay(delay).setDuration(385).start();
        if(Build.VERSION.SDK_INT>=31){
            ValueAnimator focus=ValueAnimator.ofFloat(9,0);
            focus.setStartDelay(delay);focus.setDuration(330);
            focus.addUpdateListener(a->{
                float r=(float)a.getAnimatedValue();
                v.setRenderEffect(r<.5f?null:RenderEffect.createBlurEffect(r,r,Shader.TileMode.CLAMP));
            });
            focus.start();
        }
    }
    void row(View v,int h){
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,h);
        p.bottomMargin=13;rows.addView(v,p);
    }
    TextView note(String description){
        TextView t=text(description,23,0xff38536e,false);
        t.setLineSpacing(2,1.1f);t.setPadding(21,17,21,17);
        t.setBackground(glass(0x9cffffff,22));row(t,-2);return t;
    }
    void action(String label,Runnable onTap){
        TextView t=text(label,23,BLUE,true);
        t.setPadding(22,0,18,0);
        t.setBackground(new RippleDrawable(ColorStateList.valueOf(0x302b8be7),glass(0xd5ffffff,20),null));
        t.setFocusable(true);t.setOnClickListener(v->onTap.run());row(t,72);
    }
    void toggle(String label,boolean checked,java.util.function.Consumer<Boolean> handler){
        Switch sw=new Switch(new ContextThemeWrapper(getContext(),android.R.style.Theme_Material_Light));
        sw.setText(label);sw.setTextColor(INK);sw.setTextSize(TypedValue.COMPLEX_UNIT_PX,22);
        sw.setChecked(checked);sw.setBackground(glass(0xbfffffff,20));sw.setPadding(20,11,20,11);
        sw.setMinHeight(75);sw.setSwitchPadding(12);
        sw.setOnCheckedChangeListener((v,b)->handler.accept(b));row(sw,-2);
    }
    @Override protected void onDetachedFromWindow(){
        if(color!=null)color.cancel();
        super.onDetachedFromWindow();
    }
}