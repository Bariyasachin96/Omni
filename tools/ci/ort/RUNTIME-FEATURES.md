# What the app asks ONNX Runtime to do, and the code it never reaches

Read 2026-12-22 from `app/src/main/java/com/sachinbaria/easyvoice/PiperEngine.kt`
(the only file that touches ONNX Runtime) and the build in `build.sh`.

## The runtime path, in full

- **Execution provider: none added.** The app creates sessions with the default
  CPU provider and never calls an `add*` provider method, so NNAPI, XNNPACK,
  WebGPU, QNN and CoreML are dead weight in a package that has them.
- **Session options** (`sessionOptions()`, PiperEngine.kt 242-256): intra-op
  threads = `min(cores, 4)` for speaking and 1 for the open check, inter-op 1,
  `ALL_OPT`, the CPU arena only for a split voice's decoder, memory pattern off,
  intra/inter spinning off. Each value is there because an earlier measurement
  asked for it; none is a default nobody looked at.
- **Runs**: `OrtSession.run` with `RunOptions` carrying a terminate callback for
  stop/cancel, and `memory.enable_memory_arena_shrinkage=cpu:0` to give the
  decoder's arena back. No profiling, no optimized-model export, no custom op
  library, no EP device API, no telemetry (off at run time and not compiled in).
- **Tensors**: int64 (`input`, `input_lengths`, `sid`), float32 (`scales`, `z`),
  float16 (an fp16 voice's latent, as a `ShortBuffer`). No string, sparse,
  optional, float8 or float4 tensor is created anywhere. What the *models* carry
  is read from `catalog-ops.txt` only as an operator set (59 `ai.onnx` operators
  at opsets 13/15/16/17/18 plus `com.microsoft` Gelu), not as a per-model type
  scan: the fp16 collection is float16 by construction and every voice's inputs
  are int64 ids with float32 scales, but the claim that no model carries one of
  the disabled types rests on that reading, not on a scan of all 398 files. If
  one ever did, the app's own download-time open check (`PiperEngine.cannotOpen`)
  refuses it with `ORT_NOT_IMPLEMENTED` and the voice is never installed, so the
  failure mode is a voice that cannot be added, not a crash or wrong speech.

So the runtime *configuration* has nothing left to shave: the footprint that
remains is feature code compiled in that no run can reach.

## What `build.sh` now leaves out

| flag | what it removes | why this app cannot reach it |
| --- | --- | --- |
| `onnxruntime_DISABLE_DEVICE_DISCOVERY=ON` | probing the platform for devices through the EP device API | the CPU provider is the only one, so nothing is probed and only the CPU device is reported |
| `onnxruntime_DISABLE_STREAM=ON` | multi-stream execution | only device providers (CUDA, TensorRT) create streams; the app calls the plain run |
| `onnxruntime_DISABLE_SPARSE_TENSORS=ON` | sparse tensor types and their kernels | every tensor the app makes is dense; no model holds a sparse tensor |
| `onnxruntime_DISABLE_OPTIONAL_TYPE=ON` | the optional type | never created, never in a model |
| `onnxruntime_DISABLE_FLOAT8_TYPES=ON` | float8 types | the app and the models use float32 and float16 |
| `onnxruntime_DISABLE_FLOAT4_TYPES=ON` | float4 types | as above |
| `onnxruntime_DISABLE_STRING_TYPE=ON` | the string tensor type | the app creates no string tensor and no voice model has one |

No kernel a voice uses, no type a model or a call site uses, the graph
optimizer, and every run path are untouched. ONNX Runtime keeps its C API table
stable and refuses a disabled type at the API, which is why the Java JNI library
still compiles and links against the reduced core.

## Measured (CI, same toolchain, cache-cold build)

Run 1078 on branch `instinct/ort-runtime-features` against run 1066 on the same
base commit without the flags:

- `libonnxruntime.so` arm64-v8a: 19,627,088 -> 18,877,392 bytes (-749,696, -3.8%)
- `libonnxruntime.so` armeabi-v7a: 13,331,828 -> 12,784,392 bytes (-547,436, -4.1%)
- APK arm64-v8a (after zopfli): 19,108,301 -> 18,809,293 bytes (-299,008)
- APK armeabi-v7a (after zopfli): 18,391,511 -> 18,092,503 bytes (-299,008)
- APK universal (after zopfli): 30,409,578 -> 29,803,370 bytes (-606,208)

The build job of run 1078 succeeded: both ABIs compiled and linked, both
libraries are 16 KB aligned, `ort-inside.sh` says "smaller", and the native
exports check passed.

## What is NOT proven

The sound. `tools/verify/ortreduced/run.sh` builds this exact flag set for
Linux x86_64 and runs the app's own Piper code on it; that run has not been
done for these flags (it needs a machine that can build ONNX Runtime, which the
agent container cannot). Until it reports ALL PASS with the official run's
numbers, these flags are measured but not audio-proven.

## Composing with the other ONNX Runtime branches

These flags are additive to the operator and type reduction of
`instinct/ort-contrib-reduced` (which keeps float, float16, int8, uint8, int32,
int64 and bool: no overlap with what is disabled here) and to the linker work of
`instinct/ort-phone-only` and `instinct/ort-link-packaging`. All four edit the
`--cmake_extra_defines` block of `build.sh`, so they must be rebased one after
another, and the second one to land changes the ORT cache key again, so they
belong in one integration build. Because the operator and type reduction removes
some of the same machinery, the combined saving is less than the sum of the
parts.
