#!/usr/bin/env python3
"""Lifts the app's own Piper code -- PiperNative, PiperEngine's Config, Loaded,
phonemize, ids, infer and the helpers they call, PiperVoices.phonemeType -- out
of the real source files into one Kotlin file that runs on the desktop JVM, with
stand-ins only for what touches Android (the Context, eSpeak's data being
unpacked, stop and the shared environment). Usage: gen.py <app src dir> <out.kt>"""
import os, re, sys

src_dir, out = sys.argv[1], sys.argv[2]
engine = open(src_dir + "/PiperEngine.kt", encoding="utf-8").read()
voices = open(src_dir + "/PiperVoices.kt", encoding="utf-8").read()

# WHICH JSON SHAPE THE APP'S Config TAKES (2026-12-28). The stand-ins below build a config out of a JSON string for the
# harness to call the lifted code with, and how they do that depends on the APP, not on the harness: org.json's
# `Config(JSONObject(text))` on the tree that reads JSON by hand, or a decode through the app's own `piperJson` on the
# tree that moved to kotlinx-serialization. Asked of the app's own sources rather than passed as a flag, so the two
# trees need no different command and a tree in between is not a third case nobody wrote down. The literal is DECODED
# rather than constructed, so this file never has to know the model's constructor or the order of its fields.
if "piperJson" in voices or "PiperConfigJson" in engine:
    CONFIG_FROM = "piperJson.decodeFromString(PiperConfigJson.serializer(), configJson)"
    CONFIG_LITERAL = 'piperJson.decodeFromString(PiperConfigJson.serializer(), """{"audio":{"sample_rate":22050}}""")'
else:
    CONFIG_FROM = "JSONObject(configJson)"
    CONFIG_LITERAL = 'JSONObject().put("audio", JSONObject().put("sample_rate", 22050))'


def block(text, header):
    """The declaration starting at `header` (a regex), braces matched."""
    m = re.search(header, text, re.M)
    if not m:
        sys.exit("gen.py: not found: " + header)
    i = text.index("{", m.end() - 1) if text[m.end() - 1] != "{" else m.end() - 1
    depth = 0
    in_str = False
    j = i
    while j < len(text):
        c = text[j]
        if in_str:
            if c == "\\":
                j += 2
                continue
            if c == '"':
                in_str = False
        elif c == '"':
            in_str = True
        elif c == "{":
            depth += 1
        elif c == "}":
            depth -= 1
            if depth == 0:
                return text[m.start():j + 1]
        j += 1
    sys.exit("gen.py: unbalanced: " + header)

def line(text, header):
    m = re.search(header + r".*$", text, re.M)
    if not m:
        sys.exit("gen.py: not found: " + header)
    return m.group(0)

native = block(engine, r"^object PiperNative \{")
if 'System.loadLibrary("easyvoicepiper")' not in native:
    sys.exit("gen.py: PiperNative no longer loads easyvoicepiper")
native = native.replace('System.loadLibrary("easyvoicepiper")', 'System.load(System.getProperty("piper.lib"))')

