# Lifts eSpeak NG's install path out of PiperEngine.kt for a JVM harness: the catalogue,
# the core unpack, the version stamp and the per-language placement - the code the phone
# runs, not a copy of it. Since 2026-12-24 the placement is two functions, and both are
# lifted: fetchLanguage (the files, off eSpeak NG's thread) and compileLanguage (the reload,
# the compile and the marker, on it), in the order awaitLanguage calls them. Three things are replaced, and each is named where it is
# replaced: the native compile and reload (no JVM can call them), the HTTP fetch (this
# harness must not need a network), and the logger.
#
#   gen.py <PiperEngine.kt> <Driver.kt> <out.kt> [neg]
import re, sys

src, driver, out, neg = (sys.argv[1], sys.argv[2], sys.argv[3], sys.argv[4] if len(sys.argv) > 4 else "")

text = open(src, encoding="utf-8").read()

def body(name):
    """The declaration of `name` from PiperEngine.kt, braces balanced."""
    # `enum class` BEFORE `class`: an enum is a declaration this lift has to carry now that the install
    # answers with a reason (PiperEngine.SetupFailure), and the bare `class` alternative cannot match it.
    m = re.search(r"^[ \t]*(?:private |@JvmStatic |internal )*(?:fun|enum class|class|object) " + name + r"\b", text, re.M)
    if not m:
        sys.exit("espeakunpack: no " + name + " in PiperEngine.kt")
    i = m.start()
    # AN EXPRESSION BODY HAS NO BRACES (2026-12-23): `private fun dataDir(dir: File): File =
    # File(dir, "espeak-ng-data")` would otherwise run on to the NEXT function's opening
    # brace and lift that one too, which put four copies of ensureEspeak in one file.
    if "{" not in text[i:text.index("\n", i)]:
        # A DECLARATION WITH NO BODY can still run over several lines (a class whose
        # primary constructor is long, an expression-bodied function), so it ends where
        # its parentheses close, not at the first newline.
        # An expression body can also continue across lines (`= a.isFile &&` / `b.isFile`),
        # so the end is the first line that neither ends with an operator nor is followed by
        # one - which is what keeps tablesHere whole.
        CONTINUES = ("&&", "||", "?:", "+", "-", "*", "/", "=", ",", "(", ".", "->")
        lines = text[i:].split("\n")
        out = [lines[0]]
        k = 1
        while k < len(lines):
            prev = out[-1].strip()
            nxt = lines[k].strip()
            if prev.endswith(CONTINUES) or nxt.startswith(CONTINUES):
                out.append(lines[k]); k += 1
            else:
                break
        # AN EXPRESSION BODY THAT OPENS A BLOCK (2026-12-29). publish() is `= if (gate) { ... } else ...`: the rule
        # above stopped at the line that opens the block, so the lifted text carried an unclosed brace and every
        # declaration after it became a local variable of publish - Check.kt:265:1: error: modifier 'private' is not
        # applicable to 'local variable'. When what has been collected opens a block, it runs to the line that closes
        # it, which is where the expression actually ends.
        while "".join(out).count("{") > "".join(out).count("}") and k < len(lines):
            out.append(lines[k]); k += 1
        return "\n".join(out)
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

def const(name):
    m = re.search(r"^[ \t]*private const val " + name + r" = .*$", text, re.M)
    if not m: sys.exit("espeakunpack: no const " + name)
    return m.group(0).strip()

parts = []
parts.append("// ---- lifted from PiperEngine.kt; see tools/verify/espeakunpack/README in run.sh")
for name in ["SetupFailure", "Setup", "SetupReason", "LanguageData", "FileNeed", "Catalog"]:
    parts.append(body(name))
