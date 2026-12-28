#!/usr/bin/env bash
# Every entry point JNI_OnLoad binds with RegisterNatives (owner, 2026-10-07)
# against the compiled EasyVoiceTtsService: same native methods, same JNI
# signatures, none missing on either side. A drift would only cost that method
# its binding (registerNatives binds one at a time and ART falls back to the
# exported Java_* name), but it should never ship unnoticed.
#   run.sh            needs a compiled class: run tools/check/gradle-compile.sh first
#   EV_NEG=sig        breaks one signature on purpose (must FAIL)
#   EV_NEG=noregister JNI_OnLoad registers nothing (the JVM call must FAIL)
#   EV_NEG=piper-sig  breaks one of the Piper bridge's signatures (must FAIL)
#   EV_NEG=piper-noregister  the Piper bridge's JNI_OnLoad registers nothing (must FAIL)
# The Piper bridge (libeasyvoicepiper.so, piper_bridge.c) registers its entry
# points the same way since 2026-12-09 (four since 2026-12-16: espeakCompile);
# its half runs after the core's.
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
# COMPILE ONLY, AND THERE IS NOTHING HERE TO BUILD (tools/ci/harness-compile.sh):
# this harness reads the app's compiled classes from app/build/intermediates,
# which only a Gradle build makes - build.yml's gate does that. Stopping here
# keeps a runner without that build from failing a compile gate.
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

