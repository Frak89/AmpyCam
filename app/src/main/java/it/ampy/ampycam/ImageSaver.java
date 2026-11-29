package it.ampy.ampycam;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.ComposeShader;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.YuvImage;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CaptureResult;
import android.hardware.camera2.DngCreator;
import android.media.ExifInterface;
import android.media.Image;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.util.Log;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.util.Locale;

/** JPEG / DNG / MP4 writing into DCIM/AmpyCam with Canon-like names and EXIF. */
public final class ImageSaver {
    static final String TAG = "AmpyCam";
    public static final String FOLDER = "DCIM/AmpyCam3 Native";

    public static final class Result { public Uri uri; public Bitmap thumb; public String name, status; public int[] histogram; }

    /** Options frozen at shutter time. */
    public static final class Opts {
        public String style = "standard"; public float aspect = 4 / 3f; public int quality = 95;
        public boolean portrait; public RectF subject; public int blur = 60; public String model = "AmpyCam";
        public String lens = ""; public String dial = "P"; public boolean mirror;
        public float extraZoom = 1f, requestedZoom = 1f; public java.util.function.IntConsumer progress; public boolean enhance, preCropped, drizzle, flashBurst, losslessMaster, fullSr, testWatermark,zoomSr,opticalRestore; public int flashFired,flashReported; public int requestedFrames=1, receivedFrames=1, sourceW,sourceH; public float coverage; public String detailBackend = "none",neuralError="none",cameraId="unknown",physicalId="unknown",fullSrStatus="off"; public int fused=1,neuralTiles,neuralTotal,storedFrames,localAligned; public long neuralMs,neuralChanged; public float neuralMean,phaseDiversity,detailBefore,detailAfter; public int neuralMode,neuralSkipped,neuralProtected; public String qualityDecision="none",gpuMode="none",watermark="none",captureStop="unknown",zoomSrStatus="off"; public int diskFrames,sourceIso; public long bufferBytes,spillMs,mergeMs,srMs,neuralInvokeMs,neuralPrepMs,gpuMs,opticalMs,neuralCalls; public int performance=2,aiBackend=0; public boolean aafe=true,nativeAafe=true; public String fusionEngine="none",opticalEngine="none";public int fusionThreads;public long fusionCacheMs,fusionDecodeMs,fusionRegistrationMs,fusionAccumulateMs; public int neuralBatch,requestedBatch=4,debugOverlap,debugSuite=0; public boolean debugEnabled,debugCollage,debugQuadrants,debugBorders,debugLabels,debugBenchmark,debugFull,debugNeural=true,debugProtection=true,debugFeedback=true,debugVulkan=true,debugOptical=true; public int debugBackend; public String debugReport="off";
    }

    private ImageSaver() { }
    static void progress(Opts o,int value){FusionService.checkpoint();if(o.progress!=null)o.progress.accept(value);}

    public static String name(int n, String ext) { return String.format(Locale.US, "IMG_%04d.%s", n, ext); }

    /* ---------------------------------------------------------------- JPEG */

