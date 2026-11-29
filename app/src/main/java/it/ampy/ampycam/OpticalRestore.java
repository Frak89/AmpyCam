package it.ampy.ampycam;

import android.graphics.Bitmap;

/** Conservative single-step inverse blur approximation and luma-gated chroma filtering.
 * No generated text, no claim of recovering frequencies absent from the source. */
final class OpticalRestore {
    private static float y(int c){return .299f*(c>>16&255)+.587f*(c>>8&255)+.114f*(c&255);}
    private static int clamp(float v){return Math.max(0,Math.min(255,Math.round(v)));}
    static Bitmap apply(Bitmap src,int iso,float zoom,ImageSaver.Opts opts){
        if(opts.nativeAafe&&NativeAafe.available){
            Bitmap result=null;
            try{
                int w=src.getWidth(),h=src.getHeight();if(w<3||h<3)return src;
                result=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
                final int stripe=192;int[] a=new int[w*(Math.min(h,stripe)+2)],b=new int[a.length];
                int threads=opts.performance==2?Math.min(6,Runtime.getRuntime().availableProcessors()):opts.performance==1?3:1;
                for(int y=0;y<h;y+=stripe){
                    FusionService.checkpoint();int end=Math.min(h,y+stripe),start=Math.max(0,y-1),stop=Math.min(h,end+1),n=stop-start;
                    src.getPixels(a,0,w,0,start,w,n);
                    if(!NativeAafe.opticalNative(a,b,w,n,iso,threads,FusionService::checkpoint))throw new IllegalStateException("Native optical unavailable");
                    result.setPixels(b,(y-start)*w,w,0,y,w,end-y);
                }
                opts.opticalEngine="Rust native";Bitmap out=result;result=null;return out;
            }catch(RuntimeException|LinkageError|OutOfMemoryError ex){
                if(ex instanceof FusionService.Cancelled)throw (FusionService.Cancelled)ex;
                android.util.Log.w("AmpyCam3","Native optical fallback",ex);
            }finally{if(result!=null)result.recycle();}
        }
        opts.opticalEngine="Java fallback";return apply(src,iso,zoom);
    }
    static Bitmap apply(Bitmap src,int iso,float zoom){
        int w=src.getWidth(),h=src.getHeight();if(w<3||h<3)return src;
        Bitmap dst=null;
        try{
            dst=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
            int[] a=new int[w],b=new int[w],c=new int[w],o=new int[w];float[] ya=new float[w],yb=new float[w],yc=new float[w];
            src.getPixels(a,0,w,0,0,w,1);src.getPixels(b,0,w,0,1,w,1);dst.setPixels(a,0,w,0,0,w,1);for(int i=0;i<w;i++){ya[i]=y(a[i]);yb[i]=y(b[i]);}
            float strength=iso>=1600?.16f:iso>=800?.22f:.30f;
            float chroma=iso>=800?.36f:.16f;
            for(int j=1;j<h-1;j++){if((j&31)==0)FusionService.checkpoint();
                src.getPixels(c,0,w,0,j+1,w,1);for(int i=0;i<w;i++)yc[i]=y(c[i]);o[0]=b[0];o[w-1]=b[w-1];
                for(int i=1;i<w-1;i++){
                    int center=b[i];float l=yb[i],l1=ya[i],l2=yc[i],l3=yb[i-1],l4=yb[i+1];
                    float avg=(l1+l2+l3+l4)*.25f,d=l-avg;
                    float edge=Math.max(Math.abs(l1-l2),Math.abs(l3-l4));
                    float add=(edge>5&&Math.abs(d)>1.4f)?Math.max(-5,Math.min(5,d*strength)):0;
                    float r=center>>16&255,g=center>>8&255,bl=center&255;
                    float rr=0,gg=0,bb=0,sum=0;
                    for(int k=0;k<4;k++){
                        int q=k==0?a[i]:k==1?c[i]:k==2?b[i-1]:b[i+1];float ql=k==0?l1:k==1?l2:k==2?l3:l4,wt=Math.max(0,1-Math.abs(ql-l)/12f);
                        rr+=((q>>16&255)-ql)*wt;gg+=((q>>8&255)-ql)*wt;bb+=((q&255)-ql)*wt;sum+=wt;
                    }
                    if(sum>.25f){r+=chroma*(rr/sum-(r-l));g+=chroma*(gg/sum-(g-l));bl+=chroma*(bb/sum-(bl-l));}
                    o[i]=0xff000000|clamp(r+add)<<16|clamp(g+add)<<8|clamp(bl+add);
                }
                dst.setPixels(o,0,w,0,j,w,1);int[] swap=a;a=b;b=c;c=swap;float[] sy=ya;ya=yb;yb=yc;yc=sy;
            }
            dst.setPixels(b,0,w,0,h-1,w,1);Bitmap result=dst;dst=null;return result;
        }catch(RuntimeException|OutOfMemoryError e){if(e instanceof FusionService.Cancelled)throw (FusionService.Cancelled)e;android.util.Log.w("AmpyCam2","Optical restore fallback",e);return src;}
        finally{if(dst!=null)dst.recycle();}
    }
}
