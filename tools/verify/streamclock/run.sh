#!/usr/bin/env bash
# THE SIZING POLICY, PROVEN ON ITS OWN (2026-12-29).
#
#   StreamClock decides how many latent frames the app asks for next: firstFrames' ladder, laterFrames'
#   libpiper buffer share and its keep-up shape, and the heavy-decoder fallback. 0090 pinned the piper
#   harness's chunk plan so that comparison stopped moving with the machine, which was right and which
#   left the policy measured nowhere. This harness calls the app's own StreamClock with injected time:
#   no clock, no ONNX, no model, no audio, no emulator.
#
#   It measures the POLICY, not the sound. It is not a substitute for the piper comparison and the piper
#   comparison is not a substitute for it: one asks whether a chunk plan sounds right, the other whether
#   the plan the app chooses is the plan it means to choose.
#
#   Needs kotlinc (tools/bootstrap.sh --harness-tools). No network, no SDK, no device.
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-streamclock
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}

fail() { echo "::error::$1"; echo "$1" >&2; exit "${2:-1}"; }

[ -x "$KOTLINC" ] || fail "no kotlinc at $KOTLINC: tools/bootstrap.sh --harness-tools installs it"
rm -rf "$WORK"; mkdir -p "$WORK"

python3 -I "$HERE/gen.py" "$ROOT/app/src/main/java/com/sachinbaria/easyvoice" "$WORK/Clock.kt" \
  || fail "gen.py could not lift StreamClock out of PiperEngine.kt: the app moved and this harness must follow it"

"$KOTLINC" -nowarn -include-runtime -d "$WORK/streamclock.jar" "$WORK/Clock.kt" "$HERE/Driver.kt" > "$WORK/kotlinc.log" 2>&1 \
  || { cat "$WORK/kotlinc.log"; fail "the harness did not compile"; }
grep -vE "^(warning:|Picked up)" "$WORK/kotlinc.log" || true

# A LIFT THAT NAMES SOMETHING NOTHING PROVIDES IS A RED HERE, NOT AT RUN TIME (2026-12-30). This harness has no
# `[ -f "$WORK/check.jar" ]` line to hang the gate on, and its generated file is Clock.kt rather than Check.kt, so the
# hook is its own: the generated file AND this harness's Driver.kt, which is compiled beside it and is where a stand-in
# for an app function would be written. liftcheck names a call that is a function in PiperEngine.kt but declared in
# neither. Proved both ways on 2026-12-30: silent on the lift as it stands, and it names the probe when one is planted
# (a call to espeakInit from Driver.kt, reported at Driver.kt:189).
set +e
LC=$(python3 "$ROOT/tools/ci/liftcheck.py" --app "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/PiperEngine.kt" \
      --declares "$HERE/Driver.kt" "$WORK/Clock.kt" "$HERE/Driver.kt")
lcrc=$?
set -e
if [ "$lcrc" -ne 0 ] || [ -n "$LC" ]; then echo "$LC"; echo "streamclock: liftcheck - the lift names something nothing provides (see above)"; exit 1; fi

# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh). The gate builds every harness and runs
# none, and it refuses to run at all if a harness does not honour this - which is how this one landed unwired.
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

JH=${JAVA_HOME:-}
if [ -n "$JH" ] && [ -x "$JH/bin/java" ]; then JAVA=$JH/bin/java; else JAVA=java; fi
# NO PIPE ON THIS LINE, DELIBERATELY (2026-12-29): a tee'd run reports tee's status, and that is how the
# segmenter gate read green for its whole life. The driver's exit code is the step's.
"$JAVA" -cp "$WORK/streamclock.jar" DriverKt \
  || fail "the sizing policy did not answer as the app's code says it does (or, with EV_NEG set, it passed when it had to fail)"
