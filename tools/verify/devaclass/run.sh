#!/usr/bin/env bash
# Every Devanagari character, by name and class, against the UCD's own record.
#   tools/verify/devaclass/run.sh
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-devaclass
rm -rf "$WORK"; mkdir -p "$WORK"
"$KOTLINC" -nowarn -include-runtime -d "$WORK/devaclass.jar" \
    "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/DevanagariData.kt" \
    "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/Devanagari.kt" \
    "$HERE/Main.kt" 2>&1 | grep -vE "^(warning:|Picked up)" || true
java -Dfile.encoding=UTF-8 -cp "$WORK/devaclass.jar" MainKt "$HERE/expected.txt"
