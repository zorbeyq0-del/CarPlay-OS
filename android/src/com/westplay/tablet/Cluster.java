package com.westplay.tablet;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.*;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.text.NumberFormat;
import org.json.*;

/** Native tablet trip computer. All state and canvas access runs on the UI thread. */
final class Cluster extends View {
    static final int WHITE=0xfff9f8ff, DIM=0xff9db3c6, GREEN=0xff50edbc,
        BLUE=0xff55dafa, GOLD=0xffffbf46, RED=0xffff706e;
    static final String NONE="—";
    static final String[] TABS={"Özet","Yolculuk","Araç","Geçmiş"};
    static final Locale TR=new Locale("tr","TR");
    final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
    final Bitmap truck,logo;
    final SharedPreferences prefs;
    final float[] trend=new float[23];
    int count,tab,page,minutes,gear;
    boolean valid,night,parking;
    float speed,rpm,fuel,range,distance,remaining,limit;
    long sampled,showUntil,lastJobAt;
    private byte[] previous;
    private final Runnable expireDelivery=()->{
        if(SystemClock.elapsedRealtime()>=showUntil && isShown())invalidate();
    };
    private final JSONObject empty=new JSONObject();
    private boolean tapCandidate;
    private final int slop=android.view.ViewConfiguration.get(getContext()).getScaledTouchSlop();
    private final Path graph=new Path();
    private final Shader graphFill=new LinearGradient(0,435,0,505,0x7055dafa,0x0055dafa,Shader.TileMode.CLAMP);
    private final Shader speedFill=new LinearGradient(-205,0,205,0,0xff388bfa,GREEN,Shader.TileMode.CLAMP);
    private final Shader warningFill=new LinearGradient(-205,0,205,0,0xff388bfa,RED,Shader.TileMode.CLAMP);
    private final float[][] ticks=new float[2][];
    private final float[] dialX=new float[8],dialY=new float[8];
    private final String[] dialLabels=new String[8];
    private final NumberFormat integer=NumberFormat.getIntegerInstance(TR);
    private final NumberFormat decimal=NumberFormat.getNumberInstance(TR);
    JSONObject data=new JSONObject(), activeJob;
    JSONArray history;
    Canvas c;
    Shader wallpaper;
    float startX,startY;
    Cluster(Context ctx){
        super(ctx);
        setClickable(true);
        setVisibility(GONE);
        BitmapFactory.Options image=new BitmapFactory.Options();
        image.inSampleSize=2;
        truck=BitmapFactory.decodeResource(getResources(),R.drawable.trip_truck,image);
        decimal.setMinimumFractionDigits(1);
        decimal.setMaximumFractionDigits(1);
        decimal.setRoundingMode(java.math.RoundingMode.HALF_UP);
        // Geometry is constant in design coordinates, even when the view resizes.
        ticks[0]=new float[63*4];ticks[1]=new float[8*4];
        int[] pos={0,0};
        for(int i=0;i<=70;i++){
            int major=i%10==0?1:0;
            double angle=Math.toRadians(144+i*3.6);
            float x=(float)Math.cos(angle),y=(float)Math.sin(angle);
            int inner=major==1?170:181;
            float[] lines=ticks[major];int at=pos[major];
            lines[at]=187*x;lines[at+1]=187*y;lines[at+2]=inner*x;lines[at+3]=inner*y;
            pos[major]+=4;
            if(major==1){
                dialX[i/10]=151*x;dialY[i/10]=151*y+6;
                dialLabels[i/10]=Integer.toString(i*2);
            }
        }
        logo=BitmapFactory.decodeResource(getResources(),R.drawable.carplay_logo);
        prefs=ctx.getSharedPreferences("trips",Context.MODE_PRIVATE);
        try{
            JSONArray saved=new JSONArray(prefs.getString("history","[]"));
            history=new JSONArray();
            for(int i=0;i<saved.length() && history.length()<50;i++){
                JSONObject row=saved.optJSONObject(i);
                if(row!=null && row.has("id"))history.put(row);
            }
        }
        catch(JSONException e){history=new JSONArray();}
        wallpaper=new RadialGradient(640,310,680,
            new int[]{0xff104453,0xff0e2232,0xff080f1a},new float[]{0,.48f,1},Shader.TileMode.CLAMP);
    }

