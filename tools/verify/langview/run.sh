#!/usr/bin/env bash
# One language list kept in memory, every screen a view of it (owner, 2026-11-20):
# the ref's per-screen rebuilds against the tree's kept list.
#   tools/verify/langview/run.sh [ref]                       default ref: ec3b874
#   EV_NEG=norequired|nolocale|noscan|noflush|nopush|noview   must FAIL
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
REF=${1:-ec3b874}
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-langview
rm -rf "$WORK"; mkdir -p "$WORK"
SRC=$ROOT/app/src/main/java/com/sachinbaria/easyvoice
git -C "$ROOT" show "$REF:app/src/main/java/com/sachinbaria/easyvoice/LangStore.kt" > "$WORK/OldLangStore.kt"
git -C "$ROOT" show "$REF:app/src/main/java/com/sachinbaria/easyvoice/VoiceRows.kt" > "$WORK/OldVoiceRows.kt"
python3 "$HERE/gen.py" "$WORK/OldLangStore.kt" "$SRC/LangStore.kt" "$WORK/OldVoiceRows.kt" "$SRC/VoiceRows.kt" "$HERE/Driver.kt" "$WORK/Check.kt"
"$KOTLINC" -nowarn "$WORK/Check.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v -e '^warning' -e '^Picked up' || true
[ -f "$WORK/check.jar" ] || { echo "did not compile"; exit 1; }
java -jar "$WORK/check.jar" 2>&1 | grep -v -e JAVA_TOOL -e _JAVA_OPTIONS
