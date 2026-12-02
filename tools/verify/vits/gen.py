#!/usr/bin/env python3
"""Lifts the app's own code a Ninada voice speaks with out of the real source
files into one Kotlin file for the desktop JVM: PiperEngine's sessionOptions,
Config, Loaded, piecesFor, Tensors, inputsFor, runStoppable, floatsOf, infer,
the streaming (StreamClock, Latent, decodeRange, decodeChunk, streamPiece) and
VitsVoices' Family and Spec. The sessions are made with the app's own options --
a Ninada decoder keeping its working memory between runs and giving it back on
a request's last chunk, as the app's. VitsText.kt and PiperSplit.kt are compiled as they
are. Only two lines are changed, and each is checked to be there: Piper's own
phonemes (eSpeak, not on this machine) are not reachable for a VITS voice, and
the noise can be set to 0 so both sides are deterministic.
Usage: gen.py <app src dir> <out.kt>"""
import os, re, sys

src_dir, out = sys.argv[1], sys.argv[2]
engine = open(src_dir + "/PiperEngine.kt", encoding="utf-8").read()
vits = open(src_dir + "/VitsVoices.kt", encoding="utf-8").read()

def block(text, header):
    m = re.search(header, text, re.M)
    if not m:
        sys.exit("gen.py: not found: " + header)
    i = text.index("{", m.start())
    depth, in_str, j = 0, False, i
    while j < len(text):
        c = text[j]
        if in_str:
            if c == "\\": j += 2; continue
            if c == '"': in_str = False
        elif c == '"': in_str = True
        elif c == "{": depth += 1
        elif c == "}":
            depth -= 1
            if depth == 0: return text[m.start():j + 1]
        j += 1
    sys.exit("gen.py: unbalanced: " + header)

def line(text, header):
    m = re.search(header + r".*$", text, re.M)
    if not m: sys.exit("gen.py: not found: " + header)
    return m.group(0)

def lines_from(text, header, count):
    ls = text.split("\n")
    for i, l in enumerate(ls):
        if re.match(header, l): return "\n".join(ls[i:i + count])
    sys.exit("gen.py: not found: " + header)

def replace_once(s, old, new, what):
    if s.count(old) != 1: sys.exit("gen.py: expected one '%s' (%s), found %d" % (old, what, s.count(old)))
    return s.replace(old, new)

config = block(engine, r"^    private class Config\(json: JSONObject")
config = replace_once(config, "val noiseScale: Float = when (vits?.family) {", "val noiseScale: Float = if (Harness.zeroNoise) 0f else when (vits?.family) {", "noise")
config = replace_once(config, "val noiseW: Float = when (vits?.family) {", "val noiseW: Float = if (Harness.zeroNoise) 0f else when (vits?.family) {", "noise_w")
config = config.replace("keys.next()", "(keys.next() as String)")
pieces_for = block(engine, r"^    private fun piecesFor\(")
pieces_for = replace_once(pieces_for, "?: return pieces(config, phonemize(ctx, config, text))", "?: throw IllegalStateException(\"not a VITS voice\")", "piper path")

parts = [
    block(engine, r"^    private fun sessionOptions\("),
    config,
    block(engine, r"^    private class Loaded\("),
    pieces_for,
    block(engine, r"^    private class Tensors : "),
    block(engine, r"^    private fun inputsFor\("),
    lines_from(engine, r"^    private fun speakerTensor\(", 2),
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
]
consts = "\n".join(line(vits, r"^    const val %s = " % n) for n in ("NINADA_ENGINE", "NINADA_NAME"))
family = block(vits, r"^    enum class Family\(")
spec = line(vits, r"^    class Spec\(")

neg = os.environ.get("EV_NEG", "")
body = "\n\n".join(parts)
if neg == "noswap":       # Ninada's scales in Piper's order
    body = replace_once(body, "floatArrayOf(scales[1], scales[0], scales[2])", "floatArrayOf(scales[0], scales[1], scales[2])", "neg")
elif neg == "nocontext":  # no context around a streamed chunk
    body = re.sub(r"private const val STREAM_CONTEXT_FRAMES = \d+", "private const val STREAM_CONTEXT_FRAMES = 0", body)
elif neg == "givebackall": # the kept memory given back on every run, the encoder's too (no arena there)
    body = replace_once(body, "runStoppable(encoder, inputsFor(config, ids, floatArrayOf(config.noiseScale, lengthScale, config.noiseW), made, speaker), order)",
                        "runStoppable(encoder, inputsFor(config, ids, floatArrayOf(config.noiseScale, lengthScale, config.noiseW), made, speaker), order, true)", "neg")
