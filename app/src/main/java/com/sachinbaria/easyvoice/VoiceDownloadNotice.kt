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

// A download is announced by Easy Voice, not by the phone's Downloads (owner, 2026-12-24). CODE_NOTES, VOICEDOWNLOAD SLICE TK.
// The system downloader's notification was not ours to shape, and it said the bytes were in Downloads. CODE_NOTES, VOICEDOWNLOAD SLICE TL.
//
// Both requests are hidden; this is the one notification, cancelled on every ending. CODE_NOTES, VOICEDOWNLOAD SLICE TM.
// This draws a download, it never decides one, and no notification never means no download. CODE_NOTES, VOICEDOWNLOAD SLICE TN.
object VoiceDownloadNotice {
    const val CHANNEL = "voice_downloads"
    // One tag, the voice's key as the id: two voices download independently and nothing else replaces them. CODE_NOTES, VOICEDOWNLOAD SLICE TG.
    private const val TAG = "voice-download"

    // The channel is LOW because this is progress, not news, and it is made once per process. CODE_NOTES, VOICEDOWNLOAD SLICE TH.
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

    // A percent that is not there is drawn as unknown, never as a confident 0%. CODE_NOTES, VOICEDOWNLOAD SLICE TP.
    fun show(ctx: Context, key: String, label: String, percent: Int?, text: String) {
        // The permission check stays at the call site: lint reads the call it guards (2026-12-13). CODE_NOTES, VOICEDOWNLOAD SLICE TI.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            return
        }
        ensureChannel(ctx)
        val id = key.hashCode()
        // The tap opens Easy Voice, with an announcement's own flags so the running screen is reused. CODE_NOTES, VOICEDOWNLOAD SLICE TJ.
        val open = Intent(ctx, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
        val tap = PendingIntent.getActivity(ctx, id, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_download)
            .setContentTitle(label)
            .setContentText(text)
            // Android 16 and above draw the progress with the platform's own template; below 36 nothing changes (2026-12-28). CODE_NOTES, VOICEDOWNLOAD SLICE TQ.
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

    // cancelAll clears the tag, not the ids, because a killed process leaves notifications behind. CODE_NOTES, VOICEDOWNLOAD SLICE TR.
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