    public static Result saveOriginal(Context c, byte[] jpeg,int fileNo)throws Exception {
        File tmp=File.createTempFile("original_",".jpg",c.getCacheDir());
        try {
            BitmapFactory.Options b=new BitmapFactory.Options();b.inJustDecodeBounds=true;
            BitmapFactory.decodeByteArray(jpeg,0,jpeg.length,b);
            if(b.outWidth<=0||b.outHeight<=0)throw new java.io.IOException("JPEG invalido");
            try(FileOutputStream s=new FileOutputStream(tmp)){s.write(jpeg);}
            Result r=new Result();r.name="ORIG_"+name(fileNo,"JPG");
            r.uri=insert(c,tmp,r.name,"image/jpeg",true);r.status="ORIGINALE SALVO";
            try{r.thumb=thumb(tmp.getAbsolutePath(),320);}catch(Exception|OutOfMemoryError ignored){}
            return r;
        }finally{tmp.delete();}
    }
    public static Result saveJpeg(Context c,byte[] jpeg,Opts o,int fileNo)throws Exception{
        Result original=saveOriginal(c,jpeg,fileNo);
        return enhanced(c,jpeg,null,o,fileNo,original);
    }
    static Result saveFusion(Context c,MultiFrame.Batch batch,Opts o,int fileNo,java.util.function.Consumer<Result> onSaved)throws Exception{
        Result baseline=null; Bitmap bmp=null; File tmp=null,refFile=null;
        o.requestedFrames=batch.expected;o.receivedFrames=batch.received;o.storedFrames=batch.frames.size();o.diskFrames=batch.frames.diskCount;o.bufferBytes=batch.frames.bytes;o.spillMs=batch.frames.writeMs;o.captureStop=batch.received>=batch.expected?"complete":("complete".equals(batch.stopReason)?"interrupted":batch.stopReason);
        try{
            progress(o,25);long mergeStart=android.os.SystemClock.elapsedRealtime();MultiFrame.Fused fused=MultiFrame.merge(batch.frames,o.extraZoom,pct->progress(o,25+pct*35/100),o.aafe,o.nativeAafe,o.performance==2?Math.min(6,Runtime.getRuntime().availableProcessors()):o.performance==1?3:1);o.mergeMs=android.os.SystemClock.elapsedRealtime()-mergeStart;
            o.fusionEngine=fused.engine;o.fusionThreads=fused.threads;o.fusionCacheMs=fused.cacheMs;o.fusionDecodeMs=fused.decodeMs;o.fusionRegistrationMs=fused.registrationMs;o.fusionAccumulateMs=fused.accumulateMs;o.fused=fused.count;o.preCropped=fused.preCropped;o.drizzle=fused.superResolved;o.sourceW=fused.sourceW;o.sourceH=fused.sourceH;o.coverage=fused.coverage;o.localAligned=fused.localAligned;o.phaseDiversity=fused.phaseDiversity;
            bmp=fused.bitmap;
            refFile=File.createTempFile("ref_",".jpg",c.getCacheDir());
            try(FileOutputStream s=new FileOutputStream(refFile)){s.write(fused.reference);}
            ExifInterface src=new ExifInterface(refFile.getAbsolutePath());o.sourceIso=src.getAttributeInt(ExifInterface.TAG_ISO_SPEED_RATINGS,0);
            bmp=orient(bmp,src.getAttributeInt(ExifInterface.TAG_ORIENTATION,1),o.mirror);
            if(Math.abs(Math.max(bmp.getWidth(),bmp.getHeight())/(float)Math.min(bmp.getWidth(),bmp.getHeight())-o.aspect)>.02f)bmp=crop(bmp,o.aspect);
            if(!o.preCropped&&o.extraZoom>1.001f){
                int w=bmp.getWidth(),h=bmp.getHeight(),cw=Math.max(1,Math.round(w/o.extraZoom)),ch=Math.max(1,Math.round(h/o.extraZoom));
                Bitmap sub=Bitmap.createBitmap(bmp,(w-cw)/2,(h-ch)/2,cw,ch);if(sub!=bmp)bmp.recycle();bmp=sub;
            }
            progress(o,63);
            // Persist an independently readable baseline before allocating neural/GPU working buffers.
            tmp=File.createTempFile("fusion_",".jpg",c.getCacheDir());
            Bitmap marked=null;
            try{if(o.testWatermark&&o.fused>=2){marked=TestWatermark.apply(bmp,false);o.watermark="star";}
                try(FileOutputStream stream=new FileOutputStream(tmp)){if(!(marked!=null?marked:bmp).compress(Bitmap.CompressFormat.JPEG,Math.max(1,Math.min(100,o.quality)),stream))throw new java.io.IOException("Fusion encode");}
            }finally{if(marked!=null)marked.recycle();}
            try{ExifInterface dst=new ExifInterface(tmp.getAbsolutePath());copyExif(src,dst);dst.setAttribute(ExifInterface.TAG_ORIENTATION,"1");stamp(dst,o,PictureStyle.of(o.style));dst.saveAttributes();}catch(Exception e){Log.w(TAG,"Fusion EXIF",e);}
            Result published=new Result();published.name=(o.fused>=2?"FUSION_":"SINGLE_")+name(fileNo,"JPG");
            published.uri=insert(c,tmp,published.name,"image/jpeg",true);baseline=published;
            baseline.status=(o.fused>=2?"FUSION ":"SINGOLO ")+o.fused+"/"+o.receivedFrames+"/"+o.requestedFrames+" · SALVO";
            try{baseline.thumb=thumb(tmp.getAbsolutePath(),320);}catch(Exception|OutOfMemoryError ignored){}
            onSaved.accept(baseline);progress(o,70);
            if(o.fullSr&&Math.abs(o.requestedZoom-1f)<.015f&&Math.abs(o.extraZoom-1f)<.015f&&!o.mirror&&Math.abs(o.aspect-4f/3)<.03f){
                o.fullSrStatus=saveFullSr(c,fused,o,fileNo,src);
            }else if(o.fullSr)o.fullSrStatus="requires rear 1x 4:3";
            // Reconstruct from registered source samples before neural interpolation, only when phase and memory gates pass.
            if(o.zoomSr&&o.extraZoom>1.001f&&!o.drizzle){
                long srStart=android.os.SystemClock.elapsedRealtime();Bitmap rebuilt=null;
                try{FullFrameSR.Result sr=FullFrameSR.reconstruct(c,fused,true);o.zoomSrStatus=sr.status;
                    if(sr.bitmap!=null){rebuilt=sr.bitmap;rebuilt=orient(rebuilt,src.getAttributeInt(ExifInterface.TAG_ORIENTATION,1),o.mirror);
                        if(Math.abs(Math.max(rebuilt.getWidth(),rebuilt.getHeight())/(float)Math.min(rebuilt.getWidth(),rebuilt.getHeight())-o.aspect)>.02f)rebuilt=crop(rebuilt,o.aspect);
                        // Keep an ordinary final output at the existing target resolution; use reconstructed samples before AI.
                        float scale=Math.min(1f,Math.max(3072f,Math.max(bmp.getWidth(),bmp.getHeight()))/Math.max(rebuilt.getWidth(),rebuilt.getHeight()));
                        Bitmap work=Bitmap.createScaledBitmap(rebuilt,Math.max(1,Math.round(rebuilt.getWidth()*scale)),Math.max(1,Math.round(rebuilt.getHeight()*scale)),true);
                        if(work!=rebuilt)rebuilt.recycle();rebuilt=null;bmp.recycle();bmp=work;o.drizzle=true;o.coverage=sr.coverage;o.zoomSrStatus="reconstructed before AI";}
                }catch(Exception|OutOfMemoryError ex){if(ex instanceof FusionService.Cancelled)throw (FusionService.Cancelled)ex;o.zoomSrStatus="fallback "+ex.getClass().getSimpleName();Log.w(TAG,"Zoom SR fallback",ex);}finally{if(rebuilt!=null&&!rebuilt.isRecycled())rebuilt.recycle();o.srMs=android.os.SystemClock.elapsedRealtime()-srStart;}
            }
            fused.samples.clear();
            // Reuse the in-memory fusion raster: no JPEG decode/recompression before enhancement.
            batch.frames.clear();o.preCropped=true;o.mirror=false;o.enhance=true;
            Bitmap prepared=bmp;bmp=null;
            return enhanced(c,fused.reference,prepared,o,fileNo,baseline);
        }catch(Exception|OutOfMemoryError e){
            if(e instanceof FusionService.Cancelled)throw (FusionService.Cancelled)e;
            Log.e(TAG,"Fusion fallback",e);
            Result safe=baseline!=null?baseline:batch.original;
            if(safe==null||safe.uri==null)throw new java.io.IOException("Nessuna immagine pubblicata",e);
            safe.status=(baseline!=null?"BASE SALVA":"ORIGINALE SALVO")+" · "+e.getClass().getSimpleName();
            return safe;
        }finally{if(bmp!=null&&!bmp.isRecycled())bmp.recycle();if(tmp!=null)tmp.delete();if(refFile!=null)refFile.delete();}
    }
    private static String saveFullSr(Context c,MultiFrame.Fused fused,Opts o,int fileNo,ExifInterface source){
        Bitmap sr=null;File tmp=null;
        try{
            FullFrameSR.Result result=FullFrameSR.reconstruct(c,fused);
            if(result.bitmap==null)return result.status;
            sr=result.bitmap;tmp=File.createTempFile("full_sr_",".jpg",c.getCacheDir());
            try(FileOutputStream s=new FileOutputStream(tmp)){if(!sr.compress(Bitmap.CompressFormat.JPEG,Math.max(1,Math.min(100,o.quality)),s))throw new java.io.IOException("SR encode");}
            try{ExifInterface e=new ExifInterface(tmp.getAbsolutePath());copyExif(source,e);e.setAttribute(ExifInterface.TAG_ORIENTATION,source.getAttribute(ExifInterface.TAG_ORIENTATION)==null?"1":source.getAttribute(ExifInterface.TAG_ORIENTATION));e.setAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION,"AmpyCam3 Native experimental full-frame 2x measured sample reconstruction; coverage="+result.coverage+"; frames="+fused.count+"; no neural restoration");e.saveAttributes();}catch(Exception ex){Log.w(TAG,"SR EXIF",ex);}
            insert(c,tmp,"SR2X_"+name(fileNo,"JPG"),"image/jpeg",true);
            return "saved "+sr.getWidth()+"x"+sr.getHeight()+" coverage="+result.coverage;
        }catch(Exception|OutOfMemoryError ex){if(ex instanceof FusionService.Cancelled)throw (FusionService.Cancelled)ex;Log.w(TAG,"Optional full-frame SR skipped",ex);return "fallback "+ex.getClass().getSimpleName();}
        finally{if(sr!=null)sr.recycle();if(tmp!=null)tmp.delete();}
    }
    private static Result enhanced(Context c,byte[] jpeg,Bitmap supplied,Opts o,int fileNo,Result original){
        Bitmap bmp=supplied;File cache=null,out=null;
        try{
            cache=File.createTempFile("shot_",".jpg",c.getCacheDir());
            out=File.createTempFile("out_",".jpg",c.getCacheDir());
            try(FileOutputStream s=new FileOutputStream(cache)){s.write(jpeg);}
            ExifInterface src=new ExifInterface(cache.getAbsolutePath());o.sourceIso=src.getAttributeInt(ExifInterface.TAG_ISO_SPEED_RATINGS,o.sourceIso);
            int orientation=src.getAttributeInt(ExifInterface.TAG_ORIENTATION,ExifInterface.ORIENTATION_NORMAL);
            if(bmp==null){bmp=BitmapFactory.decodeByteArray(jpeg,0,jpeg.length);
                if(bmp==null)throw new java.io.IOException("Decode");
                bmp=orient(bmp,orientation,o.mirror);
                if(Math.abs(Math.max(bmp.getWidth(),bmp.getHeight())/(float)Math.min(bmp.getWidth(),bmp.getHeight())-o.aspect)>.02f)bmp=crop(bmp,o.aspect);
            }
            if(o.debugEnabled&&(o.debugBenchmark||o.debugCollage||o.debugQuadrants)&&o.fused>=2){
                try{o.debugReport=TileBenchmark.run(c,bmp,o,fileNo);}catch(Exception|OutOfMemoryError ex){if(ex instanceof FusionService.Cancelled)throw (FusionService.Cancelled)ex;o.debugReport="failed "+ex.getClass().getSimpleName();Log.w(TAG,"Benchmark optional",ex);}
            }
            if(o.enhance||o.extraZoom>1.001f||o.fused>1){
                // Diagnostic switches are local to the benchmark; ordinary output remains protected.
                o.debugNeural=true;o.debugProtection=true;o.debugBackend=0;
                java.util.function.IntConsumer originalProgress=o.progress;
                if(o.debugEnabled&&(o.debugBenchmark||o.debugCollage||o.debugQuadrants)&&o.fused>=2&&originalProgress!=null)o.progress=v->originalProgress.accept(82+Math.max(0,Math.min(12,(v-70)*12/24)));
                try{bmp=LocalDetail.restore(c,bmp,o);}finally{o.progress=originalProgress;}
            }
            progress(o,94);
            if(o.portrait)bmp=portrait(bmp,o.subject,o.blur);
            PictureStyle ps=PictureStyle.of(o.style);
            if(!ps.isIdentity())bmp=style(bmp,ps);
            boolean neural=o.neuralTiles>0;
            o.watermark="none";Bitmap marked=null;
            try{if(o.testWatermark&&o.fused>=2){marked=TestWatermark.apply(bmp,neural);o.watermark=neural?"brain":"star";}
                try(FileOutputStream stream=new FileOutputStream(out)){
                    if(!(marked!=null?marked:bmp).compress(Bitmap.CompressFormat.JPEG,Math.max(1,Math.min(100,o.quality)),stream))throw new java.io.IOException("JPEG encode");
                }
            }finally{if(marked!=null)marked.recycle();}
            if(o.losslessMaster){File png=null;try{png=File.createTempFile("master_",".png",c.getCacheDir());try(FileOutputStream s=new FileOutputStream(png)){if(!bmp.compress(Bitmap.CompressFormat.PNG,100,s))throw new java.io.IOException("PNG encode");}insert(c,png,"MASTER_"+name(fileNo,"PNG"),"image/png",true);}catch(Exception|OutOfMemoryError ex){Log.w(TAG,"Optional PNG master",ex);}finally{if(png!=null)png.delete();}}
            bmp.recycle();bmp=null;
            try{
                ExifInterface dst=new ExifInterface(out.getAbsolutePath());copyExif(src,dst);
                dst.setAttribute(ExifInterface.TAG_ORIENTATION,"1");stamp(dst,o,ps);dst.saveAttributes();
            }catch(Exception ex){Log.w(TAG,"EXIF optional",ex);}
            Result r=new Result();
            r.name=(o.requestedFrames>1?((neural?"AI_":"ENH_")+(o.fused>=2?"FUSION_":"SINGLE_")):"")+name(fileNo,"JPG");
            progress(o,97);r.uri=insert(c,out,r.name,"image/jpeg",true);
            r.status=(o.requestedFrames>1?"FUSION "+o.fused+"/"+o.receivedFrames+"/"+o.requestedFrames+(o.drizzle?" · SR2×":o.fused>=2?" · DENOISE":" · NO FUSION"):"SALVATA")+" · "+o.detailBackend+(o.flashBurst?" · FLASH "+o.flashFired+"/"+o.flashReported:"");
            try{r.thumb=thumb(out.getAbsolutePath(),320);}catch(Exception|OutOfMemoryError ignored){}
            return r;
        }catch(Exception|OutOfMemoryError ex){
            if(ex instanceof FusionService.Cancelled)throw (FusionService.Cancelled)ex;
            Log.e(TAG,"Enhancement fallback",ex);original.status=(o.requestedFrames>1?"BASE SALVA":"ORIGINALE SALVO")+" · AI/GPU "+ex.getClass().getSimpleName();return original;
        }finally{if(bmp!=null&&!bmp.isRecycled())bmp.recycle();if(cache!=null)cache.delete();if(out!=null)out.delete();}
    }

    private static void stamp(ExifInterface e, Opts o, PictureStyle ps) {
        e.setAttribute(ExifInterface.TAG_SOFTWARE, "AmpyCam3 Native · " + ps.name + " · " + o.dial);
        e.setAttribute(ExifInterface.TAG_ARTIST, "AmpyCam");
        e.setAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION, "Picture Style: " + ps.name + "; zoom=" + o.requestedZoom + "; extra crop=" + o.extraZoom + "; frames=" + o.fused + "/" + o.receivedFrames + "/" + o.requestedFrames + "; source crop=" + o.sourceW + "x" + o.sourceH + "; SR2x=" + o.drizzle + "; flash fired/reported=" + o.flashFired + "/" + o.flashReported + "; coverage=" + o.coverage + "; restoration=" + o.detailBackend + "; neural tiles=" + o.neuralTiles + "/" + o.neuralTotal + "; neural ms=" + o.neuralMs + "; neural mean delta=" + o.neuralMean + "; neural changed=" + o.neuralChanged + "; neural fallback=" + o.neuralError + "; buffered=" + o.storedFrames + "; local aligned=" + o.localAligned + "; phase diversity=" + o.phaseDiversity + "; camera=" + o.cameraId + "; physical=" + o.physicalId + "; native SR2x=" + o.fullSrStatus + "; neural skipped=" + o.neuralSkipped + "; neural protected=" + o.neuralProtected + "; edge before/after=" + o.detailBefore + "/" + o.detailAfter + "; quality=" + o.qualityDecision + "; GPU mode=" + o.gpuMode + "; watermark=" + o.watermark + "; capture stop=" + o.captureStop + "; disk frames=" + o.diskFrames + "; buffer bytes=" + o.bufferBytes + "; spill ms=" + o.spillMs + "; merge ms=" + o.mergeMs + "; zoom SR=" + o.zoomSrStatus + "; SR ms=" + o.srMs + "; neural batch=" + o.neuralBatch + "; neural calls=" + o.neuralCalls + "; invoke ms=" + o.neuralInvokeMs + "; prep/render ms=" + o.neuralPrepMs + "; GPU ms=" + o.gpuMs + "; optical ms=" + o.opticalMs + "; requested batch=" + o.requestedBatch + "; debug report=" + o.debugReport + "; performance=" + o.performance + "; AI backend choice=" + o.aiBackend + "; fusion engine=" + o.fusionEngine + "; fusion threads=" + o.fusionThreads + "; cache ms=" + o.fusionCacheMs + "; decode ms=" + o.fusionDecodeMs + "; registration ms=" + o.fusionRegistrationMs + "; accumulate ms=" + o.fusionAccumulateMs + "; optical engine=" + o.opticalEngine);
    }

    private static final String[] TAGS = {
        ExifInterface.TAG_DATETIME, ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_DATETIME_DIGITIZED,
        ExifInterface.TAG_EXPOSURE_TIME, ExifInterface.TAG_F_NUMBER, ExifInterface.TAG_ISO_SPEED_RATINGS,
        ExifInterface.TAG_FOCAL_LENGTH, ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL,
        ExifInterface.TAG_WHITE_BALANCE, ExifInterface.TAG_FLASH, ExifInterface.TAG_EXPOSURE_BIAS_VALUE, ExifInterface.TAG_SUBSEC_TIME,
        ExifInterface.TAG_OFFSET_TIME, ExifInterface.TAG_OFFSET_TIME_ORIGINAL, ExifInterface.TAG_APERTURE_VALUE,
        ExifInterface.TAG_SHUTTER_SPEED_VALUE, ExifInterface.TAG_METERING_MODE, ExifInterface.TAG_EXPOSURE_PROGRAM,
        ExifInterface.TAG_GPS_LATITUDE, ExifInterface.TAG_GPS_LATITUDE_REF, ExifInterface.TAG_GPS_LONGITUDE, ExifInterface.TAG_GPS_LONGITUDE_REF,
    };
    private static void copyExif(ExifInterface a, ExifInterface b) {
        for (String t : TAGS) { String v = a.getAttribute(t); if (v != null) b.setAttribute(t, v); }
    }

    static Bitmap orient(Bitmap b, int orient, boolean mirror) {
        Matrix m = new Matrix();
        switch (orient) {
            case ExifInterface.ORIENTATION_ROTATE_90: m.postRotate(90); break;
            case ExifInterface.ORIENTATION_ROTATE_180: m.postRotate(180); break;
            case ExifInterface.ORIENTATION_ROTATE_270: m.postRotate(270); break;
            case ExifInterface.ORIENTATION_FLIP_HORIZONTAL: m.postScale(-1, 1); break;
            default: break;
        }
        if (mirror) m.postScale(-1, 1);
        if (m.isIdentity()) return b;
        Bitmap r = Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true);
        if (r != b) b.recycle();
        return r;
    }

    static Bitmap crop(Bitmap b, float aspect) {
        int w = b.getWidth(), h = b.getHeight();
        boolean land = w >= h;
        float cur = land ? w / (float) h : h / (float) w;
        int nw = w, nh = h;
        if (cur > aspect) { if (land) nw = Math.round(h * aspect); else nh = Math.round(w * aspect); }
        else { if (land) nh = Math.round(w / aspect); else nw = Math.round(h / aspect); }
        Bitmap r = Bitmap.createBitmap(b, (w - nw) / 2, (h - nh) / 2, nw, nh);
        if (r != b) b.recycle();
        return r;
    }

    static Bitmap style(Bitmap b, PictureStyle ps) {
        Bitmap r = b.isMutable() ? b : b.copy(Bitmap.Config.ARGB_8888, true);
        Canvas c = new Canvas(r);
        Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
        p.setColorFilter(new ColorMatrixColorFilter(ps.matrix()));
        Bitmap src = r == b ? b.copy(Bitmap.Config.ARGB_8888, false) : b;
        c.drawBitmap(src, 0, 0, p);
        if (src != r) src.recycle();
        if (r != b && !b.isRecycled()) b.recycle();
        return r;
    }

    /** Fake bokeh: background from a strongly down-scaled copy, sharp subject through a soft radial mask. */
    /**
     * Portrait background blur. The background is a real (3-pass box ≈ gaussian) blur computed on a ~480 px copy
     * that was reduced by successive halvings (no aliasing), then scaled back up: a smooth signal scales up without
     * blocks. The subject stays sharp through a soft elliptical mask centred on the face (or the frame centre).
     */
    static Bitmap portrait(Bitmap b, RectF subj, int strength) {
        int w = b.getWidth(), h = b.getHeight();
        Bitmap sm = b;
        while (Math.max(sm.getWidth(), sm.getHeight()) / 2 >= 480) {
            Bitmap n = Bitmap.createScaledBitmap(sm, sm.getWidth() / 2, sm.getHeight() / 2, true);
            if (sm != b) sm.recycle();
            sm = n;
        }
        int sw = sm.getWidth(), sh = sm.getHeight();
        int[] px = new int[sw * sh];
        sm.getPixels(px, 0, sw, 0, 0, sw, sh);
        if (sm != b) sm.recycle();
        int radius = 2 + Math.round(Math.max(0, Math.min(100, strength)) / 100f * 12);
        int[] tmp = new int[px.length];
        for (int pass = 0; pass < 3; pass++) { boxH(px, tmp, sw, sh, radius); boxV(tmp, px, sw, sh, radius); }
        Bitmap blurred = Bitmap.createBitmap(px, sw, sh, Bitmap.Config.ARGB_8888);
        // two-step smooth upscale
        Bitmap up = Bitmap.createScaledBitmap(blurred, Math.max(sw, w / 2), Math.max(sh, h / 2), true);
        blurred.recycle();
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        Paint fp = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
        c.drawBitmap(up, null, new RectF(0, 0, w, h), fp);
        up.recycle();
        float cx, cy, rx, ry;
        if (subj != null && subj.width() > 0) {
            cx = subj.centerX() * w; cy = (subj.centerY() + subj.height() * 0.7f) * h;
            rx = subj.width() * w * 1.5f; ry = Math.max(subj.height() * h * 2.6f, rx * 1.4f);
        } else { cx = w / 2f; cy = h * 0.52f; rx = Math.min(w, h) * 0.42f; ry = rx * 1.45f; }
        BitmapShader sharp = new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        RadialGradient mask = new RadialGradient(cx, cy, rx, new int[]{0xff000000, 0xff000000, 0x00000000},
            new float[]{0, 0.62f, 1}, Shader.TileMode.CLAMP);
        Matrix m = new Matrix(); m.setScale(1, ry / rx, cx, cy); mask.setLocalMatrix(m);   // vertical ellipse
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        p.setShader(new ComposeShader(mask, sharp, PorterDuff.Mode.SRC_IN));
        c.drawRect(0, 0, w, h, p);
        b.recycle();
        return out;
    }

    private static void boxH(int[] in, int[] out, int w, int h, int r) {
        int div = 2 * r + 1;
        for (int y = 0; y < h; y++) {
            int row = y * w, sr = 0, sg = 0, sb = 0;
            for (int i = -r; i <= r; i++) { int c = in[row + Math.max(0, Math.min(w - 1, i))]; sr += (c >> 16) & 255; sg += (c >> 8) & 255; sb += c & 255; }
            for (int x = 0; x < w; x++) {
                out[row + x] = 0xff000000 | ((sr / div) << 16) | ((sg / div) << 8) | (sb / div);
                int a = in[row + Math.min(w - 1, x + r + 1)], d = in[row + Math.max(0, x - r)];
                sr += ((a >> 16) & 255) - ((d >> 16) & 255); sg += ((a >> 8) & 255) - ((d >> 8) & 255); sb += (a & 255) - (d & 255);
            }
        }
    }
    private static void boxV(int[] in, int[] out, int w, int h, int r) {
        int div = 2 * r + 1;
        for (int x = 0; x < w; x++) {
            int sr = 0, sg = 0, sb = 0;
            for (int i = -r; i <= r; i++) { int c = in[Math.max(0, Math.min(h - 1, i)) * w + x]; sr += (c >> 16) & 255; sg += (c >> 8) & 255; sb += c & 255; }
            for (int y = 0; y < h; y++) {
                out[y * w + x] = 0xff000000 | ((sr / div) << 16) | ((sg / div) << 8) | (sb / div);
                int a = in[Math.min(h - 1, y + r + 1) * w + x], d = in[Math.max(0, y - r) * w + x];
                sr += ((a >> 16) & 255) - ((d >> 16) & 255); sg += ((a >> 8) & 255) - ((d >> 8) & 255); sb += (a & 255) - (d & 255);
            }
        }
    }

    static Bitmap thumb(String path, int max) {
        BitmapFactory.Options o = new BitmapFactory.Options(); o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(path, o);
        int s = 1; while (Math.max(o.outWidth, o.outHeight) / (s * 2) >= max) s *= 2;
        o = new BitmapFactory.Options(); o.inSampleSize = s;
        Bitmap b = BitmapFactory.decodeFile(path, o);
        try {
            int or = new ExifInterface(path).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1);
            if (b != null) b = orient(b, or, false);
        } catch (Exception ignored) { }
        return b;
    }

    /* ---------------------------------------------------------------- DNG */

    public static Uri saveDng(Context c, Image raw, CaptureResult res, CameraCharacteristics cc, int orientation, int fileNo) throws Exception {
        File f = new File(c.getCacheDir(), "raw_" + System.nanoTime() + ".dng");
        try (DngCreator d = new DngCreator(cc, res); FileOutputStream os = new FileOutputStream(f)) {
            d.setOrientation(exifFor(orientation));
            d.setDescription("AmpyCam RAW");
            d.writeImage(os, raw);
        }
        Uri u = insert(c, f, name(fileNo, "DNG"), "image/x-adobe-dng", true);
        f.delete();
        return u;
    }
    static int exifFor(int deg) {
        switch ((deg % 360 + 360) % 360) {
            case 90: return ExifInterface.ORIENTATION_ROTATE_90;
            case 180: return ExifInterface.ORIENTATION_ROTATE_180;
            case 270: return ExifInterface.ORIENTATION_ROTATE_270;
            default: return ExifInterface.ORIENTATION_NORMAL;
        }
    }

    /* ---------------------------------------------------------------- night stacking */

    /** Averages YUV_420_888 frames into NV21; noise drops by √N. */
    public static final class NightStacker {
        int w, h, n; int[] y, vu;
        public synchronized void add(Image img) {
            Image.Plane[] p = img.getPlanes();
            if (y == null) { w = img.getWidth(); h = img.getHeight(); y = new int[w * h]; vu = new int[w * h / 2]; }
            ByteBuffer yb = p[0].getBuffer(); int yr = p[0].getRowStride(), yp = p[0].getPixelStride();
            for (int r = 0; r < h; r++) {
                int base = r * yr, o = r * w;
                for (int x = 0; x < w; x++) y[o + x] += yb.get(base + x * yp) & 0xff;
            }
            ByteBuffer ub = p[1].getBuffer(), vb = p[2].getBuffer();
            int ur = p[1].getRowStride(), up = p[1].getPixelStride();
            for (int r = 0; r < h / 2; r++) {
                int o = r * w;
                for (int x = 0; x < w / 2; x++) {
                    int idx = r * ur + x * up;
                    vu[o + x * 2] += vb.get(idx) & 0xff;
                    vu[o + x * 2 + 1] += ub.get(idx) & 0xff;
                }
            }
            n++;
        }
        public synchronized int count() { return n; }
        /** Average, lift the shadows a little, encode. */
        public synchronized byte[] jpeg(int quality) {
            byte[] nv = new byte[w * h * 3 / 2];
            int[] lut = new int[256];
            for (int i = 0; i < 256; i++) lut[i] = (int) Math.min(255, Math.round(255 * Math.pow(i / 255.0, 0.82)));
            for (int i = 0; i < y.length; i++) nv[i] = (byte) lut[Math.min(255, y[i] / n)];
            int off = w * h;
            for (int i = 0; i < vu.length; i++) {
                int v = vu[i] / n; v = 128 + (int) ((v - 128) * 1.12f);
                nv[off + i] = (byte) Math.max(0, Math.min(255, v));
            }
            YuvImage yi = new YuvImage(nv, android.graphics.ImageFormat.NV21, w, h, null);
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            yi.compressToJpeg(new android.graphics.Rect(0, 0, w, h), quality, bo);
            y = null; vu = null;
            return bo.toByteArray();
        }
    }

    /** Night JPEG has no orientation from the HAL: write it ourselves before the normal pipeline. */
    public static byte[] withOrientation(Context c, byte[] jpeg, int deg) throws Exception {
        File f = new File(c.getCacheDir(), "night_" + System.nanoTime() + ".jpg");
        try (FileOutputStream o = new FileOutputStream(f)) { o.write(jpeg); }
        ExifInterface e = new ExifInterface(f.getAbsolutePath());
        e.setAttribute(ExifInterface.TAG_ORIENTATION, String.valueOf(exifFor(deg)));
        e.setAttribute(ExifInterface.TAG_MAKE, Build.MANUFACTURER);
        e.setAttribute(ExifInterface.TAG_MODEL, Build.MODEL);
        e.saveAttributes();
        byte[] out = readAll(new FileInputStream(f));
        f.delete();
        return out;
    }

    static byte[] readAll(InputStream in) throws Exception {
        try (InputStream i = in) { ByteArrayOutputStream o = new ByteArrayOutputStream(); byte[] b = new byte[65536]; int n; while ((n = i.read(b)) > 0) o.write(b, 0, n); return o.toByteArray(); }
    }

    /* ---------------------------------------------------------------- MediaStore */

    static Uri insert(Context c, File f, String name, String mime, boolean image) throws Exception {
        ContentResolver cr = c.getContentResolver();
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
        Uri coll;
        if (Build.VERSION.SDK_INT >= 29) {
            v.put(MediaStore.MediaColumns.RELATIVE_PATH, FOLDER);
            v.put(MediaStore.MediaColumns.IS_PENDING, 1);
            coll = image ? MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) : MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
        } else {
            File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM), "AmpyCam3 Native");
            dir.mkdirs();
            v.put(MediaStore.MediaColumns.DATA, new File(dir, name).getAbsolutePath());
            coll = image ? MediaStore.Images.Media.EXTERNAL_CONTENT_URI : MediaStore.Video.Media.EXTERNAL_CONTENT_URI;
        }
        Uri u = cr.insert(coll, v);
        if (u == null) throw new IllegalStateException("MediaStore insert fallito");
        try {
            try (OutputStream os = cr.openOutputStream(u,"w"); InputStream is = new FileInputStream(f)) {
                if(os==null)throw new java.io.IOException("MediaStore stream");
                byte[] b = new byte[65536]; int n; while ((n = is.read(b)) > 0) os.write(b, 0, n);
                os.flush();
            }
            if (Build.VERSION.SDK_INT >= 29) { ContentValues d = new ContentValues(); d.put(MediaStore.MediaColumns.IS_PENDING, 0); if(cr.update(u, d, null, null)!=1)throw new java.io.IOException("MediaStore publish"); }
            return u;
        }catch(Exception e){try{cr.delete(u,null,null);}catch(Exception ignored){}throw e;}
    }

    /** Pending MP4 entry: returns {uri, pfd}. Call finishVideo afterwards. */
    public static Object[] newVideo(Context c, int fileNo) throws Exception {
        ContentResolver cr = c.getContentResolver();
        ContentValues v = new ContentValues();
        String name = String.format(Locale.US, "MVI_%04d.MP4", fileNo);
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        v.put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4");
        Uri coll;
        if (Build.VERSION.SDK_INT >= 29) {
            v.put(MediaStore.MediaColumns.RELATIVE_PATH, FOLDER);
            v.put(MediaStore.MediaColumns.IS_PENDING, 1);
            coll = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
        } else {
            File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM), "AmpyCam3 Native");
            dir.mkdirs();
            v.put(MediaStore.MediaColumns.DATA, new File(dir, name).getAbsolutePath());
            coll = MediaStore.Video.Media.EXTERNAL_CONTENT_URI;
        }
        Uri u = cr.insert(coll, v);
        if (u == null) throw new IllegalStateException("MediaStore video fallito");
        ParcelFileDescriptor pfd = cr.openFileDescriptor(u, "rw");
        return new Object[]{u, pfd};
    }

    public static void finishVideo(Context c, Uri u, ParcelFileDescriptor pfd, boolean ok) {
        try { if (pfd != null) pfd.close(); } catch (Exception ignored) { }
        try {
            if (!ok) { c.getContentResolver().delete(u, null, null); return; }
            if (Build.VERSION.SDK_INT >= 29) { ContentValues d = new ContentValues(); d.put(MediaStore.MediaColumns.IS_PENDING, 0); c.getContentResolver().update(u, d, null, null); }
        } catch (Exception e) { Log.w(TAG, "finishVideo", e); }
    }

    public static Bitmap videoThumb(Context c, Uri u) {
        try {
            android.media.MediaMetadataRetriever r = new android.media.MediaMetadataRetriever();
            r.setDataSource(c, u);
            Bitmap b = r.getFrameAtTime(0);
            r.release();
            if (b == null) return null;
            float s = 320f / Math.max(b.getWidth(), b.getHeight());
            return Bitmap.createScaledBitmap(b, Math.max(1, (int) (b.getWidth() * s)), Math.max(1, (int) (b.getHeight() * s)), true);
        } catch (Exception e) { return null; }
    }
}
