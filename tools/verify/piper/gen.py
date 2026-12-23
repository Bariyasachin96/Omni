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
    block(engine, r"^    private class Config\(json: JSONObject"),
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
    block(engine, r"^    private class StreamClock \{"),
    block(engine, r"^    private class Latent\("),
    block(engine, r"^    private fun decodeRange\("),
    block(engine, r"^    private fun decodeChunk\("),
    block(engine, r"^    private fun streamPiece\("),
    block(engine, r"^    private fun level\("),
]
m = re.search(r"^    @JvmStatic fun phonemeType\(config: JSONObject\): String =\n.*$", voices, re.M)
if not m:
    sys.exit("gen.py: PiperVoices.phonemeType not found")
phoneme_type = m.group(0)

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

# THE PINYIN FRONTEND IS NOT LIFTED (2026-12-23). phonemize gained a "pinyin" branch that reads the app's
# own phrase dictionary -- Pinyin.Phrases.load over an asset stream, cached in a private field -- and the
# lift emitted it as written. The object this script writes has never had that field, so the harness
# stopped compiling on `zhPhrases`: a lift break that says nothing about what the harness measures, which
# compares the eSpeak and text frontends only. The branch is replaced by a throw that names why, so a
# pinyin voice reaching this harness fails loudly instead of comparing nothing.
def drop_pinyin(text):
    start = text.find('if (config.phonemeType == "pinyin") {')
    if start < 0:
        return text, False
    end = text.find("\n        }\n", start)
    if end < 0:
        sys.exit("gen.py: the pinyin branch of phonemize has no closing brace where this shim expects one")
    return (text[:start] +
            'if (config.phonemeType == "pinyin") throw IllegalStateException("the pinyin frontend is not' +
            ' lifted: this harness compares the eSpeak and text frontends")\n' +
            text[end + len("\n        }\n"):]), True

pieces = [(drop_pinyin(p)[0] if "private fun phonemize(" in p else p) for p in pieces]
if not any("private fun phonemize(" in p and "zhPhrases" not in p and 'phonemeType == "pinyin"' in p
           for p in pieces):
    sys.exit("gen.py: the pinyin branch of phonemize is still lifted -- update this shim")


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
    # THE PINYIN FRONTEND IS NOT LIFTED (2026-12-23). A lifted function asks Pinyin.GROUP_END, the app's
    # const val of the characters that end a pinyin group. The harness compares the eSpeak and text
    # frontends, so the property is a stand-in that THROWS when read: it compiles, and a pinyin voice
    # reaching this harness fails loudly instead of being grouped by a made-up table.
    fh.write("""object Pinyin {
    // Stand-in, not the app's: see tools/verify/piper/gen.py (the pinyin frontend is not lifted).
    val GROUP_END: String get() = throw IllegalStateException("the pinyin frontend is not lifted: this harness compares the eSpeak and text frontends")
}

""")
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
    // With the app's own session options (sessionOptions, 4 threads): the
    // decoder keeps its working memory and gives it back at the last chunk of
    // the last piece, as PiperEngine.load and synthesize do (2026-12-02).
    fun streamedOf(encoder: String, decoder: String, float16: Boolean, configJson: String, text: String, chunkSizes: MutableList<Int>): List<FloatArray> {
        val config = Config(JSONObject(configJson))
        val voice = Loaded("harness", config, null, environment().createSession(encoder, sessionOptions(4)),
            environment().createSession(decoder, sessionOptions(4, keepWorkingMemory = true)), PiperVoices.SplitInfo(0f, float16), decoderKeepsMemory = true)
        val out = ArrayList<FloatArray>()
        val clock = StreamClock()
        val all = pieces(config, phonemize(Unit, config, text))
        for ((index, piece) in all.withIndex()) {
            val chunks = ArrayList<FloatArray>()
            streamPiece(voice, piece, config.lengthScale, Request(order = 0L), clock, -1L, index == all.lastIndex) { chunks.add(it); chunkSizes.add(it.size) }
            out.add(chunks.flatMap { it.asIterable() }.toFloatArray())
        }
        voice.close()
        return out
    }
    // Chunks of one stream through one voice, as synthesize hands them on.
    fun levelOf(peak: Float, vararg chunks: FloatArray): List<ShortArray> {
        val voice = Loaded("harness", Config(JSONObject().put("audio", JSONObject().put("sample_rate", 22050))), null, null, null, PiperVoices.SplitInfo(peak, false))
        return chunks.map { level(voice, it) }
    }
}
""")
print("gen.py: lifted PiperNative, sessionOptions, Config, Loaded, languageFlag, codePoints, mergeClusters, phonemize, ids, MAX_IDS, MAX_SENTENCE_IDS, pieces, splitLong, Tensors, inputsFor, speakerTensor, runStoppable, floatsOf, infer, STREAM_*, StreamClock, Latent, decodeRange, decodeChunk, streamPiece, level, phonemeType")
