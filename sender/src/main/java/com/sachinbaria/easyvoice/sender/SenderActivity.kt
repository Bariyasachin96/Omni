package com.sachinbaria.easyvoice.sender

import android.content.Context
import android.content.res.AssetFileDescriptor
import android.net.Uri
import android.os.Bundle
import android.util.AtomicFile
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

// The one screen: the key, the announcement, Send. Built for TalkBack first --
// headings to jump between the parts, every field named by its label, Send asks
// once more before it goes, and what happened is said by a polite live region.
class SenderActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
                Surface(Modifier.fillMaxSize()) { SenderScreen() }
            }
        }
    }
}

// The imported service account key, kept in this app's private files only
// (android.util.AtomicFile: a failed write never leaves half a key).
object KeyFile {
    private const val NAME = "service-account.json"
    // One number for the cap, shared with the reader that enforces it (KeyBytes).
    private const val MAX_BYTES = KeyBytes.MAX

    private fun file(ctx: Context) = AtomicFile(File(ctx.filesDir, NAME))

    // WHAT THE SCREEN MUST BE ABLE TO TELL APART (2026-12-23). "No key" and "a key
    // that is there and cannot be used" used to be the same null: a corrupt or
    // half-imported file showed the fresh-phone sentence, said nothing about why
    // sending was impossible, and read as if the key had never been imported.
    sealed class Loaded {
        class Key(val account: ServiceAccount) : Loaded()
        object Absent : Loaded()
        class Unreadable(val why: String) : Loaded()
    }

    fun load(ctx: Context): Loaded {
        val text = try {
            val f = file(ctx)
            if (f.baseFile.exists()) f.readFully().decodeToString()
            // A key the BUILD could have put inside the APK
            // (assets/service-account.json), for a phone with nothing to import.
            // NO BUILD IN THIS TREE WRITES IT (checked 2026-12-23: no step in
            // .github/workflows/build.yml, no Gradle task, and sender/src/main/
            // assets does not exist), so today this branch always answers absent
            // and the phone imports its own key. It stays because the reader is
            // right either way, and a key imported on the phone above wins over
            // it: that is how a key would be replaced without a rebuild.
            else bundled(ctx) ?: return Loaded.Absent
        } catch (ex: Exception) {
            return Loaded.Unreadable(ex.message ?: ex.toString())
        }
        // The parse is the second failure, and it is the one a hand-edited or
        // truncated file hits: ServiceAccount.parse builds the private key, so a
        // key that is present but unusable is caught here.
        return try {
            Loaded.Key(ServiceAccount.parse(text))
        } catch (ex: Exception) {
            Loaded.Unreadable(ex.message ?: ex.toString())
        }
    }

    private fun bundled(ctx: Context): String? = try {
        ctx.assets.open(NAME).use { it.readBytes().decodeToString() }
    } catch (_: Exception) {
        null
    }

    // Read, checked to be a usable key (ServiceAccount.parse builds the private
    // key), then kept.
    fun import(ctx: Context, uri: Uri): ServiceAccount {
        // THE DECLARED SIZE WHEN THERE IS ONE, AND A READ THAT CANNOT PASS THE CAP EITHER WAY
        // (2026-12-24). openAssetFileDescriptor answers the length of a file the provider really
        // has, which lets an oversized pick be refused without opening it; UNKNOWN_LENGTH (-1)
        // and a wrong answer are both possible, so the read below counts for itself
        // (KeyBytes.readAtMost). At most MAX_BYTES plus one 8 KiB buffer of a stream that lies
        // about its length is ever held, and nothing here trusts the provider's number for that.
        val declared = try {
            ctx.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length }
                ?: AssetFileDescriptor.UNKNOWN_LENGTH
        } catch (ex: Exception) {
            AssetFileDescriptor.UNKNOWN_LENGTH
        }
        require(declared <= MAX_BYTES) { "it is too large for a key" }
        val bytes = ctx.contentResolver.openInputStream(uri)?.use { KeyBytes.readAtMost(it) }
            ?: throw IllegalArgumentException("it could not be read")
        val account = ServiceAccount.parse(bytes.decodeToString())
        val f = file(ctx)
        val out = f.startWrite()
        try {
            out.write(bytes)
            f.finishWrite(out)
        } catch (ex: Exception) {
            f.failWrite(out)
            throw ex
        }
        return account
    }

    fun remove(ctx: Context) = file(ctx).delete()
}

