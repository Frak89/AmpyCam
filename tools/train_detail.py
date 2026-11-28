"""Train an experimental 64x64 luminance residual CNN using procedural edges and textures.
No downloaded photos, no external inference. Not a benchmarked photographic SR model.
"""
from pathlib import Path
import numpy as np
import tensorflow as tf
tf.keras.utils.set_random_seed(2026)
rng=np.random.default_rng(2026)
y,x=np.mgrid[0:64,0:64].astype(np.float32)/63
images=[]
for _ in range(600):
    a=np.full((64,64),rng.uniform(.15,.85),np.float32)
    for k in range(5):
        angle=rng.uniform(0,6.28); pos=x*np.cos(angle)+y*np.sin(angle)
        a+=rng.uniform(-.19,.19)*np.sin(pos*rng.uniform(8,90)+rng.uniform(0,6.28))
        if k<2: a+=rng.uniform(-.28,.28)*(pos>rng.uniform(-.5,1.2))
    images.append(np.clip(a,0,1))
hi=np.asarray(images,dtype=np.float32)[...,None]
lo=tf.image.resize(tf.image.resize(hi,[32,32],method='area'),[64,64],method='bilinear').numpy()
lo=np.clip(lo+rng.normal(0,.012,lo.shape),0,1).astype(np.float32)
inp=tf.keras.Input(batch_shape=(1,64,64,1))
# Train with dynamic batch, export with fixed tile dimensions.
train_in=tf.keras.Input(shape=(64,64,1))
conv1=tf.keras.layers.Conv2D(8,3,padding='same',activation='relu')
conv2=tf.keras.layers.Conv2D(8,3,padding='same',activation='relu')
conv3=tf.keras.layers.Conv2D(1,3,padding='same')
add=tf.keras.layers.Add()
def net(z): return add([z,conv3(conv2(conv1(z)))])
training=tf.keras.Model(train_in,net(train_in))
training.compile(optimizer='adam',loss='mae')
training.fit(lo,hi,batch_size=16,epochs=5,validation_split=.1,verbose=2)
export=tf.keras.Model(inp,net(inp))
# Export SavedModel first for compatibility with TF 2.16/Keras 3.
export.export('/tmp/ampy_detail_saved')
converter=tf.lite.TFLiteConverter.from_saved_model('/tmp/ampy_detail_saved')
p=Path('app/src/main/assets/detail.tflite');p.parent.mkdir(parents=True,exist_ok=True)
p.write_bytes(converter.convert())
print('Model:',p,p.stat().st_size)

# Verify the exported model with real inference, not just serialization.
interpreter=tf.lite.Interpreter(model_path=str(p))
interpreter.allocate_tensors()
interpreter.set_tensor(interpreter.get_input_details()[0]['index'],lo[-1:])
interpreter.invoke()
result=interpreter.get_tensor(interpreter.get_output_details()[0]['index'])
assert result.shape==(1,64,64,1) and np.isfinite(result).all()
print('TFLite inference PASS; input MAE',float(np.mean(np.abs(lo[-1:]-hi[-1:]))),'output MAE',float(np.mean(np.abs(result-hi[-1:]))))
