# Lifts the language list's builders and the screens' views, old (a ref: every
# screen rebuilt its own list) and new (the tree: one kept list, rebuilt only when
# its inputs change, filtered for each screen), into one Kotlin file.
import re, sys, os
old_ls, new_ls, old_vr, new_vr, driver, out = sys.argv[1:7]
NEG = os.environ.get("EV_NEG", "")
def match(t, j, o="{", c="}"):
    d = 0
    while True:
        ch = t[j]
        if ch == o: d += 1
        elif ch == c:
            d -= 1
            if d == 0: return j
        elif ch == '"':
            j += 1
            while t[j] != '"':
                if t[j] == "\\": j += 1
                j += 1
        j += 1
def block(t, head):
    i = t.index(head); j = t.index("{", i); return t[i:match(t, j) + 1]
def line(t, head):
    i = t.index(head); return t[i:t.index("\n", i)]
def clean(s, store):
    s = s.replace("@JvmStatic\n", "").replace("@JvmStatic ", "").replace("private fun ", "fun ").replace("private val ", "val ")
    return s.replace("LangStore.", store + ".")
o = open(old_ls).read(); n = open(new_ls).read(); ov = open(old_vr).read(); nv = open(new_vr).read()
# The names, for BOTH sides: the tree's (android.icu LocaleDisplayNames since
# 2026-11-20, ICU4J here). What is compared is the list's keeping, not how a
# language is named -- that is tools/verify/langnames.
def naming(t):
    k = t.index("    class LanguageNames("); cls = t[k:t.index("\n", k)]
    k = t.index("    @Volatile private var namesTable"); tab = t[k:t.index("\n", t.index("\n", k) + 1)]
    return "\n".join([block(t, "private val twoLetterOf"), block(t, "fun languageListName("), cls, tab.replace("private var", "var"),
                      block(t, "private fun namesTable()"), block(t, "fun languageName("), block(t, "fun countryName("),
                      block(t, "fun languageNames("), block(t, "fun <T> sortedByName(")]).replace("android.icu.", "com.ibm.icu.")
COMMON = ["fun rebuildFromScan(", "fun requiredLangs(", "fun languageLabelsFor(", "fun languageCodesFor("]
ens = block(n, "fun ensureList(")
if NEG == "norequired": ens = ens.replace("built != inputs", "built.copy(required = inputs.required) != inputs")
if NEG == "nolocale":   ens = ens.replace("built != inputs", "built.copy(displayLocale = inputs.displayLocale, defaultLocale = inputs.defaultLocale) != inputs")
if NEG == "noscan":     ens = ens.replace("built.voices !== inputs.voices || built != inputs", "built.copy(voices = inputs.voices) != inputs")
if NEG == "noflush":    ens = ens.replace("            persistLanguages(ctx)\n", "", 1)
# THE PUSH IS A CHANGE SIGNAL NOW (2026-12-29). 0059 removed the pushLanguageSets() call from ensureList, so this
# negative's replace matched nothing and gen.py exited "negative nopush did not apply" - a control that cannot fail,
# which is worse than a red. It removes whichever call tells the service the list changed.
if NEG == "nopush":     ens = ens.replace('        EasyVoiceTtsService.languageStateChanged("the list was rebuilt")\n', "")
if NEG in ("norequired", "nolocale", "noscan", "noflush", "nopush") and ens == block(n, "fun ensureList("):
    sys.exit("negative " + NEG + " did not apply")
k = n.index("    private data class ListInputs("); inputs_cls = n[k:match(n, n.index("(", k), "(", ")") + 1]
view = block(n, "fun voiceView(")
if NEG == "noview":     # the selected-only view shows every language
    assert "2, 4, 5 -> !entry.disabled" in view
    view = view.replace("2, 4, 5 -> !entry.disabled", "2, 4, 5 -> true")