    float n(String key){return (float)data.optDouble(key,Double.NaN);}
    String s(String key){return label(data,key,NONE);}
    static String label(JSONObject row,String key,String fallback){
        if(row.isNull(key))return fallback;
        String value=row.optString(key).trim();
        return value.isEmpty()?fallback:value;
    }
    boolean job(){return data.optBoolean("job");}
    boolean scs(){return data.has("now");}
    String num(float v,int digits,String unit){
        if(!Float.isFinite(v)||v<0)return NONE;
        return (digits==0?integer.format(Math.round(v)):decimal.format(v))+unit;
    }
    static String pct(float ratio){return ratio>=0 && ratio<=1.001f?"%"+Math.round(ratio*100):NONE;}
    static String duration(int m){
        if(m<0)return NONE;
        return m<60?m+" dk":m/60+" sa "+m%60+" dk";
    }
    static String clock(int m){
        int h=m/60%24, min=m%60;
        return (h<10?"0":"")+h+":"+(min<10?"0":"")+min;
    }
    String eta(){return valid && remaining>0?clock(minutes+Math.round(remaining)):NONE;}
    String rest(){
        if(data.isNull("rest"))return NONE;
        int m=data.optInt("rest",-1);
        return m<0?duration(Math.abs(m))+" geçti":duration(m);
    }
    String restLabel(){
        if(data.isNull("rest"))return "Mola bilgisi yok";
        return data.optInt("rest")<0?"Mola "+rest():"Molaya "+rest();
    }
    String routeKm(){if(!valid || distance<=0)return NONE;
        return distance<1?num(Math.max(1,Math.round(distance*1000)),0," m"):num(distance,0," km");}
    String routeTime(){if(!valid || remaining<=0)return NONE;
        return remaining<1?Math.max(1,Math.round(remaining*60))+" sn":duration(Math.round(remaining));}

    void read(byte[] bytes){
        long now=SystemClock.elapsedRealtime();
        // Identical telemetry still needs the 2-second graph sample and the job timeout.
        if(java.util.Arrays.equals(previous,bytes)){
            if(job() && !data.optBoolean("delivered"))lastJobAt=now;
            if(sampleTrend(now) && tab==0 && isShown())invalidate();
            return;
        }
        valid=bytes.length>=40 && bytes.length<=4096;
        JSONObject next=empty;
        if(valid){
            ByteBuffer b=ByteBuffer.wrap(bytes);
            speed=Math.abs(b.getFloat()*3.6f);rpm=b.getFloat();gear=b.getInt();
            fuel=b.getFloat();range=b.getFloat();distance=b.getFloat()/1000;
            remaining=b.getFloat()/60;limit=b.getFloat()*3.6f;
            minutes=Math.floorMod(b.getInt(),1440);
            b.get();b.get();parking=b.get()==1;
            night=b.get()==1 || minutes<360 || minutes>=1200;
            valid=speed>=0 && speed<500 && rpm>=0 && rpm<15000 && Math.abs((long)gear)<100;
            if(!Float.isFinite(remaining)||remaining>1000000)remaining=0;
            if(!Float.isFinite(distance))distance=0;
            if(!Float.isFinite(limit)||limit>500)limit=0;
            if(!Float.isFinite(fuel))fuel=Float.NaN;
            if(!Float.isFinite(range))range=0;
            if(valid && bytes.length>40 && bytes.length<=4096){
                // Compare just the JSON tail. Speed and RPM usually change much faster.
                boolean same=previous!=null && previous.length==bytes.length && this.data!=empty;
                for(int i=40;same && i<bytes.length;i++)same=previous[i]==bytes[i];
                if(same)next=data;
                else try{
                    next=new JSONObject(new String(bytes,40,bytes.length-40,StandardCharsets.UTF_8));
                }catch(JSONException ignored){} // Basic gauges still work without the extension.
            }
        }
        data=next;
        if(previous==null || previous.length!=bytes.length)previous=bytes.clone();
        else System.arraycopy(bytes,0,previous,0,bytes.length);
        if(!scs() || !Float.isFinite(n("avg"))){count=0;sampled=0;}
        if(!valid)showUntil=0;
        // Keep the last job for a short reconnect, never indefinitely.
        if(now-lastJobAt>5000)activeJob=null;
        if(scs()){
            sampleTrend(now);
            if(data.optBoolean("delivered"))saveDelivery(now);
            else if(job()){activeJob=data;lastJobAt=now;showUntil=0;}
        }
        if(isShown())invalidate();
    }

