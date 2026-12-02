"""Rebuild the small input-dependent ONNX fixture with onnx==1.18.0.

This is a deterministic test graph, not a trained detector. Confidence equals
0.9 * mean(input), so inference must really consume the supplied RGB tensor.
"""
import base64
from pathlib import Path
import onnx
from onnx import TensorProto, helper, numpy_helper
import numpy as np

nodes = [
    helper.make_node("ReduceMean", ["images"], ["mean"], axes=[1, 2, 3], keepdims=0),
    helper.make_node("Mul", ["mean", "scale"], ["score"]),
    helper.make_node("Concat", ["coords", "score", "class_id"], ["row"], axis=0),
    helper.make_node("Reshape", ["row", "shape"], ["detections"]),
]
initializers = [
    numpy_helper.from_array(np.array([0.9], np.float32), "scale"),
    numpy_helper.from_array(np.array([8, 8, 24, 24], np.float32), "coords"),
    numpy_helper.from_array(np.array([0], np.float32), "class_id"),
    numpy_helper.from_array(np.array([1, 1, 6], np.int64), "shape"),
]
graph = helper.make_graph(nodes, "luminance_fixture",
    [helper.make_tensor_value_info("images", TensorProto.FLOAT, [1, 3, 32, 32])],
    [helper.make_tensor_value_info("detections", TensorProto.FLOAT, [1, 1, 6])], initializers)
model = helper.make_model(graph, opset_imports=[helper.make_opsetid("", 13)], ir_version=8)
onnx.checker.check_model(model)
Path(__file__).with_name("luminance.onnx.base64").write_text(base64.b64encode(model.SerializeToString()).decode() + "\n")
