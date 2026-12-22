#!/usr/bin/env python3
# WHAT A PIPER VOICE MODEL HOLDS, WHAT IN IT IS NEVER READ, AND WHAT ONNX
# RUNTIME'S OWN .ort FORMAT WOULD SAVE (2026-12-22).
#
# The APK ships no Piper voice: PiperVoices.kt says so ("Nothing is shipped in
# the APK: the user downloads the voices they want"), and the shipped APK's
# assets hold only the eSpeak data, its version marker and the preview
# sentences. So a voice model's size is the DOWNLOAD's and the PHONE's, never
# the APK's -- but the question "can the model be made smaller without a voice
# sounding different" is still worth an answer with numbers, and this is it.
#
#   python3 audit.py <model.onnx> [--work <dir>]
#
# It prints, for one model:
#   * the file's own weight: ir/opset, nodes, initializers, and the bytes that
#     are NOT weights (metadata_props, doc_string, value_info);
#   * dead weight: initializers no node reachable from a graph output reads,
#     and initializers whose bytes are repeated;
#   * ONNX Runtime's .ort conversion of the same model: the size it comes to,
#     and whether the audio it makes from the same phonemes is BIT-IDENTICAL
#     to the .onnx's;
#   * int8 dynamic quantization: the size it comes to and how far the audio
#     moves (it is never identical, which is why it is not done).
#
# Measured 2026-12-22 with onnx 1.23.2 / onnxruntime 1.23.2 (pip), en_US-amy-medium:
#   onnx 63,221,984 B -> .ort 63,813,688 B (+591,704, +0.94%), audio identical;
#   the fp16 variant 31,951,473 B -> .ort 64,582,592 B (+102%), audio identical;
#   int8 15,9xx,xxx B but its ConvInteger has no kernel in this build, and the
#   audio is never identical.
import argparse
import hashlib
import os
import subprocess
import sys

import numpy as np
import onnx
import onnxruntime as ort
from onnx import numpy_helper

DT = {1: 4, 10: 2, 11: 8, 6: 4, 7: 8, 2: 1, 3: 1, 4: 2, 5: 2, 9: 1, 12: 4, 13: 8}

# A fixed phoneme sequence with NOISE ZERO, so the same model always answers the
# same samples (Piper's noise_scale draws a random duration and random latent:
# at 0.667 two runs of one file differ in length). What is compared is the
# FORMAT, never a random draw -- the same way tools/verify/piper's sound section
# compares the app against Piper itself.
IDS = np.array([[1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20,
                 21, 22, 23, 24, 25, 26, 27, 28, 29, 30, 31, 32, 33, 34, 35, 36, 2]],
               dtype=np.int64)


def tensor_bytes(t):
    n = 1
    for d in t.dims:
        n *= d
    return n * DT.get(t.data_type, 4)


def used_initializers(g):
    """The initializers a node reachable from a graph output reads."""
    needed = {o.name for o in g.output}
    changed = True
    while changed:
        changed = False
        for n in g.node:
            if not any(o in needed for o in n.output):
                continue
            for i in n.input:
                if i and i not in needed:
                    needed.add(i)
                    changed = True
    return needed & {t.name for t in g.initializer}


