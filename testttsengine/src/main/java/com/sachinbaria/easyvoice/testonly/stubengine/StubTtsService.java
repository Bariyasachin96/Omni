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
 * </ul>
 *
 * <p>Every mode is read on each call, so one installed copy covers every scenario and
 * the harness never reinstalls to change behaviour.
 */
public class StubTtsService extends TextToSpeechService {
    private static final String TAG = "StubTtsEngine";
    /** The one voice this engine has, named so the platform's own lookup can find it. */
    private static final String VOICE_NAME = "stub-eng-usa";
    /** Reads of the voice list a client gets BEFORE the voice appears, in {@code stale} mode. */
    private static final int STALE_EMPTY_READS = 2;
    /** Per calling pid, how many times that client has read the list: {@code stale} answers empty first. */
    private static final java.util.concurrent.ConcurrentHashMap<Integer, Integer> READS =
            new java.util.concurrent.ConcurrentHashMap<Integer, Integer>();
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
        int caller = android.os.Binder.getCallingPid();
        int seen = READS.containsKey(caller) ? READS.get(caller) : 0;
        READS.put(caller, seen + 1);
        Log.i(TAG, "onGetVoices in mode " + mode + " from pid " + caller + " read " + (seen + 1));
        // A MODE WITH A MEMORY (2026-12-23): the owner's shape is a client that got an EMPTY list and kept it,
        // on an engine that lists the voice afterwards. A mode that is always empty cannot produce it -- the
        // platform's setVoice would never find the voice, so setLanguage would fail in every mode.
        // THE OWNER'S SHAPE (2026-12-23, from his 1185 log): the language IS available, and the client's list
        // holds a voice whose name is not the one the platform asks for -- so setLanguage answers -2 while
        // isLanguageAvailable answers available. That is a stale client, and it needs no rebind to produce.
        if ("mismatch".equals(mode)) {
            return Collections.singletonList(new Voice(VOICE_NAME + "-old", Locale.US, 400, 100, false, Collections.<String>emptySet()));
        }
        if ("stale".equals(mode)) {
            if (seen < STALE_EMPTY_READS) {
                Log.i(TAG, "stale: empty for pid " + caller + " (read " + (seen + 1) + " of " + STALE_EMPTY_READS + ")");
                return Collections.emptyList();
            }
            return Collections.singletonList(new Voice(VOICE_NAME, Locale.US, 400, 100, false, Collections.<String>emptySet()));
        }
        if ("normal".equals(mode)) {
            // THE FEATURES SET IS NOT OPTIONAL (owner via main, 2026-12-23). It was null, and AOSP's
            // Voice.writeToParcel does `new ArrayList<String>(mFeatures)`, which is a toArray() on a null
            // reference: the engine's answer threw on its way across the binder and the client saw only
            // "getVoices gave null". Every window where this mode was on, the app and the probe both got it.
            return Collections.singletonList(
                    new Voice(VOICE_NAME, Locale.US, 400, 100, false, Collections.<String>emptySet()));
        }
        // EMPTY, ON PURPOSE: init answered, and there is still nothing to speak with.
        return Collections.emptyList();
    }

    @Override
    protected String[] onGetLanguage() {
        return new String[] {"eng", "USA", ""};
    }

    // THE PLATFORM ASKS FOR A VOICE BY NAME AND MUST BE ABLE TO FIND IT (2026-12-23, root cause from the CI
    // agent's read of AOSP): setLanguage on API 21+ does not call onLoadLanguage at all -- it goes through
    // setVoice: isLanguageAvailable, then getDefaultVoiceNameFor, then getVoice(name), which fetches the voice
    // list and looks for that name. Without this override the platform asks for "en", nothing matches, and
    // setLanguage returns -2 in EVERY mode. Every setLanguage against this stub was measuring the platform's
    // own name lookup rather than the app.
    // PUBLIC, not protected: TextToSpeechService declares it public (AOSP, api 21+), so a protected override
    // does not compile -- "cannot override ... in TextToSpeechService". Caught by the stub's own build.
    @Override
    public String onGetDefaultVoiceNameFor(String lang, String country, String variant) {
        if (onIsLanguageAvailable(lang, country, variant) >= TextToSpeech.LANG_AVAILABLE) return VOICE_NAME;
        return null;
    }

    @Override
    protected int onIsLanguageAvailable(String lang, String country, String variant) {
        if ("normal".equals(mode()) && "eng".equals(lang)) return TextToSpeech.LANG_AVAILABLE;
        if ("mismatch".equals(mode()) && "eng".equals(lang)) return TextToSpeech.LANG_AVAILABLE;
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
