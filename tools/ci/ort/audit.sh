#!/usr/bin/env bash
# WHAT THE ANDROID BUILD OF ONNX RUNTIME ACTUALLY COMPILED (2026-12-22).
#
# The owner's rule for the engine is that everything about it is for the phone
# and nothing else: no Windows, no macOS, no Linux desktop, no iOS, no
# WebAssembly, no desktop-only execution provider, no training, no tests, no
# Python or Node binding. Most of that is already true because ONNX Runtime's
# own tools/ci_build/build.py is given --android, but "already true" is a belief
# until something reads the build's own source list and says so. This does: it
# reads the ninja file that ABI was built with, takes every source file the
# build actually compiles, and reports them by area. A source belonging to
# anything but Android fails the step, so the claim is re-checked on every
# build instead of being trusted from this comment.
#
#   bash tools/ci/ort/audit.sh <onnxruntime source> <build dir of one ABI> [record dir]
#   bash tools/ci/ort/audit.sh --prebuilt <prebuilt dir>
#
# <build dir> is the --build_dir ONNX Runtime's build.py was given for that ABI
# ($WORK/build/<abi>); a Ninja build writes build.ninja in Release/ under it.
#
# THE THIRD ARGUMENT is where the evidence is KEPT (build.sh passes $WORK/audit):
# the compiled source list and the flags that were found, one file per ABI, which
# then travel with the prebuilt artifact (tools/ci/ort/prebuilt/<key>/audit/).
#
# --prebuilt RUNS THE SAME CHECKS ON AN ARTIFACT (2026-12-22). A run that reuses
# the libraries build.sh made earlier has no ninja file, so it reads the source
# list and the flags RECORDED when those libraries were built, and it runs every
# library check on the stored bytes. Nothing is skipped: the areas, the
# providers, every forbidden source, every flag, the size and sections, the
# stripping, the packed relocations and the NNAPI export are all re-judged on
# every run, from evidence that is itself hashed in the artifact's MANIFEST.
#
# The order matters: the library's size and sections are printed BEFORE the
# checks, so a run whose checks fail still reports what it built.
set -uo pipefail

if [ "${1:-}" = --prebuilt ]; then
  MODE=prebuilt
  PDIR=${2:?usage: audit.sh --prebuilt <prebuilt dir>}
  SRC= BUILD= RECORD=
else
  MODE=source
  SRC=${1:?usage: audit.sh <onnxruntime source> <build dir of one ABI> [record dir]}
  BUILD=${2:?usage: audit.sh <onnxruntime source> <build dir>}
  RECORD=${3:-}
  PDIR=
fi

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
bad=0

# THE FLAGS THIS BUILD ADDS, and why each is here. Two of them are this
# repository's; -DANDROID and -fexceptions are the NDK's, and they are checked
# too because the flags this build adds are given as CMAKE_<X>_FLAGS_INIT, which
# is APPENDED to. Setting the plain CMAKE_<X>_FLAGS would have replaced the
# Android module's own value instead -- quietly putting RTTI back and dropping
# the ABI's flags -- and this line is what would catch that.
flag_defs() {
  printf '%s\t%s\n' \
    -DANDROID                    "the NDK's own" \
    -fexceptions                 "the NDK's own: the app catches ORT's errors" \
    -fno-rtti                    "this build: no typeid/dynamic_cast needed" \
    -ffunction-sections          "this build: so --gc-sections can collect" \
    -fdata-sections              "this build: so --gc-sections can collect" \
    -Wl,-O2                      "this build: lld string tail merging" \
    --pack-dyn-relocs=android    "this build: packed .rela.dyn"
}

# WHERE THE BYTES COME FROM: every file lands in one area, so the report says
# what the library is made of as well as what it is not.
sources_report() {  # sources_report <file of paths relative to the ORT tree>
  local rel=$1 total
  total=$(wc -l < "$rel")
  # A real ORT build compiles thousands of files. Fewer than 200 means this read
  # the wrong file (or a truncated record), and a check that cannot see its
  # subject must not report a pass: it says so and stops instead.
  if [ "$total" -lt 200 ]; then
    echo "audit: only $total source files in $rel -- not the build's list, nothing checked" >&2
    return 1
  fi
  echo "== what this ABI's build compiles: $total source files"
  area() {  # area <label> <grep pattern>
    local n
    n=$(grep -cE "$2" "$rel")
    printf '   %-36s %6s\n' "$1" "$n"
  }
  area "graph / framework / session"      '^onnxruntime/core/(graph|framework|session|common|util)/'
  area "kernels + registrations"          '^onnxruntime/core/providers/'
  area "platform layer"                   '^onnxruntime/core/platform/'
  area "graph optimizer"                  '^onnxruntime/core/optimizer/'
  area "MLAS (the CPU kernels)"           '^onnxruntime/core/mlas/'
  area "Java API / JNI"                   '^onnxruntime/java/|^cmake/onnxruntime_java'
  area "protobuf + ONNX (model format)"   '_deps/(protobuf|onnx)-|^cmake/external/(protobuf|onnx)/'
  area "abseil / flatbuffers / eigen"     '_deps/(abseil|flatbuffers|eigen)'
  area "TOTAL"                            '^'

  echo "== execution providers compiled in (directory: files)"
  grep -oE '^onnxruntime/core/providers/[^/]+/' "$rel" | cut -d/ -f4 | sort | uniq -c | sort -rn | sed 's/^/   /'
}

