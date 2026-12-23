package com.sachinbaria.easyvoice.testonly.stubengine;

import android.content.Intent;
import android.media.AudioFormat;
import android.os.IBinder;
import android.speech.tts.SynthesisCallback;
import android.speech.tts.SynthesisRequest;
import android.speech.tts.TextToSpeech;
import android.speech.tts.TextToSpeechService;
import android.speech.tts.Voice;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * THE TEST-ONLY STUB TTS ENGINE. Not part of Easy Voice; see this module's README.md.
 *
 * <p>It is an ordinary TTS engine whose behaviour is chosen by one word in
 * {@code files/mode}, which the harness writes with {@code run-as} before each
 * scenario:
 *
 * <ul>
 *   <li>{@code empty} (the default) -- the engine binds and its init succeeds, then it
 *       reports NO VOICES and refuses every language. This is the shape J-22 is
 *       about: an engine that answers SUCCESS before its voices load, so an app that
 *       waits for a voice that never comes waits for ever.</li>
 *   <li>{@code normal} -- one English voice, so the harness can tell "the app read
 *       this engine" apart from "the app could not".</li>
 *   <li>{@code slow} -- {@link #onBind} sleeps for two minutes before handing the
 *       binder over, so the client's init never arrives. That is the silence J-21
 *       names: installed and never connected is a timeout, and if the package is
 *       removed while the client waits it is not a timeout at all.</li>
 *   <li>{@code silent} -- the language IS available and there are still NO voices: setLanguage
 *       answers SUCCESS on an empty list. That is the owner's phone (a stale client), and it is
 *       the only mode that reaches the app's G2 check.</li>
 * </ul>
 *
 * <p>Every mode is read on each call, so one installed copy covers every scenario and
 * the harness never reinstalls to change behaviour.
 */
public class StubTtsService extends TextToSpeechService {
    private static final String TAG = "StubTtsEngine";
    /** The file, in this app's private storage, that chooses the behaviour. */
    public static final String MODE_FILE = "mode";
    /** How long {@code slow} holds the binder back: longer than any bound the app has. */
    private static final long SLOW_BIND_MS = 120000L;

    private String mode() {
        File file = new File(getFilesDir(), MODE_FILE);
        if (!file.isFile()) return "empty";
        try (InputStream in = new FileInputStream(file)) {
            byte[] buf = new byte[64];
            int n = in.read(buf);
            if (n <= 0) return "empty";
            return new String(buf, 0, n, "UTF-8").trim();
        } catch (Exception ex) {
            Log.w(TAG, "could not read the mode file", ex);
            return "empty";
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        if ("slow".equals(mode())) {
            Log.i(TAG, "slow mode: holding the binder back for " + SLOW_BIND_MS + " ms");
            try {
                Thread.sleep(SLOW_BIND_MS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
        return super.onBind(intent);
    }

    @Override
    public List<Voice> onGetVoices() {
        String mode = mode();
        // THE ASKER, IN THE LINE (owner via main, 2026-12-23): this line's own pid is the ENGINE's, so a
        // reader could not tell which of two clients was answered -- the app or the speak probe -- and run
        // 51320656644 was read as "the app stopped listening before the answer arrived" on exactly that.
        // The caller's pid is what separates them, and it is one field.
        Log.i(TAG, "onGetVoices in mode " + mode + " from pid " + android.os.Binder.getCallingPid());
        if ("normal".equals(mode)) {
            // THE FEATURES SET IS NOT OPTIONAL (owner via main, 2026-12-23). It was null, and AOSP's
            // Voice.writeToParcel does `new ArrayList<String>(mFeatures)`, which is a toArray() on a null
            // reference: the engine's answer threw on its way across the binder and the client saw only
            // "getVoices gave null". Every window where this mode was on, the app and the probe both got it.
            return Collections.singletonList(
                    new Voice("stub-eng-usa", Locale.US, 400, 100, false, Collections.<String>emptySet()));
        }
        // EMPTY, ON PURPOSE: init answered, and there is still nothing to speak with.
        return Collections.emptyList();
    }

    @Override
    protected String[] onGetLanguage() {
        return new String[] {"eng", "USA", ""};
    }

    @Override
    protected int onIsLanguageAvailable(String lang, String country, String variant) {
        if ("normal".equals(mode()) && "eng".equals(lang)) return TextToSpeech.LANG_AVAILABLE;
        // THE SHAPE THE OWNER'S PHONE SHOWS (2026-12-23): the language IS available, so setLanguage
        // answers SUCCESS, and the engine still lists no voices. That is what makes a stale client
        // indistinguishable from a cold one, and it is the one path the app's own client fix could not
        // reach until G2 -- no other mode in this stub produces it.
        if ("silent".equals(mode()) && "eng".equals(lang)) return TextToSpeech.LANG_AVAILABLE;
        return TextToSpeech.LANG_NOT_SUPPORTED;
    }

    @Override
    protected int onLoadLanguage(String lang, String country, String variant) {
        return onIsLanguageAvailable(lang, country, variant);
    }

    @Override
    protected void onStop() {
        // Nothing is ever queued: this engine speaks silence on purpose.
    }

    @Override
    protected void onSynthesizeText(SynthesisRequest request, SynthesisCallback callback) {
        int rate = 8000;
        // SynthesisCallback.start(sampleRateInHz, audioFormat, channelCount): the second
        // argument is the ENCODING, not the channel mask. Lint's WrongConstant caught the
        // first version of this line passing CHANNEL_OUT_MONO where the format belongs.
        int ok = callback.start(rate, AudioFormat.ENCODING_PCM_16BIT, 1);
        if (ok != TextToSpeech.SUCCESS) {
            callback.error();
            return;
        }
        // A tenth of a second of silence, so a client that speaks through this engine
        // gets a completed utterance instead of an error.
        byte[] silence = new byte[rate / 10 * 2];
        callback.audioAvailable(silence, 0, silence.length);
        callback.done();
    }
}
