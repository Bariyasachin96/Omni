package com.sachinbaria.easyvoice

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import java.util.concurrent.atomic.AtomicLong

// THE APP'S ONE "SOMETHING HAPPENED" CHANNEL (owner, 2026-12-26). It replaces every Toast in the app,
// because a Toast cannot be given more time than LENGTH_LONG and the person's own accessibility timeout
// therefore never reached the message: it could leave the screen before it was read. The surface, the
// announcement and how long a message stays are Material's Snackbar's; what is ours is this one function
// and the newest-replaces-the-last rule. The reasoning, the 31 call sites and the traps: CODE_NOTES,
// "The app's messages".
object InAppMessage {
    class Message internal constructor(
        val text: String,
        val duration: SnackbarDuration,
        val id: Long,
    )

    // Read by the host EasyVoiceTheme draws. Written from any thread: the one caller that is not on the
    // main thread (LangStore.warnWriteRefused) posts to the main looper first.
    var current: Message? by mutableStateOf(null)
        private set

    private val ids = AtomicLong()

    // `long` keeps the caller's own intent, Toast's two lengths: Material's Short is 4 s and its Long
    // 10 s, and either one is then extended to what the person's accessibility timeout asks for.
    fun show(text: String, long: Boolean = false) {
        current = Message(
            text,
            if (long) SnackbarDuration.Long else SnackbarDuration.Short,
            ids.incrementAndGet(),
        )
    }

    // The message left the screen. The id decides, because a newer one has already taken its place.
    internal fun dismissed(message: Message) {
        if (current?.id == message.id) current = null
    }
}

// ONE HOST, DRAWN BY EasyVoiceTheme, so every screen has the surface without a line of its own. The
// snackbar's text is a polite live region with a pane title and its time is Material's, which asks
// Compose's AccessibilityManager for the recommended timeout: nothing of that is written here.
@Composable
fun InAppMessageHost(modifier: Modifier = Modifier) {
    val host = remember { SnackbarHostState() }
    val message = InAppMessage.current
    // Keyed on the message: a newer one cancels this effect, and showSnackbar's contract takes the old
    // snackbar off the screen when its caller is cancelled -- so the newest message is the one read.
    LaunchedEffect(message) {
        if (message == null) return@LaunchedEffect
        try {
            host.showSnackbar(message.text, duration = message.duration)
        } finally {
            InAppMessage.dismissed(message)
        }
    }
    SnackbarHost(host, modifier)
}