pieces = [
    block(engine, r"^    private fun sessionOptions\("),
    # THE APP'S OWN THREAD RULE, LIFTED, NOT RESTATED (2026-12-29). The harness used to speak on a literal
    # sessionOptions(4) while the app speaks on speakingThreads() = availableProcessors().coerceIn(1, 4), so on a
    # runner whose cores and quota disagree the harness tested a thread count the app would never use, and the
    # streamed residual was decided by the machine. Lifting the function keeps one rule in the tree, in the app's
    # own code, and gen.py stops with "not found" the day the app moves it.
    line(engine, r"^    private fun speakingThreads\(\)"),
    # MATCHED ON THE DECLARATION, NOT ON ITS PARAMETER TYPE (2026-12-28). This read
    # `private class Config\(json: JSONObject` and stopped with "not found" the moment the app moved that class onto a
    # kotlinx model (`private class Config(json: PiperConfigJson)`), which took the whole piper harness red on
    # instinct/platform-json while the app compiled. The lift copies the class body; it does not care what the parameter
    # type is called, so it should not name it. The declaration is what this needs to find.
    block(engine, r"^    private class Config\b"),
    block(engine, r"^    private class Loaded\("),
    line(engine, r"^    private val languageFlag = "),
    block(engine, r"^    private fun codePoints\("),
    block(engine, r"^    private fun mergeClusters\("),
    block(engine, r"^    private fun phonemize\("),
    block(engine, r"^    private fun ids\("),
    line(engine, r"^    private const val MAX_IDS = "),
    line(engine, r"^    private const val MAX_SENTENCE_IDS = "),
    block(engine, r"^    private fun pieces\("),
    block(engine, r"^    private fun splitLong\("),
    block(engine, r"^    private class Tensors : "),
    block(engine, r"^    private fun inputsFor\("),
    "\n".join(engine.split("\n")[i] for i in range(len(engine.split("\n"))) if engine.split("\n")[i].startswith("    private fun speakerTensor(") or (i > 0 and engine.split("\n")[i - 1].startswith("    private fun speakerTensor("))),
    block(engine, r"^    private fun runStoppable\("),
    block(engine, r"^    private fun floatsOf\("),
    block(engine, r"^    private fun infer\("),
    line(engine, r"^    private const val STREAM_CONTEXT_FRAMES = "),
    line(engine, r"^    private const val STREAM_FIRST_CHUNK_FRAMES = "),
    line(engine, r"^    private const val STREAM_MIN_CHUNK_FRAMES = "),
    line(engine, r"^    private const val STREAM_MAX_CHUNK_FRAMES = "),
    line(engine, r"^    private const val STREAM_BUFFER_SHARE = "),
    line(engine, r"^    private const val STREAM_KEEP_UP = "),
    line(engine, r"^    private const val STREAM_IN_TIME_SHARE = "),
    line(engine, r"^    private const val STREAM_GAP_SECONDS = "),
    block(engine, r"^    private class StreamClock[ ({]"),
    block(engine, r"^    private class Latent\("),
    block(engine, r"^    private fun decodeRange\("),
    block(engine, r"^    private fun decodeChunk\("),
    block(engine, r"^    private fun streamPiece\("),
    block(engine, r"^    private fun level\("),
]
# AND THIS ONE TOO (2026-12-28): it read `phonemeType\(config: JSONObject\)` and stopped with "not found" on the tree
# that moved the config to a kotlinx model (`phonemeType(config: PiperConfigJson)`). Same rule as Config above - the
# parameter type is the app's business, the lift only needs the function - so the type is not named here either.
m = re.search(r"^    @JvmStatic fun phonemeType\(.*\): String =", voices, re.M)
if not m:
    sys.exit("gen.py: PiperVoices.phonemeType not found (looked for `@JvmStatic fun phonemeType(...): String =`)")
# THE BODY IS ON THE NEXT LINE ON ONE TREE AND ON THE SAME LINE ON THE OTHER (2026-12-28). org.json's form writes
# `= ` and puts the expression below; the kotlinx form writes `= config.phonemeType ?: "espeak"` on the line itself.
# Both are lifted whole; only a signature that ends in `=` needs the line after it.
_end = voices.index("\n", m.end())
phoneme_type = voices[m.start():_end]
if phoneme_type.rstrip().endswith("="):
    phoneme_type += "\n" + voices[_end + 1:voices.index("\n", _end + 1)]

# The desktop org.json jar (Android's own code, 2013) declares keys() as a raw
# Iterator; Android's android.jar types it Iterator<String>.
pieces = [p.replace("keys.next()", "(keys.next() as String)") for p in pieces]

# THE TEXT RULES ARE NOT PART OF THIS COMPARISON (2026-12-22). PiperEngine's
# phonemize now hands eSpeak NG the text with PiperText's rules applied --
# abbreviations expanded, dates written out, ₹ as rupees, the Hindi decimal as
# दशमलव -- and Piper's own phonemizer does not. Section 1 compares OUR phonemes
# with PIPER's on the same text, so the lifted phonemize uses the text as it
# comes; the rules themselves are proven by tools/verify/speechtext, whose cases
# include "Dr. Sharma" and "₹100" from texts.py below. A drift here is fatal:
# the day the line moves, this harness would compare our text with their text.
if not any("private fun phonemize(" in p for p in pieces):
    sys.exit("gen.py: phonemize not lifted")
