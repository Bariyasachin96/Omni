#!/usr/bin/env bash
# The current voice's locale from the client's params instead of a voice-set
# marshal: the REAL loadVoice family of a ref (default HEAD) and of the working
# tree, against an AOSP-shaped engine whose setLanguage / setVoice / getVoice /
# getLanguage follow TextToSpeech.java line for line. Usage: run.sh [ref]
#
# It counts THREE things per switch, not two: binder calls, voice-set marshals,
# and getLanguage reads (the deprecated params read). The third was added on
# 2026-12-23 for J-19, which asked whether the deprecated read can go: it reports
# 1.0 per switch before the change and 0.0 after, with the other two unchanged --
# and the run is what showed that the app's own record of the params is exact for
# setVoice and language-only for setLanguage, which is why that change was
# measured, rejected and written up in the entry instead of shipped.
# EV_NEG=nameowed|anyvariant|nocountry|nostale|known|noexact|nonamed|pin|nomemory
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
REF=${1:-HEAD}
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-voicenow
. "$HERE/../libjar.sh"; COLL=$(lib_collection)  # parseVoiceNameAsLocale's LruCache
rm -rf "$WORK"; mkdir -p "$WORK"
SVC=app/src/main/java/com/sachinbaria/easyvoice/EasyVoiceTtsService.kt
git -C "$ROOT" show "$REF:$SVC" > "$WORK/old.kt"
python3 "$HERE/gen.py" "$WORK/old.kt" "$ROOT/$SVC" "$HERE/Driver.kt" "$WORK/Check.kt"
# The app compiles at 17; the bytecode target here only has to run on the JVM that
# runs it, so it follows the JVM in use unless EV_JVM_TARGET says otherwise (this
# box has an 11 runtime, and a harness that cannot run is not a check).
JVM_TARGET=${EV_JVM_TARGET:-17}
"$KOTLINC" -nowarn -jvm-target "$JVM_TARGET" -cp "$COLL" "$WORK/Check.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v '^warning' || true
[ -f "$WORK/check.jar" ] || { echo "did not compile"; exit 1; }
# A LIFT THAT NAMES SOMETHING NOTHING PROVIDES IS A RED HERE, NOT AT RUN TIME (2026-12-30). liftcheck.py reads the
# generated file and names a call that is a function in the app's own source but neither declared nor lifted - the shape
# that broke restore, persist and audiofocus on 2026-12-30 (an app change inside a lifted function, or a deleted object a
# lift still named). A report here is a failure; an empty answer is the pass. Proved on this harness both ways: silent on
# the lift as it stands, and it names the probe when one is planted (0162's message carries both runs).
set +e
LC=$(python3 "$ROOT/tools/ci/liftcheck.py" --app "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/EasyVoiceTtsService.kt" --app "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/IsoCodes.kt" --declares "$HERE/Driver.kt" "$WORK/Check.kt")
lcrc=$?
set -e
if [ "$lcrc" -ne 0 ] || [ -n "$LC" ]; then echo "$LC"; echo "voicenow: liftcheck - the lift names something nothing provides (see above)"; exit 1; fi

# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

java -cp "$WORK/check.jar:$COLL" CheckKt 2>&1 | grep -v JAVA_TOOL
