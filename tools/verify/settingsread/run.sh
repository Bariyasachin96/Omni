#!/usr/bin/env bash
# The settings read and write path (owner, 2026-10-08: "data store ke rule ke
# hisab se ... retry ... kuchh bhi purana nahin rakhna"): LangStore.prefs()
# follows the DataStore guide and nothing more -- catch the IOException and go
# on with emptyPreferences(), no second read -- and while a process runs on
# those defaults write()/writeLater() refuse, so defaults never overwrite the
# real file; the next process reads it afresh. The REAL functions, lifted by
# gen.py, against the REAL DataStore JVM library (a healthy file, and a path it
# cannot read) and a fake store whose data flow throws.
#   run.sh                 all scenarios must pass
#   EV_NEG=retry|nocatch|norefuse|catchall run.sh   each must FAIL
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-settingsread
rm -rf "$WORK"; mkdir -p "$WORK"
python3 "$HERE/gen.py" "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/LangStore.kt" "$HERE/Driver.kt" "$WORK/Check.kt" "${EV_NEG:-}"
DSV=$(sed -n 's/^datastore *= *"\([^"]*\)".*/\1/p' "$ROOT/gradle/libs.versions.toml")
JARS=$ROOT/tools/.cache/datastore-$DSV
[ -d "$JARS" ] || { echo "run tools/verify/persist/run.sh once first: it fetches the DataStore $DSV JVM jars"; exit 2; }
CP=$(ls "$JARS"/*.jar | tr '\n' ':')
"$KOTLINC" -nowarn -cp "$CP" "$WORK/Check.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v -e '^warning' -e '^Picked up' || true
[ -f "$WORK/check.jar" ] || { echo "did not compile"; exit 1; }
# A LIFT THAT NAMES SOMETHING NOTHING PROVIDES IS A RED HERE, NOT AT RUN TIME (2026-12-30). liftcheck.py reads the
# generated file and names a call that is a function in the app's own source but neither declared nor lifted - the shape
# that broke restore, persist and audiofocus on 2026-12-30 (an app change inside a lifted function, or a deleted object a
# lift still named). A report here is a failure; an empty answer is the pass. Proved on this harness both ways: silent on
# the lift as it stands, and it names the probe when one is planted (0162's message carries both runs).
set +e
LC=$(python3 "$ROOT/tools/ci/liftcheck.py" --app "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/LangStore.kt" --declares "$HERE/Driver.kt" "$WORK/Check.kt")
lcrc=$?
set -e
if [ "$lcrc" -ne 0 ] || [ -n "$LC" ]; then echo "$LC"; echo "settingsread: liftcheck - the lift names something nothing provides (see above)"; exit 1; fi

# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

java -cp "$WORK/check.jar:$CP" CheckKt "$WORK/files" 2>&1 | grep -v JAVA_TOOL
