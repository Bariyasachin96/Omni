package com.sachinbaria.easyvoice
import android.content.Intent
import android.os.Bundle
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
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.SecondaryTabRow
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.text.modifiers.TextAutoSizeLayoutScope
import androidx.compose.material3.ripple
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import kotlin.math.floor
// How far a horizontal drag must travel before it counts as a tab swipe. RESTORED 2026-09-17 at the owner's request,
// after being removed the same day on their instruction that navigation is TalkBack's job - they tried it without and
// wanted the gesture back. Stated in DP and converted with LocalDensity at the point of use, because a draggable
// reports RAW PIXELS and a raw-pixel constant is a different distance on every phone (the old 150f was 50dp on xhdpi,
// 37dp on xxhdpi). 48dp is Material's own minimum touch target, past the ~8dp touch slop. Voice setup uses the same.
val SWIPE_THRESHOLD = 48.dp
class MainActivity : EvActivity() {
    // THIS SCREEN SCANS NOTHING (owner, 2026-11-19: "jitni bhi double double scanning Jagah Jagah per ho rahi na vah
    // Sab Hata Dena sirf ek hi Jagah per scanning honi chahie vah bhi Ram Ke Andar"). It started a scan of its own in
    // every onCreate - a rotation and every return to the app included - although the process already held one. There
    // is one scan now, in the background, in EngineFinder, and this screen shows what it left in memory
    // (EngineFinder.scanState); only a process with no finished scan shows the scanning page, and that page waits too.
    private var modeRefresh by mutableIntStateOf(0)
    // ANNOUNCEMENTS ARRIVE AS NOTIFICATIONS, and from Android 13 a notification needs
    // POST_NOTIFICATIONS. Asked once per installation, the first time the main
    // screen opens -- only when Firebase is configured and the switch is on, and
    // never again after an answer (Advanced's switch asks again when turned on).
    // Below 13 the launcher shows nothing (androidx removes the permission from
    // the request, see requestNotificationPermission below).
    private fun askForAnnouncementsOnce() {
        if (!Announcements.configured(this) || !EasyVoiceTtsService.announcementsFlag) return
        if (androidx.core.app.NotificationManagerCompat.from(this).areNotificationsEnabled() || LangStore.announcementsAsked(this)) return
        LangStore.setAnnouncementsAsked(this)
        @android.annotation.SuppressLint("InlinedApi")
        val permission = android.Manifest.permission.POST_NOTIFICATIONS
        try { notificationPermissionLauncher.launch(permission) } catch (_: Exception) {}
    }
    private val notificationPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            EasyVoiceLogger.debug("TTS") { "Notification permission granted" }
        } else {
            // A REFUSAL IS NO LONGER INDISTINGUISHABLE FROM A PERMANENT ONE (2026-12-27, audit item 13). This branch
            // wrote a debug line and nothing else: the announcements switch then read OFF with nothing on screen
            // saying where to fix it, and nothing told the person whether they had merely declined once or turned it
            // off for good. shouldShowRequestPermissionRationale is the framework's own answer to which one it is; it
            // is logged rather than branched on, because the message below is true in both cases and a second string
            // for the other one is the owner's decision, not a convenience at the keyboard.
            @android.annotation.SuppressLint("InlinedApi")
            val permission = android.Manifest.permission.POST_NOTIFICATIONS
            val canAskAgain = androidx.core.app.ActivityCompat.shouldShowRequestPermissionRationale(this, permission)
            EasyVoiceLogger.info("TTS", "notification permission denied, can ask again: " + canAskAgain)
            InAppMessage.show(getString(R.string.notification_rationale), long = true)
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
        lifecycle.addObserver(EngineFinder.mainScreen)
        // Read from the file once per process, by whoever comes first; an open
        // after that -- a rotation, every return -- uses what memory holds.
        LangStore.ensureLoaded(this)
        // If a kill moved the screen reader to another engine, opening Easy Voice
        // brings it back (a no-op when it is already here). Through the service's
        // own start, so the reader lets go of that engine only once Easy Voice
        // holds it too (see recallWhenBound: recalling first is how a force stop
        // left Google TTS refusing every language).
        if (savedInstanceState == null) EasyVoiceTtsService.recallWhenBound(this, "app opened")
        // Announcements (Announcements.kt): ask once for the notification permission
        // they need. The topic is brought in line with the switch by the service's own
        // start (Announcements.refresh at the end of its startup walk), which opening
        // this screen makes happen; asking here as well was the same call for the same
        // moment.
        if (savedInstanceState == null) askForAnnouncementsOnce()
        setContent {
            // The scan's state, held in memory and collected only while this
            // screen is started (lifecycle-runtime-compose).
            val scan by EngineFinder.scanState.collectAsStateWithLifecycle()
            EasyVoiceTheme {
                MainScreen(
                    scanning = scan.applied == 0,
                    scanLine = scan.progress.ifEmpty { stringResource(R.string.scan_checking_engines) },
                    // The refresh key: everything the screen lists is read again
                    // when it comes back (onResume) and when a scan result is
                    // applied while it shows. Both only ever grow, so their sum
                    // changes exactly when either does.
                    modeRefresh = modeRefresh + scan.applied,
                    // core-ktx's Drawable.toBitmap, not a hand-rolled Bitmap + Canvas. It does two things the hand-rolled
                    // version did not: it RESTORES the drawable's original bounds afterwards instead of leaving it resized,
                    // and it returns a BitmapDrawable's own bitmap directly when the size already matches - which is the
                    // API 24-25 launcher icon, where ours allocated and redrew for nothing. The explicit width and height
                    // keep our fallback for a drawable with no intrinsic size, and are toBitmap's own defaults.
                    appIcon = remember { launcherIcon() },
                    onOpenModeSettings = { mode ->
                        startActivity(Intent(this, ModeSettingsActivity::class.java).putExtra("mode", mode))
                    },
                    onAddLanguage = { startActivity(Intent(this, LanguagesActivity::class.java)) },
                    onLanguage = { index ->
                        startActivity(Intent(this, VoiceSetupActivity::class.java).putExtra(IntentExtras.LANG_INDEX, index))
                    },
                    onAddApp = { startActivity(Intent(this, AppsActivity::class.java)) },
                    onOpenApp = { pkg ->
                        startActivity(Intent(this, AppConfigActivity::class.java).putExtra(IntentExtras.APP_PKG, pkg))
                    },
                    // The Download voices tab's two buttons (owner, 2026-12-09:
                    // "download voiceis wala uska alag se tab rakhiye").
                    onOpenPiperVoices = { startActivity(Intent(this, PiperVoicesActivity::class.java)) },
                    onOpenDownloadedVoices = { startActivity(Intent(this, DownloadedVoicesActivity::class.java)) },
                    // Wipe what was configured AND drop the language. A language
                    // the current mode requires cannot leave the list -- the same
                    // guard onRowToggled has -- but its settings can still go, so
                    // do that much and say why it stays.
                    onDeleteConfiguration = { index ->
                        val entry = LangStore.voiceEntryAt(modeIntOf(LangStore.readingMode()), index)
                        if (entry != null) {
                            // Not waited for (LangStore.persistLanguages): the
                            // list this tab rebuilds next is read after its own
                            // waiting write, which the one queue runs after these.
                            LangStore.clearConfiguration(this, entry, later = true)
                            if (isRequiredLanguage(entry.iso3)) {
                                InAppMessage.show(getString(R.string.toast_configuration_deleted_kept, entry.displayName), long = true)
                            } else {
                                entry.disabled = true
                                LangStore.persistDisabled(this, later = true)
                                InAppMessage.show(getString(R.string.toast_configuration_deleted, entry.displayName))
                            }
                            modeRefresh++
                        }
                    },
                    // Drop the language but keep everything configured for it, so
                    // adding it back later restores the voice and the sliders.
                    onDisableLanguage = { index ->
                        val entry = LangStore.voiceEntryAt(modeIntOf(LangStore.readingMode()), index)
                        if (entry != null) {
                            if (isRequiredLanguage(entry.iso3)) {
                                InAppMessage.show(getString(R.string.toast_language_required, entry.displayName), long = true)
                            } else {
                                entry.disabled = true
                                LangStore.persistDisabled(this, later = true)
                                InAppMessage.show(getString(R.string.toast_language_disabled, entry.displayName))
                                modeRefresh++
                            }
                        }
                    },
                    requestNotificationPermission = {
                        // NotificationManagerCompat answers the question for every Android version with one call: from 33
                        // it is false until POST_NOTIFICATIONS is granted, and below 33 there is no permission to ask for,
                        // so it is true unless the user blocked notifications themselves - no version branch needed.
                        // InlinedApi is suppressed because the library already does the version check lint asks for:
                        // below 33 the launcher's ContextCompat.checkSelfPermission answers POST_NOTIFICATIONS from
                        // areNotificationsEnabled(), and ActivityCompat.requestPermissions REMOVES it from the request
                        // (androidx.core's own source), so an older phone is never shown a dialog for it.
                        if (!androidx.core.app.NotificationManagerCompat.from(this).areNotificationsEnabled()) {
                            @android.annotation.SuppressLint("InlinedApi")
                            val permission = android.Manifest.permission.POST_NOTIFICATIONS
                            try { notificationPermissionLauncher.launch(permission) } catch (_: Exception) {}
                        }
                    }
                )
            }
        }
    }
    // THE LAUNCHER ICON IS DRAWN ONCE PER PROCESS (owner, 2026-11-19: "Ram mein le
    // jaane layak"). Loading the adaptive icon and drawing it into a bitmap ran on
    // every open of this screen, a rotation included; it depends only on the
    // screen's density, so the bitmap is kept for it.
    private fun launcherIcon(): androidx.compose.ui.graphics.ImageBitmap? {
        val density = resources.displayMetrics.density
        drawnIcon?.let { if (it.first == density) return it.second }
        val icon = try {
            val drawable = applicationInfo.loadIcon(packageManager)
            val width = if (drawable.intrinsicWidth > 0) drawable.intrinsicWidth else 96
            val height = if (drawable.intrinsicHeight > 0) drawable.intrinsicHeight else 96
            drawable.toBitmap(width, height).asImageBitmap()
        } catch (_: Exception) { null }
        drawnIcon = density to icon
        return icon
    }
    override fun onPause() {
        LangStore.persistAll(this)
        super.onPause()
    }
    companion object {
        @Volatile private var drawnIcon: Pair<Float, androidx.compose.ui.graphics.ImageBitmap?>? = null
    }
    override fun onResume() {
        super.onResume()
        modeRefresh++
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
    // App voice configuration (owner, 2026-11-10: "alag sa hi tab"): Add app,
    // and opening one app's setup.
    onAddApp: () -> Unit = { },
    onOpenApp: (String) -> Unit = { },
    // The Download voices tab: Piper's download screen, and the list of the
    // voices on the phone.
    onOpenPiperVoices: () -> Unit = { },
    onOpenDownloadedVoices: () -> Unit = { }
) {
    val context = LocalContext.current
    // FOUR TABS (owner, 2026-12-09): Modes (named Main Settings until 2026-12-10); Configuration, which holds System
    // voice configuration and App voice configuration as its own two tabs at its top; Download voices (it was an item
    // of the three-dot menu); and Advanced. About and help is in the three-dot menu (2026-12-08), and the donation is
    // part of its page (2026-12-09).
    val pageTitles = listOf(stringResource(R.string.tab_modes), stringResource(R.string.tab_configuration),
        stringResource(R.string.tab_download_voices), stringResource(R.string.tab_advanced))
    val pageIcons = listOf(R.drawable.ic_tab_modes, R.drawable.ic_tune, R.drawable.ic_download, R.drawable.ic_tab_advanced)
    val configTitles = listOf(stringResource(R.string.tab_system_voice), stringResource(R.string.tab_per_app))
    // Reading the mode is cheap; the language list is NOT (it rebuilds LangStore and commits), so it is built inside
    // the Configuration page instead, which the pager composes only while that tab is showing. A `var`, because the
    // Modes tab changes the mode without bumping modeRefresh - it writes the store directly - and BOTH floating
    // buttons depend on the answer: re-reading the mode on the refresh key alone left each of them one mode behind.
    var readingMode by remember(modeRefresh) { mutableStateOf(LangStore.readingMode()) }
    val showAddLanguage = readingMode != "none" && readingMode != "dual"
    // Plain state instead of a PagerState. See the comment on the content Box
    // below for why the pager had to go. rememberSaveable, Compose's own way to
    // keep UI state through a rotation, a theme or font change and a process
    // restore: the tab you were on is the tab you come back to.
    var currentPage by rememberSaveable { mutableIntStateOf(0) }
    // Which of the Configuration tab's own two tabs shows: 0 System voice
    // configuration, 1 App voice configuration. Kept like the page, so coming
    // back to Configuration shows the one you left.
    var configTab by rememberSaveable { mutableIntStateOf(0) }
    var dragTotal by remember { mutableFloatStateOf(0f) }
    // dp -> px once per composition, with the library's own density rather than
    // a hand-multiplied displayMetrics read.
    val swipeThresholdPx = with(LocalDensity.current) { SWIPE_THRESHOLD.toPx() }
    Scaffold(
        floatingActionButton = {
            // The selected mode's settings, in the corner rather than on the selected radio's own row, where the control
            // moved down the list every time the mode changed. The VISIBLE label is the short "Settings" and the
            // ACCESSIBLE name the whole "<Mode> settings" - WCAG 2.5.3 asks the name to CONTAIN the visible label.
            // A MODE THAT IS NOT A ROW GETS NO BUTTON EITHER (owner, 2026-09-09), and the test comes from the same list
            // ModesScreen walks. What it costs: Google mode's "Select preferred language" is unreachable while google
            // is in force. The WCAG history and the 29-character figure: CODE_NOTES, "the mode button".
            if (!scanning && currentPage == 0 && readingMode !in HIDDEN_MODES) {
                val modeTitleRes = modeRowSpecs.firstOrNull { it.first == readingMode }?.second
                val settingsName =
                    if (modeTitleRes == null) stringResource(R.string.mode_settings)
                    else stringResource(R.string.mode_settings_of, stringResource(modeTitleRes))
                val openSettings = { onOpenModeSettings(readingMode) }
                // BOTH FABs MOVED BACK TO THE CONTAINER PAIR (owner, 2026-09-17), which is also Material's own default
                // for a FAB. They were pinned to `primary`/`onPrimary` because the BASELINE `primaryContainer` (#4F378B)
                // measured 1.28:1 against the page and the FAB shipped effectively invisible - the bug the first device
                // test of the Compose migration found. The theme now sets `primaryContainer` to #6750A4, 3.26:1 against
                // the black page with a 6.44:1 white label, so the override's reason is gone. Stated rather than left to
                // the default, so a future scheme change cannot make it invisible again without this line being read.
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
            if (!scanning && currentPage == 1 && configTab == 0 && showAddLanguage) {
                val addLanguage = stringResource(R.string.add_language)
                ExtendedFloatingActionButton(
                    onClick = onAddLanguage,
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.semantics { contentDescription = addLanguage },
                ) { FabLabel(R.drawable.ic_add, addLanguage) }
            }
            // App voice configuration's own Add button: the apps list, as Add
            // language opens the languages.
            if (!scanning && currentPage == 1 && configTab == 1) {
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
            // THE BAR IS ALWAYS COMPOSED NOW, AND DROPPING IT ON A SHORT WINDOW BECAME A REAL REGRESSION THE MOMENT IT
            // GAINED ACTIONS (found in review, 2026-09-17, before it shipped): `if (!compactHeight)` was right while the
            // bar held only a title, and wrong once the overflow menu became the app's ONLY route to About and the
            // system TTS settings - on a landscape phone the bar vanished and took both with it. 64dp is what a short
            // window pays to keep two screens reachable. Google's worked example and 480dp: CODE_NOTES, "the bar is
            // always composed".
            TopAppBar(
                // THE APP'S NAME IS THE ACCENT ON THE PAGE NOW, NOT A FILLED BAR (owner, 2026-09-17). headlineSmall is
                // Material's 24sp role - the bar's own default is titleLarge at 22sp - with Bold on top, and the colour
                // is the scheme's `primary`, PaletteTokens.Primary80 #D0BCFF: 12.32:1 against the pitch-black page,
                // where the filled bar's white-on-#6750A4 was 6.44:1, so this is the more legible of the two as well as
                // the quieter. `fontWeight` is passed as its own argument rather than through `style.copy(...)`: Text
                // takes it directly and it is one fewer TextStyle allocation per composition.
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
                // MORE OPTIONS: the two buttons that NAVIGATE (owner, 2026-09-17). "About Easy Voice" and "TTS
                // Settings" used to sit at the top of the Advanced tab, where they were the only two controls that
                // opened another screen instead of changing a setting, and a blind user had to swipe to the third tab
                // and past its whole column to reach either. In the bar they are two stops from anywhere in the app.
                // THE SHAPE IS THE ONE THE CONFIGURATION ROW ALREADY USES, copied rather than reinvented so the two
                // menus behave identically: a Box so the menu anchors to the button, an IconButton named with a plain
                // `semantics {}` block, and each item named the same way (INVARIANTS #7). The click is the item's own.
                // The IconButton's `Icon(contentDescription = null)` adds no semantics modifier, so the button has no
                // semantics children and `android.widget.Button` lands on the focused node by itself.
                // NO `listItem` ON THE TWO ITEMS, for the reason written at the Configuration menu: nothing here
                // publishes a CollectionInfo, and the delegate writes an item index with no cross-check, so half a
                // declaration hands a reader a position out of a collection whose size it was never told.
                actions = {
                    // NOT DRAWN DURING THE SCAN (owner, 2026-09-17). They are right, and it is the rule the rest of this
                    // screen already follows: the tab row is `if (!scanning)` and so are both FABs. The scan screen is
                    // deliberately ONE thing - a headline and a polite live region naming the engine being read - and a
                    // control that leads somewhere else does not belong on it. The bar was the only thing left ungated,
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
                                    // Voices are installed from there: the scan reads the
                                    // engines again when the app comes back.
                                    EngineFinder.rescanWhenBack()
                                } catch (_: android.content.ActivityNotFoundException) {
                                    InAppMessage.show(noTtsSettings)
                                }
                            }
                            val openAbout = {
                                menuOpen = false
                                context.startActivity(Intent(context, AboutActivity::class.java))
                            }
                            // Two items (owner, 2026-12-09): Download voices is a
                            // tab of its own and the donation is part of About.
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
                // EVERY TAB ON SCREEN, every one where it is (owner, 2026-12-03): explore by touch finds a tab only where
                // it is drawn, so a scrollable row (the last tab off the screen until scrolled to) was rejected. Four
                // tabs again since 2026-12-08; the row stays fixed.
                // A PRIMARY row, not TabRow (deprecated since material3 1.4.0): these are the app's top-level
                // destinations. FIXED: PrimaryTabRow gives every tab an equal share of the window's width on any screen
                // - a phone, a tablet, a TV - and each label takes the size that fits its share by Compose's auto-size.
                PrimaryTabRow(selectedTabIndex = currentPage) {
                    for (index in pageTitles.indices) {
                        MainTab(
                            title = pageTitles[index],
                            iconRes = pageIcons[index],
                            selected = currentPage == index,
                            onClick = {
                                // Where the app went next: the tab that was
                                // chosen, what was showing before it, and the
                                // destination it moved to.
                                currentPage = index
                            }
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
                    // ONE PANE TITLE FOR FOUR PAGES (2026-12-27, audit item 15). Every page announced "Easy Voice
                    // settings", so a reader swiping between Modes, Configuration, Download voices and Advanced heard
                    // the same boundary each time and nothing named the page it had arrived on. The page's own tab
                    // label is that name and it is already a resource, so this needs no new string: the four labels
                    // are the four pages. settingsPane stays in the title because it is what says these are settings.
                    .semantics { paneTitle = pageTitles[currentPage] + ", " + settingsPane }
            ) {
                // A plain Box, NOT a HorizontalPager, and this is a hard rule: a pager is a scroll container, and the
                // Compose delegate makes every scroll container auto-scrollable for TalkBack - so reading past the last
                // row jumped to the next tab and reading back past the first jumped to the previous one. A Box
                // publishes no scroll semantics, so the page is a boundary; draggable adds none either (unlike
                // scrollable) and still sees the swipe. THE SWIPE IS BACK (owner, 2026-09-17): tried without, and
                // wanted back. CODE_NOTES, "a Box, not a pager".
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .draggable(
                            orientation = Orientation.Horizontal,
                            state = rememberDraggableState { delta -> dragTotal += delta },
                            onDragStarted = { dragTotal = 0f },
                            // A swipe moves between the FOUR main tabs only
                            // (owner, 2026-12-10: "configuration Mein Jaate Hain
                            // FIR Jo donon system voice Mein bich mein jo swiping
                            // Hoti Hai vah swiping nahin rakhni hai"). The
                            // Configuration tab's own two tabs are chosen on its
                            // own tab row, and the one last chosen is kept: a
                            // swipe into Configuration shows it again.
                            onDragStopped = {
                                if (dragTotal <= -swipeThresholdPx) {
                                    if (currentPage < pageTitles.lastIndex) currentPage++
                                } else if (dragTotal >= swipeThresholdPx) {
                                    if (currentPage > 0) currentPage--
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
                        1 -> Column(Modifier.fillMaxSize()) {
                            // CONFIGURATION'S OWN TABS, at its top (owner,
                            // 2026-12-09). A SECONDARY row: Material's tab row
                            // for the parts of one destination, under the primary
                            // row's destinations. Fixed, as the main row is: both
                            // tabs on screen, each half the width, its label sized
                            // by MainTab's auto-size. The row applies
                            // selectableGroup(), so a screen reader says "1 of 2".
                            SecondaryTabRow(selectedTabIndex = configTab) {
                                for (index in configTitles.indices) {
                                    MainTab(
                                        title = configTitles[index],
                                        iconRes = null,
                                        selected = configTab == index,
                                        onClick = { configTab = index }
                                    )
                                }
                            }
                            Box(Modifier.fillMaxWidth().weight(1f)) {
                                if (configTab == 0) {
                                    // One remember for both: voiceLanguageLabels
                                    // rebuilds LangStore.languages as a side effect,
                                    // and the flags are read from it, so they must
                                    // not be split apart.
                                    val page = remember(modeRefresh) {
                                        val names = voiceLanguageLabels(context, modeIntOf(readingMode))
                                        Pair(names, voiceLanguageEngines(modeIntOf(readingMode)))
                                    }
                                    ConfigurationScreen(page.first, page.second, onLanguage, onDeleteConfiguration, onDisableLanguage)
                                } else {
                                    PerAppScreen(modeRefresh, onOpenApp)
                                }
                            }
                        }
                        2 -> DownloadVoicesScreen(onPiper = onOpenPiperVoices, onDownloaded = onOpenDownloadedVoices)
                        else -> AdvancedScreen(modeRefresh, requestNotificationPermission)
                    }
                }
            }
        }
    }
}

// THE FAB'S ICON AND LABEL, through Material's CONTENT overload of ExtendedFloatingActionButton (owner, 2026-09-30:
// every reader, fast swipes read in full). The icon + text overload wraps its label in its own
// `Row(Modifier.clearAndSetSemantics {})` (material3 1.4.0, FloatingActionButton.kt), which is a semantics CHILD of
// the button - so the button's role and name went to fake child nodes, not to the node a reader focuses. Here the
// icon has no description and the label is only drawn, so the FAB has no children and is ONE node. 12dp between them
// is Material's ExtendedFabEndIconPadding, private in that file. Also the per-app screens' floating buttons.
@Composable
fun FabLabel(iconRes: Int, label: String) {
    Icon(painterResource(iconRes), contentDescription = null)
    Spacer(Modifier.width(12.dp))
    SilentText(label)
}

// ==========================================================================
//  ONE TAB OF THE MAIN SCREEN (owner, 2026-12-03; four tabs since 2026-12-08): material3's Tab as material3 builds
//  it, with two things from the library changed, both read at the source. The label is a Text with Compose's own
//  auto-size, because material3's text slot pads the label 16dp each side and leaves 40-50dp of a phone's fifth - and
//  a Text inside material3's Tab is a semantics CHILD, so the role lands on a fake node TalkBack walks and other
//  readers do not. The NAME goes LAST, as a clearing node, the pattern every list row here uses: semantics merge tail
//  to head, so the clear drops the icon and the label and the selectable still writes the role, the state and the
//  click on top. One node, named by the title alone and no ", N of M" - the delegate derives that itself. The
//  Configuration tab's own two tabs are this tab too, in a SecondaryTabRow with no icon. CODE_NOTES, "one tab".
// ==========================================================================
@Composable
private fun MainTab(title: String, iconRes: Int?, selected: Boolean, onClick: () -> Unit) {
    val labelStyle = MaterialTheme.typography.titleSmall
    Column(
        modifier = Modifier
            .selectable(
                selected = selected,
                interactionSource = null,
                indication = ripple(),
                role = Role.Tab,
                onClick = onClick
            )
            .clearAndSetSemantics { contentDescription = title }
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .padding(horizontal = 4.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)
    ) {
        if (iconRes != null) Icon(painterResource(iconRes), contentDescription = null)
        Text(
            text = title,
            style = labelStyle,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            // THE FLOOR IS 10sp, AND IT IS A GUARANTEE RATHER THAN A FIX (2026-12-27). Measured (build 1300, 360dp where
            // a tab leaves 214px for text): the size the auto-size picks sits at or above 10sp at 320dp and at every
            // wider shape, so this changes NOTHING on any real device. What it changes is the case that is below the
            // smallest width the app supports: a label there would have shrunk to 6sp, which is whole and unreadable at
            // once, and is now cut instead - an honest failure rather than a silent one.
            // IT DOES NOT FIX THE THING IT LOOKS LIKE IT SHOULD. One label, "Configuration", stops growing with the
            // phone's font scale because its word is already as wide as its tab; a floor gives no width, so it cannot
            // help there. docs/CODE_NOTES, "the tab label's size is capped by fit".
            autoSize = WholeWordsAutoSize(minFontSize = 10.sp, maxFontSize = labelStyle.fontSize)
        )
    }
}

// ==========================================================================
//  THE TAB LABEL'S SIZE: Compose's own text auto-size, whole words only.
//  TextAutoSize.StepBased (foundation 1.13.1, TextAutoSize.kt) finds the biggest size at which the text stays inside
//  its box and its maxLines. A word wider than the line does not count against it: the line breaker splits the word
//  over two lines (a desperate break) and the text still "fits" - with a larger font setting a phone's fifth showed
//  "Advanced" as "Advance" / "d". So this is StepBased's own search (halving the range down to one step, then one
//  step up if that still fits), with one more test, from the library's own measurement of the longest word at the
//  size tried: MultiParagraphIntrinsics.minIntrinsicWidth must fit the line. TextAutoSize is the library's interface
//  for exactly this; StepBased's own test is private and the layout scope is sealed. No width of ours: the tab's
//  width comes from PrimaryTabRow, the sizes from Material's type scale. The floor (10sp) is reached only where the
//  text cannot fit at a larger size, and the label is then ellipsized.
// ==========================================================================
private data class WholeWordsAutoSize(
    val minFontSize: TextUnit,
    val maxFontSize: TextUnit,
    val stepSize: TextUnit = 0.25.sp
) : TextAutoSize {
    override fun TextAutoSizeLayoutScope.getFontSize(constraints: Constraints, text: AnnotatedString): TextUnit {
        val step = stepSize.toPx()
        val smallest = minFontSize.toPx()
        val largest = maxFontSize.toPx()
        var low = smallest
        var high = largest
        var current = (low + high) / 2
        while (high - low >= step) {
            if (fits(constraints, text, current.toSp())) low = current else high = current
            current = (low + high) / 2
        }
        current = floor((low - smallest) / step) * step + smallest
        if (current + step <= largest && fits(constraints, text, (current + step).toSp())) current += step
        // THE SIZE THIS SEARCH PICKED, SAID BY THE CODE THAT PICKED IT (2026-12-27). Three attempts to read this out
        // of Compose all failed: layoutInput.style.fontSize is the CEILING handed in, TextLayoutResult does not
        // expose the choice, and a test-side derivation off the line box measured the line height instead. The
        // question it exists for is the floor: at a large font scale a width-bound word can force the search down to
        // minFontSize, and below that the word is cut rather than shrunk. Whether the 10sp floor binds at 1.3x was
        // arithmetic nobody had measured, so this prints the number and whether it landed ON the floor.
        //
        // THE TAG IS EasyVoiceLogger.TAG AND THE PREFIX IS IN THE MESSAGE, which reads backwards until you know why
        // (invariant #14): every log call in this tree must use EasyVoiceLogger.TAG or AutoTTS's "TTS", because a
        // stray tag literal once shipped the string "TAG" into the log file the owner attaches when reporting a
        // problem. The first version of this line used a tag of its own so a workflow could filter it, and #14
        // failed the build in ten seconds - correctly. So the app keeps ONE tag, the message carries "EVTABS" so it
        // is findable, and the workflow greps for it. If you are here because the prefix and the tag disagree: that
        // is the reason.
        //
        // QUIET IN RELEASE, ON PURPOSE: BuildConfig.DEBUG. buildConfig is enabled for this module (app/build.gradle.kts
        // :297) and BuildConfig is already read across the app, so the gate cannot fail the build - and every CI job
        // that runs these labels builds the debug variant, which is the only place this is read.
        if (BuildConfig.DEBUG) {
            EasyVoiceLogger.info(EasyVoiceLogger.TAG, "EVTABS auto-size picked " + current.toSp().value + "sp (" +
                current + "px) for \"" + text.text + "\" in " + constraints.maxWidth + "px, floor " +
                minFontSize.value + "sp" + (if (current <= smallest + 0.01f) " AT THE FLOOR" else ""))
        }
        return current.toSp()
    }

    private fun TextAutoSizeLayoutScope.fits(constraints: Constraints, text: AnnotatedString, fontSize: TextUnit): Boolean {
        val laid = performLayout(constraints, text, fontSize)
        // Cut short at its last line counts as not fitting, as StepBased
        // counts it under TextOverflow.Ellipsis (didOverflowByEllipsize).
        val cutShort = laid.lineCount > 0 && laid.isLineEllipsized(laid.lineCount - 1)
        return !laid.hasVisualOverflow && !cutShort && laid.multiParagraph.intrinsics.minIntrinsicWidth <= constraints.maxWidth
    }
}
