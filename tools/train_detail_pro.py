"""Train compact photographic residual restoration CNN; held-out photo test.
Training photos: scikit-image coffee and Chelsea (CC0), astronaut (NASA public domain).
Holdout: scikit-image camera, not included in training. Synthetic degradations only.
"""
from pathlib import Path
import numpy as np
import tensorflow as tf
from skimage import data
from scipy.ndimage import gaussian_filter
tf.keras.utils.set_random_seed(2026)
rng=np.random.default_rng(2026)
def luminance(a):
    a=np.asarray(a,dtype=np.float32)/255
    return a if a.ndim==2 else a[...,:3]@np.array([.299,.587,.114],np.float32)
def patches(images,n):
    out=[]
    for i in range(n):
        a=images[i%len(images)]
        y=rng.integers(0,a.shape[0]-63);x=rng.integers(0,a.shape[1]-63)
        b=a[y:y+64,x:x+64]
        b=np.rot90(b,int(rng.integers(0,4)))
        if rng.random()<.5:b=b[:,::-1]
        out.append(b)
    return np.asarray(out,np.float32)[...,None]
def degrade(hi):
    out=[]
    for a in hi:
        b=gaussian_filter(a[...,0],rng.uniform(.35,1.3))
        size=int(rng.choice([32,40,48,64]))
        b=tf.image.resize(tf.image.resize(b[...,None],[size,size],method='area'),[64,64],method='bilinear').numpy()
        b=np.clip(b+rng.normal(0,rng.uniform(.002,.02),b.shape),0,1)
        out.append(b)
    return np.asarray(out,np.float32)
hi=patches([luminance(data.coffee()),luminance(data.chelsea()),luminance(data.astronaut())],1200)
lo=degrade(hi)
test_hi=patches([luminance(data.camera())],96)
test_lo=degrade(test_hi)
inp=tf.keras.Input(shape=(None,None,1))
x=tf.keras.layers.Conv2D(24,3,padding='same',activation='relu')(inp)
for _ in range(2):
    residual=x
    x=tf.keras.layers.Conv2D(24,3,padding='same',activation='relu')(x)
    x=tf.keras.layers.Conv2D(24,3,padding='same')(x)
    x=tf.keras.layers.ReLU()(tf.keras.layers.Add()([x,residual]))
x=tf.keras.layers.Conv2D(1,3,padding='same',kernel_initializer='zeros')(x)
out=tf.keras.layers.Add()([inp,x])
net=tf.keras.Model(inp,out)
net.compile(optimizer=tf.keras.optimizers.Adam(.001),loss='mae')
net.fit(lo,hi,batch_size=16,epochs=7,verbose=2,validation_split=.1)
fixed=tf.keras.Input(batch_shape=(1,128,128,1))
export=tf.keras.Model(fixed,net(fixed))
export.export('/tmp/ampy_detail_pro_saved')
conv=tf.lite.TFLiteConverter.from_saved_model('/tmp/ampy_detail_pro_saved')
conv.optimizations=[tf.lite.Optimize.DEFAULT]
# Keep floating point I/O and weights for broad delegate compatibility.
conv.target_spec.supported_types=[tf.float16]
p=Path('app/src/main/assets/detail_pro.tflite')
p.write_bytes(conv.convert())
it=tf.lite.Interpreter(model_path=str(p))
it.allocate_tensors()
pred=[]
for image in test_lo:
    tile=np.pad(image,((32,32),(32,32),(0,0)),mode='edge')
    it.set_tensor(it.get_input_details()[0]['index'],tile[None])
    it.invoke()
    pred.append(it.get_tensor(it.get_output_details()[0]['index'])[0,32:96,32:96,:])
pred=np.clip(np.asarray(pred),0,1)
assert np.isfinite(pred).all()
def psnr(a,b):
    return float(-10*np.log10(max(1e-12,np.mean((a-b)**2))))
baseline=psnr(test_lo,test_hi); restored=psnr(pred,test_hi)
print(f'PRO held-out camera patches: PSNR {baseline:.3f} -> {restored:.3f} dB; params={net.count_params()} bytes={p.stat().st_size}')
assert restored>baseline, 'Pro model did not improve held-out synthetic degradation'

# Export with a concrete, fixed-shape serving signature. Keras Model.export()
# may generalize the batch dimension even when a fixed Input was supplied.
class FixedBatchFour(tf.Module):
    def __init__(self, model):
        super().__init__()
        self.model=model

    @tf.function(input_signature=[tf.TensorSpec([4,128,128,1],tf.float32,name='image')])
    def serve(self, image):
        result=self.model(image,training=False)
        return {'restored':tf.ensure_shape(result,[4,128,128,1])}

module=FixedBatchFour(net)
signature=module.serve.get_concrete_function()
tf.saved_model.save(module,'/tmp/ampy_detail_pro_batch4_saved',signatures={'serving_default':signature})
conv4=tf.lite.TFLiteConverter.from_saved_model('/tmp/ampy_detail_pro_batch4_saved',signature_keys=['serving_default'])
conv4.optimizations=[tf.lite.Optimize.DEFAULT]
conv4.target_spec.supported_types=[tf.float16]
p4=Path('app/src/main/assets/detail_pro_batch4.tflite')
p4.write_bytes(conv4.convert())
it4=tf.lite.Interpreter(model_path=str(p4))
expected=[4,128,128,1]
details=it4.get_input_details()[0]
print(f'PRO batch4 input shape={details["shape"]}; signature={details["shape_signature"]}')
# Some converter versions retain a dynamic batch. Validate the same explicit
# resize/allocate sequence used by the Android runtime in that case.
if list(details['shape'])!=expected:
    it4.resize_tensor_input(details['index'],expected,strict=False)
it4.allocate_tensors()
assert list(it4.get_input_details()[0]['shape'])==expected
assert list(it4.get_output_details()[0]['shape'])==expected
batch=np.stack([np.pad(im,((32,32),(32,32),(0,0)),mode='edge') for im in test_lo[:4]])
it4.set_tensor(it4.get_input_details()[0]['index'],batch)
it4.invoke()
result4=np.clip(it4.get_tensor(it4.get_output_details()[0]['index'])[:,32:96,32:96,:],0,1)
assert np.isfinite(result4).all()
error=float(np.max(np.abs(result4-pred[:4])))
print(f'PRO batch4 equivalence max abs error={error:.7f}; bytes={p4.stat().st_size}')
assert error<0.003, 'Batch4 output diverges from single inference'
