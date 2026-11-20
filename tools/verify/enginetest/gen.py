# Lifts the Test sentence's script check, old (a ref, with the sample table) and
# new (the tree, the system's script data), into one Kotlin file. android.icu is
# Android's copy of ICU4J; com.ibm.icu (ICU4J 79.1) stands in for it here.
import re, sys, os
old_vr, old_samples, new_vr, unicode_kt, iso_kt, driver, out = sys.argv[1:8]
def match(t, j):
    d = 0
    while True:
        c = t[j]
        if c == "{": d += 1
        elif c == "}":
            d -= 1
            if d == 0: return j
        elif c == '"':
            j += 1
            while t[j] != '"':
                if t[j] == "\\": j += 1
                j += 1
        j += 1
def block(t, head):
    i = t.index(head); j = t.index("{", i); return t[i:match(t, j) + 1]
def strip_pkg(t): return re.sub(r"^package .*\n", "", t, flags=re.M)
o = open(old_vr).read(); n = open(new_vr).read()
neg = os.environ.get("EV_NEG", "")
old_fits = block(o, "@JvmStatic fun fitsLanguage(").replace("@JvmStatic ", "")
old_dom = block(o, "private fun dominantScript(").replace("private fun", "fun")
new_fits = block(n, "@JvmStatic fun fitsLanguage(").replace("@JvmStatic ", "")
i = n.index("private fun expectedScripts(")
j = n.index("} catch (_: Throwable) { null }", i) + len("} catch (_: Throwable) { null }")
new_expected = n[i:j].replace("private fun", "fun").replace("android.icu.", "com.ibm.icu.")
if neg == "noscript":   # the system's script not asked: every sentence accepted
    new_expected = "fun expectedScripts(locale: Locale): Set<Int>? = null"
if neg == "nosubtag":   # the voice's own script (sr-Latn) not read: the language's alone
    assert "if (locale.script.isNotEmpty())" in new_expected
    new_expected = new_expected.replace("if (locale.script.isNotEmpty())", "if (false)")
new_dom = block(n, "private fun dominantScript(").replace("private fun", "fun")
iso = open(iso_kt).read()
iso_obj = block(iso, "object IsoCodes {")
with open(out, "w") as f:
    f.write("import java.util.Locale\n")
    f.write("fun localeOf(language: String, country: String = \"\", variant: String = \"\"): Locale = Locale(language, country, variant)\n")
    f.write("object EngineFinder {\n fun iso3Of(loc: Locale?): String = if (loc == null) \"zxx\" else try {\n"
            "  val code = loc.isO3Language\n  if (code == \"cmn\" || code == \"lzh\" || code == \"gan\" || code == \"hak\") \"zho\" else code\n"
            " } catch (_: Exception) { \"zxx\" }\n}\n")
    f.write(iso_obj + "\n")
    f.write(strip_pkg(open(unicode_kt).read()) + "\n")
    f.write(strip_pkg(open(old_samples).read()) + "\n")
    f.write("object OldCheck {\n" + old_fits + "\n" + old_dom + "\n}\n")
    f.write("object NewCheck {\n" + new_fits + "\n" + new_expected + "\n" + new_dom + "\n}\n")
    f.write(open(driver).read())