    private boolean sampleTrend(long now){
        if(!scs() || (count!=0 && now-sampled<2000))return false;
        float value=n("avg")*100;
        if(!Float.isFinite(value) || value<=0)return false;
        sampled=now;
        if(count==trend.length)System.arraycopy(trend,1,trend,0,--count);
        trend[count++]=value;
        return true;
    }

    // Delivery flags can repeat on every sample. Keep one entry per result across reconnects.
    void saveDelivery(long now){
        int end=data.optInt("end");
        if(end<=0)return;
        String id=end+"/"+data.optLong("paid")+"/"+data.optDouble("km");
        for(int i=0;i<history.length();i++){
            JSONObject row=history.optJSONObject(i);
            if(row!=null && id.equals(row.optString("id")))return;
        }
        // SCS may clear the job before publishing the delivery event.
        JSONObject src=activeJob!=null && now-lastJobAt<=5000 &&
            (data.optInt("start")==0 || data.optInt("start")==activeJob.optInt("start"))?activeJob:data;
        try{
            JSONObject row=new JSONObject();
            row.put("id",id);
            for(String key:new String[]{"from","to","cargo","start","deadline"})row.put(key,src.opt(key));
            for(String key:new String[]{"end","paid","xp","km","finalDamage"})row.put(key,data.opt(key));
            JSONArray next=new JSONArray().put(row);
            for(int i=0;i<history.length() && next.length()<50;i++){
                JSONObject prior=history.optJSONObject(i);
                if(prior!=null)next.put(prior);
            }
            history=next;
            prefs.edit().putString("history",next.toString()).apply();
            page=0;showUntil=now+15000;activeJob=null;
            removeCallbacks(expireDelivery);
            postDelayed(expireDelivery,15010);
        }catch(JSONException ignored){}
    }

    @Override public boolean onTouchEvent(MotionEvent e){
        float scale=scale();
        float x=(e.getX()-getWidth()/2f)/scale+640,y=(e.getY()-getHeight()/2f)/scale+360;
        int action=e.getActionMasked();
        if(action==MotionEvent.ACTION_DOWN){startX=x;startY=y;tapCandidate=true;}
        if(action==MotionEvent.ACTION_CANCEL || e.getPointerCount()>1 ||
                Math.hypot(x-startX,y-startY)*scale>slop)tapCandidate=false;
        if(action==MotionEvent.ACTION_UP && tapCandidate){
            tapCandidate=false;
            if(y>=610 && y<=720 && x>=148 && x<1132){
                tab=(int)((x-148)/246);
                page=0;showUntil=0;
                animate().cancel();setTranslationX(0);setAlpha(.76f);animate().alpha(1).setDuration(165).start();
            }else if(tab==3 && y>523 && y<610){
                if(x<420 && page>0)page--;
                else if(x>860 && (page+1)*5<history.length())page++;
            }
            performClick();invalidate();
        }
        return true;
    }
    @Override public boolean performClick(){super.performClick();return true;}

