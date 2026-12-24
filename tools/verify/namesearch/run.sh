#!/usr/bin/env bash
# NameSearch (owner, 2026-11-20): the Languages screen's and the Add app list's
# search -- each letter replaced by its primary collation weights in the phone's
# language, the query's weights looked for in the label's -- against the rule it
# replaced (lowercase both in the phone's language, String.contains), with the
# REAL class lifted from NameSearch.kt and run on ICU4J 79.1 (the library behind
# Android's android.icu). Over the language names of 48 phone languages:
#   * every name is found by every start of each of its words, typed as shown or
#     in lower case (Devanagari, Tamil, Thai, Burmese joined letters included);
#   * nothing the old rule found is lost; what it gains is counted.
# EV_NEG=tertiary (case and accents kept) | whole (the whole text's weights, so
# the language's contractions) | stringsearch (ICU's StringSearch, which matches
# whole grapheme clusters only) | old (the old rule itself) must FAIL.
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
ICU=$ROOT/tools/.cache/icu4j-79.1.jar
[ -s "$ICU" ] || curl -sfL --retry 3 --retry-delay 2 --retry-connrefused --connect-timeout 20 -o "$ICU" https://repo1.maven.org/maven2/com/ibm/icu/icu4j/79.1/icu4j-79.1.jar || { echo "could not fetch ICU4J"; exit 2; }
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-namesearch${EV_NEG:+-$EV_NEG}
rm -rf "$WORK"; mkdir -p "$WORK"
python3 - "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/NameSearch.kt" "$WORK/Lifted.kt" "${EV_NEG:-}" <<'PY'
import sys
src, out, neg = sys.argv[1:4]
t = open(src, encoding="utf-8").read()
i = t.index("class NameSearch(")
j = t.index("\n}\n", i) + 3
cls = t[i:j]
orig = cls
if neg == "tertiary":
    cls = cls.replace("val primary = CollationElementIterator.primaryOrder(element)", "val primary = element")
elif neg == "whole":
    k = cls.index("    private fun letterWeights(letter: Int): IntArray {")
    m = cls.index("\n    }\n", k) + 7
    whole = cls[k:m].replace("private fun letterWeights(letter: Int): IntArray {", "private fun textWeights(text: String): IntArray {").replace(
        "collator.getCollationElementIterator(String(Character.toChars(letter)))", "collator.getCollationElementIterator(text)")
    cls = cls.replace("    fun weights(text: String): IntArray {", whole + "    fun weights(text: String): IntArray = textWeights(text)\n    fun weightsUnused(text: String): IntArray {")
elif neg in ("old", "stringsearch"):   # the driver searches the old way / with ICU's StringSearch
    pass
elif neg:
    sys.exit("unknown EV_NEG " + neg)
if neg and neg not in ("old", "stringsearch") and cls == orig: sys.exit("EV_NEG=" + neg + " changed nothing")
cls = cls.replace("android.icu.", "com.ibm.icu.")
head = "import com.ibm.icu.text.CollationElementIterator\nimport com.ibm.icu.text.Collator\nimport com.ibm.icu.text.RuleBasedCollator\nimport java.util.Locale\n"
open(out, "w", encoding="utf-8").write(head + cls + '\nconst val NEG = "' + neg + '"\n')
PY
# Kotlin wants every import before the first declaration.
{ grep '^import ' "$HERE/Driver.kt"; grep '^import ' "$WORK/Lifted.kt" || true; grep -v '^import ' "$WORK/Lifted.kt"; grep -v '^import ' "$HERE/Driver.kt"; } > "$WORK/Check.kt"
"$KOTLINC" -nowarn -jvm-target 17 -cp "$ICU" "$WORK/Check.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v -e '^warning' -e 'Picked up' || true
[ -f "$WORK/check.jar" ] || { echo "did not compile"; exit 1; }
# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

java -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -cp "$WORK/check.jar:$ICU" CheckKt 2>&1 | grep -v -e JAVA_TOOL -e 'Picked up'
