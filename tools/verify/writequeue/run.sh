#!/usr/bin/env bash
# LangStore's write queue against the real DataStore: a waiting write lands after
# every queued one before it; and what a queued save costs the main thread.
#   tools/verify/writequeue/run.sh
#   EV_NEG=parallel          must FAIL
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
DSV=$(sed -n 's/^datastore *= *"\([^"]*\)".*/\1/p' "$ROOT/gradle/libs.versions.toml")
JARS=$ROOT/tools/.cache/datastore-$DSV
[ -d "$JARS" ] || { echo "run tools/verify/persist/run.sh once first (it fetches DataStore $DSV)"; exit 2; }
CP=$(ls "$JARS"/*.jar | tr '\n' ':')
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-writequeue
rm -rf "$WORK"; mkdir -p "$WORK"
python3 "$HERE/gen.py" "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/LangStore.kt" "$HERE/Driver.kt" "$WORK/Check.kt"
"$KOTLINC" -nowarn -cp "$CP" "$WORK/Check.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v -e '^warning' -e '^Picked up' || true
[ -f "$WORK/check.jar" ] || { echo "did not compile"; exit 1; }
java -cp "$WORK/check.jar:$CP" CheckKt 2>&1 | grep -v -e JAVA_TOOL -e _JAVA_OPTIONS
