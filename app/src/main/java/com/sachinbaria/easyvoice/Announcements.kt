package com.sachinbaria.easyvoice

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import android.os.Process
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.util.concurrent.Executors

// The developer's message reaching a phone: the sender app, FCM, the topic, the service. CODE_NOTES, ANNOUNCEMENTS SLICE PW.
// Nothing of Firebase runs at the process start, and what starts it instead. CODE_NOTES, ANNOUNCEMENTS SLICE PX.
// An arriving message needs no Firebase start, and nothing about it is logged. CODE_NOTES, ANNOUNCEMENTS SLICE PY.
// The topic follows the installation; a new installation id clears what was applied. CODE_NOTES, ANNOUNCEMENTS SLICE PZ.
// Without google-services.json at build time nothing of this exists. CODE_NOTES, ANNOUNCEMENTS SLICE QA.
object Announcements {
    const val TOPIC = "announcements"
    // HOW A MESSAGE REACHES A PERSON, CHOSEN BY THE SENDER PER MESSAGE (owner, 2026-12-31): a notification in the
    // shade, or the dialog the next time the app is open. THE DEFAULT IS THE NOTIFICATION, so a message with no mode
    // - every message his sender has sent so far - behaves exactly as it always has.
    const val MODE = "mode"
    const val MODE_NOTIFICATION = "notification"
    const val MODE_DIALOG = "dialog"
    const val CHANNEL = "announcements"
    // Our notifications carry this tag, so an announcement's id can never replace
    // the persistent notification (notifications are keyed by tag and id).
    private const val NOTIFICATION_TAG = "announcement"
    private const val APPLIED_ON = "on"
    private const val APPLIED_OFF = "off"

    // Firebase is configured when the google-services plugin wrote its resources
    // (FirebaseOptions.fromResource reads google_app_id and the rest; null without them).
    @Volatile private var configuredAnswer: Boolean? = null
    @JvmStatic
    fun configured(ctx: Context): Boolean =
        configuredAnswer ?: (FirebaseOptions.fromResource(ctx.applicationContext) != null).also { configuredAnswer = it }