    void fill(int color){p.setShader(null);p.setColor(color);p.setStyle(Paint.Style.FILL);}
    void stroke(int color,float width){
        fill(color);p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(width);
        p.setStrokeCap(Paint.Cap.ROUND);p.setStrokeJoin(Paint.Join.ROUND);
    }
    void rect(float x,float y,float w,float h,float r,int color){
        fill(color);c.drawRoundRect(x,y,x+w,y+h,r,r,p);
    }
    void glass(float x,float y,float w,float h){
        fill(WHITE);
        p.setShader(new LinearGradient(x,y,x+w,y+h,0xea162c3c,0xdc101d2a,Shader.TileMode.CLAMP));
        c.drawRoundRect(x,y,x+w,y+h,24,24,p);
        stroke(0x354a94a8,1.2f);c.drawRoundRect(x,y,x+w,y+h,24,24,p);
    }
    void text(String str,float x,float y,float size,int color,float width,boolean bold){
        fill(color);p.setTypeface(bold?Typeface.DEFAULT_BOLD:Typeface.DEFAULT);p.setTextSize(size);
        p.setTextAlign(Paint.Align.CENTER);
        float measured=p.measureText(str);
        if(measured>width){
            p.setTextSize(Math.max(14,size*width/measured));
            if(p.measureText(str)>width){
                int end=p.breakText(str,true,Math.max(0,width-p.measureText("…")),null);
                if(end>0 && Character.isHighSurrogate(str.charAt(end-1)))end--;
                str=str.substring(0,end)+"…";
            }
        }
        c.drawText(str,x,y,p);
    }
    void title(String v,float x,float y,float width){text(v,x,y,27,WHITE,width,true);}
    void pair(String label,String value,float x,float y,float width){
        text(value,x,y,39,WHITE,width,true);
        text(label,x,y+32,22,DIM,width,false);
    }
    void line(float x,float y,float x2,float y2,int color,float width){
        stroke(color,width);c.drawLine(x,y,x2,y2,p);
    }
    void dot(float x,float y,float r,int color){fill(color);c.drawCircle(x,y,r,p);}
    void vehicle(float x,float y,float w){
        float h=w*truck.getHeight()/truck.getWidth();
        fill(WHITE);c.drawBitmap(truck,null,new RectF(x,y-h/2,x+w,y+h/2),p);
    }
    float scale(){return Math.min(getWidth()/1280f,getHeight()/720f);}
    void left(String str,float x,float y,float size,int color,float width,boolean bold){
        p.setTypeface(bold?Typeface.DEFAULT_BOLD:Typeface.DEFAULT);p.setTextSize(size);
        text(str,x+Math.min(p.measureText(str),width)/2,y,size,color,width,bold);
    }
    void section(String label,float x,float y){
        rect(x,y-15,4,16,2,GREEN);
        left(label,x+14,y,17,DIM,270,true);
    }
    static final int EDGE=0x304c879a, TRACK=0xff233b4b;
    @Override protected void onDraw(Canvas canvas){
        c=canvas;c.save();
        float k=scale();
        c.translate(getWidth()/2f,getHeight()/2f);
        c.scale(k,k);c.translate(-640,-360);
        fill(WHITE);p.setShader(wallpaper);c.drawPaint(p);
        fill(WHITE);c.drawBitmap(logo,null,new RectF(36,22,84,70),p);
        left("CarPlay OS",100,55,28,WHITE,165,true);
        line(270,30,270,61,EDGE,2);
        left("Yol Bilgisayarı",290,54,23,DIM,220,false);
        boolean delivered=SystemClock.elapsedRealtime()<showUntil && history.length()>0;
        String status=!valid?"Bağlantı bekleniyor":delivered?"Teslim edildi":!scs()?"Temel veriler":job()?"Seferde":"Serbest sürüş";
        text(status,988,54,21,WHITE,220,false);
        dot(971-p.measureText(status)/2,47,6,scs()?GREEN:GOLD);
        line(1114,30,1114,61,EDGE,2);
        text(valid?clock(minutes):"--:--",1185,56,29,WHITE,111,true);
        line(36,90,1244,90,EDGE,1.5f);
        if(tab==3)historyPage();
        else if(!valid){
            title("Araç verisi bekleniyor…",640,344,1000);
            text("WestPlay ve oyun bağlantısını kontrol et.",640,389,22,DIM,960,false);
        }else if(tab==2)vehiclePage();
        else if(tab==1)tripPage();
        else if(delivered)deliveryPage(history.optJSONObject(0));
        else summary();
        navigation();
        c.restore();c=null;
    }
    void navigation(){
        rect(148,617,984,82,41,0xff132331);
        stroke(0x403c7188,1.5f);c.drawRoundRect(148,617,1132,699,41,41,p);
        for(int i=0;i<4;i++){
            float x=148+i*246;
            boolean selected=i==tab;
            int color=selected?0xff042527:DIM;
            if(selected){
                fill(WHITE);
                p.setShader(new LinearGradient(x,622,x+235,688,0xff62f3c4,0xff5edbeb,Shader.TileMode.CLAMP));
                c.drawRoundRect(x+7,624,x+239,692,34,34,p);
            }
            c.save();c.translate(x+64,658);stroke(color,2.6f);
            if(i==0){
                c.drawArc(-15,-13,15,17,150,240,false,p);
                line(0,3,8,-6,color,3);dot(0,3,3,color);
            }else if(i==1){
                c.drawCircle(-10,10,4,p);c.drawCircle(10,-10,4,p);
                Path route=new Path();route.moveTo(-6,10);route.lineTo(6,10);
                route.cubicTo(13,10,13,0,6,0);route.lineTo(-6,0);
                route.cubicTo(-13,0,-13,-10,-6,-10);route.lineTo(6,-10);c.drawPath(route,p);
            }else if(i==2){
                c.drawRoundRect(-16,-10,3,6,2,2,p);c.drawRoundRect(3,-5,15,6,2,2,p);
                dot(-9,9,4,color);dot(10,9,4,color);
            }else{
                c.drawCircle(0,0,13,p);line(0,-7,0,0,color,2.5f);line(0,0,6,4,color,2.5f);
            }
            c.restore();text(TABS[i],x+145,666,23,color,126,selected);
        }
    }
    void itinerary(){
        section("ROTA",44,145);
        if(job()){
            line(61,190,61,320,TRACK,5);
            if(n("planned")>0 && distance>0){
                float y=190+130*Math.max(0,1-distance/n("planned"));
                line(61,190,61,y,GREEN,5);dot(61,y,12,0x4450edbc);dot(61,y,7,GREEN);
            }
            dot(61,190,8,WHITE);dot(61,190,4,0xff152433);
            rect(53,312,16,16,3,WHITE);
            left(s("from"),90,204,31,WHITE,280,true);
            left(s("fromFirm"),90,234,20,DIM,280,false);
            left(s("to"),90,314,35,WHITE,280,true);
            left(s("toFirm"),90,344,20,DIM,280,false);
        }else{
            left(scs()?"Serbest sürüş":"Navigasyon",44,223,33,WHITE,317,true);
            left(scs()?"Aktif teslimat yok":"Sefer için SCS v12 gerekli",44,264,21,DIM,324,false);
        }
        line(44,377,361,377,EDGE,2);
        left(routeKm(),44,438,38,WHITE,145,true);
        left(routeTime(),214,438,38,WHITE,155,true);
        left("Kalan yol",44,469,19,DIM,160,false);
        left("Kalan süre",214,469,19,DIM,155,false);
        left("Varış",44,536,20,DIM,120,false);
        left(eta(),44,574,32,WHITE,144,true);
        if(job() && n("deadline")>0 && remaining>0){
            int slack=data.optInt("deadline")-data.optInt("now")-Math.round(remaining);
            rect(186,532,182,45,14,slack>=0?0x1b50edbc:0x2aff7366);
            text(slack==0?"Zamanında":duration(Math.abs(slack))+(slack>0?" erken":" geç"),277,561,19,slack>=0?GREEN:RED,164,true);
        }
    }
    void gauge(){
        int color=limit>0 && speed>limit+1?RED:GREEN;
        c.save();c.translate(640,345);
        float arc=252*Math.min(speed/140,1);
        stroke(TRACK,14);c.drawArc(-210,-210,210,210,144,252,false,p);
        if(arc>0){
            stroke(color,14);p.setShader(color==RED?warningFill:speedFill);
            c.drawArc(-210,-210,210,210,144,arc,false,p);
        }
        int lit=Math.min(71,1+(int)(speed/2));
        int majorLit=(lit+9)/10;
        for(int kind=0;kind<2;kind++){
            int split=4*(kind==1?majorLit:lit-majorLit);
            float[] lines=ticks[kind];
            stroke(WHITE,kind==1?3:1.5f);
            if(split>0)c.drawLines(lines,0,split,p);
            p.setColor(0xff577384);
            if(split<lines.length)c.drawLines(lines,split,lines.length-split,p);
        }
        for(int i=0;i<8;i++)text(dialLabels[i],dialX[i],dialY[i],16,DIM,40,true);
        c.save();c.rotate(234+arc);dot(0,-210,11,WHITE);dot(0,-210,6,color);c.restore();
        if(limit>0){
            dot(0,-92,30,WHITE);stroke(0xffed4045,5);c.drawCircle(0,-92,26,p);
            text(num(limit,0,""),0,-84,23,Color.BLACK,42,true);
        }
        text(num(speed,0,""),0,43,127,color==RED?RED:WHITE,247,true);
        text("km/sa",0,83,24,DIM,120,false);
        rect(-132,127,264,51,20,0x9b142938);
        text(gear<0?"R"+(-gear):gear==0?"N":"D"+gear,-82,161,25,GREEN,80,true);
        line(-38,139,-38,167,0x446d91a6,2);
        text(num(rpm,0," dev/dk"),45,160,21,WHITE,154,false);
        text(parking?"Park freni":restLabel(),0,222,21,parking?GOLD:DIM,400,false);
        c.restore();
    }
    void summary(){
        itinerary();gauge();
        section("YAKIT VE MENZİL",916,145);
        left(range>0?num(range,0," km"):NONE,916,211,48,WHITE,316,true);
        float level=n("capacity")>0?Math.min(1,Math.max(0,fuel/n("capacity"))):Float.NaN;
        if(!Float.isFinite(level))left("Kapasite bilinmiyor",916,254,19,DIM,314,false);
        else for(int i=0;i<30;i++)rect(916+i*10.8f,236,7,23,3,i<level*30?(level<.15f?GOLD:GREEN):TRACK);
        left(num(fuel,0," L")+"   "+(Float.isNaN(level)?"":pct(level)),916,294,20,WHITE,158,true);
        if(range>0 && distance>0)
            text(range>=distance?"Menzil yeterli":"Yakıt gerekli",1155,294,18,range>=distance?GREEN:GOLD,160,false);
        line(916,325,1236,325,EDGE,2);
        section("ORT. TÜKETİM",916,369);
        left(n("avg")>0?num(n("avg")*100,1," L/100 km"):NONE,916,418,31,WHITE,315,true);
        consumption();
        line(916,517,1236,517,EDGE,2);
        left(job()?s("cargo"):scs()?s("brand")+" "+s("model"):"Araç",916,550,21,WHITE,315,true);
        left(job()?num(n("mass")/1000,1," t"):num(n("odo"),0," km"),916,580,19,DIM,164,false);
        if(job())text(data.isNull("damage")?"Hasar —":pct(n("damage"))+" hasar",1159,580,20,data.isNull("damage")?DIM:n("damage")>0?GOLD:GREEN,145,true);
    }
    void consumption(){
        if(count<1){left("Veri bekleniyor",916,482,18,DIM,300,false);return;}
        float max=1;
        for(int i=0;i<count;i++)max=Math.max(max,trend[i]);
        Path curve=graph;curve.rewind();
        float last=0;
        for(int i=0;i<count;i++){
            float x=920+(trend.length-count+i)*14;
            float y=502-66*trend[i]/max;
            if(i==0)curve.moveTo(x,y);else curve.cubicTo(x-7,last,x-7,y,x,y);
            last=y;
        }
        stroke(BLUE,3);c.drawPath(curve,p);
        curve.lineTo(1228,505);curve.lineTo(920+(trend.length-count)*14,505);curve.close();
        fill(WHITE);p.setShader(graphFill);
        c.drawPath(curve,p);dot(1228,last,5,BLUE);
    }
    void tripPage(){
        itinerary();
        glass(408,120,836,269);
        left(job()?s("cargo"):"Sefer bilgileri",443,166,26,WHITE,520,true);
        text(job()?num(n("mass")/1000,1," t")+"   ·   "+pct(n("damage"))+" hasar":NONE,
            1098,166,21,GREEN,245,true);
        vehicle(533,280,586);
        int elapsed=job() && n("start")>0?data.optInt("now")-data.optInt("start"):-1;
        String[] labels={"Yolda","Teslim süresi","Planlanan yol",data.optInt("rest")<0?"Mola":"Molaya kalan","Ort. tüketim","Oyun saati"};
        String[] values={duration(elapsed),job() && n("deadline")>0?duration(data.optInt("deadline")-data.optInt("now")):NONE,
            job() && n("planned")>0?num(n("planned"),0," km"):NONE,rest(),n("avg")>0?num(n("avg")*100,1," L/100 km"):NONE,clock(minutes)};
        for(int i=0;i<6;i++){
            int x=550+i%3*274,y=451+i/3*96;
            text(values[i],x,y,30,WHITE,245,true);
            text(labels[i],x,y+29,19,DIM,246,false);
        }
    }
    void vehiclePage(){
        glass(16,114,690,321);
        title(scs()?s("brand")+" "+s("model"):"Araç göstergeleri",361,151,650);
        vehicle(65,252,592);
        pair("Devir",num(rpm,0,""),143,391,197);
        pair("Vites",gear<0?"R"+(-gear):gear==0?"N":String.valueOf(gear),361,391,185);
        pair("Kilometre",num(n("odo"),0,""),575,391,224);
        glass(722,114,542,321);
        title("Parça aşınması",993,149,500);
        String[] parts={"Motor","Şanzıman","Kabin","Şasi","Lastikler"};
        String[] keys={"engine","gearbox","cabin","chassis","wheels"};
        for(int i=0;i<parts.length;i++){
            float v=n(keys[i]);int y=198+52*i;
            text(parts[i],818,y,21,WHITE,145,false);
            line(910,y-7,1152,y-7,0x35ffffff,10);
            int color=v>.3?RED:v>.1?GOLD:GREEN;
            if(v>0 && v<=1)line(910,y-7,910+242*v,y-7,color,10);
            text(pct(v),1209,y,21,color,84,true);
        }
        String[] labels={"Hava basıncı","AdBlue","Akü","Soğutma suyu"};
        String[] values={num(n("air")*.0689476f,1," bar"),n("adCap")>0?pct(n("ad")/n("adCap")):NONE,
            num(n("volt"),1," V"),num(n("temp"),0," °C")};
        for(int i=0;i<4;i++){
            glass(16+i*316,454,300,133);pair(labels[i],values[i],166+i*316,515,276);
        }
    }

