#!/usr/bin/env bash
# splitByLocaleSpans (2026-11-11): the text is cut where a LocaleSpan begins and
# ends. This lifts the REAL function out of the working tree (and, to show the
# old faults, out of <ref>, default HEAD) and runs both over random texts and
# random spans -- set in any order, overlapping, nested, empty, ending at the
# last character, with and without a locale -- against fakes of the Android
# span classes. For the tree it checks, case by case:
#   - every character that is not white space comes out exactly once, in order;
#   - a piece inside a span carries that span's language (UNKNOWN when the span
#     has no locale), and a piece outside every span is UNKNOWN;
#   - a gap of only white space is not a piece of its own.
# The ref is only counted (characters dropped / repeated, wrong language).
# EV_NEG=plusone|unsorted|nomax|nolocale breaks the tree's copy on purpose: must FAIL.
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
REF=${1:-HEAD}
SVC=app/src/main/java/com/sachinbaria/easyvoice/EasyVoiceTtsService.kt
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-localespans${EV_NEG:+-$EV_NEG}
rm -rf "$WORK"; mkdir -p "$WORK"
git -C "$ROOT" show "$REF:$SVC" > "$WORK/Old.kt"
python3 - "$WORK/Old.kt" "$ROOT/$SVC" "$WORK/Lifted.kt" "${EV_NEG:-}" <<'PY'
import re, sys
old_src, new_src, out, neg = sys.argv[1:5]
def block(text, pat):
    m = re.search(pat, text, re.M)
    if not m: sys.exit("not found: " + pat)
    i = m.start(); j = text.index("{", m.end() - 1); depth = 0
    while True:
        c = text[j]
        if c == "{": depth += 1
        elif c == "}":
            depth -= 1
            if depth == 0: return text[i:j + 1]
        elif c == '"':
            j += 1
            while text[j] != '"':
                if text[j] == "\\": j += 1
                j += 1
        j += 1
old = block(open(old_src, encoding="utf-8").read(), r"^[ \t]*private fun splitByLocaleSpans\(")
new = block(open(new_src, encoding="utf-8").read(), r"^[ \t]*private fun splitByLocaleSpans\(")
orig = new
if neg == "plusone":   new = new.replace("prevEnd = end\n", "prevEnd = end + 1\n")
elif neg == "unsorted": new = new.replace(".sortedBy { span.getSpanStart(it) }", "")
elif neg == "nomax":    new = new.replace("maxOf(span.getSpanStart(localeSpan), prevEnd)", "span.getSpanStart(localeSpan)")
elif neg == "nolocale": new = new.replace('localeSpan.locale?.language.orEmpty().ifEmpty { "UNKNOWN" }', '"UNKNOWN"')
elif neg: sys.exit("unknown EV_NEG " + neg)
if neg and new == orig: sys.exit("EV_NEG=%s did not change the function" % neg)
old = old.replace("private fun splitByLocaleSpans(", "fun splitOld(")
new = new.replace("private fun splitByLocaleSpans(", "fun splitNew(")
chunk = block(open(new_src, encoding="utf-8").read(), r"^data class TextChunk\(")
open(out, "w", encoding="utf-8").write(
    "@file:Suppress(\"UNUSED_PARAMETER\", \"UNUSED_VARIABLE\")\n"
    "fun iso3OfCode(code: String): String = code\nvar localeSpansFlag = true\n" + chunk + "\n" + old + "\n" + new + "\n")
PY
cat "$HERE/Driver.kt" >> "$WORK/Lifted.kt"
"$KOTLINC" -nowarn "$WORK/Lifted.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v -e '^warning' -e '^Picked up' || true
[ -f "$WORK/check.jar" ] || { echo "did not compile"; exit 1; }
# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

java -jar "$WORK/check.jar" "${EV_CASES:-200000}" 2>&1 | grep -v JAVA_TOOL
