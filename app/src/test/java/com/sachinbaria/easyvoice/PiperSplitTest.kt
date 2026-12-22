package com.sachinbaria.easyvoice

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

// THE VOICE CUT, ON A MODEL THIS TEST BUILDS ITSELF.
//
// PiperSplit is the one piece of the Piper path that touches nothing but the
// model file's own bytes: it reads an ONNX protobuf, finds the tensor that
// feeds the decoder's first convolution (dec.conv_pre), and writes the encoder
// (phonemes -> the latent "z") and the decoder ("z" -> sound) as two models.
// Every claim in its header -- which nodes each part keeps, which initializers,
// that the latent is named "z" in both, that the decoder still reads sid -- is
// checked here against a model whose graph this test wrote, so a change in the
// cut shows up as a failing test rather than as a voice that speaks its first
// word late (or not at all).
//
// The negative cases are the interesting half: PiperEngine only splits a voice
// it can check, and a model that is NOT a Piper voice must throw here instead
// of producing two parts that do not run.
//
// Pure JVM: no Android, no ONNX Runtime, no native library. The model is bytes,
// so the test builds one, splits it, and reads both parts back.
class PiperSplitTest {

    @get:Rule
    val tmp = TemporaryFolder()

    // ---- what a Piper export looks like, built by hand --------------------

    /** The graph every test starts from: two encoder nodes, the decoder's first
     *  convolution, and the sound. `channels` is what the latent carries. */
    private fun piperModel(
        channels: Long = 16,
        weightType: Int = 1,
        decoderReads: String = "latent",
        dropGraph: Boolean = false,
        dropOutputs: Boolean = false,
        sparseInitializers: Boolean = false,
    ): ByteArray = model(
        nodes = listOf(
            node(listOf("x_padded", "enc.conv.weight"), listOf("enc_out"), "/enc/conv", "Conv"),
            node(listOf("enc_out", "enc.proj.weight"), listOf("latent_raw"), "/enc/proj", "MatMul"),
            node(listOf("latent_raw"), listOf("latent"), "/enc/squeeze", "Squeeze"),
            node(listOf(decoderReads, "dec.conv_pre.weight"), listOf("dec_out"), "/dec/conv_pre", "Conv"),
            node(listOf("dec_out", "prelu.w"), listOf("audio"), "/dec/prelu", "PRelu"),
        ),
        initializers = listOf(
            tensor("enc.conv.weight", listOf(64, 4, 8)),
            tensor("enc.proj.weight", listOf(16, 64)),
            tensor("dec.conv_pre.weight", listOf(3, channels, 8), weightType),
            tensor("prelu.w", listOf(1)),
        ),
        inputs = listOf("x_padded", "sid"),
        outputs = listOf("audio"),
        dropGraph = dropGraph,
        dropOutputs = dropOutputs,
        sparseInitializers = sparseInitializers,
    )

    private fun splitOf(model: ByteArray): Pair<PiperSplit.Result, Pair<ByteArray, ByteArray>> {
        val modelFile = tmp.newFile()
        modelFile.writeBytes(model)
        val encoder = File(tmp.root, "encoder.onnx")
        val decoder = File(tmp.root, "decoder.onnx")
        val result = PiperSplit.split(modelFile, encoder, decoder)
        assertTrue("the encoder was written", encoder.isFile && encoder.length() > 0)
        assertTrue("the decoder was written", decoder.isFile && decoder.length() > 0)
        assertNull("no .part file is left behind", File(tmp.root, "encoder.onnx.part").takeIf { it.exists() })
        return result to (encoder.readBytes() to decoder.readBytes())
    }

    // ---- the cut itself ---------------------------------------------------

    @Test
    fun theLatentIsTheTensorFeedingTheDecodersFirstConvolution() {
        val (result, _) = splitOf(piperModel())
        assertEquals("latent", result.latent)
        assertEquals(16L, result.channels)
        assertFalse("float32 weights are not float16", result.float16)
    }

    @Test
    fun float16WeightsAreReportedAsSuch() {
        val (result, _) = splitOf(piperModel(weightType = 10))
        assertTrue("data_type 10 is FLOAT16", result.float16)
    }

    @Test
    fun theEncoderKeepsWhatMakesTheLatentAndNothingElse() {
        val (_, parts) = splitOf(piperModel())
        val encoder = ModelGraph.of(parts.first)
        assertEquals(listOf("Conv", "MatMul", "Squeeze"), encoder.nodeOps)
        assertEquals("the encoder ends in the latent", listOf("z"), encoder.outputNames)
        assertTrue("the phonemes are still its input", "x_padded" in encoder.inputNames)
        assertFalse("the decoder's convolution is not in the encoder", "/dec/conv_pre" in encoder.nodeNames)
        assertTrue("its own weights are kept", "enc.conv.weight" in encoder.initializerNames)
        assertFalse("the decoder's weights are not", "dec.conv_pre.weight" in encoder.initializerNames)
        assertFalse("the encoder does not carry the decoder's weights", encoder.text.contains("dec.conv_pre.weight"))
    }

