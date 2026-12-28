#!/usr/bin/env bash
# THE SETTERS' GATE, PORT HALF (2026-12-28).
#
# This harness used to have two halves: the C++ core dumped the state its four setters published, and the Kotlin
# port dumped EngineSettings in the same format, and the two were compared. The four setters are gone - the app
# publishes through EngineSettings and the port reads it - so the core's half is retired with them, and what
# remains is the comparison that still means something: the port against the RECORDED core output.
#
# reference/state.txt is that recording, made by the C++ half on 2026-12-25 and unchanged since. It is the only
# statement left of what the setters did, so it stays, and the port is held to it.
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-setters
REF="$HERE/reference/state.txt"
APP="$ROOT/app/src/main/java/com/sachinbaria/easyvoice"

echo "1/2  the port's state, in the core's own format (kotlinc)"
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
[ -x "$KOTLINC" ] || { echo "FAIL  no kotlinc at $KOTLINC -- run tools/bootstrap.sh --harness-tools"; exit 1; }
rm -rf "$WORK"; mkdir -p "$WORK"
if [ "${EV_NEG:-0}" = 1 ]; then
  # THE PORT HALF CAN FAIL TOO. setIsoMap MERGES; the break makes it replace, which
  # is the guess a port would make from the name. The comparison must catch it.
  mkdir -p "$WORK/portsrc"
  sed 's/val next = HashMap(iso2to3)/val next = HashMap<String, String>()/' \
      "$APP/EngineSettings.kt" > "$WORK/portsrc/EngineSettings.kt"
  if cmp -s "$APP/EngineSettings.kt" "$WORK/portsrc/EngineSettings.kt"; then
    echo "FAIL  the port break did not apply"; exit 1
  fi
  APPSRC="$WORK/portsrc/EngineSettings.kt"
else
  APPSRC="$APP/EngineSettings.kt"
fi
"$KOTLINC" -cp "${EV_APP_CP:-.}" -Werror -include-runtime -d "$WORK/dump.jar" \
    "$APPSRC" "$APP/ScriptHints.kt" "$APP/HintTables.kt" "$APP/Detectors.kt" "$APP/Cld2Bridge.kt" \
    "$ROOT/tools/verify/androidstub/SuppressLint.kt" "$HERE/kotlin/Dump.kt"
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

echo "2/2  the port against the recorded core output"
java -jar "$WORK/dump.jar" > "$WORK/port.txt" 2>&1
[ -s "$WORK/port.txt" ] || { echo "FAIL  setters: the port wrote nothing"; exit 1; }
[ -f "$REF" ] || { echo "FAIL  setters: no reference at $REF -- there is nothing to compare the port to"; exit 1; }
LINES=$(wc -l < "$REF")
[ "$(wc -l < "$WORK/port.txt")" = "$LINES" ] \
  || { echo "FAIL  setters: the port wrote $(wc -l < "$WORK/port.txt") lines against the reference's $LINES"; exit 1; }
PORTDIFF=$(diff "$REF" "$WORK/port.txt" | grep -c '^[<>]' || true)
if [ "${EV_NEG:-0}" = 1 ]; then
  if [ "$PORTDIFF" = 0 ]; then echo "FAIL  the broken port PASSED -- the comparison cannot fail"; exit 1; fi
  echo "ok    setters NEG          a port that replaces the iso map instead of merging differs in $PORTDIFF line(s)"
  exit 0
fi
if [ "$PORTDIFF" != 0 ]; then
  echo "     the port differs from the recorded core in $PORTDIFF lines; first:"
  diff "$REF" "$WORK/port.txt" | head -8 | sed 's/^/       /'
  echo "HARNESS VERDICT: FAIL setters lines=$LINES portdiff=$PORTDIFF"
  exit 1
fi
echo "HARNESS VERDICT: PASS setters lines=$LINES portdiff=0"