# A HELPER THE TWO HALVES CALL IS PART OF THE LIFT (2026-12-24, run 51631186863). The clean-up of a failed
# language moved into deleteOwnSources(dir, one) and both halves call it, so the lift had a call to a function it
# did not carry: Check.kt:130:13: error: unresolved reference 'deleteOwnSources', and the compile gate went red on
# the commit that moved it. The list below is not the fix by itself - the guard under it is, because the next
# helper to move will be moved by someone who does not know this file exists.
# THE MARKER MOVED AND THE LIFT FOLLOWS IT (2026-12-29, run 52478861970). PiperEngine now publishes the ready marker
# through writeReadyMarker + publish (a .part file and a move, not a write in place), and the guard under this list
# named it before any compiler did: "the lift calls writeReadyMarker but does not carry it". Both are carried, not
# the marker's old shape, because the lift's job is the app's real code against a stand-in.
for name in ["catalog", "espeakDir", "dataDir", "tablesHere", "ensureEspeak", "unpackCore",
             "ready", "fetchLanguage", "compileLanguage", "compileRefusal", "deleteOwnSources", "fetch",
             "writeReadyMarker", "publish"]:
    parts.append(body(name))
for name in ["CORE_ASSET", "CATALOG_ASSET", "DATA_VERSION_ASSET", "ESPEAK_REPO", "SHARED_LANGUAGE",
             "DOWNLOAD_TIMEOUT"]:
    parts.append(const(name))
lifted = "\n\n".join(parts)

# EVERY PRIVATE FUNCTION THE LIFTED CODE CALLS HAS TO BE IN THE LIFT (2026-12-24). The failure above was not that
# the list was short by one name; it was that nothing said so until a runner compiled it. So the lift is asked the
# question directly: which functions does PiperEngine.kt declare privately, which of those does the lifted text
# call, and which are not in the lift? A missing one is a broken lift and is named here, with the line that calls
# it, instead of surfacing as "unresolved reference" in a scratch directory nobody reads.
_declared = re.findall(r"^[ \t]*private fun ([A-Za-z_][A-Za-z0-9_]*)", text, re.M)
# A FUNCTION THE DRIVER PROVIDES IS NOT MISSING (2026-12-24). The harness replaces three things the JVM cannot run -
# the native compile and reload, the HTTP fetch, the logger - and compileRefusal is one of them: Driver.kt declares
# its own, so the lifted code's call to it resolves. A guard that did not know that would have failed this harness on
# a tree where it builds, which is the same defect in the other coat: a check accusing code of a fault it has not got.
_provided = set(re.findall(r"^[ \t]*(?:private |internal )?fun ([A-Za-z_][A-Za-z0-9_]*)", open(driver, encoding="utf-8").read(), re.M))
_missing = []
for _fn in sorted(set(_declared) - _provided):
    if re.search(r"(?<![A-Za-z0-9_.])" + _fn + r"\s*\(", lifted):
        if not re.search(r"(?m)^[ \t]*(?:private |internal )?fun " + _fn + r"\b", lifted):
            _missing.append(_fn)
if _missing:
    sys.exit("espeakunpack: the lift calls " + ", ".join(_missing) + " but does not carry " +
             ("them" if len(_missing) > 1 else "it") + " - add " + ("them" if len(_missing) > 1 else "it") +
             " to the list above, because the app's code moved and this lift did not")

# ---- the replacements, each one named ---------------------------------------
# 1. THE NATIVE CALLS. The phone compiles a dictionary with eSpeak's own compiler in
#    piper_bridge.c; no JVM can. The harness asserts the TREE the install writes, so the
#    calls answer "done" and nothing else changes. Replaced by balancing their own
#    parentheses, because a regex on [^)]* stops at the first one and left a stray ")".
def drop_call(text, prefix, replacement):
    i = text.find(prefix)
    # A REPLACEMENT THAT DOES NOT HAPPEN MUST NOT PASS QUIETLY (2026-12-24). This returned the text unchanged when the
    # call was not there, so a renamed or moved native call would leave the REAL call in the lifted code: the harness
    # would then call into the native bridge on the JVM and fail at run with something that says nothing about the
    # cause. The call being gone is a fact about the app, and it is reported as one.
    if i < 0:
        sys.exit("gen.py: " + prefix + " is not in the lifted code any more - update this replacement and say what "
                 "changed, rather than leaving the real call in place")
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