    String cities(JSONObject row){
        String from=label(row,"from",""),to=label(row,"to","");
        return from.isEmpty() && to.isEmpty()?"Teslimat":from+"  →  "+to;
    }
    void deliveryPage(JSONObject row){
        glass(16,113,1248,479);
        text("✓  Teslim edildi",640,179,38,GREEN,1140,true);
        text(cities(row),640,249,48,WHITE,1160,true);
        text(label(row,"cargo",NONE),640,297,26,DIM,1090,false);
        text(row.optLong("paid")+" €    ·    "+row.optInt("xp")+" XP",640,398,57,GREEN,1120,true);
        pair("Mesafe",num((float)row.optDouble("km"),1," km"),230,503,370);
        pair("Yük hasarı",pct((float)row.optDouble("finalDamage")),640,503,370);
        pair("Süre",row.optInt("start")>0?duration(row.optInt("end")-row.optInt("start")):NONE,1050,503,370);
    }
    void historyPage(){
        glass(16,113,1248,479);
        if(history.length()==0){
            title("Henüz teslimat yok",640,369,1060);
            text("SCS v12 bağlıyken tamamladığın son 50 teslimat bu tablette saklanır.",640,422,24,DIM,1140,false);
            return;
        }
        for(int i=0;i<5;i++){
            JSONObject row=history.optJSONObject(page*5+i);
            if(row==null)break;
            int y=152+i*81;
            text(cities(row),313,y,25,WHITE,531,true);
            text(label(row,"cargo",NONE),313,y+30,19,DIM,510,false);
            text(num((float)row.optDouble("km"),1," km"),676,y+10,23,WHITE,203,true);
            text(pct((float)row.optDouble("finalDamage"))+" hasar",875,y+10,21,DIM,187,false);
            text(row.optLong("paid")+" €",1114,y,27,GREEN,238,true);
            text(row.optInt("xp")+" XP",1114,y+30,19,DIM,221,false);
            line(49,y+56,1231,y+56,0x44ffffff,1);
        }
        if(page>0)title("‹  Önceki",185,564,300);
        if((page+1)*5<history.length())title("Sonraki  ›",1095,564,300);
        text((page+1)+" / "+((history.length()+4)/5),640,564,21,DIM,260,false);
    }
}
