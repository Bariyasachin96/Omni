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

// THE SWITCH ROLE, ON/OFF AND THE CLICK ARE `toggleable`'s OWN (owner, 2026-09-29).
// THE DESCRIPTION IS ITS OWN FOCUS STOP (owner, 2026-09-30): do not fold it into the switch's name again.
@Composable
fun SettingSwitch(
    label: String,
    checked: Boolean,
    enabled: Boolean = true,
    onChange: (Boolean) -> Unit
) {
    val haptic = LocalHapticFeedback.current
    // The state is named here because Compose UI 1.11+ announces a toggle with CONTENT_CHANGE_TYPE_CHECKED, which
    // Android 15 and older and Samsung's TalkBack drop, and TalkBack says nothing on the click for a node that has a
    // state description. The words are androidx's own strings. CODE_NOTES, "the state description on every switch".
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
        // `toggleable` is the whole control; the one thing added is the NAME, last in the chain as `clearAndSetSemantics`,
        // which resets only what is tail-ward of it (INVARIANTS #7). The tick is the system's own.
        modifier = Modifier
            // The old ListItem's Surface carried the merge node AHEAD of the caller's modifier, so it stays here, first: the new
            // one puts its own merge AFTER it, where the clearing node below would reset it (material3 1.5.0).
            .semantics(mergeDescendants = true) {}
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = { picked ->
                    // ONE LINE PER PRESS, and this is the only place it can go: at the top of the composable it would fire on every
                    // recomposition (owner, 2026-12-24).
                    haptic.toggled(picked)
                    onChange(picked)
                }
            )
            .clearAndSetSemantics {
                contentDescription = label
                stateDescription = stateWord
            }
    ) {
        // bodyMedium in `primary` (#D0BCFF, 12.32:1), set through ListItemDefaults.colors so the disabled colour stays
        // Material's (owner, 2026-09-17).
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.clearAndSetSemantics { }
        )
    }
}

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

// The gap that ends one option and starts the next, named because it is the ONLY thing separating them now: 12dp
// on top of SettingDescription's own 4 makes the 16 the section headers used to reserve.

@Composable
fun OptionGap() {
    Spacer(modifier = Modifier.height(12.dp))
}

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

