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
    assert "if (table.first != phone) {" in n
    n = n.replace("if (table.first != phone) {", "if (table.first.isEmpty()) {", 1)
def cls(text):
    i = text.index("class LangEntry("); j = text.index("\n}\n", i); return text[i:j+2]
# The working tree's sortedByName (the Collator's own keys since 2026-11-19), for
# both: the two rebuilds are compared, not the sort.
i = n.index("fun <T> sortedByName("); shared = n[i:n.index("\n    }\n", i)+6]
with open(out, "w") as f:
    f.write(cls(n).replace("LangStore.listVersion", "Ver.v") + "\nobject Ver { val v = java.util.concurrent.atomic.AtomicLong() }\n")
    f.write("object Shared {\n" + shared + "\n}\n")
    # the names kept per phone language (2026-11-19): its class, its table, itself
    k = n.index("    class LanguageNames("); names_cls = n[k:n.index("\n", k)]
    k = n.index("    @Volatile private var namesTable"); names_tab = n[k:n.index("\n", n.index("\n", k) + 1)]
    f.write("object Naming {\n" + block(n, "private val twoLetterOf") + "\n" + block(n, "fun languageListName(") + "\n" +
            names_cls + "\n" + names_tab + "\n" + block(n, "fun languageNames(") + "\n}\n")
    for tag, text in (("OldR", o), ("NewR", n)):
        body = block(text, "fun rebuildFromScan(").replace("sortedByName(", "Shared.sortedByName(")
        if tag == "NewR": body = body.replace("languageListName(", "Naming.languageListName(").replace("languageNames(", "Naming.languageNames(")
        f.write("object %s {\n var persisted = 0\n val writes = HashMap<String, Any>()\n"
                " fun persistDisabled(c: Context) { persisted++ }\n"
                " fun write(c: Context, block: (Editor) -> Unit) { block(Editor(writes)) }\n"
                " fun prefs(c: Context) = c.prefs\n%s\n}\n" % (tag, body))
    f.write(open(driver).read())
