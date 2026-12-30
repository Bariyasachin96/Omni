#!/usr/bin/env bash
# #9 (owner, 2026-10-01): Voice setup's row order (weights + tie-break key worked
# out once) and the Languages search filter. Since 2026-11-20 the order is checked
# against the rule written out alone (weight, then java.text.Collator on the whole
# engine name, stable) and the search against <ref>'s lowering: nothing it found
# is lost. run.sh <ref> --negative must FAIL.
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
REF=${1:-f62feee}
SRC=$ROOT/app/src/main/java/com/sachinbaria/easyvoice
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
# The search runs on the phone language's Collator since 2026-11-20: ICU4J.
ICU=$ROOT/tools/.cache/icu4j-79.1.jar
[ -s "$ICU" ] || curl -sfL --retry 3 --retry-delay 2 --retry-connrefused --connect-timeout 20 -o "$ICU" https://repo1.maven.org/maven2/com/ibm/icu/icu4j/79.1/icu4j-79.1.jar || { echo "could not fetch ICU4J"; exit 2; }
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-uilists
rm -rf "$WORK"; mkdir -p "$WORK"
for f in VoiceRows LanguagesActivity; do git -C "$ROOT" show "$REF:app/src/main/java/com/sachinbaria/easyvoice/$f.kt" > "$WORK/Old$f.kt"; done
python3 "$HERE/gen.py" "$WORK/OldVoiceRows.kt" "$SRC/VoiceRows.kt" "$WORK/OldLanguagesActivity.kt" "$SRC/LanguagesActivity.kt" "$HERE/Driver.kt" "$WORK/Check.kt" "$SRC/NameSearch.kt"
"$KOTLINC" -nowarn -cp "$ICU" "$WORK/Check.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v -e '^warning' -e '^Picked up' || true
[ -f "$WORK/check.jar" ] || { echo "did not compile"; exit 1; }
# A LIFT THAT NAMES SOMETHING NOTHING PROVIDES IS A RED HERE, NOT AT RUN TIME (2026-12-30). liftcheck.py reads the
# generated file and names a call that is a function in the app's own source but neither declared nor lifted - the shape
# that broke restore, persist and audiofocus on 2026-12-30 (an app change inside a lifted function, or a deleted object a
# lift still named). A report here is a failure; an empty answer is the pass. Proved on this harness both ways: silent on
# the lift as it stands, and it names the probe when one is planted (0162's message carries both runs).
set +e
LC=$(python3 "$ROOT/tools/ci/liftcheck.py" --app "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/LanguagesActivity.kt" --app "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/NameSearch.kt" --app "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/VoiceRows.kt" --declares "$HERE/Driver.kt" "$WORK/Check.kt")
lcrc=$?
set -e
if [ "$lcrc" -ne 0 ] || [ -n "$LC" ]; then echo "$LC"; echo "uilists: liftcheck - the lift names something nothing provides (see above)"; exit 1; fi

# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

java -cp "$WORK/check.jar:$ICU" CheckKt ${2:+broken} 2>&1 | grep -v JAVA_TOOL
