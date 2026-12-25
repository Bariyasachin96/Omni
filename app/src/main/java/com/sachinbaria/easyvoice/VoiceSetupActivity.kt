package com.sachinbaria.easyvoice
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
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
// WHERE THE SCREEN IS, CARRIED BY THE FRAMEWORK'S OWN SAVED STATE (2026-12-24).
// langIndex moves with Previous/Next and with the swipe, and it was a plain field
// re-read from the intent in onCreate, so every recreation -- a rotate, a fold, a
// freeform resize, a font-size or theme change, and a process death -- put the
// screen back on the language it was OPENED on, not the one on it. Nothing
// declares android:configChanges, so recreation is the ordinary case here.
// Activity.onSaveInstanceState is the mechanism: the value is an Int and the
// framework already carries it across both recreations.
private const val SAVED_LANG_INDEX = "lang_index_now"
class VoiceSetupActivity : EvActivity() {
    // THE TEST SENTENCE IS THIS APP'S OWN SOUND (2026-12-22, AudioFocus). The
    // client below is ours and nobody else asks it to speak, so nothing else
    // took the audio for it: before this a ringing call, a navigation prompt or
    // another app's speech played over the Test, and a call that arrived while
    // it spoke was read over. Now the sentence takes the audio while it is said,
    // stops when a call or another app takes it, and is said again from its start
    // when the audio comes back.
    //
    // `inFront` is the answer to "is this still the screen the user is on": a
    // sentence is said again only here, never into whatever the user moved on to.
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
    private val testFocus by lazy { AudioFocus(this, AppSpeech.accessibility, sentence) }
    private var testTts: android.speech.tts.TextToSpeech? = null
    // State now, not a local, so Previous/Next can move within this one screen.
    private var langIndex by mutableIntStateOf(-1)
    private var total by mutableIntStateOf(0)
    // PER-APP VOICE (owner, 2026-11-10: "voice setup wali Jo screen Hai vaise hi
    // aani chahie"): opened from an app's screen, this is that app's voice for
    // its languages -- the same screen with every option, walking the app's own
    // language list, saving into the app's setup. Null: a language's own (main)
    // voice, exactly as before.
    private var appPkg: String? = null
    private var appName = ""
    // ASKING THE ENGINE FOR ITS OWN SAMPLE (owner, 2026-09-16). The whole
    // reasoning is on EngineSample; what lives here is the one thing only an
    // Activity can do, because ACTION_GET_SAMPLE_TEXT is an ACTIVITY action.
    //
    // `registerForActivityResult` has to run before the Activity is STARTED, so
    // it is assigned in onCreate above setContent -- the documented place.
    private var sampleLauncher: ActivityResultLauncher<Intent>? = null
    private var pendingSampleKey: String? = null
    private var pendingSampleRetry: (() -> Unit)? = null
    private var pendingSampleLocale: java.util.Locale? = null
    // THE TEST WAITS HERE, ON ITS OWN SCREEN (2026-12-11), not on the service's
    // synthesis thread: that thread is the screen reader's too, and AOSP stops
    // only the CALLER's own current item on a flush (stopForApp), so a Test
    // waiting there for a starting engine held the screen reader's speech
    // behind it -- up to the engine's 30 s init watchdog. testClientReady is
    // set by the test client's own init (any status: an ERROR then fails the
    // speak exactly as before); pendingTest is the one Test kept, dropped by
    // a new press, by Previous/Next and by leaving the screen.
    private val testClientReady = MutableStateFlow(false)
    private var pendingTest: Job? = null
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The screen's own opening line: the activity callbacks say an activity
        // started, this says which screen of the app it is.
        // This screen persists in onPause, so it must not run with unloaded
        // statics: Android can restore it alone into a fresh process. No-op
        // whenever anything is already loaded -- see LangStore.ensureLoaded.
        LangStore.ensureLoaded(this)
        // This screen writes only rows it loaded itself (owner, 2026-11-20). Rows
        // an earlier visit left in memory are dropped before the first frame, so
        // a pause before it -- when VoiceRows.load has not run yet -- writes none
        // of them over a configuration changed since.
        LangStore.currentVoiceRows = emptyList()
        testTts = android.speech.tts.TextToSpeech(this, { testClientReady.value = true }, BuildConfig.APPLICATION_ID)
        // THE TEST SPEAKS WITH THE READER'S OWN ATTRIBUTES (2026-12-22). A client
        // that asks for none speaks on the MEDIA route, so the Test was heard on
        // Bluetooth while the screen reader's own voice was on the phone (the
        // exact setup the phone-speaker switch exists for), and the volume keys
        // it followed were the music's. Asking for accessibility speech puts the
        // Test where the reader's voice goes, at the level set for it -- and the
        // service reads the same request: readerAsksAccessibility sees these, so
        // the "force" switch no longer has to stand in for them.
        try { testTts?.setAudioAttributes(AppSpeech.accessibility) }
        catch (ex: Exception) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "test client attributes: " + ex.toString()) }
        // WHEN THE SENTENCE IS OVER THE AUDIO GOES BACK, and it is given back on
        // every ending -- done, error, or this screen leaving -- because a request
        // that outlives its sound keeps the next app's music ducked.
        try {
            testTts?.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) { sentence.started() }
                override fun onDone(utteranceId: String?) { sentence.finished(); testFocus.abandon() }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) { sentence.finished(); testFocus.abandon() }
                override fun onError(utteranceId: String?, errorCode: Int) { sentence.finished(); testFocus.abandon() }
                // Stopped from here (an interruption, or this screen leaving): the
                // audio is given back by whoever stopped it.
                override fun onStop(utteranceId: String?, interrupted: Boolean) { sentence.finished() }
            })
        } catch (ex: Exception) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "test client listener: " + ex.toString()) }
        sampleLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val key = pendingSampleKey; pendingSampleKey = null
            val retry = pendingSampleRetry; pendingSampleRetry = null
            val locale = pendingSampleLocale; pendingSampleLocale = null
            // getStringExtra unparcels the whole Bundle, and this one comes from
            // ANOTHER app -- the same reason GetSampleText reads its own extra
            // inside a try. A class this process cannot load is a
            // BadParcelableException, and here it would land on the Test button.
            //
            // Only a LANG_AVAILABLE answer counts, as in Android's own Settings
            // (TextToSpeechSettings.onSampleTextReceived); and only a sentence in
            // the language's own script (EngineSample.fitsLanguage) -- an engine
            // that did not recognise the language answered with its English one.
            val offered = if (result.resultCode != android.speech.tts.TextToSpeech.LANG_AVAILABLE) null
                else try { result.data?.getStringExtra(android.speech.tts.TextToSpeech.Engine.EXTRA_SAMPLE_TEXT) } catch (_: Throwable) { null }
            val text = offered?.takeIf { locale == null || EngineSample.fitsLanguage(it, locale) }
            if (offered != null && text == null) EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Sample from " + key + " is not in " + locale + "'s script -- using the built-in one" }
            // "" is written on EVERY answered launch, including a null one, so a
            // declining engine is asked once and never again. Only a launch that
            // never happened leaves the key absent.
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
            // Rebuilds LangStore.languages, which is what lang_index indexes, and
            // its size is the list Configuration shows -- the same list to walk.
            total = voiceLanguageLabels(this, modeInt).size
        }
        // THE LANGUAGE ON SCREEN SURVIVES THE RECREATION, and only when there is
        // a saved state to restore from: on entry the intent's own index is the
        // answer, and the restore must not fight it. Clamped to the list because
        // the list is rebuilt here and could have shrunk.
        savedInstanceState?.getInt(SAVED_LANG_INDEX)?.let { if (it in 0 until total) langIndex = it }
        // applyTitle() is deliberately NOT called here. See its comment: on
        // entry the window already announces the manifest title, and setting a
        // second one during startup meant the screen introduced itself twice.
        setContent {
            EasyVoiceTheme {
                val testScope = rememberCoroutineScope()
                val goTo: (Int) -> Unit = { target ->
                    if (target >= 0 && target < total) {
                        // A Test still waiting for its engine belongs to the
                        // language being left: dropped, never said later.
                        pendingTest?.cancel(); pendingTest = null
                        // MUST persist before switching. persistVoiceSetup
                        // writes this screen's rows -- the language's own
                        // key with row 0 -- and reads LangStore.currentVoiceRows,
                        // which holds one language at a time: VoiceRows.load
                        // replaces it for the language we are about to move
                        // to. Skip this and everything configured before the
                        // last Next is silently thrown away.
                        persistCurrent()
                        langIndex = target
                        applyTitle()
                    }
                }
                // A SWIPE MOVES TO THE NEXT OR PREVIOUS LANGUAGE (owner,
                // 2026-10-29: "jaise tab swipe karne se change hota hai vaise vah
                // bhi change honi chahie"), the main screen's tab swipe exactly:
                // Modifier.draggable adds no semantics, so TalkBack's two-finger
                // swipe reaches it as ordinary touch; the drag is added up and
                // acted on once when it ends, so one flick moves one language, at
                // SWIPE_THRESHOLD (48dp, MainActivity). Leftwards is Next, as a
                // swipe to the left shows the next tab. The sliders and the
                // dropdowns take their own drags first, so moving a slider does
                // not change the language. Previous and Next stay.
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
                    // key() throws away the whole subtree when the language changes.
                    // VoiceScreen holds the voice rows, the variant and the three
                    // slider values in plain remember blocks; without this they
                    // would survive the switch and show the previous language's
                    // settings.
                    // One screen for both: with an app it sets that app's voice
                    // for its languages (VoiceScreen's appPkg).
                    key(langIndex) {
                        VoiceScreen(langIndex, total, goTo, ::engineSample, appPkg = appPkg, appName = appName,
                            testWhenReady = { enginePkg, retry -> testWhenReady(testScope, enginePkg, retry) },
                            onTestSpeak = { text -> testSpoken(text) }) { testTts }
                    }
                }
            }
        }
    }
    // The resolver VoiceRows.speakTest asks. Three answers, and the middle one is
    // why the owner hears the round trip at most once per language:
    //     ""    -> already asked, the engine had none: use the table
    //     text  -> the engine's own sentence
    //     null  -> gone to ask; speakTest returns without speaking and `retry`
    //              runs it again the moment the result lands
    //
    // ActivityNotFoundException is caught because an engine need not declare the
    // activity at all -- AOSP's own Settings catches exactly this -- and the
    // empty string it then caches means that engine is never asked again.
    private fun engineSample(asked: String, locale: java.util.Locale, retry: () -> Unit): String? {
        // An in-app voice (Piper's): Piper's own test sentence for the
        // language, shipped with the app (InAppVoices.sample); there is no engine
        // app to ask. For a language Piper has none for (Marathi, Urdu ...), the
        // phone's built-in engine's sentence for it, asked the usual way.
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
        // A LAUNCH ALREADY IN FLIGHT (2026-11-21): this press waits for it. It
        // answered "" -- "the engine has none" -- so a second press of Test
        // while the engine's sentence was on its way said "This voice engine has
        // no sample sentence". Its replay takes the place of the first one's, so
        // the latest press is the one spoken; for another language, the replay
        // asks again once the first answer is in.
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
    // Answers false to speak now; true when the Test is kept, to be said (retry)
    // once the test client is up and the voice's engine is no longer starting
    // -- asked again at every engine event, so an engine that goes from its
    // start into a restore is waited for again.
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
    // setTitle fires a window-state-changed event, which is what announces the
    // language you just moved to. See the CLAUDE.md note on why this is used
    // rather than setAccessibilityPaneTitle.
    //
    // ONLY FROM Previous/Next, never on entry. There the window is not changing,
    // so nothing else would say which language you have moved to and this is the
    // whole announcement. On entry the window's own title is already spoken, and
    // adding one during onCreate is what made every screen introduce itself
    // twice.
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
    // What this screen changed, to the file: the main setup, or the app's voice
    // for the language on screen (its sliders are saved here).
    private fun persistCurrent() {
        val forApp = appPkg
        if (forApp == null) { LangStore.persistVoiceSetup(this); return }
        val iso3 = EasyVoiceTtsService.perAppSetups[forApp]?.langs?.getOrNull(langIndex)?.iso3 ?: return
        LangStore.persistAppLangVoice(this, forApp, iso3)
    }
    // THE TEST IS ABOUT TO BE SAID: the audio is asked for FIRST, so the sentence
    // is the newest request and whatever is playing ducks for it instead of being
    // talked over. Called from VoiceScreen's Test button, through
    // VoiceRows.speakTest's beforeSpeak, on the way to the client's speak().
    private fun testSpoken(text: String) {
        sentence.spoken(text)
        testFocus.request()
    }
    override fun onResume() {
        super.onResume()
        inFront = true
    }
    // Leaving the screen ends the Test and gives the audio back: a sentence of
    // this screen's is never said into another screen, and a request that
    // outlives its sound keeps the next app's music ducked.
    override fun onStop() {
        sentence.ended()
        testFocus.abandon()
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
    // THE TEST CLIENT IS RELEASED HERE, AND THIS SCREEN IS OURS TO GET RIGHT.
    //
    // TextToSpeech binds to an engine and holds that binding until shutdown()
    // is called; the framework's own documentation is that it "releases the
    // resources used by the TextToSpeech engine", and an Activity destroyed
    // with a live client leaks the connection and the Context it was built
    // with. Nothing declares android:configChanges, so every rotate, fold,
    // resize and theme change destroys and recreates this screen -- and the
    // owner opens it once per language, so the leaks accumulate within a single
    // sitting rather than needing an unusual gesture to reproduce.
    //
    // WHY THIS IS NOT A RULE 5 VIOLATION, which is the only reason it may be
    // written at all. AutoTTS's NewSettingsActivity leaks its two clients the
    // same way -- its onDestroy is `K.removeCallbacksAndMessages(null);
    // super.onDestroy();` and nothing else -- and MainActivity mirrors that
    // exactly and is deliberately LEFT alone. But this Activity has no AutoTTS
    // counterpart at all: AutoTTS has one settings Activity whose single client
    // is created once, while VoiceSetupActivity exists only because the Voices
    // tab became its own screen in the 2026-08-13 Configuration departure. The
    // client is ours, created by our own screen, so releasing it is not a
    // decision about AutoTTS's behaviour.
    //
    // shutdown() on an already-dead client is harmless, and the field is
    // cleared so a late speakTest cannot reach a shut-down engine.
    override fun onDestroy() {
        pendingTest?.cancel(); pendingTest = null
        // The audio, before the client it was taken for (onStop has usually done
        // this already; a screen destroyed without stopping still gives it back).
        testFocus.abandon()
        try { testTts?.shutdown() } catch (_: Exception) { }
        testTts = null
        super.onDestroy()
    }
}