    @Test
    fun theDecoderStartsFromTheLatentAndKeepsSid() {
        val (_, parts) = splitOf(piperModel())
        val decoder = ModelGraph.of(parts.second)
        assertEquals(listOf("Conv", "PRelu"), decoder.nodeOps)
        assertTrue("it starts from the latent, named z", "z" in decoder.inputNames)
        assertTrue("sid still reaches the decoder", "sid" in decoder.inputNames)
        assertEquals("the sound is still its output", listOf("audio"), decoder.outputNames)
        assertTrue("the decoder's weights are kept", "dec.conv_pre.weight" in decoder.initializerNames)
        assertFalse("the encoder's weights are not", "enc.conv.weight" in decoder.initializerNames)
    }

    @Test
    fun theLatentIsRenamedInBothParts() {
        val (_, parts) = splitOf(piperModel())
        // The latent is "latent" in the original model and "z" in both parts --
        // that is the whole contract between the two files.
        val encoder = ModelGraph.of(parts.first)
        val decoder = ModelGraph.of(parts.second)
        assertTrue("the encoder makes z", "z" in encoder.outputNames)
        assertFalse("the old name is not an output any more", "latent" in encoder.outputNames)
        assertTrue(decoder.text.contains("z"))
    }

    // ---- what it must refuse ----------------------------------------------

    @Test
    fun aFileThatIsNotAModelThrows() {
        val modelFile = tmp.newFile()
        modelFile.writeBytes(byteArrayOf(1, 2, 3, 4, 5))
        val error = assertThrows(IOException::class.java) {
            PiperSplit.split(modelFile, File(tmp.root, "e.onnx"), File(tmp.root, "d.onnx"))
        }
        assertNotNull(error.message)
    }

    @Test
    fun aModelWithoutAGraphThrows() {
        val error = assertThrows(IOException::class.java) {
            splitOf(piperModel(dropGraph = true))
        }
        assertEquals("no graph", error.message)
    }

    @Test
    fun aModelWithoutOutputsThrows() {
        val error = assertThrows(IOException::class.java) {
            splitOf(piperModel(dropOutputs = true))
        }
        assertEquals("no outputs", error.message)
    }

    @Test
    fun aModelWithoutTheDecodersFirstConvolutionThrows() {
        // A voice with no dec.conv_pre is not a Piper voice this cut understands.
        val model = model(
            nodes = listOf(
                node(listOf("x_padded", "w"), listOf("latent"), "/enc/conv", "Conv"),
                node(listOf("latent", "w2"), listOf("audio"), "/dec/other", "MatMul"),
            ),
            initializers = listOf(tensor("w", listOf(1, 1, 1)), tensor("w2", listOf(1))),
            inputs = listOf("x_padded"),
            outputs = listOf("audio"),
        )
        val error = assertThrows(IOException::class.java) { splitOf(model) }
        assertEquals("decoder input (dec.conv_pre) not found", error.message)
    }

    @Test
    fun aWeightThatIsNotThreeDimensionalThrows() {
        val model = model(
            nodes = listOf(
                node(listOf("x_padded", "w"), listOf("latent"), "/enc/conv", "Conv"),
                node(listOf("latent", "dec.conv_pre.weight"), listOf("audio"), "/dec/conv_pre", "Conv"),
            ),
            initializers = listOf(tensor("w", listOf(1, 1, 1)), tensor("dec.conv_pre.weight", listOf(4, 8))),
            inputs = listOf("x_padded"),
            outputs = listOf("audio"),
        )
        val error = assertThrows(IOException::class.java) { splitOf(model) }
        assertEquals("conv_pre weight is not 3-D", error.message)
    }

    @Test
    fun aWeightOfAnUnexpectedTypeThrows() {
        val error = assertThrows(IOException::class.java) {
            splitOf(piperModel(weightType = 2))
        }
        assertEquals("conv_pre weight type 2", error.message)
    }

    @Test
    fun aDecoderWhoseInputNothingMakesThrows() {
        // The decoder's first convolution reads a tensor no node produces: the
        // two parts could never connect, so the cut is refused rather than
        // written. (The latent is defined as what that convolution reads, so a
        // model like this has no latent at all.)
        val error = assertThrows(IOException::class.java) {
            splitOf(piperModel(decoderReads = "something_else"))
        }
        assertEquals("nothing makes the latent", error.message)
    }

    @Test
    fun sparseInitializersAreRefused() {
        val error = assertThrows(IOException::class.java) {
            splitOf(piperModel(sparseInitializers = true))
        }
        assertEquals("sparse initializers", error.message)
    }

    // ---- a model, written the way ONNX writes one --------------------------

    private fun model(
        nodes: List<ByteArray>,
        initializers: List<ByteArray>,
        inputs: List<String>,
        outputs: List<String>,
        dropGraph: Boolean = false,
        dropOutputs: Boolean = false,
        sparseInitializers: Boolean = false,
    ): ByteArray = proto {
        int(1, 8)                                   // ir_version
        str(2, "easyvoice-test")                    // producer_name
        if (!dropGraph) {
            msg(7, proto {                          // graph
                str(2, "main_graph")
                for (n in nodes) msg(1, n)
                for (t in initializers) msg(5, t)
                for (i in inputs) msg(11, valueInfo(i))
                if (!dropOutputs) for (o in outputs) msg(12, valueInfo(o))
                if (sparseInitializers) msg(15, proto { str(1, "sparse") })
            })
        }
    }

