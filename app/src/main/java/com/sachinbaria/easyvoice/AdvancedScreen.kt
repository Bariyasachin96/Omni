package com.sachinbaria.easyvoice
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.app.ShareCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Material's list row owns the heights, padding and colours.
// THE SWITCH ROLE, ON/OFF AND THE CLICK ARE `toggleable`'s OWN (owner, 2026-09-29: "jis chij ke liye components
// available hai vah components use karo"). They used to be declared a second time by hand in `evControl`; that is gone.
// THE DESCRIPTION IS ITS OWN FOCUS STOP AGAIN (owner, 2026-09-30: "vah alag-alag chahie jo pahle tha"). On 2026-09-17
// it was folded into the switch's name so one swipe said both; the owner has asked for the earlier shape back. Do not
// fold them together again without the owner asking.
@Composable
fun SettingSwitch(
    label: String,
    checked: Boolean,
    enabled: Boolean = true,
    onChange: (Boolean) -> Unit
) {
    val haptic = LocalHapticFeedback.current
    // WHY THE STATE IS NAMED HERE (owner, 2026-10-07: "switch on/off karta hun to TalkBack announce nahin karta ...
    // Samsung"). Read in the libraries, not guessed: Compose UI 1.11+ announces a toggle by sending
    // CONTENT_CHANGE_TYPE_CHECKED - an Android 16 (API 36) constant - where 1.8..1.10 sent
    // CONTENT_CHANGE_TYPE_STATE_DESCRIPTION, and Android 15 and older and every TalkBack that does not know the new
    // flag (Samsung's) drop it. TalkBack says nothing on the click for a node that HAS a state description, because it
    // expects the STATE_DESCRIPTION change to say it - and Compose gives every Switch one ("On"). So on those phones
    // the click says nothing and the state change says nothing. Setting the state description ourselves makes Compose
    // send STATE_DESCRIPTION when it changes, which every TalkBack speaks.
    // The words are androidx's OWN strings - exactly what Compose would have said, in the phone's language - so nothing
    // is written by hand; only the event changes. lint calls them PrivateResource and advises copying them, which would
    // mean hand-typing "On"/"Off" in every language, the thing this avoids. If a future Compose drops them the build
    // fails to compile here, so the suppression is the safe side.
    @android.annotation.SuppressLint("PrivateResource")
    val stateWord = stringResource(
        if (checked) androidx.compose.ui.R.string.state_on else androidx.compose.ui.R.string.state_off
    )
    ListItem(
        trailingContent = { Switch(checked = checked, enabled = enabled, onCheckedChange = null) },
        colors = ListItemDefaults.colors(
            containerColor = Color.Transparent,
            contentColor = MaterialTheme.colorScheme.primary
        ),
        // `toggleable` is the whole control: the touch anywhere on the row, Material's minimum target, the Switch role,
        // the on/off state, the disabled state and the click a screen reader sends. The one thing added is the NAME.
        // THE NAME GOES LAST in the chain, as `clearAndSetSemantics` (owner, 2026-09-30: every reader, and fast swipes
        // read in full). Semantics are collected tail to head, so a clearing node at the TAIL resets only what is
        // tail-ward of it - nothing of ours - and `toggleable`, head-ward, still writes its own role, state and click on
        // top. What the clear removes is the row's CHILDREN (label, switch), and with no children Compose emits no fake
        // role/name nodes and puts the role and the name on the one node a reader focuses.
        // The system's own toggle tick, from the same onValueChange a finger and a double tap both reach.
        modifier = Modifier
            // MATERIAL3 1.5.0 (BOM 2026.11.01, 2026-11-20): the headlineContent ListItem is
            // deprecated, and the new one puts its own semantics(mergeDescendants = true)
            // AFTER the caller's modifier -- read in 1.5.0's InteractiveListItem -- where
            // the clearing node below resets it (Compose UI 1.13.0's
            // LayoutNode.calculateSemanticsConfiguration walks tail to head and a clearing
            // node starts the config afresh). The old ListItem's Surface carried the same
            // merge node AHEAD of the caller's modifier, so it stays here, first: the row
            // is the one merging, cleared node it always was.
            .semantics(mergeDescendants = true) {}
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = { picked ->
                    // ONE LINE PER PRESS, AND HERE IS THE ONLY PLACE IT CAN GO
                    // (owner, 2026-12-24: "which switch was pressed, what it did,
                    // where it went"). At the top of this composable it would fire
                    // on every recomposition instead of once per press; the store
                    // line that follows carries what the press wrote.
                    haptic.toggled(picked)
                    onChange(picked)
                }
            )
            .clearAndSetSemantics {
                contentDescription = label
                stateDescription = stateWord
            }
    ) {
        // "a small, regular-weight light purple font for option labels"
        // (owner, 2026-09-17). bodyMedium is Material's 14sp Normal role --
        // the label was bodyLarge, 16sp -- and the colour is the scheme's
        // own `primary`, which in this theme is PaletteTokens.Primary80
        // #D0BCFF at 12.32:1 on the black page. Set through
        // ListItemDefaults.colors(contentColor = ...) above rather than on
        // the Text, because that is the slot's own hook and it keeps the
        // disabled colour Material's.
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.clearAndSetSemantics { }
        )
    }
}

