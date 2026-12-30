#!/usr/bin/env bash
# THE STREAM CLOCK'S CHUNK SIZES (owner, 2026-12-02: a heavy voice "Atak Atak
# Ke Chalti Hai" on long text). Lifts PiperEngine's STREAM_* and StreamClock from
# a ref (libpiper's rule) and from the working tree, and simulates both on the
# same requests -- labels, sentences, paragraphs of several pieces -- for
# decoders from 50x faster than real time to slower than it, steady and with
# +-15% noise a chunk. Checks: the first sound is never LATER than it was (the
# first chunk is libpiper's 32 until the voice's decoder has been measured, and
# then the smallest of 8, 16, 24 that leaves no more gaps or silence); a fast
# decoder (r <= 0.34) gets exactly libpiper's chunks while cold; wherever
# libpiper's rule leaves
# gaps the new one leaves at most a tenth of them and less silence; overall at
# most half the silence; and with a steady decoder no request has more gaps,
# or more silence plus 0.1 s a gap (STREAM_GAP_SECONDS), than libpiper's rule.
# With noise a request can trade several short breaks for one longer pause:
# counted and printed, not failed. EV_SHOW=1 prints such requests.
#   run.sh [requests per speed] [ref]   EV_NEG=libpiper|nolook|noafter|always breaks it on purpose (must FAIL)
#   EV_COLD_ALL=1 asks the COLD pass (no measured speed) to be libpiper's at every speed, which holds only when the
#   ref is the tree before the first-chunk change: with libpiper's rule as the ref the tree differs from it at slow
#   decoders by design (keepUpFrames).
set -euo pipefail
N=${1:-400}
REF=${2:-72d606f}
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-streamsched${EV_NEG:+-$EV_NEG}
rm -rf "$WORK"; mkdir -p "$WORK"
SRC=app/src/main/java/com/sachinbaria/easyvoice/PiperEngine.kt
git -C "$ROOT" show "$REF:$SRC" > "$WORK/old.kt"
cp "$ROOT/$SRC" "$WORK/new.kt"
case "${EV_NEG:-}" in
  libpiper) sed -i 's/^            if (frameSeconds <= 0.0) return libpiper$/            return libpiper/' "$WORK/new.kt" ;;
  nolook)   sed -i 's/^            if (viaLibpiper.first == 0) return libpiper$/            if (false) return libpiper/; s/^            return if (better) keeping else libpiper$/            return keeping/' "$WORK/new.kt" ;;
  noafter)  sed -i 's/^            return maxOf(after, libpiper).coerceIn/            return libpiper.coerceIn/' "$WORK/new.kt" ;;
  always)   sed -i 's/^            if (keepUp <= libpiper) return libpiper$/            if (false) return libpiper/; s/^            if (viaLibpiper.first == 0) return libpiper$/            if (false) return libpiper/; s/^            return if (better) keeping else libpiper$/            return keeping/' "$WORK/new.kt" ;;
esac
python3 -I "$HERE/gen.py" "$WORK/old.kt" "$WORK/new.kt" "$WORK/Clocks.kt"
cat "$WORK/Clocks.kt" "$HERE/Driver.kt" > "$WORK/Check.kt"
"$KOTLINC" -nowarn "$WORK/Check.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v '^warning' || true
[ -f "$WORK/check.jar" ] || { echo "did not compile"; exit 1; }
# A LIFT THAT NAMES SOMETHING NOTHING PROVIDES IS A RED HERE, NOT AT RUN TIME (2026-12-30). liftcheck.py reads the
# generated file and names a call that is a function in the app's own source but neither declared nor lifted - the shape
# that broke restore, persist and audiofocus on 2026-12-30 (an app change inside a lifted function, or a deleted object a
# lift still named). A report here is a failure; an empty answer is the pass. Proved on this harness both ways: silent on
# the lift as it stands, and it names the probe when one is planted (0162's message carries both runs).
set +e
LC=$(python3 "$ROOT/tools/ci/liftcheck.py" --app "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/PiperEngine.kt" --declares "$HERE/Driver.kt" "$WORK/Check.kt")
lcrc=$?
set -e
if [ "$lcrc" -ne 0 ] || [ -n "$LC" ]; then echo "$LC"; echo "streamsched: liftcheck - the lift names something nothing provides (see above)"; exit 1; fi

# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

java -jar "$WORK/check.jar" "$N" 2>&1 | grep -v JAVA_TOOL