pieces = [p.replace("PiperText.prepare(spoken, localeOfVoice(key, config))", "spoken")
          if "private fun phonemize(" in p else p for p in pieces]
if not any("private fun phonemize(" in p and "PiperText.prepare" not in p for p in pieces):
    sys.exit("gen.py: phonemize no longer calls PiperText.prepare -- update this lift")

# THE PINYIN VOICES' OWN FRONTEND IS NOT LIFTED (2026-12-23). phonemize grew a third frontend for
# phoneme_type "pinyin" (zh_CN-chaowen, zh_CN-xiao_ya): Pinyin.tokens over a phrase dictionary read
# from the APK's assets, which needs pinyin4j and an InputStream. run.sh compares the "espeak" and
# "text" voices only, and Piper's own frontend for pinyin (phonemize_chinese.py, g2pW and
# unicode-rbnf) is a different algorithm, so there is nothing here to compare them against. The
# branch is replaced with a throw, so a pinyin voice reaching this harness fails loudly instead of
# silently comparing two different frontends; the checks below turn the day this branch moves into
# a gen.py failure instead of a compile error three steps later.
pinyin = open(src_dir + "/Pinyin.kt", encoding="utf-8").read()
# The one thing ids() needs from Pinyin.kt: which phonemes end a group. It is a plain String
# constant, so it is lifted from the app's declaration rather than restated.
GROUP_END = line(pinyin, r"^    const val GROUP_END = ")


def without_pinyin_frontend(piece):
    needle = '        if (config.phonemeType == "pinyin") {'
    at = piece.find(needle)
    if at < 0:
        sys.exit("gen.py: phonemize has no pinyin branch any more -- update this lift")
    if "Pinyin.tokens(text, phrases)" not in piece[at:]:
        sys.exit("gen.py: the pinyin branch no longer calls Pinyin.tokens -- update this lift")
    depth, j = 0, piece.index("{", at)
    while j < len(piece):
        if piece[j] == "{":
            depth += 1
        elif piece[j] == "}":
            depth -= 1
            if depth == 0:
                break
        j += 1
    else:
        sys.exit("gen.py: unbalanced pinyin branch")
    return piece[:at] + (
        '        if (config.phonemeType == "pinyin") throw IllegalStateException(\n'
        '            "piper harness: the pinyin frontend (Pinyin.kt) is not lifted into this harness; '
        'it compares the eSpeak and text voices only")\n'
    ) + piece[j + 1:]


pieces = [without_pinyin_frontend(p) if "private fun phonemize(" in p else p for p in pieces]
if any("zhPhrases" in p or "Pinyin.Phrases" in p or "Pinyin.tokens" in p for p in pieces):
    sys.exit("gen.py: the lift still calls the pinyin frontend -- update this lift")


# THE HEBREW VOICE'S FRONTEND IS NOT LIFTED EITHER (2026-12-26). phonemize grew a fourth frontend for
# phoneme_type "hebrew" (he_IL-saspeech-medium): Nakdimon, a 21.3 MB ONNX model run through ONNX Runtime, and
# then HebrewRules. run.sh compares the "espeak" and "text" voices only, and Piper's own Hebrew frontend is a
# Python module that brings its own copy of that model, so there is nothing here to compare ours against - the
# comparison is tools/verify/hebrew's, which compiles the real files and runs the real model. The branch is
# replaced with a throw so a Hebrew voice reaching this harness fails loudly instead of comparing two different
# frontends, and the check below turns the day this branch moves into a gen.py failure rather than a compile
# error three steps later.
def without_hebrew_frontend(piece):
    needle = '        if (config.phonemeType == "hebrew") {'
    at = piece.find(needle)
    if at < 0:
        sys.exit("gen.py: phonemize has no hebrew branch any more -- update this lift")
    if "HebrewFrontend.sentences(text, session, environment())" not in piece[at:]:
        sys.exit("gen.py: the hebrew branch no longer calls HebrewFrontend.sentences -- update this lift")
    depth, j = 0, piece.index("{", at)
    while j < len(piece):
        if piece[j] == "{":
            depth += 1
        elif piece[j] == "}":
            depth -= 1
            if depth == 0:
                break
        j += 1
    else:
        sys.exit("gen.py: unbalanced hebrew branch")
    return piece[:at] + (
        '        if (config.phonemeType == "hebrew") throw IllegalStateException(\n'
        '            "piper harness: the Hebrew frontend (Nakdimon and HebrewRules.kt) is not lifted into this harness; '
        'it compares the eSpeak and text voices only -- tools/verify/hebrew is where the Hebrew voice is measured")\n'
    ) + piece[j + 1:]


