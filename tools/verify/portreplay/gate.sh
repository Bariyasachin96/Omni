#!/usr/bin/env bash
# THE WINDOW THAT PROVES ITSELF: break sentenceEndBetween, watch it fail by name.
#
#   tools/verify/portreplay/gate.sh            all three mutations
#   tools/verify/portreplay/gate.sh danda      one of them
#
# A window that passes on a broken copy is not a window, and this repo has
# already lost a night to gates that reported a state they were not in
# (tools/verify/replay/README.md). Each mutation below is one targeted edit to a
# COPY of app/src/main/java/com/sachinbaria/easyvoice/Spans.kt -- the kind of
# edit a port makes by accident -- and the window must then fail, by name, while
# the untouched file must pass.
#
# THE MUTATIONS RUN AGAINST THE CORE'S CHUNK LISTS (native-chunks.sh), not the
# port's own: with the port's chunker 14 cases already differ for a reason that
# is not this function, and a mutation that has to be seen through those would
# be proving two things at once. Here the chunks are the recorded ones, so a red
# can only be the sentence walk.
#
# Every substitution is checked to apply exactly once: a gate whose mutation
# silently stopped applying would report a pass for a broken harness.
set -uo pipefail

HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
APP="$ROOT/app/src/main/java/com/sachinbaria/easyvoice"
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-portreplay-gate
rm -rf "$WORK"; mkdir -p "$WORK"
CHUNKS=${EV_CHUNKS:-$WORK/chunks.tsv}

want=${1:-}
bad=0
ran=0

mkdir -p "$(dirname "$CHUNKS")"
if [ ! -f "$CHUNKS" ]; then
  echo "chunks  the core's chunk lists, once"
  bash "$HERE/native-chunks.sh" "$CHUNKS" || { echo "FAILED: the core's chunk lists did not build"; exit 1; }
fi

# name | the text to change | what it becomes | why a port would do this
MUTATIONS=$(cat <<'LIST'
danda	0x964, 0x965,	0x965,	the danda dropped -- one of the thirteen sentence-end characters, and one the corpus reads in 44 cases
doubleDanda	0x964, 0x965,	0x964,	the double danda dropped -- the character this corpus could not see until 2026-12-24, when the window's coverage line named it
anygap	if (isSentenceEnd(cp)) return true	return true	the test dropped, so any gap between two runs counts as a sentence end
tail	for (t in ta + 1 until tb) if (scan(texts[t].text, 0, texts[t].text.length)) return true	for (t in ta + 1 until tb - 1) if (scan(texts[t].text, 0, texts[t].text.length)) return true	the walk skips the last text between, an off-by-one in the cross-text case
LIST
)

echo
echo "== the untouched file must pass"
if EV_CHUNKS="$CHUNKS" bash "$HERE/run.sh" > "$WORK/clean.log" 2>&1; then
  echo "ok    sentenceEndBetween green on $(grep -c '^case	' "$ROOT/tools/verify/replay/corpus/replay.corpus") cases, so a red below is the mutation"
else
  bad=1
  echo "FAIL  the untouched port is not green, so this gate cannot attribute anything:"
  tail -5 "$WORK/clean.log"
fi

printf '\n%-10s %-6s %s\n' "mutation" "result" "what it breaks"
while IFS=$'\t' read -r name old new why; do
  [ -z "${name:-}" ] && continue
  if [ -n "$want" ] && [ "$want" != "$name" ]; then continue; fi
  ran=$((ran + 1))
  src="$WORK/Spans.$name.kt"
  if ! python3 - "$APP/Spans.kt" "$src" "$old" "$new" <<'PY'
import sys
src, out, old, new = sys.argv[1:5]
s = open(src, encoding="utf-8").read()
old = old.replace("\\n", "\n"); new = new.replace("\\n", "\n")
n = s.count(old)
if n != 1:
    sys.exit("mutation applies %d times, not once" % n)
open(out, "w", encoding="utf-8").write(s.replace(old, new))
PY
  then
    bad=1
    printf '%-10s %-6s %s\n' "$name" "FAIL" "the mutation no longer applies -- this gate has rotted"
    continue
  fi
  if EV_SPANS="$src" EV_CHUNKS="$CHUNKS" bash "$HERE/run.sh" > "$WORK/$name.log" 2>&1; then
    bad=1
    printf '%-10s %-6s %s\n' "$name" "FAIL" "the window stayed green on a broken function ($why)"
    tail -3 "$WORK/$name.log" | sed 's/^/             /'
  else
    line=$(grep -m1 '^FAIL' "$WORK/$name.log" || true)
    case "$line" in
      *sentenceEndBetween*) printf '%-10s %-6s %s\n' "$name" "ok" "$why" ;;
      *) bad=1; printf '%-10s %-6s %s\n' "$name" "FAIL" "failed, but not by name: $line" ;;
    esac
  fi
done <<< "$MUTATIONS"

echo
if [ "$bad" = 0 ]; then
  echo "PASSED -- $ran of $ran mutations made sentenceEndBetween fail by name"
else
  echo "FAILED"
fi
exit "$bad"
