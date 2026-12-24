#!/usr/bin/env bash
# The names of languages and countries (owner, 2026-11-20): LangStore.languageName
# and countryName -- android.icu LocaleDisplayNames for a list or a menu -- lifted
# from the tree and run on ICU4J 79.1, against what Locale.getDisplayLanguage() and
# getDisplayCountry() answer on Android: libcore's own steps (read in libcore main:
# "" for no code, the code itself for one BCP 47 cannot hold, else ICU's
# getDisplayLanguage/getDisplayCountry on the two BCP 47 tags, LocaleNative),
# transcribed below. Every code ICU and the platform know, in every locale ICU has:
# the names must be the same but for their capitals, and those must change where
# the phone's language capitalises list items. And ListFormatter's lists.
# EV_NEG=nocontext (no display context) | nocheck (no libcore checks) must FAIL.
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
ICU=$ROOT/tools/.cache/icu4j-79.1.jar
[ -s "$ICU" ] || curl -sfL --retry 3 --retry-delay 2 --retry-connrefused --connect-timeout 20 -o "$ICU" https://repo1.maven.org/maven2/com/ibm/icu/icu4j/79.1/icu4j-79.1.jar || { echo "could not fetch ICU4J"; exit 2; }
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-langnames${EV_NEG:+-$EV_NEG}
rm -rf "$WORK"; mkdir -p "$WORK"
python3 - "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/LangStore.kt" "$WORK/Lifted.kt" "${EV_NEG:-}" <<'PY'
import sys
src, out, neg = sys.argv[1:4]
t = open(src, encoding="utf-8").read()
def block(head):
    i = t.index(head); j = t.index("{", i); d = 0
    while True:
        c = t[j]
        if c == "{": d += 1
        elif c == "}":
            d -= 1
            if d == 0: return t[i:j + 1]
        j += 1
k = t.index("    class LanguageNames("); cls = t[k:t.index("\n", k)]
k = t.index("    @Volatile private var namesTable"); tab = t[k:t.index("\n", t.index("\n", k) + 1)]
body = "\n".join([cls, tab, block("private fun namesTable()"), block("fun languageName("), block("fun countryName(")])
orig = body
if neg == "nocontext":
    body = body.replace(", android.icu.text.DisplayContext.CAPITALIZATION_FOR_UI_LIST_OR_MENU", "")
elif neg == "nocheck":
    body = body.replace('if (code.length !in 2..3 || !code.all { it in \'a\'..\'z\' || it in \'A\'..\'Z\' } || language.isEmpty() || language == "und") return code', "")
elif neg:
    sys.exit("unknown EV_NEG " + neg)
if neg and body == orig: sys.exit("EV_NEG=" + neg + " changed nothing")
body = body.replace("android.icu.", "com.ibm.icu.").replace("@JvmStatic\n", "").replace("@JvmField ", "")
open(out, "w", encoding="utf-8").write("object Names {\n" + body + "\n}\n")
PY
# Kotlin wants every import before the first declaration.
{ grep '^import ' "$HERE/Driver.kt"; grep '^import ' "$WORK/Lifted.kt" || true; grep -v '^import ' "$WORK/Lifted.kt"; grep -v '^import ' "$HERE/Driver.kt"; } > "$WORK/Check.kt"
"$KOTLINC" -nowarn -jvm-target 17 -cp "$ICU" "$WORK/Check.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v -e '^warning' -e 'Picked up' || true
[ -f "$WORK/check.jar" ] || { echo "did not compile"; exit 1; }
# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

java -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -cp "$WORK/check.jar:$ICU" CheckKt 2>&1 | grep -v -e JAVA_TOOL -e 'Picked up'