pieces = [without_hebrew_frontend(p) if "private fun phonemize(" in p else p for p in pieces]
if any("HebrewFrontend." in p or "Nakdimon.file(" in p or "nakdimon(" in p for p in pieces):
    sys.exit("gen.py: the lift still calls the hebrew frontend -- update this lift")


# THE STAND-IN'S SHAPE COMES FROM THE APP'S OWN Request (2026-12-23). It used to be
# `class Request(val order: Long)`, and the day the producer's change made the lifted code read
# request.id, the harness stopped compiling for a reason that had nothing to do with what it measures.
# The properties are read out of the app's own declaration, keeping the ones whose types are plain Kotlin:
# the Android ones (AudioAttributes, UtteranceProgressListener) cannot be named in this file, and the lifted
# code does not read them. Nothing here constructs a Request, so a property the lift never uses costs
# nothing, and a property the app adds is here the next time this runs.
def request_fields(src_dir):
    text = open(os.path.join(src_dir, "PiperEngine.kt"), encoding="utf-8").read()
    i = text.index("class Request(")
    j = text.index("\n    )", i)
    body = text[i:j]
    # Every property gets a default, because the harness's own way in constructs a Request with only the
    # order (`Request(order = 0L)`): a stand-in whose properties are all required turned that one call site
    # into a compile error the day this stopped being `class Request(val order: Long)`.
    defaults = {"String": '""', "Long": "0L", "Int": "0", "Float": "0f", "Boolean": "false", "Double": "0.0"}
    out = []
    for m in re.finditer(r"(?:override\s+)?val\s+(\w+)\s*:\s*([A-Za-z0-9_.]+)", body):
        if m.group(2) in defaults:
            out.append("val %s: %s = %s" % (m.group(1), m.group(2), defaults[m.group(2)]))
    if not out:
        sys.exit("gen.py: no plain-typed property found in the app's Request")
    return ", ".join(out)

# THE STAGE RECORD IS LIFTED TOO (2026-12-27, harness compile #618). The latency lane made streamPiece take a
# `stage: Stages` and record into it, so the lifted streamPiece no longer compiled alone: the generated Harness.kt
# named Stages, encoderNs, firstChunkNs and eight more fields that live in a declaration this file did not lift.
# LIFTING IT BY HEADER RATHER THAN STUBBING IT is what keeps the lift honest - a stub would compile while the app's
# field names moved underneath it, and the harness would go on measuring nothing. If the app renames or removes the
# class, block() exits "gen.py: not found: ... class Stages" and the build names gen.py, which is the loud failure.
STAGES_DECL = block(engine, r"^    class Stages \{")

# AND THE PARAMETER THE CALL SITE GIVES IS CHECKED, NOT ASSUMED (2026-12-27). Without this, the day the app moves
# streamPiece's parameters again the failure arrives as a Kotlin error inside /tmp/tmp.XXXX/Harness.kt - a temp file
# that names neither this generator nor the app line that moved, which is the "message describing the instrument"
# problem this repository has spent the day deleting. Here it stops before the harness is built and says what moved.
_STREAM_PIECE_SIG = block(engine, r"^    private fun streamPiece\(").split("\n", 1)[0]
if "stage: Stages" not in _STREAM_PIECE_SIG:
    sys.exit("gen.py: streamPiece no longer takes `stage: Stages`; the harness's streamedOf passes one, so the app "
             "moved and this file must follow it: " + _STREAM_PIECE_SIG.strip())

REQUEST_FIELDS = request_fields(src_dir)

