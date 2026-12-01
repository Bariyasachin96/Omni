package com.sachinbaria.easyvoice

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

// ==========================================================================
//  A PIPER VOICE CUT IN TWO, SO ITS FIRST WORD DOES NOT WAIT FOR ITS LAST
//  (owner, 2026-11-25: "swiping ke time per ... latency a raha hai").
//
//  Piper's own answer, read in OHF-Voice/piper1-gpl: docs/STREAMING.md ("for
//  long sentences this means waiting several seconds for the first sound, which
//  is especially noticeable with screen readers") and split_voice_for_streaming
//  .py, which cuts a voice model at the tensor that feeds the decoder's first
//  convolution (dec.conv_pre) into
//    the ENCODER  phoneme ids -> the latent "z"   (once per piece of text), and
//    the DECODER  "z" -> sound                   (run on small chunks of z),
//  so libpiper can play the first chunk while it makes the next (PiperEngine).
//  That script needs Python's onnx package. This is the same cut made on the
//  phone, on the model file's own bytes (an ONNX model is a protobuf message):
//   - the latent is the first input of the Conv that reads dec.conv_pre.weight
//     (Piper's script looks for "conv_pre" in the node's NAME, which older
//     exports do not have -- hi_IN-rohan-medium's is "Conv_5814"; its weight's
//     name is the same in every Piper export). The same cut serves the other
//     VITS voices Easy Voice speaks (2026-11-26): Meta's MMS (sherpa-onnx's
//     export, node "/dec/conv_pre/Conv", weight model.dec.conv_pre.weight) and
//     Ninada (Coqui's VITS, node "/waveform_decoder/conv_pre/Conv", its weight
//     made from int8 by a Cast and a Mul -- read through to the initializer);
//   - the encoder keeps every node the latent (and any further output) needs,
//     back to the model's inputs; the decoder every node the sound needs, back
//     to the latent and sid. A node's subgraphs (If's branches) count the outer
//     tensors they read;
//   - each part keeps the initializers its nodes read, the latent is named "z"
//     in both, and the nodes keep their order (a part of a topologically sorted
//     graph in its order is sorted too);
//   - shapes are left to ONNX Runtime (no value_info is kept): "z" is declared
//     as [batch, channels, frames] of the conv weight's element type.
//  Anything it does not expect throws: the voice then keeps reading whole.
//  PiperEngine checks every split once against the whole model before it is
//  used (PiperEngine.splitVoice), and tools/verify/piper checks it against
//  Piper's own script.
// ==========================================================================
object PiperSplit {
    class Result(val latent: String, val channels: Long, val float16: Boolean)

    private const val LATENT = "z"
    private const val CONV_PRE_WEIGHT = "dec.conv_pre.weight"

    // One protobuf field: its number and wire type, where it starts (its tag),
    // where its value starts (after the length, for a length-delimited one) and
    // where it ends.
    private class Field(val number: Int, val wire: Int, val start: Int, val value: Int, val end: Int)

    private class Node(val field: Field, val inputs: List<String>, val outputs: List<String>,
                       val name: String, val opType: String, val outer: Set<String>, val castTo: Int = 0)

    private class Tensor(val field: Field, val name: String, val dataType: Int, val dims: List<Long>)

    private class Named(val field: Field, val name: String)

    // ----- reading ----------------------------------------------------------

    private fun varint(b: ByteBuffer, at: IntArray): Long {
        var result = 0L
        var shift = 0
        while (true) {
            if (at[0] >= b.limit()) throw IOException("truncated varint")
            val byte = b.get(at[0]++).toInt() and 0xFF
            result = result or ((byte and 0x7F).toLong() shl shift)
            if (byte and 0x80 == 0) return result
            shift += 7
            if (shift > 63) throw IOException("varint too long")
        }
    }

