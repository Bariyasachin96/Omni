package com.sachinbaria.easyvoice

import android.content.Context
import android.os.Process
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

// WHERE THE TIME BETWEEN "CLD2 loaded at start" AND THE FIRST PORT LINE GOES.
//
// This is a MEASUREMENT, not a gate. It asserts nothing about the wiring and
// nothing about timing: it drives the service through a TextToSpeech client the
// way PortWiringTest does, and writes one logcat line per phase so the phases
// can be subtracted from each other afterwards:
//
//   LAT|test|<phase>|<elapsedRealtimeNanos>
//
// The service writes the other half (svc|..., port|...) from
// tools/ci/latency-patch.py, which is applied on the CI runner and never
// committed to the app. Both halves are in one process - the instrumentation
// runs in com.sachinbaria.easyvoice - so the numbers share one monotonic clock
// and can be subtracted directly.
//
// COLD AND WARM IN ONE RUN (owner's brief, 2026-12-25). A first-run number on an
// emulator is mostly the emulator waking up, so the first pass is cold and the
// next six are warm: three of them rebuild the client (a fresh bind, a fresh
// onInit) and three speak on the client already connected. The difference
// between those three groups is what the client's own setup costs, and the
// difference between the cold pass and the warm ones is what the service's
// onCreate costs.
//
// WHAT IT CANNOT SAY: this is an API 34 x86_64 emulator with no voice data
// installed for any engine, so it is not the owner's phone and its milliseconds
// are not transferable to it. See the report.
@RunWith(AndroidJUnit4::class)
class PortLatencyTest {

    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun mark(name: String) {
        Log.i("EasyVoice", "LAT|" + name + "|" + SystemClock.elapsedRealtimeNanos())
    }

    private fun newClient(tag: String): TextToSpeech {
        val ready = CountDownLatch(1)
        mark("test|client-construct-start|" + tag)
        val tts = TextToSpeech(context, { status ->
            mark("test|onInit|" + tag + "|status=" + status)
            ready.countDown()
        }, "com.sachinbaria.easyvoice")
        mark("test|client-constructed|" + tag)
        ready.await(60, TimeUnit.SECONDS)
        return tts
    }

    private fun speakOnce(tts: TextToSpeech, tag: String, text: String) {
        val done = CountDownLatch(1)
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) { mark("test|onStart|" + tag) }
            override fun onDone(utteranceId: String?) { mark("test|onDone|" + tag); done.countDown() }
            override fun onStop(utteranceId: String?, interrupted: Boolean) { done.countDown() }
            @Deprecated("the platform's own signature") override fun onError(utteranceId: String?) { done.countDown() }
        })
        mark("test|speak|" + tag)
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, tag)
        mark("test|speak-returned|" + tag)
        done.await(30, TimeUnit.SECONDS)
    }

    @Test
    fun whereTheTimeGoes() {
        mark("test|process-start-ms|" + Process.getStartElapsedRealtime())
        mark("test|method-entry")
        EasyVoiceLogger.init(context)
        LangStore.ensureLoaded(context)
        // mix: the one shape that reaches PortDirect.records, the entry point the
        // 340 ms was measured against.
        EasyVoiceTtsService.modeInt = 4
        mark("test|setup-done")

        // COLD: the first bind in this process, so the service's onCreate runs here.
        var tts = newClient("cold")
        speakOnce(tts, "cold", "Hello 12345 world")

        // WARM, a fresh client each time: bind + onInit, no service onCreate.
        for (i in 1..3) {
            tts.shutdown()
            tts = newClient("warm-client-" + i)
            speakOnce(tts, "warm-client-" + i, "Hello 12345 world")
        }

        // WARM, the client already connected: no bind, no onInit, just the utterance.
        for (i in 1..3) speakOnce(tts, "warm-same-" + i, "Hello 12345 world")

        tts.shutdown()
        mark("test|done")
    }
}