    private fun node(inputs: List<String>, outputs: List<String>, name: String, op: String): ByteArray = proto {
        for (i in inputs) str(1, i)
        for (o in outputs) str(2, o)
        str(3, name)
        str(4, op)
    }

    private fun tensor(name: String, dims: List<Long>, dataType: Int = 1): ByteArray = proto {
        for (d in dims) int(1, d)
        int(2, dataType.toLong())
        str(8, name)
    }

    private fun valueInfo(name: String): ByteArray = proto { str(1, name) }

    // ---- the smallest protobuf writer and reader the test needs ------------

    private class Proto {
        private val out = ByteArrayOutputStream()
        fun int(number: Int, value: Long) { tag(number, 0); varint(value) }
        fun str(number: Int, value: String) {
            val b = value.encodeToByteArray()
            tag(number, 2); varint(b.size.toLong()); out.write(b)
        }
        fun msg(number: Int, body: ByteArray) {
            tag(number, 2); varint(body.size.toLong()); out.write(body)
        }
        private fun tag(number: Int, wire: Int) = varint((number.toLong() shl 3) or wire.toLong())
        private fun varint(value: Long) {
            var v = value
            while (v and 0x7FL.inv() != 0L) { out.write(((v and 0x7F) or 0x80).toInt()); v = v ushr 7 }
            out.write(v.toInt())
        }
        fun bytes(): ByteArray = out.toByteArray()
    }

    private fun proto(build: Proto.() -> Unit): ByteArray = Proto().apply(build).bytes()

    private class Field(val number: Int, val wire: Int, val start: Int, val value: Int, val end: Int)

    /** Reads a split part back far enough to say what it is made of. */
    private class ModelGraph(
        val nodeOps: List<String>,
        val nodeNames: List<String>,
        val initializerNames: List<String>,
        val inputNames: List<String>,
        val outputNames: List<String>,
        val text: String,
    ) {
        companion object {
            fun of(bytes: ByteArray): ModelGraph {
                val graph = fields(bytes, 0, bytes.size).singleOrNull { it.number == 7 && it.wire == 2 }
                    ?: throw AssertionError("the part has no graph")
                val ops = ArrayList<String>()
                val names = ArrayList<String>()
                val initializers = ArrayList<String>()
                val inputs = ArrayList<String>()
                val outputs = ArrayList<String>()
                for (f in fields(bytes, graph.value, graph.end)) when (f.number) {
                    1 -> {
                        val body = fields(bytes, f.value, f.end)
                        ops.add(body.first { it.number == 4 }.let { text(bytes, it) })
                        names.add(body.firstOrNull { it.number == 3 }?.let { text(bytes, it) } ?: "")
                    }
                    5 -> initializers.add(
                        fields(bytes, f.value, f.end).firstOrNull { it.number == 8 }?.let { text(bytes, it) } ?: "",
                    )
                    11 -> inputs.add(fields(bytes, f.value, f.end).first { it.number == 1 }.let { text(bytes, it) })
                    12 -> outputs.add(fields(bytes, f.value, f.end).first { it.number == 1 }.let { text(bytes, it) })
                }
                return ModelGraph(ops, names, initializers, inputs, outputs, bytes.toString(Charsets.ISO_8859_1))
            }

            private fun varint(b: ByteArray, at: IntArray): Long {
                var result = 0L
                var shift = 0
                while (true) {
                    val byte = b[at[0]++].toInt() and 0xFF
                    result = result or ((byte and 0x7F).toLong() shl shift)
                    if (byte and 0x80 == 0) return result
                    shift += 7
                }
            }

            private fun fields(b: ByteArray, from: Int, to: Int): List<Field> {
                val out = ArrayList<Field>()
                val at = intArrayOf(from)
                while (at[0] < to) {
                    val start = at[0]
                    val tag = varint(b, at)
                    val number = (tag ushr 3).toInt()
                    when (val wire = (tag and 7L).toInt()) {
                        0 -> { val value = at[0]; varint(b, at); out.add(Field(number, 0, start, value, at[0])) }
                        1 -> { out.add(Field(number, 1, start, at[0], at[0] + 8)); at[0] += 8 }
                        2 -> {
                            val length = varint(b, at)
                            val value = at[0]
                            at[0] = value + length.toInt()
                            out.add(Field(number, 2, start, value, at[0]))
                        }
                        5 -> { out.add(Field(number, 5, start, at[0], at[0] + 4)); at[0] += 4 }
                        else -> throw AssertionError("wire type $wire")
                    }
                }
                return out
            }

            private fun text(b: ByteArray, f: Field): String = b.copyOfRange(f.value, f.end).decodeToString()
        }
    }
}
