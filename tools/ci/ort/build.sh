#!/usr/bin/env bash
# THE ONNX RUNTIME THE APP SHIPS, BUILT SMALLER WITH ONNX RUNTIME'S OWN TOOLS
# (owner, 2026-12-10: "Jo native ka matlab native Optimisation hai ... koi bhi
# function Aisa Na Ho ki work na Karen Sare work karne chahie aur Optimisation
# bhi Rahe aur file size bhi kam ho").
#
#   bash tools/ci/ort/build.sh <maven repo dir>
#   bash tools/ci/ort/build.sh --plan          what would be built, and the key
#
# THE SAME LIBRARIES ARE NOT BUILT TWICE (2026-12-22). A build of this is 50 to
# 70 minutes, and until now every run whose cache key changed paid it again --
# and a cache is branch-scoped, so a new branch paid it again too. The result of
# this build depends on nothing but the inputs tools/ci/ort/key.sh names, so the
# result is now kept IN THE REPOSITORY under that key
# (tools/ci/ort/prebuilt/<key>/, its README is the whole procedure) and this
# script uses it:
#   * the prebuilt for the current key is there and every one of its files
#     matches its recorded sha256 -> the libraries are copied out, the audit is
#     run on them, and NOTHING IS COMPILED. Seconds, not hours.
#   * there is no prebuilt for this key, or a file's sha256 does not match -> the
#     source build below runs exactly as it always did, and its result is written
#     into the prebuilt directory so the next run is fast (EV_ORT_WRITE_PREBUILT).
#   * EV_ORT_PREBUILT=off forces the source build and writes the prebuilt too.
# Which path was taken is the first line this script prints, and both paths print
# their own seconds. Every check still runs on the prebuilt path: the audit
# re-reads the source list and the flags RECORDED when the artifact was made and
# checks the stored libraries themselves (tools/ci/ort/audit.sh --prebuilt), and
# the APK checks in .github/workflows/build.yml never knew the difference.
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
#     loader reads from API 23 up (minSdk is 26), which is what the app's own
#     native core already does (2026-11-06). No code changes; one pass over a
#     table at load.
# NOT taken, and why: --disable_exceptions (it would turn every ONNX Runtime
# error into an abort; the app CATCHES those to refuse a voice it cannot open,
# so the ~2 MB of .eh_frame and .gcc_except_table it would remove is not ours
# to remove), --minimal_build (loads only .ort models, the app downloads .onnx),
# -Oz (measured WORSE than -Os for the app's own library, 2026-11-06), -Os (it
# would trade the phone's synthesis speed for size; measured and reported
# separately, not applied).
# Measured (2026-12-10, NDK 30, unstripped libraries in the package): arm64-v8a 36,307,776 -> 19,658,016 bytes,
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
TOML=$ROOT/gradle/libs.versions.toml
catalog() { sed -n "s/^$1 = \"\(.*\)\"$/\1/p" "$TOML"; }
VERSION=$(catalog onnxruntime)
NDK_VERSION=$(catalog ndk)
CMAKE_VERSION=$(catalog cmake)
MIN_SDK=$(sed -n 's/^ *minSdk = \([0-9]*\)$/\1/p' "$ROOT/app/build.gradle.kts" | head -1)
PREBUILT_ROOT=$ROOT/tools/ci/ort/prebuilt

# THE ABIs THIS BUILD MAKES, IN ONE PLACE (2026-12-29). The two an APK ships, and x86_64 so that a device
# test can install an APK whose ONNX Runtime is ours: the emulator jobs run x86_64, and until this ABI
# existed, -PevOrtRepo together with -PevEmulatorAbis=x86_64 produced an APK with NO ONNX Runtime native
# library for the emulator at all (the repackaged package deliberately carried only the ABIs built here).
# That is why no test had ever loaded the reduced runtime on Android. x86_64 is for the proof, not for an
# APK that ships: app/build.gradle.kts adds that ABI only under -PevEmulatorAbis/-PevLatencyX86, so the
# release APK still carries the two arm libraries and its size is unchanged.
#
# THIS LIST IS PART OF THE PREBUILT KEY, so adding an ABI invalidates every prebuilt in the tree and the next
# run that builds the runtime compiles ALL THREE from source (50-70 minutes each). The order that avoids paying
# that inside a gating job: run this script once, take the command `tools/ci/ort/prebuilt.sh record` prints,
# commit the new key, and only then let a workflow pass -PevOrtRepo.
ABIS="armeabi-v7a arm64-v8a x86_64"

