# Lifts findEngineForLocale from the old commit, and findEngineForLocale +
# VoiceEntry + voiceEntries from the working tree (plus the shared helpers
# parseVoiceNameAsLocale / localeIso3), into two classes that each own a
# voiceList, so the driver can feed both the same lists.
import os, re, sys
old, new, driver, out = sys.argv[1:5]
neg = os.environ.get("EV_NEG", "")
def block(text, start):
    i = text.index(start); j = text.index("{", i); d = 0
    while True:
        c = text[j]
        if c == "{": d += 1
        elif c == "}":
            d -= 1
            if d == 0: return text[i:j+1]
        j += 1
def line(text, start):
    i = text.index(start); return text[i:text.index("\n", i)]
o = open(old).read(); n = open(new).read()
helpers = block(n, "private fun parseVoiceNameAsLocale(") + "\n" + block(n, "private fun parseVoiceNameAsLocaleUncached(") + "\n" + \
    line(n, "private val parsedLocales") + "\n" + line(n, "private val NO_LOCALE") + "\n" + block(n, "private fun localeIso3(")
# 2026-10-06: the parser caches now, so the OLD class keeps the old commit's
# own parser and the driver compares the two answers.
helpersOld = block(o, "private fun parseVoiceNameAsLocale(") + "\n" + block(o, "private fun localeIso3(")
# 2026-11-20: the split list carries two lookups (ParsedVoices), and the
# ISO3 codes come from IsoCodes' Locale cache, lifted whole.
start = n.index("private class ParsedVoices(")
tail = "private fun voiceEntries(): List<VoiceEntry> = parsedVoiceList().entries"
parsed = n[start:n.index(tail) + len(tail)]
if neg == "lastwins":
    parsed2 = parsed.replace("byPkgLocale.putIfAbsent(", "byPkgLocale.put(").replace("byPkg.putIfAbsent(", "byPkg.put(")
    if parsed2 == parsed: sys.exit("EV_NEG=lastwins changed nothing")
    parsed = parsed2
elif neg:
    sys.exit("unknown EV_NEG " + neg)
iso = open(os.path.join(os.path.dirname(new), "IsoCodes.kt"), encoding="utf-8").read()
cache = iso[iso.index("private const val NO_CODE"):].replace("Locale", "java.util.Locale").replace("java.util.java.util", "java.util")
with open(out, "w") as f:
    # THE OBJECT THE LIFTED CODE NAMES (2026-12-25, run 51662627143). The cache above is sliced out of IsoCodes.kt, so the
    # `object IsoCodes` wrapper is not in this file; EngineFinder now calls IsoCodes.foldChinese(...) because that member
    # moved inside the object, and the generated file would not compile without it. Carried as the app writes it.
    f.write(cache + "\n")
    m = re.search(r"(?m)^    fun foldChinese\(.*$", iso)
    if not m:
        sys.exit("voicelist: IsoCodes.foldChinese is gone from the app - this harness must be told what replaced it")
    f.write("object IsoCodes {\n" + m.group(0) + "\n}\n")

    f.write("fun localeOf(l: String, c: String = \"\", v: String = \"\") = java.util.Locale(l, c, v)\n")
    f.write("class OldS(val voiceList: ArrayList<String>) {\n" + helpersOld + "\n" + block(o, "private fun findEngineForLocale(") + "\nfun find(l: java.util.Locale) = findEngineForLocale(l)\nfun parse(t: String?) = parseVoiceNameAsLocale(t)\n}\n")
    f.write("class NewS(var voiceList: ArrayList<String>) {\n" + helpers + "\n" + block(n, "private inner class VoiceEntry(").replace("private inner", "inner") + "\n" +
            parsed + "\n" +
            block(n, "private fun findEngineForLocale(") + "\nfun find(l: java.util.Locale) = findEngineForLocale(l)\nfun entries() = voiceEntries()\nfun parse(t: String?) = parseVoiceNameAsLocale(t)\n" +
            "fun firstOfPkgLocale(p: String, t: String) = parsedVoiceList().firstOfPkgLocale[Pair(p, t)]\nfun firstOfPkg(p: String) = parsedVoiceList().firstOfPkg[p]\n}\n")
    f.write(open(driver).read())