new_vr_eng = line(nv, "fun voiceLanguageEngines(") + "\n" + nv[nv.index("\n", nv.index("fun voiceLanguageEngines(")) + 1:].split("\n", 1)[0]
with open(out, "w") as f:
    f.write('@file:Suppress("UNUSED_PARAMETER", "UNUSED_VARIABLE", "NAME_SHADOWING", "unused")\nimport java.util.Locale\n')
    # THE KEY THE LIFTED rebuildFromScan NAMES (2026-12-26). It writes the never-configured mark through
    # booleanPreferencesKey(SEEDED_KEY), and SEEDED_KEY is a private const of LangStore's - not a function, so the
    # lift list never carried it and the generated file said "unresolved reference 'SEEDED_KEY'". Read from the app
    # file rather than written here, so the harness cannot drift from the value the app actually uses.
    _seed = re.search(r'private const val SEEDED_KEY = ("[^"]*")', open(new_ls, encoding="utf-8").read())
    assert _seed, "LangStore no longer declares SEEDED_KEY - this harness must be told what replaced it"
    f.write("const val SEEDED_KEY = " + _seed.group(1) + "\n")
    k = n.index("class LangEntry("); f.write(n[k:n.index("\n}\n", k) + 3].replace("LangStore.listVersion", "Ver.v")
        # THE ENTRY'S SETTERS NAME THE STORE (2026-12-31): same rewrite as langstore and rebuild, onto Ver.v.
        .replace("LangStore.bumpListVersion()", "Ver.v.incrementAndGet()") + "\n")
    f.write("object Ver { val v = java.util.concurrent.atomic.AtomicLong() }\n")
    # THE LOGGER THE LIFTED CODE NAMES (2026-12-26). rebuildFromScan now says what it decided, in one line, through
    # EasyVoiceLogger.info. That is a log, not behaviour: this harness measures the list, so the shim swallows the
    # line. It exists because the lifted file names the object, and it carries the same members the app uses.
    f.write("object EasyVoiceLogger {\n const val TAG = \"EasyVoice\"\n"
            " fun info(tag: String, message: String) {}\n fun warn(tag: String, message: String) {}\n"
            " fun error(tag: String, message: String) {}\n fun debug(tag: String, message: () -> String) {}\n}\n")
    for tag, t, extra in (("OldLS", o, [block(o, "fun dualLangList("), block(o, "fun dualLanguageLabels("), block(o, "fun availableLanguagesFor(")]),
                          ("NewLS", n, [inputs_cls.replace("private data class", "data class"), "    @Volatile var listBuiltFrom: ListInputs? = null",
                                        ens, view, line(n, "fun voiceEntryAt(")])):
        body = "\n".join([naming(n)] + [block(t, h) for h in COMMON] + extra)
        f.write("object " + tag + " {\n val languages = java.util.ArrayList<LangEntry>()\n var rebuilds = 0\n"
                " val store = HashMap<String, Any>()\n val listVersion = java.util.concurrent.atomic.AtomicLong()\n fun prefs(c: Context) = Prefs(store)\n"
                " fun write(c: Context, block: (Editor) -> Unit) { block(Editor(store)) }\n"
                " fun writeLater(c: Context, block: (Editor) -> Unit) { block(Editor(store)) }\n"
                + (" fun persistLanguages(c: Context, later: Boolean = false) { }\n" if tag == "OldLS" else
                   " fun persistLanguages(c: Context, later: Boolean = false) { Harness.flush(this.languages, store) }\n")
                + " fun replaceAll(fresh: List<LangEntry>) { " + ("" if tag == "OldLS" else "listBuiltFrom = null; ") + "rebuilds++; languages.clear(); languages.addAll(fresh) }\n"
                + clean(body, tag) + "\n}\n")
    f.write("object OldScreens {\n" + clean(block(ov, "fun voiceLanguageLabels("), "OldLS") + "\n" + clean(block(ov, "fun voiceLanguageEngines("), "OldLS") + "\n}\n")
    f.write("object NewScreens {\n" + clean(block(nv, "fun voiceLanguageLabels("), "NewLS") + "\n" + clean(new_vr_eng, "NewLS") + "\n}\n")
    f.write(open(driver).read())

_t = open(out, encoding="utf-8").read()
_t = _t.replace("bumpListVersion()", "Ver.v.incrementAndGet()")
open(out, "w", encoding="utf-8").write(_t)
