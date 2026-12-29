#!/usr/bin/env bash
# #1 (owner, 2026-10-01): the persist functions write exactly what they wrote
# at <ref>, and the new ones never hold the language-list monitor while they
# commit. Lifted from the real files by gen.py.
#   run.sh [ref]    ref defaults to 7d8649e (the last commit before the old
#                   storage's leftovers went, 2026-10-08). Both sides then run
#                   against the REAL Jetpack DataStore library. An older ref
#                   from before DataStore (3038d16, the last one) still works:
#                   its side runs against a faithful stand-in of the old store.
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
REF=${1:-7d8649e}
SRC=$ROOT/app/src/main/java/com/sachinbaria/easyvoice
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-persist
rm -rf "$WORK"; mkdir -p "$WORK"
git -C "$ROOT" show "$REF:app/src/main/java/com/sachinbaria/easyvoice/LangStore.kt" > "$WORK/OldLangStore.kt"
NEWLS=${EV_NEW_LS:-$SRC/LangStore.kt}
# EV_NEG=speaker (2026-12-25): the new code writes the phone-speaker row with the flag inverted, so the stored value disagrees
# with the flag the other flags are written from. It must FAIL, and the anchor is asserted so a rename kills the negative
# loudly instead of leaving it proving nothing.
if [ "${EV_NEG:-}" = speaker ]; then
  mkdir -p "$WORK/neg"
  python3 - "$NEWLS" "$WORK/neg/LangStore.kt" <<'PYNEG'
import sys
s = open(sys.argv[1], encoding="utf-8").read()
a = 'editor[booleanPreferencesKey("speech_on_phone_speaker")] = EasyVoiceTtsService.phoneSpeakerFlag'
assert a in s, "EV_NEG=speaker: the phone-speaker row is not written that way in LangStore.kt any more, so this negative is dead"
out = s.replace(a, 'editor[booleanPreferencesKey("speech_on_phone_speaker")] = !EasyVoiceTtsService.phoneSpeakerFlag')
assert out != s
open(sys.argv[2], "w", encoding="utf-8").write(out)
PYNEG
  NEWLS="$WORK/neg/LangStore.kt"
# EV_NEG=noguard IS GEN.PY'S, AND THIS GATE MUST LET IT THROUGH (2026-12-26). The negative that strips the
# languagesKnown guard is applied inside gen.py, not here, so a gate that only knows `speaker` refused it with
# "unknown EV_NEG" and the control could only be run by calling gen.py by hand - a control that cannot be run
# the documented way is a control that will not be run. The gate still rejects a name nobody implements.
elif [ -n "${EV_NEG:-}" ] && [ "${EV_NEG}" != noguard ]; then echo "unknown EV_NEG"; exit 1; fi
python3 "$HERE/gen.py" "$WORK/OldLangStore.kt" "$NEWLS" "$HERE/Driver.kt" "$WORK/Check.kt"
# The new side runs the REAL Jetpack DataStore (2026-10-07): its JVM jars, at the
# version the version catalog (gradle/libs.versions.toml) declares, cached
# beside the other tools.
DSV=$(sed -n 's/^datastore *= *"\([^"]*\)".*/\1/p' "$ROOT/gradle/libs.versions.toml")
JARS=$ROOT/tools/.cache/datastore-$DSV; mkdir -p "$JARS"
G=https://dl.google.com/android/maven2; M=https://repo1.maven.org/maven2
for spec in "$G/androidx/datastore/datastore-preferences-core-jvm/$DSV" "$G/androidx/datastore/datastore-core-jvm/$DSV" \
            "$G/androidx/datastore/datastore-core-okio-jvm/$DSV" "$G/androidx/datastore/datastore-preferences-proto/$DSV" \
            "$G/androidx/datastore/datastore-preferences-external-protobuf/$DSV" "$G/androidx/annotation/annotation-jvm/1.9.1" \
            "$M/com/squareup/okio/okio-jvm/3.9.1" "$M/org/jetbrains/kotlinx/kotlinx-coroutines-core-jvm/1.11.0"; do
  a=$(basename "$(dirname "$spec")"); v=$(basename "$spec"); f="$JARS/$a-$v.jar"
  [ -s "$f" ] || curl -sfL --retry 3 --retry-delay 2 --retry-connrefused --connect-timeout 20 -o "$f" "$spec/$a-$v.jar" || { echo "could not fetch $a $v"; exit 2; }
done
CP=$(ls "$JARS"/*.jar | tr '\n' ':')
"$KOTLINC" -nowarn -cp "$CP" "$WORK/Check.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v -e '^warning' -e '^Picked up' || true
[ -f "$WORK/check.jar" ] || { echo "did not compile"; exit 1; }
# A LIFT THAT NAMES SOMETHING NOTHING PROVIDES IS A RED HERE, NOT AT RUN TIME (2026-12-30). Same line, same reason as
# restore's: liftcheck.py reads the generated file and names a call that is a function in the app's own source but
# neither declared nor lifted. Measured on this tree: 0 findings on the lift this harness builds today.
set +e
LC=$(python3 "$ROOT/tools/ci/liftcheck.py" --app "$NEWLS" --declares "$HERE/Driver.kt" "$WORK/Check.kt")
lcrc=$?
set -e
if [ "$lcrc" -ne 0 ] || [ -n "$LC" ]; then echo "$LC"; echo "liftcheck: the lift names something nothing provides (see above)"; exit 1; fi
# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

java -cp "$WORK/check.jar:$CP" CheckKt 2>&1 | grep -v JAVA_TOOL
