# Lifts LangStore's write queue (write, writeLater) into a file that runs them
# against the real DataStore.
import sys, os
ls, driver, out = sys.argv[1:4]
t = open(ls).read()
def match(s, j):
    d = 0
    while True:
        c = s[j]
        if c == "{": d += 1
        elif c == "}":
            d -= 1
            if d == 0: return j
        j += 1
def block(head):
    i = t.index(head); j = t.index("{", i); return t[i:match(t, j) + 1]
k = t.index("    private val writes = CoroutineScope(")
# THE WHOLE EXPRESSION, NOT A FIXED NUMBER OF LINES (2026-12-24). This lifted two lines, and the logging removal
# made the scope four lines with comments inside it, so the lift stopped mid-expression: the generated file then
# read the next `fun write(` as an anonymous function and failed to compile. Balance the parentheses instead - the
# app may format this expression however it likes.
_depth = 0
_i = k
while True:
    _c = t[_i]
    if _c == '(':
        _depth += 1
    elif _c == ')':
        _depth -= 1
        if _depth == 0:
            break
    _i += 1
scope = t[k:_i + 1]
if os.environ.get("EV_NEG") == "parallel":   # writes no longer one at a time
    assert "Dispatchers.IO.limitedParallelism(1)" in scope
    scope = scope.replace("Dispatchers.IO.limitedParallelism(1)", "Dispatchers.IO")
body = scope + "\n" + block("fun write(ctx: Context") + "\n" + block("fun writeLater(ctx: Context")
body = body.replace("@JvmStatic\n", "")
with open(out, "w") as f:
    f.write(open(driver).read().replace("//@@LIFTED@@", body))
