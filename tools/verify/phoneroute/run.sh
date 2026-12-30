#!/usr/bin/env bash
# The phone-speaker route (owner, 2026-12-10: "kabhi phone mein ... kabhi speaker
# mein ... jyadatar TalkBack ka ... speaker per"). The REAL PhoneSpeakerRoute.kt
# -- the tree's, and 6625ddc's (the last without the re-request; or EV_REF's) -- runs on a model of AOSP's
# AudioDeviceBroker (FakeMedia.kt) through random histories (Sim.kt).
#   run.sh               tree: ALL PASS; the reference must show the bug
#   EV_NEG=<name>        breaks the tree's copy; must FAIL:
#                        nolisten (no communication-device listener), nomode
#                        (asks again during a call), nosession (asks again during
#                        another app's voice session)
# THE DEVICE CHANGE IS NOW ANSWERED AT ONCE (2026-12-30, owner: the six-second drop must not be audible, so the next
# sentence's first syllable cannot be what brings the route back). That makes the old `atonce` negative the DESIGN, and
# `overrides` - another app's first syllable moved to our speaker when it asked for the route and had not started talking
# yet - a measured cost rather than a fault. It is printed on every run and it is not a pass/fail number: the guards that
# keep it narrow are mode NORMAL and not-in-a-voice-session, and EV_NEG=nosession proves the second one is load-bearing.
#   EV_HISTORIES, EV_STEPS   size (default 20000 x 60)
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
REF=${EV_REF:-6625ddc}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-phoneroute${EV_NEG:+-$EV_NEG}
N=${EV_HISTORIES:-20000}; S=${EV_STEPS:-60}
rm -rf "$WORK"; mkdir -p "$WORK/tree" "$WORK/ref"
SRC=app/src/main/java/com/sachinbaria/easyvoice/PhoneSpeakerRoute.kt
cp "$ROOT/$SRC" "$WORK/tree/PhoneSpeakerRoute.kt"
git -C "$ROOT" show "$REF:$SRC" > "$WORK/ref/PhoneSpeakerRoute.kt"
neg() { python3 - "$WORK/tree/PhoneSpeakerRoute.kt" "$1" "$2" <<'PY'
import sys
p, old, new = sys.argv[1], sys.argv[2], sys.argv[3]
s = open(p).read()
if s.count(old) != 1: sys.exit("negative did not apply: " + old)
open(p, "w").write(s.replace(old, new))
PY
}
case "${EV_NEG:-}" in
  "") ;;
  nolisten)  neg "am.addOnCommunicationDeviceChangedListener(executor, comm)" "Unit" ;;
  nomode)    neg "if (am.mode != AudioManager.MODE_NORMAL) {" "if (false) {" ;;
  nosession) neg "if (inVoiceSession(am)) {" "if (false) {" ;;
  nosession) neg "if (inVoiceSession(am)) return" "if (false) return" ;;
  notrack)   neg "track.play()" "Unit" ;;
  *) echo "unknown EV_NEG=$EV_NEG"; exit 2 ;;
esac
build() {
  "$KOTLINC" -nowarn -jvm-target 17 "$HERE"/Fake*.kt "$HERE/Sim.kt" "$WORK/$1/PhoneSpeakerRoute.kt" -include-runtime -d "$WORK/$1.jar" 2>&1 | grep -v '^warning' || true
  [ -f "$WORK/$1.jar" ] || { echo "$1 did not compile"; exit 1; }
}
build tree
# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

java -cp "$WORK/tree.jar" SimKt "$N" "$S" 2>&1 | grep -v JAVA_TOOL | grep -v _JAVA_OPTIONS | tee "$WORK/tree.out"
res=$(grep '^RESULT' "$WORK/tree.out")
val() { printf '%s\n' "$res" | sed -n "s/.* $1=\([0-9]*\).*/\1/p"; }
fail=""
[ "$(val notheld)" = 0 ] || fail="$fail the-speaker-was-not-held;"
# uncounted is the OEM risk, named in the report and measured on the phone by the route's own log line.
[ "$(val fights)" = 0 ] || fail="$fail asked-again-while-someone-talked;"

[ "$(val double)" = 0 ] || fail="$fail asked-more-than-once-for-one-event;"
[ "$(val idle)" = 0 ] || fail="$fail asked-again-on-an-idle-phone;"
[ "$(val unsettled)" = 0 ] || fail="$fail an-event-never-settled;"
[ "$(val leaks)" = 0 ] || fail="$fail two-empty-players;"
# THE OWNER'S THREE PROOFS (2026-12-30, through main): the buffer is all zeros, it is played once, and the loop points are
# never touched while it plays. Read from the bytes the app wrote, not from the code.
kbytes=$(sed -n 's/^TRACKS bytes \([0-9]*\).*/\1/p' "$WORK/tree.out" | tail -1)
plays=$(sed -n 's/^TRACKS .* plays \([0-9]*\),.*/\1/p' "$WORK/tree.out" | tail -1)
# THE ROUTE KEEPS NO PLAYER OF ITS OWN (2026-12-30: the silent track could never be created on his device, so it was
# removed). The harness reads the bytes the app writes: any track at all is the failure now.
[ "${kbytes:-1}" = 0 ] || fail="$fail a-track-was-created-in-the-route;"
[ "${plays:-1}" = 0 ] || fail="$fail a-track-was-played-in-the-route;"
if [ -z "${EV_NEG:-}" ]; then
  build ref
  echo "--- $REF ---"
  # The reference's route has no recheck: the same histories, read for the speaker only.
  java -cp "$WORK/ref.jar" SimKt "$N" "$S" 2>&1 | grep -v JAVA_TOOL | grep -v _JAVA_OPTIONS | grep -E "sentences checked|does not count|RESULT" | tee "$WORK/ref.out"
  refnot=$(sed -n 's/^RESULT .* notheld=\([0-9]*\).*/\1/p' "$WORK/ref.out")
  [ "${refnot:-0}" -gt 0 ] || fail="$fail the-reference-shows-no-bug-(the-model-is-blind);"
fi
if [ -z "$fail" ]; then echo "ALL PASS"; else echo "FAILED:$fail"; exit 1; fi
