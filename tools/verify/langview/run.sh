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
# The names come from android.icu's LocaleDisplayNames since 2026-11-20: ICU4J.
ICU=$ROOT/tools/.cache/icu4j-79.1.jar
# THE DIRECTORY FIRST (2026-12-25). This fetched into $ROOT/tools/.cache without making it, so on a box where that directory does
# not exist yet the curl fails and the run says "could not fetch ICU4J" - naming the network when the problem is a missing
# directory. The retries were already here; the mkdir was not.
mkdir -p "$(dirname "$ICU")"
[ -s "$ICU" ] || curl -sfL --retry 3 --retry-delay 2 --retry-connrefused --connect-timeout 20 -o "$ICU" https://repo1.maven.org/maven2/com/ibm/icu/icu4j/79.1/icu4j-79.1.jar || { echo "could not fetch ICU4J"; exit 2; }
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-langview
rm -rf "$WORK"; mkdir -p "$WORK"
SRC=$ROOT/app/src/main/java/com/sachinbaria/easyvoice
git -C "$ROOT" show "$REF:app/src/main/java/com/sachinbaria/easyvoice/LangStore.kt" > "$WORK/OldLangStore.kt"
git -C "$ROOT" show "$REF:app/src/main/java/com/sachinbaria/easyvoice/VoiceRows.kt" > "$WORK/OldVoiceRows.kt"
python3 "$HERE/gen.py" "$WORK/OldLangStore.kt" "$SRC/LangStore.kt" "$WORK/OldVoiceRows.kt" "$SRC/VoiceRows.kt" "$HERE/Driver.kt" "$WORK/Check.kt"
"$KOTLINC" -nowarn -cp "$ICU" "$WORK/Check.kt" "$ROOT/tools/verify/androidstub/android/os/LocaleList.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v -e '^warning' -e '^Picked up' || true
[ -f "$WORK/check.jar" ] || { echo "did not compile"; exit 1; }
# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

java -cp "$WORK/check.jar:$ICU" CheckKt 2>&1 | grep -v -e JAVA_TOOL -e _JAVA_OPTIONS
