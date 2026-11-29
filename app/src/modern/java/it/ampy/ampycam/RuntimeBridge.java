package it.ampy.ampycam;
import android.content.Context;
import java.nio.ByteBuffer;
final class RuntimeBridge {
    static boolean modern(){return true;}
    static String label(boolean accel){return accel?"LiteRT CompiledModel GPU requested":"LiteRT CompiledModel CPU";}
    static String asset(int batch){return batch==1?"detail_pro.tflite":"detail_pro_fixed"+batch+".tflite";}
    static LocalDetail.Runner open(Context c,String asset,int batch,int tile,boolean accel,int threads)throws Exception{
        ModernDetail engine=new ModernDetail(c,asset,batch*tile*tile,accel);
        return new LocalDetail.Runner(){public void run(ByteBuffer in,ByteBuffer out)throws Exception{engine.run(in,out);}public void close(){engine.close();}};
    }
}