# THE ONE DEFINITION OF THE build.py COMMAND LINE, for both ABIs and for the key.
# The key (tools/ci/ort/key.sh) is a hash of what `--plan` prints, so this
# function is the only place a flag is written: anything added here reaches the
# key on the next run, and nothing outside it can change a library without
# changing the key. Paths that differ between machines (the SDK, the NDK, CMake,
# the build dir, and this checkout's own path) are printed as placeholders by
# --plan so a prebuilt made on a maintainer's machine and one made on a runner
# have the same key; none of them changes what is compiled.
build_args() {  # build_args <abi> <build dir>
  printf '%s\n' \
    --build_dir "$2" \
    --config Release \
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
    onnxruntime_DISABLE_STRING_TYPE=ON
}

# --plan: the complete command line for both ABIs plus the inputs that are not on
# it, and nothing built. tools/ci/ort/key.sh hashes this output, so it must not
# carry a path, a time or anything else that differs between two machines.
if [ "${1:-}" = --plan ]; then
  if [ -z "$VERSION" ] || [ -z "$MIN_SDK" ] || [ -z "$NDK_VERSION" ] || [ -z "$CMAKE_VERSION" ]; then
    echo "plan: need ONNX Runtime's version, NDK, CMake and minSdk (gradle/libs.versions.toml, app/build.gradle.kts)" >&2
    exit 1
  fi
  SDK='<sdk>'; NDK='<ndk>'; CMAKE_BIN='<cmake-bin>'
  printf '%s\n' \
    'ort-prebuilt-plan 1' \
    "onnxruntime=$VERSION" \
    "ndk=$NDK_VERSION" \
    "cmake=$CMAKE_VERSION" \
    "api=$MIN_SDK" \
    'pip=flatbuffers==25.12.19' \
    "ops.config=$(sha256sum "$ROOT/tools/ci/ort/ops.config" | cut -d' ' -f1)" \
    "make_ops_config.py=$(sha256sum "$ROOT/tools/ci/ort/make_ops_config.py" | cut -d' ' -f1)"
  for abi in $ABIS; do
    printf '%s\n' "abi=$abi"
    build_args "$abi" "<build>/$abi" | sed "s|^$ROOT/|<repo>/|"
  done
  exit 0
fi

REPO=${1:?usage: build.sh <maven repo dir>}
if [ -z "$VERSION" ] || [ -z "$MIN_SDK" ]; then
  echo "need ONNX Runtime's version and minSdk (gradle/libs.versions.toml, app/build.gradle.kts)" >&2
  exit 1
fi
WORK=${ORT_WORK:-${RUNNER_TEMP:-/tmp}/ort-build}
mkdir -p "$WORK"
started=$SECONDS


# THE PREBUILT FOR THIS KEY, IF THE REPOSITORY HAS ONE. Everything that decides
# what the libraries contain is in the key (tools/ci/ort/key.sh), so an artifact
# filed under the current key was made by exactly the command line `--plan`
# prints, and using it is not a shortcut around a check -- it is the same build,
# made once. prebuilt.sh verify refuses it unless every file's sha256 matches the
# MANIFEST.sha256 committed beside it and the recorded plan is this plan; a
# refusal is not fatal, it just means this run builds from source.
key=$(bash "$ROOT/tools/ci/ort/key.sh")
pdir=$PREBUILT_ROOT/$key

