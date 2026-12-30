package com.westplay.tablet;

import android.media.MediaCodec;
import android.media.MediaFormat;
import android.view.Surface;
import android.view.TextureView;

final class VideoDecoder implements AutoCloseable {
    private final Surface surface;
    private final MediaCodec codec;
    private final Thread output;
    private volatile boolean stop, broken;
    private volatile long lastOutput;
    VideoDecoder(TextureView view, java.util.function.BooleanSupplier covered) throws Exception {
        if(!view.isAvailable()) throw new IllegalStateException("Yüzey hazır değil");
        surface=new Surface(view.getSurfaceTexture());
        MediaCodec opened=null;
        try {
            opened=MediaCodec.createDecoderByType("video/avc");
            MediaFormat format=MediaFormat.createVideoFormat("video/avc",1280,720);
            format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE,1024*1024);
            opened.configure(format,surface,null,0);
            opened.start();
            codec=opened;
        } catch(Exception e){
            if(opened!=null)opened.release();
            surface.release();throw e;
        }
        output=new Thread(()->{
            MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
            try {
                long lastRendered=0;
                while(!stop){
                    int i=codec.dequeueOutputBuffer(info,20000);
                    if(i>=0){
                        // Decode all reference frames, but limit surface updates under the dashboard.
                        long now=System.nanoTime();
                        boolean render=!covered.getAsBoolean() || lastRendered==0 || now-lastRendered>=200_000_000L;
                        codec.releaseOutputBuffer(i,render);
                        if(render)lastRendered=now;
                        lastOutput=now;
                    }
                }
            } catch(RuntimeException e){broken=true;}
        },"wp-video");
        output.start();
    }
    private long lastInput;
    void feed(byte[] data,int len){
        long now=System.nanoTime();
        if(broken || (lastInput!=0 && now-lastInput<500000000L && now-lastOutput>2000000000L))
            throw new IllegalStateException("Çözücü yanıt vermedi");
        if(lastInput==0 || now-lastInput>=500000000L)lastOutput=now;
        lastInput=now;
        int i=codec.dequeueInputBuffer(100000);
        if(i<0)throw new IllegalStateException("Çözücü dolu");
        java.nio.ByteBuffer in=codec.getInputBuffer(i);
        in.clear();in.put(data,0,len);
        codec.queueInputBuffer(i,0,len,now/1000,0);
    }
    public void close(){
        stop=true;
        try {output.join(200);}catch(InterruptedException ignored){}
        try {codec.release();}finally{surface.release();}
    }
}