with open(out, "w", encoding="utf-8") as fh:
    fh.write("""// GENERATED by tools/verify/piper/gen.py from the app's sources -- do not edit.
package com.sachinbaria.easyvoice
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.OnnxJavaType
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.nio.ShortBuffer
import java.text.Normalizer
import org.json.JSONObject

typealias Context = Any

""")
    fh.write(native + "\n\n")
    fh.write("object PiperVoices {\n" + phoneme_type + "\n    class SplitInfo(val peak: Float, val float16: Boolean)\n}\n\n")
    fh.write("object Pinyin {\n" + GROUP_END + "\n}\n\n")
    fh.write("object PiperEngine {\n")
    fh.write("""    // Stand-ins: eSpeak NG is started by the harness, nothing is stopped, one
    // environment.
    private var espeakVoiceSet: String? = null
    private fun ensureEspeak(ctx: Context): Boolean = true
    private val runLock = Any()
    private var currentRun: OrtSession.RunOptions? = null
    private var currentRunOrder = Long.MIN_VALUE
    private fun stopped(order: Long) = false
    // Since the one speak pipeline (2026-12-08) a run carries its request, not
    // only its order: the harness's request is never stopped nor taken back.
    class Request(__REQUEST_FIELDS__)
    private var currentRunRequest: Request? = null
    private fun dead(request: Request) = false
    private val env: OrtEnvironment by lazy { OrtEnvironment.getEnvironment() }
    private fun environment(): OrtEnvironment = env
""".replace("__REQUEST_FIELDS__", REQUEST_FIELDS))
    fh.write("\n" + STAGES_DECL + "\n")
    for p in pieces:
        fh.write("\n" + p + "\n")
    fh.write("""
    // The harness's ways in.
    fun phonemesOf(configJson: String, text: String): List<List<String>> = phonemize(Unit, Config(JSONObject(configJson)), text)
    fun piecesOf(configJson: String, text: String): List<LongArray> {
        val config = Config(JSONObject(configJson))
        return pieces(config, phonemize(Unit, config, text))
    }
    fun audioOf(model: String, configJson: String, text: String): List<ShortArray> {
        val config = Config(JSONObject(configJson))
        val session = environment().createSession(model, OrtSession.SessionOptions())
        val voice = Loaded("harness", config, session)
        val out = ArrayList<ShortArray>()
        for (piece in pieces(config, phonemize(Unit, config, text))) out.add(infer(voice, piece, config.lengthScale, Request(order = 0L)))
        session.close()
        return out
    }
    // The whole model's raw sound per piece (no scaling), and a split voice's
    // streamed raw sound per piece (its chunks joined), as the app makes them.
    fun rawOf(model: String, configJson: String, text: String): List<FloatArray> {
        val config = Config(JSONObject(configJson))
        val session = environment().createSession(model, OrtSession.SessionOptions())
        val out = ArrayList<FloatArray>()
        for (piece in pieces(config, phonemize(Unit, config, text))) {
            out.add(Tensors().use { made -> runStoppable(session, inputsFor(config, piece, floatArrayOf(config.noiseScale, config.lengthScale, config.noiseW), made), Request(order = 0L)).use { floatsOf(it) } })
        }
        session.close()
        return out
    }
    // With the app's own session options on the app's own thread count (sessionOptions(speakingThreads()), not
    // the literal 4 this file used to pass): the decoder keeps its working memory and gives it back at the last
    // chunk of the last piece, as PiperEngine.load and synthesize do (2026-12-02, threads 2026-12-29).
    fun streamedOf(encoder: String, decoder: String, float16: Boolean, configJson: String, text: String, chunkSizes: MutableList<Int>): List<FloatArray> {
        val config = Config(JSONObject(configJson))
        val voice = Loaded("harness", config, null, environment().createSession(encoder, sessionOptions(speakingThreads())),
            environment().createSession(decoder, sessionOptions(speakingThreads(), keepWorkingMemory = true)), PiperVoices.SplitInfo(0f, float16), decoderKeepsMemory = true)
        val out = ArrayList<FloatArray>()
        val clock = StreamClock()
        val all = pieces(config, phonemize(Unit, config, text))
        for ((index, piece) in all.withIndex()) {
            val chunks = ArrayList<FloatArray>()
            // THE CALL SITE MOVED WITH THE FUNCTION (2026-12-27, harness compile #618): streamPiece gained `stage: Stages`
            // before the trailing deliver lambda, so the lifted copy took one more parameter than this call gave it. A
            // fresh record per piece is passed and dropped - this harness measures Piper parity, not the app's stage
            // timings, and passing Stages() keeps the two signatures in step without this file having an opinion about
            // what the record is for.
            streamPiece(voice, piece, config.lengthScale, Request(order = 0L), clock, -1L, index == all.lastIndex, Stages()) { chunks.add(it); chunkSizes.add(it.size) }
            out.add(chunks.flatMap { it.asIterable() }.toFloatArray())
        }
        voice.close()
        return out
    }
    // The thread count the app speaks on, for the two callers that have to know it: this file's own streamedOf
    // (through speakingThreads, above) and Main.kt, which prints it and hands it to ref.py so the reference runs on
    // the same count instead of on whatever ONNX Runtime picks for the machine (2026-12-29).
    fun speakingThreadsOf(): Int = speakingThreads()
    // Chunks of one stream through one voice, as synthesize hands them on.
    fun levelOf(peak: Float, vararg chunks: FloatArray): List<ShortArray> {
        val voice = Loaded("harness", Config(JSONObject().put("audio", JSONObject().put("sample_rate", 22050))), null, null, null, PiperVoices.SplitInfo(peak, false))
        return chunks.map { level(voice, it) }
    }
}
""")
# THE STAND-INS' CONFIG, IN THE SHAPE THIS APP HAS (2026-12-28). Rewritten after the file is written, so the text above
# reads as one stand-in rather than four conditionals with a branch each.
with open(out, encoding="utf-8") as fh:
    _text = fh.read()
