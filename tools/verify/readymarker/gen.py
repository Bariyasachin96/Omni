# Lifts the eSpeak language MARKER out of PiperEngine.kt for a JVM harness: ready(), which reads it, and the
# write that publishes it, which is where the defect was.
#
#   gen.py <PiperEngine.kt> <Driver.kt> <out.kt> [neg]
#
# THE DEFECT THIS EXISTS FOR (2026-12-29): ready() reads the marker from the fetch half, on Dispatchers.IO,
# while compileLanguage writes it on eSpeak NG's thread. It used to be File.writeText, which truncates the file
# before it writes it, so a read landing in that window saw a short or empty marker, said "not ready", and
# fetched the language again. The marker is published now - bytes to a .part file, then a move onto the name -
# and the case that proves it is a real reader thread against the real functions.
#
# Three things are replaced, and each is named where it is replaced: eSpeak NG's native reload and compile (no
# JVM can call them), the dictionary check's own digest (PiperVoices is not lifted), and the API-level test that
# chooses between java.nio.file and File.renameTo (a JVM has Files, so the harness runs the API 26 path - the
# one the phone runs on everything above 26, and the one the fix is about).
import re, sys

src, driver, out = sys.argv[1], sys.argv[2], sys.argv[3]
neg = sys.argv[4] if len(sys.argv) > 4 else ""
text = open(src, encoding="utf-8").read()

def body(name):
    """The declaration of `name` from PiperEngine.kt, from its first keyword to the end of its body.

    A DECLARATION ENDS WHERE ITS DEPTH RETURNS TO ZERO AND THE LINE IS NOT CONTINUED. A brace hunt is not enough
    on its own here: publish() is `= if (...) { ... } else part.renameTo(marker)`, whose first line carries no
    brace at all, and a hunt from the first `{` would stop at the `}` the `else` continues from - which is how
    the first version of this file cut publish in half and nested the driver inside it. So the scan counts both
    braces and parentheses, and only ends a declaration at a newline with nothing open and nothing carried over.
    """
    m = re.search(r"^[ \t]*(?:private |@JvmStatic |internal )*(?:fun|enum class|class|object) " + name + r"\b", text, re.M)
    if not m:
        sys.exit("readymarker: no " + name + " in PiperEngine.kt")
    i = m.start()
    depth = 0
    j = i
    n = len(text)
    while j < n:
        c = text[j]
        if c == '"':
            j += 1
            while text[j] != '"':
                if text[j] == "\\": j += 1
                j += 1
        elif c in "{(":
            depth += 1
        elif c in "})":
            depth -= 1
        elif c == "\n" and depth == 0:
            prev = text[i:j].rstrip()[-1:]
            eol = text.find("\n", j + 1)
            nxt = text[j + 1:eol if eol >= 0 else n].strip()
            if prev not in "=,(+" and not nxt.startswith(("else", "&&", "||", ".", "->", "?:")):
                return text[i:j]
        j += 1
    sys.exit("readymarker: " + name + " runs to the end of PiperEngine.kt - the braces do not balance")


parts = ["// ---- lifted from PiperEngine.kt; see tools/verify/readymarker/run.sh"]
for name in ["SetupFailure", "Setup", "SetupReason", "LanguageData", "FileNeed", "Catalog"]:
    parts.append(body(name))
for name in ["dataDir", "ready", "compileRefusal", "deleteOwnSources",
             "writeReadyMarker", "publish", "compileLanguage"]:
    parts.append(body(name))
lifted = "\n\n".join(parts)

# EVERY PRIVATE FUNCTION THE LIFTED CODE CALLS HAS TO BE IN THE LIFT. The day the app's code moves, a lift
# produces something that no longer compiles and nothing says so until a runner builds it (espeakunpack's
# header records three of those in eight days). The question is asked here, and the function that is missing
# is named with the reason.
_declared = re.findall(r"^[ \t]*private fun ([A-Za-z_][A-Za-z0-9_]*)", text, re.M)
_provided = set(re.findall(r"^[ \t]*(?:private |internal )?fun ([A-Za-z_][A-Za-z0-9_]*)",
                           open(driver, encoding="utf-8").read(), re.M))
