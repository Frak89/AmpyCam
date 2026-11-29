package it.ampy.ampycam;
import android.content.Context;
import android.os.SystemClock;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.HashMap;
import org.tensorflow.lite.Interpreter;
final class RuntimeBridge {
    private static final long RETRY_MS=120000;
    private static final HashMap<String,Failure> failures=new HashMap<>();
    private static final class Failure{final long at=SystemClock.elapsedRealtime();final String msg;Failure(String m){msg=m;}}
    static boolean modern(){return true;}
    static String label(boolean accel){return accel?"LiteRT CompiledModel GPU requested":"LiteRT CompiledModel CPU";}
    static String asset(int batch){return batch==1?"detail_pro.tflite":"detail_pro_fixed"+batch+".tflite";}
    private static synchronized String blocked(String key){Failure f=failures.get(key);if(f==null)return null;if(SystemClock.elapsedRealtime()-f.at>RETRY_MS){failures.remove(key);return null;}return f.msg;}
    private static synchronized void remember(String key,String msg){failures.put(key,new Failure(msg));}
    private static void selfTest(LocalDetail.Runner r,int count)throws Exception{
        ByteBuffer in=ByteBuffer.allocateDirect(count*4).order(ByteOrder.nativeOrder()),out=ByteBuffer.allocateDirect(count*4).order(ByteOrder.nativeOrder());
        for(int i=0;i<count;i++)in.putFloat((i%31)/30f);in.rewind();
        r.run(in,out);
        for(int i=0;i<count;i++)if(!Float.isFinite(out.getFloat(i*4)))throw new IllegalStateException("Nonfinite self-test output");
    }
    static LocalDetail.Runner open(Context c,String asset,int batch,int tile,boolean accel,int threads)throws Exception{
        String key=(accel?"GPU:":"CPU:")+asset;String reason=blocked(key);
        if(reason==null)reason=blocked(accel?"GPU:init":"CPU:init");
        if(reason==null){
            LocalDetail.Runner r=null;
            try{
                ModernDetail engine=new ModernDetail(c,asset,batch*tile*tile,accel);
                r=new LocalDetail.Runner(){public void run(ByteBuffer in,ByteBuffer out)throws Exception{engine.run(in,out);}public void close(){engine.close();}public String actualBackend(){return label(accel);}};
                selfTest(r,batch*tile*tile);return r;
            }catch(Exception|LinkageError ex){
                if(r!=null)r.close();
                reason=label(accel)+": "+ex.getClass().getSimpleName()+": "+ex.getMessage();
                remember(key,reason);
                if(reason.contains("LiteRT initialize"))remember(accel?"GPU:init":"CPU:init",reason);
            }
        }
        if(accel)throw new IllegalStateException("GPU unavailable/cooldown: "+reason);
        final String note=reason;
        String cpuKey="Interpreter:"+asset;String cpuBlocked=blocked(cpuKey);
        if(cpuBlocked!=null)throw new IllegalStateException("CPU Interpreter cooldown: "+cpuBlocked);
        Interpreter net=null;
        try{
            Interpreter.Options options=new Interpreter.Options().setNumThreads(threads);
            net=new Interpreter(LocalDetail.model(c,asset),options);
            int[] shape={batch,tile,tile,1};
            if(!Arrays.equals(net.getInputTensor(0).shape(),shape))net.resizeInput(0,shape);
            net.allocateTensors();
            if(!Arrays.equals(net.getInputTensor(0).shape(),shape)||!Arrays.equals(net.getOutputTensor(0).shape(),shape))throw new IllegalStateException("Interpreter tensor shape mismatch");
            final Interpreter runner=net;
            LocalDetail.Runner r=new LocalDetail.Runner(){public void run(ByteBuffer in,ByteBuffer out){runner.run(in,out);}public void close(){runner.close();}public String actualBackend(){return "LiteRT Interpreter CPU";}public String diagnostic(){return note;}};
            selfTest(r,batch*tile*tile);return r;
        }catch(Exception|LinkageError ex){if(net!=null)net.close();remember(cpuKey,ex.getClass().getSimpleName()+": "+ex.getMessage());throw new IllegalStateException("CompiledModel and Interpreter failed: "+note+" | "+ex.getMessage(),ex);}
    }
}
