#!/usr/bin/env bash
# The settings file, through the REAL Jetpack DataStore, holding the settings AND the scan
# result the way the app holds them today (one ~49 KB string under "scan_memory").
# Checks: one setting survives a round trip; the scan result survives it; and the settings file
# does NOT contain the scan. The last one FAILS on the current tree, which is finding 42.
#   run.sh   -> FAIL today (the blob is in the settings file), PASS once it has its own file
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-scanblob
rm -rf "$WORK"; mkdir -p "$WORK"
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
python3 "$HERE/gen.py" "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/LangStore.kt" "$WORK/Migrate.kt"
python3 - "$HERE/Driver.kt" "$WORK/Migrate.kt" "$WORK/Check.kt" <<'EOF'
import sys
driver, block, out = sys.argv[1:4]
d = open(driver, encoding="utf-8").read()
if "//LIFTED//" not in d: sys.exit("driver has no //LIFTED// marker")
open(out, "w", encoding="utf-8").write(d.replace("//LIFTED//", open(block, encoding="utf-8").read()))
EOF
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
if [ "$lcrc" -ne 0 ] || [ -n "$LC" ]; then echo "$LC"; echo "scanblob: liftcheck - the lift names something nothing provides (see above)"; exit 1; fi

[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0
java -cp "$WORK/check.jar:$CP" CheckKt 2>&1 | grep -v JAVA_TOOL
