#!/usr/bin/env bash
# THE SMALLER ONNX RUNTIME SPEAKS EVERY VOICE AS THE OFFICIAL ONE (2026-12-10).
#
#   tools/verify/ortreduced/run.sh
#
# Builds tools/ci/ort's operator set for this desktop (Linux x86_64) with ONNX
# Runtime's own build.py -- the flags of tools/ci/ort/build.sh (no telemetry
# included) without the Android ones and without LTO. Which flags that leaves out, and
# what each one costs this proof, is set out below. It then:
#   1. the voices tools/verify/piper uses open on it, and an operator outside
#      the set (Det) is refused with ORT_NOT_IMPLEMENTED: the library in use IS the
#      reduced one;
#   2. tools/verify/piper runs on it (EV_ORT_NATIVE): the app's own Piper code --
#      ids, whole-model sound, the split, the streamed chunks, fp16 latents --
#      against Piper itself on the official runtime. Must be ALL PASS with the
#      same numbers as on the official library.
# Measured 2026-12-10 (on a build with telemetry still compiled in -- telemetry is
# no kernel): ALL PASS, sound IDENTICAL (hi rohan 4,195,328 samples, en kathleen
# 2,941,440), split and streamed differences equal to the official run's.
#
# WHICH OF build.sh's FLAGS THIS HARNESS DOES NOT PASS, AND WHAT EACH ONE COSTS THE
# PROOF (2026-12-29). The two command lines are meant to be read side by side, so the
# difference is stated here rather than left to a diff.
#   --android, --android_*      the host build is for the machine it runs on, which is
#                               the point: it cannot speak for bionic, the NDK or the
#                               phone's page size, and it does not pretend to.
#   --build_java                the OFFICIAL release's JNI library is used against our
#                               core through ONNX Runtime's versioned C API (libjar.sh),
#                               so the Java side is the one that ships.
#   --disable_generation_ops    ops.config keeps no generation operator, so there is
#                               nothing there for a voice to need; it does compile out
#                               generation support, which no catalogue model reaches.
#   --disable_rtti              size and metadata, not which code runs; ONNX Runtime
#                               supports both and its Android build uses this one.
#   -ffunction-sections, -fdata-sections, -Wl,-O2, --pack-dyn-relocs=android
#                               size, layout, and Android's relocation packing, which
#                               the host linker does not offer at all.
#   --enable_lto                A KNOWN, STATED GAP AND NOT AN OVERSIGHT. LTO can change
#                               generated code, so a library built without it is not the
#                               shipped one, and a difference LTO caused in the sound
#                               would not be caught here. Closing it means passing
#                               --enable_lto for the host too (it is supported off
#                               Android) and paying a much longer build, or a device run
#                               of the arm64 library. Until one of those happens, read a
#                               pass as "the operator set, the types and the feature
#                               flags are right", never as "the shipped binary computes
#                               what this one does".
# WHAT IT NOW MATCHES, so a reader knows what the run does cover: --include_ops_by_config
# (the operator set), --enable_reduced_operator_type_support (the types, added here on
# 2026-12-29 after it was found in build.sh and missing here, which had made this
# harness build a library nobody installs), --disable_ml_ops, --no_telemetry, --config
# Release, --build_shared_lib, and the seven onnxruntime_DISABLE_* defines.
#
#   ORT_HOST_WORK=<dir>     where the build goes (default tools/.cache/ort-host);
#                           an existing build is reused
#   ORT_DEPS_MIRROR=<dir>   tools/ci/ort/mirror_deps.py's mirror, where GitHub's
#                           archive downloads are refused
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
CACHE=$ROOT/tools/.cache
TOML=$ROOT/gradle/libs.versions.toml
catalog() { sed -n "s/^$1 = \"\(.*\)\"$/\1/p" "$TOML"; }
VERSION=$(catalog onnxruntime)
CMAKE_BIN=$CACHE/android-sdk/cmake/$(catalog cmake)/bin
WORK=${ORT_HOST_WORK:-$CACHE/ort-host}
PY=$CACHE/piper-venv/bin/python   # tools/verify/piper's venv: it has flatbuffers
# COMPILE ONLY, AND THIS HARNESS BUILDS A RUNTIME RATHER THAN A HARNESS
# (tools/ci/harness-compile.sh): it compiles ONNX Runtime itself with the NDK's cmake
# and needs a python venv for flatbuffers, so it stops before either. bash -n covers
# the script, and the Java it drives is compiled by the javac below when it runs.
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

[ -x "$CMAKE_BIN/cmake" ] && [ -x "$PY" ] || { echo "run tools/bootstrap.sh and tools/verify/piper/run.sh once first"; exit 1; }
export PATH=$CMAKE_BIN:$PATH
"$PY" -c "import flatbuffers" 2>/dev/null || "$PY" -m pip install --quiet "flatbuffers==25.12.19"