# THE FLAGS, from the counts the build recorded (or, on a source build, from the
# ninja file it just read). One file, one renderer, so the two paths print the
# same table and judge it the same way.
flag_report() {  # flag_report <file of "<count> <flag>" lines>
  local flags=$1 flag why count
  echo "== the flags this ABI was compiled and linked with"
  while IFS=$'\t' read -r flag why; do
    count=$(awk -v f="$flag" '$2 == f { print $1; found = 1 } END { if (!found) print 0 }' "$flags")
    if [ "${count:-0}" -gt 0 ]; then
      printf '   %-28s used (%-5s %s)\n' "$flag" "$count" "$why"
    else
      printf '   %-28s MISSING (%s)\n' "$flag" "$why"
      bad=$((bad + 1))
    fi
  done < <(flag_defs)
}

lib_report() {  # lib_report <path to a built library>
  local lib=$1
  [ -f "$lib" ] || return 0
  echo "== $(basename "$lib"): $(wc -c < "$lib") bytes"
  objdump -h "$lib" | awk '$1 ~ /^[0-9]+$/ && $3 ~ /^[0-9a-f]+$/ {print $2, $3}' |
    while read -r name sizehex; do printf '   %-24s %10d\n' "$name" "$((16#$sizehex))"; done |
    sort -k2 -rn | head -10
  echo "   exported symbols: $(readelf -W --dyn-syms "$lib" | awk '$7 != "UND" && $5 == "GLOBAL"' | wc -l)"
  if readelf -S -W "$lib" | grep -qE '\.symtab|\.debug'; then
    # ONNX Runtime's cmake strips the onnxruntime target on Android (-s); it
    # does NOT strip the JNI library, and Gradle strips that one at packaging
    # (the shipped APK's copy has no .symtab, 63,836 bytes), so only the
    # runtime library's own state is a failure here.
    if [ "$(basename "$lib")" = "libonnxruntime.so" ]; then
      echo "   NOT STRIPPED: carries .symtab or .debug sections" >&2
      bad=1
    else
      echo "   not stripped here (Gradle strips this one at packaging)"
    fi
  fi
  # THE RELOCATION ENCODING THE LOADER WILL SEE. lld's packed form (APS2)
  # stores the same relocations the same way at run time; it only changes how
  # they are written down, and it is the single biggest saving this build has
  # (-313,186 bytes of .rel.dyn on armeabi-v7a, 6.3% of the plain table, which
  # is the ratio lld's own source documents). A section that is NOT packed
  # means -Wl,--pack-dyn-relocs=android fell out of the link line, which is
  # exactly what would happen if someone replaced the variable it is set in.
  #
  # TWO THINGS MADE THIS CHECK FAIL ON A LIBRARY THAT WAS PACKED (2026-12-22,
  # runs 1103 and 1104, both ABIs): it insisted on ONE spelling of the section
  # type, and it demanded a packed table of a library that has nothing to pack.
  #   * The type. SHT_ANDROID_REL is the OS-specific value 0x60000001; readelf
  #     prints it as "LOOS+0x1" on some binutils and "SHT_ANDROID_REL" on
  #     others, so the name is accepted in either form -- and neither is present
  #     when the section is a plain REL/RELA, which is the failure this check
  #     exists for.
  #   * WHICH LIBRARY. `--pack-dyn-relocs=android` is given as
  #     CMAKE_SHARED_LINKER_FLAGS_INIT, and ONNX Runtime's cmake links the JNI
  #     library as a MODULE target, which reads CMAKE_MODULE_LINKER_FLAGS_INIT
  #     and never sees the shared line. Measured on runs 1105, 1106 and 1107:
  #     the runtime library comes out packed (DT_ANDROID_REL), the 90 KB JNI shim
  #     does not (7 RELATIVE relocations in a plain .rela.dyn, no dynamic tags).
  #     That is correct, not a regression -- the shim is stripped at packaging
  #     and packing it saves nothing, and a second copy of the flag is what the
  #     single-line rule in build.sh forbids. Packing is therefore REQUIRED of
  #     libonnxruntime.so, the library whose .rel.dyn is the ~0.95 MB saving,
  #     and the shim's state is printed and not judged.
  relative=$(readelf -W -r "$lib" 2>/dev/null | grep -cE '_RELATIVE')
  if [ "$(basename "$lib")" = "libonnxruntime.so" ]; then
    if readelf -W -S "$lib" | grep -E '\.(rel|rela)\.dyn' | grep -qE 'LOOS\+0x[12]|SHT_ANDROID_REL'; then
      echo "   relocations: packed (SHT_ANDROID_REL/RELA), $relative RELATIVE relocations"
    elif [ "${relative:-0}" -eq 0 ]; then
      echo "   relocations: none to pack (no RELATIVE relocations in this library)"
    else
      echo "   relocations: NOT PACKED -- --pack-dyn-relocs=android is missing from the link" >&2
      bad=1
    fi
    if readelf -d "$lib" | grep -qE '6000000f|60000011'; then
      echo "   dynamic tags: $(readelf -d "$lib" | grep -oE '0x6000000[0-9a-f]|0x6000001[0-9a-f]' | tr '\n' ' ')"
    elif [ "${relative:-0}" -gt 0 ]; then
      echo "   dynamic tags: MISSING DT_ANDROID_REL/RELA" >&2
      bad=1
    fi
  else
    echo "   relocations: $relative RELATIVE, not packed (a MODULE target: the flag is given to shared libraries only)"
  fi
  if readelf -W --dyn-syms "$lib" | grep -q 'OrtSessionOptionsAppendExecutionProvider_Nnapi'; then
    echo "   NNAPI: exported -- this is the OFFICIAL package, not this build" >&2
    bad=1
  fi
}