lifted = drop_call(lifted, "PiperNative.espeakInit(", "0")
lifted = drop_call(lifted, "PiperNative.espeakCompile(", "0")
# THE TWO THE REFUSAL READS (2026-12-24). compileRefusal asks the bridge what the compiler answered and what it said;
# this harness's compiler never refuses (its stand-in answers 0 above), so both answer the quiet case: status 0 and no
# message. WHAT THAT DOES NOT PROVE, said here rather than implied: the refusal path itself - that a -5 reaches the
# record as "COMPILE:-5:0x2:<eSpeak's sentence>" - is not measured by this harness at all. It is measured by nothing
# in this tree today, and it is the exact path that produced tonight's missing en_rules red.
lifted = drop_call(lifted, "PiperNative.espeakCompileStatus(", "0")
lifted = drop_call(lifted, "PiperNative.espeakCompileMessage(", "null")
lifted = lifted.replace("PiperNative.espeakReload()", "0")
# 2. THE HTTP FETCH, REPLACED WHOLE. The network is not what this harness proves, and the
#    app's fetch is a URL read: the stand-in makes the same checks the app's own fetch
#    makes - the bytes' size and SHA-256 against the catalogue, written through a .part
#    file and renamed - and reads them from the fixture instead.
FETCH_STANDIN = """private fun fetch(url: String, local: File, need: FileNeed) {
    local.parentFile?.mkdirs()
    val part = File(local.parentFile, local.name + ".part")
    val digest = MessageDigest.getInstance("SHA-256")
    var size = 0L
    try {
        FileInputStream(localSourceFor(url)).use { input ->
            part.outputStream().use { out ->
                val buffer = ByteArray(1 shl 16)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    digest.update(buffer, 0, read)
                    out.write(buffer, 0, read)
                    size += read
                }
            }
        }
        if (size != need.size || digest.digest().joinToString("") { "%02x".format(it) } != need.sha256)
            throw IOException("not the bytes the build wrote: " + url)
        if (!part.renameTo(local)) throw IOException("could not write " + local)
    } finally {
        part.delete()
    }
}"""
_m = re.search(r"private fun fetch\(url: String, local: File, need: FileNeed\) \{", lifted)
assert _m, "no fetch to replace"
_i = _m.start()
_j = _i + len("private fun fetch(url: String, local: File, need: FileNeed) {")
_depth = 1
while _depth > 0:
    if lifted[_j] == "{": _depth += 1
    elif lifted[_j] == "}": _depth -= 1
    _j += 1
lifted = lifted[:_i] + FETCH_STANDIN + lifted[_j:]
lifted = lifted.replace('PiperVoices.hexDigest(local, MessageDigest.getInstance("SHA-256"))', "sha256Of(local)")
# 3. THE DICTIONARY COMPILE, AND WHY IT IS NOT HERE. The phone compiles the dictionary with
#    eSpeak's own compiler and checks it against the catalogue; that proof is
#    tools/verify/espeaktree.sh (docs/INVARIANTS.md 59), which compiles EVERY dictionary and
#    checks every compiled file byte for byte. A JVM cannot call the native compiler, and a
#    stand-in writing a file of the right size would prove nothing, so this harness stops at
#    the tree. Removing the block whole also keeps the sources it would delete.
lifted = re.sub(r"\n            // 2\. The dictionary, compiled here.*?\n            \}\n",
                "\n            // (the dictionary compile is espeaktree's proof; see gen.py)\n", lifted, flags=re.S)
# 3. THE LOGGER is not replaced here: the driver defines an EasyVoiceLogger that prints,
#    so every logging line the app has stays exactly where it is.

# 4. THE PLATFORM GATE ON THE MOVE (2026-12-29). publish() asks Build.VERSION.SDK_INT whether this platform can be
#    asked for ATOMIC_MOVE; no JVM has android.os.Build, and this harness runs where Files.move always is, so the
#    question is answered with the API 26+ branch. WHAT THAT DOES NOT PROVE, said here rather than implied: the
#    API 24 fallback (File.renameTo) is not exercised by this harness at all - every marker it checks is published
#    by the atomic move. A REPLACEMENT THAT DOES NOT APPLY EXITS: if the gate moves, this must be rewritten rather
#    than silently leaving an android reference in the lifted code for a JVM to fail on with no explanation.
_GATE = "if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {"
if _GATE not in lifted:
    sys.exit("espeakunpack: publish's platform gate is not in the lifted code any more - update this replacement and say what changed")
