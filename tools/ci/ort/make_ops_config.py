#!/usr/bin/env python3
# Write the reduced-operator config ONNX Runtime's own build takes
# (tools/ci_build/build.py --include_ops_by_config), for the ONNX Runtime the app
# ships (tools/ci/ort/build.sh).
#
#   python3 -I tools/ci/ort/make_ops_config.py <onnxruntime source> > tools/ci/ort/ops.config
#
# What is kept, and why each part is there:
#   * ai.onnx: every operator of every Piper voice model the app can download
#     (catalog-ops.txt, scanned from the published files), at every opset those
#     models import -- PLUS the ai.onnx operators ONNX Runtime's graph optimizer can
#     create (the app runs ORT_ENABLE_ALL): the ones it created when the smallest
#     model of each of the catalog's eight operator signatures was optimized by
#     ONNX Runtime 1.32 (Greater, Or, Log, Erf; 2026-12-10), and every ai.onnx
#     operator the optimizer's own sources name when they add a node. A kernel is
#     kept when a listed opset falls in its registration's version range (ORT's
#     reduce_op_kernels.py), and a node the optimizer adds takes the model's opset.
#   * com.microsoft: ONLY the kernels the CPU execution provider's own graph
#     transformers can create, plus the one the catalog's models contain (Gelu).
#     This used to be EVERY kernel of the domain (2026-12-10 to 2026-12-22), which
#     also kept the training, generation, Mixture-of-Experts, MatMulNBits and
#     quantized-LLM kernels: hundreds of kernels no Piper voice can reach, and the
#     largest removable block left in the library. CONTRIB_KERNELS below lists what
#     stays and, for each, the transformer in onnxruntime/core/optimizer that makes
#     it -- read out of ONNX Runtime 1.32's own
#     graph_transformer_utils.cc (the Level 2 and Level 3 transformer list for the
#     CPU provider), the AddNode() calls of those transformers, and
#     layout_transformation_potentially_added_ops.h for the ones the ARM layout
#     transformation adds.
#   * com.ms.internal.nhwc: ALL of it (MaxPool, AveragePool, GlobalAveragePool):
#     the NHWC layout transformer's own kernels. It is active on arm64-v8a
#     (NhwcTransformer::IsActive, i.e. MLAS's NHWC kernels), so these stay.
#   * com.microsoft.nchwc is NOT listed, and neither is org.pytorch.aten:
#     the NCHWc transformer only runs where MlasNchwcGetBlockSize() > 1, which is
#     x86 only (MLAS's NCHWc kernels are AVX; on ARM it returns 1 -- see the
#     comment on MlasNchwcGetBlockSize in mlas/lib/snchwc.cpp), and the app ships
#     arm64-v8a and armeabi-v7a only. ATen is for PyTorch-exported models that
#     carry a torch::jit graph; no voice is one.
#   * ai.onnx.ml is not listed: the build drops it (--disable_ml_ops); no voice uses
#     traditional-ML operators.
# The types: the last line restricts EVERY kernel's data types to the ones the
# catalog's models carry -- float32 weights and activations, float16 for the
# fp16-quantized catalog, int32/int64 indices and lengths, bool masks, int8/uint8
# for the quantized files (checked on a whole model's graph inputs, outputs,
# value_info and every initializer, 2026-12-22: kathleen low is FLOAT, INT32, INT64,
# BOOL and nothing else). ONNX Runtime registers a kernel per type, so leaving the
# list open also compiles double, bfloat16 and the float8 types for every operator.
# tools/ci/ort/build.sh passes --enable_reduced_operator_type_support, without which
# ONNX Runtime ignores this line.
# The app also refuses, at download, a voice ONNX Runtime cannot open
# (PiperVoices.download), so a model needing an operator this list lacks is never
# installed half-working.
import os, re, sys

HERE = os.path.dirname(os.path.abspath(__file__))
MEASURED_OPTIMIZER_OPS = {'Greater', 'Or', 'Log', 'Erf'}

