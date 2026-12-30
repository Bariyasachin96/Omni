#!/usr/bin/env bash
# #3 #4 #5 (owner, 2026-10-01): the one-walk LangStore answers against the old
# separate walks of commit <ref>, and the "push the detect sets only when the
# list changed" logic against the truth after every change. Lifted from the
# real files by gen.py.
#   run.sh [ref]    ref defaults to 99393a3
# 2026-11-19: every lookup through the language index against the walk it
# replaced (EV_PREV, default 98d44dd). EV_NEG=noinvalidate|noversion must FAIL.
# 2026-12-28: the service pushes its sets through the port feed now, so this harness's subject moved from the native
# setters to EngineSettings. EV_NEG=portdrop throws away what the port is given and must FAIL: without that, nothing
# shows the harness is still measuring the path the app uses, and a green here would be a green that measured nothing.
set -euo pipefail
REF=${1:-99393a3}
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
SRC=$ROOT/app/src/main/java/com/sachinbaria/easyvoice
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-langstore
rm -rf "$WORK"; mkdir -p "$WORK"
git -C "$ROOT" show "$REF:app/src/main/java/com/sachinbaria/easyvoice/LangStore.kt" > "$WORK/OldLangStore.kt"
# the walks the language index replaced (2026-11-19)
git -C "$ROOT" show "${EV_PREV:-98d44dd}:app/src/main/java/com/sachinbaria/easyvoice/LangStore.kt" > "$WORK/PrevLangStore.kt"
NEG=${EV_NEG:-}
GENNEG=$NEG; [ "$NEG" = portdrop ] && GENNEG=""
EV_NEG=$GENNEG python3 "$HERE/gen.py" "$WORK/OldLangStore.kt" "$SRC/LangStore.kt" "$SRC/EasyVoiceTtsService.kt" "$HERE/Driver.kt" "$WORK/Check.kt" "$WORK/PrevLangStore.kt"
# THE PORT'S RECORD IS THROWN AWAY (2026-12-28), for the negative above. The two setters keep their signatures and lose
# their bodies; a run that still passes after this is a run that never read the port.
if [ "$NEG" = portdrop ]; then
  cp "$WORK/Check.kt" "$WORK/Check.before.kt"
  python3 "$HERE/portdrop.py" "$WORK/Check.kt" || exit 1
  cmp -s "$WORK/Check.before.kt" "$WORK/Check.kt" && { echo "EV_NEG=portdrop changed nothing"; exit 3; }
fi
"$KOTLINC" -nowarn "$WORK/Check.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v '^warning' || true
[ -f "$WORK/check.jar" ] || { echo "did not compile"; exit 1; }
# A LIFT THAT NAMES SOMETHING NOTHING PROVIDES IS A RED HERE, NOT AT RUN TIME (2026-12-30). liftcheck.py reads the
# generated file and names a call that is a function in the app's own source but neither declared nor lifted - the shape
# that broke restore, persist and audiofocus on 2026-12-30. A report here is a failure; an empty answer is the pass.
# Proved on this harness both ways: silent on the lift as it stands, and it names the probe when one is planted.
set +e
LC=$(python3 "$ROOT/tools/ci/liftcheck.py" --app "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/EasyVoiceTtsService.kt" --app "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/LangStore.kt" --declares "$HERE/Driver.kt" "$WORK/Check.kt")
lcrc=$?
set -e
if [ "$lcrc" -ne 0 ] || [ -n "$LC" ]; then echo "$LC"; echo "langstore: liftcheck - the lift names something nothing provides (see above)"; exit 1; fi

# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

java -jar "$WORK/check.jar" 2>&1 | grep -v JAVA_TOOL
