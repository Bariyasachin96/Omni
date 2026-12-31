# Lifts the mobile-data gate out of PiperVoices.kt, so a harness can ask it the question a person asks with a
# download button: does this tap cost me data, and did anything get downloaded before I answered?
#
# The gate is four small functions and one constant:
#
#     download(ctx, voice):  size > METERED_ASK_BYTES && meteredNow(ctx) && !meteredAsked(ctx) -> ASK, nothing starts
#     downloadAnyway(ctx):   the user said yes -> markMeteredAsked, start
#     dismissMetered():      the user said no  -> clear the ask, set NOTHING (so the next tap asks again)
#     meteredAsked(ctx):     the marker file "metered-asked" exists
#
# What the harness supplies and what it lifts is stated in Driver.kt, at the point of use.
import os, re, sys
src, driver, out = sys.argv[1:4]
text = open(src, encoding="utf-8").read()

def skip_string(j):
    # j is at the opening quote; return the index just past the closing one
    j += 1
    while text[j] != '"':
        if text[j] == "\\":
            j += 1
        j += 1
    return j

def block_from(i):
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
            j = skip_string(j)
        j += 1

def lift(pattern, name):
    m = re.search(pattern, text, re.M)
    if not m:
        sys.exit("downloadgate: PiperVoices.kt no longer declares " + name + "; the app moved under this harness, so "
                 "tools/verify/downloadgate/gen.py must follow it")
    i = m.start()
    line = text[i:text.index("\n", i)]
    # a one-line declaration (a const, or a val with its initialiser on the same line) is the whole declaration; a
    # function, or anything that opens a body, is brace-matched. Only a line that opens AND closes its body is a
    # one-liner - the rule 0159 learned by lifting a signature with none of its body.
    if "{" not in line and "=" in line:
        return line
    return block_from(i)

parts = [
    lift(r"^[ \t]*private const val METERED_ASK_BYTES", "METERED_ASK_BYTES"),
    lift(r"^[ \t]*private val meteredFlow", "meteredFlow"),
    lift(r"^[ \t]*val meteredWaiting", "meteredWaiting"),
    lift(r"^[ \t]*private fun root\(", "root"),
    lift(r"^[ \t]*private fun meteredAsked\(", "meteredAsked"),
    lift(r"^[ \t]*private inline fun bestEffort\(", "bestEffort"),
    lift(r"^[ \t]*private fun markMeteredAsked\(", "markMeteredAsked"),
    lift(r"^[ \t]*@JvmStatic fun download\(", "download"),
    lift(r"^[ \t]*@JvmStatic fun downloadAnyway\(", "downloadAnyway"),
    lift(r"^[ \t]*@JvmStatic fun dismissMetered\(", "dismissMetered"),
    lift(r"^[ \t]*@JvmStatic fun hasInternet\(", "hasInternet"),
]
body = "\n\n".join(p.strip() for p in parts)
body = body.replace("@JvmStatic ", "")

neg = os.environ.get("EV_NEG", "")
# THE BREAKS ARE MUTATIONS OF THE GATE, NOT OF THE ASSERTION (2026-12-30, 0160):
#   noask     the question is never asked: 60 MB goes out over mobile data without a word
#   yesforgot a yes is not remembered: the next tap asks again about data the user already allowed
#   boundary  the line moves from "over 5 MB" to "5 MB and over": a voice of exactly 5 MB is asked about
#   silentask the ask is raised but nothing is recorded (2026-12-30): the state the fix added is removed again, so an
#             observer that is not the voice screen sees "waiting for an answer" and "never started" as the same thing
BREAKS = {
    "noask": ("if (voice.downloadSize > METERED_ASK_BYTES && meteredNow(ctx) && !meteredAsked(ctx))",
              "if (false)"),
    "yesforgot": ("markMeteredAsked(context.applicationContext)", ""),
    # THE silentask BREAK WENT WITH ITS SUBJECT (2026-12-31): it removed the downloader-era state write to prove an
    # observer could see the ask. That record is gone and meteredWaiting is the one every observer reads, so there is no
    # second write to remove - a break here would mutate the only record and fail every case for the wrong reason.
    "boundary": ("voice.downloadSize > METERED_ASK_BYTES", "voice.downloadSize >= METERED_ASK_BYTES"),
    "novalidated": ("internet && validated", "internet"),
}
if neg:
    if neg not in BREAKS:
        sys.exit("downloadgate: unknown EV_NEG " + neg + " (one of " + ", ".join(BREAKS) + ")")
    old, new = BREAKS[neg]
    if old not in body:
        sys.exit("downloadgate: negative " + neg + ": the line it breaks is not in the lift: " + old)
    body = body.replace(old, new, 1)

with open(out, "w", encoding="utf-8") as f:
    # THE IMPORTS THE LIFTED CODE READS BARE (2026-12-30, 0160). PiperVoices.kt imports File and
    # kotlin.coroutines.cancellation.CancellationException at its top, and a lifted body loses them: without these two
    # lines the harness fails to compile rather than checking anything.
    f.write('@file:Suppress("UNUSED_PARAMETER", "UNUSED_VARIABLE", "unused", "UNREACHABLE_CODE")\n')
    f.write('import java.io.File\n')
    f.write('import kotlin.coroutines.cancellation.CancellationException\n')
    d = open(driver, encoding="utf-8").read()
    f.write(d.replace("//PIP//", body))