# The com.microsoft kernels the CPU execution provider can ever create, with the
# transformer that creates each. Everything not named here is dropped from the
# build, so adding a transformer to ONNX Runtime (or an operator to a voice) means
# adding a line here: the check at the bottom fails if a name has no CPU kernel.
CONTRIB_KERNELS = {
    # gelu_fusion.cc: Erf-based gelu -> Gelu (the catalog's models carry Erf, and
    # the optimizer turns it into this: measured on kathleen low, 2026-12-22).
    'Gelu',
    # fast_gelu_fusion.cc: tanh-approximated gelu -> FastGelu.
    'FastGelu',
    # quick_gelu_fusion.cc: sigmoid-approximated gelu -> QuickGelu.
    'QuickGelu',
    # bias_gelu_fusion.cc: Add + gelu -> BiasGelu.
    'BiasGelu',
    # conv_activation_fusion.cc / conv_add_act_fusion.cc: Conv + activation ->
    # FusedConv (measured on kathleen low, 2026-12-22).
    'FusedConv',
    # nhwc_transformer.cc (arm64-v8a): the fused conv in NHWC layout and the NHWC
    # max pool. (NhwcConv, the unfused form, has no kernel of its own in 1.32 --
    # the transformer looks the kernel up before it rewrites, so it cannot appear.)
    'NhwcFusedConv',
    'NhwcMaxPool',
    # layout_transformation: a quantized conv in NHWC layout, and the QDQ pair
    # around it (layout_transformation_potentially_added_ops.h, kMSDomain).
    'QLinearConv',
    'QuantizeLinear',
    'DequantizeLinear',
    # matmul_add_fusion.cc / matmul_scale_fusion.cc / matmul_transpose_fusion.cc:
    # MatMul + Add / MatMul + Mul|Div (the attention scale) -> FusedMatMul
    # (measured on kathleen low, 2026-12-22).
    'FusedMatMul',
    # gemm_activation_fusion.cc: Gemm + activation -> FusedGemm (float only).
    'FusedGemm',
    # matmul_integer_to_float_fusion.cc, dynamic_quantize_matmul_fusion.cc: the
    # quantized matmuls the QDQ transformer produces.
    'MatMulIntegerToFloat',
    'DynamicQuantizeMatMul',
    # skip_layer_norm_fusion.cc, bias_skip_layer_norm_fusion.cc: the skip
    # layer-norm fusion (the catalog's models carry LayerNormalization already,
    # and the plain layer-norm fusions rewrite it to the ai.onnx operator, which
    # is in the list above).
    'SkipLayerNormalization',
    # embed_layer_norm_fusion.cc: the BERT embedding block.
    'EmbedLayerNormalization',
    # attention_fusion.cc: the packed-QKV attention (and its multi-head form).
    'Attention',
    'MultiHeadAttention',
    # The QDQ transformer's quantized attention and gemm.
    'QAttention',
    'QGemm',
}

# Every data type a voice model can carry (see the header). float16 is the
# fp16-quantized catalog, int8/uint8 its quantized files.
ALLOWED_TYPES = ['float', 'MLFloat16', 'int8_t', 'uint8_t', 'int32_t', 'int64_t', 'bool']


def main(ort_root):
    sys.path.insert(0, os.path.join(ort_root, 'tools', 'ci_build'))
    import op_registration_utils as regs

    catalog = {}
    for line in open(os.path.join(HERE, 'catalog-ops.txt')):
        if line.startswith('#') or not line.strip():
            continue
        domain, opsets, ops = line.strip().split(';')
        catalog[domain] = ([int(v) for v in opsets.split(',')], set(ops.split(',')))

    class Collect(regs.RegistrationProcessor):
        def __init__(self):
            self.found = {}

        def process_registration(self, lines, constant, operator, start_version, end_version=None, type=None):
            domain = regs.map_ort_constant_to_domain(constant, allow_unknown_constant=False)
            self.found.setdefault(domain, {}).setdefault(operator, set()).add(int(start_version))

        def ok(self):
            return True

    collect = Collect()
    for path in regs.get_kernel_registration_files(ort_root, False):
        if os.path.exists(path):
            regs.process_kernel_registration_file(path, collect)

    optimizer_dir = os.path.join(ort_root, 'onnxruntime', 'core', 'optimizer')
    named = set()
    for base, _, files in os.walk(optimizer_dir):
        for name in files:
            if name.endswith('.cc') or name.endswith('.h'):
                src = open(os.path.join(base, name), encoding='utf-8', errors='replace').read()
                named.update(re.findall(r'AddNode\([^;]*?"([A-Z][A-Za-z]+)"', src, re.S))
    onnx_kernels = set(collect.found.get('ai.onnx', {}))
    added = (named | MEASURED_OPTIMIZER_OPS) & onnx_kernels

    opsets, ops = catalog['ai.onnx']
    print('# Generated by tools/ci/ort/make_ops_config.py; see that file for what is kept and why.')
    print('ai.onnx;%s;%s' % (','.join(str(v) for v in opsets), ','.join(sorted(ops | added))))
    for domain in sorted(collect.found):
        if domain in ('ai.onnx', 'ai.onnx.ml', 'com.microsoft.nchwc', 'org.pytorch.aten'):
            continue
        found = collect.found[domain]
        if domain == 'com.microsoft':
            absent = CONTRIB_KERNELS - set(found)
            if absent:
                sys.exit('allowlisted com.microsoft operators with no CPU kernel: %s' % sorted(absent))
            kept = CONTRIB_KERNELS
        else:
            kept = set(found)
        versions = sorted(set(v for starts in found.values() for v in starts))
        print('%s;%s;%s' % (domain, ','.join(str(v) for v in versions), ','.join(sorted(kept))))
    print('!globally_allowed_types;%s' % ','.join(ALLOWED_TYPES))
    missing = (catalog.get('com.microsoft', ([], set()))[1]) - set(collect.found.get('com.microsoft', {}))
    if missing:
        sys.exit('catalog com.microsoft operators with no CPU kernel: %s' % sorted(missing))
    unlisted = (catalog.get('com.microsoft', ([], set()))[1]) - CONTRIB_KERNELS
    if unlisted:
        sys.exit('catalog com.microsoft operators not in CONTRIB_KERNELS: %s' % sorted(unlisted))


if __name__ == '__main__':
    main(sys.argv[1])
