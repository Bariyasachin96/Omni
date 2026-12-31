package com.sachinbaria.easyvoice

import com.sun.jna.Callback
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.NativeLong
import com.sun.jna.Pointer
import com.sun.jna.Structure
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.AutoCloseable

// ==========================================================================
//  PHONON'S ENGINE, AS THE APP USES IT: a JNA binding to libptts_ffi.so, which ships in this tree at
//  app/src/main/jniLibs/<abi>/ (docs/phonon-library.md says which build it is). This is upstream's own wrapper
//  (xn-ptts android/PhononTTS.kt), cut down to the calls this app makes - their tts-engine app, its Activity and its UI
//  are NOT here - and with two things added that their file does not have: a load that cannot crash the app, and the
//  two size_t widths the third ABI needs.
//
//  WHY JNA AND NOT JNI: the library exports twenty-three C calls with a callback and a struct. A hand-written JNI bridge
//  would be a C++ file in this tree that has to be kept in step with a library we do not build; JNA names the same
//  calls in Kotlin, and upstream ships exactly this binding. It is the platform's answer for calling a C library from
//  Java without writing JNI (java.lang.foreign is Android 15+ only, and the app's floor is 26).
//
//  WHAT WAS LEFT OUT OF THEIR FILE, AND WHY (their file is 147 lines; this is the part this app uses):
//    setLanguage   - one language is catalogued today (English), and it is the one the model was loaded with.
//    setTemperature, setSeed - nothing in this app's speech settings reaches the sampler.
//    languages     - the catalogue knows each voice's language; asking the model again would be a second answer.
//    all STT       - ptts_stt_* is another engine (transcription) and another feature.
//  KEPT, because they are the engine as far as this app is concerned: ptts_new, ptts_speak with its frame callback,
//  ptts_voices, ptts_set_voice, ptts_add_voice, ptts_last_error and ptts_free.
//
//  addVoice CAME BACK ON 2027-01-01, and the reason it was dropped is the reason it is needed: the voices a checkpoint
//  ships in its own folder arrive with the download, and the 165 voices in gradium/phonon-voices do not - they are one
//  .safetensors each, added by name, which is what ptts_add_voice is for. It was also the only way to answer a licence
//  question with evidence rather than a reading of a README: the C API refuses a voice made for another model, so
//  whether a French voice loads on 31m-en is a fact this call reports.
// ==========================================================================

/** One loaded Phonon model. Loading is the slow part, so keep one and reuse it; [close] it when done.
 *
 *  Every call blocks, so call them off the main thread and from one thread at a time.
 *
 *  @param modelDir a checkpoint folder: tokenizer.json, the weights and the default voice.
 *  @param lang how to normalize text: the code the checkpoint was trained for.
 */
class PhononTTS private constructor(private var handle: Pointer?) : AutoCloseable {

    private var onAudio: (FloatArray) -> Boolean = { true }

    // Set by cancelSpeech(), read by the frame callback: returning false from it is how the library is told to stop
    // making sound, and it is the only way to end an utterance that is already being generated.
    @Volatile private var stopRequested = false

    // What onAudio threw. JNA would log it and hand native code `false`, which reads as "stop", so speak() would return
    // as if nothing went wrong: keep it, stop, and rethrow it from speak().
    private var thrown: Throwable? = null

    // A field rather than a local, so the callback outlives every call that hands it to native code.
    private val onFrame = Lib.FrameFn { pcm, n, _ ->
        try {
            if (stopRequested) return@FrameFn false
            onAudio(pcm.getFloatArray(0, n.toInt()))
        } catch (t: Throwable) {
            thrown = t
            false
        }
    }

    // Read once and kept, because ptts_voices hands out a borrowed block that addVoice invalidates: after a voice is
    // added the block the old list came from is not there to read again.
    private var namesCache: List<String>? = null

    /** The voices this checkpoint ships, sorted, as the model lists them. */
    val voices: List<String>
        get() = namesCache ?: names(lib().ptts_voices(open())).also { namesCache = it }

    private fun names(block: Pointer): List<String> {
        val out = ArrayList<String>()
        var offset = 0L
        while (true) {
            val name = block.getString(offset, "UTF-8")
            if (name.isEmpty()) return out
            out += name
            offset += name.toByteArray(Charsets.UTF_8).size + 1
        }
    }

    /** Speak in [name], one of [voices], from now on. */
    fun setVoice(name: String) = check(lib().ptts_set_voice(open(), name))

    /** Add the voice file at [path] as [name], replacing a voice of that name. The file can be anywhere.
     *
     *  ptts.h: "A file made for another model is refused." A refusal is a [IllegalStateException] carrying the
     *  library's own message, because that message is the answer to the question - which model this file was made
     *  for - and swallowing it would turn a fact into a false. On success [voices] is re-read, since the block
     *  ptts_voices returned before is invalid after it. */
    fun addVoice(name: String, path: String) {
        check(lib().ptts_add_voice(open(), name, path))
        namesCache = null
    }

    /** Speak [text], handing [onAudio] each piece of audio as soon as it is made: 24 kHz mono floats in [-1, 1].
     *  Return false from [onAudio] to stop early. [onAudio] must not call back into this object. */
    fun speak(text: String, onAudio: (FloatArray) -> Boolean): Result {
        this.onAudio = onAudio
        thrown = null
        stopRequested = false
        val out = Result()
        val ok = lib().ptts_speak(open(), text, onFrame, null, out)
        thrown?.let {
            thrown = null
            throw it
        }
        check(ok)
        return out
    }

    /** Stop the utterance being made, from any thread: the next frame the library hands over ends it. */
    fun cancelSpeech() { stopRequested = true }

