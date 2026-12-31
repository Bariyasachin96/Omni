# Lifts LangStore.rebuildFromScan from the old commit and the working tree,
# with the shared pieces (LangEntry, sortedByName) and the new naming helper
# (twoLetterOf, languageListName) from the working tree.
import re, sys
old, new, driver, out = sys.argv[1:5]
def match(text, j):
    d = 0
    while True:
        c = text[j]
        if c == "{": d += 1
        elif c == "}":
            d -= 1
            if d == 0: return j
        elif c == '"':
            j += 1
            while text[j] != '"':
                if text[j] == "\\": j += 1
                j += 1
        j += 1
def block(text, start):
    i = text.index(start)
    # rebuildFromScan's signature spans two lines; its body brace follows the
    # return type. Elsewhere the body brace follows the parameter list.
    if "rebuildFromScan" in start: j = text.index("{", text.index("ArrayList<LangEntry>", i))
    elif "by lazy" in text[i:text.index("\n", i)]: j = text.index("{", text.index("by lazy", i))
    else: j = text.index("{", text.index(")", i))
    return text[i:match(text, j)+1]
o = open(old).read(); n = open(new).read()
import os
if os.environ.get("EV_NEG") == "nolocale":   # the name table kept across a change of the phone's language
    assert "if (table == null || table.first != phone) {" in n
    n = n.replace("if (table == null || table.first != phone) {", "if (table == null) {", 1)
def cls(text):
    i = text.index("class LangEntry("); j = text.index("\n}\n", i); return text[i:j+2]
# The working tree's sortedByName (the Collator's own keys since 2026-11-19), for
# both: the two rebuilds are compared, not the sort.
i = n.index("fun <T> sortedByName("); shared = n[i:n.index("\n    }\n", i)+6]
with open(out, "w") as f:
    f.write(cls(n).replace("LangStore.listVersion", "Ver.v")
            # THE ENTRY'S SETTERS NAME THE STORE (2026-12-31): the same rewrite langstore needed, onto this
            # harness's own listVersion (Ver.v), because no harness reads the flow bump itself.
            .replace("LangStore.bumpListVersion()", "Ver.v.incrementAndGet()") + "\nobject Ver { val v = java.util.concurrent.atomic.AtomicLong() }\n")
    f.write("object Shared {\n" + shared + "\n}\n")
    # THE KEY THE LIFTED rebuildFromScan NAMES (2026-12-26): it writes the never-configured mark through
    # booleanPreferencesKey(SEEDED_KEY), a private const of LangStore's that no lift list carries. Read from the
    # app file rather than written here, so the harness cannot drift from the value the app uses.
    _seed = re.search(r'private const val SEEDED_KEY = ("[^"]*")', n)
    assert _seed, "LangStore no longer declares SEEDED_KEY - this harness must be told what replaced it"
    f.write("const val SEEDED_KEY = " + _seed.group(1) + "\n")
    # the names kept per phone language (2026-11-19): its class, its table, itself
    k = n.index("    class LanguageNames("); names_cls = n[k:n.index("\n", k)]
    k = n.index("    @Volatile private var namesTable"); names_tab = n[k:n.index("\n", n.index("\n", k) + 1)]
    # the names themselves: android.icu's LocaleDisplayNames (2026-11-20), here ICU4J's
    naming = "\n".join([block(n, "private val twoLetterOf"), block(n, "fun languageListName("), names_cls, names_tab,
                         block(n, "private fun namesTable()"), block(n, "fun languageName("), block(n, "fun countryName("),
                         block(n, "fun languageNames(")])
    # This compares the rebuilds, not how a language is named (that is
    # tools/verify/langnames, on ICU4J): the name itself comes from the JDK's
    # getDisplayLanguage() on both sides, as the ref's did, so it agrees with this
    # harness's ISO3 codes (the JDK's, which differ from Android's ICU for the
    # deprecated "jw", "sh": ICU names jw "Javanese" while the JDK's ISO3 of it
    # throws, which would put a Javanese voice in the "zxx" row).
    naming = naming.replace("namesTable().third.languageDisplayName(language)", "java.util.Locale(language).getDisplayLanguage()")
    assert "java.util.Locale(language).getDisplayLanguage()" in naming
    f.write("object Naming {\n" + naming.replace("android.icu.", "com.ibm.icu.") + "\n}\n")
    for tag, text in (("OldR", o), ("NewR", n)):
        body = block(text, "fun rebuildFromScan(").replace("sortedByName(", "Shared.sortedByName(")
        if tag == "NewR": body = body.replace("languageListName(", "Naming.languageListName(").replace("languageNames(", "Naming.languageNames(")
        f.write("object %s {\n var persisted = 0\n val writes = HashMap<String, Any>()\n"
                " fun persistDisabled(c: Context) { persisted++ }\n"
                " fun write(c: Context, block: (Editor) -> Unit) { block(Editor(writes)) }\n"
                " fun prefs(c: Context) = c.prefs\n val listVersion = java.util.concurrent.atomic.AtomicLong()\n"
                " val languages = java.util.ArrayList<LangEntry>()\n%s\n}\n" % (tag, body))
    # THE LOGGER THE LIFTED CODE NAMES (2026-12-26): rebuildFromScan now logs the decision it made. A log is not
    # behaviour, so the shim swallows it; it exists because the lifted file names the object.
    f.write("object EasyVoiceLogger {\n const val TAG = \"EasyVoice\"\n"
            " fun info(tag: String, message: String) {}\n fun warn(tag: String, message: String) {}\n"
            " fun error(tag: String, message: String) {}\n fun debug(tag: String, message: () -> String) {}\n}\n")
    f.write(open(driver).read())

_t = open(out, encoding="utf-8").read()
_t = _t.replace("bumpListVersion()", "Ver.v.incrementAndGet()")
open(out, "w", encoding="utf-8").write(_t)
