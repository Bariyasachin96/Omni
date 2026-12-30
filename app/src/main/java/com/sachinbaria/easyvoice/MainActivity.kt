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
// 48dp, not px: a draggable reports raw pixels, so a pixel constant is a different distance on every phone.
// Restored 2026-09-17 at the owner's request; Voice setup's swipe uses the same. CODE_NOTES, "the swipe distance".
val SWIPE_THRESHOLD = 48.dp
class MainActivity : EvActivity() {
    private var modeRefresh by mutableIntStateOf(0)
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
        // Before super.onCreate: that is where the window theme is read.
        installSplashScreen()
        super.onCreate(savedInstanceState)
        lifecycle.addObserver(EngineFinder.mainScreen)
        LangStore.ensureLoaded(this)
        if (savedInstanceState == null) EasyVoiceTtsService.recallWhenBound(this, "app opened")
        if (savedInstanceState == null) askForAnnouncementsOnce()
        setContent {
            val scan by EngineFinder.scanState.collectAsStateWithLifecycle()
            EasyVoiceTheme {
                MainScreen(
                    scanning = scan.applied == 0,
                    scanLine = scan.progress.ifEmpty { stringResource(R.string.scan_checking_engines) },
                    modeRefresh = modeRefresh + scan.applied,
                    // core-ktx toBitmap: it restores the drawable's bounds and reuses a BitmapDrawable's own bitmap.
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
                    onOpenPiperVoices = { startActivity(Intent(this, PiperVoicesActivity::class.java)) },
                    onOpenDownloadedVoices = { startActivity(Intent(this, DownloadedVoicesActivity::class.java)) },
                    onDeleteConfiguration = { index ->
                        val entry = LangStore.voiceEntryAt(modeIntOf(LangStore.readingMode()), index)
                        if (entry != null) {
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
                        // NotificationManagerCompat answers for every version: androidx removes the permission below 33.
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
    // Drawn once per process, keyed by density (owner, 2026-11-19).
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
    onAddApp: () -> Unit = { },
    onOpenApp: (String) -> Unit = { },
    onOpenPiperVoices: () -> Unit = { },
    onOpenDownloadedVoices: () -> Unit = { }
) {
    val context = LocalContext.current
    val pageTitles = listOf(stringResource(R.string.tab_modes), stringResource(R.string.tab_configuration),
        stringResource(R.string.tab_download_voices), stringResource(R.string.tab_advanced))
    val pageIcons = listOf(R.drawable.ic_tab_modes, R.drawable.ic_tune, R.drawable.ic_download, R.drawable.ic_tab_advanced)
    val configTitles = listOf(stringResource(R.string.tab_system_voice), stringResource(R.string.tab_per_app))
    // A var, because the Modes tab changes the mode without bumping modeRefresh, and both FABs read it.
    var readingMode by remember(modeRefresh) { mutableStateOf(LangStore.readingMode()) }
    // None mode is deleted (owner, 2026-12-30, through main), so dual is the only mode without a language list.
    val showAddLanguage = readingMode != "dual"
    // Plain state, not a PagerState: see the Box below.
    var currentPage by rememberSaveable { mutableIntStateOf(0) }
    // 0 = System voice, 1 = App voice.
    var configTab by rememberSaveable { mutableIntStateOf(0) }
    var dragTotal by remember { mutableFloatStateOf(0f) }
    val swipeThresholdPx = with(LocalDensity.current) { SWIPE_THRESHOLD.toPx() }
    Scaffold(
        floatingActionButton = {
            // A mode that is not a row gets no button (owner, 2026-09-09). CODE_NOTES, "the mode button".
            if (!scanning && currentPage == 0 && readingMode !in HIDDEN_MODES) {
                val modeTitleRes = modeRowSpecs.firstOrNull { it.first == readingMode }?.second
                val settingsName =
                    if (modeTitleRes == null) stringResource(R.string.mode_settings)
                    else stringResource(R.string.mode_settings_of, stringResource(modeTitleRes))
                val openSettings = { onOpenModeSettings(readingMode) }
                // Stated, not left to the default: the baseline primaryContainer measured 1.28:1 against the page.
                ExtendedFloatingActionButton(
                    onClick = openSettings,
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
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
            // Always composed: dropping it on a short window took About and TTS settings with it.
            TopAppBar(
                // headlineSmall + Bold in `primary`: 12.32:1 against the page.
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
                // The Configuration row's own shape, so the two menus behave alike (INVARIANTS #7), and no `listItem` because nothing here publishes a CollectionInfo. CODE_NOTES, MAIN SCREEN SLICE.
                actions = {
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
                                    EngineFinder.rescanWhenBack()
                                } catch (_: android.content.ActivityNotFoundException) {
                                    InAppMessage.show(noTtsSettings)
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
                // Transparent, not the background colour: the bar cannot then disagree with what is painted behind it.
                colors = TopAppBarDefaults.topAppBarColors().copy(
                    containerColor = Color.Transparent
                )
            )
        },
        bottomBar = {
            if (!scanning) {
                // All on screen and fixed: explore by touch finds a tab only where it is drawn. PrimaryTabRow, not TabRow, which is deprecated since material3 1.4.0.
                PrimaryTabRow(selectedTabIndex = currentPage) {
                    for (index in pageTitles.indices) {
                        MainTab(
                            title = pageTitles[index],
                            iconRes = pageIcons[index],
                            selected = currentPage == index,
                            onClick = {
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
                    // The page's own tab label names the page (audit item 15, 2026-12-27).
                    .semantics { paneTitle = pageTitles[currentPage] + ", " + settingsPane }
            ) {
                // A Box, not a pager: a scroll container auto-scrolls under TalkBack. CODE_NOTES, "a Box, not a pager".
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .draggable(
                            orientation = Orientation.Horizontal,
                            state = rememberDraggableState { delta -> dragTotal += delta },
                            onDragStarted = { dragTotal = 0f },
                            // The four main tabs only (owner, 2026-12-10); Configuration's own are chosen on its row.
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
                            // Configuration's own two tabs: a secondary row (owner, 2026-12-09), fixed like the main row.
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
                                    // One remember for both: voiceLanguageLabels rebuilds LangStore.languages.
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

// The content overload, so the FAB is one node: the icon+text overload wraps its label in a semantics child.
@Composable
fun FabLabel(iconRes: Int, label: String) {
    Icon(painterResource(iconRes), contentDescription = null)
    Spacer(Modifier.width(12.dp))
    SilentText(label)
}

// The name goes last, as a clearing node (INVARIANTS #7), and the label is our own Text so auto-size sizes it.
// CODE_NOTES, "one tab".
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
            // 10sp floor: it binds only below the smallest width the app supports. CODE_NOTES, "the tab label's size".
            autoSize = WholeWordsAutoSize(minFontSize = 10.sp, maxFontSize = labelStyle.fontSize)
        )
    }
}

// THE TAB LABEL'S SIZE: StepBased's search plus one test, that the longest word's minIntrinsicWidth fits the line.
// CODE_NOTES, "the tab label's size is capped by fit".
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
        // Printed so the floor can be read off a device (EVTABS), debug only. The tag is EasyVoiceLogger.TAG with the
        // prefix in the message, because invariant #14 allows one tag; the prefix is what a workflow greps for.
        // Quiet in release, on purpose.
        if (BuildConfig.DEBUG) {
            EasyVoiceLogger.info(EasyVoiceLogger.TAG, "EVTABS auto-size picked " + current.toSp().value + "sp (" +
                current + "px) for \"" + text.text + "\" in " + constraints.maxWidth + "px, floor " +
                minFontSize.value + "sp" + (if (current <= smallest + 0.01f) " AT THE FLOOR" else ""))
        }
        return current.toSp()
    }

    private fun TextAutoSizeLayoutScope.fits(constraints: Constraints, text: AnnotatedString, fontSize: TextUnit): Boolean {
        val laid = performLayout(constraints, text, fontSize)
        val cutShort = laid.lineCount > 0 && laid.isLineEllipsized(laid.lineCount - 1)
        return !laid.hasVisualOverflow && !cutShort && laid.multiParagraph.intrinsics.minIntrinsicWidth <= constraints.maxWidth
    }
}
