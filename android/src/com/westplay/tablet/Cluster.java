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
import org.json.*;

/** Native tablet trip computer. All state and canvas access runs on the UI thread. */
final class Cluster extends View {
    static final int WHITE=0xfff9f8ff, DIM=0xffccc4e7, GREEN=0xff66fca0,
        BLUE=0xff52ceff, GOLD=0xffffbf46, RED=0xffff706e;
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
    long sampled,showUntil;
    JSONObject data=new JSONObject(), activeJob;
    JSONArray history;
    Canvas c;
    Shader wallpaper;
    float startX,startY;
    Cluster(Context ctx){
        super(ctx);
        setClickable(true);
        setVisibility(GONE);
        truck=BitmapFactory.decodeResource(getResources(),R.drawable.trip_truck);
        logo=BitmapFactory.decodeResource(getResources(),R.drawable.carplay_logo);
        prefs=ctx.getSharedPreferences("trips",Context.MODE_PRIVATE);
        try{history=new JSONArray(prefs.getString("history","[]"));}
        catch(JSONException e){history=new JSONArray();}
        wallpaper=new LinearGradient(290,0,1080,810,
            new int[]{0xff090f30,0xff231740,0xff552042,0xffb24027},null,Shader.TileMode.CLAMP);
    }

    float n(String key){return (float)data.optDouble(key,Double.NaN);}
    String s(String key){String v=data.optString(key);return v.isEmpty()?NONE:v;}
    boolean job(){return data.optBoolean("job");}
    boolean scs(){return data.has("now");}
    static String num(float v,int digits,String unit){
        if(!Float.isFinite(v)||v<0)return NONE;
        return String.format(TR,"%,."+digits+"f",v)+unit;
    }
    static String pct(float ratio){return ratio>=0 && ratio<=1.001f?"%"+Math.round(ratio*100):NONE;}
    static String duration(int m){
        if(m<0)return NONE;
        return m<60?m+" dk":m/60+" sa "+m%60+" dk";
    }
    static String clock(int m){return String.format(TR,"%02d:%02d",m/60%24,m%60);}
    String eta(){return valid && remaining>0?clock(minutes+Math.round(remaining)):NONE;}
    String rest(){return duration(data.optInt("rest",-1));}
    String routeKm(){return valid && distance>0?num(distance,0," km"):NONE;}
    String routeTime(){return valid && remaining>0?duration(Math.round(remaining)):NONE;}

    void read(byte[] bytes){
        valid=bytes.length>=40;
        data=new JSONObject();
        if(valid){
            ByteBuffer b=ByteBuffer.wrap(bytes);
            speed=Math.abs(b.getFloat()*3.6f);rpm=b.getFloat();gear=b.getInt();
            fuel=b.getFloat();range=b.getFloat();distance=b.getFloat()/1000;
            remaining=b.getFloat()/60;limit=b.getFloat()*3.6f;
            minutes=Math.floorMod(b.getInt(),1440);
            b.get();b.get();parking=b.get()==1;
            night=b.get()==1 || minutes<360 || minutes>=1200;
            valid=speed>=0 && speed<500 && rpm>=0 && rpm<15000 && Math.abs((long)gear)<100;
            if(valid && bytes.length>40){
                try{data=new JSONObject(new String(bytes,40,bytes.length-40,StandardCharsets.UTF_8));}
                catch(JSONException ignored){} // Basic gauges still work without the extension.
            }
        }
        if(!scs()){count=0;activeJob=null;}
        if(!valid)showUntil=0;
        if(scs()){
            long now=SystemClock.elapsedRealtime();
            if(now-sampled>=2000 && n("avg")>0){
                sampled=now;
                if(count==trend.length)System.arraycopy(trend,1,trend,0,--count);
                trend[count++]=n("avg")*100;
            }
            if(data.optBoolean("delivered"))saveDelivery(now);
            else if(job()){activeJob=data;showUntil=0;}
            else activeJob=null;
        }
        if(isShown())invalidate();
    }

    // Delivery flags can repeat on every sample. Keep one entry per result across reconnects.
    void saveDelivery(long now){
        int end=data.optInt("end");
        if(end<=0)return;
        String id=end+"/"+data.optLong("paid")+"/"+data.optDouble("km");
        for(int i=0;i<history.length();i++)if(id.equals(history.optJSONObject(i).optString("id")))return;
        JSONObject src=activeJob!=null?activeJob:data;
        try{
            JSONObject row=new JSONObject();
            row.put("id",id);
            for(String key:new String[]{"from","to","cargo","start","deadline"})row.put(key,src.opt(key));
            for(String key:new String[]{"end","paid","xp","km","finalDamage"})row.put(key,data.opt(key));
            JSONArray next=new JSONArray().put(row);
            for(int i=0;i<Math.min(49,history.length());i++)next.put(history.get(i));
            history=next;
            prefs.edit().putString("history",next.toString()).apply();
            page=0;showUntil=now+15000;activeJob=null;
        }catch(JSONException ignored){}
    }

