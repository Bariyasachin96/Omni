#!/usr/bin/env bash
# ChunkJoiner (owner, 2026-11-06): neighbouring DETECTED runs whose final
# language is the same are spoken as one chunk; a "separate" chunk (a locale
# span, a number/punctuation/emoji piece in its Specific language) is never
# joined and ends the run. This lifts the REAL class out of
# EasyVoiceTtsService.kt and checks, over random event sequences, step by step:
#   - nothing is lost, added or reordered (all chunk texts == all inputs);
#   - a piece joins the chunk before it only if both are detected runs of the
#     same language, and every chunk keeps the language of its pieces;
#   - it joins whenever it may (no two neighbouring detected chunks of one
#     language are left apart).
# EV_NEG=nolang|noreset|never|joinsep breaks the class on purpose: must FAIL.
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
SRC=${EV_SRC:-$ROOT/app/src/main/java/com/sachinbaria/easyvoice/EasyVoiceTtsService.kt}
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-runjoin
rm -rf "$WORK"; mkdir -p "$WORK"
python3 - "$SRC" "$WORK/Lifted.kt" "${EV_NEG:-}" <<'PY'
import re, sys
src, out, neg = sys.argv[1], sys.argv[2], sys.argv[3]
text = open(src, encoding="utf-8").read()
def block(start_pat):
    m = re.search(start_pat, text, re.M)
    if not m: sys.exit("not found: " + start_pat)
    i = m.start(); j = text.index("{", m.end() - 1); depth = 0
    while True:
        c = text[j]
        if c == "{": depth += 1
        elif c == "}":
            depth -= 1
            if depth == 0: return text[i:j + 1]
        j += 1
chunk = block(r"^data class TextChunk\(")
joiner = block(r"^class ChunkJoiner\(")
if neg == "nolang":  joiner = joiner.replace("prev != null && prev.lang == lang", "prev != null")
elif neg == "noreset": joiner = joiner.replace("chunks.add(chunk); last = null", "chunks.add(chunk)")
elif neg == "never":  joiner = joiner.replace("prev != null && prev.lang == lang", "prev != null && prev.lang == lang && false")
elif neg == "joinsep": joiner = joiner.replace("fun separate(chunk: TextChunk) { chunks.add(chunk); last = null }",
    "fun separate(chunk: TextChunk) { val p = last; if (p != null && p.lang == chunk.lang) p.text += chunk.text else { chunks.add(chunk); last = chunk } }")
elif neg: sys.exit("unknown EV_NEG " + neg)
if neg and joiner == block(r"^class ChunkJoiner\("): sys.exit("EV_NEG=%s did not change the class" % neg)
open(out, "w", encoding="utf-8").write(
    "@file:Suppress(\"UNUSED_PARAMETER\")\nfun iso3OfCode(code: String): String = code\n" + chunk + "\n" + joiner + "\n")
PY
cat "$HERE/Driver.kt" >> "$WORK/Lifted.kt"
"$KOTLINC" -nowarn "$WORK/Lifted.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v -e '^warning' -e '^Picked up' || true
[ -f "$WORK/check.jar" ] || { echo "did not compile"; exit 1; }
# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

java -jar "$WORK/check.jar" 2>&1 | grep -v JAVA_TOOL
