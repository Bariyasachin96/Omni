#!/usr/bin/env bash
# Every libeasyvoice.so in an APK must export ONLY the JNI entry points the VM
# resolves by name (Java_*) and JNI_OnLoad. Anything else is a symbol the
# linker had to keep and --gc-sections could not drop -- build 945 exported 698,
# almost all static libc++ (see app/src/main/cpp/exports.map). Needs a built APK.
# libeasyvoicepiper.so (the Piper bridge with eSpeak NG) is held to the same rule
# since 2026-12-09, when it gained its own JNI_OnLoad (piper_exports.map).
#   tools/check/native-exports.sh <app.apk> <release|debug>
#
# THE BUILD TYPE IS DECLARED BY THE CALLER, NOT INFERRED FROM THE APK (2026-12-29). One assertion below -
# the excluded datastore library - only means something on an APK R8 has shrunk, and a debug APK is not one.
# The first version of this tried to work that out by looking for a debuggable manifest inside the APK, which
# meant parsing a binary format to answer a question the caller could answer in one word, and its selftest
# built plain-ASCII manifests that the real UTF-16LE string pool would never match - a control testing a shape
# production does not produce. So the caller says which it built (build.yml release, tts-measure.yml debug),
# the manifest probe stays as EVIDENCE ONLY, and its disagreement with the declaration is a warning rather
# than a gate. THE LESSON, for whoever writes the next control here: build the control out of the shape
# production produces, not out of the shape that is convenient to build.
set -euo pipefail
apk=${1:?usage: native-exports.sh <apk> <release|debug>}
kind=${2:?usage: native-exports.sh <apk> <release|debug> -- the caller says which build it made, because the datastore assertion below only means something on a shrunk APK}
case $kind in release|debug) ;; *) echo "usage: native-exports.sh <apk> <release|debug> (got '$kind')" >&2; exit 2 ;; esac
# Find llvm-nm without `ls glob | head`: on CI tools/.cache does not exist, ls
# exits 2, and under pipefail + set -e that killed the script with no message
# (build 946). A plain loop over the globs cannot fail.
NM=$(command -v llvm-nm || true)
if [ -z "$NM" ]; then
  for c in "${ANDROID_HOME:-/nonexistent}"/ndk/*/toolchains/llvm/prebuilt/*/bin/llvm-nm \
           tools/.cache/android-sdk/ndk/*/toolchains/llvm/prebuilt/*/bin/llvm-nm; do
    [ -x "$c" ] && { NM=$c; break; }
  done
fi
[ -n "$NM" ] || { echo "FAIL llvm-nm not found (PATH, \$ANDROID_HOME/ndk, tools/.cache)"; exit 1; }
echo "using $NM"
work=$(mktemp -d); trap 'rm -rf "$work"' EXIT
unzip -q -o "$apk" 'lib/*/libeasyvoice.so' 'lib/*/libeasyvoicepiper.so' -d "$work" || true
fail=0; n=0; np=0
for so in "$work"/lib/*/libeasyvoicepiper.so; do
  [ -f "$so" ] || continue
  np=$((np+1))
  syms=$("$NM" -D --defined-only "$so" | awk '{print $NF}')
  extra=$(printf '%s\n' "$syms" | grep -v -E '^(Java_.*|JNI_OnLoad)$' || true)
  abi=$(basename "$(dirname "$so")")
  if [ -n "$extra" ]; then
    echo "FAIL $abi libeasyvoicepiper.so exports $(echo "$extra" | wc -l) symbol(s) beyond Java_*/JNI_OnLoad, e.g.:"; echo "$extra" | head -5
    fail=1
  else echo "ok   $abi libeasyvoicepiper.so exports only Java_* and JNI_OnLoad"; fi
  printf '%s\n' "$syms" | grep -qx 'JNI_OnLoad' || { echo "FAIL $abi libeasyvoicepiper.so lost JNI_OnLoad"; fail=1; }
  [ "$(printf '%s\n' "$syms" | grep -c '^Java_')" -ge 3 ] || { echo "FAIL $abi libeasyvoicepiper.so exports fewer than 3 Java_ entry points"; fail=1; }
