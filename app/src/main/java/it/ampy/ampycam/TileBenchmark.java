package it.ampy.ampycam;

import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.util.Log;
import java.io.*;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Experimental independent 2x2 quadrants. No stitching or final global adjustment.
 * All tests use the exact same pre-neural raster and capture metadata. */
final class TileBenchmark {
    private static final String TAG="AmpyCam3 Native";
    private static final class Metrics {
        float edge,mean,mae; double mse;
    }
    private static String fmt(double v){return String.format(Locale.US,"%.5f",v);}
    private static long now(){return SystemClock.elapsedRealtime();}
    private static int thermal(Context c){
        PowerManager p=(PowerManager)c.getSystemService(Context.POWER_SERVICE);
        return Build.VERSION.SDK_INT>=29&&p!=null?p.getCurrentThermalStatus():-1;
    }
    private static float temperature(Context c){
        try{Intent battery=c.registerReceiver(null,new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            return battery==null?Float.NaN:battery.getIntExtra("temperature",Integer.MIN_VALUE)==Integer.MIN_VALUE?Float.NaN:battery.getIntExtra("temperature",0)/10f;}
        catch(Exception e){return Float.NaN;}
    }
    private static long heap(){Runtime r=Runtime.getRuntime();return r.totalMemory()-r.freeMemory();}
    private static float luma(int c){return .299f*(c>>16&255)+.587f*(c>>8&255)+.114f*(c&255);}
    private static Metrics measure(Bitmap ref,Bitmap result){
        int w=ref.getWidth(),h=ref.getHeight(),stride=Math.max(1,Math.min(w,h)/320);
        int[] a=new int[w],b=new int[w];double mean=0,mae=0,mse=0;long n=0;
        for(int j=0;j<h;j+=stride){ref.getPixels(a,0,w,0,j,w,1);result.getPixels(b,0,w,0,j,w,1);
            for(int i=0;i<w;i+=stride){double delta=luma(b[i])-luma(a[i]);mean+=delta;mae+=Math.abs(delta);mse+=delta*delta;n++;}}
        Metrics m=new Metrics();m.edge=LocalDetail.edgeEnergy(result);m.mean=(float)(mean/Math.max(1,n));m.mae=(float)(mae/Math.max(1,n));m.mse=mse/Math.max(1,n);return m;
    }
    private static Rect detail(Bitmap b){
        int w=b.getWidth(),h=b.getHeight(),cw=Math.min(256,w),ch=Math.min(256,h);
        Rect best=new Rect((w-cw)/2,(h-ch)/2,(w+cw)/2,(h+ch)/2);best.right=best.left+cw;best.bottom=best.top+ch;
        double max=-1;
        // A fixed search on the common input. Choose a textured region, not the output's sharpest patch.
        for(int j=0;j<3;j++)for(int i=0;i<3;i++){
            int x=(w-cw)*i/2,y=(h-ch)*j/2;double e=0;int n=0;
            for(int yy=y+1;yy<y+ch-1;yy+=8)for(int xx=x+1;xx<x+cw-1;xx+=8){
                e+=Math.abs(luma(b.getPixel(xx+1,yy))-luma(b.getPixel(xx-1,yy)))+
                   Math.abs(luma(b.getPixel(xx,yy+1))-luma(b.getPixel(xx,yy-1)));n++;
            }
            e/=Math.max(1,n);if(e>max){max=e;best.set(x,y,x+cw,y+ch);}
        }
        return best;
    }
    private static void label(Canvas c,Rect bounds,String first,String second){
        Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);p.setTypeface(android.graphics.Typeface.MONOSPACE);
        float size=Math.max(9,Math.min(42,bounds.width()*.055f));
        p.setTextSize(size);
        float longest=Math.max(p.measureText(first),p.measureText(second));
        if(longest>bounds.width()*.88f)p.setTextSize(size* bounds.width()*.88f/longest);
        size=p.getTextSize();float pad=Math.max(2,size*.35f),x=bounds.left+pad,y=bounds.bottom-pad;
        p.setColor(0xC8000000);c.drawRect(x-pad*.3f,y-size*2.7f,Math.min(bounds.right,x+Math.max(p.measureText(first),p.measureText(second))+pad),y+pad*.2f,p);
        p.setColor(0xFFFFFFFF);c.drawText(first,x,y-size*1.35f,p);c.drawText(second,x,y-size*.18f,p);
    }
    private static void zipText(ZipOutputStream zip,String path,String s)throws IOException{
        zip.putNextEntry(new ZipEntry(path));zip.write(s.getBytes(java.nio.charset.StandardCharsets.UTF_8));zip.closeEntry();
    }
    private static void zipBitmap(ZipOutputStream zip,String path,Bitmap b)throws IOException{
        zip.putNextEntry(new ZipEntry(path));try{if(!b.compress(Bitmap.CompressFormat.PNG,100,zip))throw new IOException("PNG encode");}finally{zip.closeEntry();}
    }
    private static void detailPng(ZipOutputStream zip,String path,Bitmap b,Rect crop,String first,String second,boolean marked)throws IOException{
        Bitmap out=Bitmap.createBitmap(crop.width(),crop.height(),Bitmap.Config.ARGB_8888);
        try{Canvas c=new Canvas(out);c.drawBitmap(b,crop,new Rect(0,0,out.getWidth(),out.getHeight()),null);
            if(marked)label(c,new Rect(0,0,out.getWidth(),out.getHeight()),first,second);
            zipBitmap(zip,path,out);
        }finally{out.recycle();}
    }
    private static void fullPng(ZipOutputStream zip,String path,Bitmap b,String first,String second,boolean marked)throws IOException{
        Bitmap out=b;try{if(marked){out=b.copy(Bitmap.Config.ARGB_8888,true);if(out==null)throw new IOException("PNG copy");label(new Canvas(out),new Rect(0,0,out.getWidth(),out.getHeight()),first,second);}zipBitmap(zip,path,out);}
        finally{if(out!=null&&out!=b)out.recycle();}
    }
    private static int[] suite(ImageSaver.Opts o){
        if(!o.debugBenchmark||o.debugSuite==3)return new int[]{o.requestedBatch};
        if(o.debugSuite==1)return new int[]{4,8,16};
        if(o.debugSuite==2)return new int[]{1,4};
        return new int[]{1,2,4,8,16};
    }
    private static String safe(String s){return s==null?"":s.replace('\n',' ').replace('\r',' ').replace(';',',');}
    private static String backend(ImageSaver.Opts o){
        if(o.neuralTiles==0)return "NO IA";
        return o.detailBackend.startsWith("LiteRT CompiledModel GPU")?"LiteRT GPU*":o.detailBackend.startsWith("LiteRT Interpreter CPU")?"LiteRT Interpreter CPU":o.detailBackend.startsWith("LiteRT CompiledModel CPU")?"LiteRT CPU":o.detailBackend.startsWith("NNAPI")?"NNAPI*":o.detailBackend.startsWith("TFLite")?"CPU":"UNKNOWN";
    }
    private static ImageSaver.Opts options(ImageSaver.Opts parent,int batch){
        ImageSaver.Opts o=new ImageSaver.Opts();
        o.requestedBatch=batch;o.neuralMode=parent.debugFull?1:parent.neuralMode;
        o.debugNeural=parent.debugNeural;o.debugProtection=parent.debugProtection;o.debugBackend=parent.debugBackend;
        o.sourceIso=parent.sourceIso;o.requestedZoom=parent.requestedZoom;o.performance=parent.performance;o.aiBackend=parent.aiBackend;o.nativeAafe=parent.nativeAafe;
        return o;
    }
    private static Uri publishZip(Context c,File file,String name)throws Exception{
        if(Build.VERSION.SDK_INT>=29){
            ContentValues v=new ContentValues();
            v.put(MediaStore.MediaColumns.DISPLAY_NAME,name);v.put(MediaStore.MediaColumns.MIME_TYPE,"application/zip");
            v.put(MediaStore.MediaColumns.RELATIVE_PATH,Environment.DIRECTORY_DOWNLOADS+"/AmpyCam3 Native");v.put(MediaStore.MediaColumns.IS_PENDING,1);
            Uri u=c.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,v);
            if(u==null)throw new IOException("Download insert failed");
            try{try(OutputStream out=c.getContentResolver().openOutputStream(u,"w");InputStream in=new FileInputStream(file)){
                if(out==null)throw new IOException("ZIP output");byte[] b=new byte[65536];int n;while((n=in.read(b))!=-1)out.write(b,0,n);}
                ContentValues done=new ContentValues();done.put(MediaStore.MediaColumns.IS_PENDING,0);if(c.getContentResolver().update(u,done,null,null)!=1)throw new IOException("ZIP publish");
                return u;
            }catch(Exception e){c.getContentResolver().delete(u,null,null);throw e;}
        }
        File dir=new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),"AmpyCam3 Native");if(!dir.exists()&&!dir.mkdirs())throw new IOException("Downloads");
        File out=new File(dir,name);try(InputStream in=new FileInputStream(file);OutputStream os=new FileOutputStream(out)){byte[] b=new byte[65536];int n;while((n=in.read(b))!=-1)os.write(b,0,n);}
        return Uri.fromFile(out);
    }
    static String run(Context c,Bitmap source,ImageSaver.Opts parent,int fileNo)throws Exception{
        int w=source.getWidth(),h=source.getHeight();if(w<4||h<4)return "skipped small raster";
        int[] batches=suite(parent);int midX=w/2,midY=h/2;
        Rect[] cores={new Rect(0,0,midX,midY),new Rect(midX,0,w,midY),new Rect(0,midY,midX,h),new Rect(midX,midY,w,h)};
        Rect[] crops=new Rect[4];float[] edges=new float[4];
        String id=String.format(Locale.US,"%04d_%d",fileNo,System.currentTimeMillis());
        String name="BENCH_"+id+".zip";
        File temp=File.createTempFile("ampy_bench_",".zip",c.getCacheDir());
        long start=now();int done=0,planned=batches.length*4,failed=0;String stopped="complete";
        StringBuilder csv=new StringBuilder("requested_batch;actual_batch;quadrant;row;col;backend;tiles;total_tiles;skipped;protected;calls;neural_ms;invoke_ms;prep_ms;optical_ms;gpu_ms;compute_ms;heap_before;heap_after;battery_temp_before;battery_temp_after;thermal_before;thermal_after;edge_before;edge_after;luma_delta;luma_mae;luma_mse;fallback;status;optical_engine\n");
        StringBuilder summary=new StringBuilder("AmpyCam3 Native Alpha 4 benchmark\nSame pre-neural Fusion raster for all tests. Raw quadrant placement; NO stitching, feathering or global uniformization.\n")
            .append("model=").append(Build.MODEL).append(" Android=").append(Build.VERSION.SDK_INT).append(" resolution=").append(w).append("x").append(h)
            .append(" zoom=").append(parent.requestedZoom).append(" ISO=").append(parent.sourceIso).append(" frames=").append(parent.fused).append("/").append(parent.receivedFrames).append("/").append(parent.requestedFrames)
            .append(" camera=").append(parent.cameraId).append(" physical=").append(parent.physicalId).append(" SR=").append(parent.drizzle)
            .append(" capture stop=").append(parent.captureStop).append(" merge ms=").append(parent.mergeMs).append(" SR ms=").append(parent.srMs)
            .append("\nfusion engine=").append(parent.fusionEngine).append(" threads=").append(parent.fusionThreads).append(" edge cache ms=").append(parent.fusionCacheMs).append(" decode/grid ms=").append(parent.fusionDecodeMs).append(" registration ms=").append(parent.fusionRegistrationMs).append(" accumulation ms=").append(parent.fusionAccumulateMs)
            .append("\ncontext overlap=").append(parent.debugOverlap).append(" full=").append(parent.debugFull||parent.neuralMode==1).append(" neural=").append(parent.debugNeural)
            .append(" protection=").append(parent.debugProtection).append(" feedback=").append(parent.debugFeedback).append(" optical=").append(parent.debugOptical)
            .append(" Vulkan=").append(parent.debugVulkan).append(" backend choice=").append(parent.debugBackend)
            .append("\nBattery temperature is not SoC temperature. Heap readings exclude some native allocations. NNAPI is requested, not proof of TPU use. Edge and luma-delta metrics are not optical resolution/ground-truth PSNR.\n");
        try{
            try(ZipOutputStream zip=new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(temp)))){
                for(int q=0;q<4;q++){
                    Rect core=cores[q];Bitmap b=Bitmap.createBitmap(source,core.left,core.top,core.width(),core.height());
                    try{crops[q]=detail(b);edges[q]=LocalDetail.edgeEnergy(b);String label=matrix(q);
                        detailPng(zip,"reference/"+key(q)+".png",b,crops[q],label,"REF · Fusion",parent.debugLabels);
                    }finally{if(b!=source)b.recycle();}
                }
                outer:for(int requested:batches){FusionService.checkpoint();
                    if(thermal(c)>=PowerManager.THERMAL_STATUS_CRITICAL||parent.performance!=2&&thermal(c)>=PowerManager.THERMAL_STATUS_SEVERE){stopped="thermal severe";break;}
                    long runStart=now(),computeSum=0,neuralSum=0,invokeSum=0,calls=0;
                    Bitmap collage=null;boolean complete=true;
                    try{
                        if(parent.debugCollage){try{collage=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);}catch(OutOfMemoryError ex){summary.append("B").append(requested).append(" collage unavailable: RAM\n");}}
                        for(int q=0;q<4;q++){
                            FusionService.checkpoint();if(thermal(c)>=PowerManager.THERMAL_STATUS_CRITICAL||parent.performance!=2&&thermal(c)>=PowerManager.THERMAL_STATUS_SEVERE){stopped="thermal severe";complete=false;break;}
                            Rect core=cores[q];int overlap=Math.max(0,Math.min(96,parent.debugOverlap));
                            Rect ext=new Rect(Math.max(0,core.left-overlap),Math.max(0,core.top-overlap),Math.min(w,core.right+overlap),Math.min(h,core.bottom+overlap));
                            Bitmap input=null,out=null,baseCore=null,resultCore=null;
                            ImageSaver.Opts o=options(parent,requested);
                            long begin=now(),memBefore=heap(),compute=0;int thBefore=thermal(c);float tempBefore=temperature(c);
                            String status="ok",prefix="B"+requested+"/"+key(q);
                            try{
                                input=Bitmap.createBitmap(source,ext.left,ext.top,ext.width(),ext.height());
                                out=LocalDetail.neural(c,input,o);
                                if(parent.debugOptical){long t=now();Bitmap b=OpticalRestore.apply(out,o.sourceIso,o.requestedZoom,o);if(b!=out&&out!=input)out.recycle();out=b;o.opticalMs=now()-t;}
                                if(parent.debugVulkan){long t=now();Bitmap b=VulkanDetail.resize(c,out,out.getWidth(),out.getHeight());o.gpuMs=now()-t;
                                    if(b!=null){if(b!=out&&out!=input)out.recycle();out=b;o.gpuMode="Vulkan";}else o.gpuMode="unavailable";}
                                if(parent.debugFeedback&&out!=input){
                                    float e0=LocalDetail.edgeEnergy(input),e1=LocalDetail.edgeEnergy(out);
                                    if(e0>.1f&&e1<e0*.94f){
                                        if(!out.isMutable()){Bitmap mutable=out.copy(Bitmap.Config.ARGB_8888,true);if(mutable!=null){out.recycle();out=mutable;}}
                                        LocalDetail.blendReference(input,out,.4f);o.qualityDecision="reference blend";
                                    }else o.qualityDecision="accepted";
                                }
                                compute=now()-begin;
                                int ox=core.left-ext.left,oy=core.top-ext.top;
                                baseCore=Bitmap.createBitmap(input,ox,oy,core.width(),core.height());
                                resultCore=Bitmap.createBitmap(out,ox,oy,core.width(),core.height());
                                Metrics m=measure(baseCore,resultCore);String first=matrix(q),second="B"+requested+">"+o.neuralBatch+" "+backend(o);
                                if(o.neuralTiles==0&&parent.debugNeural)status="no neural tiles";
                                else if(o.neuralBatch!=requested&&parent.debugNeural)status="batch fallback";
                                detailPng(zip,prefix+"_detail.png",resultCore,crops[q],first,second,parent.debugLabels);
                                if(parent.debugQuadrants)fullPng(zip,prefix+"_full.png",resultCore,first,second,parent.debugLabels);
                                if(collage!=null){Canvas canvas=new Canvas(collage);canvas.drawBitmap(resultCore,null,core,null);if(parent.debugLabels)label(canvas,core,first,second);}
                                String row=requested+";"+o.neuralBatch+";"+(q+1)+";"+(q/2+1)+";"+(q%2+1)+";"+backend(o)+";"+o.neuralTiles+";"+o.neuralTotal+";"+o.neuralSkipped+";"+o.neuralProtected+";"+o.neuralCalls+";"+o.neuralMs+";"+o.neuralInvokeMs+";"+o.neuralPrepMs+";"+o.opticalMs+";"+o.gpuMs+";"+compute+";"+memBefore+";"+heap()+";"+tempBefore+";"+temperature(c)+";"+thBefore+";"+thermal(c)+";"+fmt(edges[q])+";"+fmt(m.edge)+";"+fmt(m.mean)+";"+fmt(m.mae)+";"+fmt(m.mse)+";"+safe(o.neuralError)+";"+status+";"+o.opticalEngine+"\n";
                                csv.append(row);
                                zipText(zip,prefix+".txt","matrix="+first+"\nrequested batch="+requested+"\nactual batch="+o.neuralBatch+"\nbackend="+o.detailBackend+"\nGPU="+o.gpuMode+"\nfeedback="+o.qualityDecision+"\ncore="+core+"\ncontext="+ext+"\ndetail relative to core="+crops[q]+"\n"+csv.substring(0,csv.indexOf("\n")+1)+row);
                                computeSum+=compute;neuralSum+=o.neuralMs;invokeSum+=o.neuralInvokeMs;calls+=o.neuralCalls;
                            }catch(Exception|OutOfMemoryError ex){
                                if(ex instanceof FusionService.Cancelled)throw (FusionService.Cancelled)ex;
                                complete=false;failed++;status="error "+ex.getClass().getSimpleName();summary.append("B").append(requested).append(" ").append(matrix(q)).append(" ").append(status).append('\n');
                                zipText(zip,prefix+".txt","matrix="+matrix(q)+"\nrequested batch="+requested+"\n"+status+"\n"+safe(ex.getMessage())+"\n");
                                Log.w(TAG,"Benchmark quadrant",ex);
                            }finally{
                                // createBitmap may return the same bitmap on an unexpanded core.
                                java.util.Set<Bitmap> release=java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<Bitmap,Boolean>());
                                for(Bitmap b:new Bitmap[]{resultCore,baseCore,out,input})if(b!=null&&b!=source&&release.add(b)&&!b.isRecycled())b.recycle();
                            }
                            done++;ImageSaver.progress(parent,70+12*done/planned);
                        }
                        if(collage!=null&&complete){
                            if(parent.debugBorders){Paint p=new Paint();p.setColor(0xFFFFFFFF);p.setStrokeWidth(Math.max(1,Math.min(w,h)*.0015f));Canvas c2=new Canvas(collage);c2.drawLine(midX,0,midX,h,p);c2.drawLine(0,midY,w,midY,p);}
                            File jpg=File.createTempFile("collage_",".jpg",c.getCacheDir());
                            try{try(OutputStream os=new FileOutputStream(jpg)){if(!collage.compress(Bitmap.CompressFormat.JPEG,100,os))throw new IOException("collage encode");}
                                ImageSaver.insert(c,jpg,"DBG_B"+requested+"_COLLAGE_"+id+".jpg","image/jpeg",true);
                            }catch(Exception|OutOfMemoryError ex){summary.append("B").append(requested).append(" collage gallery: ").append(ex.getClass().getSimpleName()).append('\n');}
                            finally{jpg.delete();}
                            float scale=Math.min(1f,1000f/Math.max(w,h));Bitmap overview=Bitmap.createScaledBitmap(collage,Math.max(1,Math.round(w*scale)),Math.max(1,Math.round(h*scale)),true);
                            try{zipBitmap(zip,"B"+requested+"/collage_overview.png",overview);}finally{if(overview!=collage)overview.recycle();}
                        }
                    }finally{if(collage!=null)collage.recycle();}
                    String line="B"+requested+" complete="+complete+" compute ms="+computeSum+" neural ms="+neuralSum+" invoke ms="+invokeSum+" calls="+calls+" wall ms="+(now()-runStart);
                    summary.append(line).append('\n');zipText(zip,"B"+requested+"/summary.txt",line+"\n");
                    if(!"complete".equals(stopped))break outer;
                }
                summary.append("status=").append(stopped).append(" failed quadrants=").append(failed).append(" quadrants=").append(done).append("/").append(planned).append(" elapsed ms=").append(now()-start).append('\n');
                zipText(zip,"SUMMARY.txt",summary.toString());zipText(zip,"results.csv",csv.toString());
            }
            publishZip(c,temp,name);
            return name+" ("+done+"/"+planned+", failed="+failed+", "+stopped+")";
        }finally{temp.delete();}
    }
    private static String matrix(int q){return String.format(Locale.US,"Q%02d [%d,%d]",q+1,q/2+1,q%2+1);}
    private static String key(int q){return String.format(Locale.US,"Q%02d_R%d_C%d",q+1,q/2+1,q%2+1);}
}
