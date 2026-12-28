#!/usr/bin/env bash
# THE APP'S OWN PARSER ON THE CATALOGUE IT SHIPS (2026-12-23).
# check.py proves the catalogue's DATA against the repository; this proves the
# APP reads it. The catalogue is one asset and every entry in it is a row a user
# can download, so the failure that matters here is a voice the parser drops or
# reads wrongly - an entry with a key it refuses, a language it cannot read, a
# preview it cannot address - which no amount of checking the JSON from outside
# would catch. gen.py lifts parseEntry, parseCatalog, speakable, the locale and
# the preview out of PiperVoices.kt and compiles them, so the day that code
# moves this stops compiling instead of testing a copy.
#   parse.sh                 build and run
#   EV_COMPILE_ONLY=1        build only (tools/ci/harness-compile.sh)
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-voicecatalogue-parse
# org.json, the reference implementation, not the vaadin android-json jar the
# other harnesses fetch: its JSONObject.keys() is an Iterator<String>, which is
# what Android's own org.json returns and what the lifted code iterates. The
# vaadin jar returns Iterator<?>, so every key would need a cast the app does
# not have, and the harness would be compiling something the app does not.
JSON=$ROOT/tools/.cache/json-20250107.jar
# THE APP'S JSON LAYER, WHEN THE LIFT CALLS IT (2026-12-28). parseEntry and parseCatalog now take the app's own
# PiperCatalogueEntry and decode through its piperJson, so this harness has to compile that layer in, with the
# kotlinx-serialization compiler plugin and the json and core jars - the same way scanmemory compiles ScanMemory.kt,
# and with those jars on the java line as well, because -include-runtime bundles the Kotlin stdlib and nothing else,
# with the versions read from the catalog so the plugin cannot drift from the compiler that runs it. The generated
# file is in the DEFAULT package while PiperJson.kt declares `package com.sachinbaria.easyvoice`, so the copy
# compiled here has its package line stripped, as piper does with SynthTrace. Empty on a tree whose app reads its
# catalogue by hand: nothing is fetched and nothing is added to the line.
json_layer_args() {  # <generated file>; sets SERARGS, SERCP, SERFILE
  SERARGS=""; SERCP=""; SERFILE=""
  grep -q 'PiperCatalogueEntry\|piperJson' "$1" || return 0
  local kver sver plugin serjson sercore spec f rel
  kver=$(sed -n 's/^kotlin *= *"\([^"]*\)".*/\1/p' "$ROOT/gradle/libs.versions.toml")
  sver=$(sed -n 's/^kotlinxSerialization *= *"\([^"]*\)".*/\1/p' "$ROOT/gradle/libs.versions.toml")
  [ -n "$kver" ] && [ -n "$sver" ] || { echo "could not read kotlin/kotlinxSerialization from the catalog"; exit 1; }
  plugin=$ROOT/tools/.cache/kotlin-serialization-compiler-plugin-embeddable-$kver.jar
  serjson=$ROOT/tools/.cache/kotlinx-serialization-json-jvm-$sver.jar
  sercore=$ROOT/tools/.cache/kotlinx-serialization-core-jvm-$sver.jar
  for spec in "$plugin|org/jetbrains/kotlin/kotlin-serialization-compiler-plugin-embeddable/$kver/kotlin-serialization-compiler-plugin-embeddable-$kver.jar" \
              "$serjson|org/jetbrains/kotlinx/kotlinx-serialization-json-jvm/$sver/kotlinx-serialization-json-jvm-$sver.jar" \
              "$sercore|org/jetbrains/kotlinx/kotlinx-serialization-core-jvm/$sver/kotlinx-serialization-core-jvm-$sver.jar"; do
    f=${spec%%|*}; rel=${spec#*|}
    [ -s "$f" ] || curl -sfL --retry 3 --retry-delay 2 --retry-connrefused --connect-timeout 20 -m 300 -o "$f" "https://repo1.maven.org/maven2/$rel" || { echo "could not fetch $(basename "$f")"; exit 1; }
  done
  SERARGS="-Xplugin=$plugin"
  SERCP=$sercore:$serjson
  grep -v '^package ' "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/PiperJson.kt" > "$WORK/PiperJson.kt"
  SERFILE="$WORK/PiperJson.kt"
}
if [ ! -s "$JSON" ]; then
  mkdir -p "$(dirname "$JSON")"
  # THE SAME RETRIES ITS SIBLINGS HAVE (2026-12-25, run 51734530333). This fetched with a bare `curl -sfL -m 300` and exited
  # on the first failure, and the voice catalogue job died on exactly that: "could not fetch org.json", 25 seconds in. piper
  # and piperfiles fetch the same host with these flags and survive a blip; this one did not. Nothing about the check is
  # loosened - the artifact is pinned, and three failed retries still fail the run.
  curl -sfL --retry 3 --retry-delay 2 --retry-connrefused --connect-timeout 20 -m 300 -o "$JSON" https://repo1.maven.org/maven2/org/json/json/20250107/json-20250107.jar \
    || { rm -f "$JSON"; echo "could not fetch org.json"; exit 1; }
fi
rm -rf "$WORK"; mkdir -p "$WORK"
python3 "$HERE/gen.py" "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/PiperVoices.kt" "$WORK/PV.kt"
json_layer_args "$WORK/PV.kt"
"$KOTLINC" -nowarn $SERARGS -cp "$JSON${SERCP:+:$SERCP}" "$WORK/PV.kt" "$HERE/Uri.kt" "$HERE/ToUri.kt" "$HERE/Driver.kt" ${SERFILE:+"$SERFILE"} -include-runtime -d "$WORK/check.jar" 2>&1 |
  grep -v -e '^warning' -e '^Picked up' || true
[ -f "$WORK/check.jar" ] || { echo "did not compile"; exit 1; }
# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

ASSET=$ROOT/app/src/main/assets/piper/voices.json
MANIFEST=$ROOT/tools/verify/ttslatency/fp16-manifest.json
run() {
  java -cp "$WORK/check.jar:$JSON${SERCP:+:$SERCP}" DriverKt "$1" "$MANIFEST" 2>&1 |
    grep -v -e JAVA_TOOL -e _JAVA_OPTIONS
}

# THE HARNESS MUST BE ABLE TO FAIL (owner: "the evidence has to be a check that
# would catch a wrong entry"). Four catalogues the app would read wrongly, and
# each one has to be caught; one that is not means the checks above prove
# nothing. EV_NEG names a single fault for a run that is meant to be red.
if [ -n "${EV_NEG:-}" ]; then
  python3 "$HERE/break.py" "$ASSET" "$WORK/broken.json" "$EV_NEG"
  if run "$WORK/broken.json" >/dev/null; then echo "EV_NEG=$EV_NEG was not caught"; exit 1; fi
  echo "EV_NEG=$EV_NEG caught, as it must be"
  exit 0
fi

run "$ASSET" || exit 1
for neg in drop hash base preview; do
  python3 "$HERE/break.py" "$ASSET" "$WORK/broken-$neg.json" "$neg"
  if run "$WORK/broken-$neg.json" >/dev/null; then echo "FAIL: $neg was not caught"; exit 1; fi
done
echo "ok: 4 deliberate faults, all caught"

# THE SCHEME RULE'S THREE CASES, EACH BROKEN ON ITS OWN (2026-12-24). The app decides what a preview path is by
# asking the string's own scheme, and that rule has three cases that can each be wrong in its own way: an https
# address used as it is, an http address treated as a path rather than an address, and a bare path joined onto the
# base. A single fault that broke the rule wholesale would only show that something is wrong, so each one below
# mutates the lifted rule in one place, is rebuilt, and must fail - and the check that names that case must be the
# one that fails, not some other check that happened to notice. The mutations live in gen.py (EV_SRC_NEG), where a
# target text that is not found stops the build instead of shipping a file that looks mutated and is not.
scheme_fault() {  # <fault> <the check that must name it>
  local neg=$1 must=$2 d="$WORK/src-$1" out
  rm -rf "$d"; mkdir -p "$d"
  EV_SRC_NEG=$neg python3 "$HERE/gen.py" "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/PiperVoices.kt" "$d/PV.kt"
  json_layer_args "$d/PV.kt"
  "$KOTLINC" -nowarn $SERARGS -cp "$JSON${SERCP:+:$SERCP}" "$d/PV.kt" "$HERE/Uri.kt" "$HERE/ToUri.kt" "$HERE/Driver.kt" ${SERFILE:+"$SERFILE"} -include-runtime -d "$d/check.jar" 2>&1 |
    grep -v -e '^warning' -e '^Picked up' || true
  [ -f "$d/check.jar" ] || { echo "FAIL: the scheme fault $neg did not compile"; exit 1; }
  if out=$(java -cp "$d/check.jar:$JSON${SERCP:+:$SERCP}" DriverKt "$ASSET" "$MANIFEST" 2>&1); then
    echo "FAIL: the scheme fault $neg was not caught at all"; exit 1
  fi
  if ! printf '%s\n' "$out" | grep -q -- "$must"; then
    echo "FAIL: the scheme fault $neg was caught, but not by its own check ($must)"
    printf '%s\n' "$out" | head -3
    exit 1
  fi
  echo "ok: scheme fault $neg caught by its own check: $must"
}
scheme_fault schemepassthru "an https recording is used as it is"
scheme_fault schemehttp    "an http recording is treated as a path"
scheme_fault schemenull    "a bare path is joined onto the base"
