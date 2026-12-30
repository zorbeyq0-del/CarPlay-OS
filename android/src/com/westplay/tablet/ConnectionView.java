package com.westplay.tablet;

import android.animation.ObjectAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.*;
import android.util.TypedValue;
import android.view.*;
import android.widget.*;

/** Landscape connection screen. Scale a common grid to keep the controls clear of cutouts. */
final class ConnectionView extends FrameLayout {
    private static final int INK=0xff112c48, BLUE=0xff1268cb;
    private final TextView brand,version,status,title,detail,help,scan,manual,usb;
    private final ImageView logo;
    private final View dot;
    private final ObjectAnimator pulse;
    private float scale,ox,oy;
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Bitmap mark;
    private int screenW,screenH;
    private boolean cableMode;
    private final Icon cableIcon=new Icon(3,BLUE);

    ConnectionView(Context context, Runnable find, Runnable ip, Runnable cable, Runnable guide) {
        super(context);
        setWillNotDraw(false);
        setClickable(true);
        mark=BitmapFactory.decodeResource(getResources(),R.drawable.carplay_logo);
        logo=new ImageView(context);
        logo.setImageBitmap(mark);
        addView(logo);
        brand=label("CarPlay OS",INK,true);
        version=label("2.4.0",0xff426789,true);
        version.setGravity(Gravity.CENTER);
        help=button("Nasıl bağlanırım?",0,guide);
        status=label("TABLET BAĞLANTISI",BLUE,true);
        status.setLetterSpacing(.09f);
        dot=new View(context);
        addView(dot);
        pulse=ObjectAnimator.ofFloat(dot,"alpha",1f,.32f,1f);
        pulse.setDuration(1650);
        pulse.setRepeatCount(ObjectAnimator.INFINITE);
        title=label("Bilgisayar aranıyor…",INK,true);
        title.setSingleLine(true);
        title.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        detail=label("PC’de CarPlay OS’u açıp köprüyü başlat.\nİki cihaz da aynı Wi-Fi ağına bağlı olmalı.",0xff405d78,false);
        detail.setLineSpacing(0,1.21f);
        scan=button("Otomatik bul",1,find);
        manual=button("IP ile bağlan",2,ip);
        usb=button("USB modu",3,cable);
    }

    void update(String heading,String body){
        boolean cable="USB bekleniyor…".equals(heading);
        if(cableMode!=cable){cableMode=cable;invalidate();}
        if(!title.getText().equals(heading))title.setText(heading);
        if(!detail.getText().equals(body))detail.setText(body);
    }
    @Override public void onVisibilityAggregated(boolean visible){
        super.onVisibilityAggregated(visible);
        if(pulse==null)return;
        if(visible && android.animation.ValueAnimator.areAnimatorsEnabled())pulse.start();
        else {pulse.cancel();dot.setAlpha(1);}
    }
    @Override protected void onDetachedFromWindow(){pulse.cancel();super.onDetachedFromWindow();}