    override fun close() {
        handle?.let { lib().ptts_free(it) }
        handle = null
    }

    private fun open() = handle ?: throw IllegalStateException("PhononTTS is closed")

    // The library this model came from. It loaded, or this object would not exist.
    private fun lib(): Lib = library() ?: throw IllegalStateException("Phonon's library is not loaded")

    // A C `bool` is one byte; JNA's Boolean is four, which would misread the return.
    private fun check(ok: Byte) {
        if (ok.toInt() == 0) throw IllegalStateException(lib().ptts_last_error(handle))
    }

    /** One utterance's timings: `PttsResult` in ptts.h. `samples` is a `size_t`, which is 4 bytes on armeabi-v7a and 8
     *  on arm64 - [NativeLong] is the width the platform says, where a Kotlin `Long` would be 8 on both and would read
     *  the whole struct at the wrong offsets on the 32-bit build. */
    @Structure.FieldOrder("frames", "samples", "ttfaMs", "totalMs")
    class Result : Structure() {
        @JvmField var frames: Int = 0
        @JvmField var samples: NativeLong = NativeLong(0)
        @JvmField var ttfaMs: Double = 0.0
        @JvmField var totalMs: Double = 0.0
    }

    /** ptts.h, the seven calls this app makes. */
    @Suppress("FunctionName")
    private interface Lib : Library {
        fun ptts_new(dir: String, unit: Int, lang: String): Pointer?
        fun ptts_speak(h: Pointer, text: String, cb: FrameFn, user: Pointer?, out: Result): Byte
        fun ptts_voices(h: Pointer): Pointer
        fun ptts_set_voice(h: Pointer, name: String): Byte
        fun ptts_add_voice(h: Pointer, name: String, path: String): Byte
        fun ptts_last_error(h: Pointer?): String?
        fun ptts_free(h: Pointer)

        /** `PttsFrameFn`. `n` is a `size_t`: [NativeLong], for the same reason as [Result.samples]. */
        fun interface FrameFn : Callback {
            fun invoke(pcm: Pointer, n: NativeLong, user: Pointer?): Boolean
        }
    }

    companion object {
        /** 24 kHz mono floats, which is what ptts_speak hands out. */
        const val SAMPLE_RATE = 24_000

        /** THE THREAD COUNT, AND IT IS UPSTREAM'S NUMBER, NOT OURS (2026-12-31). Their Android README sets
         *  RAYON_NUM_THREADS=2 before the first ptts_new and says why: the default is one thread per core, which is too
         *  many on phones that mix fast and slow cores, and they end with "Measure on your target phones". Nobody has
         *  measured this app's phones yet, so 2 is a suggestion being followed, not a measurement - and this line is
         *  where it changes when someone does measure. It has to be set before the first model loads, because the
         *  library reads it once when it starts its thread pool. */
        private const val RAYON_THREADS = "2"

        @Volatile private var loaded: Lib? = null
        @Volatile private var loadTried = false
        private val threadsSet = AtomicBoolean(false)

        /** WHETHER PHONON CAN SPEAK ON THIS DEVICE AT ALL. False when the library is not in the APK for this ABI (an
         *  x86_64 emulator, or a 32-bit phone if its build turns out not to load), and false when it is there but
         *  cannot be loaded. Every caller asks this before offering Phonon; nothing else loads the library. */
        fun available(): Boolean = library() != null

        /** A loaded model, or null when this device has no working Phonon - never a throw for a missing library. A
         *  library that IS there and refuses this folder throws instead: that is a broken install, and the message says
         *  which file. */
        fun load(modelDir: String, lang: String): PhononTTS? {
            val lib = library() ?: return null
            setThreadsOnce()
            val handle = lib.ptts_new(modelDir, PTTS_UNIT_CPU, lang) ?: return null
            return PhononTTS(handle)
        }

        // ptts.h: PTTS_UNIT_CPU is 0 (PTTS_UNIT_ANE is 2). The CPU engine is the only unit this app has - the other is
        // Apple's Neural Engine, and there is none here.
        private const val PTTS_UNIT_CPU = 0

        /** THE ONE PLACE THE LIBRARY IS LOADED, AND IT CANNOT THROW (2026-12-31). Native.load raises
         *  UnsatisfiedLinkError when the .so is not in the APK for this ABI and ExceptionInInitializerError when it is
         *  there and its dependencies are not - both are Errors, so a `catch (Exception)` here would let them through
         *  and take the process down on a 32-bit phone whose library we have never run. The answer is a state, cached:
         *  a device without Phonon is asked once, not once per tap. */
        private fun library(): Lib? {
            loaded?.let { return it }
            if (loadTried) return null
            synchronized(this) {
                loaded?.let { return it }
                if (loadTried) return null
                loadTried = true
                loaded = try {
                    Native.load("ptts_ffi", Lib::class.java)
                } catch (t: Throwable) {
                    EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Phonon: the library did not load: " + t)
                    null
                }
                return loaded
            }
        }

        // SET BEFORE THE FIRST ptts_new, AND ONLY IF NOTHING ELSE SET IT: another engine in the same process may have
        // chosen a number already, and a second setenv would be this app overruling it.
        private fun setThreadsOnce() {
            if (!threadsSet.compareAndSet(false, true)) return
            try {
                if (android.system.Os.getenv("RAYON_NUM_THREADS") == null) {
                    android.system.Os.setenv("RAYON_NUM_THREADS", RAYON_THREADS, true)
                }
            } catch (t: Throwable) {
                // A thread count that cannot be set costs the default (one per core), not the engine.
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Phonon: RAYON_NUM_THREADS not set: " + t)
            }
        }
    }
}
