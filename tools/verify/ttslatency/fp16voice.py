#!/usr/bin/env python3
"""Convert one Piper voice model to weight-only float16, in the shape PiperSplit
can still cut: every float32 initializer becomes float16 plus a Cast back to
float32, except dec.conv_pre.weight, which PiperSplit reads as an initializer
(PiperSplit.kt: `initializers[convPre.inputs[1]]`) to learn the latent's element
type and channel count. Left in float32 it costs 1,376,256 B of a 63 MB voice's
saving and needs no app change.

    python3 fp16voice.py in.onnx out.onnx     # prints "before -> after (-48.34%)"

Needs python3 with onnx (pip install onnx). Nothing here is part of the app.
"""
import sys
import numpy as np
import onnx
from onnx import TensorProto, helper, numpy_helper

KEEP_FLOAT32 = {'dec.conv_pre.weight'}


def convert(src, dst):
    m = onnx.load(src)
    g = m.graph
    inits, casts = [], []
    for t in g.initializer:
        if t.data_type != TensorProto.FLOAT or t.name in KEEP_FLOAT32:
            inits.append(t)
            continue
        w = numpy_helper.to_array(t).astype(np.float16)
        inits.append(helper.make_tensor(t.name + '.fp16', TensorProto.FLOAT16, list(t.dims), w.tobytes(), raw=True))
        casts.append(helper.make_node('Cast', [t.name + '.fp16'], [t.name], name='cast_' + t.name, to=TensorProto.FLOAT))
    del g.initializer[:]
    g.initializer.extend(inits)
    nodes = list(g.node)
    del g.node[:]
    g.node.extend(casts + nodes)
    onnx.checker.check_model(m)
    onnx.save(m, dst)


if __name__ == '__main__':
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    convert(sys.argv[1], sys.argv[2])
    import os
    a, b = os.path.getsize(sys.argv[1]), os.path.getsize(sys.argv[2])
    print(f'{sys.argv[1]}: {a:,} -> {b:,} B ({100 * (b - a) / a:+.2f}%)')