done
[ "$np" -gt 0 ] || { echo "FAIL no libeasyvoicepiper.so in $apk"; fail=1; }
for so in "$work"/lib/*/libeasyvoice.so; do
  n=$((n+1))
  # Read once into a variable: `nm | grep -q` under pipefail SIGPIPEs nm and
  # reports a symbol missing that is there.
  syms=$("$NM" -D --defined-only "$so" | awk '{print $NF}')
  extra=$(printf '%s\n' "$syms" | grep -v -E '^(Java_.*|JNI_OnLoad)$' || true)
  abi=$(basename "$(dirname "$so")")
  if [ -n "$extra" ]; then
    echo "FAIL $abi exports $(echo "$extra" | wc -l) symbol(s) beyond Java_*/JNI_OnLoad, e.g.:"; echo "$extra" | head -5
    fail=1
  else echo "ok   $abi exports only Java_* and JNI_OnLoad"; fi
  # WHAT THIS USED TO ASSERT, AND WHY IT NO LONGER DOES (2026-12-28). Until the C++
  # core was deleted, this required libeasyvoice.so to export JNI_OnLoad and at least
  # six Java_ entry points. Both are impossible now by design: the core's
  # registerNatives table and the JNI_OnLoad that fed it went with tts_engine_core.cpp,
  # and exports.map names no JNI_OnLoad because nothing in the library defines one any
  # more. That is the removal working rather than a regression - and a guard that goes
  # on asserting the old world fails a library that linked correctly, which is what
  # happened to build 1327. The entry points are therefore named below instead of
  # counted, and the "only Java_*" rule above still holds for whatever is left.
  #
  # THE NAMES THE KOTLIN SIDE CALLS, ASSERTED PRESENT (2026-12-25). A count can see a
  # symbol that is EXTRA but never one that is
  # MISSING - which is how build 1253 shipped on both ABIs with no Cld2Bridge
  # functions in any library at all, because app/src/main/cpp/CMakeLists.txt never
  # listed bridge/cld2_bridge.cpp. The Kotlin detector calls exactly these five, so
  # they are named here rather than counted. Measured on the 1253 APK before the
  # fix: both ABIs failed all five. A file that is listed but stripped, or listed
  # and hidden by exports.map, fails here too - which is the case no check over the
  # source list can see.
  missing=""
  for want in detect detectWindowNative hintedScoreNative languageCode languageFromCode; do
    printf '%s\n' "$syms" | grep -qx "Java_com_sachinbaria_easyvoice_Cld2Bridge_$want" \
      || { echo "FAIL $abi libeasyvoice.so does not export Java_com_sachinbaria_easyvoice_Cld2Bridge_$want, which the Kotlin detector calls"; fail=1; missing="$missing $want"; }
  done
  # AND IT SAYS SO WHEN THEY ARE THERE (2026-12-25). The first version of this
  # assertion printed only failures, so a green step could not be told apart from
  # an assertion that never ran - the same defect as a harness with no verdict
  # line, one layer out. Build 1256 is the first to carry all five; it must read
  # as a statement, not as silence.
  [ -n "$missing" ] || echo "ok   $abi libeasyvoice.so exports the five Cld2Bridge names the Kotlin detector calls (detect, detectWindowNative, hintedScoreNative, languageCode, languageFromCode)"
done
[ "$n" -gt 0 ] || { echo "FAIL no libeasyvoice.so in $apk"; exit 1; }
# AN EXCLUDED LIBRARY MUST STAY UNUSED (2026-11-06). app/build.gradle.kts leaves
# libdatastore_shared_counter.so out because R8 removes DataStore's
# SharedCounter (the app's store is single-process). If any dex ever loads it
# again, that APK would die with UnsatisfiedLinkError, so it fails here. grep -c
# reads all of its input: grep -q under pipefail would SIGPIPE unzip and pass.
#
# AND IT ONLY MEANS ANYTHING ON A SHRUNK APK (2026-12-29). The premise is that R8 removes the SharedCounter; a
# debug build never runs R8, so the string is still in its dex, and this assertion failed a debug APK for being
# a debug APK (run 52457724012). The declared build type decides, and a skip is printed: a skipped assertion
# that reads as a passing one is the defect this file has spent a year removing.

# WHAT THE MANIFEST SAYS, AS EVIDENCE ONLY (2026-12-29). Not a gate, and it decides nothing: the caller declares
# the build type. A binary AndroidManifest.xml keeps its attribute names in a string pool, UTF-16LE on Android,
# so both encodings are looked for and neither is trusted with a verdict.
manifest_debuggable() {  # <apk>: present | absent | no-manifest
  local dump
  dump=$(unzip -p "$1" AndroidManifest.xml 2>/dev/null | od -An -tx1 | tr -d ' \n')
  [ -n "$dump" ] || { echo no-manifest; return; }
  case $dump in
    *640065006200750067006700610062006c006500*) echo present ;;   # "debuggable" as UTF-16LE
    *64656275676761626c65*) echo present ;;                        # and as ASCII, for a plain-XML APK
    *) echo absent ;;
  esac
}