    @Override public boolean onTouchEvent(MotionEvent e){
        float x=e.getX()*1280/getWidth(),y=e.getY()*720/getHeight();
        if(e.getActionMasked()==MotionEvent.ACTION_DOWN){startX=x;startY=y;}
        if(e.getActionMasked()==MotionEvent.ACTION_UP && Math.hypot(x-startX,y-startY)<30){
            if(y<98 && x>=706 && x<1266){
                tab=(int)((x-706)/140);
                page=0;showUntil=0;
                animate().cancel();setTranslationX(0);setAlpha(.76f);animate().alpha(1).setDuration(165).start();
            }else if(tab==3 && y>622){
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
        p.setShader(new LinearGradient(x,y,x+w,y+h,0x20ebf4ff,0x170d061e,Shader.TileMode.CLAMP));
        c.drawRoundRect(x,y,x+w,y+h,24,24,p);
        stroke(0x55dbc8ff,1.2f);c.drawRoundRect(x,y,x+w,y+h,24,24,p);
    }
    void text(String str,float x,float y,float size,int color,float width,boolean bold){
        fill(color);p.setTypeface(bold?Typeface.DEFAULT_BOLD:Typeface.DEFAULT);p.setTextSize(size);
        p.setTextAlign(Paint.Align.CENTER);
        if(p.measureText(str)>width)p.setTextSize(Math.max(14,size*width/p.measureText(str)));
        if(p.measureText(str)>width)str=str.substring(0,p.breakText(str,true,width-17,null))+"…";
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
    @Override protected void onDraw(Canvas canvas){
        c=canvas;
        c.save();c.scale(getWidth()/1280f,getHeight()/720f);
        fill(WHITE);p.setShader(wallpaper);c.drawRect(0,0,1280,720,p);
        fill(WHITE);c.drawBitmap(logo,null,new RectF(16,15,84,83),p);
        text("Yol Bilgisayarı",244,61,39,WHITE,290,true);
        boolean delivered=SystemClock.elapsedRealtime()<showUntil && history.length()>0;
        String status=!valid?"Bağlantı bekleniyor":delivered?"Teslim edildi":!scs()?"Temel veriler":job()?"Seferde":"Serbest sürüş";
        text(status,546,58,24,WHITE,228,false);
        dot(526-p.measureText(status)/2,49,7,scs()?GREEN:GOLD);
        rect(706,20,560,58,22,0x24ffffff);
        rect(710+tab*140,24,132,50,19,0x666f69bc);
        stroke(0x88efebff,1);c.drawRoundRect(710+tab*140,24,842+tab*140,74,19,19,p);
        for(int i=0;i<4;i++)text(TABS[i],776+i*140,58,24,WHITE,127,tab==i);
        if(tab==3)historyPage();
        else if(!valid){glass(16,103,1248,597);title("Araç verisi bekleniyor…",640,408,1000);}
        else if(tab==2)vehiclePage();
        else if(tab==1)tripPage();
        else if(delivered)deliveryPage(history.optJSONObject(0));
        else summary();
        c.restore();c=null;
    }
    void route(){
        glass(16,103,714,297);
        if(job()){
            text(s("from"),162,158,34,WHITE,250,true);
            text(s("fromFirm"),162,191,22,DIM,247,false);
            text(s("to"),584,158,34,WHITE,250,true);
            text(s("toFirm"),584,191,22,DIM,247,false);
            int slack=data.optInt("deadline")-data.optInt("now")-Math.round(remaining);
            if(n("deadline")>0 && remaining>0)
                text(duration(Math.abs(slack))+(slack>=0?" erken":" geç"),373,176,21,slack>=0?GREEN:RED,171,true);
        }else{
            title(scs()?"Serbest sürüş":"Navigasyon",373,157,640);
            text(scs()?"Aktif teslimat yok":"Sefer ayrıntıları için SCS SDK Plugin v12 gerekir",373,195,21,DIM,650,false);
        }
        line(62,240,686,240,0x47ffffff,11);
        if(job() && n("planned")>0 && distance>0 && Float.isFinite(distance)){
            float at=62+624*Math.max(0,1-distance/n("planned"));
            line(62,240,at,240,BLUE,11);
            dot(at,240,21,WHITE);rect(at-13,232,15,12,2,0xff212347);
            rect(at+3,235,9,9,2,0xff212347);dot(at-8,246,3,0xff212347);dot(at+7,246,3,0xff212347);
        }
        dot(62,240,12,WHITE);dot(62,240,8,0xff242044);
        line(686,226,686,255,WHITE,3);
        for(int i=0;i<4;i++)for(int k=0;k<3;k++)if((i+k)%2==0)rect(686+i*6,226+k*6,6,6,0,WHITE);
        pair("Kalan mesafe",routeKm(),139,334,210);
        pair("Kalan süre",routeTime(),373,334,210);
        pair("Varış",eta(),607,334,210);
        for(int x:new int[]{256,490})line(x,303,x,366,0x77ffffff,1);
    }
    void heading(String label,int x,int y,int icon){
        c.save();c.translate(x,y-10);
        stroke(WHITE,2.8f);
        Path shape=new Path();
        switch(icon){
            case 0: // box
                shape.moveTo(-14,-7);shape.lineTo(0,-14);shape.lineTo(14,-7);
                shape.lineTo(14,7);shape.lineTo(0,14);shape.lineTo(-14,7);shape.close();
                shape.moveTo(-14,-7);shape.lineTo(0,0);shape.lineTo(14,-7);
                shape.moveTo(0,0);shape.lineTo(0,14);shape.moveTo(-7,-10);shape.lineTo(7,-3);break;
            case 1: // pump
                c.drawRoundRect(-12,-13,4,13,2,2,p);c.drawLine(-11,-2,3,-2,p);
                shape.moveTo(-15,13);shape.lineTo(7,13);shape.moveTo(4,1);
                shape.cubicTo(10,0,5,11,11,10);shape.lineTo(13,9);shape.lineTo(13,-6);
                shape.lineTo(8,-11);break;
            case 2: // steering wheel
                c.drawCircle(0,0,14,p);c.drawCircle(0,0,3,p);
                shape.moveTo(-13,-3);shape.quadTo(0,-8,13,-3);
                shape.moveTo(0,4);shape.lineTo(0,14);break;
            case 3: // leaf
                shape.moveTo(-9,8);shape.cubicTo(-18,-10,6,-11,14,-14);
                shape.cubicTo(14,1,8,16,-9,8);shape.moveTo(-14,14);
                shape.quadTo(-8,4,5,-5);break;
        }
        c.drawPath(shape,p);c.restore();
        p.setTypeface(Typeface.DEFAULT_BOLD);p.setTextSize(27);
        float w=p.measureText(label);title(label,x+29+w/2,y,w+2);
    }
    void summary(){
        route();
        glass(747,103,517,297);
        heading(job()?"Yük durumu":"Araç",784,146,0);
        vehicle(770,231,470);
        text(job()?s("cargo"):scs()?s("brand")+" "+s("model"):"SCS verisi bekleniyor",907,345,25,WHITE,293,true);
        text(job()?num(n("mass")/1000,1," t"):num(rpm,0," dev/dk"),907,377,21,DIM,280,false);
        text(job()?pct(n("damage"))+" hasar":parking?"Park freni":"Vites "+gear,1154,362,25,
            n("damage")>0 && job()?GOLD:GREEN,188,true);

        glass(16,417,405,283);glass(437,417,406,283);glass(859,417,405,283);
        heading("Yakıt ve menzil",53,459,1);
        stroke(0x35ffffff,19);c.drawArc(80,486,358,764,180,180,false,p);
        if(n("capacity")>0 && fuel>0){
            stroke(GREEN,19);c.drawArc(80,486,358,764,180,180*Math.min(1,fuel/n("capacity")),false,p);
        }
        text(range>0?num(range,0," km"):NONE,219,594,39,WHITE,251,true);
        text(num(fuel,0," L"),219,631,25,DIM,245,false);
        String reach=range>0 && distance>0?(range>=distance?"Menzil yeterli":"Yakıt molası gerekli"):"";
        text(reach,219,676,19,range>=distance?GREEN:GOLD,370,false);

        heading("Sürüş",475,459,2);
        text(num(speed,0,""),543,556,72,limit>0 && speed>limit+1?RED:WHITE,160,true);
        text("km/sa",543,588,20,DIM,150,false);
        dot(737,539,51,WHITE);stroke(0xffef3b43,9);c.drawCircle(737,539,44,p);
        text(limit>0?num(limit,0,""):NONE,737,552,36,Color.BLACK,76,true);
        line(466,610,814,610,0x65ffffff,1);
        line(478,645,478,664,BLUE,5);line(478,657,521,657,BLUE,5);
        line(521,650,521,664,BLUE,5);dot(488,648,4,BLUE);rect(495,644,26,10,4,BLUE);
        text("Molaya "+rest(),677,659,26,WHITE,275,true);

        heading("Tüketim",897,459,3);
        text(n("avg")>0?num(n("avg")*100,1," L/100 km"):NONE,1062,531,42,WHITE,370,true);
        float max=1;
        for(int i=0;i<count;i++)max=Math.max(max,trend[i]);
        for(int i=0;i<count;i++){
            float h=98*trend[i]/max;
            rect(883+(trend.length-count+i)*15.7f,662-h,11,h,6,trend[i]>40?GOLD:GREEN);
        }
        text(count>0?"Ortalama tüketim geçmişi":"Tüketim verisi bekleniyor",1062,688,16,DIM,360,false);
    }

    void tripPage(){
        route();
        glass(747,103,517,297);
        title("Sefer süresi",1005,157,470);
        int elapsed=job() && n("start")>0?data.optInt("now")-data.optInt("start"):-1;
        pair("Yolda",duration(elapsed),1005,238,470);
        pair("Teslim süresi",job() && n("deadline")>0?duration(data.optInt("deadline")-data.optInt("now")):NONE,1005,332,470);
        String[] labels={"Planlanan yol","Oyun saati","Molaya kalan","Yük ağırlığı","Yük hasarı","Ort. tüketim"};
        String[] values={job() && n("planned")>0?num(n("planned"),0," km"):NONE,clock(minutes),rest(),
            job()?num(n("mass")/1000,1," t"):NONE,job()?pct(n("damage")):NONE,n("avg")>0?num(n("avg")*100,1," L/100 km"):NONE};
        for(int i=0;i<6;i++){
            int x=16+i%3*421,y=417+i/3*150;
            glass(x,y,405,133);pair(labels[i],values[i],x+202,y+64,376);
        }
    }

    void vehiclePage(){
        glass(16,103,690,355);
        title(scs()?s("brand")+" "+s("model"):"Araç göstergeleri",361,151,650);
        vehicle(65,252,592);
        pair("Devir",num(rpm,0,""),143,391,197);
        pair("Vites",gear<0?"R"+(-gear):gear==0?"N":String.valueOf(gear),361,391,185);
        pair("Kilometre",num(n("odo"),0,""),575,391,224);
        glass(722,103,542,355);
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
            glass(16+i*316,475,300,225);pair(labels[i],values[i],166+i*316,590,276);
        }
    }

    String cities(JSONObject row){
        String from=row.optString("from"),to=row.optString("to");
        return from.isEmpty() && to.isEmpty()?"Teslimat":from+"  →  "+to;
    }
    void deliveryPage(JSONObject row){
        glass(16,103,1248,597);
        text("✓  Teslim edildi",640,190,38,GREEN,1140,true);
        text(cities(row),640,282,48,WHITE,1160,true);
        text(row.optString("cargo"),640,331,26,DIM,1090,false);
        text(row.optLong("paid")+" €    ·    "+row.optInt("xp")+" XP",640,438,57,GREEN,1120,true);
        pair("Mesafe",num((float)row.optDouble("km"),1," km"),230,570,370);
        pair("Yük hasarı",pct((float)row.optDouble("finalDamage")),640,570,370);
        pair("Süre",row.optInt("start")>0?duration(row.optInt("end")-row.optInt("start")):NONE,1050,570,370);
    }
    void historyPage(){
        glass(16,103,1248,597);
        if(history.length()==0){
            title("Henüz teslimat yok",640,369,1060);
            text("SCS v12 bağlıyken tamamladığın son 50 teslimat bu tablette saklanır.",640,422,24,DIM,1140,false);
            return;
        }
        for(int i=0;i<5;i++){
            JSONObject row=history.optJSONObject(page*5+i);
            if(row==null)break;
            int y=164+i*101;
            text(cities(row),313,y,25,WHITE,531,true);
            text(row.optString("cargo"),313,y+30,19,DIM,510,false);
            text(num((float)row.optDouble("km"),1," km"),676,y+10,23,WHITE,203,true);
            text(pct((float)row.optDouble("finalDamage"))+" hasar",875,y+10,21,DIM,187,false);
            text(row.optLong("paid")+" €",1114,y,27,GREEN,238,true);
            text(row.optInt("xp")+" XP",1114,y+30,19,DIM,221,false);
            line(49,y+56,1231,y+56,0x44ffffff,1);
        }
        if(page>0)title("‹  Önceki",185,674,300);
        if((page+1)*5<history.length())title("Sonraki  ›",1095,674,300);
        text((page+1)+" / "+((history.length()+4)/5),640,674,21,DIM,260,false);
    }
}
