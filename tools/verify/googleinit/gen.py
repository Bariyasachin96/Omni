# Lifts the REAL initialisation functions out of the tree (J-08/A2/A3, 2026-12-23):
# EngineFinder.attach, refreshBuiltInEngine and pickBuiltIn, and LangStore.loadMode.
# Everything they ask of the package manager is the Driver's, so the harness can
# choose each of the three answers a phone can give.
#
#   EV_NEG=vendorfb     the old selection tail: a phone with no Google engine gets
#                       the maker's engine. The "answered: none" cases must fail.
#   EV_NEG=noask        attach() stops asking again while the query is unanswered.
#                       The "unanswerable, second start" case must fail.
import os, re, sys

root, driver, out = sys.argv[1:4]
neg = os.environ.get("EV_NEG", "")

def lift(path, name):
    text = open(path, encoding="utf-8").read()
    m = re.search(r"^[ \t]*(?:@JvmStatic[ \t]*\n?[ \t]*)?(?:private )?fun " + name + r"\(", text, re.M)
    if not m:
        sys.exit("no %s in %s" % (name, path))
    i = text.index("fun " + name + "(", m.start())
    j = text.index("{", i)
    depth = 0
    while True:
        c = text[j]
        if c == "{":
            depth += 1
        elif c == "}":
            depth -= 1
            if depth == 0:
                break
        elif c == '"':
            j += 1
            while text[j] != '"':
                if text[j] == "\\":
                    j += 1
                j += 1
        j += 1
    return text[i:j + 1]

ef = os.path.join(root, "app/src/main/java/com/sachinbaria/easyvoice/EngineFinder.kt")
ls = os.path.join(root, "app/src/main/java/com/sachinbaria/easyvoice/LangStore.kt")
body = "\n".join(lift(ef, n) for n in ("attach", "refreshBuiltInEngine", "pickBuiltIn"))
mode = lift(ls, "loadMode")
# NONE MODE IS DELETED (2026-12-30): `readingMode` is lifted beside `loadMode` so this harness can assert what a stored
# value READS AS, not only what loadMode leaves in modeInt. Both are members of the same object in the app.
try:
    mode = mode + "\n" + lift(ls, "readingMode")
except SystemExit:
    sys.exit("googleinit: readingMode could not be lifted - the else arm this harness asserts has moved")

if neg == "vendorfb":
    old = ".firstOrNull { it.pkg.startsWith(GOOGLE_NAMESPACE) }?.pkg ?: \"\""
    if old not in body:
        sys.exit("EV_NEG=vendorfb: the selection does not end the way this negative expects -- the lift is stale")
    body = body.replace(old, ".let { r -> (r.firstOrNull { it.pkg.startsWith(GOOGLE_NAMESPACE) } ?: r.firstOrNull { it.system })?.pkg ?: \"\" }")
elif neg == "noask":
    old = "if (!builtInKnown) refreshBuiltInEngine()"
    if old not in body:
        sys.exit("EV_NEG=noask: attach no longer asks the way this negative expects -- the lift is stale")
    body = body.replace(old, "if (false) refreshBuiltInEngine()")
elif neg:
    sys.exit("unknown EV_NEG " + neg)

# The lifted functions are members of EngineFinder in the real code, and loadMode
# calls them through it, so they are emitted as members of objects of those names -
# with the fields they own declared here, in the shape the real objects have.
wrapped = ("object EngineFinder {\n"
           "    var builtInEngine: String = \"\"\n"
           "    var builtInKnown: Boolean = false\n"
           "    var appContext: Context? = null\n"
           "    fun builtInEngineKnown(): Boolean = builtInKnown\n"
           + body + "\n}\n"
           # THE MIGRATION'S WRITE IS RECORDED, NOT PERFORMED (2026-12-30): loadMode calls writeModeOnce for a stored 1
           # or 5, and this harness has no DataStore, so the stub keeps the value it was asked to write. That is the
           # whole question the harness can answer about the migration - which modes are migrated, and that a migrated
           # mode is not written again.
           + "object LangStore {\n    " + mode + "\n    var writtenMode: Int? = null\n"
           + "    fun writeModeOnce(ctx: Context, mode: Int) { writtenMode = mode }\n}\n")

open(out, "w", encoding="utf-8").write(
    "// lifted verbatim from the tree; nothing above the driver is hand-written\n" + wrapped + "\n"
    + open(driver, encoding="utf-8").read())
