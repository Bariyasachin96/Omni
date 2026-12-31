package com.sachinbaria.easyvoice
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
// Where the screen is comes from the framework's saved state, not the intent (owner, 2026-12-24). CODE_NOTES, VOICESETUP SLICE QZ.
private const val SAVED_LANG_INDEX = "lang_index_now"
class VoiceSetupActivity : EvActivity() {
    // The Test is this app's own sound: it takes the audio, stops and resumes with it, and repeats only while inFront. CODE_NOTES, VOICESETUP SLICE RH.
    private var inFront = false
    private val sentence by lazy {
        AudioFocus.Sentence(
            say = { text ->
                try { testTts?.speak(text, android.speech.tts.TextToSpeech.QUEUE_FLUSH, null, "EasyVoice_Test") }
                catch (ex: Exception) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "test again: " + ex.toString()) }
            },
            stop = { try { testTts?.stop() } catch (_: Exception) { } },
            inFront = { inFront }
        )
    }
    private val testFocus by lazy { AudioFocus(this, SpeechRoute.accessibility, sentence) }
    // THE PUBLISHER'S OWN RECORDING, BEHIND THE ONE TEST BUTTON (2026-12-31, owner through main: "fold Preview into the
    // Test button"). Test speaks the composed voice when it is on the phone and plays the publisher's sample when it is
    // not, so a voice can be heard before it is downloaded. This is the machinery the deleted Piper voices screen had -
    // MediaPlayer on the accessibility route, the audio asked for and given back, the output leaving ends the sample -
    // and it lives here rather than in the composable because this screen's audio focus already lives here.
    private var previewPlayer: MediaPlayer? = null
    private var previewFailed: (() -> Unit)? = null
    private val previewSound = object : AudioFocus.Sound {
        override val playing: Boolean
            get() = try { previewPlayer?.isPlaying == true } catch (_: Exception) { false }
        override fun setVolume(volume: Float) { try { previewPlayer?.setVolume(volume, volume) } catch (_: Exception) { } }
        override fun pause() { try { previewPlayer?.pause() } catch (_: Exception) { } }
        override fun resume() { try { previewPlayer?.start() } catch (_: Exception) { stopPreview() } }
        override fun end() { stopPreview() }
    }
    private val previewSample by lazy { AudioFocus.Sample { previewSound } }
    private val previewNoisy = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) previewSample.noisy()
        }
    }
    private var previewNoisyRegistered = false
    private val previewFocus by lazy { AudioFocus(this, SpeechRoute.accessibility, previewSample) }

    // Plays it, or says it cannot. A Test that does nothing and says nothing is the fault he named: for a reader who
    // navigates by ear an empty press is indistinguishable from a broken screen, so every failure path here answers.
    private fun playPreview(url: String, onFail: () -> Unit) {
        // ONE SOUND AT A TIME ON THIS SCREEN (2026-12-31, owner through main): the Test sentence and the publisher's
        // sample are two sounds with two owners, and pressing Test on a downloaded voice and then on one that is not
        // left both playing at once. Whichever starts stops the other first, the same way leaving the screen gives the
        // audio back.
        stopTest()
        stopPreview()
        val mp = MediaPlayer()
        previewFailed = onFail
        try {
            // Accessibility speech, not media: the sample is the voice the screen reader will use, so it goes to the
            // same device the reader's voice goes to.
            mp.setAudioAttributes(SpeechRoute.accessibility)
            mp.setDataSource(url)
            mp.setOnPreparedListener { if (previewPlayer === it) it.start() }
            mp.setOnCompletionListener { if (previewPlayer === it) stopPreview() }
            mp.setOnErrorListener { which, _, _ ->
                if (previewPlayer === which) { stopPreview(); reportPreviewFailed() }
                true
            }
            previewPlayer = mp
            previewSample.ended()
            previewFocus.request()
            try {
                ContextCompat.registerReceiver(this, previewNoisy,
                    IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_NOT_EXPORTED)
                previewNoisyRegistered = true
            } catch (_: Throwable) { }
            mp.prepareAsync()
        } catch (ex: Exception) {
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "preview: " + ex.toString())
            if (previewPlayer === mp) stopPreview() else try { mp.release() } catch (_: Exception) { }
            reportPreviewFailed()
        }
    }
    // Said once per failure: the flag is taken before the call so a second error on a dying player cannot say it twice.
    private fun reportPreviewFailed() {
        val failed = previewFailed
        previewFailed = null
        try { failed?.invoke() } catch (_: Throwable) { }
    }
    private fun stopPreview() {
        if (previewNoisyRegistered) {
            previewNoisyRegistered = false
            try { unregisterReceiver(previewNoisy) } catch (_: Throwable) { }
        }
        previewSample.ended()
        previewFocus.abandon()
        val mp = previewPlayer ?: return
        previewPlayer = null
        try { mp.stop() } catch (_: Exception) { }
        try { mp.release() } catch (_: Exception) { }
    }
    private var testTts: android.speech.tts.TextToSpeech? = null
    // State now, not a local, so Previous/Next can move within this one screen.
    private var langIndex by mutableIntStateOf(-1)
    private var total by mutableIntStateOf(0)
    // App voice configuration: the same screen walking one app's languages and saving into that app's setup; null is the main voice (owner, 2026-11-10). CODE_NOTES, VOICESETUP SLICE RI.
    private var appPkg: String? = null
    private var appName = ""
    // The sample is asked for by this Activity only; the launcher is registered in onCreate, before STARTED. CODE_NOTES, VOICESETUP SLICE RA.
    private var sampleLauncher: ActivityResultLauncher<Intent>? = null
    private var pendingSampleKey: String? = null
    private var pendingSampleRetry: (() -> Unit)? = null
    private var pendingSampleLocale: java.util.Locale? = null
    // The Test waits on this screen, not the service's synthesis thread (2026-12-11). CODE_NOTES, VOICESETUP SLICE RB.
    private val testClientReady = MutableStateFlow(false)
    private var pendingTest: Job? = null
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // This screen persists in onPause, so it never runs with unloaded statics. CODE_NOTES, VOICESETUP SLICE RR.
        LangStore.ensureLoaded(this)
        // THE CATALOGUE IS AN ASSET, SO IT IS READ HERE AND NOT WHEN THE READER ASKS: the setup screen lists a Piper
        // country even when none of its voices is on the phone, and an undownloaded voice has to be a choice before it
        // can be downloaded (2026-12-31).
        PiperVoices.loadCatalog(this)
        // Only rows this screen loaded are written; memory left by an earlier visit is dropped before the first frame (owner, 2026-11-20). CODE_NOTES, VOICESETUP SLICE RJ.
        LangStore.currentVoiceRows = emptyList()
        testTts = android.speech.tts.TextToSpeech(this, { testClientReady.value = true }, BuildConfig.APPLICATION_ID)
        // The Test speaks with the reader's own attributes, so it is heard where the reader is (2026-12-22). CODE_NOTES, VOICESETUP SLICE RK.
        try { testTts?.setAudioAttributes(SpeechRoute.accessibility) }
        catch (ex: Exception) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "test client attributes: " + ex.toString()) }
        // The audio goes back on every ending, or a finished request keeps the next app's music ducked. CODE_NOTES, VOICESETUP SLICE RS.
        try {
            testTts?.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) { sentence.started() }
                override fun onDone(utteranceId: String?) { sentence.finished(); testFocus.abandon() }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) { sentence.finished(); testFocus.abandon() }
                override fun onError(utteranceId: String?, errorCode: Int) { sentence.finished(); testFocus.abandon() }
                // Stopped from here (an interruption, or this screen leaving): the audio is given back by whoever stopped it.
                override fun onStop(utteranceId: String?, interrupted: Boolean) { sentence.finished() }
            })
        } catch (ex: Exception) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "test client listener: " + ex.toString()) }
        sampleLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val key = pendingSampleKey; pendingSampleKey = null
            val retry = pendingSampleRetry; pendingSampleRetry = null
            val locale = pendingSampleLocale; pendingSampleLocale = null
            // Only LANG_AVAILABLE, and only a sentence in the language's own script, counts as a sample. CODE_NOTES, VOICESETUP SLICE RC.
            val offered = if (result.resultCode != android.speech.tts.TextToSpeech.LANG_AVAILABLE) null
                else try { result.data?.getStringExtra(android.speech.tts.TextToSpeech.Engine.EXTRA_SAMPLE_TEXT) } catch (_: Throwable) { null }
            val text = offered?.takeIf { locale == null || EngineSample.fitsLanguage(it, locale) }
            if (offered != null && text == null) EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Sample from " + key + " is not in " + locale + "'s script -- using the built-in one" }
            // "" is written on every answered launch, so a declining engine is asked once. CODE_NOTES, VOICESETUP SLICE RT.
            if (key != null) EngineSample.put(key, text ?: "")
            try { retry?.invoke() } catch (_: Throwable) { }
        }
        langIndex = intent.getIntExtra(IntentExtras.LANG_INDEX, -1)
        appPkg = intent.getStringExtra(IntentExtras.APP_PKG)?.takeIf { it.isNotEmpty() }
        val forApp = appPkg
        if (forApp != null) {
            appName = appLabel(packageManager, forApp)
            total = EasyVoiceTtsService.perAppSetups[forApp]?.langs?.size ?: 0
        } else {
            val modeInt = modeIntOf(LangStore.readingMode())
            // The list rebuilt here is the one Configuration shows and the same list to walk. CODE_NOTES, VOICESETUP SLICE RU.
            total = voiceLanguageLabels(this, modeInt).size
        }
        // The language on screen survives recreation, only from a saved state, clamped to the rebuilt list. CODE_NOTES, VOICESETUP SLICE RL.
        savedInstanceState?.getInt(SAVED_LANG_INDEX)?.let { if (it in 0 until total) langIndex = it }
        // applyTitle() is deliberately not called on entry: the window already announces the manifest title. CODE_NOTES, VOICESETUP SLICE RV.
        setContent {
            EasyVoiceTheme {
                val testScope = rememberCoroutineScope()
                val goTo: (Int) -> Unit = { target ->
                    if (target >= 0 && target < total) {
                        // A Test still waiting for its engine belongs to the language being left: dropped, never said later.
                        pendingTest?.cancel(); pendingTest = null
                        // Persist before switching: VoiceRows.load replaces the rows for the language being left. CODE_NOTES, VOICESETUP SLICE RD.
                        persistCurrent()
                        langIndex = target
                        applyTitle()
                    }
                }
                // A swipe moves one language, acted on once at SWIPE_THRESHOLD; leftwards is Next (owner, 2026-10-29). CODE_NOTES, VOICESETUP SLICE RE.
                val swipeThresholdPx = with(LocalDensity.current) { SWIPE_THRESHOLD.toPx() }
                var dragTotal by remember { mutableFloatStateOf(0f) }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .draggable(
                            orientation = Orientation.Horizontal,
                            state = rememberDraggableState { delta -> dragTotal += delta },
                            onDragStarted = { dragTotal = 0f },
                            onDragStopped = {
                                if (dragTotal <= -swipeThresholdPx) goTo(langIndex + 1)
                                else if (dragTotal >= swipeThresholdPx) goTo(langIndex - 1)
                                dragTotal = 0f
                            }
                        )
                ) {
                    // key() rebuilds the subtree on a language change, or the previous language's remembered rows would show. CODE_NOTES, VOICESETUP SLICE RM.
                    key(langIndex) {
                        VoiceScreen(langIndex, total, goTo, ::engineSample, appPkg = appPkg, appName = appName,
                            testWhenReady = { enginePkg, retry -> testWhenReady(testScope, enginePkg, retry) },
                            onTestSpeak = { text -> testSpoken(text) },
                            onPreview = { url, onFail -> playPreview(url, onFail) }) { testTts }
                    }
                }
            }
        }
    }
    // engineSample's three answers: asked already, the engine's sentence, or gone to ask and `retry` lands it. CODE_NOTES, VOICESETUP SLICE RF.
    private fun engineSample(asked: String, locale: java.util.Locale, retry: () -> Unit): String? {
        // An in-app voice's Test asks Piper's shipped sentence, else the phone engine's. CODE_NOTES, VOICESETUP SLICE RN.
        var pkg = asked
        if (InAppVoices.isInApp(pkg)) {
            val own = InAppVoices.sample(this, locale)
            if (own.isNotEmpty() || EngineFinder.builtInEngine.isEmpty()) return own
            pkg = EngineFinder.builtInEngine
        }
        val key = EngineSample.key(pkg, locale)
        val hit = EngineSample.cached(key)
        if (hit != null) return hit
        val launcher = sampleLauncher ?: return ""
        // A press during a launch waits for it, and its replay takes the first one's place (2026-11-21). CODE_NOTES, VOICESETUP SLICE RO.
        if (pendingSampleKey != null) { pendingSampleRetry = retry; return null }
        return try {
            pendingSampleKey = key
            pendingSampleRetry = retry
            pendingSampleLocale = locale
            launcher.launch(EngineSample.intentFor(pkg, locale))
            null
        } catch (ex: Throwable) {
            if (ex is ActivityNotFoundException) EngineSample.put(key, "")
            pendingSampleKey = null; pendingSampleRetry = null; pendingSampleLocale = null
            ""
        }
    }
    // The kept Test is said once the client is up and the engine is no longer starting; asked again at every engine event. CODE_NOTES, VOICESETUP SLICE RP.
    private fun testWhenReady(scope: CoroutineScope, enginePkg: String, retry: () -> Unit): Boolean {
        pendingTest?.cancel()
        pendingTest = null
        if (testClientReady.value && !EasyVoiceTtsService.engineStarting(enginePkg)) return false
        pendingTest = scope.launch {
            testClientReady.first { it }
            EasyVoiceTtsService.engineEvents.first { !EasyVoiceTtsService.engineStarting(enginePkg) }
            pendingTest = null
            retry()
        }
        return true
    }
    // setTitle announces the language moved to, and only from Previous/Next, never on entry. CODE_NOTES, VOICESETUP SLICE RQ.
    private fun applyTitle() {
        val forApp = appPkg
        if (forApp != null) {
            val iso3 = EasyVoiceTtsService.perAppSetups[forApp]?.langs?.getOrNull(langIndex)?.iso3 ?: return
            setTitle(appLanguageLabel(iso3))
            return
        }
        val entry = LangStore.voiceEntryAt(modeIntOf(LangStore.readingMode()), langIndex)
        if (entry != null) setTitle(entry.displayName + " (" + entry.iso3 + ")")
    }
    // Saved here: the main setup, or the app's voice for the language on screen. CODE_NOTES, VOICESETUP SLICE RW.
    private fun persistCurrent() {
        val forApp = appPkg
        if (forApp == null) { LangStore.persistAll(this, withVoiceRows = true); return }
        val iso3 = EasyVoiceTtsService.perAppSetups[forApp]?.langs?.getOrNull(langIndex)?.iso3 ?: return
        LangStore.persistAppLangVoice(this, forApp, iso3)
    }
    // The audio is asked for first, so the Test is the newest request and the rest ducks. CODE_NOTES, VOICESETUP SLICE RX.
    private fun testSpoken(text: String) {
        stopPreview()
        sentence.spoken(text)
        testFocus.request()
    }
    // The Test sentence's own ending, callable from the other sound's start.
    private fun stopTest() {
        sentence.ended()
        testFocus.abandon()
        try { testTts?.stop() } catch (_: Exception) { }
    }
    override fun onResume() {
        super.onResume()
        inFront = true
    }
    // Leaving ends the Test and gives the audio back; this screen's sentence is never said into another. CODE_NOTES, VOICESETUP SLICE RY.
    override fun onStop() {
        sentence.ended()
        testFocus.abandon()
        stopPreview()
        super.onStop()
    }
    override fun onPause() {
        inFront = false
        persistCurrent()
        super.onPause()
    }
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(SAVED_LANG_INDEX, langIndex)
    }
    // The test client is released here; ours to get right, and not a rule 5 violation. CODE_NOTES, VOICESETUP SLICE RG.
    override fun onDestroy() {
        pendingTest?.cancel(); pendingTest = null
        // The audio, before the client it was taken for (onStop has usually done this already).
        testFocus.abandon()
        try { testTts?.shutdown() } catch (_: Exception) { }
        testTts = null
        super.onDestroy()
    }
}