    private fun fields(b: ByteBuffer, from: Int, to: Int): List<Field> {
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
                    if (length < 0 || at[0] + length > to) throw IOException("bad length")
                    val value = at[0]
                    at[0] = value + length.toInt()
                    out.add(Field(number, 2, start, value, at[0]))
                }
                5 -> { out.add(Field(number, 5, start, at[0], at[0] + 4)); at[0] += 4 }
                else -> throw IOException("wire type $wire")
            }
        }
        if (at[0] != to) throw IOException("message overruns")
        return out
    }

    private fun string(b: ByteBuffer, f: Field): String {
        val bytes = ByteArray(f.end - f.value)
        b.duplicate().apply { position(f.value); limit(f.end) }.get(bytes)
        return bytes.decodeToString()
    }

    private fun varintOf(b: ByteBuffer, f: Field): Long = varint(b, intArrayOf(f.value))

    // NodeProto: 1 input, 2 output, 3 name, 4 op_type, 5 attribute.
    private fun node(b: ByteBuffer, f: Field): Node {
        val inputs = ArrayList<String>()
        val outputs = ArrayList<String>()
        var name = ""
        var opType = ""
        val outer = HashSet<String>()
        var castTo = 0
        for (x in fields(b, f.value, f.end)) when (x.number) {
            1 -> inputs.add(string(b, x))
            2 -> outputs.add(string(b, x))
            3 -> name = string(b, x)
            4 -> opType = string(b, x)
            // AttributeProto: 1 name, 3 i, 6 g, 11 graphs -- a subgraph's outer
            // reads, and a Cast's "to" (the element type it makes).
            5 -> {
                val parts = fields(b, x.value, x.end)
                for (a in parts) if (a.wire == 2 && (a.number == 6 || a.number == 11)) outer.addAll(outerReads(b, a))
                val attrName = parts.firstOrNull { it.number == 1 && it.wire == 2 }?.let { string(b, it) }
                if (attrName == "to") parts.firstOrNull { it.number == 3 && it.wire == 0 }?.let { castTo = varintOf(b, it).toInt() }
            }
        }
        return Node(f, inputs, outputs, name, opType, outer, if (opType == "Cast") castTo else 0)
    }

    // The tensors a subgraph reads that it does not make itself.
    private fun outerReads(b: ByteBuffer, graph: Field): Set<String> {
        val read = HashSet<String>()
        val made = HashSet<String>()
        for (x in fields(b, graph.value, graph.end)) when (x.number) {
            1 -> node(b, x).let { n -> read.addAll(n.inputs); read.addAll(n.outer); made.addAll(n.outputs) }
            5, 11 -> made.add(nameOf(b, x, if (x.number == 5) 8 else 1))
        }
        read.removeAll(made)
        read.remove("")
        return read
    }

    private fun nameOf(b: ByteBuffer, f: Field, nameField: Int): String {
        for (x in fields(b, f.value, f.end)) if (x.number == nameField && x.wire == 2) return string(b, x)
        return ""
    }

    // TensorProto: 1 dims, 2 data_type, 8 name.
    private fun tensor(b: ByteBuffer, f: Field): Tensor {
        var name = ""
        var dataType = 0
        val dims = ArrayList<Long>()
        for (x in fields(b, f.value, f.end)) when (x.number) {
            1 -> if (x.wire == 0) dims.add(varintOf(b, x)) else if (x.wire == 2) {
                val at = intArrayOf(x.value)
                while (at[0] < x.end) dims.add(varint(b, at))
            }
            2 -> dataType = varintOf(b, x).toInt()
            8 -> name = string(b, x)
        }
        return Tensor(f, name, dataType, dims)
    }

    // ----- writing ----------------------------------------------------------

    private fun ByteArrayOutputStream.varint(value: Long) {
        var v = value
        while (v and 0x7FL.inv() != 0L) { write(((v and 0x7F) or 0x80).toInt()); v = v ushr 7 }
        write(v.toInt())
    }
    private fun ByteArrayOutputStream.tag(number: Int, wire: Int) = varint((number.toLong() shl 3) or wire.toLong())
    private fun ByteArrayOutputStream.bytes(number: Int, value: ByteArray) { tag(number, 2); varint(value.size.toLong()); write(value) }
    private fun message(build: ByteArrayOutputStream.() -> Unit): ByteArray = ByteArrayOutputStream().apply(build).toByteArray()

    // What a part is written from: ranges of the original file and new bytes.
    private sealed class Piece { abstract val size: Long }
    private class Range(val from: Int, val to: Int) : Piece() { override val size get() = (to - from).toLong() }
    private class Bytes(val data: ByteArray) : Piece() { override val size get() = data.size.toLong() }

    private fun header(number: Int, length: Long): Bytes = Bytes(message { tag(number, 2); varint(length) })

    // A node with the latent among its inputs or outputs, written again with it
    // named "z"; every other field as it was.
    private fun renamed(b: ByteBuffer, n: Node, latent: String): Piece {
        if (latent !in n.inputs && latent !in n.outputs) return Range(n.field.start, n.field.end)
        val body = message {
            for (x in fields(b, n.field.value, n.field.end)) {
                if ((x.number == 1 || x.number == 2) && x.wire == 2 && string(b, x) == latent) bytes(x.number, LATENT.encodeToByteArray())
                else { val raw = ByteArray(x.end - x.start); b.duplicate().apply { position(x.start); limit(x.end) }.get(raw); write(raw) }
            }
        }
        return Bytes(message { bytes(1, body) })
    }

    // ValueInfoProto "z": tensor of `elemType`, shape [batch_size, channels, frames].
    private fun latentInfo(number: Int, elemType: Int, channels: Long): Bytes {
        fun dimParam(name: String) = message { bytes(2, name.encodeToByteArray()) }
        fun dimValue(v: Long) = message { tag(1, 0); varint(v) }
        val shape = message { bytes(1, dimParam("batch_size")); bytes(1, dimValue(channels)); bytes(1, dimParam("frames")) }
        val tensorType = message { tag(1, 0); varint(elemType.toLong()); bytes(2, shape) }
        val type = message { bytes(1, tensorType) }
        return Bytes(message { bytes(number, message { bytes(1, LATENT.encodeToByteArray()); bytes(2, type) }) })
    }

    private fun write(b: ByteBuffer, out: File, pieces: List<Piece>) {
        val part = File(out.parentFile, out.name + ".part")
        RandomAccessFile(part, "rw").use { raf ->
            raf.setLength(0)
            val channel = raf.channel
            for (p in pieces) when (p) {
                is Range -> { val slice = b.duplicate(); slice.position(p.from); slice.limit(p.to); while (slice.hasRemaining()) channel.write(slice) }
                is Bytes -> { val buf = ByteBuffer.wrap(p.data); while (buf.hasRemaining()) channel.write(buf) }
            }
            channel.force(false)
        }
        if (!part.renameTo(out)) { part.delete(); throw IOException("could not write " + out.name) }
    }

    // ----- the cut ----------------------------------------------------------

    @JvmStatic fun split(model: File, encoderOut: File, decoderOut: File): Result {
        RandomAccessFile(model, "r").use { raf ->
            val length = raf.length()
            if (length > Int.MAX_VALUE) throw IOException("model too large")
            val b: ByteBuffer = raf.channel.map(FileChannel.MapMode.READ_ONLY, 0, length)
            val top = fields(b, 0, length.toInt())
            val graphField = top.singleOrNull { it.number == 7 && it.wire == 2 } ?: throw IOException("no graph")

            val nodes = ArrayList<Node>()
            val initializers = LinkedHashMap<String, Tensor>()
            val inputs = ArrayList<Named>()
            val outputs = ArrayList<Named>()
            var graphName: Field? = null
            for (x in fields(b, graphField.value, graphField.end)) when (x.number) {
                1 -> nodes.add(node(b, x))
                2 -> graphName = x
                5 -> tensor(b, x).let { initializers[it.name] = it }
                11 -> inputs.add(Named(x, nameOf(b, x, 1)))
                12 -> outputs.add(Named(x, nameOf(b, x, 1)))
                15 -> throw IOException("sparse initializers")
                // 10 doc_string, 13 value_info, 14 quantization_annotation,
                // 16 metadata_props: not carried (ONNX Runtime infers shapes).
            }
            if (outputs.isEmpty()) throw IOException("no outputs")

            val convPre = nodes.firstOrNull {
                it.opType == "Conv" && it.inputs.size > 1 && (it.inputs[1] == CONV_PRE_WEIGHT || it.name.startsWith("/dec/conv_pre") ||
                    it.name.startsWith("/waveform_decoder/conv_pre"))
            } ?: throw IOException("decoder input (dec.conv_pre) not found")
            val latent = convPre.inputs[0]
            val producerOf = HashMap<String, Node>()
            for (n in nodes) for (o in n.outputs) if (o.isNotEmpty()) producerOf[o] = n
            // The weight as it is stored: an initializer (Piper, MMS), or one a
            // few nodes make from a quantized initializer (Ninada: int8 -> Cast ->
            // Mul by a scale). Its element type is the one the Conv reads: the
            // stored one, or the Cast's.
            var weightName = convPre.inputs[1]
            var castType = 0
            var steps = 0
            while (weightName !in initializers) {
                val made = producerOf[weightName] ?: throw IOException("conv_pre weight not found")
                if (++steps > 4 || made.opType !in setOf("Mul", "Cast", "DequantizeLinear")) throw IOException("conv_pre weight made by " + made.opType)
                if (made.opType == "Cast" && castType == 0) castType = made.castTo
                // The weight's own path: a node's output (the Cast) before an
                // initializer, and of the initializers the 3-D one with the most
                // values (a Mul's other input is its [out, 1, 1] scale).
                weightName = made.inputs.firstOrNull { producerOf[it] != null }
                    ?: made.inputs.filter { initializers[it]?.dims?.size == 3 }.maxByOrNull { name -> initializers.getValue(name).dims.fold(1L) { a, d -> a * d } }
                    ?: throw IOException("conv_pre weight not found")
            }
            val weight = initializers.getValue(weightName)
            if (weight.dims.size != 3) throw IOException("conv_pre weight is not 3-D")
            val elemType = if (steps == 0) weight.dataType else if (castType != 0) castType else 1
            if (elemType != 1 && elemType != 10) throw IOException("conv_pre weight type " + elemType)
            val channels = weight.dims[1]
            if (nodes.any { latent in it.outer }) throw IOException("a subgraph reads the latent")

            val producer = HashMap<String, Int>()
            nodes.forEachIndexed { i, n -> for (o in n.outputs) if (o.isNotEmpty()) producer[o] = i }
            fun reach(targets: List<String>, stops: Set<String>): BooleanArray {
                val keep = BooleanArray(nodes.size)
                val seen = HashSet<String>()
                val stack = ArrayList(targets)
                while (stack.isNotEmpty()) {
                    val t = stack.removeAt(stack.size - 1)
                    if (t.isEmpty() || t in stops || !seen.add(t)) continue
                    val i = producer[t] ?: continue
                    if (keep[i]) continue
                    keep[i] = true
                    stack.addAll(nodes[i].inputs)
                    stack.addAll(nodes[i].outer)
                }
                return keep
            }
            val inputNames = inputs.map { it.name }.toSet()
            // Everything the kept nodes read must come from a kept node, an
            // initializer or one of `allowed`.
            fun check(keep: BooleanArray, allowed: Set<String>, part: String): Set<String> {
                val made = HashSet<String>()
                val read = HashSet<String>()
                for (i in nodes.indices) if (keep[i]) { made.addAll(nodes[i].outputs); read.addAll(nodes[i].inputs); read.addAll(nodes[i].outer) }
                read.remove("")
                for (name in read) if (name !in made && name !in initializers && name !in allowed) throw IOException("the $part needs " + name)
                return read
            }

            val audio = outputs[0].name
            val extra = outputs.drop(1)
            val encoderKeep = reach(listOf(latent) + extra.map { it.name }, inputNames)
            if (!encoderKeep[producer[latent] ?: throw IOException("nothing makes the latent")]) throw IOException("latent not reached")
            val encoderReads = check(encoderKeep, inputNames, "encoder")
            val decoderStops = setOf(latent) + (if ("sid" in inputNames) setOf("sid") else emptySet())
            val decoderKeep = reach(listOf(audio), decoderStops)
            val decoderReads = check(decoderKeep, decoderStops, "decoder")
            if (latent !in decoderReads) throw IOException("the decoder does not read the latent")

            fun graph(keep: BooleanArray, reads: Set<String>, ins: List<Piece>, outs: List<Piece>): List<Piece> {
                val body = ArrayList<Piece>()
                graphName?.let { body.add(Range(it.start, it.end)) }
                for (i in nodes.indices) if (keep[i]) body.add(renamed(b, nodes[i], latent))
                for ((name, t) in initializers) if (name in reads) body.add(Range(t.field.start, t.field.end))
                body.addAll(ins)
                body.addAll(outs)
                val size = body.sumOf { it.size }
                val out = ArrayList<Piece>()
                for (f in top) {
                    if (f === graphField) { out.add(header(7, size)); out.addAll(body) }
                    else out.add(Range(f.start, f.end))
                }
                return out
            }
            val encoder = graph(encoderKeep, encoderReads,
                inputs.map { Range(it.field.start, it.field.end) },
                listOf<Piece>(latentInfo(12, elemType, channels)) + extra.map { Range(it.field.start, it.field.end) })
            val decoder = graph(decoderKeep, decoderReads,
                listOf<Piece>(latentInfo(11, elemType, channels)) + inputs.filter { it.name == "sid" }.map { Range(it.field.start, it.field.end) },
                listOf(Range(outputs[0].field.start, outputs[0].field.end)))
            write(b, encoderOut, encoder)
            write(b, decoderOut, decoder)
            return Result(latent, channels, elemType == 10)
        }
    }
}
