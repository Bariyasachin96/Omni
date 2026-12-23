#!/usr/bin/env bash
# THE PIPER VOICE MODELS: WHAT IS IN THEM, WHAT IS DEAD, AND WHAT .ort SAVES
# (2026-12-22).
#
# THE QUESTION. The owner asked for the ONNX side to be smaller ("everything A
# to Z for the phone only"). The APK's ONNX side is the native library
# (libonnxruntime.so, tools/ci/ort) and NOTHING else: PiperVoices.kt says "Nothing
# is shipped in the APK: the user downloads the voices they want", and the shipped
# APK's assets are exactly the eSpeak data, its version marker and the preview
# sentences -- read out of build 1069 with `unzip -l`. So no voice model can be
# converted inside an APK; a voice's bytes are the DOWNLOAD's and the PHONE's.
# This script answers the next question with numbers instead of a guess: does a
# voice model carry anything its runtime never reads, and does ONNX Runtime's own
# .ort format make it smaller?
#
#   bash tools/verify/modelfmt/run.sh [<model.onnx> ...]
#
# Without arguments it fetches rhasspy's en_US-amy-medium (63 MB, the shape every
# "medium" voice has) and its fp16 variant from IhorShevchuk's collection (the
# other catalog the app reads), into tools/.cache/modelfmt.
#
# NEEDS python3 with onnx and onnxruntime, pinned in requirements.txt beside this
# script (pip install -r tools/verify/modelfmt/requirements.txt); nothing here is
# built into the app, and no file it writes is ever committed.
#
# MEASURED 2026-12-22 (onnx 1.23.2, onnxruntime 1.23.2):
#   en_US-amy-medium  63,221,984 B: 405 initializers, all 405 read by the graph,
#     0 duplicated, 0 metadata_props, 0 doc_string, 179,468 B of value_info
#     (0.28%). .ort: 63,813,688 B -- 591,704 B BIGGER (+0.94%). Audio from the
#     same phonemes: bit-identical.
#   en_US-amy-medium fp16  31,951,473 B: .ort 64,582,592 B, +102% (the converter
#     upcasts to fp32), audio bit-identical.
#   int8 dynamic quantization  18,652,561 B (-70.50%), but its ConvInteger node
#     has no kernel in ONNX Runtime's CPU EP here (NOT_IMPLEMENTED), and a
#     quantized graph is never bit-identical.
# CONCLUSION: there is nothing to strip and .ort makes a voice bigger, so no
# model is converted. The value_info is the only dead weight, and the phone
# already drops it: PiperSplit keeps no value_info in the encoder/decoder it
# writes.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
root=$(cd "$here/../../.." && pwd)
cache=${EV_MODELFMT_CACHE:-$root/tools/.cache/modelfmt}
python=${PYTHON:-python3}

if ! "$python" -c 'import onnx, onnxruntime' 2>/dev/null; then
  echo "modelfmt: needs python3 with onnx and onnxruntime (pip install onnx onnxruntime)" >&2
  exit 1
fi

models=("$@")
if [ ${#models[@]} -eq 0 ]; then
  mkdir -p "$cache"
  amy=$cache/en_US-amy-medium.onnx
  fp16=$cache/en_US-amy-medium.fp16.onnx
  [ -s "$amy" ] || curl -sSL -o "$amy" \
    "https://huggingface.co/rhasspy/piper-voices/resolve/main/en/en_US/amy/medium/en_US-amy-medium.onnx"
  [ -s "$fp16" ] || curl -sSL -o "$fp16" \
    "https://huggingface.co/IhorShevchuk/piper1-voices-fp16-quantized/resolve/main/en/en_US/amy/medium/en_US-amy-medium.onnx"
  models=("$amy" "$fp16")
fi

# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

for m in "${models[@]}"; do
  "$python" "$here/audit.py" "$m" --work "$cache"
  echo
done
