#!/usr/bin/env bash
# THE MARKER'S READ AND WRITE, AS TWO THREADS SEE THEM (2026-12-29).
#
# ready() reads "lang-<code>.ready" from the fetch half, on Dispatchers.IO, while compileLanguage writes it on
# eSpeak NG's thread. The write was File.writeText, which truncates the file before it writes it, so a read
# landing in that window saw a short or empty marker, said "not ready", and fetched the language again -- the
# in-code comment called that idempotent and harmless, and the cost is a redundant fetch.
#
# The marker is published now: the bytes go to a .part file and a move gives the marker's own name the
# finished file, so a reader sees the previous complete marker or the new one and never the middle.
#
#   run.sh              nine cases, ALL PASS
#   EV_NEG=inplace      the .part write and the move replaced by File.writeText again, the defect back; the
#                       case "the marker was never seen half-written" must then go red, and the reader's own
#                       count of what it saw is printed with it
#   EV_COMPILE_ONLY=1   build the harness and stop, for the compile gate
#
# WHAT IT DOES NOT PROVE, said here rather than implied: the API 24/25 fallback (File.renameTo) - the harness
# runs on a JVM, which has java.nio.file, so it takes the API 26 path, and gen.py says where it is chosen. The
# fixture's marker is also longer than the app's 64-character SHA-256 (see Driver.kt's header): the code path is
# the app's own, the number of bytes is not, because a 64-byte write is too short for a reader to land inside.
set -uo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
[ -x "$KOTLINC" ] || { echo "readymarker: kotlinc missing (tools/bootstrap.sh fetches it into tools/.cache)"; exit 1; }
NEG=${EV_NEG:-}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-readymarker${NEG:+-$NEG}
SVC=$ROOT/app/src/main/java/com/sachinbaria/easyvoice/PiperEngine.kt
rm -rf "$WORK"; mkdir -p "$WORK"
python3 "$HERE/gen.py" "$SVC" "$HERE/Driver.kt" "$WORK/Check.kt" "$NEG" || exit 1
"$KOTLINC" -nowarn -jvm-target 17 -cp "${EV_APP_CP:-}" "$WORK/Check.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v -e '^warning' -e '^Picked up' || true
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
if [ "$lcrc" -ne 0 ] || [ -n "$LC" ]; then echo "$LC"; echo "readymarker: liftcheck - the lift names something nothing provides (see above)"; exit 1; fi

# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0
java -cp "$WORK/check.jar" CheckKt 2>&1 | grep -v JAVA_TOOL
