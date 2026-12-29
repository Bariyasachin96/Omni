#!/usr/bin/env bash
# Every libeasyvoice.so in an APK must export ONLY the JNI entry points the VM
# resolves by name (Java_*) and JNI_OnLoad. Anything else is a symbol the
# linker had to keep and --gc-sections could not drop -- build 945 exported 698,
# almost all static libc++ (see app/src/main/cpp/exports.map). Needs a built APK.
# libeasyvoicepiper.so (the Piper bridge with eSpeak NG) is held to the same rule
# since 2026-12-09, when it gained its own JNI_OnLoad (piper_exports.map).
#   tools/check/native-exports.sh <app.apk>
set -euo pipefail
apk=${1:?usage: native-exports.sh <apk>}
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
# AND IT ONLY MEANS ANYTHING ON AN APK R8 HAS SHRUNK (2026-12-29). The premise is that R8 removes the
# SharedCounter; a debug build never runs R8, so the string is still in its dex and this assertion failed a
# debug APK for being a debug APK - run 52457724012, the measure job's step, after every export check inside it
# had passed. So the assertion asks first whether it is looking at a shrunk APK, and says out loud when it
# skips: a skipped assertion that reads as a passing one is the defect this file has spent a year removing.
#
# WHICH WAY IT ASKS. A debuggable manifest is the signal AGP leaves on an unshrunk build, and it is read out of
# the manifest's string pool, so it needs no aapt2 and no SDK. If the signal is ever wrong the failure is in the
# safe direction: an APK that looks shrunk is asserted on, which is today's behaviour, rather than an assertion
# that quietly stopped running.
is_debuggable() {  # <apk>
  unzip -p "$1" AndroidManifest.xml 2>/dev/null | grep -aq "debuggable"
}

# THE NEGATIVE CONTROL, RUN ON EVERY INVOCATION (2026-12-29). An assertion that has just been taught to skip is
# an assertion that could skip always, and nobody would notice. So three synthetic APKs go through the same
# code: one debuggable and carrying the string, which must SKIP; one shrunk and carrying the string, which must
# FAIL; one shrunk and clean, which must PASS. If the middle one does not fail, this check is not checking.
datastore_selftest() {
  local work=$1 d
  for d in debug-with-string shrunk-with-string shrunk-clean; do mkdir -p "$work/$d"; done
  printf '<manifest android:debuggable="true"/>' > "$work/debug-with-string/AndroidManifest.xml"
  printf 'datastore_shared_counter' > "$work/debug-with-string/classes.dex"
  printf '<manifest package="x"/>' > "$work/shrunk-with-string/AndroidManifest.xml"
  printf 'datastore_shared_counter' > "$work/shrunk-with-string/classes.dex"
  printf '<manifest package="x"/>' > "$work/shrunk-clean/AndroidManifest.xml"
  printf 'nothing of the sort' > "$work/shrunk-clean/classes.dex"
  local out rc
  for d in debug-with-string shrunk-with-string shrunk-clean; do
    ( cd "$work/$d" && zip -q "$work/$d.apk" AndroidManifest.xml classes.dex )
  done
  out=$(datastore_check "$work/debug-with-string.apk"); rc=$?
  [ "$rc" = 0 ] && printf '%s\n' "$out" | grep -q "^skip" || { echo "FAIL the datastore assertion does not skip an unshrunk APK"; return 1; }
  out=$(datastore_check "$work/shrunk-with-string.apk"); rc=$?
  [ "$rc" != 0 ] || { echo "FAIL the datastore assertion passed a shrunk APK that still carries the string: it cannot fail, so it proves nothing"; return 1; }
  out=$(datastore_check "$work/shrunk-clean.apk"); rc=$?
  [ "$rc" = 0 ] || { echo "FAIL the datastore assertion failed a shrunk APK that is clean"; return 1; }
  echo "ok   the datastore assertion skips an unshrunk APK, fails a shrunk one that carries the string, and passes a clean one"
  return 0
}

datastore_check() {  # <apk>; prints one line, returns 1 when the assertion fails
  local apk=$1 uses
  if is_debuggable "$apk"; then
    echo "skip the datastore assertion: this APK is debuggable, so R8 did not run and the string is expected to be there"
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

SELFTEST=$(mktemp -d)
trap 'rm -rf "$SELFTEST"' EXIT
datastore_selftest "$SELFTEST" || { echo "FAIL the datastore assertion cannot fail on a shrunk APK"; fail=1; }
line=$(datastore_check "$apk") || fail=1
echo "$line"
exit $fail