@Composable
fun SenderScreen() {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    // The loaded state, not just the account: an unreadable key has to be
    // shown as that, not as an empty phone (KeyFile.Loaded).
    // READ OFF THE COMPOSITION THREAD (2026-12-27). KeyFile.load reads a file, and a remember initializer runs on the
    // thread that composes, so this screen's first frame waited for the disk. produceState moves the read to
    // Dispatchers.IO. `loaded` is null until it answers, and the "no key" line below is drawn only once there is an
    // answer: a frame that says "no key" and then shows one is worse for a screen reader than a frame that says nothing.
    var replaced by remember { mutableStateOf<KeyFile.Loaded?>(null) }
    val read by produceState<KeyFile.Loaded?>(initialValue = null) {
        value = withContext(Dispatchers.IO) { KeyFile.load(context) }
    }
    val loaded: KeyFile.Loaded? = replaced ?: read
    val account = (loaded as? KeyFile.Loaded.Key)?.account
    var title by rememberSaveable { mutableStateOf("") }
    var body by rememberSaveable { mutableStateOf("") }
    var link by rememberSaveable { mutableStateOf("") }
    // NOTIFICATION IS THE DEFAULT, so the message he sends without touching this is the one his users have always got.
    var mode by rememberSaveable { mutableStateOf(FcmSender.MODE_NOTIFICATION) }
    var status by rememberSaveable { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    var confirming by remember { mutableStateOf(false) }
    val linkOk = link.isBlank() || link.trim().startsWith("https://")
    val ready = account != null && (title.isNotBlank() || body.isNotBlank()) && linkOk && !sending

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            status = try {
                val imported = withContext(Dispatchers.IO) { KeyFile.import(context, uri) }
                replaced = KeyFile.Loaded.Key(imported)
                resources.getString(R.string.key_imported, imported.projectId)
            } catch (ex: Exception) {
                resources.getString(R.string.key_import_failed, ex.message ?: ex.toString())
            }
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(stringResource(R.string.heading), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })

        Text(stringResource(R.string.key_heading), style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
        val current = account
        val unreadable = loaded as? KeyFile.Loaded.Unreadable
        if (loaded != null) {
            Text(
                when {
                    current != null -> stringResource(R.string.key_ready, current.projectId, current.clientEmail)
                    unreadable != null -> stringResource(R.string.key_unreadable, unreadable.why)
                    else -> stringResource(R.string.key_none)
                }
            )
        }
        if (current == null) {
            Button(onClick = { pick.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }) {
                Text(stringResource(R.string.key_import))
            }
        } else {
            OutlinedButton(onClick = {
                KeyFile.remove(context)
                replaced = KeyFile.Loaded.Absent
                status = resources.getString(R.string.key_removed)
            }) { Text(stringResource(R.string.key_remove)) }
        }

        Text(stringResource(R.string.message_heading), style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
        OutlinedTextField(title, { title = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.field_title)) }, singleLine = true)
        OutlinedTextField(body, { body = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.field_message)) }, minLines = 4)
        OutlinedTextField(
            link, { link = it }, Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.field_link)) },
            supportingText = { Text(stringResource(if (linkOk) R.string.link_hint else R.string.link_invalid)) },
            isError = !linkOk,
            singleLine = true
        )
        // HOW IT REACHES PEOPLE (owner, 2026-12-31): a notification in the shade, or the dialog the next time Easy Voice
        // is open. The role, the state and the click come from `selectable`, and the label is the row's own text.
        Text(stringResource(R.string.mode_label))
        ModeRow(stringResource(R.string.mode_notification), mode == FcmSender.MODE_NOTIFICATION) {
            mode = FcmSender.MODE_NOTIFICATION
        }
        ModeRow(stringResource(R.string.mode_dialog), mode == FcmSender.MODE_DIALOG) {
            mode = FcmSender.MODE_DIALOG
        }
        Button(onClick = { confirming = true }, enabled = ready) { Text(stringResource(R.string.send)) }
        if (status.isNotEmpty()) {
            Text(status, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
    }

    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text(stringResource(R.string.confirm_title)) },
            text = { Text(stringResource(R.string.confirm_text)) },
            confirmButton = {
                TextButton(onClick = {
                    confirming = false
                    val key = account ?: return@TextButton
                    sending = true
                    status = resources.getString(R.string.sending)
                    scope.launch {
                        status = try {
                            val id = withContext(Dispatchers.IO) { FcmSender.send(key, title.trim(), body.trim(), link.trim(), mode) }
                            title = ""
                            body = ""
                            link = ""
                            resources.getString(R.string.sent, id)
                        } catch (ex: Exception) {
                            resources.getString(R.string.send_failed, ex.message ?: ex.toString())
                        }
                        sending = false
                    }
                }) { Text(stringResource(R.string.confirm_send)) }
            },
            dismissButton = {
                TextButton(onClick = { confirming = false }) { Text(stringResource(R.string.confirm_cancel)) }
            }
        )
    }
}

// One choice of how an announcement reaches people: the radio's role, its checked state and the click are
// `selectable`'s own, so a reader hears one node with a state rather than a picture beside a word.
@Composable
private fun ModeRow(label: String, selected: Boolean, onPick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, role = Role.RadioButton, onClick = onPick)
    ) {
        RadioButton(selected = selected, onClick = null)
        Text(label, modifier = Modifier.padding(start = 8.dp))
    }
}
