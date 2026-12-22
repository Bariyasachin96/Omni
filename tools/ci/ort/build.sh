#!/usr/bin/env bash
# THE ONNX RUNTIME THE APP SHIPS, BUILT SMALLER WITH ONNX RUNTIME'S OWN TOOLS
# (owner, 2026-12-10: "Jo native ka matlab native Optimisation hai ... koi bhi
# function Aisa Na Ho ki work na Karen Sare work karne chahie aur Optimisation
# bhi Rahe aur file size bhi kam ho").
#
#   bash tools/ci/ort/build.sh <maven repo dir>
#
# The official Android package (com.microsoft.onnxruntime:onnxruntime-android) is
# built with NNAPI, XNNPACK and -- since 1.24 -- WebGPU (Dawn) compiled in, plus
# every operator of every domain (its default_full_aar_build_settings.json). The
# app runs Piper's voices on the CPU and uses none of those, and the library grew
# from 19.2 MB (1.23) to 36.3 MB (1.32) on arm64. This builds the SAME release
# with ONNX Runtime's own build script (tools/ci_build/build.py) and its own
# operator reduction (--include_ops_by_config, tools/ci_build/reduce_op_kernels.py),
# with the official package's flags but the execution providers we do not use:
#   * no NNAPI, no XNNPACK, no WebGPU (the app adds no execution provider);
#   * --disable_ml_ops (ai.onnx.ml, traditional ML: no voice uses it);
#   * the operators of tools/ci/ort/ops.config: every operator of every voice
#     model the app can download, the ones ONNX Runtime's optimizer can create
#     from them, and only the contrib / layout kernels the CPU provider's own
#     transformers can produce (make_ops_config.py says which, and why) -- not the
#     training, generation, MoE, MatMulNBits and quantized-LLM kernels the domain
#     also holds (2026-12-22);
#   * only the data types a voice model carries (float, float16, int8, uint8,
#     int32, int64, bool: the config's last line), so ONNX Runtime does not
#     compile a kernel per type for double, bfloat16 and the float8 types
#     (--enable_reduced_operator_type_support, 2026-12-22);
#   * no generation kernels at all (--disable_generation_ops: BeamSearch,
#     WhisperBeamSearch, GreedySearch, Sampling -- no voice is a seq2seq model);
#   * no telemetry (--no_telemetry; owner, 2026-12-10: "han bilkul ISI tarike se
#     build karo"): the app switched it off at run time anyway
#     (OrtEnvironment.setTelemetry(false)), so nothing it did is lost and its
#     event SDK (cpp_client_telemetry) is no longer in the library;
#   * everything else as the official package: Release, LTO, the CPU kernels,
#     MLAS and KleidiAI.
#
# WHAT THE PHONE-ONLY BUILD ADDS ON TOP (owner, 2026-12-22: "sab kuchh A to Z
# phone ke liye ... koi Windows, Mac, Linux kuchh bhi nahi"). The build was
# already Android-only by ONNX Runtime's own --android path, and
# tools/ci/ort/audit.sh now READS THE BUILD's source list on every run to prove
# it: no Windows, macOS, iOS, WebAssembly, desktop or unused-provider source is
# compiled, no training, no tests, no Python or Node binding. The audit also
# prints the library's size and sections, so what follows is measured against
# the same step that refuses a non-phone source.
#
# The flags below are given as CMAKE_<X>_FLAGS_INIT, not CMAKE_<X>_FLAGS: CMake's
# Android platform module builds the ABI's flags, -fexceptions and -fno-rtti into
# those _INIT variables, and setting the plain variable would REPLACE them (the
# cache entry would already exist, so the module's value is never used) -- which
# would quietly put RTTI and the ABI's link flags back. _INIT is appended to, so
# nothing the NDK needs is lost.
#
# Four flags, each chosen because it removes work this app never does and
# cannot change what a voice sounds like:
#   * --disable_rtti: ONNX Runtime's own switch for a build with no RTTI
#     (CMAKE_ANDROID_RTTI=OFF -> -fno-rtti). Nothing in the runtime's C API
#     needs typeid or dynamic_cast; if anything did, the build stops at compile
#     time rather than misbehaving on a phone, which is the only kind of proof
#     worth having for a flag like this. Exceptions stay ON (see below).
#   * -ffunction-sections -fdata-sections: the shared library has linked with
#     --gc-sections all along (cmake/onnxruntime.cmake), but the compiler was
#     never told to put each function in its own section, so the linker had
#     nothing to collect. Now it does.
#   * -Wl,-O2: lld's own optimisation, string tail merging, the same flag the
#     app's native core took on 2026-11-06 (-1,888 bytes there, measured).
#   * -Wl,--pack-dyn-relocs=android: the library carries 1,039,344 bytes of
#     .rela.dyn (5.3% of it), almost all RELATIVE relocations for vtables and
#     static pointers. Android packs those into a compressed table that the
#     loader reads from API 23 up (minSdk is 24), which is what the app's own
#     native core already does (2026-11-06). No code changes; one pass over a
#     table at load.
# NOT taken, and why: --disable_exceptions (it would turn every ONNX Runtime
# error into an abort; the app CATCHES those to refuse a voice it cannot open,
# so the ~2 MB of .eh_frame and .gcc_except_table it would remove is not ours
# to remove), --minimal_build (loads only .ort models, the app downloads .onnx),
# -Oz (measured WORSE than -Os for the app's own library, 2026-11-06), -Os (it
# would trade the phone's synthesis speed for size; measured and reported
# separately, not applied).
# Measured (2026-12-10, NDK 30): arm64-v8a 36,307,776 -> 19,658,016 bytes,
# armeabi-v7a 25,791,800 -> 13,354,652 (21,434,304 and 14,545,100 with telemetry). Every node of every catalog model, as
# loaded and as ORT_ENABLE_ALL optimizes it, has a kernel in the reduced build
# (40,205 nodes, 0 missing; a config without CumSum is caught).
#
# PROVE IT: tools/verify/ortreduced/run.sh builds this operator set for the machine
# it runs on (Linux x86_64, ONNX Runtime's own build.py, the same flags without the
# Android ones and without LTO, which changes no kernel), opens the harness's voices
# on it, refuses an operator outside the set (Det -> ORT_NOT_IMPLEMENTED), and runs
# tools/verify/piper/run.sh on it (EV_ORT_NATIVE): the app's own Piper code against
# Piper itself on the official runtime, sample for sample. Run tools/bootstrap.sh
# and tools/verify/piper/run.sh once first, so the harness has its models. After a
# change to ops.config or to this script that is the check, not a fresh APK.
#
# The result is a Maven repository holding the official coordinates
# (package_aar.py: the official package with our two native libraries), which
# Gradle takes when given -PevOrtRepo=<that dir> (settings.gradle.kts).
#
# Environment: ANDROID_HOME with the catalog's NDK and CMake (tools/ci/install-sdk.sh);
# ORT_WORK, a scratch dir (default $RUNNER_TEMP/ort-build or /tmp/ort-build);
# ORT_JAVA_HOME, the JDK for ONNX Runtime's own Java build (default the runner's
# JDK 17, which ONNX Runtime's CI uses, else JAVA_HOME); ORT_DEPS_MIRROR, a mirror
# made by mirror_deps.py, only where GitHub's archive downloads are refused.
set -euo pipefail