forbid_report() {  # forbid_report <file of paths relative to the ORT tree> <abi>
  local rel=$1 abi=${2:?forbid_report needs the ABI: one rule below is ABI-specific}
  echo "== what must NOT be compiled in"
  # Three third-party files are compiled on every platform and carry no code on
  # Android; they are named here rather than silently passing, because a check
  # that hides what it skipped is worth nothing:
  #   * abseil's win32_waiter.cc and protobuf's io_win32.cc: their bodies are
  #     #ifdef _WIN32, so the object is empty. They are those projects'
  #     portability shims, not Windows support.
  #   * ONNX's defs/training/defs.cc: the SCHEMAS of the ai.onnx.preview.training
  #     domain, part of the ONNX library ORT links to read a model. It registers
  #     no kernel and trains nothing; ORT's own training (orttraining/,
  #     ENABLE_TRAINING_OPS) is off and is checked separately below.
  local INERT='absl/synchronization/internal/win32_waiter\.cc|google/protobuf/io/io_win32\.cc|onnx/defs/training/defs\.cc'
  forbid() {  # forbid <what> <pattern>
    local n
    n=$(grep -E "$2" "$rel" | grep -vcE "$INERT")
    if [ "$n" = "0" ]; then
      printf '   %-52s none\n' "$1"
    else
      printf '   %-52s %s FOUND\n' "$1" "$n"
      grep -E "$2" "$rel" | grep -vE "$INERT" | head -5 | sed 's/^/      /'
      bad=$((bad + 1))
    fi
  }
  forbid "Windows"                          '(^|/)(win|windows|winapi)/|windows\.(cc|c|h)$|_win32\.|win32_'
  forbid "macOS / iOS / Apple / CoreML"     '(^|/)(darwin|apple|ios|objc|objcxx|macos|coreml)/|_apple\.|_objc\.'
  forbid "WebAssembly / Emscripten"         '(wasm|webassembly|emscripten)'
  # THE DESKTOP CPU RULE IS THE INVERSE FOR x86_64 (2026-12-29). The rule exists because a library for a
  # phone must not carry desktop kernels: arm64-v8a and armeabi-v7a reach theirs through NEON. The x86_64
  # build exists so an emulator can run OUR runtime, and on x86_64 those MLAS sources ARE the kernels, so
  # failing them would fail the build for being exactly what it is. Skipped only for that ABI, and said in
  # the output rather than passed over quietly: it is the only rule x86_64 skips.
  if [ "$abi" = x86_64 ]; then
    printf '   %-52s not applicable to x86_64 (its kernels are the desktop ones)\n' "desktop CPU (x86/x64/AVX/SSE/Power/RVV)"
  else
    forbid "desktop CPU (x86/x64/AVX/SSE/Power/RVV)" '^onnxruntime/core/mlas/lib/(x86|x64|amd64|power|rvv)/|_(avx|avx2|avx512|sse|sse2|sse4|power10|rvv)\.'
  fi
  forbid "CUDA / TensorRT / ROCm"           '(cuda|tensorrt|rocm)/|_cuda\.|_tensorrt\.'
  forbid "desktop EPs (DNNL/OpenVINO/MIGraphX/CANN/Azure)" '/providers/(dnnl|openvino|migraphx|cann|azure|vitisai|rknpu|snpe)/'
  forbid "mobile EPs this app does not use" '/providers/(nnapi|xnnpack|webgpu|qnn|coreml)/'
  forbid "training / ORTModule"             '(^|/)(orttraining|training)/|_training\.'
  forbid "tests and benchmarks"             '(^|/)(test|tests)/|_test\.(cc|cpp|c)$|/unittests?/|/perftest/'
  forbid "Python / Node / C# / Objective-C API" '(^|/)(pybind|python|nodejs|node|csharp|objectivec)/|pybind11'
  forbid "Microsoft's telemetry SDK (1DS)"  'telemetry_1ds|android_telemetry_jni|telemetry_jni'
}