# (the text negatives break VitsText.kt itself: run.sh applies them)

with open(out, "w", encoding="utf-8") as fh:
    fh.write("""// GENERATED by tools/verify/vits/gen.py from the app's sources -- do not edit.
package com.sachinbaria.easyvoice
import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.nio.ShortBuffer
import org.json.JSONObject

typealias Context = Any
object Harness { @JvmStatic var zeroNoise = false; @JvmStatic val keepDecoderMemory = System.getenv("EV_NEG") != "nokeep" }
object PiperVoices {
    fun phonemeType(config: JSONObject): String = "espeak"
    class SplitInfo(val peak: Float, val float16: Boolean)
}
object VitsVoices {
""" + consts + "\n" + family + "\n" + spec + """
}

object PiperEngine {
    private val runLock = Any()
    private var currentRun: OrtSession.RunOptions? = null
    private var currentRunOrder = Long.MIN_VALUE
    private fun stopped(order: Long) = false
    private val env: OrtEnvironment by lazy { OrtEnvironment.getEnvironment() }
    private fun environment(): OrtEnvironment = env

""" + body + """

    // ----- the harness's ways in ---------------------------------------------
    // The app's own options (sessionOptions), 4 threads: the decoder keeps its
    // working memory as a Ninada voice's does (EV_NEG=nokeep: it does not, while
    // the voice still says it does -- ONNX Runtime must refuse the give-back).
    private fun options(keep: Boolean = false): OrtSession.SessionOptions = sessionOptions(4, keep)
    fun noiseOf(spec: VitsVoices.Spec): FloatArray { val c = Config(JSONObject(), spec); return floatArrayOf(c.noiseScale, c.lengthScale, c.noiseW) }
    fun piecesOf(spec: VitsVoices.Spec, text: String): List<LongArray> = piecesFor(Unit, Config(JSONObject(), spec), text)
    class Voice(val whole: OrtSession, val splitHandle: Any, val wholeHandle: Any)
    fun open(model: String, encoder: String, decoder: String, float16: Boolean, spec: VitsVoices.Spec): Voice {
        val config = Config(JSONObject(), spec)
        val whole = environment().createSession(model, options())
        return Voice(whole, Loaded("split", config, null, environment().createSession(encoder, options()),
            environment().createSession(decoder, options(Harness.keepDecoderMemory)), PiperVoices.SplitInfo(0f, float16), true),
            Loaded("whole", config, whole))
    }
    // The whole model's raw sound, as infer runs it (its inputs, unscaled).
    private val Voice.split: Loaded get() = splitHandle as Loaded
    private val Voice.wholeVoice: Loaded get() = wholeHandle as Loaded
    fun wholeOf(v: Voice, ids: LongArray): FloatArray {
        val config = v.wholeVoice.config
        return Tensors().use { made -> runStoppable(v.whole, inputsFor(config, ids, floatArrayOf(config.noiseScale, config.lengthScale, config.noiseW), made), 0L).use { floatsOf(it) } }
    }
    fun inferOf(v: Voice, ids: LongArray): ShortArray = infer(v.wholeVoice, ids, v.wholeVoice.config.lengthScale, 0L)
    // A split voice's piece as the app speaks it: streamPiece, chunk by chunk.
    class Streamed(val sound: FloatArray, val chunks: List<Int>, val firstMs: Double)
    fun streamedOf(v: Voice, ids: LongArray): Streamed {
        val chunks = ArrayList<FloatArray>()
        val t0 = System.nanoTime()
        var first = -1.0
        streamPiece(v.split, ids, v.split.config.lengthScale, 0L, StreamClock(), -1L, true) {
            if (first < 0) first = (System.nanoTime() - t0) / 1e6
            chunks.add(it)
        }
        val all = FloatArray(chunks.sumOf { it.size })
        var at = 0
        for (c in chunks) { System.arraycopy(c, 0, all, at, c.size); at += c.size }
        return Streamed(all, chunks.map { it.size }, first)
    }
}
""")
print("gen.py: lifted sessionOptions, Config (noise switchable), Loaded, piecesFor, Tensors, inputsFor, speakerTensor, runStoppable, floatsOf, infer, STREAM_*, StreamClock, Latent, decodeRange, decodeChunk, streamPiece, VitsVoices.Family, VitsVoices.Spec")
