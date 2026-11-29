package it.ampy.ampycam;

import android.content.Context;
import android.graphics.Bitmap;
import android.os.Build;
import org.tensorflow.lite.Interpreter;
import org.tensorflow.lite.nnapi.NnApiDelegate;
import java.io.InputStream;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Conservative local detail restoration: measured edges, bounded neural luminance residual, CPU fallback. */
final class LocalDetail {
    private static final int TILE=64, HALO=4, STEP=TILE-2*HALO;
    private static float y(int c) { return ((c>>16&255)*.299f+(c>>8&255)*.587f+(c&255)*.114f); }
    private static int clamp(float v) { return Math.max(0,Math.min(255,Math.round(v))); }
    private static int shift(int c,float d) { return 0xff000000 | clamp((c>>16&255)+d)<<16 | clamp((c>>8&255)+d)<<8 | clamp((c&255)+d); }
    static float guide(Bitmap b,float ax,float ay) {
        int w=b.getWidth(),h=b.getHeight(),r=Math.max(2,Math.min(w,h)/6);
        int cx=Math.round(ax*(w-1)),cy=Math.round(ay*(h-1));
        int[] a=new int[w*h]; b.getPixels(a,0,w,0,0,w,h);
        double sum=0; int n=0;
        for(int j=Math.max(1,cy-r);j<Math.min(h-1,cy+r);j++)
            for(int i=Math.max(1,cx-r);i<Math.min(w-1,cx+r);i++){
                int k=j*w+i;
                sum+=Math.hypot(y(a[k+1])-y(a[k-1]),y(a[k+w])-y(a[k-w])); n++;
            }
        return n==0?0:(float)Math.min(100, 100*(1-Math.exp(-sum/n/32)));
    }
    static Bitmap restore(Context c,Bitmap source,ImageSaver.Opts o) {
        int w=source.getWidth(),h=source.getHeight();
        float cropZoom=o.preCropped?1f:o.extraZoom;
        int cw=Math.max(1,Math.round(w/cropZoom)),ch=Math.max(1,Math.round(h/cropZoom));
        Bitmap crop=Bitmap.createBitmap(source,(w-cw)/2,(h-ch)/2,cw,ch);
        if(crop!=source)source.recycle();
        float s=Math.min(1f,768f/Math.max(cw,ch));
        int ww=Math.max(1,Math.round(cw*s)),hh=Math.max(1,Math.round(ch*s));
        // Never replace a high-resolution crop with a smaller neural working image.
        Bitmap work=crop;
        // All resolutions enter the neural stage. Small zoom crops may be pre-enlarged.
        if(Math.max(cw,ch)<1024){
            float pre=Math.max(1f,Math.min(2f,1024f/Math.max(cw,ch)));
            ww=Math.max(1,Math.round(cw*pre));hh=Math.max(1,Math.round(ch*pre));
            work=Bitmap.createScaledBitmap(crop,ww,hh,true);if(work!=crop)crop.recycle();
        }
        o.detailBefore=edgeEnergy(work);
        Bitmap reference=work;
        // Independent GPU reference branch on small crops only; large photographs use bounded sequential processing.
        java.util.concurrent.FutureTask<Bitmap> gpuTask=null;
        if((long)work.getWidth()*work.getHeight()<=1_500_000L){
            final Bitmap input=work;gpuTask=new java.util.concurrent.FutureTask<>(()->VulkanDetail.resize(c,input,input.getWidth(),input.getHeight()));
            new Thread(gpuTask,"AmpyCam-GPU-reference").start();
        }
        Bitmap restored=neural(c,work,o);
        Bitmap gpuReference=null;
        if(gpuTask!=null){try{gpuReference=gpuTask.get();}catch(Exception ex){android.util.Log.w("AmpyCam2","GPU reference fallback",ex);}}
        if(gpuReference!=null){
            Bitmap combined=combine(reference,restored,gpuReference);gpuReference.recycle();
            if(combined!=restored&&restored!=reference)restored.recycle();restored=combined;
            o.gpuMode="parallel reference";o.detailBackend+= " + Vulkan reference";
        }
        float restoredEdges=edgeEnergy(restored);
        if(restored!=reference&&o.detailBefore>0.1f&&restoredEdges<o.detailBefore*.94f){
            blendReference(reference,restored,.40f);o.qualityDecision="reference blend";
        }else o.qualityDecision="accepted";
        o.detailAfter=edgeEnergy(restored);
        if(restored!=reference){reference.recycle();work=restored;}
        float targetScale=o.preCropped?(Math.max(1f,3072f/Math.max(w,h))):Math.min(1f,3072f/Math.max(w,h));
        int tw=Math.max(1,Math.round(w*targetScale));
        int th=Math.max(1,Math.round(h*targetScale));
        tw=Math.max(tw,work.getWidth()); th=Math.max(th,work.getHeight());
        ImageSaver.progress(o,88);
        if(tw==work.getWidth()&&th==work.getHeight()){
            if("parallel reference".equals(o.gpuMode))return work;
            // Avoid a redundant interpolation pass at native size. The neural feedback is the final stage.
            if(o.neuralTiles>0){o.gpuMode="native detail preserved";return work;}
        }
        Bitmap up=VulkanDetail.resize(c,work,tw,th);
        if(up!=null){
            if(up!=work)work.recycle();
            o.detailBackend=("none".equals(o.detailBackend)?"":o.detailBackend+" + ")+"Vulkan";o.gpuMode="upsample";
            return up;
        }
        up=Bitmap.createScaledBitmap(work,tw,th,true);
        if(up!=work)work.recycle();
        Bitmap out=sharpen(up);
        if(out!=up)up.recycle();
        if("none".equals(o.detailBackend))o.detailBackend="CPU adaptive";o.gpuMode="CPU fallback";
        return out;
    }
    // Sampled absolute gradient energy, not an optical resolution or PSNR measurement.
    private static float edgeEnergy(Bitmap b){
        int w=b.getWidth(),h=b.getHeight();if(w<3||h<3)return 0;
        int stride=Math.max(2,Math.min(w,h)/240);
        int[] a=new int[w],next=new int[w];double sum=0;long n=0;
        for(int j=1;j<h-1;j+=stride){
            b.getPixels(a,0,w,0,j,w,1);b.getPixels(next,0,w,0,j+1,w,1);
            for(int i=1;i<w-1;i+=stride){sum+=Math.abs(y(a[i+1])-y(a[i-1]))*.5+Math.abs(y(next[i])-y(a[i]));n++;}
        }
        return (float)(sum/Math.max(1,n));
    }
    private static void blendReference(Bitmap reference,Bitmap result,float t){
        if(!result.isMutable())return;
        int w=result.getWidth(),h=result.getHeight();int[] a=new int[w],b=new int[w];
        for(int j=0;j<h;j++){reference.getPixels(a,0,w,0,j,w,1);result.getPixels(b,0,w,0,j,w,1);for(int i=0;i<w;i++)b[i]=MultiFrame.blend(a[i],b[i],t);result.setPixels(b,0,w,0,j,w,1);}
    }
    private static Bitmap combine(Bitmap base,Bitmap neural,Bitmap gpu){
        Bitmap dst=neural==base?base.copy(Bitmap.Config.ARGB_8888,true):neural;
        int w=base.getWidth(),h=base.getHeight();int[] a=new int[w],b=new int[w],g=new int[w];
        for(int j=0;j<h;j++){base.getPixels(a,0,w,0,j,w,1);dst.getPixels(b,0,w,0,j,w,1);gpu.getPixels(g,0,w,0,j,w,1);
            for(int i=0;i<w;i++){float d=y(g[i])-y(a[i]);b[i]=shift(b[i],Math.max(-3,Math.min(3,d*.4f)));}dst.setPixels(b,0,w,0,j,w,1);}
        return dst;
    }
    private static Bitmap sharpen(Bitmap b){
        int w=b.getWidth(),h=b.getHeight();
        int[] a=new int[w*h]; b.getPixels(a,0,w,0,0,w,h);
        Bitmap out=b.isMutable()?b:b.copy(Bitmap.Config.ARGB_8888,true);
        int[] row=new int[w];
        for(int j=1;j<h-1;j++){
            System.arraycopy(a,j*w,row,0,w);
            for(int i=1;i<w-1;i++){
                int k=j*w+i; float center=y(a[k]),avg=(y(a[k-1])+y(a[k+1])+y(a[k-w])+y(a[k+w]))*.25f;
                float residual=center-avg, mag=Math.abs(residual);
                float d=mag<3?-.20f*residual:Math.max(-10,Math.min(10,.35f*residual));
                row[i]=shift(a[k],d);
            }
            out.setPixels(row,0,w,0,j,w,1);
        }
        return out;
    }
    private static ByteBuffer model(Context c)throws Exception {return model(c,"detail.tflite");}
    private static ByteBuffer model(Context c,String asset)throws Exception {
        try(InputStream in=c.getAssets().open(asset);ByteArrayOutputStream out=new ByteArrayOutputStream()){
            byte[] buf=new byte[4096];int n;while((n=in.read(buf))!=-1)out.write(buf,0,n);
            byte[] bytes=out.toByteArray();ByteBuffer b=ByteBuffer.allocateDirect(bytes.length).order(ByteOrder.nativeOrder());b.put(bytes);b.rewind();return b;
        }
    }
    /** Single-threaded persistent neural guide. The camera ISP and UI GPU continue independently. */
    static final class LiveGuide {
        private Interpreter net;
        private NnApiDelegate delegate;
        private boolean tried, cpuOnly;
        private long runs; private long millis;
        String status(){return runs==0?backend+" · 0":backend+" · "+runs+" / "+millis+"ms";}
        private float gain=.20f;
        String backend="CPU";
        private final float[][][][] in=new float[1][TILE][TILE][1],out=new float[1][TILE][TILE][1];
        private void init(Context c,boolean useNn)throws Exception {
            Interpreter.Options opts=new Interpreter.Options().setNumThreads(2);
            if(useNn){delegate=new NnApiDelegate();opts.addDelegate(delegate);}
            net=new Interpreter(model(c),opts);
            backend=useNn?"NNAPI*":"AI CPU";
        }
        float evaluate(Context c,Bitmap bitmap,float ax,float ay){
            if(!tried){
                tried=true;
                try{init(c,Build.VERSION.SDK_INT>=28);}
                catch(Exception|LinkageError e){close();cpuOnly=true;try{init(c,false);}catch(Exception|LinkageError ignored){close();}}
            }
            if(net==null)return gain;
            int w=bitmap.getWidth(),h=bitmap.getHeight();
            int left=Math.round(ax*(w-1))-TILE/2,top=Math.round(ay*(h-1))-TILE/2;
            for(int j=0;j<TILE;j++)for(int i=0;i<TILE;i++)
                in[0][j][i][0]=y(bitmap.getPixel(Math.max(0,Math.min(w-1,left+i)),Math.max(0,Math.min(h-1,top+j))))/255f;
            try {
                long start=android.os.SystemClock.elapsedRealtime();
                net.run(in,out); runs++; millis=android.os.SystemClock.elapsedRealtime()-start;
                double sum=0;
                for(int j=4;j<TILE-4;j++)for(int i=4;i<TILE-4;i++){
                    float d=out[0][j][i][0]-in[0][j][i][0];
                    if(Float.isFinite(d))sum+=Math.abs(d);
                }
                float measured=(float)(sum/(STEP*STEP));
                float desired=Math.max(.10f,Math.min(.46f,.15f+measured*9f));
                gain=.8f*gain+.2f*desired;
            }catch(RuntimeException e){
                close();
                if(!cpuOnly){cpuOnly=true;try{init(c,false);}catch(Exception|LinkageError ignored){close();}}
            }
            return gain;
        }
        void close(){if(net!=null){net.close();net=null;}if(delegate!=null){delegate.close();delegate=null;}backend="CPU";}
    }
    private static Bitmap neural(Context c,Bitmap b,ImageSaver.Opts o) {
        final int tile=128,halo=8,step=tile-2*halo;
        final int w=b.getWidth(),h=b.getHeight(),total=((w+step-1)/step)*((h+step-1)/step);
        o.neuralTotal=total;
        for(int attempt=0;attempt<2;attempt++){
            NnApiDelegate d=null;Bitmap dst=null;
            boolean use=attempt==0&&Build.VERSION.SDK_INT>=28;
            if(attempt==0&&!use)continue;
            long started=android.os.SystemClock.elapsedRealtime();
            try{
                Interpreter.Options opts=new Interpreter.Options().setNumThreads(3);
                if(use){NnApiDelegate.Options nn=new NnApiDelegate.Options();nn.setUseNnapiCpu(false);d=new NnApiDelegate(nn);opts.addDelegate(d);}
                try(Interpreter net=new Interpreter(model(c,"detail_pro.tflite"),opts)){
                    dst=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
                    ByteBuffer in=ByteBuffer.allocateDirect(tile*tile*4).order(ByteOrder.nativeOrder());
                    ByteBuffer out=ByteBuffer.allocateDirect(tile*tile*4).order(ByteOrder.nativeOrder());
                    int[] source=new int[tile*tile],output=new int[step*step];
                    int completed=0,executed=0,skipped=0,protectedTiles=0;double absDelta=0;long changed=0;
                    for(int ty=0;ty<h;ty+=step)for(int tx=0;tx<w;tx+=step){
                        int sx=Math.max(0,tx-halo),sy=Math.max(0,ty-halo);
                        int sw=Math.min(w-sx,tile),sh=Math.min(h-sy,tile);
                        b.getPixels(source,0,sw,sx,sy,sw,sh);
                        in.clear();out.clear();
                        for(int j=0;j<tile;j++)for(int i=0;i<tile;i++){
                            int x=Math.max(0,Math.min(sw-1,tx+i-halo-sx)),yy=Math.max(0,Math.min(sh-1,ty+j-halo-sy));
                            in.putFloat(y(source[yy*sw+x])/255f);
                        }
                        int ow=Math.min(step,w-tx),oh=Math.min(step,h-ty);
                        double texture=0;int samples=0;
                        for(int j=halo+2;j<halo+oh-2;j+=4)for(int i=halo+2;i<halo+ow-2;i+=4){int k=(j*tile+i)*4;texture+=Math.abs(in.getFloat(k+4)-in.getFloat(k-4))*127.5+Math.abs(in.getFloat(k+tile*4)-in.getFloat(k-tile*4))*127.5;samples++;}
                        texture/=Math.max(1,samples);
                        boolean skip=o.neuralMode!=1&&samples>0&&(texture<.9||texture>24);
                        in.rewind();if(!skip){net.run(in,out);executed++;}else skipped++;
                        double before=0,after=0;
                        if(!skip){for(int j=halo+2;j<halo+oh-2;j+=4)for(int i=halo+2;i<halo+ow-2;i+=4){int k=(j*tile+i)*4;before+=Math.abs(in.getFloat(k+4)-in.getFloat(k-4))+Math.abs(in.getFloat(k+tile*4)-in.getFloat(k-tile*4));after+=Math.abs(out.getFloat(k+4)-out.getFloat(k-4))+Math.abs(out.getFloat(k+tile*4)-out.getFloat(k-tile*4));}}
                        float gain=texture>12?.38f:texture>5?.62f:.85f;
                        if(before>0&&after<before*.96){gain*=.30f;protectedTiles++;}
                        for(int j=0;j<oh;j++)for(int i=0;i<ow;i++){
                            int color=source[(ty+j-sy)*sw+tx+i-sx],at=((j+halo)*tile+i+halo)*4;
                            float delta=skip?0:(out.getFloat(at)-in.getFloat(at))*255f;
                            float corrected=Float.isFinite(delta)?Math.max(-18,Math.min(18,delta*gain)):0;
                            output[j*ow+i]=shift(color,corrected);absDelta+=Math.abs(corrected);if(Math.abs(corrected)>=.5f)changed++;
                        }
                        dst.setPixels(output,0,ow,tx,ty,ow,oh);completed++;
                        if(completed%8==0||completed==total)ImageSaver.progress(o,71+16*completed/total);
                    }
                    o.neuralTiles=executed;o.neuralSkipped=skipped;o.neuralProtected=protectedTiles;o.neuralMs=android.os.SystemClock.elapsedRealtime()-started;
                    o.neuralMean=(float)(absDelta/((long)w*h));o.neuralChanged=changed;
                    o.detailBackend=executed==0?"adaptive no neural tiles":use?"NNAPI Pro (accelerator requested; actual TPU unverified)":"TFLite Pro CPU";
                    Bitmap result=dst;dst=null;return result;
                }
            }catch(Exception|LinkageError|OutOfMemoryError ex){
                android.util.Log.w("AmpyCam2","Neural tile fallback "+(use?"NNAPI":"CPU"),ex);
                o.neuralError=ex.getClass().getSimpleName();
            }finally{if(dst!=null)dst.recycle();if(d!=null)d.close();}
        }
        return b;
    }
}
