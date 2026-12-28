package com.sachinbaria.easyvoice

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

// ==========================================================================
//  A DOWNLOAD IS ANNOUNCED BY EASY VOICE, NOT BY THE PHONE'S DOWNLOADS (owner,
//  2026-12-24: "download ho raha hai to notification aata hai ... tap karne par
//  download mein le jaata hai").
//
//  Until this file the only progress outside the voices screen was the system
//  downloader's own notification, and that notification is not ours to shape:
//  its tap opens the phone's Downloads screen, and it lists every voice there as
//  if Easy Voice had saved a file into the user's Downloads folder. It never
//  did: VoiceStaging puts the bytes in Android/data/<package>/files/piper-staging
//  (app-specific external storage, no other app can read it, the phone's Files
//  app cannot delete it), and they are copied into files/piper/voices/<key>/
//  only after their size and hash match the published ones. But the notification
//  is what a person sees, and it said otherwise.
//
//  So both of a voice's requests are VISIBILITY_HIDDEN (PiperVoices.request) and
//  this is the one notification: Easy Voice's own, on Easy Voice's own channel,
//  one per voice, whose tap opens Easy Voice. PiperVoices draws it from the same
//  map the voices screen draws from, so the two can never disagree, and cancels
//  it on EVERY way a download ends -- installed, failed, cancelled, or refused
//  before it began -- because a notification that outlives its download is the
//  same defect as a receiver that outlives what it waits for.
//
//  WHAT THIS NEVER DOES: decide anything about a download. Whether one is running
//  is PiperVoices' answer; this only draws it. A phone where notifications are
//  blocked (POST_NOTIFICATIONS denied on Android 13 and newer, or Easy Voice's
//  notifications switched off in the phone's Settings) gets none of this and the
//  download runs, installs and reports on the screen exactly as it does with
//  them: the voices screen's row is then the only place the progress is, which is
//  where it was before this file existed. Nothing anywhere reads "no
//  notification" as "no download".
// ==========================================================================
object VoiceDownloadNotice {
    const val CHANNEL = "voice_downloads"
    // One tag for all of them and the voice's key as the id: two voices download
    // independently, and nothing else in the app (an announcement, the service's
    // persistent notification) can replace one of them, because notifications are
    // keyed by tag AND id.
    private const val TAG = "voice-download"

    // LOW, and that is the whole point of the channel: this is progress, not news.
    // It waits in the shade, it is never a heads-up over what the person is doing,
    // and it makes no sound -- a download that rang at every update would be worse
    // than no notification at all. Because it is its own channel, the user can
    // silence it, or block it, without touching the announcements' channel, and the
    // other way round.
    // Once per process: this is called from every update (once a second while bytes
    // arrive), and the channel does not change between them.
    @Volatile private var channelMade = false

    fun ensureChannel(ctx: Context) {
        if (channelMade) return
        channelMade = true
        NotificationManagerCompat.from(ctx).createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_LOW)
                .setName(ctx.getString(R.string.voice_downloads_channel))
                .setDescription(ctx.getString(R.string.voice_downloads_channel_description))
                .setShowBadge(false)
                .build())
    }

    // `percent` null draws an indeterminate bar: the system downloader reports bytes
    // only when it is asked (PiperVoices asks it once a second), and a number that is
    // not there yet is drawn as unknown rather than as a confident 0%.
    fun show(ctx: Context, key: String, label: String, percent: Int?, text: String) {
        // From Android 13 a notification needs POST_NOTIFICATIONS (asked once when the main
        // screen first opens); below 13 there is no permission, and a user who blocked Easy
        // Voice's notifications gets none either way. Written here rather than in a helper
        // for the same reason Announcements.show writes it here: lint's permission check
        // reads the call it guards, and warningsAsErrors makes an unseen one a red build.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            return
        }
        ensureChannel(ctx)
        val id = key.hashCode()
        // THE TAP OPENS EASY VOICE (the owner's complaint was that it opened Downloads).
        // The same flags as an announcement's tap, for the same reason: CLEAR_TOP alone
        // destroys the stack above MainActivity, and SINGLE_TOP is what makes it reuse
        // the running screen instead.
        val open = Intent(ctx, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
        val tap = PendingIntent.getActivity(ctx, id, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_download)
            .setContentTitle(label)
            .setContentText(text)
            // THE PROGRESS IS THE PLATFORM'S OWN TEMPLATE ON ANDROID 16 AND ABOVE (whole-app platform audit,
            // 2026-12-28). NotificationCompat.ProgressStyle is one call and no new dependency - androidx.core 1.20.0
            // is already in the APK - and below 36 its apply() IS the line that used to be here,
            // builder.setProgress(100, min(progress, 100), indeterminate): read in that library's
            // NotificationCompat.java, where 100 is the default max when no segments are set. So on Android 7 to 15
            // this notification does not change at all; on 16 and above the platform draws progress with its own
            // template (its tint and its tracker) instead of the generic bar. The words, the tap, the tag, the
            // channel and the ongoing flag are untouched, and a null percent is still "unknown", never a 0%.
            .setStyle(NotificationCompat.ProgressStyle()
                .setProgress(percent ?: 0)
                .setProgressIndeterminate(percent == null))
            // ONGOING while it is still going: a swipe would take away the only progress
            // there is outside the screen. Once it is not, nothing keeps it.
            .setOngoing(true)
            // Every update is the same notification: never ring or vibrate for one twice.
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setContentIntent(tap)
            .build()
        try {
            NotificationManagerCompat.from(ctx).notify(TAG, id, notification)
        } catch (_: Exception) {
            // A notification the phone refuses is not a failed download: the bytes keep
            // arriving and the screen keeps reporting them.
        }
    }

    fun cancel(ctx: Context, key: String) {
        try {
            NotificationManagerCompat.from(ctx).cancel(TAG, key.hashCode())
        } catch (_: Exception) {
        }
    }

    // Every one of them, and only ours: a notification outlives the process that posted
    // it, so a process killed mid-download leaves one in the shade that nothing will
    // ever cancel. The next process start cannot know which keys those were, so it
    // clears the tag rather than the ids.
    fun cancelAll(ctx: Context) {
        val manager = NotificationManagerCompat.from(ctx)
        try {
            for (shown in manager.activeNotifications.orEmpty()) {
                if (shown.tag == TAG) manager.cancel(shown.tag, shown.id)
            }
        } catch (_: Exception) {
        }
    }
}