    // One thread at background priority: Firebase's start and the topic calls never
    // compete with the synthesis threads (THREAD_PRIORITY_AUDIO). The thread is made
    // on the first call, never at the process start.
    private val work = CoroutineScope(SupervisorJob() + Executors.newSingleThreadExecutor { task ->
        Thread({ Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND); task.run() }, "EasyVoiceAnnouncements")
    }.asCoroutineDispatcher())
    // The choice being applied right now in this process (the service's start and
    // the main screen's open come close together; one topic call is enough).
    @Volatile private var applying: Boolean? = null

    // The service is ready, the main screen opened, the switch changed, a new
    // installation id: bring the topic in line with the switch.
    @JvmStatic
    fun refresh(ctx: Context, why: String) {
        val app = ctx.applicationContext
        if (!configured(app)) return
        work.launch { applyChoice(app, why) }
    }

    // start: Firebase's start (once per process; it then keeps its registration
    // fresh); topic: join (true) or leave (false). Both are parameters so a test can
    // stand in for Google; the app always passes these defaults.
    internal suspend fun applyChoice(
        app: Context,
        why: String,
        start: (Context) -> Boolean = { FirebaseApp.initializeApp(it) != null },
        topic: suspend (Boolean) -> Unit = { join ->
            // The SDK queues the operation (TopicsStore) and performs the queue in
            // order, retrying while offline; the Task completes when it is done.
            val messaging = FirebaseMessaging.getInstance()
            if (join) messaging.subscribeToTopic(TOPIC).await() else messaging.unsubscribeFromTopic(TOPIC).await()
        },
    ) {
        val want = LangStore.announcementsWanted(app)
        val applied = LangStore.announcementsApplied(app)
        // Switched off and the topic already left: Firebase is not started at all.
        if (!want && applied == APPLIED_OFF) return
        val state = if (want) APPLIED_ON else APPLIED_OFF
        try {
            if (!start(app)) return
            if (applied == state || applying == want) return
            applying = want
            topic(want)
            // Kept only if the switch still says the same: a later change of mind
            // has its own call, which records its own result, whichever ends last.
            if (LangStore.announcementsWanted(app) == want) LangStore.setAnnouncementsApplied(app, state)
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Announcements: " + (if (want) "joined" else "left") + " the topic (" + why + ")" }
        } catch (ex: Exception) {
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Announcements: the topic could not be " + (if (want) "joined" else "left") + " (" + why + "), tried again at the next start: " + ex)
        } finally {
            if (applying == want) applying = null
        }
    }

    // The SDK registered this installation. The first id is only remembered (the
    // topic call made at the same start used it); a different one later is a new
    // installation id, which has no topics -- join again.
    @JvmStatic
    fun registered(ctx: Context, installationId: String) {
        val known = LangStore.announcementsInstallation(ctx)
        if (installationId.isEmpty() || installationId == known) return
        LangStore.setAnnouncementsInstallation(ctx, installationId)
        if (known.isEmpty()) return
        LangStore.setAnnouncementsApplied(ctx, "")
        refresh(ctx, "a new installation id")
    }

    // The channel exists before the first announcement, created at the process start. CODE_NOTES, ANNOUNCEMENTS SLICE QB.
    // HIGH, not DEFAULT: a heads-up announcement, with the device's own sound. CODE_NOTES, ANNOUNCEMENTS SLICE QC.
    @JvmStatic
    fun ensureChannel(ctx: Context) {
        if (!configured(ctx)) return
        NotificationManagerCompat.from(ctx).createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_HIGH)
                .setName(ctx.getString(R.string.announcements_channel))
                .setDescription(ctx.getString(R.string.announcements_channel_description))
                .setSound(
                    RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),
                    AudioAttributes.Builder()
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                        .build())
                .build())
    }
    // An announcement arrived (AnnouncementService, on Firebase's own background
    // thread). The message carries "title" and "body", and may carry an https
    // "link" that a tap opens; without one a tap opens Easy Voice.
    @JvmStatic
    fun show(ctx: Context, data: Map<String, String>, messageId: String?) {
        if (!LangStore.announcementsWanted(ctx)) {
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Announcement not shown: announcements are switched off" }
            return
        }
        val title = data["title"]?.trim().orEmpty()
        val body = data["body"]?.trim().orEmpty()
        if (title.isEmpty() && body.isEmpty()) {
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Announcement not shown: it has no title and no text")
            return
        }
        // HOW IT WAS SENT, and a message with no mode is a notification: that is what his sender sent until now.
        val mode = data[MODE]?.trim()?.lowercase() ?: MODE_NOTIFICATION
        // THE MESSAGE IS KEPT BEFORE THE NOTIFICATION IS TRIED (2026-12-31): the dialog is the other way it reaches a
        // person, and it needs no permission at all. So an announcement that cannot be posted as a notification - because
        // the permission was refused, or the channel is blocked - is still there to be read, instead of being lost.
        // A NOTIFICATION ARRIVING IS AN ANNOUNCEMENT THAT HAS ARRIVED, so it is recorded read: the dialog must not repeat
        // what the shade already said. A DIALOG ONE is recorded unread, because the dialog is where it is seen.
        // THE LINK IS PART OF THE MESSAGE, AND ONLY https IS A LINK THIS APP OPENS (owner, 2026-12-31, through main): it
        // is kept with the record so the dialog's OK can open it, and the notification's tap opens the same value.
        val link = data["link"]?.trim()?.takeIf { it.startsWith("https://") }
        val recorded = AnnouncementInbox.record(ctx, title, body, messageId,
            acknowledged = mode != MODE_DIALOG,
            link = link.orEmpty())
        // A DIALOG ANNOUNCEMENT POSTS NO NOTIFICATION AT ALL: he picks the way it reaches people, per message.
        if (mode == MODE_DIALOG) {
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Announcement kept for the dialog: " + title }
            return
        }
        // From Android 13 a notification needs POST_NOTIFICATIONS (asked once when
        // the main screen first opens, and by the switch); below 13 there is no
        // permission, and a user who blocked notifications gets none either way.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Announcement not shown: notifications are not allowed for Easy Voice")
            // NOT POSTED, SO NOT ARRIVED: it goes back to unanswered and the dialog is where it will be seen.
            AnnouncementInbox.unacknowledge(ctx, recorded)
            return
        }
        val manager = NotificationManagerCompat.from(ctx)
        // show() re-uses the channel definition rather than making a second one. CODE_NOTES, ANNOUNCEMENTS SLICE QD.
        ensureChannel(ctx)
        // A tap keeps the task: CLEAR_TOP with SINGLE_TOP, and why CLEAR_TOP alone lost the screen. CODE_NOTES, ANNOUNCEMENTS SLICE QE.
        val open = if (link != null) Intent(Intent.ACTION_VIEW, link.toUri())
            else Intent(ctx, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val id = (messageId ?: (title + "\n" + body)).hashCode()
        val tap = PendingIntent.getActivity(ctx, id, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val shownTitle = title.ifEmpty { ctx.getString(R.string.app_name) }
        val notification = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_announcement)
            .setContentTitle(shownTitle)
            .apply { if (body.isNotEmpty()) setContentText(body).setStyle(NotificationCompat.BigTextStyle().bigText(body)) }
            .setContentIntent(tap)
            .setAutoCancel(true)
            // THE CHANNEL DECIDES THE LEVEL AND THE SOUND (2026-12-30). It is built above with IMPORTANCE_HIGH and
            // the notification sound. A priority of HIGH and a sound in the builder's defaults sat here for Android 7
            // and older, where a notification's own priority made it a heads-up and its defaults carried the sound;
            // minSdk is 26, so that platform cannot install this app and both were no-ops on every one that can. The
            // other two notifications in the app set neither (EasyVoiceTtsService, VoiceDownloadNotice), and
            // tools/check/invariants.sh #87 now says so for all three. INVARIANTS #5: that check greps for the calls
            // themselves, comments included, which is why this paragraph does not spell them.
            .build()
        manager.notify(NOTIFICATION_TAG, id, notification)
        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Announcement shown: " + shownTitle }
    }
}
