# THE GENERATION -> ORDER -> STOP CONTRACT, LIFTED (2026-12-30, 0161a).
#
# InAppVoices.stop(pkg, order) is three lines and does nothing but hand the order to PiperEngine. The order is made at
# the call site from a generation, and everything that decides whether a request lives or dies is one comparison:
#
#     orderOf(generation) = (instanceSerial shl 32) or (generation and 0xffffffff)
#     stopped(order)      = order <= stoppedThrough
#     markStopped(order)  = stoppedThrough = max(stoppedThrough, order)
#
# So a stop ends the requests at or before its order and leaves later ones alone, an older service instance's stop
# cannot reach a newer instance's sound (the serial is the high half), and a second, lower stop cannot move the line
# back. What is lifted here is the app's own orderOf, isInApp, stop, stopped and markStopped; PiperEngine.stop is a
# RECORDER, because what it does with the order - terminating an inference, flushing a track - is PiperEngine's and
# inappplayer's subject, and what this harness asserts is the order that reaches it and the predicate that decides.
import os, re, sys
svc, voices, player, pv, phonon, driver, out = sys.argv[1:8]
svcText = open(svc, encoding="utf-8").read()
voicesText = open(voices, encoding="utf-8").read()
playerText = open(player, encoding="utf-8").read()
pvText = open(pv, encoding="utf-8").read()
phononText = open(phonon, encoding="utf-8").read()

def block(text, i):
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

def lift(text, pattern, name, where):
    m = re.search(pattern, text, re.M)
    if not m:
        sys.exit("inappvoices: " + where + " no longer declares " + name + "; the app moved under this harness, so "
                 "tools/verify/inappvoices/gen.py must follow it")
    i = m.start()
    line = text[i:text.index("\n", i)]
    if "{" not in line and "=" in line:
        return line
    return block(text, i)

parts = [
    lift(playerText, r"^[ \t]*@Volatile private var stoppedThrough", "stoppedThrough", "InAppPlayer.kt"),
    lift(playerText, r"^[ \t]*fun stopped\(", "stopped", "InAppPlayer.kt"),
    lift(playerText, r"^[ \t]*@Synchronized fun markStopped\(", "markStopped", "InAppPlayer.kt"),
    lift(voicesText, r"^[ \t]*@JvmStatic fun isInApp\(", "isInApp", "InAppVoices.kt"),
    lift(voicesText, r"^[ \t]*@JvmStatic fun stop\(", "stop", "InAppVoices.kt"),
    lift(svcText, r"^[ \t]*private fun orderOf\(", "orderOf", "EasyVoiceTtsService.kt"),
    # THE ROUTING RULE ITSELF, NOT A STAND-IN FOR IT (2027-01-01). stop(pkg, order) used to hand the order straight to
    # PiperEngine; it now goes through PhononVoices.routeInApp, which picks the engine by name and throws on a name that
    # is neither. That rule is app code and the harness asserts what it decides, so the real one is lifted.
    lift(phononText, r"^[ \t]*internal inline fun routeInApp\(", "routeInApp", "PhononVoices.kt"),
]
# THE DECLARATIONS KEEP THEIR SHAPE AND LOSE THEIR VISIBILITY (2026-12-30, 0161a): the lifted functions are private in
# the app because they are the app's own business, and the driver has to call them. Only the modifier goes; the body,
# the signature and the annotations are the app's.
body = "\n\n".join(p.strip() for p in parts).replace("@JvmStatic ", "")
for mod in ("private inline fun ", "private fun ", "private var ", "private val ", "internal inline fun "):
    body = body.replace(mod, mod.replace("private ", ""))

neg = os.environ.get("EV_NEG", "")
# THE BREAKS ARE MUTATIONS OF THE CONTRACT, NOT OF THE ASSERTION (2026-12-30, 0161a):
#   allgens    a stop ignores the generation: every request is dead, including the next utterance's
#   nomax      a lower stop moves the line back: a stop at an older generation resurrects nothing but un-stops later ones
#   noserial   the order drops the instance serial: an old instance's stop reaches a new instance's sound
BREAKS = {
    "allgens": ("fun stopped(order: Long) = order <= stoppedThrough", "fun stopped(order: Long) = true"),
    "nomax": ("if (order > stoppedThrough) stoppedThrough = order", "stoppedThrough = order"),
    "noserial": ("(instanceSerial.toLong() shl 32) or (generation.toLong() and 0xffffffffL)",
                 "(generation.toLong() and 0xffffffffL)"),
}
if neg:
    if neg not in BREAKS:
        sys.exit("inappvoices: unknown EV_NEG " + neg + " (one of " + ", ".join(BREAKS) + ")")
    old, new = BREAKS[neg]
    if old not in body:
        sys.exit("inappvoices: negative " + neg + ": the line it breaks is not in the lift: " + old)
    body = body.replace(old, new, 1)

with open(out, "w", encoding="utf-8") as f:
    f.write('@file:Suppress("UNUSED_PARAMETER", "UNUSED_VARIABLE", "unused", "UNREACHABLE_CODE")\n')
    # THE IN-APP ENGINE'S OWN NAME, as the app builds it: "<applicationId>.piper", in the object that holds it in the
    # app, so the lifted isInApp compares against the app's own answer and not a string this harness chose.
    eng = lift(pvText, r"^[ \t]*val ENGINE: String", "ENGINE", "PiperVoices.kt")
    f.write("object PiperVoices {\n" + eng.strip() + "\n}\n")
    # THE SECOND IN-APP ENGINE'S TWO NAMES (2027-01-01): the app's own constants, lifted, so the harness compares against
    # what the app calls them rather than a string it chose. Both are literals in PhononVoices.kt.
    pen = lift(phononText, r"^[ \t]*const val ENGINE_NAME =", "ENGINE_NAME", "PhononVoices.kt")
    peg = lift(phononText, r"^[ \t]*const val ENGINE =", "ENGINE", "PhononVoices.kt")
    f.write("object PhononVoices {\n" + pen.strip() + "\n" + peg.strip() + "\n}\n")
    d = open(driver, encoding="utf-8").read()
    f.write(d.replace("//APP//", body))
