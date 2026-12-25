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

// ANNOUNCEMENTS FROM THE DEVELOPER (owner, 2026-12-16: "notification user ko bhej
// sakun ... notification ko aani chahie ... notification bhejne ke liye ek alag sa
// app"). The owner writes a message in the sender app (the :sender module); it goes
// to Firebase Cloud Messaging, Android's push service, as a data message to the
// topic "announcements"; every phone with Easy Voice joined that topic once, and
// Google Play services -- which keeps one connection open for every app -- hands
// the message to AnnouncementService, which shows it as a notification on the
// "Announcements" channel. A screen reader reads it as it arrives.
//
// WHAT RUNS, AND WHEN, read in the Firebase SDK's own source (firebase-android-sdk,
// firebase-messaging 26.0.3):
// - NOTHING AT THE PROCESS START. Firebase's FirebaseInitProvider would start
//   FirebaseApp on the main thread at every process start, and FirebaseMessaging is
//   an alwaysEager component (FirebaseMessagingRegistrar), so its executors,
//   lifecycle callbacks and token checks would come with it -- in front of the
//   first word a screen reader asks for after Easy Voice's process was started
//   for it. The manifest removes that provider; Firebase starts here, on its own
//   background-priority thread, when the service is ready (its startup walk has
//   ended), when the main screen opens, and when the switch changes -- and not
//   at all once the user has switched announcements off and the topic was left.
//   Started, the SDK keeps its registration fresh itself (Store.Token: once a week).
// - AN ARRIVING MESSAGE NEEDS NO FIREBASE START: the receiver, the broadcast
//   processor and FirebaseMessagingService's dispatch use no FirebaseApp, and its
//   analytics are guarded and off unless the message asks for them
//   (MessagingAnalytics: "google.c.a.e" = "1", and BigQuery export, default off) --
//   the sender sends neither, so nothing about a message is logged anywhere.
// - THE TOPIC FOLLOWS THE INSTALLATION: TopicSubscriptionClient joins it at
//   fcmregistrations.googleapis.com/.../registrations/{installation id}/
//   topicSubscriptions/announcements, so joining once per installation is enough;
//   what was applied is kept (announcements_applied), and a new installation id
//   clears it (AnnouncementService.onRegistered; Firebase: a new id's "topic
//   subscriptions aren't carried over").
//
// WITHOUT app/google-services.json at build time nothing of this exists in the app's
// behaviour: configured() is false, the switch is not drawn, nothing starts.
object Announcements {
    const val TOPIC = "announcements"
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

    // THE CHANNEL EXISTS BEFORE THE FIRST ANNOUNCEMENT (2026-12-24). It used to be
    // created inside show(), so until the developer's first message arrived the
    // channel was not in system Settings at all: a user who wanted to allow it, or
    // to silence it, had nothing to look at. And a channel first created by an older
    // build keeps that build's importance for good, because Android does not let an
    // app raise a channel's importance after the user has seen it. LangStore.preload
    // calls this on its own background thread as the process starts, so the channel
    // is there the moment the app first runs; show() calls the same function, so
    // there is exactly one definition of the level.
    //
    // HIGH, not DEFAULT (owner, 2026-12-22: the announcement is the kind that comes
    // to the top of the screen). IMPORTANCE_HIGH is what makes a notification a
    // heads-up one: it drops over whatever is on screen and rings, instead of
    // waiting silently in the shade for the next pull-down. The sound is the
    // device's own notification sound, so it is the one the user already knows;
    // nothing here picks a sound of its own.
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
        // From Android 13 a notification needs POST_NOTIFICATIONS (asked once when
        // the main screen first opens, and by the switch); below 13 there is no
        // permission, and a user who blocked notifications gets none either way.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Announcement not shown: notifications are not allowed for Easy Voice")
            return
        }
        val manager = NotificationManagerCompat.from(ctx)
        // THE CHANNEL IS DEFINED ONCE, AND IT IS DEFINED EARLIER (2026-12-24):
        // ensureChannel runs as the process starts, so the channel is in system
        // Settings before the first announcement rather than after it. This call
        // is the same definition, not a second one.
        ensureChannel(ctx)
        val link = data["link"]?.trim()?.takeIf { it.startsWith("https://") }
        // THE TASK SURVIVES THE TAP (2026-12-24). CLEAR_TOP alone does not mean
        // "reuse the running screen": the platform's own note on the flag says
        // that when the designated activity's launch mode is "standard" -- and
        // MainActivity declares no launchMode -- "it too is removed from the stack
        // and a new instance is launched in its place to handle the incoming
        // intent". So tapping an announcement while the user was in Voice setup,
        // Languages or an app's configuration destroyed that stack and restarted
        // Easy Voice at its root, losing the screen and the tab they were on.
        // SINGLE_TOP is what makes CLEAR_TOP read as intended: everything above
        // MainActivity is closed and the running instance is reused.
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
            // The same level for Android 7 and older, where the channel does not
            // exist and the notification's own priority decides the heads-up
            // appearance; the sound comes from the defaults there.
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setDefaults(NotificationCompat.DEFAULT_SOUND)
            .build()
        manager.notify(NOTIFICATION_TAG, id, notification)
        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Announcement shown: " + shownTitle }
    }
}
