package com.sachinbaria.easyvoice
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CollectionItemInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.collectionItemInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
// A TAB IN MainActivity's PAGER: the Scaffold and the Add language button live in MainScreen, which owns the only one. CODE_NOTES, CONFIGURATION SCREEN SLICE.
// THE APP VOICE SCREENS USE THIS SAME LIST (owner, 2026-11-10): the App voice configuration tab lists the chosen apps with it, and an app's own screen its languages. CODE_NOTES, CONFIGURATION SCREEN SLICE.
@Composable
fun ConfigurationScreen(labels: List<String>, engines: List<String>, onLanguage: (Int) -> Unit, onDeleteConfiguration: (Int) -> Unit, onDisable: (Int) -> Unit,
                        header: String? = null, intro: String? = null, empty: String? = null,
                        disableLabel: String? = null, notSetUpLabel: String? = null,
                        statuses: List<String>? = null, clickLabel: String? = null,
                        showVoiceData: Boolean = true, listHeader: String? = null,
                        topContent: (@Composable () -> Unit)? = null) {
    val context = LocalContext.current
    val resources = LocalResources.current
    ResponsiveContent {
        // The heading and the instruction sit ABOVE the list, not inside it: a LazyColumn's collectionInfo would count them as members and shift every row. CODE_NOTES, CONFIGURATION SCREEN SLICE.
        Column(modifier = Modifier.fillMaxSize()) {
            // NOT "Languages": that is the heading of the screen Add language opens, and a reader could not tell the two apart by heading. CODE_NOTES, CONFIGURATION SCREEN SLICE.
            SectionHeader(header ?: stringResource(R.string.config_header))
            val introText = intro ?: stringResource(R.string.config_intro)
            if (introText.isNotEmpty()) {
                Text(
                    text = introText,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                )
            }
            if (topContent != null) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = if (evIsCompactHeight()) 140.dp else 280.dp)
                        .verticalScroll(rememberScrollState())
                ) { topContent() }
            }
            if (listHeader != null) SectionHeader(listHeader)
            if (labels.isEmpty()) {
                Text(
                    text = empty ?: stringResource(R.string.config_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                )
            }
            // contentPadding keeps the last row clear of the floating button; the rows are KEYED BY WHAT THEY ARE (rowKeysOf), not by where they sit. CODE_NOTES, CONFIGURATION SCREEN SLICE.
            val rowKeys = remember(labels) { rowKeysOf(labels) }
            // WHERE THE READER WAS, IN THREE PARTS (2026-12-29). Set a voice for the sixtieth of a hundred and thirty
            // seven languages, press Back, come back: the list used to start at the top with nothing focused, because
            // nothing remembered which row had it. The three parts are the ones a device needs, and each fails
            // SILENTLY in its own way, which is why this waits for a device pass rather than a harness:
            //   1. the KEY of the focused row is saved (rememberSaveable, so it survives the screen being disposed
            //      and the activity being rebuilt - the row's position is not identity, which is why rowKeysOf exists);
            //   2. on the way back, the list is SCROLLED to that key's index first, because requesting focus on a row
            //      that is not composed does nothing at all;
            //   3. and only then is focus requested on it. If the key is gone - the language was deleted while the
            //      screen was away - the list goes back to the top and focus lands on its FIRST ROW, so the reader
            //      is on something with a name. It used to land on the list itself, which needed
            //      Modifier.focusable() on the LazyColumn: that made the list an accessibility node with no text
            //      and no name, a stop a screen reader could reach and hear nothing from (ATF's
            //      SpeakableTextPresentCheck caught it on an empty list, 2026-12-29; the same node was in the tree
            //      on a populated one, where ATF declines to focus a container that has important descendants).
            //      DO NOT put the modifier back to match a comment, and do not name the container instead: the
            //      list already has a heading above it, and a name here would be the duplicate-speakable-text
            //      defect INVARIANTS #6 and #18 exist for. An empty list has nothing to focus, and the screen
            //      says so in text above it.
            // THERE IS NO PLATFORM SHORTCUT, and that is written down rather than assumed: Modifier.focusRestorer()
            // restores focus when a composable leaves and re-enters composition, which is navigation INSIDE one
            // composition. This defect is after the screen is rebuilt, where the composition is new and there is
            // nothing to restore from - so the state has to be saved by hand and put back by hand.
            val listState = rememberLazyListState()
            var focusedKey by rememberSaveable { mutableStateOf<String?>(null) }
            val rowFocus = remember { HashMap<String, FocusRequester>() }
            LaunchedEffect(rowKeys) {
                val key = focusedKey ?: return@LaunchedEffect
                val index = rowKeys.indexOf(key)
                if (index < 0) {
                    // Nothing to focus on an empty list: the empty text above is what that screen says.
                    if (rowKeys.isEmpty()) return@LaunchedEffect
                    // scrollToItem first, for the same reason as below: a row that is not composed has no
                    // requester to request focus on.
                    listState.scrollToItem(0)
                    rowFocus[rowKeys[0]]?.requestFocus()
                    return@LaunchedEffect
                }
                listState.scrollToItem(index)
                rowFocus[key]?.requestFocus()
            }
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentPadding = PaddingValues(bottom = 88.dp)
            ) {
                items(count = labels.size, key = { index -> rowKeys[index] }) { index ->
                    // The engine's name in the second line answers both: which languages have a voice chosen, and which engine. CODE_NOTES, CONFIGURATION SCREEN SLICE.
                    val enginePkg = engines.getOrElse(index) { "" }
                    val status = statuses?.getOrNull(index)
                        ?: if (enginePkg.isEmpty()) (notSetUpLabel ?: stringResource(R.string.config_not_set_up))
                           else EngineFinder.engineLabel(context, enginePkg)
                    val setUpLabel = clickLabel ?: stringResource(R.string.config_click_label)
                    val moreActions = stringResource(R.string.config_more_actions, labels[index])
                    val spokenRow = stringResource(R.string.name_and_detail, labels[index], status)
                    // Replaces the long press: a hidden gesture is a poor way to reach anything destructive. CODE_NOTES, CONFIGURATION SCREEN SLICE.
                    var menuOpen by remember { mutableStateOf(false) }
                    // TWO SIBLINGS, NOT A ROW WITH A BUTTON INSIDE IT (owner, 2026-09-30): the row clears its own children, and the IconButton stays its own focus stop. CODE_NOTES, CONFIGURATION SCREEN SLICE.
                    val rowKey = rowKeys[index]
                    // ONE REQUESTER PER ROW KEY, REMEMBERED (lint's RememberInComposition, 2026-12-29): FocusRequester()
                    // is annotated @RememberInComposition, so building it inside getOrPut during composition is an
                    // error even though the map hands the same instance back. remember(rowKey) is what says this
                    // object is created once per key rather than on every recomposition; the map still keeps it alive
                    // for a key the list has already seen.
                    val rowRequester = remember(rowKey) { rowFocus.getOrPut(rowKey) { FocusRequester() } }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        ListItem(
                            supportingContent = { Text(status) },
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            // A LIST ITEM, not a button: role stays null on purpose, and the row declares its own collectionItemInfo. CODE_NOTES, CONFIGURATION SCREEN SLICE.
                            // NEVER put the clearing node on anything that CONTAINS an interactive child - builds 832 and 833 lost the three-dot menu that way. CODE_NOTES, CONFIGURATION SCREEN SLICE.
                            modifier = Modifier
                                // MATERIAL3 1.5.0: the new ListItem merges AFTER the caller's modifier, so the clearing node stays FIRST here. CODE_NOTES, CONFIGURATION SCREEN SLICE.
                                .semantics(mergeDescendants = true) {}
                                .weight(1f)
                                // The requester is BEFORE the clickable, because clickable is what makes this row a
                                // focus stop; onFocusChanged records the key the moment the reader lands on it.
                                .focusRequester(rowRequester)
                                .clickable(onClickLabel = setUpLabel) { onLanguage(index) }
                                .onFocusChanged { if (it.isFocused) focusedKey = rowKey }
                                .clearAndSetSemantics {
                                    contentDescription = spokenRow
                                    collectionItemInfo = CollectionItemInfo(index, 1, 0, 1)
                                }
                        ) { Text(labels[index]) }
                        Box(modifier = Modifier.padding(end = 8.dp)) {
                            IconButton(
                                onClick = { menuOpen = true },
                                modifier = Modifier.semantics {
                                    contentDescription = moreActions
                                }
                            ) {
                                Icon(painterResource(R.drawable.ic_more_vert), contentDescription = null)
                            }
                            // NO listItem ON THESE TWO (owner, 2026-09-09): half a collection declaration gave a reader a position out of nowhere. Do not "complete" it. CODE_NOTES, CONFIGURATION SCREEN SLICE.
                            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                // The click is the item's own; the name is the one thing added (INVARIANTS #7).
                                val deleteName = stringResource(R.string.config_delete)
                                val disableName = disableLabel ?: stringResource(R.string.config_disable)
                                val voiceDataName = stringResource(R.string.config_download_voice_data)
                                DropdownMenuItem(
                                    text = { SilentText(deleteName) },
                                    onClick = { menuOpen = false; onDeleteConfiguration(index) },
                                    modifier = Modifier.semantics { contentDescription = deleteName }
                                )
                                DropdownMenuItem(
                                    text = { SilentText(disableName) },
                                    onClick = { menuOpen = false; onDisable(index) },
                                    modifier = Modifier.semantics { contentDescription = disableName }
                                )
                                // THE ENGINE'S OWN VOICE DATA SCREEN (owner, 2026-10-07): offered only when the engine answers ACTION_INSTALL_TTS_DATA, and asked only when the menu opens. CODE_NOTES, CONFIGURATION SCREEN SLICE.
                                val installData = remember(enginePkg, showVoiceData) { if (showVoiceData) voiceDataIntent(context, enginePkg) else null }
                                if (installData != null) {
                                    DropdownMenuItem(
                                        text = { SilentText(voiceDataName) },
                                        onClick = {
                                            menuOpen = false
                                            // The scan reads the engines again when the app comes back: voice data lives inside the engine, so no package event says it changed. CODE_NOTES, CONFIGURATION SCREEN SLICE.
                                            try { context.startActivity(installData); EngineFinder.rescanWhenBack() } catch (_: Exception) {
                                                InAppMessage.show(resources.getString(R.string.toast_voice_data_failed))
                                            }
                                        },
                                        modifier = Modifier.semantics { contentDescription = voiceDataName }
                                    )
                                }
                        }
                    }
                    }
                }
            }
        }
    }
}

// The engine's ACTION_INSTALL_TTS_DATA activity, or null - exactly what AOSP's TTS settings open for "Install voice data". CODE_NOTES, CONFIGURATION SCREEN SLICE.
private fun voiceDataIntent(context: Context, enginePkg: String): Intent? {
    if (enginePkg.isEmpty()) return null
    val intent = Intent(android.speech.tts.TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA).setPackage(enginePkg)
    return try {
        if (PackageQueries.resolveActivity(context.packageManager, intent) != null) intent else null
    } catch (_: Exception) { null }
}

// A ROW'S KEY, FROM WHAT THE ROW IS (2026-12-26): position is not identity, and a duplicate key is a crash, so a repeated label gets #2, #3. CODE_NOTES, CONFIGURATION SCREEN SLICE.
internal fun rowKeysOf(labels: List<String>): List<String> {
    val seen = HashMap<String, Int>(labels.size)
    return labels.map { label ->
        val n = seen.getOrDefault(label, 0)
        seen[label] = n + 1
        if (n == 0) label else label + "#" + n
    }
}
