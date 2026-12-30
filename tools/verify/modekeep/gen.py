# Lifts the REAL LangStore.loadMode out of LangStore.kt into Check.kt, with the
# statics it reads and writes stubbed by Driver.kt (J-51, 2026-12-23).
#
#   EV_NEG=old   puts the old condition back -- "the field is empty, so fall back
#                to mode 0", with no question about whether the query was ever
#                answered -- and the harness must then FAIL on the case that
#                exists for it (a query the package manager refused).
import re, os, sys

src, driver, out = sys.argv[1:4]
neg = os.environ.get("EV_NEG", "")

text = open(src, encoding="utf-8").read()
def lift(name):
    m = re.search(r"^[ \t]*(?:@JvmStatic[ \t]*\n?[ \t]*)?(?:private )?fun " + name + r"\(", text, re.M)
    if not m:
        sys.exit("no " + name + " in " + src)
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

# THREE FUNCTIONS, ONE SUBJECT (2026-12-30): loadMode is what the file keeps, readingMode and setReadingMode are
# what the screens and the file exchange. None mode was deleted from all three on the same commit, so all three
# are lifted and all three are walked.
body = lift("loadMode") + "\n\n" + lift("readingMode") + "\n\n" + lift("setReadingMode")
# THE MIGRATION'S WRITE IS LIFTED TOO (2026-12-30). loadMode now calls writeModeOnce for a stored 1 or 5, and a
# lift that names a function nothing provides is an unresolved reference - which is how this harness went red on
# 41d645b2. Lifted, not stubbed: the write is part of what the migration does, and the driver records it.
body = body + "\n\n" + lift("writeModeOnce")

# EV_NEG=old PUTS NONE MODE BACK (2026-12-30). It is no longer a one-operator edit, because the whole block it
# lived in was deleted: the plant re-inserts the fallback exactly as it stood, attach and all, and the harness must
# then go red on the clauses that say a stored 0 reads as google and that nothing asks the engine finder at all.
OLD_BLOCK = ("var index = (settings[intPreferencesKey(\"auto_mode\")] ?: 3)\n"
             "        if (index == 3) {\n"
             "            EngineFinder.attach(ctx)\n"
             "            if (EngineFinder.builtInEngineKnown() && EngineFinder.builtInEngine.isEmpty()) index = 0\n"
             "        }")
NEW_LINE = "val index = (settings[intPreferencesKey(\"auto_mode\")] ?: 3)"
if neg == "old":
    if NEW_LINE not in body:
        sys.exit("EV_NEG=old: the lifted loadMode does not read auto_mode the way it did on 2026-12-30 -- the lift is stale")
    body = body.replace(NEW_LINE, OLD_BLOCK, 1)
elif neg == "none":
    # THE SCREEN SIDE OF THE SAME DELETION: readingMode answered 0 with "none" until 2026-12-30. Putting that arm
    # back must fail the stored-0 case, or the harness is not reading the name at all.
    if 'else -> "google"' not in body:
        sys.exit("EV_NEG=none: readingMode does not answer unknown values with google -- the lift is stale")
    body = body.replace('else -> "google"', '0 -> "none"; else -> "google"', 1)
elif neg == "attach":
    body = body.replace(NEW_LINE, NEW_LINE + "\n        EngineFinder.attach(ctx)", 1)
elif neg:
    sys.exit("unknown EV_NEG " + neg)

open(out, "w", encoding="utf-8").write(
    "// lifted verbatim from LangStore.kt; nothing above the driver is hand-written\n"
    + body + "\n\n" + open(driver, encoding="utf-8").read())
