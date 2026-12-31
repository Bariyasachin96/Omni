package com.sachinbaria.easyvoice

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay

// THE DEVELOPER'S ANNOUNCEMENT, AS A DIALOG (owner, 2026-12-31, through main). The transport is the one the app already
// has - a Firebase message to AnnouncementService - and the record is AnnouncementInbox; this draws it.
//
// WHY IT WAITS (owner, 2026-12-31): a dialog that lands at the instant the app opens talks over the screen reader's own
// announcement of the app name, and the two tangle. It waits a moment, and only a moment: the point is that the reader
// has finished saying where they are, not a delay for its own sake.
//
// NOTHING HERE SETS A TEXT SIZE OR A COLOUR: Material3's AlertDialog takes the theme's surface and onSurface, the text
// follows the system's font scale, and the message scrolls inside a fixed button row - so a long announcement cannot
// push OK off the screen and a reader with large text gets a large dialog.
private const val OPEN_DELAY_MS = 2500L

// The one message being shown. `dontShow` is the checkbox and belongs to this message only: the answer it records is
// keyed by the message's id (AnnouncementInbox.dismissForever), never a switch for announcements in general.
@Composable
fun AnnouncementDialog(
    entry: AnnouncementInbox.Entry,
    onAcknowledge: () -> Unit,
    onCancel: () -> Unit,
    onDismissForever: () -> Unit,
) {
    var dontShow by remember(entry.id) { mutableStateOf(false) }
    // Read HERE, not inside the button: `LocalContext.current` is a composable call and a button's onClick is not a
    // composable scope, so reading it in there does not compile (it did not, on 222710f).
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onCancel,
        title = {
            Text(
                entry.title.ifBlank { stringResource(R.string.app_name) },
                modifier = Modifier.semantics { heading() }
            )
        },
        text = {
            Column {
                if (entry.body.isNotEmpty()) {
                    // The message scrolls; the checkbox below it does not, so it is reachable however long the text is.
                    Text(
                        entry.body,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .verticalScroll(rememberScrollState())
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                        // `toggleable` is the control and its role; the checkbox itself takes no click, so a reader
                        // hears one node with a state rather than two.
                        .toggleable(value = dontShow, onValueChange = { dontShow = it })
                ) {
                    Checkbox(checked = dontShow, onCheckedChange = null)
                    Text(stringResource(R.string.announcement_dont_show_again), modifier = Modifier.padding(start = 8.dp))
                }
            }
        },
        confirmButton = {
            EvButton(label = stringResource(R.string.ok)) {
                // OK MEANS READ IT, AND OPEN WHAT IT CARRIES (owner, 2026-12-31, through main): "if a link is there, the
                // OK button should bring the link". With no link nothing changes, and Cancel never opens it.
                openLink(context, entry.link)
                if (dontShow) onDismissForever() else onAcknowledge()
            }
        },
        dismissButton = {
            // Plain, not the primary: OK is the answer this asks for.
            TextButton(onClick = { if (dontShow) onDismissForever() else onCancel() }) {
                Text(stringResource(R.string.cancel))
            }
        }
    )
}

// Where the dialog is mounted: once, in the main screen, so it is drawn over whatever the person is looking at and
// only while the app is open. A message that arrives while the app is open shows at once; one that arrived while it was
// closed is waiting when the app opens, after the delay above.
@Composable
fun AnnouncementDialogHost() {
    val context = LocalContext.current
    val entries by AnnouncementInbox.entries.collectAsStateWithLifecycle()
    var ready by remember { mutableStateOf(false) }
    // Closed with Cancel in THIS session: it is not an answer, so the message comes back at the next open - but not
    // immediately, or the dialog would close and reopen forever.
    val closedThisSession = remember { mutableStateListOf<String>() }
    // Reading the record is what loads it, so the first open sees what arrived while the app was closed.
    LaunchedEffect(Unit) {
        AnnouncementInbox.pending(context)
        delay(OPEN_DELAY_MS)
        ready = true
    }
    val showing = if (!ready) null else entries
        .filter { !it.acknowledged && !it.dismissed && it.id !in closedThisSession }
        .minByOrNull { it.at }
    if (showing != null) {
        val entry = showing
        AnnouncementDialog(
            entry = entry,
            onAcknowledge = { AnnouncementInbox.acknowledge(context, entry.id) },
            onCancel = { closedThisSession.add(entry.id) },
            onDismissForever = { AnnouncementInbox.dismissForever(context, entry.id) },
        )
    }
}

// A LINK IS OPENED ONLY IF IT IS https, and that is checked here as well as where the message is recorded: an entry
// written by another build, or a scheme that is not the web, opens nothing. No app to take the link is a message and not
// a crash - the same handling About's links get, and the same string.
private fun openLink(context: Context, link: String) {
    if (!link.startsWith("https://")) return
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, link.toUri()))
    } catch (_: ActivityNotFoundException) {
        InAppMessage.show(context.getString(R.string.toast_no_link_app))
    }
}