# The official package of the same release, checked against Maven Central's own
# checksum, for its Java API, manifest and headers. Maven Central rate-limits at
# times (429); Google's mirror of Maven Central serves the same files and
# checksums and is asked when Maven Central does not answer. Both paths end here:
# our two libraries in the official package's own layout, under the official
# coordinates (package_aar.py).
make_package() {
  # THE OFFICIAL PACKAGE IS IMMUTABLE, SO A CACHE OF IT IS SAFE - AND THE CACHE IS KEYED ON THE CHECKSUM, NOT ON
  # TRUST (2026-12-25). Maven Central rate-limits: run 51791032378 got sixteen consecutive 429s here and then
  # failed a plugin resolution two steps later from the same host. An Actions cache takes the 50 MB AAR off the
  # critical path, but a cached artifact that verifies itself against a cached checksum proves nothing - so the
  # .sha1 is always fetched from the network first (two small requests, mirror included), and the cached AAR is
  # used only when it matches what Maven Central says today. If even the checksum cannot be fetched, the cached
  # one is used and the line says so, because that is the one case where the verification is weaker.
  CACHE=${EV_ORT_AAR_CACHE:-$HOME/.cache/ev-ort-aar}
  mkdir -p "$CACHE"
  fetch() {  # fetch <repository path> <destination>
    local base
    for base in https://repo1.maven.org/maven2 https://maven-central.storage-download.googleapis.com/maven2; do
      curl -fsSL --retry 3 -o "$2" "$base/$1" && return 0
    done
    return 1
  }
  # fetch_checked <repository path> <ext>: the cache first, then the network, then the cached checksum alone.
  # THE LOCAL NAME IS official.<ext> AND NOTHING ELSE (2026-12-26). The cache rewrite of 2026-12-25 wrote every
  # download to official.<full repository name> (official.onnxruntime-android-1.32.0.aar) while the checksum
  # re-read below and package_aar.py both read official.<ext> - so the fetch and the verification looked for
  # different files. The .sha1 was fetched, the cached AAR verified against it and the line said so, and then
  # `cut` was handed a path that never existed: "cut: .../official.aar.sha1: No such file or directory", exit 1,
  # the step's continue-on-error swallowed it, and the build shipped the official 36.3 MB library instead of the
  # 14.0 MB one it was built for. The cache is still keyed by the repository's own file name; only the working
  # copy is named by its extension.
  fetch_checked() {
    local path=$1 ext=$2 name dest
    name=$(basename "$path")
    case "$name" in
      *.sha1)
        dest="$WORK/official.$ext.sha1"
        if fetch "$path" "$dest"; then return 0; fi
        if [ -f "$CACHE/$name" ]; then
          echo "official.$ext.sha1: Maven Central did not answer; using the cached checksum ($(cat "$CACHE/$name")). The artifact is verified against it, so this is the one case where the check is not against Maven Central's copy today." >&2
          cp "$CACHE/$name" "$dest"; return 0
        fi
        return 1 ;;
      *)
        dest="$WORK/official.$ext"
        if [ -f "$CACHE/$name" ] && [ -f "$WORK/official.$ext.sha1" ]; then
          local want have
          want=$(cut -c1-40 "$WORK/official.$ext.sha1")
          have=$(sha1sum "$CACHE/$name" | cut -c1-40)
          if [ "$want" = "$have" ]; then
            cp "$CACHE/$name" "$dest"
            echo "official.$ext: from the cache, sha1 matches Maven Central's ($want)" >&2
            return 0
          fi
          echo "official.$ext: the cached copy does not match Maven Central's sha1 ($have against $want); fetching it again" >&2
        fi
        if fetch "$path" "$dest"; then cp "$dest" "$CACHE/$name"; return 0; fi
        return 1 ;;
    esac
  }
  local path=com/microsoft/onnxruntime/onnxruntime-android/$VERSION/onnxruntime-android-$VERSION ext want have
  for ext in aar pom; do
    # THE CHECKSUM FIRST, THEN THE ARTIFACT: the order is what makes a cached artifact verifiable.
    fetch_checked "$path.$ext.sha1" "$ext" && fetch_checked "$path.$ext" "$ext" ||
      { echo "could not fetch the official $ext (nor a cached copy that matches its checksum)" >&2; exit 1; }
    want=$(cut -c1-40 "$WORK/official.$ext.sha1")
    have=$(sha1sum "$WORK/official.$ext" | cut -c1-40)
    if [ "$want" != "$have" ]; then
      echo "official.$ext: sha1 $have, Maven Central says $want" >&2
      exit 1
    fi
  done
  python3 -I "$ROOT/tools/ci/ort/package_aar.py" "$VERSION" "$WORK/official.aar" "$WORK/official.pom" "$WORK/jni" "$REPO"
}

prebuilt_ok=no
if [ "${EV_ORT_PREBUILT:-on}" != off ] && [ -d "$pdir" ]; then
  echo "== ONNX Runtime $VERSION: THE PREBUILT FOR THIS KEY IS IN THE REPOSITORY -- CHECKING IT, NOT BUILDING"
  echo "   key $key"
  echo "   in  ${pdir#"$ROOT"/}"
  if bash "$ROOT/tools/ci/ort/prebuilt.sh" verify "$pdir"; then
    prebuilt_ok=yes
  fi
fi

