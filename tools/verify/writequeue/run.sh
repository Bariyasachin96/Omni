#!/usr/bin/env bash
# LangStore's write queue against the real DataStore: a waiting write lands after
# every queued one before it; and what a queued save costs the main thread.
#   tools/verify/writequeue/run.sh
#   EV_NEG=parallel          must FAIL
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
# IT FETCHES ITS OWN DATASYORE (2026-12-23): it used to tell the reader to run
# tools/verify/persist/run.sh first, which meant a fresh machine - a CI runner,
# or anyone running this harness alone - hit a wall that named another harness
# rather than doing the fetch itself. Same jars, same versions, from the catalog
# (the list persist/run.sh uses).
DSV=$(sed -n 's/^datastore *= *"\([^"]*\)".*/\1/p' "$ROOT/gradle/libs.versions.toml")
# ALL FOUR FROM THE CATALOG (2026-12-23): okio, coroutines and annotation used to be
# literals here, so a version bump left this harness compiling against jars the app
# no longer ships.
ANN=$(sed -n 's/^annotation *= *"\([^"]*\)".*/\1/p' "$ROOT/gradle/libs.versions.toml")
OKI=$(sed -n 's/^okio *= *"\([^"]*\)".*/\1/p' "$ROOT/gradle/libs.versions.toml")
COR=$(sed -n 's/^coroutines *= *"\([^"]*\)".*/\1/p' "$ROOT/gradle/libs.versions.toml")
JARS=$ROOT/tools/.cache/datastore-$DSV; mkdir -p "$JARS"
G=https://dl.google.com/android/maven2; M=https://repo1.maven.org/maven2
for spec in "$G/androidx/datastore/datastore-preferences-core-jvm/$DSV" "$G/androidx/datastore/datastore-core-jvm/$DSV" \
            "$G/androidx/datastore/datastore-core-okio-jvm/$DSV" "$G/androidx/datastore/datastore-preferences-proto/$DSV" \
            "$G/androidx/datastore/datastore-preferences-external-protobuf/$DSV" "$G/androidx/annotation/annotation-jvm/$ANN" \
            "$M/com/squareup/okio/okio-jvm/$OKI" "$M/org/jetbrains/kotlinx/kotlinx-coroutines-core-jvm/$COR"; do
  a=$(basename "$(dirname "$spec")"); v=$(basename "$spec"); f="$JARS/$a-$v.jar"
  [ -s "$f" ] || curl -sfL --retry 3 --retry-delay 2 --retry-connrefused --connect-timeout 20 -o "$f" "$spec/$a-$v.jar" || { echo "could not fetch $a $v"; exit 2; }
done
CP=$(ls "$JARS"/*.jar | tr '\n' ':')
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-writequeue
rm -rf "$WORK"; mkdir -p "$WORK"
python3 "$HERE/gen.py" "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/LangStore.kt" "$HERE/Driver.kt" "$WORK/Check.kt"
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
if [ "$lcrc" -ne 0 ] || [ -n "$LC" ]; then echo "$LC"; echo "writequeue: liftcheck - the lift names something nothing provides (see above)"; exit 1; fi

# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

java -cp "$WORK/check.jar:$CP" CheckKt 2>&1 | grep -v -e JAVA_TOOL -e _JAVA_OPTIONS
