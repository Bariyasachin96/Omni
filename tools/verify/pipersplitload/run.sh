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
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0
java -jar "$WORK/check.jar" 2>&1 | grep -v JAVA_TOOL
