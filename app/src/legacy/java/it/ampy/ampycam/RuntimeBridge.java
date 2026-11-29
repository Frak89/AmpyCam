package it.ampy.ampycam;
import android.content.Context;
import java.nio.ByteBuffer;
import java.util.Arrays;
import org.tensorflow.lite.Interpreter;
import org.tensorflow.lite.nnapi.NnApiDelegate;
final class RuntimeBridge {
    static boolean modern(){return false;}
    static String label(boolean accel){return accel?"NNAPI legacy (actual TPU unverified)":"TFLite Pro CPU";}
    static String asset(int batch){return batch==1?"detail_pro.tflite":"detail_pro_batch"+batch+".tflite";}
    static LocalDetail.Runner open(Context c,String asset,int batch,int tile,boolean accel,int threads)throws Exception{
        NnApiDelegate d=null;Interpreter net=null;
        try{
            Interpreter.Options opts=new Interpreter.Options().setNumThreads(threads);
            if(accel){NnApiDelegate.Options nn=new NnApiDelegate.Options();nn.setUseNnapiCpu(false);d=new NnApiDelegate(nn);opts.addDelegate(d);}
            net=new Interpreter(LocalDetail.model(c,asset),opts);
            int[] shape={batch,tile,tile,1};if(!Arrays.equals(net.getInputTensor(0).shape(),shape))net.resizeInput(0,shape);
            net.allocateTensors();
            if(!Arrays.equals(net.getInputTensor(0).shape(),shape)||!Arrays.equals(net.getOutputTensor(0).shape(),shape))throw new IllegalStateException("Unexpected neural tensor shape");
            final Interpreter runner=net;final NnApiDelegate delegate=d;
            return new LocalDetail.Runner(){public void run(ByteBuffer in,ByteBuffer out){runner.run(in,out);}public void close(){try{runner.close();}finally{if(delegate!=null)delegate.close();}}};
        }catch(Exception|Error e){try{if(net!=null)net.close();}finally{if(d!=null)d.close();}throw e;}
    }
}
