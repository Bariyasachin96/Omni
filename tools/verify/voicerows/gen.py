# Lifts the voice-row lookups Voice setup uses, old (a ref) and new (the tree),
# into one Kotlin file with a hand-written driver.
import re, sys, os
old_vr, new_vr, new_ef, driver, out = sys.argv[1:6]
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
def fun(t, head):
    i = t.index(head); j = t.index("{", i); return t[i:match(t, j) + 1]
o = open(old_vr).read(); n = open(new_vr).read(); e = open(new_ef).read()
neg = os.environ.get("EV_NEG", "")
rows = fun(e, "@JvmStatic fun rowsFor(")
holder = e[e.index("    @Volatile private var rowsByIso3"):e.index("\n", e.index("    @Volatile private var rowsByIso3"))]
if neg == "noinvalidate":   # the index kept across a new scan
    assert "held.first === voices" in rows
    rows = rows.replace("held.first === voices", "true")
new_country = fun(n, "private fun countryIso2(")
codes_i = n.index("    private val countryCodes:")
codes = n[codes_i:match(n, n.index("{", n.index("by lazy", codes_i))) + 1]
if neg == "nocase":         # a lower-case code no longer found
    assert "country.uppercase(Locale.ROOT)" in new_country
    new_country = new_country.replace("country.uppercase(Locale.ROOT)", "country")
old_country = fun(o, "private fun countryIso2(")
with open(out, "w") as f:
    f.write("import java.util.Locale\n")
    f.write("fun localeOf(language: String, country: String = \"\", variant: String = \"\"): Locale = Locale(language, country, variant)\n")
    f.write("class ScanVoice(val pkg: String, val locale: Locale)\n")
    f.write("object EngineFinder {\n var lastScanVoices: List<ScanVoice> = emptyList()\n"
            " fun iso3Of(loc: Locale?): String = if (loc == null) \"zxx\" else try {\n"
            "  val code = loc.isO3Language\n  if (code == \"cmn\" || code == \"lzh\" || code == \"gan\" || code == \"hak\") \"zho\" else code\n"
            " } catch (_: Exception) { \"zxx\" }\n" + holder + "\n " + rows.replace("@JvmStatic ", "") + "\n}\n")
    f.write("object OldRows {\n fun rowsFor(iso3: String) = EngineFinder.lastScanVoices.filter { EngineFinder.iso3Of(it.locale) == iso3 }\n"
            " " + old_country.replace("private fun", "fun") + "\n}\n")
    f.write("object NewRows {\n " + new_country.replace("private fun", "fun") + "\n " + codes + "\n}\n")
    f.write(open(driver).read())