if [ "$MODE" = source ]; then
  ninja=$(ls "$BUILD/build.ninja" "$BUILD/Release/build.ninja" 2>/dev/null | head -1)
  if [ -z "$ninja" ]; then
    echo "audit: no build.ninja under $BUILD -- the source list cannot be read" >&2
    exit 1
  fi

  # Every source file the build compiles, once each. A ninja file names each one
  # twice -- as the source of a build edge and inside the object path CMake
  # generates for it -- so object paths (CMakeFiles/) and CMake's own bookkeeping
  # files are dropped, and what is left is the sources the compiler read.
  grep -oE '/[^[:space:]:]+\.(cc|cpp|cxx|c|S|s|asm)' "$ninja" |
    grep -v '/CMakeFiles/' | grep -v 'CTestTestfile' | sort -u > "$work/sources"
  total=$(wc -l < "$work/sources")
  if [ "$total" -lt 200 ]; then
    echo "audit: only $total source files in $ninja -- not the build's list, nothing checked" >&2
    exit 1
  fi
  sed "s|^$SRC/||" "$work/sources" > "$work/rel"

  sources_report "$work/rel" || exit 1
  for lib in "$BUILD"/Release/libonnxruntime.so "$BUILD"/Release/libonnxruntime4j_jni.so; do
    lib_report "$lib"
  done

  # The counts the flags were found with, recorded the same way a prebuilt run
  # reads them back.
  : > "$work/flags"
  while IFS=$'\t' read -r flag why; do
    printf '%s %s\n' "$(grep -c -- "$flag" "$ninja")" "$flag" >> "$work/flags"
  done < <(flag_defs)
  flag_report "$work/flags"
  forbid_report "$work/rel" "$(basename "$BUILD")"

  if [ -n "$RECORD" ]; then
    abi=$(basename "$BUILD")
    mkdir -p "$RECORD"
    cp "$work/rel" "$RECORD/$abi.sources"
    cp "$work/flags" "$RECORD/$abi.flags"
    echo "== recorded $RECORD/$abi.sources and $abi.flags for the prebuilt artifact"
  fi
else
  if [ ! -d "$PDIR" ]; then
    echo "audit: no prebuilt directory $PDIR" >&2
    exit 1
  fi
  echo "== the source list and the flags below are the ones RECORDED when this artifact was built"
  echo "   ($PDIR/audit/); the libraries are the stored bytes, checked here"
  found=0
  for d in "$PDIR"/*/; do
    abi=$(basename "$d")
    [ "$abi" = audit ] && continue
    found=$((found + 1))
    echo "== $abi"
    for f in sources flags; do
      if [ ! -f "$PDIR/audit/$abi.$f" ]; then
        echo "audit: $PDIR/audit/$abi.$f is missing -- nothing checked for $abi" >&2
        exit 1
      fi
    done
    sources_report "$PDIR/audit/$abi.sources" || exit 1
    for lib in "$d"libonnxruntime.so "$d"libonnxruntime4j_jni.so; do
      lib_report "$lib"
    done
    flag_report "$PDIR/audit/$abi.flags"
    forbid_report "$PDIR/audit/$abi.sources" "$abi"
  done
  if [ "$found" -eq 0 ]; then
    echo "audit: no ABI directories in $PDIR -- nothing checked" >&2
    exit 1
  fi
fi

if [ "$bad" != "0" ]; then
  echo "audit: $bad of the checks above failed -- this is not the phone-only build" >&2
  exit 1
fi
echo "audit: every compiled source is for Android, and nothing else is"
