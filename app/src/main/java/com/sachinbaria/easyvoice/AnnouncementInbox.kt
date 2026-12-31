package com.sachinbaria.easyvoice

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File

// EVERY ANNOUNCEMENT THE DEVELOPER HAS SENT, AND WHAT THIS PERSON DID WITH IT (2026-12-31). Firebase is the transport
// (AnnouncementService -> Announcements.show); this is the record, and two things read it: the dialog, which shows the
// oldest one nobody has answered yet, and Settings' "What's new", which lists them all with their dates so a message
// someone silenced can still be read.
//
// THE ANSWER IS PER MESSAGE (owner, 2026-12-31, through main): "don't show again" is keyed by the message's own id, not
// a switch for announcements in general. A global flag would silence the NEXT announcement too, and that is the one
// thing this must not do.
//
// THREE STATES, and each is a different thing a person did:
//   neither  - it has not been shown, or it was closed with Cancel: the dialog shows it again at the next open
//   acknowledged - OK: it has been read and does not come back
//   dismissed - "Don't show again": whatever button was pressed, it never comes back
// THE MESSAGE'S LINK IS KEPT WITH IT (owner, 2026-12-31, through main): "if a link is there, the OK button should bring
// the link". The dialog is where the person is when they answer, so the link has to survive in the record for as long as
// the message does; the notification's tap opens the same value, read from the message rather than from here.
// A re-delivery of the same id keeps whatever was recorded: a message Firebase sends twice must not resurrect one
// somebody dismissed.
object AnnouncementInbox {
    private const val FILE = "announcements.json"
    // A person's phone keeps what they can still reach: fifty is more than a year of announcements, and the file stays
    // small enough to read on the main thread at the process start.
    private const val KEEP = 50

    @Serializable
    data class Entry(
        val id: String,
        val title: String,
        val body: String,
        val at: Long,
        val link: String = "",
        val acknowledged: Boolean = false,
        val dismissed: Boolean = false,
    )

    // Guarded by this: record() comes on Firebase's own background thread and the screen reads on the main one.
    private val lock = Any()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val listSerializer = ListSerializer(Entry.serializer())
    private val loaded = MutableStateFlow<List<Entry>>(emptyList())
    private var read = false

    val entries: StateFlow<List<Entry>> = loaded.asStateFlow()

    private fun file(ctx: Context) = File(ctx.applicationContext.filesDir, FILE)

    // Read once per process, the first time anything asks. A file that cannot be read is an empty inbox rather than a
    // crash: an announcement is not worth losing the app over, and the next one overwrites it.
    private fun ensure(ctx: Context) {
        if (read) return
        synchronized(lock) {
            if (read) return
            loaded.value = try {
                val text = file(ctx).takeIf { it.isFile }?.readText()
                if (text.isNullOrBlank()) emptyList() else json.decodeFromString<List<Entry>>(text)
            } catch (ex: Exception) {
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Announcements: the record could not be read, starting empty: " + ex)
                emptyList()
            }
            read = true
        }
    }

    private fun save(ctx: Context, list: List<Entry>) {
        loaded.value = list
        try {
            file(ctx).writeText(json.encodeToString(listSerializer, list))
        } catch (ex: Exception) {
            // THE SCREEN IS THE TRUTH, THE FILE IS THE MEMORY OF IT: a write that fails costs the record at the next
            // process start, not the dialog now, so it is logged and nothing else.
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Announcements: the record could not be written: " + ex)
        }
    }

    // An announcement arrived. The id is Firebase's message id when it has one, and the message's own text when it does
    // not, so the same message delivered twice is one entry and a new message is always a new entry.
    // Answers the id it recorded under, so the caller can say what happened to it: a notification that was posted is
    // an announcement that has arrived, and one that could not be posted is not.
    @JvmStatic
    fun record(
        ctx: Context,
        title: String,
        body: String,
        messageId: String?,
        acknowledged: Boolean = false,
        link: String = "",
    ): String {
        ensure(ctx)
        val id = messageId?.takeIf { it.isNotBlank() } ?: (title + "\n" + body).hashCode().toString()
        synchronized(lock) {
            val now = System.currentTimeMillis()
            val existing = loaded.value.firstOrNull { it.id == id }
            val entry = Entry(
                id = id,
                title = title,
                body = body,
                at = existing?.at ?: now,
                link = link,
                // A MESSAGE SOMEONE ALREADY ANSWERED KEEPS ITS ANSWER: a re-delivery must not resurrect a message that
                // was dismissed, and must not un-read one that was read.
                acknowledged = existing?.acknowledged ?: acknowledged,
                dismissed = existing?.dismissed ?: false,
            )
            val next = (listOf(entry) + loaded.value.filterNot { it.id == id }).take(KEEP)
            save(ctx, next)
        }
        return id
    }

    // The one the dialog shows: the oldest nobody has answered yet, so messages arrive in the order they were sent
    // rather than the newest hiding the rest.
    @JvmStatic
    fun pending(ctx: Context): Entry? {
        ensure(ctx)
        return loaded.value.filter { !it.acknowledged && !it.dismissed }.minByOrNull { it.at }
    }

    // OK: read, and not shown again.
    @JvmStatic
    fun acknowledge(ctx: Context, id: String) = update(ctx, id) { it.copy(acknowledged = true) }

    // THE NOTIFICATION COULD NOT BE POSTED AFTER ALL (no permission, a blocked channel): the message has not reached
    // anyone, so it goes back to unanswered and the dialog is where it is seen.
    @JvmStatic
    fun unacknowledge(ctx: Context, id: String) = update(ctx, id) { it.copy(acknowledged = false) }

    // "Don't show again": this message only, never announcements in general.
    @JvmStatic
    fun dismissForever(ctx: Context, id: String) = update(ctx, id) { it.copy(dismissed = true) }

    private fun update(ctx: Context, id: String, change: (Entry) -> Entry) {
        ensure(ctx)
        synchronized(lock) {
            save(ctx, loaded.value.map { if (it.id == id) change(it) else it })
        }
    }
}
