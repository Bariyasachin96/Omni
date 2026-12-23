# Lifts retryOrFail and applyRead out of the old commit's EngineFinder.kt and the
# working tree's, into two World subclasses. Everything else in Stub.kt is
# scaffolding; the decision under test is the lifted text itself, so a fix cannot
# pass this harness by being copied into it.
import re, sys
old, new, stub, out = sys.argv[1:5]

def lift(text, name):
    m = re.search(r"fun " + name + r"\(", text)
    if not m: raise SystemExit("no fun " + name + " in the file")
    i = m.start()
    j = text.index("(", i); d = 0
    while True:
        if text[j] == "(": d += 1
        elif text[j] == ")":
            d -= 1
            if d == 0: break
        j += 1
    k = text.index("{", j); d = 0
    while True:
        c = text[k]
        if c == "{": d += 1
        elif c == "}":
            d -= 1
            if d == 0: break
        elif c == '"':
            k += 1
            while text[k] != '"':
                if text[k] == "\\": k += 1
                k += 1
        k += 1
    return text[i:k+1]

# clearUnavailable IS LIFTED TOO, AND MAY BE ABSENT (2026-12-23). applyRead now clears the engine it just read
# from the set of engines the platform will not connect to, and that call is the app's own code -- so the function
# it calls is lifted from the app rather than re-written here. The pinned old commit does not have it, and a lift
# that demanded it would fail the harness on the reference side instead of on the change.
def lift_optional(text, name):
    try:
        return lift(text, name)
    except SystemExit:
        return ""

def two(path):
    t = open(path).read()
    return lift(t, "retryOrFail") + "\n" + lift(t, "applyRead") + "\n" + lift_optional(t, "clearUnavailable")

template = open(stub).read()
parts = template.split("LIFTED")
if len(parts) != 3: raise SystemExit("Stub.kt needs exactly two LIFTED markers")
open(out, "w").write(parts[0] + two(old) + parts[1] + two(new) + parts[2])