// A description is read on its own swipe, after the control it explains.
@Composable
fun SettingDescription(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
    )
}

// The gap that ends one option and starts the next. Named rather than repeated,
// because with all eight section headers gone from this screen it is now the
// ONLY thing separating one setting from the next, and it has to be the same
// everywhere or the grouping it creates is a lie. 12dp on top of
// SettingDescription's own 4 makes 16 -- the same measure the section header
// used to reserve above itself.
// One string, drawn once under the switch. It covers the Group size dropdown as well, which is why
// it is not passed through SettingOption.

@Composable
fun OptionGap() {
    Spacer(modifier = Modifier.height(12.dp))
}

// "INTEGRATE DESCRIPTIONS DIRECTLY WITH EACH OPTION" (owner, 2026-09-17), as one composable rather than as spacing
// repeated at thirteen call sites. The option and the sentence that explains it are now a single call, so they cannot
// drift apart, and the space that binds them - 4dp to its own description, 16dp to the next option - is stated once.
// With the section headers gone this grouping is the only structure the screen has left. The description is drawn as
// a sibling under the row and read on its own swipe.
@Composable
fun SettingOption(
    label: String,
    description: String,
    checked: Boolean,
    enabled: Boolean = true,
    onChange: (Boolean) -> Unit
) {
    SettingSwitch(label, checked, enabled, onChange)
    SettingDescription(description)
    OptionGap()
}

// STANDARD SIZE, NOT FULL WIDTH (owner, 2026-09-17: "jo bhi bade-bade buttons hain ... vah buttons bilkul standard kar
// do"). It was fillMaxWidth(), so every action on the Advanced tab stretched edge to edge and read as a slab rather
// than a button. Material sizes a Button from its own content plus its own padding, which is what "standard" means
// here, and a wrap-content button is also the shape the touch-target minimum is specified against; the 16dp horizontal
// padding stays, because it aligns this with every row above it. NOTHING ACCESSIBLE CHANGED: the name, the role, the
// click action and the 48dp minimum all come from EvButton. It is still its own name rather than a bare EvButton,
// because the tab's actions share one padding and stating it in one place stops the next one drifting.
@Composable
fun ActionButton(label: String, iconRes: Int, onClick: () -> Unit) {
    EvButton(
        label = label,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        iconRes = iconRes,
        onClick = onClick
    )
}

