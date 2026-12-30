#!/usr/bin/env bash
# The two-thread session load in PiperEngine.load()'s split branch, lifted verbatim and driven
# with a fake createSession: both succeed, the encoder fails, the decoder fails, and an interrupt
# while it waits. Checks: both sessions made on success; the first failure is the one thrown; the
# OTHER session is closed when one fails; an interrupted load leaves no session open and unowned.
#   run.sh          -> PASS expected
#   EV_NEG=nocloseone -> removes the close of the other session on failure; must FAIL
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-pipersplitload${EV_NEG:+-$EV_NEG}
rm -rf "$WORK"; mkdir -p "$WORK"
python3 "$HERE/gen.py" "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/PiperEngine.kt" "$WORK/Block.kt"
python3 - "$HERE/Driver.kt" "$WORK/Block.kt" "$WORK/Check.kt" <<'EOF'
import sys
driver, block, out = sys.argv[1:4]
d = open(driver, encoding="utf-8").read()
if "//LIFTED//" not in d: sys.exit("driver has no //LIFTED// marker")
open(out, "w", encoding="utf-8").write(d.replace("//LIFTED//", open(block, encoding="utf-8").read()))
EOF
"$KOTLINC" -nowarn "$WORK/Check.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v -e '^warning' -e '^Picked up' || true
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
if [ "$lcrc" -ne 0 ] || [ -n "$LC" ]; then echo "$LC"; echo "pipersplitload: liftcheck - the lift names something nothing provides (see above)"; exit 1; fi

[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0
java -jar "$WORK/check.jar" 2>&1 | grep -v JAVA_TOOL