_missing = []
for _fn in sorted(set(_declared) - _provided):
    if re.search(r"(?<![A-Za-z0-9_.])" + _fn + r"\s*\(", lifted):
        if not re.search(r"(?m)^[ \t]*(?:private |internal )?fun " + _fn + r"\b", lifted):
            _missing.append(_fn)
if _missing:
    sys.exit("readymarker: the lift calls " + ", ".join(_missing) + " but does not carry it - add it to the "
             "list above, because the app's code moved and this lift did not")

# ---- the replacements, each one named ---------------------------------------
def drop_call(text, prefix, replacement):
    i = text.find(prefix)
    if i < 0:
        sys.exit("gen.py: " + prefix + " is not in the lifted code any more - update this replacement and say "
                 "what changed, rather than leaving the real call in place")
    while i >= 0:
        j = i + len(prefix)
        depth = 1
        while depth > 0:
            if text[j] == "(": depth += 1
            elif text[j] == ")": depth -= 1
            j += 1
        text = text[:i] + replacement + text[j:]
        i = text.find(prefix)
    return text

# 1. eSPEAK NG'S OWN CALLS. The reload answers 0 ("re-read fine") and the compile answers 0 ("compiled"), which
#    is what the app gets on a phone that is working; the dictionary's own check is not what this measures.
lifted = drop_call(lifted, "PiperNative.espeakCompile(", "0")
lifted = drop_call(lifted, "PiperNative.espeakCompileStatus(", "0")
lifted = drop_call(lifted, "PiperNative.espeakCompileMessage(", "null")
lifted = lifted.replace("PiperNative.espeakReload()", "0")
# 2. THE DICTIONARY'S DIGEST. PiperVoices is not lifted; the driver's sha256Of is the same digest.
lifted = lifted.replace('PiperVoices.hexDigest(made, MessageDigest.getInstance("SHA-256"))', "sha256Of(made)")
if "PiperVoices." in lifted:
    sys.exit("readymarker: a PiperVoices call is left in the lift - name it and replace it")
# 3. THE API-LEVEL TEST. A JVM has java.nio.file, so the harness takes the branch the phone takes from API 26
#    up, which is the branch the fix is about. The API 24/25 fallback is File.renameTo, the same rename(2), and
#    this harness does not measure it; run.sh says so.
lifted = lifted.replace("Build.VERSION.SDK_INT >= Build.VERSION_CODES.O", "true")

# ---- the negative: the defect put back -------------------------------------
if neg == "inplace":
    # THE MARKER WRITTEN IN PLACE AGAIN, exactly as File.writeText did it: the file is truncated and then
    # written, so a reader in the window sees an empty or short marker. The case "the marker was never seen
    # half-written" must then go red. A REPLACEMENT THAT DOES NOT APPLY MUST FAIL, NOT PASS: if these two lines
    # are gone the mutation is not the defect, and this exits rather than proving a tree that never had it.
    call = ('            part.writeText(one.dictSha256)\n'
            '            if (!publish(part, marker)) throw IOException("could not publish " + marker)\n')
    if call not in lifted:
        sys.exit("readymarker: EV_NEG=inplace found no .part write and publish to replace - the publish moved")
    lifted = lifted.replace(call, '            marker.writeText(one.dictSha256)\n')
elif neg:
    sys.exit("readymarker: unknown EV_NEG " + neg)

drv = open(driver, encoding="utf-8").read().split("\n")
imports = [l for l in drv if l.startswith("import ")]
rest = [l for l in drv if not l.startswith("import ")]
open(out, "w", encoding="utf-8").write(
    "// GENERATED by tools/verify/readymarker/gen.py - do not edit.\n" +
    "\n".join(imports) + "\n\n" + lifted + "\n\n" + "\n".join(rest))
print("lifted the marker" + (" (EV_NEG=" + neg + ")" if neg else ""))
