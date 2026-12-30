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
# A LIFT THAT NAMES SOMETHING NOTHING PROVIDES IS A RED HERE, NOT AT RUN TIME (2026-12-30). liftcheck.py reads the
# generated file and names a call that is a function in the app's own source but neither declared nor lifted - the shape
# that broke restore, persist and audiofocus on 2026-12-30 (an app change inside a lifted function, or a deleted object a
# lift still named). A report here is a failure; an empty answer is the pass. Proved on this harness both ways: silent on
# the lift as it stands, and it names the probe when one is planted (0162's message carries both runs).
set +e
LC=$(python3 "$ROOT/tools/ci/liftcheck.py" --app "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/LangStore.kt" --app "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/VoiceRows.kt" --declares "$HERE/Driver.kt" "$WORK/Check.kt")
lcrc=$?
set -e
if [ "$lcrc" -ne 0 ] || [ -n "$LC" ]; then echo "$LC"; echo "langview: liftcheck - the lift names something nothing provides (see above)"; exit 1; fi

# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

java -cp "$WORK/check.jar:$ICU" CheckKt 2>&1 | grep -v -e JAVA_TOOL -e _JAVA_OPTIONS
