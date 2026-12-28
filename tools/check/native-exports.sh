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
uses=$(unzip -p "$apk" 'classes*.dex' | grep -ca "datastore_shared_counter" || true)
if [ "${uses:-0}" -gt 0 ]; then
  if unzip -l "$apk" | grep -q "libdatastore_shared_counter.so"; then echo "ok   the dex loads datastore_shared_counter and the library is there"
  else echo "FAIL the dex loads datastore_shared_counter, but build.gradle.kts excludes the library"; fail=1; fi
else echo "ok   no dex loads datastore_shared_counter (the excluded library is unused)"; fi
exit $fail