    private TextView label(String text,int color,boolean bold){
        TextView v=new TextView(getContext());
        v.setText(text);
        v.setTextColor(color);
        v.setTypeface(Typeface.create(bold?"sans-serif-medium":"sans-serif",Typeface.NORMAL));
        v.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
        v.setIncludeFontPadding(false);
        addView(v);
        return v;
    }
    private TextView button(String text,int icon,Runnable command){
        TextView v=label(text,icon==1?Color.WHITE:INK,true);
        v.setSingleLine(true);
        v.setGravity(Gravity.CENTER);
        v.setFocusable(true);
        v.setOnClickListener(b->command.run());
        v.setOnTouchListener((b,e)->{
            int a=e.getActionMasked();
            if(a==MotionEvent.ACTION_DOWN || a==MotionEvent.ACTION_UP || a==MotionEvent.ACTION_CANCEL){
                float size=a==MotionEvent.ACTION_DOWN?.965f:1f;
                b.animate().scaleX(size).scaleY(size).setDuration(115).start();
            }
            return false;
        });
        return v;
    }
    private int px(float n){return Math.round(scale*n);}
    private void position(View v,int x,int y,int w,int h,int font){
        if(font>0)((TextView)v).setTextSize(TypedValue.COMPLEX_UNIT_PX,px(font));
        LayoutParams lp=(LayoutParams)v.getLayoutParams();
        lp.width=px(w);lp.height=px(h);
        lp.leftMargin=Math.round(ox)+px(x);lp.topMargin=Math.round(oy)+px(y);
    }
    private GradientDrawable glass(int a,int b,int r){
        GradientDrawable g=new GradientDrawable(GradientDrawable.Orientation.TL_BR,new int[]{a,b});
        g.setCornerRadius(px(r));
        g.setStroke(Math.max(1,px(1.5f)),0xdfffffff);
        return g;
    }
    private void style(TextView v,int kind,int w){
        boolean main=kind==1;
        GradientDrawable bg=main?glass(0xff136af1,0xff079bc8,24):glass(0xf9ffffff,0x99f5fcff,24);
        v.setBackground(new RippleDrawable(ColorStateList.valueOf(main?0x48ffffff:0x332576ec),bg,null));
        v.setElevation(px(kind==0?3:7));
        if(android.os.Build.VERSION.SDK_INT>=28){
            v.setOutlineAmbientShadowColor(0xff24649a);
            v.setOutlineSpotShadowColor(0xff195894);
        }
        int size=px(kind==0?22:29);
        Icon icon=new Icon(kind,main?Color.WHITE:kind==0?INK:BLUE);
        icon.setBounds(0,0,size,size);
        v.setCompoundDrawables(icon,null,null,null);
        int gap=px(kind==0?9:14);
        v.setCompoundDrawablePadding(gap);
        int side=Math.max(0,(px(w)-size-gap-(int)Math.ceil(v.getPaint().measureText(v.getText().toString())))/2-2);
        v.setPadding(side,0,side,0);
    }
    @Override protected void onMeasure(int width,int height){
        int w=MeasureSpec.getSize(width),h=MeasureSpec.getSize(height);
        if(w!=screenW || h!=screenH){
            screenW=w;screenH=h;
            scale=Math.min(w/1200f,h/660f);
            ox=(w-scale*1200)/2;oy=(h-scale*660)/2;
            logo.setVisibility(GONE);
            brand.setText("Bağlantı");position(brand,72,36,470,84,58);
            version.setVisibility(GONE);
            version.setBackground(glass(0x9bffffff,0x65ffffff,13));
            position(help,861,46,267,65,23);
            position(dot,132,226,14,14,0);
            dot.setBackground(glass(0xff14bafa,0xff1561ef,9));
            position(status,161,215,415,36,18);
            position(title,128,261,602,76,52);
            title.setAutoSizeTextTypeUniformWithConfiguration(Math.max(1,px(27)),Math.max(2,px(52)),1,TypedValue.COMPLEX_UNIT_PX);
            position(detail,131,345,570,102,25);
            position(scan,72,526,340,90,26);
            position(manual,430,526,340,90,26);
            position(usb,788,526,340,90,26);
            style(help,0,267);style(scan,1,340);style(manual,2,340);style(usb,3,340);
        }
        super.onMeasure(width,height);
    }