# ONE VERDICT FOR TWO PHASES (2026-12-25). This harness checks the app's natives and then the Piper bridge's, and each phase
# printed its own IDENTICAL or FAILED and then `exit 1` on its own failure - so on a red the annotation carried the SECOND
# phase's word, and a first-phase failure scrolled away above it. Every phase now records its own result in a flag and the run
# ends on one line that names all of them. Nothing here changes what is checked; it changes only where the answer is stated.
piperBad=0; pexportedBad=0; piperJvm=0
# THE APP PHASE IS RETIRED WITH THE CORE (2026-12-28). It compared the C++ registerNatives table, read out
# of tts_engine_core.cpp, against the methods the compiled EasyVoiceTtsService declares - and both sides are
# gone: the file is deleted and the class now declares one native, nativeRewarmTables. What is still worth
# checking here is the Piper bridge's seven, below.
#
# WHAT THE RETIRED BLOCK SET UP AND THIS ONE STILL NEEDS (2026-12-28). A deleted block takes what it set up
# with it, not only what it called, and the survivors here were found by diffing this file against 007ac02's
# rather than by reading it for symbols: the harness died at "WORK: unbound variable", then on the missing
# version script, then on the directory that script is written into. The whole list is JH and WORK (the two
# variables), the work directory itself, and only-onload.map (the one file). Everything else the block
# defined - CPP, INC, objs, CLS, TMP, CORE, core-neg.cpp, obj/ and cls/ - is read by nothing below and stays
# deleted.
JH=${JAVA_HOME:-$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-registernatives${EV_NEG:+-$EV_NEG}
mkdir -p "$WORK"
# The version script the Piper test library is linked against: it must export JNI_OnLoad and nothing else.
printf '{ global: JNI_OnLoad; local: *; };\n' > "$WORK/only-onload.map"

# ---- the Piper bridge (2026-12-09) ------------------------------------------
PCLS=$(find "$ROOT/app/build/intermediates" -path "*compileDebugKotlin/classes/com/sachinbaria/easyvoice/PiperNative.class" | head -1)
[ -n "$PCLS" ] || { echo "no compiled PiperNative.class -- run tools/check/gradle-compile.sh"; exit 2; }
BRIDGE="$ROOT/app/src/main/cpp/piper_bridge.c"
PTMP=$(mktemp)
cp "$BRIDGE" "$PTMP"
[ "${EV_NEG:-}" = piper-sig ] && sed -i 's|{"espeakVoice", "(\[B)I"|{"espeakVoice", "([B)J"|' "$PTMP"
[ "${EV_NEG:-}" = piper-noregister ] && sed -i 's|        if ((\*env)->RegisterNatives(env, cls, \&methods\[i\], 1) != JNI_OK) (\*env)->ExceptionClear(env);|        (void) methods;|' "$PTMP"
javap -s -p "$PCLS" 2>/dev/null | grep -v JAVA_TOOL > "$PTMP.javap"
python3 - "$PTMP" "$PTMP.javap" <<'PY' || piperBad=1
import re, sys
bridge = open(sys.argv[1]).read()
block = bridge[bridge.index("JNIEXPORT jint JNICALL JNI_OnLoad("):]
table = dict(re.findall(r'\{"(\w+)", "([^"]+)", \(void \*\) Java_', block))
lines = open(sys.argv[2]).read().splitlines()
compiled = {}
for i, l in enumerate(lines):
    m = re.search(r'\bnative\b.*\b(\w+)\(', l)
    if m and i + 1 < len(lines) and "descriptor:" in lines[i + 1]:
        compiled[m.group(1)] = lines[i + 1].split("descriptor:")[1].strip()
exported = set(re.findall(r'Java_com_sachinbaria_easyvoice_PiperNative_(\w+)\(', bridge))
bad = []
for name, sig in compiled.items():
    if name not in table: bad.append("not registered: %s %s" % (name, sig))
    elif table[name] != sig: bad.append("signature differs: %s registered %s compiled %s" % (name, table[name], sig))
    if name not in exported: bad.append("no exported Java_ fallback: " + name)
for name in table:
    if name not in compiled: bad.append("registered but not declared: " + name)
for b in bad: print(b)
print("Piper bridge: %d native methods declared, %d registered, %d problems" % (len(compiled), len(table), len(bad)))
print("IDENTICAL" if not bad else "FAILED")
sys.exit(1 if bad else 0)
PY
[ "${EV_NEG:-}" = piper-sig ] && exit 0
# On a real JVM: the bridge + eSpeak NG (the objects tools/verify/piper/run.sh
# builds for the host) as a library whose ONLY exported symbol is JNI_OnLoad.
# The eSpeak NG objects (tools/verify/piperhost.sh) and the data as the phone
# sets it up (espeaktree.sh: the tables and every dictionary compiled).
POBJ="$(bash "$ROOT/tools/verify/piperhost.sh")/obj"
ESRC="$ROOT/app/src/main/cpp/espeak_src"
mkdir -p "$WORK/piper"
bash "$ROOT/tools/verify/espeaktree.sh" "$WORK/piper/espeak"
cp "$PTMP" "$WORK/piper/piper_bridge.c"
gcc -shared -fPIC -O2 -w -DLIBESPEAK_NG_EXPORT=1 -I"$JH/include" -I"$JH/include/linux" -I"$ESRC/src/include" \
    "$WORK/piper/piper_bridge.c" "$POBJ"/*.o -o "$WORK/piper/libeasyvoicepiper.so" -lm -lpthread \
    -Wl,--version-script="$WORK/only-onload.map"
pexported=$(nm -D --defined-only "$WORK/piper/libeasyvoicepiper.so" | awk '{print $3}' | grep -c '^Java_' || true)
echo "Java_ symbols exported by the Piper test library: $pexported (must be 0)"
[ "$pexported" = 0 ] || pexportedBad=1
javac -d "$WORK/piper/cls" "$HERE/jvm-piper/com/sachinbaria/easyvoice/PiperNative.java" || piperJvm=1
java -cp "$WORK/piper/cls" com.sachinbaria.easyvoice.PiperNative "$WORK/piper/libeasyvoicepiper.so" "$WORK/piper/espeak" 2>&1 | grep -v JAVA_TOOL || piperJvm=1

# WHAT WAS CHECKED, IN FIGURES, AS THE LAST LINE (2026-12-25). Each figure is 0 for a phase that passed and 1 for one that did
# not, so a first-phase failure can no longer hide under the second phase's word. The counts each phase printed stay above it.
#
# THE RETIRED PHASE'S THREE FIGURES ARE GONE FROM THIS LINE, NOT LEFT AT ZERO (2026-12-29). The app phase was retired with
# the core, so appphase, exported and appjvm could never be anything but 0 - and a verdict line that carries three figures
# nothing can move reads to every tool above it, and to every person reading an annotation, as "the app phase passed". A
# verdict that cannot fail is worse than no verdict, because the layer above trusts it. What is left is the Piper half,
# which is live and does assert something: the bridge's seven methods against the compiled PiperNative, and the library's
# export list.
if [ "$piperBad$pexportedBad$piperJvm" = "000" ]; then rc=0; v=PASS; else rc=1; v=FAIL; fi
echo "HARNESS VERDICT: $v registernatives piperphase=$piperBad pexported=$pexportedBad piperjvm=$piperJvm"
exit $rc
