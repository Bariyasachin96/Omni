package com.sachinbaria.easyvoice
import androidx.activity.ComponentActivity
import android.content.Intent
import android.os.Bundle
import android.speech.tts.TextToSpeech
// androidx ComponentActivity (2026-10-07), the base every other screen uses;
// both still finish inside onCreate, as Theme.NoDisplay requires.
class CheckVoiceData : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // GUARDED 2026-09-11. This activity is EXPORTED and is launched by every
        // screen reader and every TTS settings screen on the device, so a throw
        // here is an "app has stopped" dialog on somebody else's screen -- and for
        // a blind user a dialog they did not ask for is the worst kind of noise.
        // finish() must run whatever happens, or the caller waits on a result that
        // never arrives; setResult must too, or the caller is told nothing.
        //
        // The RESULT stays CHECK_VOICE_DATA_PASS on every path, and that is
        // deliberate rather than lazy: an empty list is a state callers already
        // handle (no language set up yet). Answering FAIL would be a NEW outcome:
        // it tells the caller to install voice data, and we declare no
        // INSTALL_TTS_DATA activity for it to launch.
        //
        // In a process where nothing has loaded the list yet it is read from the
        // file (2026-11-21): it answered an empty list there, AutoTTS's n.i(null,
        // true) too.
        val data = Intent()
        val available = try {
            LangStore.availableLanguagesOrStored(this)
        } catch (ex: Throwable) {
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "CheckVoiceData failed: " + ex.toString())
            ArrayList<String>()
        }
        data.putStringArrayListExtra(TextToSpeech.Engine.EXTRA_AVAILABLE_VOICES, available)
        setResult(TextToSpeech.Engine.CHECK_VOICE_DATA_PASS, data)
        finish()
    }
}

class GetSampleText : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // NO SENTENCE OF OUR OWN (owner, 2026-11-20: "auto TTS wala ... test ke
        // liye alag se ... text ... uski koi jarurat hi nahin hai ... directly
        // system ... lo"). Android Settings asks this for the example it plays when
        // Easy Voice is the preferred engine. Read in AOSP Settings
        // (TextToSpeechSettings.onSampleTextReceived): the sample starts as its own
        // getDefaultSampleString() -- the system's example sentence in the phone's
        // language -- and only a LANG_AVAILABLE answer with EXTRA_SAMPLE_TEXT
        // replaces it. So this answers LANG_NOT_SUPPORTED with no sentence, as
        // AOSP's Pico does for a language it has no sample for, and Settings plays
        // the system's own. The activity stays: with none at all Settings never
        // gets a result, and its Play button is not enabled. Nothing of the
        // caller's intent is read, so no extra of another app is unparcelled.
        setResult(TextToSpeech.LANG_NOT_SUPPORTED)
        finish()
    }
}
