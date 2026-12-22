package com.sachinbaria.easyvoice

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer

// DOES THE FLOAT16 VOICE PRODUCE THE SAME SOUND AS THE FLOAT32 ONE, ON THIS DEVICE (2026-12-23).
//
// The latency harness times the two model files and says nothing about whether they sound the
// same. This test answers that the way TtsMeasureTest compares two ONNX Runtime optimisation
// levels: it opens BOTH files in one process, runs both on the SAME inputs, and compares the
// samples one for one, then reports how many of them differ and by how much.
//
// THE INPUT IS FIXED IDS, NOT THE PHONEMES OF A SENTENCE, and that is the limit of what this
// proves. Phonemisation lives inside PiperEngine's private path (eSpeak NG's data, the voice's
// id map, the cluster merge), so a test cannot feed it a sentence without copying that path;
// what it can do is hand both files an identical id sequence and compare what comes back. So:
// the two FILES agree or not on one input, they are not shown to read a paragraph identically.
// The other half of the evidence is an offline A/B on real text, measured on a desktop on
// 2026-12-22/23 by the earlier float16 investigation and reported to the owner then: identical
// length, SNR 25.5 dB (hi) and 32.8 dB (en_US), correlation 0.9986 and 0.9997, and a per-frame
// spectral difference with a median near 0.2 dB. THOSE NUMBERS HAVE NO ARTIFACT IN THIS TREE:
// they came from a conversion and comparison run outside it, and only its conclusions reached
// this branch, so they are that measurement's claim and not something this repository reproduces.
// The owner has also heard both files and called them identical.
//
// NO NOISE, SO THE RUN IS REPEATABLE. Piper's decoder is stochastic (noise_scale 0.667,
// noise_w 0.8 in the app's request); two runs of the SAME file would then differ. The scales
// here are the ones PiperEngine's own split check uses for the same reason -- noise_scale 0,
// noise_w 0 -- so a difference between the two files is the conversion and nothing else.
//
// NO PEAK NORMALISATION, unlike TtsMeasureTest's comparison: that one rescales each output to
// its own peak, which is right for two graphs of one model but would HIDE a level change, and a
// level change is exactly what a weight-only conversion could cause. Samples are scaled to
// 16-bit once, by a constant, so "worst step" is in the units a 16-bit sample is measured in.
//
// IT MEASURES, AND FAILS ONLY ON A BROKEN COMPARISON: the two outputs must be the same length,
// must produce sound, and must not differ by more than a tenth of full scale anywhere. The
// counts and the worst step are written to files/fp16check/quality.json and printed; the
// decision is made from those numbers, not from this bound.
//
// Runs from tools/verify/ttslatency/fp16.sh, which pushes the two model files into
// files/fp16check/ and passes -e evFp16Quality 1. Emulator evidence, not a phone.
@RunWith(AndroidJUnit4::class)
class TtsFp16QualityTest {

    private val ctx: Context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun log(s: String) { println("EVFP16 " + s) }

