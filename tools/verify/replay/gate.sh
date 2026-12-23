#!/usr/bin/env bash
# THE GATE THAT PROVES ITSELF (2026-12-23).
#
#   tools/verify/replay/gate.sh              all eleven windows
#   tools/verify/replay/gate.sh cld2Pick     one of them
#
# A window that cannot fail is not a test. Each of the eleven span functions is
# broken on purpose here -- one targeted edit to a COPY of the core, the kind of
# edit a port makes by accident: a threshold moved, a filter dropped, a branch
# inverted -- and the window that owns that function must then fail, by name,
# while the other ten are not asked.
#
# The edits are listed below with what each one means, and every one of them is
# checked to still exist in the core before it is applied: a gate whose mutation
# silently stopped applying would report a pass for a broken harness, which is
# the exact failure this file exists to prevent.
#
# Exit 0 only if every mutation made its own window fail. Anything else -- a
# window that stayed green, a mutation that no longer applies, a build that
# broke -- is a failure here.
set -uo pipefail

HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
CPP="$ROOT/app/src/main/cpp"
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-replay
NEG="$WORK/neg"
mkdir -p "$NEG"

# name | the text to change | what it becomes | why a port would do this
MUTATIONS=$(cat <<'LIST'
cld2Unit	key += (char)script;\n    key.append(bytes, (size_t)detectBytes);	key.append(bytes, (size_t)detectBytes);	the script dropped from the cache key, so one script's answer is served for another
cld2HintedScore	const double score = summary == lang ? score3[0] : 0.0;	const double score = summary == lang ? score3[1] : 0.0;	the score read from the wrong rank
cld2Pick	if(l < L && allows(allowed, l)){ top = true; return l; }	if(l < L && allows(allowed, l)){ top = false; return l; }	the "this is CLD2's own first answer" flag never set
sentenceEndBetween	static bool sentenceEndBetween(const std::vector<SpanText>& texts, size_t ta, size_t a, size_t tb, size_t b){	static bool sentenceEndBetween(const std::vector<SpanText>& texts, size_t ta, size_t a, size_t tb, size_t b){ return true;	the function made to answer "a sentence ends here" every time
nameRunAlone	if(!hintCodes.empty() && !isHinted(lang)){	if(false){	the hint filter skipped, so a language the user has not enabled wins
nameSharedSentences	static const double kCloseScoreLog = -0.1;	static const double kCloseScoreLog = -0.0001;	the close-score margin narrowed to nothing
nameSpanTexts	if(run.script >= 1 && run.script <= 6 && slotLangs[run.script].size() >= 2) continue;	if(run.script >= 1 && run.script <= 6 && slotLangs[run.script].size() >= 99) continue;	a shared script named run by run instead of sentence by sentence
spanTriples	const int kMaxSpans = 128;	const int kMaxSpans = 1;	the span cap cut to one
languageSpansFlat	texts[0].named = true;\n    scanScriptRuns(text, texts[0].runs);\n    nameSpanTexts(texts, hintState);\n    return spanTriples(texts[0], blankWhole);	texts[0].named = false;\n    scanScriptRuns(text, texts[0].runs);\n    nameSpanTexts(texts, hintState);\n    return spanTriples(texts[0], blankWhole);	the text never named at all
foldAndSpansFlat	if(forRecord) flat.emplace_back(); else flat.push_back(folded);	flat.emplace_back();	the fold slot always empty, as processDirect asks for -- but everywhere
chunksSpansFlat	if(singleStops && units == 1) continue;	if(false) continue;	the single-unit shortcut dropped, so a one-character chunk is walked
LIST
)

want=${1:-}
bad=0
ran=0
printf '%-20s %-6s %s\n' "window" "result" "mutation"
while IFS=$'\t' read -r name old new why; do
  [ -z "${name:-}" ] && continue
  if [ -n "$want" ] && [ "$want" != "$name" ]; then continue; fi
  ran=$((ran + 1))
  src="$NEG/$name.cpp"
  if ! python3 - "$CPP/tts_engine_core.cpp" "$src" "$old" "$new" <<'PY'
import sys
core, out, old, new = sys.argv[1:5]
s = open(core, encoding="utf-8").read()
old = old.replace("\\n", "\n")
new = new.replace("\\n", "\n")
if s.count(old) != 1:
    sys.exit("gate: the mutation no longer applies exactly once (%d matches)" % s.count(old))
open(out, "w", encoding="utf-8").write(s.replace(old, new, 1))
PY
  then
    printf '%-20s %-6s %s\n' "$name" "BROKE" "$why"
    bad=$((bad + 1)); continue
  fi
  out=$(EV_CORE="$src" EV_SKIP_HEADER=1 bash "$HERE/check.sh" "$name" 2>&1)
  if [ $? -eq 0 ]; then
    printf '%-20s %-6s %s\n' "$name" "GREEN" "$why -- this window cannot fail"
    bad=$((bad + 1))
  elif ! printf '%s\n' "$out" | grep -q -e "^FAIL  $name " -e "^CRASH $name "; then
    printf '%-20s %-6s %s\n' "$name" "OTHER" "$why -- it failed, but not as $name:"
    printf '%s\n' "$out" | tail -3 | sed 's/^/                       /'
    bad=$((bad + 1))
  else
    printf '%-20s %-6s %s\n' "$name" "FAILS" "$why"
  fi
done <<< "$MUTATIONS"

if [ "$ran" -eq 0 ]; then
  echo "gate: no mutation named ${want:-?}"; exit 2
fi
if [ "$bad" -ne 0 ]; then
  echo "GATE FAILED: $bad of $ran mutations did not make their own window fail"
  exit 1
fi
echo "GATE PASSED: $ran of $ran windows fail when their function is broken"
