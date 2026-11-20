# Lifts the Voice setup row sort and the Languages search filter out of the
# old commit and the working tree, and wraps each in a function with the same
# locals, so the driver can feed both the same inputs.
import re, sys
old_vr, new_vr, old_la, new_la, driver, out, name_search = sys.argv[1:8]
def block(text, start, end_marker):
    i = text.index(start)
    j = text.index(end_marker, i)
    return text[i:j]
def balanced(text, start):
    i = text.index(start); j = text.index("{", i); d = 0
    while True:
        if text[j] == "{": d += 1
        elif text[j] == "}":
            d -= 1
            if d == 0: return text[i:j+1]
        j += 1
# The ref's sort broke ties with AutoTTS's abbreviation of the engine name; the
# tree's with java.text.Collator on the whole name (2026-11-20).
abbr = balanced(open(old_vr).read(), "fun abbreviateEngineName(")
o = open(old_vr).read(); n = open(new_vr).read()
# The sort ended at load()'s "val stored = try" until 2026-11-10; since then it
# is its own function, sortedRows (shared with the per-app voice screen), and
# ends at its `return sorted`.
def sort_block(text):
    i = text.index("fun tieBreakLabel(")
    for end in ("val stored = try", "        return sorted\n"):
        j = text.find(end, i)
        if j >= 0: return text[i:j]
    sys.exit("the voice row sort's end was not found")
old_sort = sort_block(o)
new_sort = sort_block(n)
lo = open(old_la).read(); ln = open(new_la).read()
old_filter = block(lo, "val visibleIdx = labels.indices.filter", "ResponsiveContent {")
# Since 2026-11-20 the tree searches through NameSearch (the phone language's
# Collator, letter by letter): the class and rememberNameMatch are lifted from
# NameSearch.kt, run on ICU4J; off a composition the stand-in for LocalLocale is
# the JVM default locale.
new_filter = block(ln, "val nameMatch = rememberNameMatch(labels, query)", "ResponsiveContent {")
ns = open(name_search).read()
ns_cls = ns[ns.index("class NameSearch("):ns.index("\n}\n", ns.index("class NameSearch(")) + 3]
ns_fun = ns[ns.index("fun rememberNameMatch("):]
ns_fun = ns_fun[:ns_fun.index("\n}\n") + 3].replace("LocalLocale.current.platformLocale", "Locale.getDefault()")
lifted_search = (ns_cls + "\n" + ns_fun).replace("android.icu.", "com.ibm.icu.")
with open(out, "w") as f:
    f.write("import java.util.Locale\nimport com.ibm.icu.text.CollationElementIterator\nimport com.ibm.icu.text.Collator\nimport com.ibm.icu.text.RuleBasedCollator\n" + abbr + "\n" + lifted_search + "\n")
    f.write("fun <T> remember(k: Any?, calc: () -> T): T = calc()\n")
    f.write("fun <T> remember(k1: Any?, k2: Any?, calc: () -> T): T = calc()\n")
    f.write("fun <T> remember(k1: Any?, k2: Any?, k3: Any?, calc: () -> T): T = calc()\n")
    for tag, srt, flt in (("Old", old_sort, old_filter), ("New", new_sort, new_filter)):
        f.write("fun sort%s(rows: List<ScanVoice?>, selectedIso: String, voiceOrder: (String) -> Int): List<ScanVoice?> {\n%s\nreturn sorted\n}\n" % (tag, srt))
        f.write("fun filter%s(labels: List<String>, query: String, showSelectedOnly: Boolean, checked: List<Boolean>): List<Int> {\n%s\nreturn visibleIdx\n}\n" % (tag, flt))
    f.write(open(driver).read())
