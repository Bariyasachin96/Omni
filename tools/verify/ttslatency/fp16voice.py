#!/usr/bin/env python3
"""Convert one Piper voice model to weight-only float16, in the shape PiperSplit
can still cut: every float32 initializer becomes float16 plus a Cast back to
float32, except dec.conv_pre.weight, which PiperSplit reads as an initializer
(PiperSplit.kt: `initializers[convPre.inputs[1]]`) to learn the latent's element
type and channel count. Left in float32 it costs 1,376,256 B of a 63 MB voice's
saving and needs no app change.

    python3 fp16voice.py in.onnx out.onnx     # prints "before -> after (-48.34%)"

Needs python3 with onnx AND numpy (pip install onnx numpy). Nothing here is part
of the app.

ONE THING IT REFUSES, AND WHY. A weight that is also a graph input would come out
as a Cast node producing a graph input's name, which onnx.checker rejects, so
that fails loudly rather than quietly; no Piper voice does it, and the check
costs nothing. And a model with no Conv that PiperSplit would recognise as
dec.conv_pre stops the conversion instead of producing a file that PiperSplit
cannot cut: the cut is how the app speaks a voice, and a voice it cannot cut is
worse than one 31 MB larger.
"""
import sys
import numpy as np
import onnx
from onnx import TensorProto, helper, numpy_helper

# PiperSplit finds the Conv that reads dec.conv_pre.weight (PiperSplit.kt: opType
# "Conv", inputs[1] == dec.conv_pre.weight OR a node name starting "/dec/conv_pre")
# and then looks the WEIGHT UP BY NAME in the initializers. So the names to keep in
# float32 are the names of the weights those Convs actually read -- found the same
# way PiperSplit finds them, not assumed to be the literal string. A voice whose
# Conv is named /dec/conv_pre but whose weight initializer is called something else
# would otherwise lose the initializer PiperSplit then looks for.
CONV_PRE_WEIGHT = 'dec.conv_pre.weight'


def kept_float32(graph):
    keep = set()
    for node in graph.node:
        if node.op_type == 'Conv' and len(node.input) > 1 and (
                node.input[1] == CONV_PRE_WEIGHT or node.name.startswith('/dec/conv_pre')):
            keep.add(node.input[1])
    return keep


def convert(src, dst):
    m = onnx.load(src)
    g = m.graph
    keep = kept_float32(g)
    if not keep:
        raise SystemExit('no Conv reading ' + CONV_PRE_WEIGHT + ' (or named /dec/conv_pre) in '
                         + src + ': PiperSplit could not cut the result, so it is not converted')
    print('kept float32: ' + ', '.join(sorted(keep)))
    inits, casts = [], []
    for t in g.initializer:
        if t.data_type != TensorProto.FLOAT or t.name in keep:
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
