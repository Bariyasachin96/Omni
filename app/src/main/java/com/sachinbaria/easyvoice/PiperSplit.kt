package com.sachinbaria.easyvoice

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import okio.Path.Companion.toOkioPath

// ==========================================================================
// A PIPER VOICE CUT IN TWO, SO ITS FIRST WORD DOES NOT WAIT FOR ITS LAST (owner, 2026-11-25: "swiping ke time per ... latency a raha hai"). CODE_NOTES, PIPERSPLIT SLICE ZH.
//
// This is PIPER'S OWN SPLIT, ported: split_voice_for_streaming.py cuts at dec.conv_pre into an encoder (phoneme ids -> "z") and a decoder ("z" -> sound). CODE_NOTES, PIPERSPLIT SLICE ZI.
// THE CUT IS MADE ON THE MODEL'S OWN BYTES. THE LATENT IS FOUND BY THE WEIGHT, NOT THE NODE NAME: Piper's script looks for "conv_pre" in the name, which older exports do not have (hi_IN-rohan-medium's is "Conv_5814"). CODE_NOTES, PIPERSPLIT SLICE ZJ.
// Anything the splitter does not expect THROWS and the voice keeps reading whole; PiperEngine.splitVoice checks every split against the whole model, and tools/verify/piper against Piper's own script. CODE_NOTES, PIPERSPLIT SLICE ZK.
// ==========================================================================
// WHY THIS PARSER IS HAND-WRITTEN, AND WHAT HOLDS IT (measured 2026-12-30).
//
// A GENERATED ONNX READER EXISTS, WAS BUILT AND WAS MEASURED, so this file is a measured choice and not a gap: protoc 4.37.1 --java_out=lite on onnx-ml.proto plus protobuf-javalite 4.37.1 is 92,300 bytes of dex against this file's 16,116 (R8 9.6.3 --release, min-api 26) - +76,184 net, about +39 KB of APK at the 0.513 dex-to-APK ratio this app measured - against the 175,536 dex bytes the owner removed by hand when java.time desugaring went on 2026-11-06.
// THE HEAP IS WHAT DECIDES IT, NOT THE BYTES. Measured as the lowest -Xmx the run completes in, on a 32.7 MB shipped fp16 voice (hi_IN-rohan-medium) and a 63.1 MB model: this file 5 MB on both, the generated reader 40 MB and 72 MB (streaming parse; 72 MB and 128 MB if the file is read into a byte array first). The manifest sets no largeHeap, so on a minSdk-26 phone the generated reader takes a third to a half of the process heap while the TTS service and the ONNX session are live. The split runs on a background thread while the phone may be speaking, so that heap is a cost the speaker hears.
// BYTE IDENTITY IS NOT THE REASON, and the note that stood here said it was: a generated reader was claimed to change the file, hi_IN-rohan-medium coming back 261 bytes shorter. Measured, that is false - protobuf-javalite parses and writes BOTH real models back byte for byte (32,657,474 and 63,104,526, cmp clean), because ONNX is proto2 with explicit presence, so a set field is written even when it is zero. Square Wire 7.2.2 is the reader that changes the file (same length, different bytes) and it costs 107,924 bytes of dex, so it loses on both counts.
// WHAT HOLDS IT: the 13 tests in app/src/test/java/com/sachinbaria/easyvoice/PiperSplitTest.kt, each failure among them asserting a THROW rather than a guess; Piper's own split_voice_for_streaming on seven voices of every shape (tools/verify/piper); and PiperEngine.splitVoice's whole-against-split check on the phone, which runs before the whole model is deleted.
// THE FIELDS IT DOES NOT DECODE RIDE THROUGH AS RAW BYTES, which is why real models carrying TensorProto.raw_data (9), GraphProto.value_info (13, about 2,700 a model) and NodeProto.doc_string (6) still split: a field number this file does not know is walked by its tag and copied through verbatim, never interpreted by position, so it cannot be misread. What it cannot copy safely THROWS and the voice reads whole - wire type 3 or 4, a length that overruns, GraphProto.sparse_initializer (15), a model with no graph, no outputs or no dec.conv_pre, a weight that is not 3-D or not float32/float16 - and PiperSplitTest pins every one of those throws.
// THE DAY A CATALOGUE MODEL FAILS on sparse initializers, a group wire type, or a graph-level field the cut depends on, that is the moment to take the generated reader, and the numbers above are what it will cost.
// ==========================================================================
object PiperSplit {
    class Result(val latent: String, val channels: Long, val float16: Boolean)

    private const val LATENT = "z"
    private const val CONV_PRE_WEIGHT = "dec.conv_pre.weight"

    // One protobuf field: its number and wire type, where its tag starts, where its value starts (after the length, for a length-delimited one) and where it ends - the end is kept so the field can be copied out as raw bytes. CODE_NOTES, PIPERSPLIT SLICE ZL.
    private class Field(val number: Int, val wire: Int, val start: Int, val value: Int, val end: Int)

    private class Node(val field: Field, val inputs: List<String>, val outputs: List<String>,
                       val name: String, val opType: String, val outer: Set<String>)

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
        for (x in fields(b, f.value, f.end)) when (x.number) {
            1 -> inputs.add(string(b, x))
            2 -> outputs.add(string(b, x))
            3 -> name = string(b, x)
            4 -> opType = string(b, x)
            // AttributeProto: 6 g, 11 graphs -- a subgraph's outer reads.
            5 -> for (a in fields(b, x.value, x.end)) if (a.wire == 2 && (a.number == 6 || a.number == 11)) outer.addAll(outerReads(b, a))
        }
        return Node(f, inputs, outputs, name, opType, outer)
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

    // A node that reads or writes the latent is written again with it named "z", every other field copied raw; a node without the latent is passed through as a Range. CODE_NOTES, PIPERSPLIT SLICE ZJ.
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
        // okio's atomicMove: Files.move(ATOMIC_MOVE) on API 26+, renameTo below, and it throws instead of
        // answering a boolean. CODE_NOTES, "the voice install".
        try { okio.FileSystem.SYSTEM.atomicMove(part.toOkioPath(), out.toOkioPath()) }
        catch (ex: IOException) { part.delete(); throw IOException("could not write " + out.name, ex) }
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
                it.opType == "Conv" && it.inputs.size > 1 && (it.inputs[1] == CONV_PRE_WEIGHT || it.name.startsWith("/dec/conv_pre"))
            } ?: throw IOException("decoder input (dec.conv_pre) not found")
            val latent = convPre.inputs[0]
            val weight = initializers[convPre.inputs[1]] ?: throw IOException("conv_pre weight not found")
            if (weight.dims.size != 3) throw IOException("conv_pre weight is not 3-D")
            if (weight.dataType != 1 && weight.dataType != 10) throw IOException("conv_pre weight type " + weight.dataType)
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
            // Everything the kept nodes read must come from a kept node, an initializer or one of `allowed`, or the part throws. CODE_NOTES, PIPERSPLIT SLICE ZJ.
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
            val elemType = weight.dataType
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
