package com.sachinbaria.easyvoice

import android.media.AudioAttributes
import android.os.Build
import android.speech.tts.UtteranceProgressListener
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

// ==========================================================================
//  HOW LONG A PIPER UTTERANCE TAKES TO BE HEARD (owner, 2026-12-22: "latency
//  bilkul nahi aani chahiye ... engine ko Android ke liye optimize karo").
//
//  THE MEASUREMENT, and why it is taken here rather than in the TTS service:
//  the service's own path adds a few milliseconds (INVARIANTS #67: speak ->
//  our speak() is 0.29-0.70 ms, chunking and detection 2-3 ms for a whole
//  paragraph), while the time before the first word is the engine: ONNX
//  Runtime opening the voice, phonemizing, and making the first 8,192-sample
//  decoder chunk. That is what the native and playback work changes, so that
//  is what this times, on the real engine with the real voice files -- no
//  model of it.
//
//  THREE NUMBERS per utterance, all from the engine's own callbacks:
//
//    ttfa   speak() -> UtteranceProgressListener.onStart. For an in-app voice
//           onStart is called by InAppPlayer.begin() the moment the FIRST
//           sound has arrived and the track starts -- i.e. this is time to
//           first audio, the number a person feels.
//    total  speak() -> onDone, the track's end marker: the utterance fully
//           heard. It includes playback, so it is synthesis and playback
//           together, not synthesis alone.
//    audio  onStart -> onDone: the utterance's own length, because playback
//           runs at real time from the first buffer. A total much above audio
//           means synthesis was still behind when the sound started.
//
//  COLD and WARM. "Cold" is the steady state a user meets when the engine is
//  not loaded -- the voice on the phone, PiperEngine.trim() just evicted it --
//  so it carries the model load. "Warm" is the same text again with the voice
//  loaded. The one-off work a fresh download needs (unpacking eSpeak NG's
//  tables, splitting the voice into encoder and decoder) is done by a warmup
//  utterance first and is NOT part of either number; that work is paid once
//  per voice, not per utterance.
//
//  It asserts nothing: it writes numbers, and a run whose voice could not be
//  installed fails loudly rather than reporting a number for some other
//  engine. tools/verify/ttslatency/run.sh runs it, prints the table, and
//  compares a run against the committed baseline.
// ==========================================================================
@RunWith(AndroidJUnit4::class)
class TtsLatencyTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val ctx get() = instrumentation.targetContext

    private val attributes: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    // The order every request carries: the engine's player orders its items by
    // it, and a request below a stop mark is dropped, so it only ever rises.
    private val order = AtomicLong(1L)

    // The corpus is fixed: a baseline is only comparable to a later run over
    // the same words. A TalkBack label, a sentence, and a paragraph (the shape
    // of a long chat message or an article line).
    private val texts = linkedMapOf(
        "label" to "Settings",
        "sentence" to "The quick brown fox jumps over the lazy dog.",
        "paragraph" to (
            "Easy Voice reads this paragraph with the voice that is installed on the phone. " +
                "The first word should be heard almost at once, and the rest of the paragraph " +
                "should follow without a gap. If the first word arrives late, the engine is " +
                "still making it when the reader has already started waiting, and that wait " +
                "is the whole of what this measurement is about."
            ),
    )

    @Test
    fun measureLatency() {
        // NOT IN EVERY BUILD (2026-12-22). This is a minutes-long measurement that
        // downloads a Piper voice and speaks it many times, so it runs only when
        // the run asks for it -- tools/verify/ttslatency/on-device.sh passes
        // "-e evLatency 1" -- and never inside the emulator job every build runs.
        // JUnit reports it as SKIPPED with this reason, which keeps a measurement
        // out of the build's colour.
        assumeTrue(
            "SKIPPED, not passed: this run did not ask for the latency measurement " +
                "(pass -e evLatency 1); it downloads a voice and speaks it many times, " +
                "so it does not run inside every build's emulator job",
            InstrumentationRegistry.getArguments().getString("evLatency") == "1")
        // And with no voice on the phone, a measurement needs the download host.
        if (PiperVoices.installed(ctx).isEmpty() && !voiceHostReachable()) {
            assumeTrue(
                "SKIPPED, not passed: no Piper voice is installed and " + VOICE_HOST +
                    " is not reachable, so there is nothing to measure",
                false)
        }
        val voice = ensureVoice()
        val key = voice.key
        val voiceBytes = PiperVoices.modelFile(ctx, key).length() + PiperVoices.configFile(ctx, key).length()

        // The one-off work first: unpacking eSpeak NG's tables and splitting the
        // voice. A warmup utterance pays it, and trim() then empties the engine
        // so the first measured utterance is a real cold start.
        PiperEngine.prepare(ctx, key)
        val warmup = speak(key, texts.getValue("label"), "warmup")
        check(warmup.await(WAIT_S))
        // THE CUT IS ONE-OFF WORK TOO, AND THE COLD NUMBER WAITS FOR IT (2026-12-23).
        // prepare() cuts the voice into the two halves the app speaks from and then
        // DELETES the whole model (PiperEngine.splitVoice); the cut runs on its own
        // thread while the warmup speaks. A measurement that started before it landed
        // would load the whole model in one run and the halves in the next, and two
        // cold numbers taken that way would be two different loads being compared. So
        // the warmup is followed by a wait for the cut's own verdict -- split.json, or
        // split.failed when the voice cannot be cut -- and only then is the engine
        // emptied for the cold utterance. Both are written once per voice, so this
        // waits on work that is already running, never on a later utterance.
        val splitDir = PiperVoices.voiceDir(ctx, key)
        val splitUntil = System.currentTimeMillis() + SPLIT_WAIT_MS
        while (System.currentTimeMillis() < splitUntil &&
            !File(splitDir, "split.json").isFile && !File(splitDir, "split.failed").isFile) Thread.sleep(200)
        // A WAIT THAT GAVE UP IS A FAILED MEASUREMENT, NOT A WHOLE-MODEL ONE (2026-12-23): with
        // neither marker the voice is in a state this run does not know, and the cold number that
        // follows would be exactly the one the comment above forbids. "Cannot be cut" writes
        // split.failed; silence is a bug or a stuck thread, and it fails here.
        assertTrue(
            "the voice was neither cut nor marked uncuttable within ${SPLIT_WAIT_MS / 1000} s: " +
                "no split.json and no split.failed in " + splitDir,
            File(splitDir, "split.json").isFile || File(splitDir, "split.failed").isFile)
        val split = PiperVoices.splitInfo(ctx, key) != null

        val rows = ArrayList<Row>()

        // A SHORT RUN FOR THE PER-LEVEL QUESTION (2026-12-23). The full sweep is for
        // starvation and latency; "what is this platform's own buffer minimum" needs one
        // utterance on each Android level and nothing more. -e evRounds N and -e evCases N
        // narrow the run; both default to the full sweep, so every existing caller is
        // unchanged.
        val args = InstrumentationRegistry.getArguments()
        val rounds = args.getString("evRounds")?.toIntOrNull() ?: ROUNDS
        val cases = args.getString("evCases")?.toIntOrNull() ?: texts.size
        val chosen = texts.entries.take(cases).associate { it.key to it.value }

        // COLD IS A MEDIAN, NOT ONE ROW (2026-12-28). It was one utterance, and one utterance of a load that
        // moves with the machine is a sample, not a metric: this emulator's model load has read 641.1 ms on one
        // run and 1,180.4 ms on the next with no code change between them (baseline.json and the run after it),
        // and two runs that differed by 86 ms were argued over as a possible regression when the two commits
        // differed only in a host-side printer. So the cold phase speaks COLD_SAMPLES times, trimming the engine
        // before each one, and the report carries the median AND the samples. What that median is, exactly: every
        // sample after the first has the file in the page cache, so it measures a process-cold, page-cache-warm
        // load - the steady state a reader meets all day, not the first load after a reboot. The first sample is
        // reported beside it for the one case where that distinction matters.
        val coldCount = args.getString("evCold")?.toIntOrNull() ?: COLD_SAMPLES
        for (i in 0 until coldCount) {
            PiperEngine.trim()
            Thread.sleep(200)
            val cold = speak(key, texts.getValue("label"), "cold-$i")
            check(cold.await(WAIT_S))
            rows.add(Row("label", "cold", i, cold))
        }
        val coldRows = rows.filter { it.phase == "cold" }
        val coldTtfaStats = stats(coldRows.map { it.ttfaMs })
        val coldTtfa = coldTtfaStats.getDouble("median")
        val coldTotal = stats(coldRows.map { it.totalMs }).getDouble("median")
        val coldAudio = stats(coldRows.map { it.audioMs }).getDouble("median")
        val coldFirst = coldRows.first().ttfaMs

        // WARM: every case, round-robin, so a slow first round cannot fall on
        // one case alone.
        for (round in 1..rounds) {
            for ((name, text) in chosen) {
                val row = speak(key, text, "warm-$name-$round")
                check(row.await(WAIT_S))
                rows.add(Row(name, "warm", round, row))
            }
        }

        val summary = JSONObject()
        for (name in chosen.keys) {
            val warm = rows.filter { it.case == name && it.phase == "warm" }
            summary.put(name, JSONObject()
                .put("ttfa", stats(warm.map { it.ttfaMs }))
                .put("total", stats(warm.map { it.totalMs }))
                .put("audio", stats(warm.map { it.audioMs })))
        }
        val coldTtfa = rows.first { it.phase == "cold" }.ttfaMs
        val warmLabelTtfa = summary.getJSONObject("label").getJSONObject("ttfa").getDouble("median")

        val report = JSONObject()
            .put("harness", HARNESS)
            .put("measuredAt", SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).format(Date()))
            .put("device", JSONObject()
                .put("model", Build.MODEL)
                .put("device", Build.DEVICE)
                .put("sdkInt", Build.VERSION.SDK_INT)
                .put("abis", JSONArray(Build.SUPPORTED_ABIS.toList())))
            .put("engine", "PiperEngine direct (no TTS service, no other engine)")
            .put("voice", JSONObject().put("key", key).put("bytes", voiceBytes)
                .put("quality", voice.quality)
                // WHETHER THE ENCODER'S PRE-OPTIMISED COPY EXISTS, in bytes (0 = none). The run that measured the
                // budget's cost could not tell, because the app's own log is off unless the switch is on: this says
                // it in the report instead of in a line nobody could see.
                .put("encoderOrtBytes", PiperVoices.encoderOrtFile(ctx, key).length())
                // AND WHAT THE LAST ATTEMPT DECIDED, because a 0 in the field above has four different causes and the
                // run that read one could not tell them apart (PiperEngine.lastOrtNote).
                .put("encoderOrtNote", PiperEngine.lastOrtNote()))
            .put("rounds", rounds)
            // Whether this run spoke the split halves or the whole model: a voice that
            // cannot be cut reads whole, and two runs on different paths are not a
            // comparison of their files.
            .put("split", split)
            .put("texts", JSONObject().also { o -> texts.forEach { (name, text) -> o.put(name, text) } })
            .put("cold", JSONObject().put("ttfa", coldTtfa).put("total", coldTotal).put("audio", coldAudio)
                // THE SAMPLES THE MEDIAN CAME FROM, so a reader can see the spread instead of trusting one number,
                // and the FIRST one on its own, which is the only sample whose file was not already in the page cache.
                .put("samples", JSONArray(coldRows.map { it.ttfaMs }))
                .put("firstTtfa", coldFirst)
                .put("ttfaStats", coldTtfaStats))
            .put("summary", summary)
            // The model load is the part of a cold start the warm number does
            // not have: cold TTFA minus the warm median for the same word.
            .put("derived", JSONObject().put("modelLoadMs", coldTtfa - warmLabelTtfa)
                .put("firstModelLoadMs", coldFirst - warmLabelTtfa))
            .put("rows", JSONArray(rows.map { it.json() }))

        // The app's OWN files dir is the one that always exists, and adb can read
        // it on a debug build with `run-as`. The external one is null on some
        // images, and a report written only there is a report nobody can pull
        // (run 51108032172: the test passed in 4m06s and the pull found nothing).
        val out = File(ctx.filesDir, "tts-latency.json")
        out.parentFile?.mkdirs()
        out.writeText(report.toString(2))
        ctx.getExternalFilesDir(null)?.let { ext ->
            try { out.copyTo(File(ext, "tts-latency.json"), overwrite = true) } catch (_: Throwable) {}
        }

        println(report.toString(2))
        for (line in table(rows, summary, report.getJSONObject("cold"))) {
            println("EVLATENCY " + line)
            android.util.Log.i("EVLATENCY", line)
        }
        android.util.Log.i("EVLATENCY", "report " + out.absolutePath)

        // Every row must have produced sound; a silent or failed utterance is a
        // broken harness, not a fast one.
        assertTrue("the warmup utterance did not speak: ${warmup.error.get()}", warmup.error.get() == null)
        for (row in rows) assertTrue("${row.case}/${row.phase} did not speak: ${row.error}", row.error == null)
    }

    // THE VOICE, INSTALLED THE WAY THE APP INSTALLS IT, AND NOTHING ELSE (2026-12-23).
    // tools/verify/ttslatency/fp16.sh needs eSpeak NG's data on the phone, and the app's
    // own download is what puts it there (PiperVoices.download -> PiperEngine.awaitLanguage).
    // An install written with `run-as` leaves that data out, which is why the first fp16
    // run failed in both phases with "eSpeak NG has no voice en-us (-4)" and measured
    // nothing. So the harness asks for this test first: it downloads one voice through
    // the app, which leaves the eSpeak data, the config and voice.json in place, and the
    // harness then swaps only the model file between its two phases.
    @Test
    fun installVoiceOnly() {
        assumeTrue(
            "SKIPPED, not passed: this run did not ask for a voice install " +
                "(pass -e evInstallVoice 1)",
            InstrumentationRegistry.getArguments().getString("evInstallVoice") == "1")
        val voice = ensureVoice()
        println("EVLATENCY voice installed by the app: " + voice.key)
        android.util.Log.i("EVLATENCY", "voice installed by the app: " + voice.key)
    }

    // ----- one utterance -------------------------------------------------------

    private inner class Row(val case: String, val phase: String, val run: Int, m: Measure) {
        val ttfaMs: Double = if (m.firstAt.get() == 0L) -1.0 else (m.firstAt.get() - m.startAt.get()) / 1e6
        val totalMs: Double = if (m.doneAt.get() == 0L) -1.0 else (m.doneAt.get() - m.startAt.get()) / 1e6
        val audioMs: Double = if (m.firstAt.get() == 0L || m.doneAt.get() == 0L) -1.0
            else (m.doneAt.get() - m.firstAt.get()) / 1e6
        val error: String? = m.error.get()
        // WHERE THE TIME WENT INSIDE THIS UTTERANCE (PiperEngine.Stages, 2026-12-27). Read after the
        // utterance's end, so it is this request's record: the engine keeps one per request and this
        // harness speaks one at a time. The three numbers the row above cannot separate - the voice's
        // load, the first chunk and the rest of the chunks - are here, in milliseconds, and so is the
        // context each chunk re-decoded, which is the part of the decoder's cost that is not sound.
        private val stage = PiperEngine.lastStages()
        private fun ms(ns: Long): Double = ns / 1e6

        fun json(): JSONObject = JSONObject()
            .put("case", case).put("phase", phase).put("run", run)
            .put("ttfaMs", ttfaMs).put("totalMs", totalMs).put("audioMs", audioMs)
            .put("stages", JSONObject()
                .put("order", stage.order)
                .put("loadMs", ms(stage.loadNs))
                .put("phonemesMs", ms(stage.phonemesNs))
                .put("pieces", stage.pieces)
                .put("encoderMs", ms(stage.encoderNs))
                .put("firstChunkMs", ms(stage.firstChunkNs))
                .put("decodeMs", ms(stage.decodeNs))
                .put("deliverMs", ms(stage.deliverNs))
                .put("chunks", stage.chunks)
                .put("ownFrames", stage.ownFrames)
                .put("contextFrames", stage.contextFrames)
                .put("frameMs", stage.frameMs))
            .apply { if (error != null) put("error", error) }
    }

    private class Measure {
        val startAt = AtomicLong(0L)
        val firstAt = AtomicLong(0L)
        val doneAt = AtomicLong(0L)
        val error = AtomicReference<String?>(null)
        private val latch = CountDownLatch(1)

        fun listener(): UtteranceProgressListener = object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                firstAt.compareAndSet(0L, System.nanoTime())
            }

            override fun onDone(utteranceId: String?) {
                doneAt.compareAndSet(0L, System.nanoTime())
                latch.countDown()
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                error.compareAndSet(null, "onError")
                latch.countDown()
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                error.compareAndSet(null, "onError $errorCode")
                latch.countDown()
            }

            override fun onStop(utteranceId: String?, interrupted: Boolean) {
                error.compareAndSet(null, "onStop interrupted=$interrupted")
                latch.countDown()
            }
        }

        fun await(seconds: Long): Boolean = latch.await(seconds, TimeUnit.SECONDS)
    }

    private fun speak(key: String, text: String, id: String): Measure {
        val m = Measure()
        val request = PiperEngine.Request(
            key, text, 1.0f, 1.0f, 1.0f, attributes, order.getAndIncrement(), id, m.listener())
        m.startAt.set(System.nanoTime())
        PiperEngine.speak(ctx, request)
        return m
    }

    // ----- the voice -----------------------------------------------------------

    // A fixed voice where the phone has it, so two runs are comparable; else
    // the smallest English voice; else the smallest voice; else the smallest
    // the catalog offers, downloaded the way the app downloads it.
    // Where PiperVoices downloads a voice from (PiperVoices.RHASSPY).
    private val VOICE_HOST = "https://huggingface.co/"

    private fun voiceHostReachable(): Boolean = try {
        val conn = (URL(VOICE_HOST).openConnection() as HttpURLConnection).apply {
            connectTimeout = 5_000
            readTimeout = 5_000
            requestMethod = "HEAD"
            instanceFollowRedirects = true
        }
        try {
            conn.responseCode > 0
        } finally {
            conn.disconnect()
        }
    } catch (ex: Exception) {
        false
    }

    private fun ensureVoice(): PiperVoices.Voice {
        PiperVoices.installed(ctx).firstOrNull { it.key == PREFERRED_VOICE }?.let { return it }
        PiperVoices.installed(ctx).filter { it.code.startsWith("en") }.minByOrNull { it.downloadSize }
            ?.let { return it }
        PiperVoices.installed(ctx).minByOrNull { it.downloadSize }?.let { return it }

        PiperVoices.loadCatalog(ctx)
        val catalog = awaitCatalog()
        val pick = catalog.firstOrNull { it.key == PREFERRED_VOICE }
            ?: catalog.filter { it.code.startsWith("en") && it.downloadSize in 1..MAX_DOWNLOAD_BYTES }
                .minByOrNull { it.downloadSize }
            ?: catalog.filter { it.downloadSize in 1..MAX_DOWNLOAD_BYTES }.minByOrNull { it.downloadSize }
            ?: throw AssertionError("no Piper voice to download: catalog has ${catalog.size} entries")
        PiperVoices.download(ctx, pick)
        val until = System.currentTimeMillis() + DOWNLOAD_TIMEOUT_MS
        while (System.currentTimeMillis() < until) {
            val dir = PiperVoices.voiceDir(ctx, pick.key)
            if (File(dir, "voice.json").isFile && PiperVoices.configFile(ctx, pick.key).isFile &&
                PiperVoices.modelFile(ctx, pick.key).isFile) return pick
            Thread.sleep(1000)
        }
        throw AssertionError("Piper voice ${pick.key} did not install within ${DOWNLOAD_TIMEOUT_MS / 1000} s")
    }

    private fun awaitCatalog(): List<PiperVoices.Voice> {
        val until = System.currentTimeMillis() + CATALOG_TIMEOUT_MS
        while (System.currentTimeMillis() < until) {
            PiperVoices.catalog.value?.let { if (it.isNotEmpty()) return it }
            Thread.sleep(500)
        }
        throw AssertionError("the Piper voice catalog did not load within ${CATALOG_TIMEOUT_MS / 1000} s")
    }

    // ----- output --------------------------------------------------------------

    private fun stats(values: List<Double>): JSONObject {
        val sorted = values.sorted()
        if (sorted.isEmpty()) return JSONObject()
        return JSONObject()
            .put("min", sorted.first())
            .put("median", sorted[sorted.size / 2])
            .put("p90", sorted[(sorted.size * 9 + 9) / 10 - 1])
            .put("max", sorted.last())
            .put("n", sorted.size)
    }

    private fun table(rows: List<Row>, summary: JSONObject, cold: JSONObject): List<String> {
        val coldTtfa = cold.getDouble("ttfa")
        val out = ArrayList<String>()
        out.add("device=${Build.MODEL} sdk=${Build.VERSION.SDK_INT} abi=${Build.SUPPORTED_ABIS.firstOrNull()}")
        out.add(String.format(Locale.US, "%-10s %8s %9s %9s %9s", "case", "phase", "ttfa ms", "total ms", "audio ms"))
        for (row in rows) {
            out.add(String.format(Locale.US, "%-10s %8s %9.1f %9.1f %9.1f",
                row.case, row.phase, row.ttfaMs, row.totalMs, row.audioMs))
        }
        for (name in summary.keys()) {
            val one = summary.getJSONObject(name)
            out.add(String.format(Locale.US, "warm %-10s ttfa median %.1f ms (min %.1f, p90 %.1f)  total median %.1f ms",
                name, one.getJSONObject("ttfa").getDouble("median"),
                one.getJSONObject("ttfa").getDouble("min"),
                one.getJSONObject("ttfa").getDouble("p90"),
                one.getJSONObject("total").getDouble("median")))
        }
        val warmLabel = summary.getJSONObject("label").getJSONObject("ttfa").getDouble("median")
        val st = cold.optJSONObject("ttfaStats")
        val n = st?.optInt("n") ?: 1
        out.add(String.format(Locale.US,
            "cold ttfa median %.1f ms (model load median %.1f ms; %d %s, min %.1f, max %.1f, first %.1f with model load %.1f)",
            coldTtfa, coldTtfa - warmLabel, n, if (n == 1) "sample" else "samples",
            st?.optDouble("min", coldTtfa) ?: coldTtfa, st?.optDouble("max", coldTtfa) ?: coldTtfa,
            cold.optDouble("firstTtfa", coldTtfa), cold.optDouble("firstTtfa", coldTtfa) - warmLabel))
        return out
    }

    private fun check(ok: Boolean) {
        assertTrue("an utterance did not finish within $WAIT_S s", ok)
    }

    private companion object {
        const val HARNESS = "tts-latency/1"
        // en_US amy low: a real English voice at Piper's smallest quality, so a
        // run does not depend on which voice a phone happens to have.
        const val PREFERRED_VOICE = "en_US-amy-low"
        // Five cold samples: enough that one slow sample cannot set the number, few enough that the phase costs
        // about two seconds of a run that already speaks for minutes. -e evCold N overrides it.
        const val COLD_SAMPLES = 5
        // Ten, so the p90 is a real 90th percentile (nearest rank) and not the
        // maximum of five numbers wearing its name.
        const val ROUNDS = 10
        const val WAIT_S = 90L
        // Long enough for the cut of a 20 MB voice on an emulator (seconds, measured
        // 2-20 s), short enough that a voice that never cuts does not hold the run.
        const val SPLIT_WAIT_MS = 120_000L
        const val CATALOG_TIMEOUT_MS = 60_000L
        const val DOWNLOAD_TIMEOUT_MS = 300_000L
        const val MAX_DOWNLOAD_BYTES = 80_000_000L
    }
}