ROOT=$(cd "$(dirname "$0")/../../.." && pwd)
REPO=${1:?usage: build.sh <maven repo dir>}
TOML=$ROOT/gradle/libs.versions.toml
catalog() { sed -n "s/^$1 = \"\(.*\)\"$/\1/p" "$TOML"; }
VERSION=$(catalog onnxruntime)
NDK_VERSION=$(catalog ndk)
CMAKE_VERSION=$(catalog cmake)
MIN_SDK=$(sed -n 's/^ *minSdk = \([0-9]*\)$/\1/p' "$ROOT/app/build.gradle.kts" | head -1)
SDK=${ANDROID_HOME:?ANDROID_HOME is not set}
NDK=$SDK/ndk/$NDK_VERSION
CMAKE_BIN=$SDK/cmake/$CMAKE_VERSION/bin
if [ -z "$VERSION" ] || [ -z "$MIN_SDK" ] || [ ! -d "$NDK" ] || [ ! -x "$CMAKE_BIN/cmake" ]; then
  echo "need ONNX Runtime's version, minSdk, NDK $NDK_VERSION and CMake $CMAKE_VERSION (tools/ci/install-sdk.sh)" >&2
  exit 1
fi
WORK=${ORT_WORK:-${RUNNER_TEMP:-/tmp}/ort-build}
mkdir -p "$WORK"
# Ninja comes with the SDK's CMake package.
export PATH=$CMAKE_BIN:$PATH
export ANDROID_HOME=$SDK ANDROID_NDK_HOME=$NDK
java_home=${ORT_JAVA_HOME:-${JAVA_HOME_17_X64:-${JAVA_HOME:-}}}
[ -n "$java_home" ] && export JAVA_HOME=$java_home

