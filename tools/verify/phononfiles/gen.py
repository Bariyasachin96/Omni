# Lifts Phonon's download transport out of PhononVoices.kt, so a harness can ask it the question a download
# button asks: did every byte arrive as the file it claims to be, and is the phone left with a folder that can
# be used or with nothing at all?
#
# WHAT IS LIFTED, AND WHAT IS AN INPUT. The transport is the app's own code: the folder layout, the per-file
# fetch (.part, digest, size, sha256, atomicMove), the sequence a voice is installed in (offline -> folder ->
# room -> each file -> the marker last), the cleanup on any failure, and the message each failure becomes.
# What the harness supplies is the phone: whether the network is there, whether there is room, and the bytes a
# request answers with. Those are inputs the way the enabled-engine set is an input in tools/verify/route -
# nothing here invents a value the app would have to decide.
#
# A FILE THE APP STOPS DECLARING IS A RED HERE, NOT A SILENT SKIP: every pattern below fails loudly when
# PhononVoices.kt no longer carries the declaration, because a harness that lifts nothing passes everything.
import os, re, sys
src, driver, out = sys.argv[1:4]
text = open(src, encoding="utf-8").read()


def skip_string(j):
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


def paren_end(i):
    """WHERE A DECLARATION'S PARAMETER LIST CLOSES. A class with no body - a @Serializable data class of plain fields -
    is its parameter list and nothing else, so a lift that assumed a body ran on into the next declaration and lifted
    it twice (2027-01-01: PhononTier swallowed PhononModel, and the harness reported conflicting declarations rather
    than the duplicate it was). Strings are skipped, because a default value can hold a bracket."""
    j = text.index("(", i)
    depth = 0
    while True:
        c = text[j]
        if c == "(":
            depth += 1
        elif c == ")":
            depth -= 1
            if depth == 0:
                return j
        elif c == '"':
            j = skip_string(j)
        j += 1


def declaration_end(i):
    """The end of a declaration that starts at i: its parameter list, and its body only if it has one."""
    close = paren_end(i)
    k = close + 1
    while k < len(text) and text[k] in " \t\r\n":
        k += 1
    if k < len(text) and text[k] == "{":
        return block_from(i)
    return text[i:close + 1]


def lift(pattern, name):
    m = re.search(pattern, text, re.M)
    if not m:
        sys.exit("phononfiles: PhononVoices.kt no longer declares " + name + "; the app moved under this "
                 "harness, so tools/verify/phononfiles/gen.py must follow it")
    i = m.start()
    line = text[i:text.index("\n", i)]
    # A DECLARATION IS ONE LINE ONLY WHEN ITS FIRST LINE CLOSES IT - a class with no body, a val, an exception.
    # Anything else (a body that opens, a parameter list that continues on the next line) is brace-matched. The
    # first version of this tested only for "{" and endswith("("), and a signature whose parameters ran over two
    # lines was lifted as a line with no body: the harness compiled against nothing and said so eight errors deep.
    # A val or a const is one line even when it ends in a string ("voice.json" ended the MARKER lift's first
    # attempt in the wrong place, and it swallowed two classes on the way to the next brace).
    if "{" in line:
        return block_from(i)
    if "=" in line and not line.rstrip().endswith("("):
        return line
    if line.rstrip().endswith(")"):
        return line
    # A PARAMETER LIST THAT RUNS OVER LINES IS STILL ONE DECLARATION (2027-01-01): read to its closing bracket, and take
    # a body only when one follows.
    if line.rstrip().endswith("("):
        return declaration_end(i)
    return block_from(i)