mkdir -p "$WORK"
[ -d "$WORK/src/.git" ] || git clone --quiet --depth 1 --branch "v$VERSION" https://github.com/microsoft/onnxruntime "$WORK/src"
mirror=()
[ -n "${ORT_DEPS_MIRROR:-}" ] && mirror=(--cmake_deps_mirror_dir "$ORT_DEPS_MIRROR")
LIB=$WORK/build/Release/libonnxruntime.so
# WARNINGS ARE NOT ERRORS IN THIS BUILD, ON PURPOSE (2026-12-29). The first CI run of
# this harness died at compile step 664 of 1362 on -Werror=maybe-uninitialized inside
# GCC 15's own <unicode>, pulled in by ONNX Runtime's logging.cc: a warning in the
# standard library's header stopped the library. --compile_no_warning_as_error is
# build.py's own answer (build_args.py: "Prevent warnings from being treated as errors
# during compile"), and build.py passes --compile-no-warning-as-error to cmake when it
# is given; what turns -Werror on in the first place is ORT's dev mode, which this flag
# turns off.
# WHY IT CANNOT HIDE A REAL FAILURE: this is the HOST build, and its whole job is a
# library with the right operator set, the right types and the right feature flags, so
# the app's own Piper code can be compared against Piper on the official runtime. A
# compiler warning cannot change any of those three. An ERROR still fails the build,
# because this demotes warnings and not errors. And the artifact that ships is built by
# the NDK's clang, which nothing here reaches.
# THE TYPE-REDUCTION FIX IS VISIBLE IN THIS BUILD'S OWN LOG: build.py prints its
# Namespace, and the 2026-12-29 run showed enable_reduced_operator_type_support=True,
# include_ops_by_config=<repo>/tools/ci/ort/ops.config, enable_lto=False and
# disable_generation_ops=False, which is what the header above says this harness does.
if [ ! -f "$LIB" ]; then
  (cd "$WORK/src" && "$PY" tools/ci_build/build.py --build_dir "$WORK/build" --config Release \
    --build_shared_lib --skip_tests --parallel --cmake_generator Ninja --cmake_path "$CMAKE_BIN/cmake" \
    --disable_ml_ops --no_telemetry --include_ops_by_config "$ROOT/tools/ci/ort/ops.config" \
    --enable_reduced_operator_type_support \
    --compile_no_warning_as_error \
    --allow_running_as_root --cmake_extra_defines onnxruntime_BUILD_UNIT_TESTS=OFF \
      onnxruntime_DISABLE_DEVICE_DISCOVERY=ON onnxruntime_DISABLE_STREAM=ON \
      onnxruntime_DISABLE_SPARSE_TENSORS=ON onnxruntime_DISABLE_OPTIONAL_TYPE=ON \
      onnxruntime_DISABLE_FLOAT8_TYPES=ON onnxruntime_DISABLE_FLOAT4_TYPES=ON \
      onnxruntime_DISABLE_STRING_TYPE=ON \
    ${mirror[@]+"${mirror[@]}"})
fi

# ONNX Runtime's own way to take its native libraries from a directory
# (onnxruntime.native.path): ours, with the official JNI library of the same
# release (it reaches the runtime through the versioned C API only).
source "$ROOT/tools/verify/libjar.sh"
ORT=$(lib_ort)
NATIVE=$WORK/native
rm -rf "$NATIVE" && mkdir -p "$NATIVE"
unzip -q -j -o "$ORT" 'ai/onnxruntime/native/linux-x64/libonnxruntime4j_jni.so' -d "$NATIVE"
cp -L "$LIB" "$NATIVE/libonnxruntime.so"

# 1. the signature models open; Det does not.
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
cat > "$T/Open.java" <<'JAVA'
import ai.onnxruntime.*;
public class Open {
    public static void main(String[] a) throws Exception {
        OrtEnvironment env = OrtEnvironment.getEnvironment();
        int bad = 0;
        for (String p : a) {
            boolean expectRefusal = p.endsWith("det.onnx");
            try (OrtSession.SessionOptions o = new OrtSession.SessionOptions()) {
                o.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
                try (OrtSession s = env.createSession(p, o)) {
                    System.out.println("opens    " + p);
                    if (expectRefusal) bad++;
                } catch (OrtException e) {
                    System.out.println("refused  " + p + "  " + e.getCode());
                    if (!expectRefusal || e.getCode() != OrtException.OrtErrorCode.ORT_NOT_IMPLEMENTED) bad++;
                }
            }
        }
        System.exit(bad);
    }
}
JAVA
"$PY" -I - "$T/det.onnx" <<'PYEOF'
import sys, onnx
from onnx import helper, TensorProto
x = helper.make_tensor_value_info('x', TensorProto.FLOAT, [3, 3])
y = helper.make_tensor_value_info('y', TensorProto.FLOAT, [])
m = helper.make_model(helper.make_graph([helper.make_node('Det', ['x'], ['y'])], 'g', [x], [y]),
                      opset_imports=[helper.make_opsetid('', 13)])
m.ir_version = 7
onnx.save(m, sys.argv[1])
PYEOF
javac -d "$T" -cp "$ORT" "$T/Open.java" 2>/dev/null
models=$(ls "$CACHE"/piper-models/*.onnx)
java -Donnxruntime.native.path="$NATIVE" -cp "$T:$ORT" Open $models "$T/det.onnx" 2>&1 | grep -v "constant_folding\|Picked up" \
  || { echo "ortreduced  FAILED: a model did not open, or Det was not refused"; exit 1; }

# 2. the Piper harness on it.
# PIPER BUILDS IN THIS HARNESS'S OWN DIRECTORY, NOT IN ITS OWN (2026-12-24): the compile gate builds the
# harnesses in parallel, and a second piper build in /tmp/ev-verify-piper is the same shared-directory race that
# put a linker error in run 51610413773 (see tools/check/harness-workdirs.sh).
# WHAT THIS PROOF INHERITS FROM THE PIPER HARNESS (2026-12-29). The piper harness's streamed comparison used to run
# the app's side on a literal 4 intra-op threads while the app speaks on availableProcessors().coerceIn(1, 4), so on
# the low-core phones the reduced runtime exists for, the app speaks on 2 or 3 and this proof measured 4. Every verdict
# this file has reported about the reduced runtime was measured on a thread count no user has. Fixed in the piper
# harness (it now lifts the app's own speakingThreads()), and this file needed no change of its own because it inherits
# that harness rather than keeping a second copy of the rule. A second copy is what went wrong in the first place.
EV_WORK="$WORK/piper" EV_ORT_NATIVE="$NATIVE" bash "$ROOT/tools/verify/piper/run.sh"
