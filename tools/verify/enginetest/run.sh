#!/usr/bin/env bash
# The Test sentence's script check: the ref's (its sample table says the script)
# against the tree's (the system says it, ICU's UScript.getCode).
#   tools/verify/enginetest/run.sh [ref]       default ref: ec3b874 (before)
#   EV_NEG=noscript|nosubtag                   must FAIL
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
REF=${1:-ec3b874}
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
ICU=$ROOT/tools/.cache/icu4j-79.1.jar
[ -s "$ICU" ] || curl -sfL --retry 3 --retry-delay 2 --retry-connrefused --connect-timeout 20 -o "$ICU" https://repo1.maven.org/maven2/com/ibm/icu/icu4j/79.1/icu4j-79.1.jar || { echo "could not fetch ICU4J"; exit 2; }
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-enginetest
rm -rf "$WORK"; mkdir -p "$WORK"
SRC=$ROOT/app/src/main/java/com/sachinbaria/easyvoice
git -C "$ROOT" show "$REF:app/src/main/java/com/sachinbaria/easyvoice/VoiceRows.kt" > "$WORK/OldVoiceRows.kt"
git -C "$ROOT" show "$REF:app/src/main/java/com/sachinbaria/easyvoice/SampleTexts.kt" > "$WORK/SampleTexts.kt"
# the old table's keys, for the driver to walk
python3 - "$WORK/SampleTexts.kt" "$WORK/Keys.kt" <<'PY'
import re, sys
t = open(sys.argv[1]).read()
keys = re.findall(r'"([a-z]{3})"\s+to\s+"', t)
open(sys.argv[2], "w").write("object OldSampleKeys { val keys = listOf(" + ", ".join('"%s"' % k for k in dict.fromkeys(keys)) + ") }\n")
PY
python3 "$HERE/gen.py" "$WORK/OldVoiceRows.kt" "$WORK/SampleTexts.kt" "$SRC/VoiceRows.kt" "$SRC/UnicodeTables.kt" "$SRC/IsoCodes.kt" "$HERE/Driver.kt" "$WORK/Check.kt"
cat "$WORK/Keys.kt" >> "$WORK/Check.kt"
"$KOTLINC" -nowarn -cp "$ICU" "$WORK/Check.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v -e '^warning' -e '^Picked up' || true
[ -f "$WORK/check.jar" ] || { echo "did not compile"; exit 1; }
# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

java -cp "$WORK/check.jar:$ICU" CheckKt 2>&1 | grep -v -e JAVA_TOOL -e _JAVA_OPTIONS
