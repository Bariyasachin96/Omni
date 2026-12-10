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
#     from them, and every contrib / layout kernel (make_ops_config.py says why);
#   * everything else as the official package: Release, LTO, the CPU kernels,
#     MLAS and KleidiAI, telemetry compiled in (the app switches it off at run
#     time, OrtEnvironment.setTelemetry(false), as it always has).
# Measured (2026-12-10, NDK 30): arm64-v8a 36,307,776 -> 21,434,304 bytes,
# armeabi-v7a 25,791,800 -> 14,545,100. Every node of every catalog model, as
# loaded and as ORT_ENABLE_ALL optimizes it, has a kernel in the reduced build
# (40,205 nodes, 0 missing; a config without CumSum is caught).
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

for abi in armeabi-v7a arm64-v8a; do
  echo "== ONNX Runtime $VERSION for $abi"
  (cd "$WORK/src" && "$WORK/venv/bin/python" tools/ci_build/build.py \
    --build_dir "$WORK/build/$abi" --config Release \
    --android --android_sdk_path "$SDK" --android_ndk_path "$NDK" \
    --android_abi "$abi" --android_api "$MIN_SDK" \
    --build_shared_lib --build_java --skip_tests --parallel \
    --cmake_generator Ninja --cmake_path "$CMAKE_BIN/cmake" --enable_lto \
    --disable_ml_ops --include_ops_by_config "$ROOT/tools/ci/ort/ops.config" \
    --allow_running_as_root \
    --cmake_extra_defines onnxruntime_BUILD_UNIT_TESTS=OFF \
    ${mirror[@]+"${mirror[@]}"})
  mkdir -p "$WORK/jni/$abi"
  cp "$WORK/build/$abi/Release/libonnxruntime.so" "$WORK/build/$abi/Release/libonnxruntime4j_jni.so" "$WORK/jni/$abi/"
  ls -l "$WORK/jni/$abi"
done

# The official package of the same release, checked against Maven Central's own
# checksum, for its Java API, manifest and headers.
base=https://repo1.maven.org/maven2/com/microsoft/onnxruntime/onnxruntime-android/$VERSION/onnxruntime-android-$VERSION
for ext in aar pom; do
  curl -fsSL --retry 5 -o "$WORK/official.$ext" "$base.$ext"
  want=$(curl -fsSL --retry 5 "$base.$ext.sha1" | cut -c1-40)
  have=$(sha1sum "$WORK/official.$ext" | cut -c1-40)
  if [ "$want" != "$have" ]; then
    echo "official.$ext: sha1 $have, Maven Central says $want" >&2
    exit 1
  fi
done
python3 -I "$ROOT/tools/ci/ort/package_aar.py" "$VERSION" "$WORK/official.aar" "$WORK/official.pom" "$WORK/jni" "$REPO"
