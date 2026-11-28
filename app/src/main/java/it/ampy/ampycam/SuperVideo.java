package it.ampy.ampycam;

import android.content.Context;
import android.graphics.Matrix;
import android.net.Uri;
import androidx.media3.common.Effect;
import androidx.media3.common.MediaItem;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.effect.MatrixTransformation;
import androidx.media3.effect.SeparableConvolution;
import androidx.media3.effect.ConvolutionFunction1D;
import androidx.media3.transformer.Composition;
import androidx.media3.transformer.EditedMediaItem;
import androidx.media3.transformer.Effects;
import androidx.media3.transformer.ExportException;
import androidx.media3.transformer.ExportResult;
import androidx.media3.transformer.Transformer;
import java.io.File;
import java.util.Collections;
import java.util.Arrays;
import java.util.List;

/** GPU center crop, encoded after recording; original and its audio are preserved. */
@UnstableApi final class SuperVideo {
    interface Done { void result(Uri uri,Exception error); }
    static final class ZoomKey {
        final long timeUs; final float factor;
        ZoomKey(long timeUs,float factor){this.timeUs=timeUs;this.factor=factor;}
    }
    private static float factorAt(List<ZoomKey> keys,long timeUs){
        int lo=0,hi=keys.size()-1;
        while(lo<hi){int mid=(lo+hi+1)/2;if(keys.get(mid).timeUs<=timeUs)lo=mid;else hi=mid-1;}
        return keys.get(lo).factor;
    }
    static void export(Context context,Uri original,List<ZoomKey> keys,Done done){
        Context c=context.getApplicationContext();
        File file=new File(c.getCacheDir(),"super_"+System.nanoTime()+".mp4");
        try {
            MatrixTransformation zoom=timeUs->{Matrix m=new Matrix();float factor=factorAt(keys,timeUs);m.setScale(factor,factor);return m;};
            EditedMediaItem item=new EditedMediaItem.Builder(MediaItem.fromUri(original))
                .setEffects(new Effects(Collections.emptyList(),Arrays.<Effect>asList(zoom, new SeparableConvolution(){
                    private final ConvolutionFunction1D kernel=new ConvolutionFunction1D(){
                        @Override public float domainStart(){return -1f;}
                        @Override public float domainEnd(){return 1f;}
                        @Override public float value(float position){
                            float x=Math.abs(position);
                            return x>1f?0f:1.16f*(1f-x)-.08f*x;
                        }
                    };
                    @Override public ConvolutionFunction1D getConvolution(long timeUs){return kernel;}
                }))).build();
            Transformer t=new Transformer.Builder(c).addListener(new Transformer.Listener(){
                @Override public void onCompleted(Composition comp,ExportResult result){
                    new Thread(()->{
                        Uri output=null;Exception error=null;
                        try{output=ImageSaver.insert(c,file,"SUPER_"+System.currentTimeMillis()+".mp4","video/mp4",false);}
                        catch(Exception e){error=e;}finally{file.delete();}
                        final Uri u=output;final Exception e=error;
                        new android.os.Handler(android.os.Looper.getMainLooper()).post(()->done.result(u,e));
                    },"ampy-video-export").start();
                }
                @Override public void onError(Composition comp,ExportResult result,ExportException ex){file.delete();done.result(null,ex);}
            }).build();
            t.start(item,file.getAbsolutePath());
        }catch(Exception ex){file.delete();done.result(null,ex);}
    }
}
