#!/usr/bin/env bash
# The scan's voice merge (EngineFinder.mergeVoice, owner 2026-11-20) against the
# list walk it replaced (addVoiceToMatchingEntry + normalizeLocale of REF,
# default HEAD): the same rows, in the same order, with the same names, over
# every JVM locale and synthetic ones (three-letter regions, numeric regions,
# empty and unknown codes, non-ASCII case pairs), many engines per scan, voices
# in random order. Locale's ISO3 getters are emulated as ANDROID answers them
# (libcore Locale.java: a three-letter code is returned as is, an empty one is
# "", anything else asks ICU, which throws for an unknown code); the JDK's own
# getISO3Country throws for a three-letter region, which Android does not.
# Counts the ICU questions each way. The NEW code is lifted from the tree with
# IsoCodes' real Locale cache. EV_NEG=nocountry|nofold|newrow|noname break the
# new merge and must FAIL.
set -euo pipefail
REF=${1:-6f96d7c}; N=${2:-3000}   # 6f96d7c: the last commit with the walk
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
. "$ROOT/tools/verify/libjar.sh"
COLL=$(lib_collection)
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-scanmerge${EV_NEG:+-$EV_NEG}
rm -rf "$WORK"; mkdir -p "$WORK"
SRC=app/src/main/java/com/sachinbaria/easyvoice
git -C "$ROOT" show "$REF:$SRC/EngineFinder.kt" > "$WORK/OldEngineFinder.kt"
python3 - "$WORK/OldEngineFinder.kt" "$ROOT/$SRC/EngineFinder.kt" "$ROOT/$SRC/IsoCodes.kt" "$WORK" "${EV_NEG:-}" <<'PY'
import re, sys
old_src, new_src, iso_src, work, neg = sys.argv[1:6]
ANDROID_ORDER = """
val AndroidCaseInsensitiveOrder: Comparator<String> = Comparator { s1, s2 ->
    val n1 = s1.length; val n2 = s2.length; val min = Math.min(n1, n2)
    var i = 0; var out = 0
    while (i < min) {
        var c1 = s1[i]; var c2 = s2[i]
        if (c1 != c2) {
            c1 = Character.toUpperCase(c1); c2 = Character.toUpperCase(c2)
            if (c1 != c2) {
                c1 = Character.toLowerCase(c1); c2 = Character.toLowerCase(c2)
                if (c1 != c2) { out = c1 - c2; break }
            }
        }
        i++
    }
    if (i < min) out else n1 - n2
}
"""
def cut(text, start, end):
    a = text.index(start); b = text.index(end, a)
    return text[a:b]
old = open(old_src, encoding="utf-8").read()
old_part = cut(old, "    @JvmStatic fun iso3Of(loc: Locale?)", "    // Only for a language whose Backup TTS is on")
assert "fun addVoiceToMatchingEntry" in old_part and "fun normalizeLocale" in old_part
old_part = old_part.replace(".isO3Language", ".androidIso3Language()").replace(".isO3Country", ".androidIso3Country()")
old_part = old_part.replace("localeOf(", "countedLocaleOf(")
new = open(new_src, encoding="utf-8").read()
new_part = cut(new, "    @JvmStatic fun iso3Of(loc: Locale?)", "    // Only for a language whose Backup TTS is on")
assert "fun mergeVoice" in new_part and "fun addVoiceToMatchingEntry" not in new_part
if neg == "nocountry":
    new_part = new_part.replace("Triple(pkg, iso3, iso3CountryOf(loc))", 'Triple(pkg, iso3, "")')
elif neg == "nofold":   # the codes compared as they are, case and all
    new_part = new_part.replace(".thenBy(String.CASE_INSENSITIVE_ORDER) { it.second }", ".thenBy { it.second }").replace(
        ".thenBy(String.CASE_INSENSITIVE_ORDER) { it.third }", ".thenBy { it.third }")
elif neg == "newrow":
    new_part = new_part.replace("val row = byKey.getOrPut(", "val row = byKey.remove(").replace(
        ") {\n            ScanVoice(pkg, engineName, loc, arrayListOf(\"*Default\")).also { rows.add(it) }\n        }",
        ").let {\n            ScanVoice(pkg, engineName, loc, arrayListOf(\"*Default\")).also { rows.add(it) }\n        }")
elif neg == "noname":
    new_part = new_part.replace("if (!row.variants.contains(voiceName)) row.variants.add(voiceName)", "")
elif neg:
    sys.exit("unknown EV_NEG " + neg)
if neg and new_part == cut(new, "    @JvmStatic fun iso3Of(loc: Locale?)", "    // Only for a language whose Backup TTS is on"):
    sys.exit("EV_NEG=" + neg + " changed nothing")
# String.CASE_INSENSITIVE_ORDER as ANDROID's libcore writes it (read 2026-11-20 in
# libcore main, String.CaseInsensitiveComparator: char by char, upper case, then
# lower case of the upper case) -- the JDK this runs on compares supplementary
# characters by code point instead.
new_part = new_part.replace("String.CASE_INSENSITIVE_ORDER", "AndroidCaseInsensitiveOrder")
iso = open(iso_src, encoding="utf-8").read()
cache = iso[iso.index("private const val NO_CODE"):]
cache = cache.replace("it.isO3Language", "it.androidIso3Language()").replace("it.isO3Country", "it.androidIso3Country()")
scanvoice = re.search(r"    data class ScanVoice\(.*?\n.*?\)\n", new).group(0)
with open(work + "/Merge.kt", "w", encoding="utf-8") as f:
    f.write("import java.util.Locale\n" + scanvoice.replace("    data class", "data class") + "\n")
    f.write(cache + "\n")
    # THE OBJECT THE LIFTED CODE NAMES (2026-12-25, run 51662627143): EngineFinder calls IsoCodes.foldChinese(...) since that
    # member moved inside the object, and the cache above is a slice with no wrapper in it.
    m = re.search(r"(?m)^    fun foldChinese\(.*$", iso)
    if not m:
        sys.exit("scanmerge: IsoCodes.foldChinese is gone from the app - this harness must be told what replaced it")
    f.write("object IsoCodes {\n" + m.group(0) + "\n}\n")

    f.write(ANDROID_ORDER)
    f.write("object Old {\n" + old_part + "}\n")
    f.write("object New {\n" + new_part + "}\n")
PY
cat "$WORK/Merge.kt" "$HERE/Driver.kt" > "$WORK/Check.kt"
"$KOTLINC" -nowarn -jvm-target 17 -cp "$COLL" "$WORK/Check.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v -e '^warning' -e 'Picked up' || true
[ -f "$WORK/check.jar" ] || { echo "did not compile"; exit 1; }
# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

java -cp "$WORK/check.jar:$COLL" CheckKt "$N" 2>&1 | grep -v -e JAVA_TOOL -e 'Picked up'