// Standard size, not full width (owner, 2026-09-17): Material sizes a Button from its content plus its padding, and
// the 16dp stays to align it with the rows above. Its own name rather than a bare EvButton, so the tab's actions
// share one padding.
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
    // AutoTTS holds this checkbox and re-runs setEnabled(K != 3) when the punctuation mode changes; mirror that, not a
    // decision taken once at composition.
    var punctuationModeIsSpecific by remember { mutableStateOf(EasyVoiceTtsService.punctuationModeInt == 3) }
    LaunchedEffect(refreshKey) {
        punctuationModeIsSpecific = EasyVoiceTtsService.punctuationModeInt == 3
    }
    var stripAudioAttr by remember { mutableStateOf(EasyVoiceTtsService.stripAudioAttrFlag) }
    var forceAccessibility by remember { mutableStateOf(EasyVoiceTtsService.forceAccessibilityFlag) }
    var keepAlive by remember { mutableStateOf(EasyVoiceTtsService.keepAliveFlag) }
    var phoneSpeaker by remember { mutableStateOf(EasyVoiceTtsService.phoneSpeakerFlag) }
    var showNotification by remember { mutableStateOf(EasyVoiceTtsService.showNotificationFlag) }
    // The detector checks: the two native bindings and the family order cannot be proven on a build machine, so the
    // app asks them itself.
    var showDetectorChecks by remember { mutableStateOf(false) }
    // THE SAME MAP THE CORE IS HANDED (initIsoMaps): a check that read a different map could pass while the detector
    // used another.
    val detectorIso3 = remember { IsoCodes.iso2Pairs().toMap() }
    if (showDetectorChecks) {
        DetectorChecksScreen(onDismiss = { showDetectorChecks = false }) { code -> detectorIso3[code] ?: code }
    }
    var announcements by remember { mutableStateOf(EasyVoiceTtsService.announcementsFlag) }
    // THE SWITCH CANNOT READ ON WHILE THE CAPABILITY IS MISSING (J-45, 2026-12-23): the stored choice is kept, and what
    // is DRAWN is the choice AND the capability, re-read on every resume.
    var notificationsAllowed by remember {
        mutableStateOf(androidx.core.app.NotificationManagerCompat.from(context).areNotificationsEnabled())
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        notificationsAllowed = androidx.core.app.NotificationManagerCompat.from(context).areNotificationsEnabled()
    }
    // WHAT THIS SWITCH SHOWS IS THE SERVICE, NOT THE NOTIFICATION (2026-12-27): the permission decides whether a
    // notification is drawn, not whether the service runs. A refused start is published as a flow, so the switch is
    // honest the moment it latches.
    val foregroundRefused by EasyVoiceTtsService.foregroundRefusedState.collectAsStateWithLifecycle()
    var disableAdvanced by remember { mutableStateOf(EasyVoiceTtsService.disableAdvancedFlag) }
    var quickCharacter by remember { mutableStateOf(EasyVoiceTtsService.quickCharacterFlag) }
    var punctuationInFlow by remember { mutableStateOf(EasyVoiceTtsService.punctuationInFlowFlag) }
    var smartNumber by remember { mutableStateOf(EasyVoiceTtsService.smartNumberFlag) }
    var groupSize by remember { mutableIntStateOf(EasyVoiceTtsService.smartNumberGroupSize) }
    var loggingEnabled by remember { mutableStateOf(EasyVoiceLogger.isLoggingEnabled()) }
    ResponsiveContent {
        Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
            // The content is the TRAILING LAMBDA: this material3 deprecates the headlineContent overload and warningsAsErrors
            // turns that into a compile error. The row's name is the whole sentence, set once by clearAndSetSemantics at the
            // tail, and the words are in strings.xml.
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
                        // The spoken form is its own string: a reader hears the two lines as one sentence, and a Text() literal cannot be
                        // translated.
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
            // EVERY SECTION HEADER ON THIS SCREEN IS GONE (owner, 2026-09-17): eight of them, and heading navigation is how a
            // reader jumps a long list, so this is a real loss the owner chose. The first paragraph is a bare
            // SettingDescription because it belongs to the two switches below it, not to one of them.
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
            // Phone speaker route: from Android 13 the accessibility audio follows the device asked for communication; below
            // that nothing can move it.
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
            // Not a SettingOption: the Group size dropdown belongs to this switch, so the gap goes after the last of them.
            SettingSwitch(
                stringResource(R.string.smart_number_reading),
                smartNumber
            ) { picked ->
                smartNumber = picked; EasyVoiceTtsService.smartNumberFlag = picked
            }
            // ONE DESCRIPTION FOR BOTH CONTROLS (owner, 2026-09-17): the dropdown is drawn only while the switch is ON, so a
            // second paragraph under it would only be readable after turning the feature on.
            SettingDescription(stringResource(R.string.smart_number_reading_description))
            // DRAWN ONLY WHILE THE SWITCH IS ON (owner, 2026-09-17): AutoTTS greys it out instead, so this is a UI departure
            // under the carve-out. What it costs a reader: a control that is not drawn cannot be reached to be told it is
            // unavailable. Nothing may announce it by hand - INVARIANTS #5 greps for the API's name, comments included.
            if (smartNumber) {
                // A SEGMENTED BUTTON, NOT A MENU (2026-12-27): three fixed choices, all visible, and SegmentedButton is material3
                // 1.5.0's STABLE api (checked in its classes.jar). The group is named once by the heading; naming each button
                // "Group size 1" would put the group's name on all three.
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
                                // AutoTTS: c3.k f0 = getSelectedItemPosition() + 1.
                                groupSize = option
                                EasyVoiceTtsService.smartNumberGroupSize = option
                            },
                            shape = SegmentedButtonDefaults.itemShape(index = option - 1, count = 3),
                            // A NAME, because the label is drawn and not a node: SilentText takes the label out of the tree, so the number goes
                            // on the button (the ATF check named these three 'null').
                            modifier = Modifier.semantics { contentDescription = option.toString() },
                            // NO ICON SLOT, deliberately: the default tick sits in an AnimatedVisibility that is a second, unnamed node in the
                            // SELECTED button - the "2 semantics children" the check reported - and `selected` already carries the state.
                            icon = {}
                        ) { SilentText(option.toString()) }
                    }
                }
            }
            OptionGap()
            // Drawn only when the app was built with the owner's Firebase file: without it there is nothing for the switch to do.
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
            // The last three are in the owner's order (2026-09-23).
            SettingOption(
                stringResource(R.string.persistent_notification),
                stringResource(R.string.persistent_notification_description),
                showNotification && !foregroundRefused
            ) { picked ->
                showNotification = picked
                EasyVoiceTtsService.showNotificationFlag = picked
                // THE USER HAS NOW CHOSEN (2026-12-25, bug 3): this marker is what stops LangStore.loadFlags' migration from
                // overriding a decision made here, on or off.
                LangStore.markNotificationChosen(context)
                // Now, while this screen shows, not at the next utterance.
                EasyVoiceTtsService.applyForegroundSetting(context)
                if (picked) requestNotificationPermission()
            }
            ActionButton(stringResource(R.string.disable_battery_optimization), R.drawable.ic_battery_alert) {
                // ContextCompat.getSystemService, not getSystemService(String) plus an unchecked cast: a device that answers null is
                // a null here rather than a ClassCastException on the next line.
                val powerManager = ContextCompat.getSystemService(context, PowerManager::class.java)
                if (powerManager == null || !powerManager.isIgnoringBatteryOptimizations(context.packageName)) {
                    try {
                        context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                        InAppMessage.show(resources.getString(R.string.toast_set_unrestricted), long = true)
                    } catch (_: Exception) {
                        InAppMessage.show(resources.getString(R.string.toast_battery_settings_failed), long = true)
                    }
                } else {
                    // Without this the button was completely silent whenever the exemption was already granted, which is
                    // indistinguishable from a broken button.
                    InAppMessage.show(resources.getString(R.string.toast_battery_already_off), long = true)
                }
            }
            SettingDescription(stringResource(R.string.disable_battery_optimization_description))
            OptionGap()
            SettingOption(
                stringResource(R.string.enable_logging),
                stringResource(R.string.enable_logging_description),
                loggingEnabled
            ) { picked ->
                loggingEnabled = picked
                LangStore.persistLogging(context, picked)
                EasyVoiceLogger.setLoggingEnabled(picked)
                // The log starts with the build and every engine's state, so a log switched on after a problem began still says what
                // it was.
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
                        // Joining up to four 2 MB files is disk work: off the main thread.
                        val logFile = withContext(Dispatchers.IO) { EasyVoiceLogger.shareFileOrNull() }
                        if (logFile == null) {
                            InAppMessage.show(resources.getString(R.string.toast_no_log))
                        } else {
                            val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", logFile)
                            // ShareCompat.IntentBuilder sets the ClipData and the URI grant, and startChooser() is the library's own launch. The
                            // hand-built chooser went with the FLAG_ACTIVITY_NEW_TASK it existed for (2026-12-27).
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
            // COPY IS SHARE'S TWIN FOR A MESSAGE, NOT A FILE (owner, 2026-12-25): the same words on the clipboard, the last
            // 512 KB of them, with a first line that says so.
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                EvButton(
                    stringResource(R.string.copy_logs),
                    Modifier.weight(1f),
                    onClick = { logScope.launch {
                        // Reading and joining up to four 2 MB files is disk work: off the main thread, as Share does it.
                        val text = withContext(Dispatchers.IO) { EasyVoiceLogger.textForCopy() }
                        if (text == null) {
                            InAppMessage.show(resources.getString(R.string.toast_no_log))
                        } else {
                            // The typed overload, which this file argues for eighty lines above: the standard was stated and not followed here
                            // (2026-12-27). Same null handling, same behaviour, one line.
                            val clipboard = ContextCompat.getSystemService(context, android.content.ClipboardManager::class.java)
                            if (clipboard == null) {
                                InAppMessage.show(resources.getString(R.string.toast_logs_copy_failed))
                            } else {
                                clipboard.setPrimaryClip(android.content.ClipData.newPlainText(resources.getString(R.string.copy_logs), text))
                                // ON 13 AND LATER SYSTEMUI ALREADY ANNOUNCES THE CLIP TO ACCESSIBILITY SERVICES (2026-12-27), after the
                                // minimized/expanded branch, so our own message would be the second time he hears it. Below 13 there is no
                                // overlay and our message stays. WHAT THIS TRUSTS: AOSP's SystemUI - an OEM that replaced the overlay would
                                // leave no confirmation on 13+, and that trade was made deliberately. If it is reported on a named device, restore
                                // the message for that vendor rather than make every phone hear it twice.
                                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                                    InAppMessage.show(resources.getString(R.string.toast_logs_copied))
                                }
                            }
                        }
                    } }
                )
                // A message says it was done: the button changed nothing on screen (2026-11-21).
                EvButton(stringResource(R.string.clear_logs), Modifier.weight(1f), R.drawable.ic_delete) {
                    EasyVoiceLogger.clear()
                    InAppMessage.show(resources.getString(R.string.toast_logs_cleared))
                }
            }
        }
    }
}
