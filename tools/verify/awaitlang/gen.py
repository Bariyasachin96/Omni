# LIFTFIELDS-SPANS: SetupFailure, Setup, SetupReason, awaitLanguage
# THE FOUR IT LIFTS, stated here because they live in a tuple of names and tools/ci/liftfields.py will not guess a
# name out of one: a tuple is as often a list of negative controls as a list of functions.
# Lifts awaitLanguage out of PiperEngine.kt for a JVM harness: the ONE RE-FETCH AND ONE RETRY is a rule about how a
# failed language install recovers, and until this file it was measured by nothing - espeakunpack lifts the two halves
# (fetchLanguage, compileLanguage) but not the suspend function that decides whether to call them again, because it
# needs a Handler and a continuation.
#
#   gen.py <PiperEngine.kt> <Driver.kt> <out.kt>
#
# Three things are replaced, and each is named where it is replaced: the fetch (counted, so the re-fetch is a number),
# the compile (scripted, so SOURCES_GONE can be asked for), and eSpeak's own Handler (a thread, because a handler that
# runs the lambda inline would make the retry look synchronous and prove a shape the app does not have).
import re, sys

src, driver, out = sys.argv[1], sys.argv[2], sys.argv[3]
text = open(src, encoding="utf-8").read()

def body(name):
    # `suspend ` IS A MODIFIER THIS LIFT HAS TO CARRY (2026-12-25): awaitLanguage is `suspend fun`, and without it the
    # name is not found at all - the harness said "no awaitLanguage in PiperEngine.kt" about a function that is there.
    m = re.search(r"^[ \t]*(?:private |@JvmStatic |internal |suspend )*(?:fun|enum class|class|object) " + name + r"\b", text, re.M)
    if not m:
        sys.exit("awaitlang: no " + name + " in PiperEngine.kt")
    i = m.start()
    j = text.index("{", i)
    depth = 0
    while True:
        c = text[j]
        if c == "{": depth += 1
        elif c == "}":
            depth -= 1
            if depth == 0: return text[i:j + 1]
        elif c == '"':
            j += 1
            while text[j] != '"':
                if text[j] == "\\": j += 1
                j += 1
        j += 1

lifted = "\n\n".join(body(n) for n in ("SetupFailure", "Setup", "SetupReason", "awaitLanguage"))

# THE SUSPEND FUNCTION'S OWN NAMES, REPLACED WITH COUNTERS. Every one of these is a call the app makes across a
# boundary this harness cannot have: the network, eSpeak NG, and its Handler.
FAKES = '''
    // ---- the three boundaries, replaced; each one counts, because the rule under test is a number of calls ----
    val installLock = Mutex()
    val fetched = java.util.concurrent.atomic.AtomicInteger()
    val compiled = java.util.concurrent.atomic.AtomicInteger()
    // What the compile half answers, in order. SOURCES_GONE once means the retry runs; twice means the guard stops it.
    var script: List<Setup?> = emptyList()
    // eSpeak's Handler, replaced by a thread: post() must NOT run the lambda inline, or the retry would look
    // synchronous and this harness would prove a shape the app does not have.
    val synthHandler = ThreadedHandler()
    // What the fetch does, in order: null answers, a Throwable throws. A cancel is scripted here because it is the
    // one path where "no retry" and "no answer" look identical from outside - the case has to be able to ask for it.
    var fetchScript: List<Throwable?> = emptyList()
    private fun fetchLanguages(ctx: Any, espeakVoice: String): Setup? {
        val i = fetched.getAndIncrement()
        fetchScript.getOrNull(i)?.let { throw it }
        return null
    }
    private fun ensureLanguage(ctx: Any, espeakVoice: String): Setup? {
        val i = compiled.getAndIncrement()
        return script.getOrNull(i)
    }
'''

# EV_NEG=noretry: THE RETRY REMOVED, and the SOURCES_GONE case must then fail. A negative that does not apply must
# not pass - if the line is gone the mutation says so rather than proving a tree that never had it.
neg = sys.argv[4] if len(sys.argv) > 4 else ""
if neg == "noretry":
    call = "if (answer?.code != SetupFailure.SOURCES_GONE || attempt > 0) return answer"
    if call not in lifted:
        sys.exit("awaitlang: EV_NEG=noretry found no retry decision to remove - the guard moved again")
    lifted = lifted.replace(call, "return answer")
elif neg in ("cancelreason", "cancelagain"):
    # THE CANCELLATION CASES' OWN NEGATIVES: turn one of the two rethrows into a reason, and the case that says a
    # cancel is rethrown must then fail. Which one is named, because the first fetch and the re-fetch are different
    # lines and a mutation that moved to the wrong one would prove the wrong case.
    spans = [m for m in re.finditer(r"catch \(ex: CancellationException\) \{.*?throw ex", lifted, re.S)]
    if len(spans) != 2:
        sys.exit("awaitlang: EV_NEG=" + neg + " found " + str(len(spans)) + " CancellationException rethrows, want 2")
    m = spans[0] if neg == "cancelreason" else spans[1]
    at = m.end() - len("throw ex")
    lifted = lifted[:at] + "Setup(SetupFailure.CATALOGUE)" + lifted[at + len("throw ex"):]
elif neg:
    sys.exit("awaitlang: unknown EV_NEG " + neg)

drv = open(driver, encoding="utf-8").read()
imports = [l for l in drv.split("\n") if l.startswith("import ")]
rest = [l for l in drv.split("\n") if not l.startswith("import ")]
open(out, "w", encoding="utf-8").write(
    "// GENERATED by tools/verify/awaitlang/gen.py - do not edit.\n" +
    "\n".join(imports) + "\n\n" +
    "import kotlinx.coroutines.*\nimport kotlinx.coroutines.sync.Mutex\nimport kotlinx.coroutines.sync.withLock\n" +
    "import kotlin.coroutines.resume\nimport java.io.IOException\n\n" +
    "// THE HANDLER, REPLACED BY A THREAD (2026-12-25). post() must not run the lambda inline: the app's compile is a\n" +
    "// message on eSpeak's own thread, and an inline handler would make the retry look synchronous - the harness would\n" +
    "// prove a shape the app does not have. A named class, because an anonymous object is typed Any to the caller.\n" +
    "class ThreadedHandler {\n" +
    "    fun post(r: Runnable) { val t = Thread(r, \"espeak-handler\"); t.isDaemon = true; t.start(); t.join() }\n" +
    "}\n\n" +
    "class Context { val applicationContext: Context get() = this }\n\n" +
    "object PiperEngine {\n" + lifted + "\n" + FAKES + "\n}\n\n" + "\n".join(rest))
print("lifted awaitLanguage")
