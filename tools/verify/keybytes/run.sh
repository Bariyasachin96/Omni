#!/usr/bin/env bash
# THE SENDER'S KEY READ CANNOT BE MADE TO READ FOREVER (2026-12-24). KeyFile.import reads the
# service-account key the owner picked through the Storage Access Framework, and it used to call
# readBytes() and check the size afterwards: a content provider serving an endless or very large
# stream out-of-memory-killed the sender before the cap could refuse it. The bound now lives in the
# reader (KeyBytes.readAtMost), and this compiles THAT FILE and runs it against streams that are
# hostile the way a provider can be:
#   - an endless stream is refused, and refused after no more than the cap plus one buffer;
#   - a stream of exactly the cap is accepted whole;
#   - one byte over the cap is refused, at the cap and not at the end;
#   - a small stream comes back byte for byte.
# The declared length a provider answers (AssetFileDescriptor.getLength) is a hint the sender reads
# only to refuse early: a provider may answer UNKNOWN_LENGTH or answer wrongly, so the count here is
# what the sender actually relies on.
#   tools/verify/keybytes/run.sh
#   EV_NEG=bigchunk|norefuse breaks the copy (must FAIL)
#   EV_COMPILE_ONLY=1 stops after the build (tools/ci/harness-compile.sh)
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
SRC=$ROOT/sender/src/main/java/com/sachinbaria/easyvoice/sender/KeyBytes.kt
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
STDLIB=$ROOT/tools/.cache/kotlinc/lib/kotlin-stdlib.jar
[ -x "$KOTLINC" ] || { echo "missing $KOTLINC (tools/bootstrap.sh --harness-tools)"; exit 1; }
[ -f "$STDLIB" ] || { echo "missing $STDLIB (tools/bootstrap.sh --harness-tools)"; exit 1; }
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-keybytes${EV_NEG:+-$EV_NEG}
rm -rf "$WORK"; mkdir -p "$WORK/out"
cp "$SRC" "$WORK/KeyBytes.kt"
case "${EV_NEG:-}" in
  "") ;;
  # A buffer the size of the whole cap: the endless stream is then refused only after cap + 1 MiB,
  # so the "refused early" assertion is the one that catches it.
  bigchunk) sed -i 's/private const val CHUNK = 8 \* 1024/private const val CHUNK = 1024 * 1024/' "$WORK/KeyBytes.kt" ;;
  # No refusal at all: the over-cap stream is returned instead of refused.
  norefuse) sed -i 's/if (total > max) throw IllegalArgumentException("it is too large for a key")/if (total > max) break/' "$WORK/KeyBytes.kt" ;;
  *) echo "unknown EV_NEG=$EV_NEG"; exit 2 ;;
esac
if [ -n "${EV_NEG:-}" ] && cmp -s "$SRC" "$WORK/KeyBytes.kt"; then echo "EV_NEG=$EV_NEG changed nothing"; exit 2; fi
"$KOTLINC" -d "$WORK/out" "$WORK/KeyBytes.kt" "$HERE/Driver.kt" 2>&1 | grep -v "^warning:" || true
[ -f "$WORK/out/DriverKt.class" ] || { echo "compile failed"; exit 1; }
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0
status=0
java -cp "$WORK/out:$STDLIB" DriverKt || status=1
[ $status = 0 ] && echo "ALL PASS" || { echo "FAILED"; exit 1; }
