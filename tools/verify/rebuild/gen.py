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
def cls(text):
    i = text.index("class LangEntry("); j = text.index("\n}\n", i); return text[i:j+2]
shared = re.search(r"private val COMBINING_MARKS = .*\n", n).group(0) + re.search(r"private fun sortKey\(text: String\): String =\n.*\n", n).group(0)
i = n.index("fun <T> sortedByName("); shared += n[i:n.index("\n    }\n", i)+6]
with open(out, "w") as f:
    f.write(cls(n).replace("LangStore.listVersion", "Ver.v") + "\nobject Ver { val v = java.util.concurrent.atomic.AtomicLong() }\n")
    f.write("object Shared {\n" + shared + "\n}\n")
    f.write("object Naming {\n" + block(n, "private val twoLetterOf") + "\n" + block(n, "fun languageListName(") + "\n}\n")
    for tag, text in (("OldR", o), ("NewR", n)):
        body = block(text, "fun rebuildFromScan(").replace("sortedByName(", "Shared.sortedByName(")
        if tag == "NewR": body = body.replace("languageListName(", "Naming.languageListName(")
        f.write("object %s {\n var persisted = 0\n val writes = HashMap<String, Any>()\n"
                " fun persistDisabled(c: Context) { persisted++ }\n"
                " fun write(c: Context, block: (Editor) -> Unit) { block(Editor(writes)) }\n"
                " fun prefs(c: Context) = c.prefs\n%s\n}\n" % (tag, body))
    f.write(open(driver).read())