    private static final class Icon extends Drawable {
        final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        final int kind;
        Icon(int k,int color){
            kind=k;p.setColor(color);p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);p.setStrokeJoin(Paint.Join.ROUND);p.setStrokeWidth(1.9f);
        }
        @Override public void draw(Canvas c){
            c.save();c.translate(getBounds().left,getBounds().top);
            c.scale(getBounds().width()/24f,getBounds().height()/24f);
            if(kind==0){
                c.drawCircle(12,12,10,p);
                Path q=new Path();q.moveTo(9,9);q.cubicTo(9,4,18,6,14,11);q.lineTo(12,13);q.lineTo(12,14);
                c.drawPath(q,p);c.drawPoint(12,17,p);
            }else if(kind==1){
                c.drawCircle(10,10,7.5f,p);c.drawLine(15.5f,15.5f,22,22,p);
            }else if(kind==2){
                c.drawRoundRect(2,3,22,17,3,3,p);c.drawLine(12,17,12,21,p);c.drawLine(8,21,16,21,p);
            }else{
                c.drawRoundRect(6,7,18,17,3,3,p);c.drawRect(8,2,16,7,p);
                c.drawLine(12,17,12,22,p);c.drawLine(10,12,14,12,p);
            }
            c.restore();
        }
        @Override public int getOpacity(){return PixelFormat.TRANSLUCENT;}
        @Override public void setAlpha(int a){p.setAlpha(a);}
        @Override public void setColorFilter(ColorFilter cf){p.setColorFilter(cf);}
    }

    private void glow(Canvas c,float x,float y,float r,int color){
        paint.setShader(new RadialGradient(x,y,r,color,color&0xffffff,Shader.TileMode.CLAMP));
        c.drawCircle(x,y,r,paint);
        paint.setShader(null);
    }
    private void box(Canvas c,float x,float y,float w,float h,float r,int a,int b){
        paint.setShader(new LinearGradient(x,y,x+w,y+h,a,b,Shader.TileMode.CLAMP));
        c.drawRoundRect(x,y,x+w,y+h,r,r,paint);
        paint.setShader(null);
    }
    private void rim(Canvas c,float x,float y,float w,float h,float r,int color,float stroke){
        paint.setStyle(Paint.Style.STROKE);paint.setColor(color);paint.setStrokeWidth(stroke);
        c.drawRoundRect(x,y,x+w,y+h,r,r,paint);paint.setStyle(Paint.Style.FILL);
    }
    private void display(Canvas c,int w,int h,boolean tablet){
        box(c,1,13,w,h,23,0x22375ab5,0x1c26739d);
        box(c,0,4,w,h,23,0xffbbd0ee,0xff689bd7);
        box(c,0,0,w,h,23,0xffffffff,0xffc2e8ff);
        rim(c,0,0,w,h,23,0xffffffff,2);
        c.save();
        Path screen=new Path();
        screen.addRoundRect(8,8,w-8,h-8,16,16,Path.Direction.CW);
        c.clipPath(screen);
        box(c,0,0,w,h,0,0xff4655e8,0xff48e7ee);
        glow(c,w*.76f,0,h*.93f,0xff93fff1);
        Path wave=new Path();
        wave.moveTo(0,h*.8f);wave.cubicTo(w*.38f,h*.92f,w*.48f,h*.04f,w,h*.34f);
        wave.lineTo(w,h);wave.lineTo(0,h);wave.close();
        paint.setShader(new LinearGradient(0,0,0,h,0xff9dfffb,0xff1651dc,Shader.TileMode.CLAMP));
        c.drawPath(wave,paint);paint.setShader(null);
        wave.reset();wave.moveTo(0,h*.42f);wave.cubicTo(w*.47f,h*.35f,w*.55f,h*1.24f,w,h*.52f);
        wave.lineTo(w,h);wave.lineTo(0,h);wave.close();
        paint.setShader(new LinearGradient(0,0,w,h,0xff96eaff,0xff3649ce,Shader.TileMode.CLAMP));
        c.drawPath(wave,paint);paint.setShader(null);
        if(tablet){
            paint.setFilterBitmap(true);
            c.drawBitmap(mark,null,new RectF(w/2f-30,h/2f-30,w/2f+30,h/2f+30),paint);
        }
        c.restore();
    }
    @Override protected void onDraw(Canvas c){
        super.onDraw(c);
        paint.setAlpha(255);
        c.save();c.translate(ox,oy);c.scale(scale,scale);
        box(c,75,165,1050,339,40,0x0c296391,0x19296391);
        box(c,72,150,1056,344,40,0xe8ffffff,0x88f4fcff);
        rim(c,72,150,1056,344,40,0xe0ffffff,2);
        glow(c,139,233,22,0x55208aff);
        glow(c,901,330,237,0x501baeff);
        c.save();c.translate(885,413);c.scale(1,.15f);glow(c,0,0,197,0x903267a8);c.restore();
        c.save();c.translate(764,216);c.rotate(-5,125,88);
        box(c,100,148,53,51,8,0xff81a9da,0xfffbffff);
        box(c,66,195,120,11,6,0xffffffff,0xff8cbae3);
        display(c,253,163,false);
        c.restore();
        c.save();c.translate(907,310);c.rotate(7,82,57);display(c,168,117,true);c.restore();
        c.save();c.translate(754,296);
        box(c,-39,-34,78,78,27,0x331374bb,0x111374bb);
        box(c,-39,-39,78,78,27,0xffffffff,0xffdcf6ff);
        rim(c,-39,-39,78,78,27,0xffffffff,2);
        if(cableMode){
            cableIcon.setBounds(-24,-24,24,24);
            cableIcon.draw(c);
            c.restore();c.restore();
            return;
        }
        paint.setColor(BLUE);paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(5);
        paint.setStrokeCap(Paint.Cap.ROUND);
        for(int r:new int[]{17,28})c.drawArc(-r,14-r,r,14+r,225,90,false,paint);
        paint.setStyle(Paint.Style.FILL);c.drawCircle(0,12,4,paint);
        c.restore();c.restore();
    }
}
