package it.ampy.ampycam;
import android.content.Context;
import android.graphics.Bitmap;
import java.io.InputStream;
import java.io.ByteArrayOutputStream;
final class VulkanDetail {
    private static boolean loaded;
    static {try{System.loadLibrary("ampy_vulkan");loaded=true;}catch(LinkageError|SecurityException ignored){}}
    private static native int[] dispatch(int[] pixels,int w,int h,int ow,int oh,byte[] shader);
    static Bitmap resize(Context c,Bitmap src,int w,int h){
        if(!loaded)return null;
        try(InputStream in=c.getAssets().open("detail.spv");ByteArrayOutputStream out=new ByteArrayOutputStream()){
            byte[] buf=new byte[4096];int n;while((n=in.read(buf))!=-1)out.write(buf,0,n);
            int sw=src.getWidth(),sh=src.getHeight();int[] pixels=new int[sw*sh];src.getPixels(pixels,0,sw,0,0,sw,sh);
            int[] result=dispatch(pixels,sw,sh,w,h,out.toByteArray());
            if(result==null||result.length!=w*h)return null;
            return Bitmap.createBitmap(result,w,h,Bitmap.Config.ARGB_8888);
        }catch(Exception|LinkageError|OutOfMemoryError ex){android.util.Log.w("AmpyCam2","Vulkan fallback",ex);return null;}
    }
}
