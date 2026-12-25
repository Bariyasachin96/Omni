package com.sachinbaria.easyvoice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.RequiresApi
import androidx.core.content.getSystemService

// ==========================================================================
//  THE AUDIO FOCUS THIS APP TAKES FOR THE SOUND IT MAKES ITSELF
//  (owner, 2026-12-22: the Piper engine must behave like a proper Android
//  engine -- audio focus, interruption and ducking when a call or another app
//  takes the audio, and resuming afterwards, are named in that request.)
//
//  WHAT THE SERVICE STILL DOES NOT DO, AND WHY THE 2026-10-15 DECISION STANDS.
//  An utterance the SCREEN READER asks for is the reader's own speech, and the
//  reader takes focus for it: TalkBack's SpeechControllerImpl.handleSpeechStarting
//  requests AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK and handleSpeechCompleted
//  abandons it. A request of ours would take the audio from the reader we are
//  speaking for, and AutoTTS's permanent AUDIOFOCUS_GAIN at service creation
//  silenced the user's music for good. So the TTS path asks for nothing, exactly
//  as before -- see EasyVoiceTtsService.onCreate, which says so where the
//  request used to be.
//
//  WHAT THIS FILE IS FOR. Two sounds are this APP's own and nobody else's:
//
//    * the voice sample on "Download Piper voices" (a MediaPlayer streaming
//      the recording the voice's publisher publishes of it), and
//    * the Test sentence on the voice screen, which this app asks its OWN engine
//      for through a TextToSpeech client it owns.
//
//  Until 2026-12-22 neither took the audio, and the consequences are the ones
//  Android's audio-focus contract exists to prevent: a ringing call, a
//  navigation prompt or another app's speech played over the sample and over the
//  Test sentence, whatever was playing went on under them at full volume, and a
//  call that arrived mid-sentence was read over instead of stopping it. Nothing
//  in the framework stops an app's own MediaPlayer or AudioTrack when someone
//  else takes the audio: a focus LOSS is a MESSAGE, and an app that never asked
//  for focus never gets one.
//
//  THE GAIN TYPE IS AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK, deliberately. This app's
//  sounds are short and its own speech has to stay audible: a transient request
//  lets whatever is playing DUCK instead of stop (a podcast comes back at once
//  instead of being lost), and it never asks the reader to give up the speech it
//  is making. A refused request is not fatal -- the sound still plays, because a
//  screen reader user who pressed Test must hear something -- and a request the
//  framework delays is granted later, with a GAIN.
//
//  WHAT EACH EVENT MEANS (AudioManager's own constants):
//    GAIN                        -> full volume again, and a paused sound resumes
//    LOSS_TRANSIENT_CAN_DUCK     -> lower our own volume (a voice sample does; a
//                                   spoken sentence is left at full volume,
//                                   because quiet speech is unusable speech)
//    LOSS_TRANSIENT              -> stop: a call or another app has the audio
//    LOSS                        -> end: the audio is gone for good, and so is
//                                   the request
//
//  THE THREAD. Every listener call arrives on the MAIN thread. The API 26+
//  callback is posted to the Handler this object gives it, and the legacy one
//  (Android 7) arrives on a binder thread, so onFocusChange moves every event to
//  the main looper itself -- where both sounds live (a MediaPlayer, and a
//  Compose screen's state).
// ==========================================================================
class AudioFocus(
    context: Context,
    private val attributes: AudioAttributes,
    private val listener: Listener
) {
    // What a sound does when the audio moves. All four arrive on the main thread.
    interface Listener {
        // Another app asked to be heard over us, and allows ducking.
        fun onDuck()
        // The sound may be at full volume again (and resume, if it stopped).
        fun onUnduck()
        // A call or another app took the audio: our sound stops for now.
        fun onPause()
        // The audio is gone for good: our sound ends.
        fun onStop()
    }

    // A sound the app plays itself, as the two listeners below see it. The
    // activities implement it over a MediaPlayer and over their Test client; the
    // harness implements it over a recorder.
    interface Sound {
        val playing: Boolean
        fun setVolume(volume: Float)
        fun pause()
        fun resume()
        // Gone for good: stop it and put its screen's button back.
        fun end()
    }

    // A SAMPLE: another app's prompt lowers it, a call or another app's own sound
    // pauses it, and it plays on from where it stopped when the audio comes back
    // (the voice preview, PiperVoicesActivity).
    class Sample(private val sound: () -> Sound?) : Listener {
        private var paused = false
        override fun onDuck() { sound()?.setVolume(DUCKED) }
        override fun onUnduck() {
            val s = sound() ?: return
            s.setVolume(1f)
            if (paused) {
                paused = false
                s.resume()
            }
        }
        override fun onPause() {
            val s = sound() ?: return
            if (!s.playing) return
            paused = true
            s.pause()
        }
        override fun onStop() {
            paused = false
            sound()?.end()
        }
        // THE OUTPUT LEFT (headphones out, a Bluetooth speaker gone): the platform's
        // ACTION_AUDIO_BECOMING_NOISY. A sample is an audition, not something to keep
        // playing into a room that can now hear it, so it ENDS rather than pausing --
        // there is nothing to resume into -- and end() is the ending that also puts
        // the screen's button back.
        fun noisy() {
            paused = false
            sound()?.end()
        }
        // The sample ended by itself (it played to its end, it failed, the screen
        // left): nothing of it is left to resume.
        fun ended() { paused = false }
    }

    // A SENTENCE THIS APP SAYS ITSELF (the Test on the voice screen). Speech is
    // left at full volume when another app ducks; a transient loss stops it and
    // it is said again FROM ITS START when the audio comes back, because a TTS
    // client cannot resume mid-utterance and a half sentence is worse than none.
    // `inFront` is the screen's own answer to "is this still the screen the user
    // is on" -- a sentence is never said into another screen.
    class Sentence(
        private val say: (String) -> Unit,
        private val stop: () -> Unit,
        private val inFront: () -> Boolean
    ) : Listener {
        private var last: String? = null
        private var cut: String? = null
        private var speaking = false
        // Handed to the client (from the Test button, just before speak()). A new
        // press also drops a sentence an interruption cut: the user asked for this
        // one now. It counts as being said FROM HERE, not from the client's
        // onStart: this app's own engine deliberately never starts the utterance's
        // callback (see EasyVoiceTtsService.finishCallback), so onStart is not a
        // signal that can be relied on -- onDone is, and it arrives when the sound
        // has actually played.
        fun spoken(text: String) { last = text; cut = null; speaking = true }
        // The client's own progress: the sentence has begun (when an engine says
        // so), or is over.
        fun started() { speaking = true }
        fun finished() { speaking = false; cut = null }
        override fun onDuck() { }
        override fun onUnduck() {
            val text = cut ?: return
            cut = null
            if (!inFront() || text.isEmpty()) return
            say(text)
        }
        override fun onPause() {
            if (!speaking) return
            speaking = false
            cut = last
            stop()
        }
        override fun onStop() { ended() }
        // The audio is gone for good, or the screen is leaving: the sentence ends
        // here and is not said again.
        fun ended() {
            speaking = false
            cut = null
            last = null
            stop()
        }
    }

    private val app: Context = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val change = AudioManager.OnAudioFocusChangeListener { c -> onFocusChange(c) }
    // The API 26+ request lives in its own class, so that no AudioFocusRequest
    // type is touched on Android 7: AudioFocusRequest is API 26, and the crash of
    // 2026-09-10 was exactly this class, built bare in the service's onCreate.
    // The request is a DESCRIPTION, not a grant: it is made once and asked for
    // again as it is.
    private var modern: Modern? = null
    private var asked = false
    @Volatile private var held = false

    fun held(): Boolean = held

    // Asks for the audio and answers whether it was granted. False -- refused,
    // delayed, or no AudioManager -- still means the request stands: a delayed
    // one is granted later, and the answer is delivered to the listener.
    //
    // AUDIOFOCUS_REQUEST_DELAYED LEAVES NOTHING WAITING TO BE STARTED, on purpose.
    // The sound is not held back for the answer (a refused or delayed request still
    // plays: see the note above), so when the GAIN that follows arrives there is
    // nothing paused or cut to resume -- the listener's onUnduck finds nothing to
    // do, which is the correct answer rather than a gap.
    fun request(): Boolean {
        if (held) return true
        val am = app.getSystemService<AudioManager>() ?: return false
        val granted = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) request26(am) else requestLegacy(am)
        } catch (ex: Throwable) {
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "audio focus: " + ex.toString())
            false
        }
        asked = true
        held = granted
        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) {
            "audio focus: " + (if (granted) "granted" else "not granted") + " for the app's own sound"
        }
        return granted
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun request26(am: AudioManager): Boolean {
        val made = modern ?: Modern(
            AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(attributes)
                .setOnAudioFocusChangeListener(change, main)
                // CAN_DUCK is answered by the listener itself (a sample lowers its
                // own volume, speech does not), so it is asked for rather than
                // replaced by a pause the framework would have to undo for us.
                .setWillPauseWhenDucked(false)
                .build()
        ).also { modern = it }
        return am.requestAudioFocus(made.request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    // Android 7 and older (minSdk 24): the legacy request, whose listener arrives
    // on a binder thread -- onFocusChange moves it to the main one.
    //
    // ITS STREAM IS STREAM_MUSIC, AND THAT IS NOT A SLIP. The legacy API takes a
    // stream type and nothing else, and the stream an accessibility sound belongs
    // to (STREAM_ACCESSIBILITY) is API 26 -- the same level as the request above.
    // So on 24/25 the request is CLASSIFIED as media while the sound itself still
    // plays with the accessibility attributes, which is what decides its route and
    // its volume; the stream here only says how the request is treated in the
    // focus stack, and there is no other value that could say it better.
    @Suppress("DEPRECATION")
    private fun requestLegacy(am: AudioManager): Boolean =
        am.requestAudioFocus(change, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK) ==
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED

    // Gives the audio back. Called when the sound ends, and never left to the
    // process: a request that outlives its sound keeps the next app's music
    // ducked for as long as we live -- the AutoTTS defect in miniature.
    fun abandon() {
        if (!asked) return
        asked = false
        held = false
        val am = app.getSystemService<AudioManager>() ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) abandon26(am) else abandonLegacy(am)
        } catch (ex: Throwable) {
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "audio focus: " + ex.toString())
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun abandon26(am: AudioManager) {
        modern?.let { am.abandonAudioFocusRequest(it.request) }
    }

    @Suppress("DEPRECATION")
    private fun abandonLegacy(am: AudioManager) {
        am.abandonAudioFocus(change)
    }

    private fun onFocusChange(c: Int) {
        main.post {
            when (c) {
                AudioManager.AUDIOFOCUS_GAIN -> {
                    held = true
                    listener.onUnduck()
                }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> listener.onPause()
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> listener.onDuck()
                AudioManager.AUDIOFOCUS_LOSS -> {
                    held = false
                    asked = false
                    listener.onStop()
                }
            }
        }
    }

    // API 26+ only (see the field's note).
    @RequiresApi(Build.VERSION_CODES.O)
    private class Modern(val request: AudioFocusRequest)
}

// How far a sample goes down while another app's prompt is heard over it: it
// stays audible, which is what a ducking request asks for.
private const val DUCKED = 0.2f

// THE ATTRIBUTES OF THE SPEECH THIS APP MAKES ITSELF. The same pair the service
// builds for its own playback (EasyVoiceTtsService.accessibilitySpeech), so the
// Test sentence and a voice sample are routed exactly like the screen reader's
// own speech: the phone speaker while Bluetooth carries media (PhoneSpeakerRoute),
// the wired headset when one is plugged in, and Bluetooth only when nothing else
// asks for a device. Media attributes put both on the MEDIA route instead, which
// is a different device from the reader's voice on exactly the phone the owner
// described -- Bluetooth speakers carrying the music while the screen reader
// talks on the phone.
//
// It also keeps the volume keys where the user left them: accessibility speech
// follows STREAM_ACCESSIBILITY, the level they set for their screen reader,
// rather than STREAM_MUSIC.
object AppSpeech {
    val accessibility: AudioAttributes by lazy {
        AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
    }
}