datastore_check() {  # <apk> <release|debug>; prints one line, returns 1 when the assertion fails
  local apk=$1 kind=$2 uses
  if [ "$kind" = debug ]; then
    echo "skip the datastore assertion: this is a debug build, so R8 did not run and the string is expected to be there"
    return 0
  fi
  uses=$(unzip -p "$apk" 'classes*.dex' | grep -ca "datastore_shared_counter" || true)
  if [ "${uses:-0}" -gt 0 ]; then
    if unzip -l "$apk" | grep -q "libdatastore_shared_counter.so"; then
      echo "ok   the dex loads datastore_shared_counter and the library is there"
      return 0
    fi
    echo "FAIL the dex loads datastore_shared_counter, but build.gradle.kts excludes the library"
    return 1
  fi
  echo "ok   no dex loads datastore_shared_counter (the excluded library is unused)"
  return 0
}

# THE CONTROL, RUN ON EVERY INVOCATION (2026-12-29), and built out of the shape production produces: the
# synthetic manifests are written the way Android writes them, as UTF-16LE string pools, so the probe is tested
# against the bytes it will actually see. Five cases: the probe must read a UTF-16LE pool and a plain one; the
# assertion must SKIP a debug build, FAIL a release build that carries the string, and PASS a clean release one.
datastore_selftest() {  # <work dir>
  local work=$1 d out rc
  mk() {  # <dir> <utf16 or ascii> <debuggable or not> <string or clean>
    mkdir -p "$work/$1"
    python3 - "$work/$1/AndroidManifest.xml" "$2" "$3" <<'PYMAN'
import sys
path, enc, flag = sys.argv[1], sys.argv[2], sys.argv[3]
text = '<manifest package="x">' + (' android:debuggable="true"' if flag == 'debuggable' else '') + '</manifest>'
open(path, 'wb').write(text.encode('utf-16-le') if enc == 'utf16' else text.encode())
PYMAN
    printf '%s' "$([ "$4" = string ] && echo datastore_shared_counter || echo nothing_of_the_sort)" > "$work/$1/classes.dex"
    ( cd "$work/$1" && zip -q "$work/$1.apk" AndroidManifest.xml classes.dex )
  }
  mk u16-debug utf16 debuggable string
  mk u16-plain utf16 not string
  mk ascii-debug ascii debuggable string
  mk clean-release utf16 not clean
  [ "$(manifest_debuggable "$work/u16-debug.apk")" = present ] || { echo "FAIL the manifest probe cannot read a debuggable flag out of a UTF-16LE pool"; return 1; }
  [ "$(manifest_debuggable "$work/u16-plain.apk")" = absent ] || { echo "FAIL the manifest probe reports a flag that is not there"; return 1; }
  [ "$(manifest_debuggable "$work/ascii-debug.apk")" = present ] || { echo "FAIL the manifest probe cannot read a plain-XML manifest"; return 1; }
  out=$(datastore_check "$work/u16-debug.apk" debug); rc=$?
  [ "$rc" = 0 ] && printf '%s\n' "$out" | grep -q "^skip" || { echo "FAIL the datastore assertion does not skip a declared debug build"; return 1; }
  out=$(datastore_check "$work/u16-debug.apk" release); rc=$?
  [ "$rc" != 0 ] || { echo "FAIL the datastore assertion passed a release build that still carries the string: it cannot fail, so it proves nothing"; return 1; }
  out=$(datastore_check "$work/clean-release.apk" release); rc=$?
  [ "$rc" = 0 ] || { echo "FAIL the datastore assertion failed a clean release build"; return 1; }
  echo "ok   the control: the probe reads a UTF-16LE pool and a plain manifest, the assertion skips a debug build, fails a release build that carries the string, and passes a clean one"
  return 0
}

SELFTEST=$(mktemp -d)
trap 'rm -rf "$SELFTEST"' EXIT
datastore_selftest "$SELFTEST" || { echo "FAIL the datastore assertion cannot fail on a shrunk APK"; fail=1; }

# THE MANIFEST, AS EVIDENCE, EVERY RUN (2026-12-29).
said=$(manifest_debuggable "$apk")
evidence="manifest: debuggable $said; declared a $kind build (evidence only, the declaration is what decides)"
echo "$evidence"
# AND IN THE ANNOTATIONS (2026-12-29): a line that only exists in a log is a line nobody outside the runner reads,
# which is the same reason the piper harness's verdict and the segmenter's case count became notices.
echo "::notice::$evidence"
if [ "$kind" = release ] && [ "$said" = present ]; then
  echo "::warning::the manifest is debuggable but this run declared a release build"
elif [ "$kind" = debug ] && [ "$said" = absent ]; then
  echo "::warning::the manifest is not debuggable but this run declared a debug build"
fi

line=$(datastore_check "$apk" "$kind") || fail=1
echo "$line"
case $line in
  FAIL*) echo "::error::$line" ;;
  *) echo "::notice::$line" ;;
esac
exit $fail