# ONNX Runtime's source at the release the app's catalog names.
if [ ! -d "$WORK/src/.git" ]; then
  git clone --quiet --depth 1 --branch "v$VERSION" https://github.com/microsoft/onnxruntime "$WORK/src"
fi
if [ "$(cat "$WORK/src/VERSION_NUMBER")" != "$VERSION" ]; then
  echo "$WORK/src is not ONNX Runtime $VERSION" >&2
  exit 1
fi

# Its operator-reduction tool reads the config through the flatbuffers module.
[ -x "$WORK/venv/bin/python" ] || python3 -m venv "$WORK/venv"
"$WORK/venv/bin/pip" install --quiet "flatbuffers==25.12.19"

mirror=()
if [ -n "${ORT_DEPS_MIRROR:-}" ]; then mirror=(--cmake_deps_mirror_dir "$ORT_DEPS_MIRROR"); fi

# ONNX Runtime's own Java build ends each ABI with Gradle packaging ITS OWN AAR
# (onnxruntime_java.cmake attaches that step to the JNI library, unconditionally
# on Android), and that Gradle fetches its plugins from Maven Central. A
# transient network failure there or in a dependency download (Maven Central's
# 429, a reset connection) is retried, as tools/ci/gradle-retry.sh retries our
# own Gradle; any other failure stops at once.
TRANSIENT='Could not (find|resolve|GET|HEAD|download)|status code 429|Too Many Requests|Connection reset|Read timed out|connect timed out|Premature end of Content-Length|502 Bad Gateway|503 Service|504 Gateway|Failed to download|Could not resolve host|Couldn.t connect to server'
# RUNTIME FEATURES THE APP NEVER REACHES (2026-12-22). ONNX Runtime compiles, by
# default, machinery for what this app's own inference code never asks for: the
# app adds NO execution provider (the CPU one only), runs plain
# OrtSession.run with dense int64/float32/float16 tensors, and never touches
# sparse tensors, the optional type, float8/float4 or string tensors. Each flag
# below removes that code at compile time; none of them changes a kernel, a type
# the models or the app use, the graph optimizer, or anything a run does.
#   * DISABLE_DEVICE_DISCOVERY: ONNX Runtime probes the platform for devices
#     through the EP device API; with the CPU provider alone nothing is probed
#     and only the CPU device is reported (the option's own words).
#   * DISABLE_STREAM: multi-stream execution, which only device providers
#     (CUDA, TensorRT) create; the CPU provider runs no stream, and the app calls
#     the plain run.
#   * DISABLE_SPARSE_TENSORS, DISABLE_OPTIONAL_TYPE, DISABLE_FLOAT8_TYPES,
#     DISABLE_FLOAT4_TYPES, DISABLE_STRING_TYPE: element types no voice model
#     holds and the app never creates (PiperEngine makes LongBuffer, FloatBuffer
#     and FLOAT16 ShortBuffer tensors only). ONNX Runtime keeps the C API stable
#     (the Java JNI library still links), it just refuses those types.
# The proof they change nothing that is heard is the same one the operator
# reduction carries: tools/verify/ortreduced/run.sh builds this exact flag set
# for this desktop and runs the app's own Piper code on it (sound IDENTICAL to
# Piper), and CI's build prints both ABIs' sizes.
build_abi() {
  (cd "$WORK/src" && "$WORK/venv/bin/python" tools/ci_build/build.py \
    --build_dir "$WORK/build/$1" --config Release \
    --android --android_sdk_path "$SDK" --android_ndk_path "$NDK" \
    --android_abi "$1" --android_api "$MIN_SDK" \
    --build_shared_lib --build_java --skip_tests --parallel \
    --cmake_generator Ninja --cmake_path "$CMAKE_BIN/cmake" --enable_lto --disable_rtti \
    --disable_ml_ops --no_telemetry --include_ops_by_config "$ROOT/tools/ci/ort/ops.config" \
    --enable_reduced_operator_type_support --disable_generation_ops \
    --allow_running_as_root \
    --cmake_extra_defines onnxruntime_BUILD_UNIT_TESTS=OFF \
      "CMAKE_C_FLAGS_INIT=-ffunction-sections -fdata-sections" \
      "CMAKE_CXX_FLAGS_INIT=-ffunction-sections -fdata-sections" \
      "CMAKE_SHARED_LINKER_FLAGS_INIT=-Wl,-O2 -Wl,--pack-dyn-relocs=android" \
      onnxruntime_DISABLE_DEVICE_DISCOVERY=ON \
      onnxruntime_DISABLE_STREAM=ON \
      onnxruntime_DISABLE_SPARSE_TENSORS=ON \
      onnxruntime_DISABLE_OPTIONAL_TYPE=ON \
      onnxruntime_DISABLE_FLOAT8_TYPES=ON \
      onnxruntime_DISABLE_FLOAT4_TYPES=ON \
      onnxruntime_DISABLE_STRING_TYPE=ON \
    ${mirror[@]+"${mirror[@]}"})
}
for abi in armeabi-v7a arm64-v8a; do
  echo "== ONNX Runtime $VERSION for $abi"
  log="$WORK/build-$abi.log"
  for attempt in 1 2 3; do
    if build_abi "$abi" 2>&1 | tee "$log"; then break; fi
    if [ "$attempt" -lt 3 ] && grep -qE "$TRANSIENT" "$log"; then
      echo "ONNX Runtime $abi: a transient network failure (attempt $attempt of 3), trying again"
      sleep $((attempt * 30))
      continue
    fi
    echo "ONNX Runtime $abi did not build" >&2
    exit 1
  done
  mkdir -p "$WORK/jni/$abi"
  cp "$WORK/build/$abi/Release/libonnxruntime.so" "$WORK/build/$abi/Release/libonnxruntime4j_jni.so" "$WORK/jni/$abi/"
  ls -l "$WORK/jni/$abi"
  # What this ABI actually compiled, and what it produced: the phone-only
  # claim and the size, from the build itself (tools/ci/ort/audit.sh). It
  # prints the size before it judges anything, so a failed check still says
  # what was built.
  bash "$ROOT/tools/ci/ort/audit.sh" "$WORK/src" "$WORK/build/$abi"
