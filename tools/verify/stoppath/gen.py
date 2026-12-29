# THE SERVICE'S STOP PATH, LIFTED (2026-12-30, 0162).
#
# EasyVoiceTtsService.onStop is where a person's Stop becomes engine calls, and the generation it hands out is the
# thing that decides which sound ends. Two facts inside it are load-bearing and neither had a check:
#
#   * the generation is CAPTURED under syncLock (`stoppingGeneration = synthesisGeneration`) and every stop below uses
#     that captured value - never a fresh read. A fresh read after the lock is released is a stop that can end the
#     NEXT utterance's sound instead of the one the person stopped.
#   * which engine is stopped is decided by what was speaking at that moment: an in-app chunk stops its own engine with
#     the order, a chunk queued ahead on Piper is stopped with the utterance only when the speaker is not in-app, and a
#     native engine is handed the generation itself.
#
# What is lifted: onStop and orderOf, from the app. What is stubbed, and it is stubbed at the point of use in
# Driver.kt: the queue, the monitor, the state fields, the engine pool, InAppVoices and PiperVoices (0161a is the
# harness for InAppVoices' own behaviour; here its stop is a recorder that says what the service asked for).
import os, re, sys
svc, driver, out = sys.argv[1:4]
text = open(svc, encoding="utf-8").read()

def block(i):
    j = text.index("{", i)
    depth = 0
    while True:
        c = text[j]
        if c == "{":
            depth += 1
        elif c == "}":
            depth -= 1
            if depth == 0:
                return text[i:j + 1]
        elif c == '"':
            j += 1
            while text[j] != '"':
                if text[j] == "\\":
                    j += 1
                j += 1
        j += 1

def lift(pattern, name):
    m = re.search(pattern, text, re.M)
    if not m:
        sys.exit("stoppath: EasyVoiceTtsService.kt no longer declares " + name + "; the app moved under this harness, "
                 "so tools/verify/stoppath/gen.py must follow it")
    i = m.start()
    line = text[i:text.index("\n", i)]
    if "{" not in line and "=" in line:
        return line
    return block(i)

body = (lift(r"^[ \t]*override fun onStop\(\)", "onStop") + "\n\n" +
        lift(r"^[ \t]*private fun orderOf\(", "orderOf"))
# THE MODIFIERS THE LIFT CANNOT KEEP (2026-12-30, 0162): onStop is `override` in the app because the service implements
# TextToSpeechService, and there is no supertype here to override - the body is the app's, the modifier is the class's.
body = body.replace("private fun ", "fun ").replace("override fun ", "fun ")

neg = os.environ.get("EV_NEG", "")
# THE BREAKS ARE MUTATIONS OF THE SERVICE'S OWN CODE, NOT OF THE ASSERTION (2026-12-30, 0162):
#   fresh    the generation is re-read after the lock instead of using the captured one (the native engine's site):
#            a stop can end the NEXT utterance's sound
#   every    the Piper-ahead stop fires whether or not a chunk is queued ahead
#   noinapp  an in-app speaker's own engine is never stopped
BREAKS = {
    "fresh": ("wrapper.stop(stoppingGeneration)", "wrapper.stop(synthesisGeneration)"),
    "every": ("if (piperAhead && (speakingNow == null || !InAppVoices.isInApp(speakingNow))) {",
              "if (speakingNow == null || !InAppVoices.isInApp(speakingNow)) {"),
    "noinapp": ("if (InAppVoices.isInApp(pkg)) {", "if (false) {"),
}
if neg:
    if neg not in BREAKS:
        sys.exit("stoppath: unknown EV_NEG " + neg + " (one of " + ", ".join(BREAKS) + ")")
    old, new = BREAKS[neg]
    if old not in body:
        sys.exit("stoppath: negative " + neg + ": the line it breaks is not in the lift: " + old)
    body = body.replace(old, new, 1)

with open(out, "w", encoding="utf-8") as f:
    f.write('@file:Suppress("UNUSED_PARAMETER", "UNUSED_VARIABLE", "unused", "UNREACHABLE_CODE")\n')
    f.write(open(driver, encoding="utf-8").read().replace("//SVC//", body))
