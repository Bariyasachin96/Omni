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


# THE WEDGED ENGINE'S TWO HALVES ARE LIFTED TOO (2026-12-29): takeOver() is the latch the scan takes exactly once,
# and the Runnable the app arms with postDelayed is what happens when an engine never answers. Both are the app's
# own text, so a replacement (withTimeoutOrNull) is judged against what the app does today rather than against a
# copy of it written here. Either may be absent in the pinned ref, which is why both go through lift_optional.
def lift_timeout(text):
    m = re.search(r"timeout = Runnable \{", text)
    if not m: return ""
    i = text.index("{", m.start())
    k = i; d = 0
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
    body = text[i+1:k].replace("return@Runnable", "return")
    return "\n    fun runTimeout() {" + body + "}"

# THE BOUND'S BODY HAS TWO SHAPES AND BOTH ARE LIFTED (2026-12-29): the tree names it onBound() and calls it from
# the coroutine that holds withTimeoutOrNull; the pinned ref has it inside the Runnable armed by postDelayed.
# Whichever the file has, the harness runs the app's own body.
def timeout_half(text):
    decided = lift_optional(text, "onBoundDecided")
    if decided:
        # Both halves are the app's: the decision (take the latch, then act) and the act.
        act = lift_optional(text, "onBound")
        return decided.replace("fun onBoundDecided(", "fun runTimeout(") + ("\n    " + act if act else "")
    named = lift_optional(text, "onBound")
    return named.replace("fun onBound(", "fun runTimeout(") if named else lift_timeout(text)

def two(path):
    t = open(path).read()
    # THE TWO LIFTED HALVES OVERRIDE THE STUB'S FALLBACKS, so they carry `override` here rather than in
    # EngineFinder.kt: the app has no supertype to override, and the harness does.
    return (lift(t, "retryOrFail") + "\n" + lift(t, "applyRead") + "\n" + lift_optional(t, "clearUnavailable") + "\n" + lift_optional(t, "takeOver") + timeout_half(t)).replace("fun takeOver(", "override fun takeOver(").replace("fun runTimeout(", "override fun runTimeout(")

template = open(stub).read()
parts = template.split("LIFTED")
if len(parts) != 3:
    # A COMMENT THAT NAMES THE MARKER BREAKS THE SPLIT (2026-12-24): Stub.kt is split on the word LIFTED, so a
    # comment containing it silently adds a part and this failed with "needs exactly two markers" while the two
    # real ones were there. Say what actually happened and where.
    raise SystemExit("Stub.kt must contain the marker word exactly twice (found %d occurrences); a comment that "
                     "mentions it counts too - reword the comment, not the markers" % (len(parts) - 1))
# THE ANDROID CLOCK IS REWRITTEN, NOT STOOD IN FOR IN THE TEXT (2026-12-24): applyRead measures a read with
# android.os.SystemClock, which is not on the JVM. Stub.kt declares the object; this points the lifted code at it,
# the same way restore's generator does.
def two_rewritten(path):
    return two(path).replace("android.os.SystemClock", "SystemClock")

open(out, "w").write(parts[0] + two_rewritten(old) + parts[1] + two_rewritten(new) + parts[2])
