# Lifts the REAL engine pool and the functions that read it out of
# EasyVoiceTtsService.kt into a fake service the driver drives with real threads.
# The pool's DECLARATION is lifted too, so the harness measures the type the app
# actually uses (that is the subject: ArrayList vs CopyOnWriteArrayList), and a
# negative can put the old one back.
#   EV_NEG=arraylist  the declaration back to ArrayList (must FAIL)
import os, re, sys
svc, driver, out = sys.argv[1:4]
text = open(svc, encoding="utf-8").read()

def block(start):
    j = text.index("{", start); depth = 0
    while True:
        c = text[j]
        if c == "{": depth += 1
        elif c == "}":
            depth -= 1
            if depth == 0: return text[start:j+1]
        elif c == '"':
            j += 1
            while text[j] != '"':
                if text[j] == "\\": j += 1
                j += 1
        j += 1

def fun(name):
    m = re.search(r"^[ \t]*(?:private )?fun " + name + r"\(", text, re.M)
    if not m: sys.exit("no fun " + name)
    i = m.start(); head = text[i:text.index("\n", i)]
    return head if (head.rstrip().endswith("}") or "{" not in head) else block(i)

# THE DECLARATION IS THE SUBJECT, so it is lifted verbatim and its absence is a
# failure, not an empty string that compiles.
m = re.search(r"^[ \t]*private val enginePool = (.+)$", text, re.M)
if not m: sys.exit("no enginePool declaration")
decl_rhs = m.group(1).strip()
decl = "    val enginePool: MutableList<EngineWrapper> = " + decl_rhs

body = "\n".join(fun(n) for n in
                 ["engineSettled", "engineIsStarting", "awaitEngineStarting",
                  "awaitEngineSettled", "appEngineUsable", "normPkg"])
body = body.replace("private fun", "fun").replace("android.os.Looper", "Looper").replace("android.os.SystemClock", "SystemClock")
# The companion's StateFlow tick (Voice setup's Test waits on it) is counted here:
# the driver has no coroutines on its classpath.
body = body.replace("engineEventsFlow.update { it + 1 }", "engineEventsTicks++")

neg = os.environ.get("EV_NEG", "")
if neg == "arraylist":
    if "CopyOnWriteArrayList" not in decl:
        sys.exit("negative arraylist: the declaration is not a CopyOnWriteArrayList any more")
    decl = decl.replace(decl_rhs, "java.util.ArrayList<EngineWrapper>()")
elif neg:
    sys.exit("unknown negative " + neg)

lifted = decl + "\n" + body
src = open(driver, encoding="utf-8").read()
if "//LIFTED//" not in src: sys.exit("driver has no //LIFTED// marker")
open(out, "w", encoding="utf-8").write(src.replace("//LIFTED//", lifted))