done

# The official package of the same release, checked against Maven Central's own
# checksum, for its Java API, manifest and headers. Maven Central rate-limits at
# times (429); Google's mirror of Maven Central serves the same files and
# checksums and is asked when Maven Central does not answer.
fetch() {  # fetch <repository path> <destination>
  local base
  for base in https://repo1.maven.org/maven2 https://maven-central.storage-download.googleapis.com/maven2; do
    curl -fsSL --retry 3 -o "$2" "$base/$1" && return 0
  done
  return 1
}
path=com/microsoft/onnxruntime/onnxruntime-android/$VERSION/onnxruntime-android-$VERSION
for ext in aar pom; do
  fetch "$path.$ext" "$WORK/official.$ext" && fetch "$path.$ext.sha1" "$WORK/official.$ext.sha1" ||
    { echo "could not fetch the official $ext" >&2; exit 1; }
  want=$(cut -c1-40 "$WORK/official.$ext.sha1")
  have=$(sha1sum "$WORK/official.$ext" | cut -c1-40)
  if [ "$want" != "$have" ]; then
    echo "official.$ext: sha1 $have, Maven Central says $want" >&2
    exit 1
  fi
done
python3 -I "$ROOT/tools/ci/ort/package_aar.py" "$VERSION" "$WORK/official.aar" "$WORK/official.pom" "$WORK/jni" "$REPO"
