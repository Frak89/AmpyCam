package it.ampy.ampycam;
import android.graphics.Bitmap;
/** Interactive accumulation: only near-static frames, discard on motion/zoom. Not ray tracing. */
final class ProgressiveDetail {
    int samples, generation=-1,w,h;
    private int[] previous,accumulated;
    Bitmap add(Bitmap b,int gen){
        int bw=b.getWidth(),bh=b.getHeight();int[] now=new int[bw*bh];b.getPixels(now,0,bw,0,0,bw,bh);
        if(previous==null||w!=bw||h!=bh||gen!=generation){w=bw;h=bh;generation=gen;previous=now;accumulated=now.clone();samples=1;return null;}
        double error=0;int n=0;
        for(int i=0;i<now.length;i+=7){error+=Math.abs(MultiFrame.y(now[i])-MultiFrame.y(previous[i]));n++;}
        previous=now;
        if(error/Math.max(1,n)>5.5){accumulated=now.clone();samples=1;return null;}
        samples=Math.min(8,samples+1);float t=1f/samples;
        for(int i=0;i<now.length;i++){
            if(Math.abs(MultiFrame.y(now[i])-MultiFrame.y(accumulated[i]))>15)accumulated[i]=now[i];
            else accumulated[i]=MultiFrame.blend(accumulated[i],now[i],t);
        }
        return samples>=3?Bitmap.createBitmap(accumulated,w,h,Bitmap.Config.ARGB_8888):null;
    }
}