    @Test
    fun theTwoFilesOnTheSameInput() {
        assumeTrue(
            "SKIPPED, not passed: this run did not ask for the fp16 comparison " +
                "(pass -e evFp16Quality 1)",
            InstrumentationRegistry.getArguments().getString("evFp16Quality") == "1")

        val dir = File(ctx.filesDir, "fp16check")
        val fp32 = File(dir, "fp32.onnx")
        val fp16 = File(dir, "fp16.onnx")
        assertTrue("the float32 model is not on the phone: $fp32", fp32.isFile)
        assertTrue("the float16 model is not on the phone: $fp16", fp16.isFile)

        // The same id sequence TtsMeasureTest compares optimisation levels with: inside every
        // Piper voice's id range (20..49 of 256), long enough to run the whole graph.
        val ids = LongArray(40) { 20L + (it % 30) }
        val env = OrtEnvironment.getEnvironment()
        val a = synthesize(env, fp32, ids)
        val b = synthesize(env, fp16, ids)
        val peakA = a.maxOfOrNull { kotlin.math.abs(it.toInt()) } ?: 0
        val peakB = b.maxOfOrNull { kotlin.math.abs(it.toInt()) } ?: 0
        log("fp32 ${fp32.length()} B, ${a.size} samples, peak $peakA")
        log("fp16 ${fp16.length()} B, ${b.size} samples, peak $peakB")
        assertTrue("the float32 model produced no audio", a.isNotEmpty() && peakA > 0)
        assertTrue("the float16 model produced no audio", b.isNotEmpty() && peakB > 0)
        assertTrue("the two models produced different lengths: ${a.size} against ${b.size}", a.size == b.size)

        var differing = 0
        var worst = 0
        var worstAt = -1
        for (i in a.indices) {
            val d = kotlin.math.abs(a[i].toInt() - b[i].toInt())
            if (d != 0) differing++
            if (d > worst) { worst = d; worstAt = i }
        }
        log("compare: samples=${a.size} differing=$differing worst=$worst at=$worstAt")

        val report = JSONObject()
            .put("device", android.os.Build.MODEL)
            .put("sdkInt", android.os.Build.VERSION.SDK_INT)
            .put("fp32Bytes", fp32.length())
            .put("fp16Bytes", fp16.length())
            .put("samples", a.size)
            .put("fp32Peak", peakA)
            .put("fp16Peak", peakB)
            .put("differing", differing)
            .put("worstStep", worst)
            .put("worstAt", worstAt)
            .put("verdict", if (worst == 0) "identical sample for sample"
                     else "$differing of ${a.size} samples differ, worst step $worst of 32767")
        dir.mkdirs()
        File(dir, "quality.json").writeText(report.toString(2))
        log("verdict: " + report.getString("verdict"))

        // A tenth of full scale is not a quality verdict, it is a sanity bound: the conversion
        // measured offline moved nothing by more than a fraction of that, and a graph that came
        // out wrong would not stay under it.
        assertTrue("the two files differ by more than a tenth of full scale: $worst at sample $worstAt",
            worst <= 3277)
    }

    // One run of one model file, as 16-bit samples. The options are a COPY of
    // PiperEngine.sessionOptions, which is private to the engine and cannot be called from here:
    // inter 1, ALL_OPT, no CPU arena, memory pattern off, no spinning, and the app's own thread
    // rule -- availableProcessors() coerced into 1..4 (PiperEngine.speakingThreads), written out
    // again below. It is a copy, so it drifts the day sessionOptions gains a setting; what this
    // comparison needs is that BOTH files get the same options, and that they do.
    private fun synthesize(env: OrtEnvironment, model: File, ids: LongArray): ShortArray {
        val options = OrtSession.SessionOptions()
        try {
            options.setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(1, 4))
            options.setInterOpNumThreads(1)
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            options.setCPUArenaAllocator(false)
            options.setMemoryPatternOptimization(false)
            options.addConfigEntry("session.intra_op.allow_spinning", "0")
            options.addConfigEntry("session.inter_op.allow_spinning", "0")
            env.createSession(model.absolutePath, options).use { session ->
                // The model's own inputs, asked of the model: a single-speaker voice takes
                // three (input, input_lengths, scales) and no sid. An input this test has
                // never seen stops it rather than being guessed at.
                val inputs = HashMap<String, OnnxTensor>()
                try {
                    for (name in session.inputNames) {
                        inputs[name] = when (name) {
                            "input" -> OnnxTensor.createTensor(env, LongBuffer.wrap(ids),
                                longArrayOf(1, ids.size.toLong()))
                            "input_lengths" -> OnnxTensor.createTensor(env,
                                LongBuffer.wrap(longArrayOf(ids.size.toLong())), longArrayOf(1))
                            // noise_scale 0, the voice's own length, noise_w 0: repeatable.
                            "scales" -> OnnxTensor.createTensor(env,
                                FloatBuffer.wrap(floatArrayOf(0f, 1f, 0f)), longArrayOf(3))
                            "sid" -> OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(0)),
                                longArrayOf(1))
                            else -> throw AssertionError("the model has an input this test does not know: $name")
                        }
                    }
                    // One run to warm the graph, then the one the comparison uses.
                    session.run(inputs).use { }
                    session.run(inputs).use { result ->
                        val tensor = result.get(0) as OnnxTensor
                        val floats = tensor.floatBuffer
                        val out = ShortArray(floats.remaining())
                        for (i in out.indices) {
                            out[i] = (floats.get().coerceIn(-1f, 1f) * 32767f).toInt().toShort()
                        }
                        return out
                    }
                } finally {
                    inputs.values.forEach { it.close() }
                }
            }
        } finally {
            options.close()
        }
    }
}