def audio(path):
    so = ort.SessionOptions()
    so.graph_optimization_level = ort.GraphOptimizationLevel.ORT_ENABLE_ALL
    so.intra_op_num_threads = 2
    s = ort.InferenceSession(path, so, providers=['CPUExecutionProvider'])
    feed = {'input': IDS, 'input_lengths': np.array([IDS.shape[1]], dtype=np.int64),
            'scales': np.array([0.0, 1.0, 0.0], dtype=np.float32)}
    return s.run(None, feed)[0]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('model')
    ap.add_argument('--work', default=None, help='where the .ort and int8 files go')
    a = ap.parse_args()
    src = a.model
    work = a.work or os.path.dirname(os.path.abspath(src))
    size = os.path.getsize(src)

    m = onnx.load(src, load_external_data=False)
    g = m.graph
    print(f'== {os.path.basename(src)}')
    print(f'file bytes            {size:,}')
    print(f'ir {m.ir_version}  producer {m.producer_name!r} {m.producer_version}  '
          f'opset {[(o.domain or "ai.onnx", o.version) for o in m.opset_import]}')
    print(f'nodes {len(g.node)}  initializers {len(g.initializer)}  value_info {len(g.value_info)}')

    meta = sum(len(p.key) + len(p.value) for p in m.metadata_props)
    doc = len(m.doc_string) + len(g.doc_string) + sum(len(n.doc_string) for n in g.node)
    vi = sum(len(v.SerializeToString()) for v in g.value_info)
    print(f'not-weights           metadata_props {meta:,} B in {len(m.metadata_props)} entries, '
          f'doc_string {doc:,} B, value_info {vi:,} B')
    payload = sum(tensor_bytes(t) for t in g.initializer)
    print(f'weights               {payload:,} B ({100.0 * payload / size:.2f}% of the file)')

    seen = {}
    for t in g.initializer:
        b = t.raw_data if t.raw_data else numpy_helper.to_array(t).tobytes()
        seen.setdefault((hashlib.sha256(b).hexdigest(), t.data_type, tuple(t.dims)), []).append(t.name)
    dups = [v for v in seen.values() if len(v) > 1]
    by_name = {t.name: t for t in g.initializer}
    print(f'duplicate weights     {len(dups)} groups, '
          f'{sum(tensor_bytes(by_name[v[0]]) * (len(v) - 1) for v in dups):,} B repeated')
    used = used_initializers(g)
    unused = [t for t in g.initializer if t.name not in used]
    print(f'unread weights        {len(unused)} of {len(g.initializer)}, '
          f'{sum(tensor_bytes(t) for t in unused):,} B  {[t.name for t in unused][:8]}')

    # ONNX Runtime's own .ort format, by ONNX Runtime's own tool.
    ortdir = os.path.join(work, 'ort')
    os.makedirs(ortdir, exist_ok=True)
    r = subprocess.run([sys.executable, '-m', 'onnxruntime.tools.convert_onnx_models_to_ort',
                        src, '--output_dir', ortdir], capture_output=True, text=True)
    orts = sorted(f for f in os.listdir(ortdir) if f.endswith('.ort'))
    if r.returncode or not orts:
        print('.ort                  conversion failed:', (r.stderr or r.stdout).strip()[-300:])
    else:
        ort_path = os.path.join(ortdir, orts[0])
        o = os.path.getsize(ort_path)
        print(f'.ort                  {o:,} B  ({o - size:+,} B, {100.0 * (o - size) / size:+.2f}%)  {orts[0]}')
        x, y = audio(src), audio(ort_path)
        same = x.shape == y.shape and np.array_equal(x, y)
        print(f'.ort audio            {x.shape} vs {y.shape}  bit-identical {same}  '
              f'max abs diff {float(np.max(np.abs(x - y))) if x.shape == y.shape else "n/a"}')

    # int8: the only lever that would really shrink a voice, and its cost.
    try:
        from onnxruntime.quantization import QuantType, quantize_dynamic
        q = os.path.join(work, os.path.basename(src).replace('.onnx', '.int8.onnx'))
        quantize_dynamic(src, q, weight_type=QuantType.QInt8)
        qs = os.path.getsize(q)
        print(f'int8                  {qs:,} B  ({qs - size:+,} B, {100.0 * (qs - size) / size:+.2f}%)')
        try:
            x, y = audio(src).astype(np.float64), audio(q).astype(np.float64)
            d = np.abs(x - y)
            snr = 10 * np.log10((x ** 2).sum() / max((d ** 2).sum(), 1e-20))
            print(f'int8 audio            identical {np.array_equal(x, y)}  max abs diff {d.max():.6f}  '
                  f'mean abs diff {d.mean():.6f}  SNR {snr:.2f} dB')
        except Exception as e:  # no kernel for the quantized graph
            print(f'int8 audio            cannot run: {type(e).__name__}: {str(e).splitlines()[-1][:160]}')
    except Exception as e:
        print('int8                  skipped:', type(e).__name__, str(e)[:160])


if __name__ == '__main__':
    main()