if [ "$prebuilt_ok" = yes ]; then
  for abi in $ABIS; do
    mkdir -p "$WORK/jni/$abi"
    cp "$pdir/$abi/libonnxruntime.so" "$pdir/$abi/libonnxruntime4j_jni.so" "$WORK/jni/$abi/"
    ls -l "$WORK/jni/$abi"
  done
  # The audit still runs, on the same two halves it always had: the source list
  # and the flags RECORDED by the build that made these bytes, and the libraries
  # themselves -- size, sections, stripping, packed relocations, no NNAPI export.
  bash "$ROOT/tools/ci/ort/audit.sh" --prebuilt "$pdir"
  make_package
  echo "== ONNX Runtime $VERSION: PREBUILT PATH took $((SECONDS - started))s (a source build is 50-70 minutes)"
  exit 0
fi

if [ -d "$pdir" ]; then
  echo "== ONNX Runtime $VERSION: that prebuilt did NOT verify (above) -- BUILDING FROM SOURCE, and writing a good one"
elif [ "${EV_ORT_PREBUILT:-on}" = off ]; then
  echo "== ONNX Runtime $VERSION: EV_ORT_PREBUILT=off -- BUILDING FROM SOURCE (50-70 minutes)"
else
  echo "== ONNX Runtime $VERSION: NO PREBUILT FOR THIS KEY ($key) -- BUILDING FROM SOURCE (50-70 minutes)"
fi
echo "   how to make the next run fast: tools/ci/ort/prebuilt/README.md"

# The SDK is asked for HERE, not at the top: the prebuilt path compiles nothing,
# so it needs no NDK, no CMake and no JDK, and a machine without them can still
# make the Maven repository from the artifact the repository already holds.
SDK=${ANDROID_HOME:?ANDROID_HOME is not set -- the source build needs the SDK (tools/ci/install-sdk.sh); the prebuilt path does not}
NDK=$SDK/ndk/$NDK_VERSION
CMAKE_BIN=$SDK/cmake/$CMAKE_VERSION/bin
if [ ! -d "$NDK" ] || [ ! -x "$CMAKE_BIN/cmake" ]; then
  echo "need NDK $NDK_VERSION and CMake $CMAKE_VERSION (tools/ci/install-sdk.sh)" >&2
  exit 1
fi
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
  local args
  mapfile -t args < <(build_args "$1" "$WORK/build/$1")
  if [ -n "${ORT_DEPS_MIRROR:-}" ]; then args+=(--cmake_deps_mirror_dir "$ORT_DEPS_MIRROR"); fi
  (cd "$WORK/src" && "$WORK/venv/bin/python" tools/ci_build/build.py "${args[@]}")
}
mkdir -p "$WORK/audit"
for abi in $ABIS; do
  echo "== ONNX Runtime $VERSION for $abi"
  abi_started=$SECONDS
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
  echo "== ONNX Runtime $VERSION for $abi: built in $((SECONDS - abi_started))s"
  mkdir -p "$WORK/jni/$abi"
  cp "$WORK/build/$abi/Release/libonnxruntime.so" "$WORK/build/$abi/Release/libonnxruntime4j_jni.so" "$WORK/jni/$abi/"
  ls -l "$WORK/jni/$abi"
  # What this ABI actually compiled, and what it produced: the phone-only
  # claim and the size, from the build itself (tools/ci/ort/audit.sh). It
  # prints the size before it judges anything, so a failed check still says
  # what was built. The third argument is where the EVIDENCE IS KEPT: the source
  # list and the flags are what a run that uses the prebuilt re-reads, so they go
  # into the artifact with the libraries, and the whole audit into its log.
  bash "$ROOT/tools/ci/ort/audit.sh" "$WORK/src" "$WORK/build/$abi" "$WORK/audit" 2>&1 |
    tee "$WORK/audit/$abi.log"
done

# WHAT THIS BUILD MADE, KEPT UNDER ITS KEY (2026-12-22). Written here, by the
# build that made it, so nothing can be filed under a key it was not built for.
# prebuilt.sh verifies it, writes MANIFEST.sha256 over every file and prints the
# one command that commits it. EV_ORT_WRITE_PREBUILT=off skips it, for a build
# that only wants the libraries.
if [ "${EV_ORT_WRITE_PREBUILT:-on}" != off ]; then
  bash "$ROOT/tools/ci/ort/prebuilt.sh" record "$WORK/jni" "$WORK/audit"
fi
make_package
echo "== ONNX Runtime $VERSION: FROM-SOURCE PATH took $((SECONDS - started))s (the prebuilt path is about a minute)"