PARTS = [
    (r"^[ \t]*class FileInfo\(", "FileInfo"),
    (r"^[ \t]*class Voice\(", "Voice"),
    (r"^[ \t]*class Progress\(", "Progress"),
    (r"^[ \t]*private const val MARKER", "MARKER"),
    (r"^[ \t]*private val downloadsFlow", "downloadsFlow"),
    (r"^[ \t]*val downloads:", "downloads"),
    (r"^[ \t]*private val failuresFlow", "failuresFlow"),
    (r"^[ \t]*private val connections", "connections"),
    (r"^[ \t]*val failures:", "failures"),
    (r"^[ \t]*private fun root\(", "root"),
    (r"^[ \t]*private fun voicesDir\(", "voicesDir"),
    (r"^[ \t]*(?:private |internal )?fun voiceDir\(", "voiceDir"),
    (r"^[ \t]*private fun markerFile\(", "markerFile"),
    (r"^[ \t]*private suspend fun install\(", "install"),
    (r"^[ \t]*private suspend fun fetch\(", "fetch"),
    (r"^[ \t]*private suspend fun fetchFile\(", "fetchFile"),
    (r"^[ \t]*private fun answered\(", "answered"),
    (r"^[ \t]*fun failureKey\(", "failureKey"),
    (r"^[ \t]*private class OfflineException", "OfflineException"),
    (r"^[ \t]*private class NoRoomException", "NoRoomException"),
    (r"^[ \t]*private class HttpStatusException", "HttpStatusException"),
    (r"^[ \t]*private class ShortBodyException", "ShortBodyException"),
    (r"^[ \t]*private class BadFileException", "BadFileException"),
    # THE CATALOG VOICE'S ONE FILE (2027-01-01): a single .safetensors added by name, not a folder of four files.
    (r"^[ \t]*internal data class PhononCatalogVoice\(", "PhononCatalogVoice"),
    (r"^[ \t]*internal val phononJson", "phononJson"),
    (r"^[ \t]*internal fun parseCatalogVoices\(", "parseCatalogVoices"),
    (r"^[ \t]*internal data class PhononRow\(", "PhononRow"),
    (r"^[ \t]*internal fun voiceRows\(", "voiceRows"),
    (r"^[ \t]*internal fun voiceList\(", "voiceList"),
    (r"^[ \t]*internal fun phononKey\(", "phononKey"),
    (r"^[ \t]*internal (?:inline )?fun routeInApp\(", "routeInApp"),
    (r"^[ \t]*internal fun catalogFile\(", "catalogFile"),
    (r"^[ \t]*internal fun offeredModels\(", "offeredModels"),
    (r"^[ \t]*internal fun loadableKeys\(", "loadableKeys"),
    (r"^[ \t]*internal fun parseModels\(", "parseModels"),
    (r"^[ \t]*internal fun checkpointFor\(", "checkpointFor"),
    (r"^[ \t]*internal fun voiceFolder\(", "voiceFolder"),
    (r"^[ \t]*internal fun offerableRows\(", "offerableRows"),
    (r"^[ \t]*internal data class VoiceSource\(", "VoiceSource"),
    (r"^[ \t]*internal fun phononSources\(", "phononSources"),
    (r"^[ \t]*internal fun provenCheckpoints\(", "provenCheckpoints"),
    (r"^[ \t]*internal data class PhononModel\(", "PhononModel"),
    (r"^[ \t]*internal data class PhononTier\(", "PhononTier"),
    (r"^[ \t]*internal data class PhononEntry\(", "PhononEntry"),
    (r"^[ \t]*const val ENGINE =", "ENGINE"),
    (r"^[ \t]*const val ENGINE_NAME =", "ENGINE_NAME"),
    (r"^[ \t]*internal fun phononCheckpointOf\(", "phononCheckpointOf"),
    (r"^[ \t]*internal fun phononVoiceIdOf\(", "phononVoiceIdOf"),
    (r"^[ \t]*internal const val PHONON_KEY_SEP =", "PHONON_KEY_SEP"),
    (r"^[ \t]*internal fun localeLabel\(", "localeLabel"),
    (r"^[ \t]*internal fun phononLanguageOf\(", "phononLanguageOf"),
    (r"^[ \t]*internal fun modelSpoken\(", "modelSpoken"),
    (r"^[ \t]*internal fun sizeSpoken\(", "sizeSpoken"),
    (r"^[ \t]*internal fun licenceSpoken\(", "licenceSpoken"),
    (r"^[ \t]*internal fun catalogDir\(", "catalogDir"),
    (r"^[ \t]*internal suspend fun installCatalogVoice\(", "installCatalogVoice"),
]