lifted = lifted.replace(_GATE, "if (true) {  // the platform gate, answered for the JVM: see gen.py replacement 4")

# ---- the negatives: break the install on purpose ---------------------------
if neg == "wrongpath":
    # a file that belongs in dictsource/ is written beside the data instead
    lifted = lifted.replace(
        'val local = if (path.startsWith("dictsource/")) File(sources, path.substringAfterLast(\'/\'))\n                            else File(dir, path)',
        'val local = File(dir, path.substringAfterLast(\'/\'))')
elif neg == "skipfile":
    # the last source file of every language is never placed
    lifted = lifted.replace("for (path in listOf(one.langFile) + one.sources) {",
                            "for (path in (listOf(one.langFile) + one.sources).dropLast(1)) {")
elif neg == "staleversion":
    # the version stamp is ignored, so a stale tree is never unpacked again
    lifted = lifted.replace("if (!tablesHere(dir) || !stamp.isFile || stamp.readText().trim() != wanted) {",
                            "if (!tablesHere(dir)) {")
elif neg == "dirwipe":
    # THE DEFECT BACK (2026-12-24). The scoped clean-up becomes the directory-wide one it replaced, so the assertions
    # that a failed language takes only its own sources must go red - and "the other language's source is still there
    # after a failed fetch" is the one this fixture exists for. A REPLACEMENT THAT DOES NOT APPLY MUST FAIL, NOT PASS:
    # if the call is gone the mutation is not the defect and this exits rather than proving a tree that never had it.
    call = "deleteOwnSources(dir, one)"
    if call not in lifted:
        sys.exit("espeakunpack: EV_NEG=dirwipe found no " + call + " to replace - the app's clean-up moved again")
    lifted = lifted.replace(call, "sources.deleteRecursively()")
elif neg == "nosourcecheck":
    # THE CHECK REMOVED (2026-12-24). The compile is handed whatever is on disk again, so the assertion that a source
    # at the wrong size answers SOURCES_GONE must go red - and it is the only assertion that can, because the
    # harness's compiler is a stand-in that never opens a file. THE ENOENT ITSELF CANNOT BE REPRODUCED HERE: the
    # native compile is replaced with 0, so with the check gone the run gets to the dictionary comparison instead of
    # eSpeak's errno. That is the limit of this fixture, and it is written here rather than implied.
    marker = "if (gone != null) throw SetupReason(SetupFailure.SOURCES_GONE"
    if marker not in lifted:
        sys.exit("espeakunpack: EV_NEG=nosourcecheck found no SOURCES_GONE throw - the check moved")
    # THE CONDITION IS KEPT AND THE CHECK IS TURNED OFF, RATHER THAN THE CONDITION REPLACED (2026-12-29). This read
    # "if (false) throw ..." and stopped compiling the moment the app's throw narrowed the type itself: the argument
    # reads gone.substringAfterLast('/'), the smart cast comes from `gone != null` in this very condition, and a
    # replaced condition takes the cast with it - "unsafe call on receiver of nullable type 'String?'". A control
    # that does not compile is a break that did not apply, so `&& false` disables the throw and keeps the narrowing.
    lifted = lifted.replace(marker, "if (gone != null && false) throw SetupReason(SetupFailure.SOURCES_GONE")
elif neg != "":
    sys.exit("espeakunpack: unknown EV_NEG " + neg)

# okio's ByteString is not on this harness's classpath and is not what is under test:
# the same bytes, hashed the same way, written out by hand.
lifted = lifted.replace("digest.digest().toByteString().hex()",
                        'digest.digest().joinToString("") { "%02x".format(it) }')

# THE DRIVER'S IMPORTS GO FIRST (2026-12-23): the lifted code needs them too, and Kotlin
# allows imports only at the top of a file.
drv = open(driver, encoding="utf-8").read().split("\n")
imports = [l for l in drv if l.startswith("import ")]
rest = [l for l in drv if not l.startswith("import ")]
open(out, "w", encoding="utf-8").write(
    "// GENERATED by tools/verify/espeakunpack/gen.py - do not edit.\n" +
    "\n".join(imports) + "\n\n" + lifted + "\n\n" + "\n".join(rest))
print("lifted the install path" + (" (EV_NEG=" + neg + ")" if neg else ""))
