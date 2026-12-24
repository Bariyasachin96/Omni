# Lifts LangStore.migrateScan -- the one move of the saved scan out of the settings file -- into
# the harness, so the harness drives the app's own body against two real DataStore files.
import os, re, sys
src, out = sys.argv[1:3]
text = open(src, encoding="utf-8").read()
m = re.search(r"^[ \t]*@JvmStatic\n[ \t]*suspend fun migrateScan\(", text, re.M)
if not m: sys.exit("no migrateScan in " + src)
i = m.end()
j = text.index("{", m.start()); depth = 0
while True:
    c = text[j]
    if c == "{": depth += 1
    elif c == "}":
        depth -= 1
        if depth == 0: break
    j += 1
body = text[text.index("suspend fun migrateScan(", m.start()):j+1]
body = "\n".join(l[4:] if l.startswith("    ") else l for l in body.splitlines())
open(out, "w", encoding="utf-8").write(body)
