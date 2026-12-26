package com.sachinbaria.easyvoice
import android.content.Context
import android.content.Intent
import android.widget.Toast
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
// A tab in MainActivity's pager, not its own screen any more. The Scaffold and
// the "Add language" button it used to carry now live in MainScreen, which owns
// the only Scaffold: Material puts a floating action button in the Scaffold, and
// nesting a second one inside a pager page would fight the first for placement.
//
// THE PER-APP SCREENS USE THIS SAME LIST (owner, 2026-11-10: "jaise abhi karte
// hain vaise hi"): the Per-app voice tab lists the chosen apps with it, and an
// app's own screen its languages. Every parameter after onDisable is theirs, and
// each one's default is exactly what the Configuration tab has always shown.
//   statuses     the second line of each row, instead of the engine's name
//   topContent   controls above the list (the per-app switch), in a capped
//                scrollable block so a large font cannot squeeze the list away
//   listHeader   a heading between them and the list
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
        // The heading and the instruction sit ABOVE the list, not inside it.
        // A LazyColumn publishes collectionInfo covering everything it holds,
        // so as `item {}` entries they counted as members of the language
        // collection and shifted every row's position.
        Column(modifier = Modifier.fillMaxSize()) {
            // NOT "Languages": that is the heading of the screen the Add
            // language button opens, so a screen reader announced the same word
            // on both and there was no way to tell them apart by heading alone.
            // This page is the one described by the line under it -- pick a
            // language, set up its voice.
            SectionHeader(header ?: stringResource(R.string.config_header))
            // An empty intro is left out (the per-app tab says its piece under
            // its switch instead).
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
            // contentPadding keeps the last row clear of the floating button.
            // THE ROWS ARE KEYED BY WHAT THEY ARE, NOT BY WHERE THEY SIT (2026-12-26).
            // items(count) alone makes position the identity: everything remembered
            // inside a row -- the open three-dot menu, a reader's focus, the scroll
            // anchor -- then belongs to the position, and an insertion above it moves
            // that state onto a different language. The menu is the one that bites: its
            // clicks close over the row's index, so a menu left open across an insertion
            // deletes or disables the language that moved into its place.
            val rowKeys = remember(labels) { rowKeysOf(labels) }
            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentPadding = PaddingValues(bottom = 88.dp)
            ) {
                items(count = labels.size, key = { index -> rowKeys[index] }) { index ->
                    // Without this the list gave no way to tell which languages
                    // already have a voice chosen and which are still untouched.
                    // Naming the engine answers both at once: whether it is set
                    // up, and which engine is doing the speaking.
                    val enginePkg = engines.getOrElse(index) { "" }
                    val status = statuses?.getOrNull(index)
                        ?: if (enginePkg.isEmpty()) (notSetUpLabel ?: stringResource(R.string.config_not_set_up))
                           else EngineFinder.engineLabel(context, enginePkg)
                    val setUpLabel = clickLabel ?: stringResource(R.string.config_click_label)
                    val moreActions = stringResource(R.string.config_more_actions, labels[index])
                    val spokenRow = stringResource(R.string.name_and_detail, labels[index], status)
                    // Replaces the long press. A hidden gesture is a poor way to
                    // reach anything destructive; a named button is discoverable
                    // by everyone and gets its own focus stop.
                    var menuOpen by remember { mutableStateOf(false) }
                    // TWO SIBLINGS, NOT A ROW WITH A BUTTON INSIDE IT (owner,
                    // 2026-09-30: every reader, fast swipes read in full). The
                    // language row and its three-dot button used to be parent and
                    // child, so the row had a semantics child and its name reached
                    // a reader only through a fake child node. Side by side, the
                    // row can drop its own children (the two Texts) with a clearing
                    // node at the TAIL of its chain -- `clickable`, head-ward of
                    // it, still writes its own click on top -- and the IconButton
                    // stays its own focus stop beside it, as before.
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        ListItem(
                            supportingContent = { Text(status) },
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            // A LIST ITEM, not a button: `clickable(onClickLabel)`
                            // leaves `role` null on purpose. The LazyColumn
                            // publishes its own CollectionInfo, and Compose sets
                            // `collectionItemInfo` on no lazy item by itself, so
                            // the row's position is declared here.
                            //
                            // NEVER put the clearing node on anything that CONTAINS
                            // an interactive child: clearing drops the whole
                            // subtree, which is how builds 832 and 833 lost the
                            // three-dot menu. That is why the button is a sibling.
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
                                .weight(1f)
                                .clickable(onClickLabel = setUpLabel) { onLanguage(index) }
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
                            // NO `listItem` ON THESE TWO (owner, 2026-09-09).
                            // They used to carry CollectionItemInfo(0/1) with
                            // NOTHING publishing the matching CollectionInfo --
                            // this menu's content is a bare Column, unlike the
                            // language dropdown in VoiceScreen, which declares
                            // both. The delegate writes an item index for a
                            // collection whose size it was never told
                            // (CollectionInfo.android.kt sets item info from the
                            // developer property with no cross-check), so a
                            // reader was given a position out of nowhere on a
                            // two-line action menu. Removing the half-declaration
                            // is the fix; do not "complete" it by adding a
                            // collectionInfo Column here -- the owner asked for
                            // less position noise, not more.
                            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                // The click is the item's own; the name is the one
                                // thing added (INVARIANTS #7).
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
                                // THE ENGINE'S OWN VOICE DATA SCREEN (owner, 2026-10-07:
                                // "download voice data ... jo TTS select kiya hai ...
                                // available hai vahan per"). Offered only when the
                                // engine set up for this language answers
                                // ACTION_INSTALL_TTS_DATA, which <queries> declares.
                                // Asked here, inside the menu's content, so the package
                                // manager is asked only when the menu is opened.
                                val installData = remember(enginePkg, showVoiceData) { if (showVoiceData) voiceDataIntent(context, enginePkg) else null }
                                if (installData != null) {
                                    DropdownMenuItem(
                                        text = { SilentText(voiceDataName) },
                                        onClick = {
                                            menuOpen = false
                                            // The scan reads the engines again when the app
                                            // comes back: voice data lives inside the engine,
                                            // so no package event will say it changed.
                                            try { context.startActivity(installData); EngineFinder.rescanWhenBack() } catch (_: Exception) {
                                                Toast.makeText(context, resources.getString(R.string.toast_voice_data_failed), Toast.LENGTH_SHORT).show()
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

// The engine's ACTION_INSTALL_TTS_DATA activity, or null when it has none (or no
// engine is set up). Exactly what AOSP's TTS settings open for "Install voice data".
private fun voiceDataIntent(context: Context, enginePkg: String): Intent? {
    if (enginePkg.isEmpty()) return null
    val intent = Intent(android.speech.tts.TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA).setPackage(enginePkg)
    return try {
        if (context.packageManager.resolveActivity(intent, 0) != null) intent else null
    } catch (_: Exception) { null }
}

// A ROW'S KEY, FROM WHAT THE ROW IS (2026-12-26). Every list of rows in this app used
// items(count) with no key, which makes the position the identity: the composable at
// position N is position N, so anything remembered inside it -- an open menu, a
// reader's focus, the scroll anchor -- stays at the position when a row is inserted or
// removed above it. For the three-dot menu that is a wrong action, not a cosmetic
// shift: its items close over the row's own index (ConfigurationScreen.kt, onDisable /
// onDeleteConfiguration), so a menu left open while a language is added acts on the
// language that moved into its place.
//
// THE KEY IS THE ROW'S OWN LABEL, WITH A SUFFIX FOR A REPEAT. A language is listed
// once, but an APP's name can repeat -- two packages can carry one label -- and a
// duplicate key is a LazyColumn crash rather than a wrong row, so the second and later
// copies get #2, #3. That keeps the common case stable across an insertion, which is
// what the state needs, without ever throwing.
internal fun rowKeysOf(labels: List<String>): List<String> {
    val seen = HashMap<String, Int>(labels.size)
    return labels.map { label ->
        val n = seen.getOrDefault(label, 0)
        seen[label] = n + 1
        if (n == 0) label else label + "#" + n
    }
}
