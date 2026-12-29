# THE DOWNLOAD NOTICE, LIFTED (2026-12-30, 0164).
#
# PiperVoices.syncNotices decides what the phone shows while a voice downloads: a notice per key that is in the map,
# cancelled for every key that has LEFT it, and a ticker that runs only while a system download is in flight. Every way
# a download ends - success, a failed write, an error from the downloader, a cancellation - takes the key out of that
# map, so "the notice goes away when the download ends" is this function and nothing else.
#
# What is lifted: syncNotices and showNotice, from the app. What is stubbed, in Driver.kt at the point of use: the
# flows and the sets the function reads, the notice object itself (a RECORDER: what Android does with a notification is
# the platform's), the ticker (a recorder), and the strings (the app's own R ids, so the text a person reads is the id
# the app asked for rather than a string this harness wrote).
import os, re, sys
src, driver, out = sys.argv[1:4]
text = open(src, encoding="utf-8").read()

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
        sys.exit("notices: PiperVoices.kt no longer declares " + name + "; the app moved under this harness, so "
                 "tools/verify/notices/gen.py must follow it")
    i = m.start()
    line = text[i:text.index("\n", i)]
    if "{" not in line and "=" in line:
        return line
    return block(i)

body = (lift(r"^[ \t]*private inline fun bestEffort\(", "bestEffort") + "\n\n" +
        lift(r"^[ \t]*private fun syncNotices\(", "syncNotices") + "\n\n" +
        lift(r"^[ \t]*private fun showNotice\(", "showNotice"))
body = body.replace("private inline fun ", "inline fun ").replace("private fun ", "fun ")

neg = os.environ.get("EV_NEG", "")
# THE BREAKS ARE MUTATIONS OF THE NOTICE LOGIC, NOT OF THE ASSERTION (2026-12-30, 0164):
#   stuck      a download that ends leaves its notice behind: a "Downloading..." that never finishes
#   always     the ticker runs with nothing in flight: a notification that keeps counting with no download
#   nopreparing a download that is still preparing shows a percentage of zero instead of saying it is preparing
BREAKS = {
    "stuck": ("if (map.containsKey(key)) continue", "if (true) continue"),
    "always": ("if (downloading) startNoticeTicker() else stopNoticeTicker()", "startNoticeTicker()"),
    "nopreparing": ("if (progress.preparing) {", "if (false) {"),
}
if neg:
    if neg not in BREAKS:
        sys.exit("notices: unknown EV_NEG " + neg + " (one of " + ", ".join(BREAKS) + ")")
    old, new = BREAKS[neg]
    if old not in body:
        sys.exit("notices: negative " + neg + ": the line it breaks is not in the lift: " + old)
    body = body.replace(old, new, 1)

with open(out, "w", encoding="utf-8") as f:
    f.write('@file:Suppress("UNUSED_PARAMETER", "UNUSED_VARIABLE", "unused", "UNREACHABLE_CODE")\n')
    # bestEffort's net names CancellationException, and a lifted body loses the app's imports.
    f.write('import kotlin.coroutines.cancellation.CancellationException\n')
    f.write(open(driver, encoding="utf-8").read().replace("//PIP//", body))
