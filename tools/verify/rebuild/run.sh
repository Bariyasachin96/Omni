#!/usr/bin/env bash
# ONE ROW PER LANGUAGE (owner, 2026-11-04): LangStore.rebuildFromScan of the
# tree against <ref>'s, over random scans under four default locales: the same
# list for two-letter voices; for any voices no code twice, nothing lost, every
# voice in its row; and the ticked flags written exactly where they changed.
# EV_NEG=nolocale (the names kept per phone language never start afresh) must FAIL.
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
REF=${1:-87e2aa8}
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
# The names come from android.icu's LocaleDisplayNames since 2026-11-20: ICU4J.
ICU=$ROOT/tools/.cache/icu4j-79.1.jar
[ -s "$ICU" ] || curl -sfL --retry 3 --retry-delay 2 --retry-connrefused --connect-timeout 20 -o "$ICU" https://repo1.maven.org/maven2/com/ibm/icu/icu4j/79.1/icu4j-79.1.jar || { echo "could not fetch ICU4J"; exit 2; }
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-rebuild
rm -rf "$WORK"; mkdir -p "$WORK"
git -C "$ROOT" show "$REF:app/src/main/java/com/sachinbaria/easyvoice/LangStore.kt" > "$WORK/Old.kt"
python3 "$HERE/gen.py" "$WORK/Old.kt" "${EV_NEW:-$ROOT/app/src/main/java/com/sachinbaria/easyvoice/LangStore.kt}" "$HERE/Driver.kt" "$WORK/Check.kt"
"$KOTLINC" -nowarn -cp "$ICU" "$WORK/Check.kt" "$ROOT/tools/verify/androidstub/android/os/LocaleList.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v -e '^warning' -e '^Picked up' || true
[ -f "$WORK/check.jar" ] || { echo "did not compile"; exit 1; }
# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

java -cp "$WORK/check.jar:$ICU" CheckKt 2>&1 | grep -v JAVA_TOOL
