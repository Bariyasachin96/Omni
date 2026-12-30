#!/usr/bin/env bash
# THE CLIENT IS ANSWERED BEFORE THE SYNTHESIS THREAD IS RELEASED (2026-12-27, piper #82, INVARIANTS #73).
#
# endSynthesis answers the client and then releases the synthesis thread. Reversed, a file client's
# done() writes the WAV header into a stream AOSP has already closed - ClosedChannelException, no
# dispatchOnSuccess, a client that waits for an onDone that never comes - and piper #82 showed it as
# an intermittent emulator failure that passed on trees whose ordering code was byte-identical.
#
# gen.py lifts finishCallback, endSynthesis, unlockSynthesis and the tail of onSynthesizeText out of
# EasyVoiceTtsService.kt; Driver.kt drives them with AOSP's two callback classes over a real
# FileChannel. The close is the framework's: it happens when our method returns.
#
# Five cases, twice over: an ENDED utterance (a file client that spoke, a file client that never started, a
# playback client) and a STOPPED one (a file client that spoke, a file client that never started) - the second
# is the only path where the tail of onSynthesizeText answers the client on its own.
#
#   run.sh [rounds]                    PASS expected (default 200 rounds per case)
#   EV_NEG=releasefirst                the two statements swapped back; MUST FAIL
#   EV_NEG=tailmute                    the tail always believes the engine ended it, so a stopped utterance
#                                      that never started is left unanswered; MUST FAIL
#
# WHAT THIS PROVES AND WHAT IT DOES NOT. It proves the ORDER: with the answer first, no schedule can
# land the close under it, and the harness takes the worst schedule there is. It does not prove that
# AOSP closes the stream when onSynthesizeText returns - that is an assumption about the platform,
# and PiperSpeakTest:t4c on an emulator is the only thing that checks it. CODE_NOTES, "the callback
# is answered before the synthesis thread is released".
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-endsynth${EV_NEG:+-$EV_NEG}
rm -rf "$WORK"; mkdir -p "$WORK"
SVC=app/src/main/java/com/sachinbaria/easyvoice/EasyVoiceTtsService.kt
python3 "$HERE/gen.py" "$ROOT/$SVC" "$WORK/Svc.kt"
cp "$WORK/Svc.kt" "$WORK/Svc.orig"
case "${EV_NEG:-}" in
  releasefirst)
    # THE RELEASE PUT BACK IN FRONT OF THE ANSWER, which is the tree piper #82 was measured on.
    sed -i \
      -e 's|^\( *\)finishCallback(callback, TextToSpeech.ERROR_SYNTHESIS, spoken = true)$|\1@@SWAP@@|' \
      -e 's|^\( *\)synchronized(syncLock) { endedByEngine = callback; isStopped = true; syncLock.notifyAll() }$|\1finishCallback(callback, TextToSpeech.ERROR_SYNTHESIS, spoken = true)|' \
      -e 's|^\( *\)@@SWAP@@$|\1synchronized(syncLock) { endedByEngine = callback; isStopped = true; syncLock.notifyAll() }|' \
      "$WORK/Svc.kt"
    ;;
  tailmute)
    # THE TAIL'S ANSWER REMOVED, without touching the line gen.py anchors on: the mark is read as
    # "mine" whatever it says, so a stopped utterance nobody else answered gets no answer at all.
    sed -i 's|^            val mine = endedByEngine === callback$|            val mine = true|' "$WORK/Svc.kt"
    ;;
  "") ;;
  *) echo "unknown EV_NEG"; exit 1 ;;
esac
# A NEGATIVE THAT CHANGED NOTHING IS NOT A NEGATIVE: if the sed missed, the run would be green and
# would be read as "the harness cannot see this".
if [ -n "${EV_NEG:-}" ] && cmp -s "$WORK/Svc.kt" "$WORK/Svc.orig"; then echo "EV_NEG=$EV_NEG changed nothing"; exit 1; fi
cp "$HERE/Driver.kt" "$WORK/Driver.kt"
"$KOTLINC" -nowarn "$WORK/Svc.kt" "$WORK/Driver.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v -e '^warning' -e '^Picked up' || true
[ -f "$WORK/check.jar" ] || { echo "did not compile"; exit 1; }
# A LIFT THAT NAMES SOMETHING NOTHING PROVIDES IS A RED HERE, NOT AT RUN TIME (2026-12-30). liftcheck.py reads the
# generated file and names a call that is a function in the app's own source but neither declared nor lifted - the shape
# that broke restore, persist and audiofocus on 2026-12-30 (an app change inside a lifted function, or a deleted object a
# lift still named). A report here is a failure; an empty answer is the pass. Proved on this harness both ways: silent on
# the lift as it stands, and it names the probe when one is planted (0162's message carries both runs).
set +e
LC=$(python3 "$ROOT/tools/ci/liftcheck.py" --app "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/EasyVoiceTtsService.kt" --declares "$HERE/Driver.kt" "$WORK/Driver.kt")
lcrc=$?
set -e
if [ "$lcrc" -ne 0 ] || [ -n "$LC" ]; then echo "$LC"; echo "endsynth: liftcheck - the lift names something nothing provides (see above)"; exit 1; fi

# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

java -jar "$WORK/check.jar" "${1:-200}" 2>&1 | grep -v JAVA_TOOL