_text = _text.replace("Config(JSONObject(configJson))", "Config(" + CONFIG_FROM + ")")
_text = _text.replace('Config(JSONObject().put("audio", JSONObject().put("sample_rate", 22050)))', "Config(" + CONFIG_LITERAL + ")")
# A FIXED CHUNK PLAN, BECAUSE THE PLAN WAS THE THING THAT MOVED (2026-12-29). The app's StreamClock sizes each next
# chunk from System.nanoTime() against the voice's measured decode speed, which is right for a phone playing audio and
# wrong for a comparison: the chunk boundaries - and so the streamed residual - depend on how fast the machine is. Two
# runs of the same model on the same inputs, same 21 pieces, same 4,195,328 samples, read 4.74e-06 and 0.000566. The
# harness's subject is the sound the chunked path makes, not the sizing policy, so the plan is pinned to the largest
# chunk the app allows: fewest seams, so the residual measures the decode path rather than the seam count, and the same
# comparison on every machine. What this stops measuring is the adaptive sizing itself - it is exercised on a device,
# not here, and a test that changes its own inputs is worse than a test that measures less.
_PINNED = re.compile(r"        fun nextFrames\(remaining: Int\): Int \{.*?\n        \}\n", re.S)
_PLAN = """        fun nextFrames(remaining: Int): Int = minOf(STREAM_MAX_CHUNK_FRAMES, remaining)
"""
_text, _n = _PINNED.subn(_PLAN, _text)
if _n != 1:
    sys.exit("gen.py: StreamClock.nextFrames not found exactly once in the lifted text (found %d); the plan cannot be "
             "pinned, and a timing-dependent plan is a comparison that moves with the machine" % _n)

with open(out, "w", encoding="utf-8") as fh:
    fh.write(_text)

print("gen.py: lifted PiperNative, sessionOptions, speakingThreads, Config, Loaded, languageFlag, codePoints, mergeClusters, phonemize, ids, MAX_IDS, MAX_SENTENCE_IDS, pieces, splitLong, Tensors, inputsFor, speakerTensor, runStoppable, floatsOf, infer, STREAM_*, StreamClock, Latent, decodeRange, decodeChunk, streamPiece, level, Stages, phonemeType, Pinyin.GROUP_END (the pinyin and hebrew frontends themselves are not lifted)")
