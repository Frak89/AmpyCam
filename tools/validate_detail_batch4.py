"""Optional batch-4 validation on the already working TFLite model.
No second SavedModel conversion: resize the fully convolutional graph instead.
Only publish the batch asset after successful numerical equivalence checks.
"""
from pathlib import Path
import shutil
import sys
size=int(sys.argv[1]) if len(sys.argv)>1 else 4
assert size in (2,4,8,16)
import numpy as np
import tensorflow as tf
from skimage import data

source=Path("app/src/main/assets/detail_pro.tflite")
target=Path(f"app/src/main/assets/detail_pro_batch{size}.tflite")
target.unlink(missing_ok=True)
single=tf.lite.Interpreter(model_path=str(source),num_threads=2)
single.allocate_tensors()
one=single.get_input_details()[0]
assert list(one["shape"])==[1,128,128,1]
many=tf.lite.Interpreter(model_path=str(source),num_threads=2)
details=many.get_input_details()[0]
print("Original input:",details["shape"],"signature:",details["shape_signature"],flush=True)
many.resize_tensor_input(details["index"],[size,128,128,1],strict=False)
many.allocate_tensors()
assert list(many.get_input_details()[0]["shape"])==[size,128,128,1]
assert list(many.get_output_details()[0]["shape"])==[size,128,128,1]
photo=data.camera().astype(np.float32)/255
rng=np.random.default_rng(2026)
max_error=0.
for n in range(3):
    tiles=[]
    for k in range(size):
        y,x=rng.integers(0,385,size=2)
        tile=photo[y:y+128,x:x+128]
        tile=np.clip(tile+rng.normal(0,.01,tile.shape),0,1).astype(np.float32)
        tiles.append(tile[...,None])
    batch=np.stack(tiles)
    expected=[]
    for tile in batch:
        single.set_tensor(one["index"],tile[None])
        single.invoke()
        expected.append(single.get_tensor(single.get_output_details()[0]["index"])[0])
    many.set_tensor(many.get_input_details()[0]["index"],batch)
    many.invoke()
    actual=many.get_tensor(many.get_output_details()[0]["index"])
    assert np.isfinite(actual).all()
    max_error=max(max_error,float(np.max(np.abs(actual-np.stack(expected)))))
assert max_error<.003, f"Batch output differs: {max_error}"
shutil.copyfile(source,target)
print(f"PRO batch{size} equivalence PASS: {size*3} tiles; max abs error={max_error:.7f}; runtime resize verified",flush=True)
