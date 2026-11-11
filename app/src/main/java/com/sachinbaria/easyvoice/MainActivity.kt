package com.sachinbaria.easyvoice
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import androidx.lifecycle.lifecycleScope
// How far a horizontal drag must travel before it counts as a tab swipe.
//
// RESTORED 2026-09-17 at the owner's request -- "ye swiping wala aapne hataya
// hai, vah fir se laga do yaar, tab jo hai vah swipe nahi ho rahi hai". It was
// removed earlier the same day on their instruction that navigation is
// TalkBack's job; they have tried it without and want the gesture back.
//
// Stated in DP and converted with LocalDensity at the point of use, because a
// draggable reports RAW PIXELS and a raw-pixel constant is a different physical
// distance on every phone. The old 150f was about 50dp on an xhdpi screen, 100dp
// on hdpi and 37dp on xxhdpi, so the same flick changed the tab on one device
// and not on another. 48dp is Material's own minimum touch target, comfortably
// past the ~8dp touch slop `draggable` has already absorbed before it reports
// anything, so a wobble while scrolling vertically cannot reach it.
// Voice setup's swipe between languages uses the same distance (owner,
// 2026-10-29), so one flick means the same on both screens.
val SWIPE_THRESHOLD = 48.dp
class MainActivity : EvActivity() {
    // The Test button's own client. AutoTTS's NewSettingsActivity creates two of
    // these and shuts down NEITHER -- its whole onDestroy is
    // `K.removeCallbacksAndMessages(null); super.onDestroy();` -- and ours was
    // that byte for byte, so this leaked a binding and the Context it was built
    // with on every rotate, fold, resize and theme change.
    //
    // DELIBERATE DEPARTURE, and the owner granted it explicitly on 2026-09-09
    // ("yah jo MainActivity wala hai vah bhi fix kar dena") after it was raised
    // as needing their override. Rule 5's forbidden-justification list names
    // "prevents a leak", which is exactly why it was not done unilaterally.
    // VoiceSetupActivity has carried the same two lines since 2026-09-09.
    private var testTts: android.speech.tts.TextToSpeech? = null
    private fun newTestClient() {
        // Nothing cancels the scan when the Activity goes, so its completion
        // callback can land after onDestroy -- backing out of the app during a
        // scan is the case. A client made then has no Test button to serve and
        // no onDestroy left to shut it down, which is the same leak one step
        // further along. (A rotation does not reach here: the new Activity's
        // scan bumps EngineFinder's generation and the old finalize is skipped.)
        if (isDestroyed) return
        // The scan can finish more than once in one Activity, and each finish
        // used to drop the previous client on the floor.
        try { testTts?.shutdown() } catch (_: Exception) { }
        testTts = android.speech.tts.TextToSpeech(this, null, BuildConfig.APPLICATION_ID)
    }
    // THE SCREEN DOES NOT WAIT FOR A SCAN IT ALREADY HAS (owner, 2026-10-07).
    // A finished scan in this process -- the service's own startup scan, or this
    // screen's last one -- is the same data the new scan is about to produce,
    // so the settings show at once and the scan runs behind them. Only a
    // process that has never finished one (first run, or a process the system
    // started for this screen alone) shows the scanning screen, because then
    // there is nothing to show.
    private var scanning by mutableStateOf(EngineFinder.lastScanEngines.isEmpty())
    // The scan's result is APPLIED only while this screen is the one in front.
    // Applying rebuilds the language list, and a screen opened from here
    // (Languages, Voice setup, Mode settings) holds entries of the list it was
    // opened with: replaced under it, its changes would land on entries nothing
    // reads any more. So a result that arrives while one of them is open waits
    // for this screen to come back (onResume) -- an event, not a delay.
    private var inFront = false
    private var pendingPublish: (() -> Unit)? = null
    private var scanLine by mutableStateOf("")
    private var modeRefresh by mutableIntStateOf(0)
    private val notificationPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            EasyVoiceLogger.debug("TTS") { "Notification permission granted" }
        } else {
            EasyVoiceLogger.debug("TTS") { "Notification permission denied" }
        }
    }
    private fun isRequiredLanguage(iso3: String): Boolean =
        LangStore.requiredLangs(modeIntOf(LangStore.readingMode()),
            EasyVoiceTtsService.autoLang, EasyVoiceTtsService.dualLang,
            EasyVoiceTtsService.mixLatinLang, EasyVoiceTtsService.mixNonLatinLang).contains(iso3)
    override fun onCreate(savedInstanceState: Bundle?) {
        // Swaps the splash theme for AppTheme.NoActionBar. It has to run before
        // super.onCreate, which is where the window theme is read. There is no
        // setKeepOnScreenCondition: the splash goes the moment the first frame
        // is drawn, so it never delays a screen reader by a millisecond.
        installSplashScreen()
        super.onCreate(savedInstanceState)
        scanLine = getString(R.string.scan_checking_engines)
        LangStore.loadModeLangs(this)
        LangStore.loadMode(this)
        LangStore.loadFlags(this)
        EasyVoiceLogger.setLoggingEnabled(LangStore.loggingEnabled(this))
        // If a kill moved the screen reader to another engine, opening Easy Voice
        // brings it back (a no-op when it is already here; see the function).
        if (savedInstanceState == null) EasyVoiceTtsService.recallScreenReader(this, "app opened")
        setContent {
            EasyVoiceTheme {
                MainScreen(
                    scanning = scanning,
                    scanLine = scanLine,
                    modeRefresh = modeRefresh,
                    // core-ktx's Drawable.toBitmap, not a hand-rolled
                    // Bitmap + Canvas. It does two things the hand-rolled
                    // version did not: it RESTORES the drawable's original
                    // bounds afterwards instead of leaving it resized, and it
                    // returns a BitmapDrawable's own bitmap directly when the
                    // size already matches -- which is the API 24-25 launcher
                    // icon, where our version allocated and redrew for nothing.
                    // The explicit width and height keep our own fallback for a
                    // drawable that reports no intrinsic size; they are also
                    // toBitmap's own defaults, so passing them changes nothing
                    // when the icon is well behaved.
                    appIcon = remember {
                        try {
                            val drawable = applicationInfo.loadIcon(packageManager)
                            val width = if (drawable.intrinsicWidth > 0) drawable.intrinsicWidth else 96
                            val height = if (drawable.intrinsicHeight > 0) drawable.intrinsicHeight else 96
                            drawable.toBitmap(width, height).asImageBitmap()
                        } catch (_: Exception) { null }
                    },
                    onOpenModeSettings = { mode ->
                        startActivity(Intent(this, ModeSettingsActivity::class.java).putExtra("mode", mode))
                    },
                    onAddLanguage = { startActivity(Intent(this, LanguagesActivity::class.java)) },
                    onLanguage = { index ->
                        startActivity(Intent(this, VoiceSetupActivity::class.java).putExtra("lang_index", index))
                    },
                    onAddApp = { startActivity(Intent(this, AppsActivity::class.java)) },
                    onOpenApp = { pkg ->
                        startActivity(Intent(this, AppConfigActivity::class.java).putExtra("app_pkg", pkg))
                    },
                    // Wipe what was configured AND drop the language. A language
                    // the current mode requires cannot leave the list -- the same
                    // guard onRowToggled has -- but its settings can still go, so
                    // do that much and say why it stays.
                    onDeleteConfiguration = { index ->
                        val entry = LangStore.entryAt(index)
                        if (entry != null) {
                            // Not waited for (LangStore.persistLanguages): the
                            // list this tab rebuilds next is read after its own
                            // waiting write, which the one queue runs after these.
                            LangStore.clearConfiguration(this, entry, later = true)
                            if (isRequiredLanguage(entry.iso3)) {
                                Toast.makeText(this, getString(R.string.toast_configuration_deleted_kept, entry.displayName), Toast.LENGTH_LONG).show()
                            } else {
                                entry.disabled = true
                                LangStore.persistDisabled(this, later = true)
                                Toast.makeText(this, getString(R.string.toast_configuration_deleted, entry.displayName), Toast.LENGTH_SHORT).show()
                            }
                            modeRefresh++
                        }
                    },
                    // Drop the language but keep everything configured for it, so
                    // adding it back later restores the voice and the sliders.
                    onDisableLanguage = { index ->
                        val entry = LangStore.entryAt(index)
                        if (entry != null) {
                            if (isRequiredLanguage(entry.iso3)) {
                                Toast.makeText(this, getString(R.string.toast_language_required, entry.displayName), Toast.LENGTH_LONG).show()
                            } else {
                                entry.disabled = true
                                LangStore.persistDisabled(this, later = true)
                                Toast.makeText(this, getString(R.string.toast_language_disabled, entry.displayName), Toast.LENGTH_SHORT).show()
                                modeRefresh++
                            }
                        }
                    },
                    requestNotificationPermission = {
                        // NotificationManagerCompat answers the question for
                        // every Android version with one call: from 33 it is
                        // false until POST_NOTIFICATIONS is granted, and below
                        // 33 there is no permission to ask for, so it is true
                        // unless the user blocked notifications themselves --
                        // no version branch needed.
                        //
                        // InlinedApi is suppressed because the library already
                        // does the version check lint asks for: below 33 the
                        // launcher's ContextCompat.checkSelfPermission answers
                        // POST_NOTIFICATIONS from areNotificationsEnabled(), and
                        // ActivityCompat.requestPermissions REMOVES it from the
                        // request ("notification permission doesn't exist before
                        // T", androidx.core's own source), so an older phone is
                        // never shown a dialog for a permission it does not have.
                        if (!androidx.core.app.NotificationManagerCompat.from(this).areNotificationsEnabled()) {
                            @android.annotation.SuppressLint("InlinedApi")
                            val permission = android.Manifest.permission.POST_NOTIFICATIONS
                            try { notificationPermissionLauncher.launch(permission) } catch (_: Exception) {}
                        }
                    }
                )
            }
        }
        // lifecycleScope (androidx lifecycle-runtime-ktx) instead of runOnUiThread
        // (owner, 2026-10-07): the same hop to the main thread, but cancelled with
        // the screen, so a scan that ends after the screen closed touches nothing.
        EngineFinder.scanLanguages(this, { line -> lifecycleScope.launch { scanLine = line } },
            publish = { apply -> if (inFront) apply() else pendingPublish = apply }) { newTestClient(); lifecycleScope.launch {
            scanning = false
            modeRefresh++
        } }
    }
    override fun onPause() {
        inFront = false
        LangStore.persistAll(this)
        super.onPause()
    }
    override fun onResume() {
        super.onResume()
        inFront = true
        // A result that arrived while another screen was in front. persistAll
        // in that screen's onPause already saved what it changed, so the
        // rebuild reads it back.
        pendingPublish?.let { pendingPublish = null; it() }
        modeRefresh++
    }
    override fun onDestroy() {
        // Leaving the app (or turning the phone) with a result still held: no
        // screen of ours is in front to hold the old list now, so it is applied.
        // A newer scan (the next onCreate) supersedes it, which it checks itself.
        pendingPublish?.let { pendingPublish = null; try { it() } catch (_: Exception) { } }
        // TextToSpeech holds a binding until shutdown() is called; see the field.
        try { testTts?.shutdown() } catch (_: Exception) { }
        testTts = null
        super.onDestroy()
    }
}
// Scaffold is Material's screen skeleton: it places the app bar and the bottom
// bar and hands the content the padding they occupy. TopAppBar replaces the
// Surface + Row + Text I had assembled by hand. Colours come from the library's
// own defaults, adjusted through the non-deprecated TopAppBarColors.copy --
// TopAppBarDefaults.topAppBarColors(containerColor = ...) is @Deprecated in 1.4.0.
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    scanning: Boolean,
    scanLine: String,
    modeRefresh: Int,
    appIcon: androidx.compose.ui.graphics.ImageBitmap?,
    onOpenModeSettings: (String) -> Unit,
    onAddLanguage: () -> Unit,
    onLanguage: (Int) -> Unit,
    onDeleteConfiguration: (Int) -> Unit,
    onDisableLanguage: (Int) -> Unit,
    requestNotificationPermission: () -> Unit,
    // Per-app voice's tab (owner, 2026-11-10: "alag sa hi tab"): Add app, and
    // opening one app's setup.
    onAddApp: () -> Unit = { },
    onOpenApp: (String) -> Unit = { }
) {
    val context = LocalContext.current
    val pageTitles = listOf(stringResource(R.string.tab_main_settings), stringResource(R.string.tab_configuration),
        stringResource(R.string.tab_per_app), stringResource(R.string.tab_advanced))
    val pageIcons = listOf(R.drawable.ic_tab_modes, R.drawable.ic_tune, R.drawable.ic_apps, R.drawable.ic_tab_advanced)
    // Reading the mode is cheap; the language list is NOT (it rebuilds LangStore
    // and commits), so it is built inside the Configuration page instead, which
    // the pager composes only while that tab is showing -- the same moment
    // ConfigurationActivity used to do it in onResume.
    // A `var`, because the Modes tab changes the mode without bumping
    // modeRefresh -- it writes the store directly -- and BOTH floating buttons
    // depend on the answer: the Main Settings one names the mode whose settings
    // it opens, and the Configuration one is hidden for dual. Re-reading the
    // mode on the refresh key alone left each of them one mode behind.
    var readingMode by remember(modeRefresh) { mutableStateOf(LangStore.readingMode()) }
    val showAddLanguage = readingMode != "none" && readingMode != "dual"
    // Plain state instead of a PagerState. See the comment on the content Box
    // below for why the pager had to go. rememberSaveable, Compose's own way to
    // keep UI state through a rotation, a theme or font change and a process
    // restore: the tab you were on is the tab you come back to.
    var currentPage by rememberSaveable { mutableIntStateOf(0) }
    var dragTotal by remember { mutableFloatStateOf(0f) }
    // dp -> px once per composition, with the library's own density rather than
    // a hand-multiplied displayMetrics read.
    val swipeThresholdPx = with(LocalDensity.current) { SWIPE_THRESHOLD.toPx() }
    Scaffold(
        floatingActionButton = {
            // The selected mode's settings, in the corner rather than on the
            // selected radio's own row, where the control moved down the list
            // every time the mode changed (owner, 2026-09-09). See ModesScreen.
            //
            // The VISIBLE label is the short "Settings" while the ACCESSIBLE
            // name is the whole "<Mode> settings" -- the same string the screen
            // it opens uses as its first heading, so what you hear here is what
            // you land on there. WCAG 2.5.3 Label in Name asks the accessible
            // name to CONTAIN the visible label, which it does; the reverse
            // mismatch is the one that had to be fixed on the Add language FAB,
            // where the visible word was absent from the name entirely. The
            // label is kept short on purpose: "Auto language detect settings" is
            // 29 characters and an extended FAB is a single line,
            // so spelling the mode out visibly would stretch the button across
            // a compact screen.
            //
            // A MODE THAT IS NOT A ROW GETS NO BUTTON EITHER (owner,
            // 2026-09-09: "Agar Google hidan hai Google mod to uska button bhi
            // hidan Hona chahie"). ModesScreen draws exactly four rows -- it
            // skips "none" and "google" -- so those two are the modes the list
            // will not show, and offering a corner button that names one of
            // them and opens its settings contradicts the whole point of
            // hiding it. "Google TTS settings" was reachable from here on a
            // fresh install, because LangStore.loadMode defaults auto_mode to
            // 3 when Google TTS is present.
            //
            // The test is derived from the same list ModesScreen walks rather
            // than repeated by hand, so a mode added or unhidden there cannot
            // leave this button behind.
            //
            // What it costs, stated rather than hidden: Google mode's own
            // "Select preferred language" is then unreachable while google is
            // in force. That is the owner's standing decision for this mode --
            // it stays selected and stays invisible -- and it is the same
            // trade they already made when they rejected drawing the google
            // radio to keep that setting reachable.
            if (!scanning && currentPage == 0 && readingMode !in HIDDEN_MODES) {
                val modeTitleRes = modeRowSpecs.firstOrNull { it.first == readingMode }?.second
                val settingsName =
                    if (modeTitleRes == null) stringResource(R.string.mode_settings)
                    else stringResource(R.string.mode_settings_of, stringResource(modeTitleRes))
                val openSettings = { onOpenModeSettings(readingMode) }
                // BOTH FABs MOVED BACK TO THE CONTAINER PAIR (owner, 2026-09-17),
                // which is also Material's own default for a FAB. They were
                // pinned to `primary`/`onPrimary` because the BASELINE
                // `primaryContainer` (#4F378B) measured 1.28:1 against the page
                // and the FAB shipped effectively invisible -- the bug the first
                // device test of the Compose migration found. The theme now sets
                // `primaryContainer` to #6750A4, which is 3.26:1 against the
                // black page with a 6.44:1 white label, so the reason for the
                // override is gone and this is the same dark-purple-and-white
                // every other button in the app draws. Stated rather than left
                // to the default, so a future scheme change cannot make it
                // invisible again without this line being read.
                ExtendedFloatingActionButton(
                    onClick = openSettings,
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    // The FAB is the button -- role and click are its own. The
                    // name is longer than the visible word, "<Mode> settings",
                    // so it is stated and the short label is silenced.
                    modifier = Modifier.semantics { contentDescription = settingsName },
                ) { FabLabel(R.drawable.ic_settings, stringResource(R.string.fab_settings)) }
            }
            if (!scanning && currentPage == 1 && showAddLanguage) {
                val addLanguage = stringResource(R.string.add_language)
                ExtendedFloatingActionButton(
                    onClick = onAddLanguage,
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.semantics { contentDescription = addLanguage },
                ) { FabLabel(R.drawable.ic_add, addLanguage) }
            }
            // The Per-app voice tab's own Add button: the apps list, as Add
            // language opens the languages.
            if (!scanning && currentPage == 2) {
                val addApp = stringResource(R.string.add_app)
                ExtendedFloatingActionButton(
                    onClick = onAddApp,
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.semantics { contentDescription = addApp },
                ) { FabLabel(R.drawable.ic_add, addApp) }
            }
        },
        topBar = {
            // THE BAR IS ALWAYS COMPOSED NOW, AND DROPPING IT ON A SHORT WINDOW
            // BECAME A REAL REGRESSION THE MOMENT IT GAINED ACTIONS (found in
            // review, 2026-09-17, before it shipped).
            //
            // It used to read `if (!compactHeight) TopAppBar(...)`, on Google's
            // own worked example for compact height -- "decide whether to show
            // the top app bar based on window size class" -- and that was right
            // while the bar held nothing but the app's name and a decorative
            // icon. `evIsCompactHeight()` is a window shorter than 480dp, which
            // is an ordinary phone IN LANDSCAPE and either half of a portrait
            // split-screen.
            //
            // The overflow menu is now the app's ONLY route to About and to the
            // system TTS settings -- grep AboutActivity and TTS_SETTINGS and both
            // call sites are inside `actions` below. So on a rotated phone the
            // bar vanished and took both destinations with it: no gesture, no
            // swipe and no focus traversal could reach the build number and the
            // version, which are the two facts the owner is asked for when they
            // report a bug, and nothing on screen would have said they existed.
            //
            // AccessibilityChecksTest could not catch it either -- the emulator
            // runs portrait, so `compactHeight` is false under every test.
            //
            // The guidance still holds for a bar that is only a title. It does
            // not hold for one that is a destination. 64dp is what a short window
            // now pays to keep two screens reachable.
            TopAppBar(
                // THE APP'S NAME IS THE ACCENT ON THE PAGE NOW, NOT A FILLED BAR
                // (owner, 2026-09-17: "Style the 'Easy Voice' title with large
                // font, bold weight, and the light purple accent color with no
                // background bar").
                //
                // headlineSmall is Material's 24sp role -- the bar's own default
                // is titleLarge at 22sp -- with Bold on top of it, and the colour
                // is the scheme's `primary`, PaletteTokens.Primary80 #D0BCFF.
                // Against the pitch-black page that measures 12.32:1, where the
                // filled bar's white-on-#6750A4 was 6.44:1, so this is the more
                // legible of the two as well as the quieter one.
                //
                // `fontWeight` is passed as its own argument rather than through
                // `style.copy(...)`: Text takes it directly and it is one fewer
                // TextStyle allocation per composition.
                title = {
                    Text(
                        stringResource(R.string.app_name),
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                },
                navigationIcon = {
                    if (appIcon != null) {
                        Image(
                            bitmap = appIcon,
                            contentDescription = null,
                            modifier = Modifier.padding(start = 16.dp, end = 8.dp).size(32.dp)
                        )
                    }
                },
                // MORE OPTIONS: the two buttons that NAVIGATE (owner, 2026-09-17).
                //
                // "About Easy Voice" and "TTS Settings" used to sit at the top of
                // the Advanced tab, where they were the only two controls that
                // opened another screen instead of changing a setting -- and a
                // blind user had to swipe to the third tab and past its whole
                // column to reach either. In the bar they are two stops from
                // anywhere in the app, on every tab.
                //
                // THE SHAPE IS THE ONE THE CONFIGURATION ROW ALREADY USES, and it
                // is copied rather than reinvented so the two menus behave
                // identically: a Box so the menu anchors to the button, an
                // IconButton named with a plain `semantics {}` block, and each
                // item named the same way (INVARIANTS #7). The click is the
                // item's own.
                //
                // The IconButton's `Icon(contentDescription = null)` adds no
                // semantics modifier at all, so the button has no semantics
                // children, the delegate's `replacedChildren.isEmpty()` gate
                // passes by itself and `android.widget.Button` lands on the
                // focused node on its own.
                //
                // NO `listItem` ON THE TWO ITEMS, for the reason written out at
                // the Configuration menu: nothing here publishes a CollectionInfo,
                // and the delegate writes an item index with no cross-check, so
                // half a declaration hands a reader a position out of a collection
                // whose size it was never told.
                actions = {
                    // NOT DRAWN DURING THE SCAN (owner, 2026-09-17: "jab language
                    // aur voice scan hota hai ... tab to koi tab vagaira kuchh
                    // nahin aata to fir More option ka button kyon aata hai").
                    //
                    // They are right, and it is the rule the rest of this screen
                    // already follows: the tab row is `if (!scanning)` and so are
                    // both FABs. The scan screen is deliberately ONE thing -- a
                    // headline and a polite live region naming the engine being
                    // read -- and a control that leads somewhere else does not
                    // belong on it. The bar was the only thing left ungated,
                    // because it held nothing but a title until the menu was added.
                    if (!scanning) {
                    var menuOpen by remember { mutableStateOf(false) }
                    val moreOptions = stringResource(R.string.more_options)
                    val ttsSettings = stringResource(R.string.menu_tts_settings)
                    val aboutHelp = stringResource(R.string.menu_about_help)
                    val noTtsSettings = stringResource(R.string.toast_no_tts_settings)
                    Box {
                        IconButton(
                            onClick = { menuOpen = true },
                            modifier = Modifier.semantics { contentDescription = moreOptions }
                        ) {
                            Icon(painterResource(R.drawable.ic_more_vert), contentDescription = null)
                        }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            val openTtsSettings = {
                                menuOpen = false
                                try {
                                    context.startActivity(Intent("com.android.settings.TTS_SETTINGS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                                } catch (_: android.content.ActivityNotFoundException) {
                                    Toast.makeText(context, noTtsSettings, Toast.LENGTH_SHORT).show()
                                }
                            }
                            val openAbout = {
                                menuOpen = false
                                context.startActivity(Intent(context, AboutActivity::class.java))
                            }
                            DropdownMenuItem(
                                text = { SilentText(ttsSettings) },
                                onClick = openTtsSettings,
                                modifier = Modifier.semantics { contentDescription = ttsSettings }
                            )
                            DropdownMenuItem(
                                text = { SilentText(aboutHelp) },
                                onClick = openAbout,
                                modifier = Modifier.semantics { contentDescription = aboutHelp }
                            )
                        }
                    }
                    }
                },
                // NO BACKGROUND BAR. Transparent rather than the background
                // colour, so the bar cannot disagree with whatever is painted
                // behind it if the scheme ever moves. The title states its own
                // colour above, so titleContentColor is not set here as well --
                // one place decides it.
                colors = TopAppBarDefaults.topAppBarColors().copy(
                    containerColor = Color.Transparent
                )
            )
        },
        bottomBar = {
            if (!scanning) {
                // PrimaryTabRow, not TabRow: in material3 1.4.0 TabRow has ONE
                // overload and it is @Deprecated. These are the app's top-level
                // destinations, which is the PRIMARY tab row in the M3 spec;
                // SecondaryTabRow is for tabs nested inside a destination.
                PrimaryTabRow(selectedTabIndex = currentPage) {
                    for (index in pageTitles.indices) {
                        Tab(
                            selected = currentPage == index,
                            onClick = { currentPage = index },
                            text = { SilentText(pageTitles[index]) },
                            icon = { Icon(painterResource(pageIcons[index]), contentDescription = null) },
                            // Role.Tab, the selected state and the click are the
                            // Tab's own (owner, 2026-09-29: components, not states
                            // written by hand -- they used to be declared again in
                            // `evControl`). Only the NAME is added (INVARIANTS #7).
                            //
                            // THE NAME IS THE TITLE ALONE -- no ", N of M" (owner,
                            // 2026-09-09: *"yah thoda double hai ... jo already
                            // TalkBack announce karti chijen hain vah rakhni hi
                            // nahin hai"*). `PrimaryTabRow` applies
                            // `Modifier.selectableGroup()` (TabRow.kt:401) and every
                            // `Tab` sets `Selected` (Tab.kt:177), so the delegate
                            // derives "1 of 3" by itself (CollectionInfo.android.kt).
                            // If the position ever goes silent, check
                            // `selectableGroup` first; do not put a suffix back.
                            modifier = Modifier.semantics { contentDescription = pageTitles[index] }
                        )
                    }
                }
            }
        }
    ) { innerPadding ->
        val settingsPane = stringResource(R.string.settings_pane)
        if (scanning) {
            ResponsiveContent(padding = innerPadding) {
                // Scrollable so the headline is still reachable at the largest
                // font scales. Arrangement.Center survives it: verticalScroll
                // passes minHeight through, so the column still fills the
                // viewport and only grows when the text is genuinely taller.
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Text(
                        text = stringResource(R.string.scan_headline),
                        style = MaterialTheme.typography.headlineSmall,
                        textAlign = TextAlign.Center,
                        // The first screen the app ever shows, and it was the only
                        // one whose title was styled as a headline but never
                        // marked as one.
                        modifier = Modifier.semantics { heading() }
                    )
                    if (animationsEnabled()) {
                        CircularProgressIndicator(
                            modifier = Modifier.padding(top = 10.dp).clearAndSetSemantics { }
                        )
                    }
                    Text(
                        text = scanLine,
                        style = MaterialTheme.typography.bodyLarge,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 10.dp)
                            .semantics { liveRegion = LiveRegionMode.Polite }
                    )
                }
            }
        } else {
            Box(
                modifier = Modifier
                    .padding(innerPadding)
                    .fillMaxSize()
                    .semantics { paneTitle = settingsPane }
            ) {
                // A plain Box, NOT a HorizontalPager, and this is a hard rule.
                //
                // A pager is a scroll container, and the Compose delegate goes out
                // of its way to make every scroll container auto-scrollable for
                // TalkBack:
                //     // Talkback defines SCROLLABLE_ROLE_FILTER_FOR_DIRECTION_-
                //     // NAVIGATION, so we need to assign a role for auto scroll to
                //     // work. Node with collectionInfo resolved by Talkback to
                //     // ROLE_LIST and supports autoscroll too
                //     if (!semanticsNode.hasCollectionInfo())
                //         info.className = "android.widget.HorizontalScrollView"
                // Either branch lands the node in TalkBack's FILTER_AUTO_SCROLL
                // (ROLE_LIST / ROLE_GRID / ROLE_SCROLL_VIEW /
                // ROLE_HORIZONTAL_SCROLL_VIEW / ROLE_DROP_DOWN_LIST), the set it
                // scrolls by itself when linear navigation runs off the end -- so
                // reading past the last language row jumped to the next tab, and
                // reading back past the first jumped to the previous one.
                //
                // userScrollEnabled = false does remove that action, but it also
                // removes pageLeft/pageRight and the touch gesture with it, which
                // cost the deliberate two-finger swipe. One switch, both jobs.
                //
                // A Box publishes no scroll semantics at all, so there is nothing
                // for TalkBack to scroll: the page is a boundary. Modifier.draggable
                // adds no semantics either -- unlike Modifier.scrollable -- and
                // still sees the two-finger swipe, because TalkBack forwards it as
                // ordinary touch. The drag is accumulated and acted on once when it
                // ends, so one flick moves exactly one tab.
                // THE SWIPE IS BACK (owner, 2026-09-17: "ye swiping wala aapne
                // hataya hai, vah fir se laga do yaar, tab jo hai vah swipe nahi
                // ho rahi hai").
                //
                // It was removed earlier the same day on their instruction that
                // moving between tabs is navigation and navigation is TalkBack's
                // job. They have tried it without and want the gesture back, so it
                // is back. The TabRow's tabs remain real role-Tab controls, so this
                // is an ADDITIONAL way to move, not the only one.
                //
                // Modifier.draggable adds NO semantics of its own -- unlike
                // Modifier.scrollable -- so it does not make this node something
                // TalkBack will auto-scroll, which is the whole reason the page is
                // a Box and not a HorizontalPager (see the note above). It still
                // sees the two-finger swipe, because TalkBack forwards that through
                // as ordinary touch. The drag is accumulated and acted on once when
                // it ends, so one flick moves exactly one tab.
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .draggable(
                            orientation = Orientation.Horizontal,
                            state = rememberDraggableState { delta -> dragTotal += delta },
                            onDragStarted = { dragTotal = 0f },
                            onDragStopped = {
                                if (dragTotal <= -swipeThresholdPx && currentPage < pageTitles.lastIndex) {
                                    currentPage++
                                } else if (dragTotal >= swipeThresholdPx && currentPage > 0) {
                                    currentPage--
                                }
                                dragTotal = 0f
                            }
                        )
                ) {
                    when (currentPage) {
                        0 -> ModesScreen(
                            modeRefresh,
                            onModeChanged = { picked -> readingMode = picked }
                        )
                        1 -> {
                            // One remember for both: voiceLanguageLabels rebuilds
                            // LangStore.languages as a side effect, and the flags
                            // are read from it, so they must not be split apart.
                            val page = remember(modeRefresh) {
                                val names = voiceLanguageLabels(context, modeIntOf(readingMode))
                                Pair(names, voiceLanguageEngines(modeIntOf(readingMode)))
                            }
                            ConfigurationScreen(page.first, page.second, onLanguage, onDeleteConfiguration, onDisableLanguage)
                        }
                        2 -> PerAppScreen(modeRefresh, onOpenApp)
                        else -> AdvancedScreen(modeRefresh, requestNotificationPermission)
                    }
                }
            }
        }
    }
}

// THE FAB'S ICON AND LABEL, through Material's CONTENT overload of
// ExtendedFloatingActionButton (owner, 2026-09-30: every reader, fast swipes
// read in full). The icon + text overload wraps its label in its own
// `Row(Modifier.clearAndSetSemantics {})` (material3 1.4.0,
// FloatingActionButton.kt), which is a semantics CHILD of the button -- so the
// button's role and name went to fake child nodes, not to the node a reader
// focuses. Here the icon has no description and the label is only drawn, so
// the FAB has no children and is ONE node. 12dp between them is Material's
// ExtendedFabEndIconPadding, private in that file.
// Also the per-app screens' floating buttons (PerAppScreens.kt).
@Composable
fun FabLabel(iconRes: Int, label: String) {
    Icon(painterResource(iconRes), contentDescription = null)
    Spacer(Modifier.width(12.dp))
    SilentText(label)
}
