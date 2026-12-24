package com.sachinbaria.easyvoice
import com.sachinbaria.easyvoice.trace.Trace
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
// EASY VOICE WAS JUST UPDATED (owner, 2026-11-21). Android sends
// ACTION_MY_PACKAGE_REPLACED to the updated package alone, after the install,
// with a temporary allowlist (AOSP BroadcastHelper); the update itself
// force-stopped this app (PackageFreezer -> killApplication ->
// forceStopPackageLocked), so this is the first thing of ours that runs again.
// What it does is EasyVoiceTtsService.afterAppUpdated's: bring the screen
// reader back to Easy Voice and start the service. The action is checked
// (lint UnsafeProtectedBroadcastReceiver); not exported -- a system broadcast
// reaches a non-exported receiver.
class AppUpdatedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        if (context == null || intent?.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        Trace.note(Trace.APP, "app.replaced") { "pid=" + android.os.Process.myPid() + " action=" + intent.action }
        // NOTHING HERE MAY THROW INTO THE SYSTEM (a receiver that throws is a
        // crash in a process Android has just started), but a failure is not
        // silence either: this is the one component that runs after an update,
        // and a screen reader left on the wrong engine is what it exists to
        // undo. INVARIANTS #56: the log file is set whichever component starts
        // the process, so this line lands.
        try { EasyVoiceTtsService.afterAppUpdated(context) } catch (ex: Throwable) {
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "after the update: " + ex.toString())
        }
    }
}
