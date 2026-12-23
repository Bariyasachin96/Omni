# Lifts languageForDetectedRun from the old commit and detectedLangOf +
# languageForDetectedRun from the working tree, with the real IsoCodes.
import sys
old, new, iso, driver, out = sys.argv[1:6]
def block(text, start):
    i = text.index(start); j = text.index("{", i); d = 0
    while True:
        c = text[j]
        if c == "{": d += 1
        elif c == "}":
            d -= 1
            if d == 0: return text[i:j+1]
        j += 1
o = open(old).read(); n = open(new).read()
isotext = open(iso).read().replace("package com.sachinbaria.easyvoice\n", "")
# Locale.of IS JAVA 19+, AND THIS HARNESS RUNS ON THE JVM (2026-12-23, CI health). IsoCodes.kt is lifted whole
# here, so its Android 16 branch comes with it, and `Locale.of` does not exist before Java 19 - which is what
# stopped Check.kt compiling on the gate's own stated floor. Same fix, same wording, as allscripts/run.sh: the
# three-argument constructor is the same call, not a stand-in (Java 19's javadoc for Locale.of says it is
# equivalent to new Locale(language, country, variant)), so the branch under test is unchanged.
_a = "Locale.of(language, country, variant)"
assert _a in isotext; isotext = isotext.replace(_a, "Locale(language, country, variant)")
# localeOf asks the Android version; on this JVM it takes the Android 16 branch.
isotext = isotext.replace("android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.BAKLAVA", "true")
# IsoCodes knows the languages of the scripts in use today from the generated
# UnicodeTables (2026-10-16), which sits beside it.
import os
tables = open(os.path.join(os.path.dirname(iso), "UnicodeTables.kt")).read().replace("package com.sachinbaria.easyvoice\n", "")
with open(out, "w") as f:
    f.write(isotext + "\n" + tables + "\n")
    f.write("class OldX(val prefs: P, val modeInt: Int) {\n" + block(o, "private fun languageForDetectedRun(") + "\nfun lang(r: DetectedRun, a: String, b: String) = prefs.toIso3(languageForDetectedRun(r, a, b))\n}\n")
    # the working tree takes (lang, latin) and a RunLangMemo (owner, 2026-10-07)
    memo = n[n.index("private class RunLangMemo"):n.index("\n", n.index("private class RunLangMemo"))].replace("private class", "class")
    f.write(memo + "\n")
    # per-app voice (2026-11-10): the app in front's own languages; none here,
    # which is the switch-off path every comparison below is about
    # J-11 (2026-12-23): the working tree's languageForDetectedRun asks appRoutesLanguage, one
    # predicate the service now has instead of three copies. It is lifted with the functions
    # that call it, or the copy compiles against nothing - which is what the gate said:
    # "unresolved reference 'appRoutesLanguage'" at the generated file's line 424.
    f.write("class NewX(val prefs: P, val modeInt: Int) {\nval appRoutedLangs: Set<String> = emptySet()\n" + block(n, "private fun appRoutesLanguage(") + "\n" + block(n, "private fun detectedLangOf(") + "\n" + block(n, "private fun languageForDetectedRun(") +
            "\nfun lang(r: DetectedRun, a: String, b: String, m: RunLangMemo?) = detectedLangOf(r.lang, r.latin, a, b, m)\n}\n")
    f.write(open(driver).read())