@Composable
fun AdvancedScreen(
    refreshKey: Int,
    requestNotificationPermission: () -> Unit
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val logScope = rememberCoroutineScope()
    // AutoTTS holds this checkbox (c3.k.D0) and re-runs setEnabled(K != 3) when
    // the punctuation mode changes; mirror that instead of deciding once at
    // composition, which left the switch stale after a trip to Mode settings.
    var punctuationModeIsSpecific by remember { mutableStateOf(EasyVoiceTtsService.punctuationModeInt == 3) }
    LaunchedEffect(refreshKey) {
        punctuationModeIsSpecific = EasyVoiceTtsService.punctuationModeInt == 3
    }
    var stripAudioAttr by remember { mutableStateOf(EasyVoiceTtsService.stripAudioAttrFlag) }
    var forceAccessibility by remember { mutableStateOf(EasyVoiceTtsService.forceAccessibilityFlag) }
    var keepAlive by remember { mutableStateOf(EasyVoiceTtsService.keepAliveFlag) }
    var phoneSpeaker by remember { mutableStateOf(EasyVoiceTtsService.phoneSpeakerFlag) }
    var showNotification by remember { mutableStateOf(EasyVoiceTtsService.showNotificationFlag) }
    // THE DETECTOR CHECKS, opened from a row below (2026-12-25): the two native
    // bindings and the family order cannot be proven by any harness on a build
    // machine, so the app asks them itself and shows the answer.
    var showDetectorChecks by remember { mutableStateOf(false) }
    // THE SAME MAP THE CORE IS HANDED (initIsoMaps pushes IsoCodes.iso2Pairs
    // through setIsoMap), built once and passed in: a check that read a
    // different map could pass while the detector used another.
    val detectorIso3 = remember { IsoCodes.iso2Pairs().toMap() }
    if (showDetectorChecks) {
        DetectorChecksScreen(onDismiss = { showDetectorChecks = false }) { code -> detectorIso3[code] ?: code }
    }
    var announcements by remember { mutableStateOf(EasyVoiceTtsService.announcementsFlag) }
    // THE SWITCH CANNOT READ ON WHILE THE CAPABILITY IS MISSING (J-45, 2026-12-23). On Android 13+ announcements are
    // posted as notifications, so with POST_NOTIFICATIONS refused the switch used to show ON while nothing was ever
    // heard - worse than a switch that does not work, because it says it does. The stored choice is kept (the user may
    // grant it later and then their choice is honoured); what it is DRAWN as is the choice AND the capability, the same
    // question MainActivity asks (NotificationManagerCompat.areNotificationsEnabled). Re-read on every resume, because
    // the permission is granted or refused in a system dialog this screen does not see.
    var notificationsAllowed by remember {
        mutableStateOf(androidx.core.app.NotificationManagerCompat.from(context).areNotificationsEnabled())
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        notificationsAllowed = androidx.core.app.NotificationManagerCompat.from(context).areNotificationsEnabled()
    }
    // WHAT THIS SWITCH SHOWS IS THE SERVICE, NOT THE NOTIFICATION (2026-12-27). Its subject used to include
    // notificationsAllowed, so a person who had turned notifications off for Easy Voice saw it OFF while the
    // foreground service was running and speech was protected - the reverse of P1, and a control that cannot fix
    // what it displays, because turning it cannot change a permission. The permission decides whether a
    // notification is DRAWN; it does not decide whether the service runs (the platform starts it either way, and
    // on Android 13+ a denied permission hides the notification rather than stopping the service). So the drawn
    // value is the stored choice and the refusal, and the description carries the notification's absence.
    // THE FOREGROUND SERVICE CAN BE REFUSED, AND THE SWITCH SAYS SO (2026-12-24).
    // foregroundStarted is only ever set by a start that succeeded, and a refused
    // start used to be a log line: with the logging gone, the switch drew ON from the
    // stored setting while no foreground service existed at all, so the one screen
    // that could have told the owner his defence was not up said it was. The service
    // publishes the refusal as a flow (foregroundRefusedState) and this reads it, so
    // the switch is honest the moment it latches, not at the next resume. Same shape
    // as the announcements switch above: the stored CHOICE is kept, and what is DRAWN
    // is the choice and the capability together.
    val foregroundRefused by EasyVoiceTtsService.foregroundRefusedState.collectAsStateWithLifecycle()
    var disableAdvanced by remember { mutableStateOf(EasyVoiceTtsService.disableAdvancedFlag) }
    var quickCharacter by remember { mutableStateOf(EasyVoiceTtsService.quickCharacterFlag) }
    var punctuationInFlow by remember { mutableStateOf(EasyVoiceTtsService.punctuationInFlowFlag) }
    var smartNumber by remember { mutableStateOf(EasyVoiceTtsService.smartNumberFlag) }
    var groupSize by remember { mutableIntStateOf(EasyVoiceTtsService.smartNumberGroupSize) }
    var loggingEnabled by remember { mutableStateOf(EasyVoiceLogger.isLoggingEnabled()) }
    ResponsiveContent {
        Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
            // THE CONTENT IS THE TRAILING LAMBDA, NOT headlineContent (2026-12-25). This Material3
            // version deprecates the overload that takes headlineContent and supportingContent, and
            // warningsAsErrors turns a deprecation into a compile error - which is what the first build
            // of this screen found, exactly the ordinary kind of failure a screen nobody could compile
            // was expected to have. The label and its description are two Texts in the one content slot,
            // and the row's NAME is the whole sentence set once by clearAndSetSemantics at the tail of the
            // modifier chain (the same order the switches above use), so a swipe reads it once and in full
            // rather than reading two fragments.
            // THE WORDS, IN strings.xml, READ ONCE (2026-12-26). They were English
            // literals in this file: a Text() literal is not translatable, and the name a
            // reader hears has to be one sentence rather than two fragments.
            val detectorTitle = stringResource(R.string.detector_checks)
            val detectorDetail = stringResource(R.string.detector_checks_description)
            val detectorSpoken = stringResource(R.string.detector_checks_spoken)
            ListItem(
                colors = ListItemDefaults.colors(
                    containerColor = Color.Transparent,
                    contentColor = MaterialTheme.colorScheme.primary
                ),
                modifier = Modifier
                    .clickable { showDetectorChecks = true }
                    .clearAndSetSemantics {
                        // THE SPOKEN FORM IS ITS OWN STRING (2026-12-26): a screen reader
                        // reads the two lines as one sentence, and a Text() literal cannot
                        // be translated. See strings.xml, detector_checks_spoken.
                        contentDescription = detectorSpoken
                    }
            ) {
                Column {
                    Text(detectorTitle, style = MaterialTheme.typography.bodyMedium)
                    Text(
                        detectorDetail,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            // EVERY SECTION HEADER ON THIS SCREEN IS GONE (owner, 2026-09-17:
            // "In the Advanced screen, remove all section headers"). There were
            // eight -- About, Text-to-Speech Settings, Advanced Synthesis
            // Options, Keep-alive Mode, Persistence Options, Language Detection
            // Options, Import/Export Configuration, Logging.
            //
            // WHAT IT COSTS, stated rather than buried: this was the app's only
            // screen with eight heading stops, and heading navigation is how a
            // TalkBack user jumps a long list instead of swiping through every
            // control. That is a real loss and it is the owner's call; ATF has
            // no check for a screen without headings, so the CI gate will not
            // notice it either way. Reverting is putting these eight calls
            // back. The other screens keep theirs -- only this one was asked
            // for.
            //
            // THE TWO BUTTONS THAT USED TO OPEN THIS SCREEN'S ONLY OTHER
            // SCREENS ARE GONE FROM IT (owner, 2026-09-17): "About Easy Voice"
            // and "TTS Settings" are in the app bar's "More options" menu now.
            // Both NAVIGATE rather than change a setting, which is what an
            // overflow menu is for and what everything left in this column is
            // not. Their two descriptions went with them, by the owner's own
            // instruction, and the headers above them were already gone.
            //
            // THE FIRST PARAGRAPH INTRODUCES RATHER THAN DESCRIBES, and it is
            // why it is a bare SettingDescription instead of going through
            // SettingOption. It belongs to the TWO switches below it, not to
            // one of them -- and with "Advanced Synthesis Options" gone it is
            // the only thing that says why they exist. Nothing sits above it
            // now, so nothing can be mistaken for what it describes.
            SettingDescription(stringResource(R.string.audio_stream_note))
            SettingOption(
                stringResource(R.string.strip_audio_attributes),
                stringResource(R.string.strip_audio_attributes_description),
                stripAudioAttr
            ) { picked -> stripAudioAttr = picked; EasyVoiceTtsService.stripAudioAttrFlag = picked }
            SettingOption(
                stringResource(R.string.force_accessibility_stream),
                stringResource(R.string.force_accessibility_stream_description),
                forceAccessibility
            ) { picked -> forceAccessibility = picked; EasyVoiceTtsService.forceAccessibilityFlag = picked }
            SettingOption(
                stringResource(R.string.keep_alive),
                stringResource(R.string.keep_alive_description),
                keepAlive
            ) { picked -> keepAlive = picked; EasyVoiceTtsService.keepAliveFlag = picked }
            // Its own feature (PhoneSpeakerRoute), and only where Android can do
            // it: from Android 13 the accessibility audio follows the device asked
            // for communication; below that nothing can move it.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                SettingOption(
                    stringResource(R.string.phone_speaker),
                    stringResource(R.string.phone_speaker_description),
                    phoneSpeaker
                ) { picked -> phoneSpeaker = picked; EasyVoiceTtsService.phoneSpeakerFlag = picked; PhoneSpeakerRoute.sync(context) }
            }
            SettingOption(
                stringResource(R.string.disable_advanced_detection),
                stringResource(R.string.disable_advanced_detection_description),
                disableAdvanced
            ) { picked -> disableAdvanced = picked; EasyVoiceTtsService.disableAdvancedFlag = picked }
            SettingOption(
                stringResource(R.string.quick_character_read),
                stringResource(R.string.quick_character_read_description),
                quickCharacter
            ) { picked -> quickCharacter = picked; EasyVoiceTtsService.quickCharacterFlag = picked }
            SettingOption(
                stringResource(R.string.punctuation_in_flow),
                stringResource(R.string.punctuation_in_flow_description),
                punctuationInFlow,
                enabled = !punctuationModeIsSpecific
            ) { picked -> punctuationInFlow = picked; EasyVoiceTtsService.punctuationInFlowFlag = picked }
            // NOT a SettingOption: the Group size dropdown belongs to this
            // switch, so the switch, its description and the dropdown are one
            // group and the gap goes after the LAST of them.
            SettingSwitch(
                stringResource(R.string.smart_number_reading),
                smartNumber
            ) { picked ->
                smartNumber = picked; EasyVoiceTtsService.smartNumberFlag = picked
            }
            // ONE DESCRIPTION FOR BOTH CONTROLS (owner, 2026-09-17: "provide a
            // unified description for 'Smart Number Reading'"). There were two
            // paragraphs, one under the switch and one under the dropdown --
            // and with the dropdown now drawn only while the switch is ON, the
            // second would appear and disappear with it, so what the sizes mean
            // would only ever be readable AFTER you had already turned the
            // feature on. Said once, here, it is there either way.
            SettingDescription(stringResource(R.string.smart_number_reading_description))
            // c3.k:1101-1105 -- three entries, selection is f0 - 1.
            //
            // DRAWN ONLY WHILE THE SWITCH IS ON (owner, 2026-09-17:
            // "conditionally display the 'Group Size' combo box only when
            // toggled ON"). It used to be drawn always and merely greyed out,
            // which is AutoTTS's own shape -- c3.k sets D0.setEnabled(e0) at
            // build time and again from the switch's own listener -- so this is
            // a UI departure under the carve-out, not a parity break. The int it
            // writes and when it is persisted are untouched.
            //
            // WHAT IT COSTS A SCREEN READER, stated rather than skipped: a
            // control that is not drawn cannot be reached to be told it is
            // unavailable, where `disabled` at least announced itself as a
            // disabled control. That is the trade the owner asked for, and the
            // switch that brings it back is the row immediately above it.
            // `smartNumber` is ordinary state, so flipping it recomposes and
            // the row simply appears -- nothing is announced by hand, and
            // nothing may be: INVARIANTS #5 bans the deprecated announcement
            // API outright, and the check enforcing it greps for the name, so
            // it cannot even be written in a comment.
            if (smartNumber) {
                // A SEGMENTED BUTTON, NOT A MENU (2026-12-27). Three fixed choices, all visible, so the value can be read
                // without opening anything and changed in one tap; the dropdown of three was the only control on this
                // screen that hid its own options behind a menu. SegmentedButton is material3 1.5.0's STABLE api - checked
                // in its own classes.jar, zero @ExperimentalMaterial3Api in SegmentedButtonKt - which is the trap
                // VoiceScreen.kt's comment warns about: check the pinned version, never androidx-main.
                // THE GROUP IS NAMED ONCE, by the heading above it, and each button is named by its own number; the row is
                // a selectableGroup, so a reader also says "1 of 3". Naming every button "Group size 1" would put the
                // group's name on all three, which is the duplicate-speakable-text warning the dropdown answers the same
                // way in VoiceScreen.kt.
                Text(
                    text = stringResource(R.string.group_size),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                )
                SingleChoiceSegmentedButtonRow(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
                ) {
                    for (option in 1..3) {
                        SegmentedButton(
                            selected = (if (groupSize in 1..3) groupSize else 1) == option,
                            onClick = {
                                // AutoTtsService.f0 = getSelectedItemPosition() + 1
                                groupSize = option
                                EasyVoiceTtsService.smartNumberGroupSize = option
                            },
                            shape = SegmentedButtonDefaults.itemShape(index = option - 1, count = 3),
                            // A NAME, BECAUSE THE LABEL IS DRAWN AND NOT A NODE (2026-12-27). The ATF check named these
                            // three controls 'null' - no contentDescription at all - each carrying a Text child.
                            // SilentText below takes the label out of the semantics tree, and this line puts the name on
                            // the button: the number, because the number is what the button chooses.
                            modifier = Modifier.semantics { contentDescription = option.toString() },
                            // NO ICON SLOT, DELIBERATELY. The default is SegmentedButtonDefaults.Icon(selected), which
                            // draws the tick inside an AnimatedVisibility - and in the SELECTED button that container is
                            // a second semantics node with no name at all, which is the "2 semantics children" the check
                            // reported on exactly one of the three. The chosen state is already carried by the button's
                            // own `selected` semantics and by the container colour, so the tick is a redundant cue and it
                            // is the thing making the control two nodes. Not silenced: not drawn.
                            icon = {}
                        ) { SilentText(option.toString()) }
                    }
                }
            }
            OptionGap()
            // ANNOUNCEMENTS FROM THE DEVELOPER (owner, 2026-12-16; Announcements.kt).
            // Drawn only when the app was built with the owner's Firebase file: without
            // it there is nothing for the switch to do.
            if (Announcements.configured(context)) {
                SettingOption(
                    stringResource(R.string.announcements),
                    stringResource(R.string.announcements_description),
                    announcements && notificationsAllowed
                ) { picked ->
                    announcements = picked
                    LangStore.setAnnouncements(context, picked)
                    Announcements.refresh(context, "the switch")
                    if (picked) requestNotificationPermission()
                }
            }
            // THE LAST THREE ARE IN THE OWNER'S ORDER (2026-09-23: "persistent
            // notification aur battery optimization wala ... last mein ...
            // sabse last mein log wala, log ke upar battery wala, uske upar
            // persistent notification").
            SettingOption(
                stringResource(R.string.persistent_notification),
                stringResource(R.string.persistent_notification_description),
                showNotification && !foregroundRefused
            ) { picked ->
                showNotification = picked
                EasyVoiceTtsService.showNotificationFlag = picked
                // THE USER HAS NOW CHOSEN (2026-12-25, bug 3): this marker is what stops the migration in
                // LangStore.loadFlags from ever overriding a decision made here. Written on every move of the
                // switch, on or off, because either one is a decision.
                LangStore.markNotificationChosen(context)
                // Now, while this screen shows, not at the next utterance.
                EasyVoiceTtsService.applyForegroundSetting(context)
                if (picked) requestNotificationPermission()
            }
            ActionButton(stringResource(R.string.disable_battery_optimization), R.drawable.ic_battery_alert) {
                // ContextCompat.getSystemService, not getSystemService(String)
                // plus an unchecked cast: the library overload is typed, so a
                // device that answers null for POWER_SERVICE is a null here
                // rather than a ClassCastException on the next line.
                val powerManager = ContextCompat.getSystemService(context, PowerManager::class.java)
                if (powerManager == null || !powerManager.isIgnoringBatteryOptimizations(context.packageName)) {
                    try {
                        context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                        InAppMessage.show(resources.getString(R.string.toast_set_unrestricted), long = true)
                    } catch (_: Exception) {
                        InAppMessage.show(resources.getString(R.string.toast_battery_settings_failed), long = true)
                    }
                } else {
                    // Without this the button was completely silent whenever the
                    // exemption was already granted -- nothing opened, nothing was
                    // said -- which is indistinguishable from a broken button.
                    InAppMessage.show(resources.getString(R.string.toast_battery_already_off), long = true)
                }
            }
            SettingDescription(stringResource(R.string.disable_battery_optimization_description))
            OptionGap()
            // Import and Export are gone (owner, 2026-09-17), and on 2026-09-24
            // the unreachable code behind them went too.
            SettingOption(
                stringResource(R.string.enable_logging),
                stringResource(R.string.enable_logging_description),
                loggingEnabled
            ) { picked ->
                loggingEnabled = picked
                LangStore.persistLogging(context, picked)
                EasyVoiceLogger.setLoggingEnabled(picked)
                // The log starts with the build and every engine's state, so a
                // log switched on after a problem began still says what it was.
                if (picked) EasyVoiceTtsService.logStateNow()
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                EvButton(
                    stringResource(R.string.share_logs),
                    Modifier.weight(1f),
                    R.drawable.ic_share,
                    onClick = { logScope.launch {
                        // Joining up to four 2 MB files is disk work: off the main
                        // thread (EasyVoiceLogger.shareFileOrNull).
                        val logFile = withContext(Dispatchers.IO) { EasyVoiceLogger.shareFileOrNull() }
                        if (logFile == null) {
                            InAppMessage.show(resources.getString(R.string.toast_no_log))
                        } else {
                            val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", logFile)
                            // ShareCompat.IntentBuilder sets the ClipData and the URI grant, and startChooser() is the
                            // library's own way to launch it: it builds the chooser and starts it, no flags of ours.
                            // THE LONGER FORM IS GONE WITH THE FLAG THAT JUSTIFIED IT (2026-12-27). This used
                            // createChooserIntent() and started it by hand for one reason, stated here: so that a
                            // FLAG_ACTIVITY_NEW_TASK could be attached. The flag bought nothing from an Activity - it
                            // is for starting an activity from outside a task - and on a chooser it only risked the
                            // share landing in a different task from the screen that asked for it. With the flag gone
                            // its reason is gone too, and what is left is the call the library exists to provide.
                            ShareCompat.IntentBuilder(context)
                                .setType("text/plain")
                                .setStream(uri)
                                .setSubject("Easy Voice Log")
                                .setChooserTitle("Share Easy Voice Log")
                                .startChooser()
                        }
                    } }
                )
            }
            // COPY IS SHARE'S TWIN FOR A MESSAGE, NOT A FILE (owner, 2026-12-25: "share it, or copy
            // it, or clear it"). It puts the same words on the clipboard so he can paste them into a
            // chat; the last 512 KB of them, with a first line that says so (EasyVoiceLogger.textForCopy).
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                EvButton(
                    stringResource(R.string.copy_logs),
                    Modifier.weight(1f),
                    onClick = { logScope.launch {
                        // Reading and joining up to four 2 MB files is disk work: off the main
                        // thread, exactly as Share does it.
                        val text = withContext(Dispatchers.IO) { EasyVoiceLogger.textForCopy() }
                        if (text == null) {
                            InAppMessage.show(resources.getString(R.string.toast_no_log))
                        } else {
                            // THE TYPED OVERLOAD, WHICH THIS FILE ALREADY ARGUES FOR (2026-12-27). Eighty lines above, the
                            // battery button explains why it takes ContextCompat.getSystemService(context,
                            // PowerManager::class.java) over getSystemService(String) plus an unchecked cast - "the
                            // library overload is typed, so a device that answers null is a null here rather than a
                            // ClassCastException on the next line" - and then this line did the untyped call anyway. The
                            // standard was stated and not followed, which is worse than never stating it. Same null
                            // handling, same behaviour, one line.
                            val clipboard = ContextCompat.getSystemService(context, android.content.ClipboardManager::class.java)
                            if (clipboard == null) {
                                InAppMessage.show(resources.getString(R.string.toast_logs_copy_failed))
                            } else {
                                clipboard.setPrimaryClip(android.content.ClipData.newPlainText(resources.getString(R.string.copy_logs), text))
                                // ON 13 AND LATER THE SYSTEM ALREADY SAYS IT, TO A SCREEN READER TOO (2026-12-27). SystemUI's
                                // ClipboardOverlayController.setClipData finishes by announcing the clip to accessibility
                                // services - the platform's announcement call, with a message chosen from the clip's own
                                // type - and that call sits AFTER the minimized/expanded branch, so it runs whichever way
                                // the overlay presents itself. It is not a visual-only confirmation, which is the thing that
                                // would have made this a bad change. (The call is named nowhere here on purpose:
                                // INVARIANTS #5 keeps the deprecated announcement API out of this app by grepping for its
                                // name, comments included.) Our own message would be
                                // the second time he hears it in one action, which is the duplicate he objected to on the
                                // pane title and the page heading. Below 13 there is no overlay and no announcement, so
                                // there our message is the only confirmation and it stays.
                                // WHAT THIS TRUSTS, stated rather than hidden: AOSP's SystemUI. An OEM that replaced the
                                // clipboard overlay with something silent would leave no confirmation at all on 13+, and
                                // that trade was made deliberately - a duplicate is a nuisance, and silence after an
                                // action is the thing this app may not do. If it is ever reported on a named device, this
                                // is the line to revisit, and the answer is to restore the message for that vendor
                                // rather than to make every phone hear it twice.
                                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                                    InAppMessage.show(resources.getString(R.string.toast_logs_copied))
                                }
                            }
                        }
                    } }
                )
                // A message says it was done (2026-11-21): the button changed
                // nothing on screen, so a screen reader user heard nothing.
                EvButton(stringResource(R.string.clear_logs), Modifier.weight(1f), R.drawable.ic_delete) {
                    EasyVoiceLogger.clear()
                    InAppMessage.show(resources.getString(R.string.toast_logs_cleared))
                }
            }
        }
    }
}
