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

# Optional static-shape variant for CompiledModel, which cannot resize inputs in
# the same manner as Interpreter. Preserve weights; specialize inferred tensors.
try:
    import flatbuffers
    from tensorflow.lite.python import schema_py_generated as schema
    fixed=Path(f"app/src/main/assets/detail_pro_fixed{size}.tflite")
    fixed.unlink(missing_ok=True)
    obj=schema.ModelT.InitFromObj(schema.Model.GetRootAsModel(source.read_bytes(),0))
    graph=obj.subgraphs[0]
    # get_tensor_details can include delegate-created temporary tensors. Only
    # indices from the serialized graph may be specialized.
    for td in many.get_tensor_details():
        idx=int(td["index"])
        if idx<0 or idx>=len(graph.tensors):
            continue
        tensor=graph.tensors[idx]
        if len(td["shape"]):
            tensor.shape=np.array(td["shape"],dtype=np.int32)
            tensor.shapeSignature=np.array(td["shape"],dtype=np.int32)
    builder=flatbuffers.Builder(1024)
    root=obj.Pack(builder)
    builder.Finish(root,file_identifier=b"TFL3")
    blob=bytes(builder.Output())
    verify=tf.lite.Interpreter(model_content=blob,num_threads=2)
    verify.allocate_tensors()
    assert list(verify.get_input_details()[0]["shape"])==[size,128,128,1]
    verify.set_tensor(verify.get_input_details()[0]["index"],batch)
    verify.invoke()
    check=verify.get_tensor(verify.get_output_details()[0]["index"])
    assert np.isfinite(check).all() and np.max(np.abs(check-actual))<.003
    fixed.write_bytes(blob)
    print(f"CompiledModel static batch {size} asset verified on CPU",flush=True)
except Exception as exc:
    print(f"Static batch {size} unavailable: {exc}",flush=True)
    raise
