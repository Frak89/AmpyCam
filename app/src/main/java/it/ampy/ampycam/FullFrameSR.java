package it.ampy.ampycam;

import android.app.ActivityManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapRegionDecoder;
import android.graphics.Rect;
import java.util.ArrayList;
import java.util.List;

/** Optional full-frame 2x reconstruction from registered JPEG samples. Stripe-local accumulators
 * bound working memory; unsupported cells are bilinear reference interpolation, not measurements. */
final class FullFrameSR {
    static final class Result {Bitmap bitmap;String status;float coverage;}
    private static Result skipped(String reason){Result r=new Result();r.status=reason;return r;}
    static Result reconstruct(Context c,MultiFrame.Fused f)throws Exception{return reconstruct(c,f,false);}
    static Result reconstruct(Context c,MultiFrame.Fused f,boolean zoomCrop)throws Exception{
        if(f.samples.size()<4)return skipped("needs 4 accepted frames");
        int phases=0;
        for(MultiFrame.Sample s:f.samples){
            int px=Math.floorMod((int)Math.round(s.x*2),2),py=Math.floorMod((int)Math.round(s.y*2),2);
            phases|=1<<(py*2+px);
        }
        if(Integer.bitCount(phases)<3)return skipped("insufficient subpixel phases");
        BitmapFactory.Options bounds=new BitmapFactory.Options();bounds.inJustDecodeBounds=true;
        BitmapFactory.decodeByteArray(f.reference,0,f.reference.length,bounds);
        int w=bounds.outWidth,h=bounds.outHeight;
        if(w!=f.registrationW||h!=f.registrationH||w<8||h<8)return skipped("native source mismatch");
        if(!zoomCrop&&(w!=f.sourceW||h!=f.sourceH))return skipped("native source mismatch");
        int cw=f.sourceW,ch=f.sourceH,left=(w-cw)/2,top=(h-ch)/2;
        if(cw<8||ch<8||left<0||top<0)return skipped("invalid source crop");
        long count=4L*cw*ch,bytes=4L*count;
        if(count>(zoomCrop?20_000_000L:52_000_000L))return skipped("output pixel limit");
        Runtime rt=Runtime.getRuntime();long free=rt.maxMemory()-(rt.totalMemory()-rt.freeMemory());
        ActivityManager am=(ActivityManager)c.getSystemService(Context.ACTIVITY_SERVICE);
        ActivityManager.MemoryInfo mi=new ActivityManager.MemoryInfo();if(am!=null)am.getMemoryInfo(mi);
        if(free<bytes+72L*1024*1024||(am!=null&&(mi.lowMemory||mi.availMem<bytes+160L*1024*1024)))return skipped("memory guard");
        Bitmap output=null;List<BitmapRegionDecoder> readers=new ArrayList<>();
        BitmapFactory.Options opts=new BitmapFactory.Options();opts.inPreferredConfig=Bitmap.Config.ARGB_8888;
        final int ow=cw*2,oh=ch*2,stripe=96;
        long covered=0;
        try{
            for(MultiFrame.Sample s:f.samples){
                byte[] jpeg=s.jpeg();BitmapRegionDecoder d=BitmapRegionDecoder.newInstance(jpeg,0,jpeg.length,false);
                if(d.getWidth()!=w||d.getHeight()!=h){d.recycle();return skipped("inconsistent image dimensions");}
                readers.add(d);
            }
            output=Bitmap.createBitmap(ow,oh,Bitmap.Config.ARGB_8888);
            for(int y0=0;y0<oh;y0+=stripe){FusionService.checkpoint();
                int rows=Math.min(stripe,oh-y0),n=ow*rows;
                float[] red=new float[n],green=new float[n],blue=new float[n],weight=new float[n];
                int refTop=Math.max(0,top+y0/2-2),refBottom=Math.min(h,top+(y0+rows+1)/2+3);
                int[] ref=read(readers.get(0),0,refTop,w,refBottom,opts);
                int refH=refBottom-refTop;
                for(int k=0;k<readers.size();k++){
                    MultiFrame.Sample sample=f.samples.get(k);
                    int sy0=Math.max(0,(int)Math.floor(top+y0/2.0+sample.y)-2);
                    int sy1=Math.min(h,(int)Math.ceil(top+(y0+rows)/2.0+sample.y)+2);
                    if(sy1<=sy0)continue;
                    int[] src=read(readers.get(k),0,sy0,w,sy1,opts);
                    for(int yy=sy0;yy<sy1;yy++)for(int x=0;x<w;x++){
                        double rx=x-sample.x,ry=yy-sample.y;
                        int dx=(int)Math.round((rx-left)*2),dy=(int)Math.round((ry-top)*2)-y0;
                        if(dx<0||dx>=ow||dy<0||dy>=rows)continue;
                        int color=src[(yy-sy0)*w+x],base=sample(ref,w,refH,rx,ry-refTop);
                        float diff=Math.abs(MultiFrame.y(color)-MultiFrame.y(base));
                        if(diff>22)continue;
                        float wt=1f/(1f+diff/8f);int i=dy*ow+dx;
                        red[i]+=(color>>16&255)*wt;green[i]+=(color>>8&255)*wt;blue[i]+=(color&255)*wt;weight[i]+=wt;
                    }
                }
                int[] pixels=new int[n];
                for(int y=0;y<rows;y++)for(int x=0;x<ow;x++){
                    int i=y*ow+x,base=sample(ref,w,refH,left+x*.5,top+(y0+y)*.5-refTop);
                    if(weight[i]>.01f){
                        int measured=0xff000000|Math.round(red[i]/weight[i])<<16|Math.round(green[i]/weight[i])<<8|Math.round(blue[i]/weight[i]);
                        pixels[i]=MultiFrame.blend(base,measured,.8f);covered++;
                    }else pixels[i]=base;
                }
                output.setPixels(pixels,0,ow,0,y0,ow,rows);
            }
            float coverage=covered/(float)count;
            if(coverage<.45f)return skipped("insufficient measured coverage "+coverage);
            Result r=new Result();r.bitmap=output;output=null;r.coverage=coverage;r.status="saved";return r;
        }finally{if(output!=null)output.recycle();for(BitmapRegionDecoder d:readers)d.recycle();}
    }
    private static int[] read(BitmapRegionDecoder d,int x,int y,int right,int bottom,BitmapFactory.Options opts){
        Bitmap b=d.decodeRegion(new Rect(x,y,right,bottom),opts);
        if(b==null)throw new IllegalArgumentException("SR region unavailable");
        try{int w=b.getWidth(),h=b.getHeight();if(w!=right-x||h!=bottom-y)throw new IllegalArgumentException("SR region mismatch");int[] p=new int[w*h];b.getPixels(p,0,w,0,0,w,h);return p;}finally{b.recycle();}
    }
    private static int sample(int[] a,int w,int h,double x,double y){
        x=Math.max(0,Math.min(w-1.00001,x));y=Math.max(0,Math.min(h-1.00001,y));
        if(w<2||h<2)return a[Math.min(a.length-1,Math.max(0,(int)y*w+(int)x))];
        int ix=(int)x,iy=(int)y,i=iy*w+ix;float fx=(float)(x-ix),fy=(float)(y-iy);
        return MultiFrame.blend(MultiFrame.blend(a[i],a[i+1],fx),MultiFrame.blend(a[i+w],a[i+w+1],fx),fy);
    }
}
