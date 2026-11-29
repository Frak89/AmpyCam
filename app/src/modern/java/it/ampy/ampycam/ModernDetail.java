package it.ampy.ampycam;

import android.content.Context;
import com.google.ai.edge.litert.Accelerator;
import com.google.ai.edge.litert.CompiledModel;
import com.google.ai.edge.litert.Environment;
import com.google.ai.edge.litert.TensorBuffer;
import com.google.android.gms.litert.LiteRt;
import com.google.android.gms.litert.client.LiteRtInitializationOptions;
import com.google.android.gms.tasks.Tasks;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** Modern LiteRT runtime via Google Play services. Resources reused per group sequence.
 * GPU requested explicitly; no claim that every operator runs on GPU. */
final class ModernDetail implements AutoCloseable {
    private Environment env;
    private CompiledModel model;
    private List<TensorBuffer> inputs,outputs;
    private final float[] values;
    ModernDetail(Context context,String asset,int count,boolean gpu)throws Exception{
        values=new float[count];
        String stage="initialize";
        try{
            if(gpu){
                LiteRtInitializationOptions options=LiteRtInitializationOptions.builder().setEnableGpu(true).build();
                env=Tasks.await(LiteRt.initialize(context.getApplicationContext(),options),15,TimeUnit.SECONDS);
                if(!env.getAvailableAccelerators().contains(Accelerator.GPU))throw new IllegalStateException("LiteRT GPU unavailable");
            }else env=Tasks.await(LiteRt.initialize(context.getApplicationContext()),15,TimeUnit.SECONDS);
            stage="compile "+asset+" accelerators="+env.getAvailableAccelerators();
            model=CompiledModel.create(context.getAssets(),asset,new CompiledModel.Options(gpu?Accelerator.GPU:Accelerator.CPU),env);
            stage="create buffers "+asset;
            inputs=model.createInputBuffers();outputs=model.createOutputBuffers();
            if(inputs.size()!=1||outputs.size()!=1)throw new IllegalStateException("Unexpected model buffers");
        }catch(Exception ex){close();throw new IllegalStateException("LiteRT "+stage+": "+ex.getClass().getSimpleName()+": "+ex.getMessage(),ex);}catch(Error ex){close();throw ex;}
    }
    void run(ByteBuffer in,ByteBuffer out)throws Exception{
        in.rewind();for(int i=0;i<values.length;i++)values[i]=in.getFloat();
        inputs.get(0).writeFloat(values);model.run(inputs,outputs);
        float[] result=outputs.get(0).readFloat();
        if(result.length!=values.length)throw new IllegalStateException("LiteRT output shape mismatch");
        out.clear();for(float value:result){if(!Float.isFinite(value))throw new IllegalStateException("Nonfinite LiteRT output");out.putFloat(value);}out.rewind();
    }
    @Override public void close(){
        if(outputs!=null)for(TensorBuffer b:outputs)try{b.close();}catch(Exception ignored){}
        if(inputs!=null)for(TensorBuffer b:inputs)try{b.close();}catch(Exception ignored){}
        if(model!=null)try{model.close();}catch(Exception ignored){}
        if(env!=null)try{env.close();}catch(Exception ignored){}
        outputs=null;inputs=null;model=null;env=null;
    }
}
