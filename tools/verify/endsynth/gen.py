#!/usr/bin/env python3
# Lifts the REAL ending of an utterance out of EasyVoiceTtsService.kt into one object for the JVM:
# finishCallback, endSynthesis, unlockSynthesis, and the tail of onSynthesizeText that parks the
# synthesis thread and then answers it if the engine did not (the park, the mark-and-clear, the -3).
# Driver.kt drives it with AOSP's own two callback classes over a REAL FileChannel. See run.sh.
#
# WHAT IS LIFTED AND WHAT IS STUBBED. The four members above are the subject, copied by brace
# matching from the tree and compiled as they stand. Everything they merely touch is a stub in
# Driver.kt and is named there: the engine pool (empty, so the deferred release loop runs zero
# times), the deferred recovery and teardown (null), the logger, InAppVoices, TextToSpeech's
# constants, and SynthesisCallback itself. A stub is only allowed where it cannot change the
# ORDER of the answer and the release; none of the above can.
#
# THE ONE INSTRUMENT. `Ev.parked()` is inserted immediately before the lifted `syncLock.wait()`,
# because the driver has to know the synthesis thread is parked before it lets the engine's end
# arrive - otherwise the notify can be issued before there is a waiter and the harness hangs on a
# lost wakeup instead of testing anything. It is a hook, not a change of behaviour: it returns, and
# the next statement is still the wait.
import os, re, sys

svc, out = sys.argv[1], sys.argv[2]
NEG = os.environ.get("EV_NEG", "")


class Source(str):
    """A source file whose .index() says which literal it could not find."""

    def __new__(cls, text, path):
        self = super().__new__(cls, text)
        self.path = path
        return self

    def index(self, needle, *rest):
        try:
            return super().index(needle, *rest)
        except ValueError:
            sys.exit(
                "endsynth: the app no longer contains the code this harness lifts.\n"
                "  looked for: %r\n"
                "  in:         %s\n"
                "  the app moved under the harness: update tools/verify/endsynth/gen.py"
                % (needle, self.path))


def source(path):
    return Source(open(path, encoding="utf-8").read(), path)


def block_from(text, start):
    """The block that opens at or after `start`, by brace matching, string-aware."""
    j = text.index("{", start)
    depth = 0
    while True:
        c = text[j]
        if c == "{":
            depth += 1
        elif c == "}":
            depth -= 1
            if depth == 0:
                return text[start:j + 1]
        elif c == '"':
            j += 1
            while text[j] != '"':
                if text[j] == "\\":
                    j += 1
                j += 1
        elif c == "'" and text[j + 2] == "'":
            j += 2
        j += 1


def fun(text, name):
    # THE SIGNATURE IS NOT THE ANCHOR, only the name and its open bracket: a parameter added to
    # finishCallback or endSynthesis must not move the harness (speakpipe learned this on
    # 2026-12-26, run 51967678549).
    i = text.index("    private fun " + name + "(")
    return block_from(text, i)


t = source(svc)

members = [fun(t, "finishCallback"), fun(t, "endSynthesis"), fun(t, "unlockSynthesis")]

# THE TAIL: from the park the synthesis thread waits in, through the mark-and-clear and the -3 the
# tail owes an utterance that never reached endSynthesis. Both ends are anchored on the app's own
# text, so a moved or renamed tail stops this harness instead of lifting half of it.
a = t.index("        synchronized(syncLock) {\n            while (!isStopped && !isFlushed) {")
tail_end = "        if (!endedHere) finishCallback(callback, TextToSpeech.ERROR_SYNTHESIS)\n"
b = t.index(tail_end, a) + len(tail_end)
tail = t[a:b]
tail = tail.replace("try { syncLock.wait() }", "try { Ev.parked(); syncLock.wait() }")
if "Ev.parked()" not in tail:
    sys.exit("endsynth: the park no longer calls syncLock.wait() in the lifted shape; the driver "
             "would race the lost wakeup this hook exists to prevent")

# THE FIELDS THE LIFTED CODE READS, copied as the app declares them (minus `private`), so a change
# of type or initial value in the tree arrives here rather than being restated by hand.
fields = []
for pat in (
    r"(?m)^    @Volatile private var isStopped = .*$",
    r"(?m)^    @Volatile private var isFlushed = .*$",
    r"(?m)^    @Volatile private var endedByEngine: .*$",
    r"(?m)^    @Volatile private var callbackCarriesAudio = .*$",
    r"(?m)^    private var stopsSeen = .*$",
    r"(?m)^    private var stopsAtLastEnd = .*$",
    r"(?m)^    private var stopsAtUtteranceStart = .*$",
    # THE COUNT THIS CALLBACK NOW DECREMENTS (2026-12-29). finishCallback began carrying the utterance's own
    # bookkeeping for the flag onStop sets, so the lifted function reads utterancesInFlight; it is copied here as
    # the app declares it, which is what tools/ci/liftfields.py asks for by name and what keeps this harness
    # building without measuring less. Found by that check before the compile error, on the commit that added it.
    r"(?m)^    private var utterancesInFlight = .*$",
):
    found = re.findall(pat, t)
    if len(found) != 1:
        sys.exit("endsynth: the declaration %r found %d times" % (pat, len(found)))
    fields.append(found[0])

if "    private val syncLock = Object()" not in t:
    sys.exit("endsynth: syncLock is no longer `private val syncLock = Object()`; the lift's lock "
             "must be the app's own object or the park and the release are not the app's")
fields.append("    private val syncLock = Object()")

body = "\n\n".join(members) + "\n\n    fun tail(callback: SynthesisCallback?) {\n" + tail + "    }\n"
# NOTHING IN THE LIFT IS PRIVATE: the driver calls endSynthesis and tail and reads the flags, which
# is the whole point of lifting them. Only the modifier goes; every declaration is otherwise the
# app's own line.
body = re.sub(r"(?m)^(\s*(?:@\w+\s+)?)private (fun|val|var) ", r"\1\2 ", body)

decls = "\n".join(f.replace("private ", "", 1) for f in fields)

# THE UTTERANCE'S OWN END STATE, WHICH THE LIFT DOES NOT CARRY AND THE TAIL READS. speakingPkg is a
# property over a mirrored field in the app (speakingPkgField, for the scan); the mirror is not part
# of this subject, so the lift holds the value alone. retryOnEngineDeath is a service field and
# retryOnDeath a local of onSynthesizeText; the tail compares them by identity, and the harness
# never sets either, so both start as they start in the app (null and a lambda that is not it).
extra = """    private var speakingPkg: String? = null
    private var retryOnEngineDeath: ((String) -> Boolean)? = null
    private val retryOnDeath: (String) -> Boolean = { true }
"""

with open(out, "w", encoding="utf-8") as f:
    f.write('@file:Suppress("UNUSED_PARAMETER", "UNUSED_VARIABLE", "unused", "PLATFORM_CLASS_MAPPED_TO_KOTLIN")\n')
    f.write("// GENERATED by tools/verify/endsynth/gen.py from EasyVoiceTtsService.kt -- do not edit.\n")
    f.write("object Svc {\n")
    f.write(decls + "\n")
    f.write(extra)
    f.write(body)
    f.write("}\n")