body = "\n\n".join(lift(p, n).strip() for p, n in PARTS)
# THE ANNOTATION IS PART OF THE DECLARATION (2027-01-01). A lift starts at the line its pattern matches, and
# PhononCatalogVoice's pattern is the class line - one line BELOW its @Serializable. Without the annotation the class
# compiles and then has no serializer, which is how the harness failed with "unresolved reference 'serializer'" on a
# call that looks perfectly ordinary.
# The prepend happens BEFORE the visibility words are stripped, so it matches the declaration as the source writes it;
# matching the stripped form left "internal @Serializable" in place of an annotated class, and the lift then exposed an
# internal type from a public function.
body = body.replace("internal data class PhononCatalogVoice(", "@Serializable\ndata class PhononCatalogVoice(", 1)
# PhononRow carries no JSON: it is built in memory, so it is lifted WITHOUT an annotation - and the class below is
# lifted with its body, which is what gen.py's block reader needs to find.
body = body.replace("internal data class PhononRow(", "data class PhononRow(", 1)
# THE LADDER'S TWO CLASSES CARRY JSON TOO (2027-01-01), and for the same reason as PhononCatalogVoice: without the
# annotation they compile and then have no serializer.
body = body.replace("internal data class PhononModel(", "@Serializable\ndata class PhononModel(", 1)
body = body.replace("internal data class PhononTier(", "@Serializable\ndata class PhononTier(", 1)
# VoiceSource carries no JSON: it is built in memory, like PhononRow.
body = body.replace("internal data class VoiceSource(", "data class VoiceSource(", 1)
body = body.replace("internal data class PhononEntry(", "@Serializable\ndata class PhononEntry(", 1)
# The lifted code is a copy inside the harness's own object, so what was private to the app object is called
# from the driver's main() here. Only the visibility keyword goes; not one line of the code does.
# A TOP-LEVEL FUNCTION THAT NAMES THE OBJECT IT LIVES BESIDE (2027-01-01). phononSources is top-level and says
# PhononVoices.ENGINE_NAME, because inside the app an unqualified name there does not resolve (that shipped red). The
# lift puts the code INSIDE the harness's own object Phonon, where the same qualifier names an object that does not
# exist. The qualifier is the only thing that differs, so it is the only thing removed.
body = body.replace("PhononVoices.", "")
for a, b in (("private suspend fun", "suspend fun"), ("private fun", "fun"), ("private val", "val"),
             ("private class", "class"), ("private const val", "const val"),
             ("internal suspend fun", "suspend fun"), ("internal fun", "fun"), ("internal val", "val"),
             ("internal data class", "data class")):
    body = body.replace(a, b)

# THE BREAKS ARE MUTATIONS OF THE TRANSPORT, NEVER OF AN ASSERTION (2026-12-31). Each one is a defect this
# harness exists to catch, written as the smallest edit that puts the defect back:
#   noclean   a failed download keeps its half folder: a voice the screen has to explain, and 40 MB of it
#   nopart    bytes go straight to the file that is read later: a reader sees a half-written model
#   nohash    the sha256 is not compared: a damaged file installs and the engine fails later, somewhere else
#   nosize    a body cut short is accepted: the file is the right name and the wrong length
#   roomlate  the space is asked for after the first byte: the phone downloads 75 MB to then refuse it
#   offlinelate the link is checked after the folder exists and the first request is made
BREAKS = {
    "noclean": ("            if (keep) dir.listFiles()?.forEach { f -> if (f.name !in before) f.delete() } else dir.deleteRecursively()\n", ""),
    "nopart": ('val part = File(dest.parentFile, dest.name + ".part")', "val part = dest"),
    "nohash": (" || (expected.isNotEmpty() && !hash.equals(expected, ignoreCase = true))", ""),
    "nosize": ("if (size >= 0 && received < size) {", "if (false) {"),
    "roomlate": ("            if (!roomFor(ctx, total)) throw NoRoomException()\n", ""),
    "offlinelate": ("            if (!online(ctx)) throw OfflineException()\n", ""),
    # THE DEDUPE, BROKEN: the guard that makes a voice appear once is the line this removes.
    "nodedupe": ("        if (!seen.add(v.rowKey)) continue\n", ""),
}
neg = os.environ.get("EV_NEG", "")
if neg:
    if neg not in BREAKS:
        sys.exit("phononfiles: unknown EV_NEG " + neg + " (one of " + ", ".join(sorted(BREAKS)) + ")")
    old, new = BREAKS[neg]
    if old not in body:
        sys.exit("phononfiles: negative " + neg + ": the line it breaks is not in the lift: " + old)
    body = body.replace(old, new, 1)

IMPORTS = """@file:Suppress("UNUSED_PARAMETER", "UNUSED_VARIABLE", "unused", "UNREACHABLE_CODE")
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.DigestInputStream
import java.util.concurrent.ConcurrentHashMap
import java.security.MessageDigest
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import okio.ByteString.Companion.toByteString
import okio.Path.Companion.toOkioPath

"""

with open(out, "w", encoding="utf-8") as f:
    f.write(IMPORTS)
    d = open(driver, encoding="utf-8").read()
    f.write(d.replace("//PHN//", body))
