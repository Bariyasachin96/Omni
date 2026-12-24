package com.sachinbaria.easyvoice.trace

import android.app.Activity
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.SystemClock

// ==========================================================================
//  THE APP AROUND THE APP: PROCESS, SCREENS, CONFIGURATION, THE SCREEN ITSELF
//  (owner, 2026-12-24: "what happens after the app updates, what happens at
//  configuration time, everything").
//
//  Nothing here decides anything. Each callback writes what it was told -- which
//  activity, which configuration field changed from what to what, whether the
//  screen went off -- so a reader can put a phone's own actions in the same
//  timeline as ours.
//
//  Screen on and off is a dynamically registered receiver, which needs no
//  permission and adds no component: a receiver in the manifest would start the
//  process, and that would be behaviour, not observation.
// ==========================================================================
internal object TraceHooks {

    private var installed = false
    private var receiver: BroadcastReceiver? = null

    fun install(context: Context) {
        if (installed) return
        installed = true
        (context as? Application)?.registerActivityLifecycleCallbacks(Activities)
        try {
            val made = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context?, intent: Intent?) {
                    val action = intent?.action ?: return
                    Trace.note(Trace.APP, "screen") { "action=" + action + " up_ms=" + SystemClock.elapsedRealtime() }
                }
            }
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_USER_PRESENT)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(made, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                context.registerReceiver(made, filter)
            }
            receiver = made
        } catch (ex: Throwable) {
            Trace.failure(Trace.APP, "screen.watch.failed", ex)
        }
    }

    /** The process start, with what the platform says about the device and the build. */
    fun processStart(context: Context, why: String) {
        if (!Trace.on) return
        val build = Build.VERSION.SDK_INT
        Trace.note(Trace.APP, "process.start") {
            "why=" + why +
                " pid=" + android.os.Process.myPid() +
                " sdk=" + build +
                " device=" + Build.MANUFACTURER + " " + Build.MODEL +
                " release=" + Build.VERSION.RELEASE +
                " up_ms=" + SystemClock.elapsedRealtime() +
                " since_boot_ms=" + SystemClock.elapsedRealtime()
        }
        TraceEnv.snapshot(context, "process.start")
    }

    private object Activities : Application.ActivityLifecycleCallbacks {
        override fun onActivityCreated(activity: Activity, state: Bundle?) {
            Trace.note(Trace.UI, "activity.created") { "name=" + activity.javaClass.simpleName + " state=" + (state != null) }
        }
        override fun onActivityStarted(activity: Activity) {
            Trace.event(Trace.UI, "activity.started") { "name=" + activity.javaClass.simpleName }
        }
        override fun onActivityResumed(activity: Activity) {
            Trace.note(Trace.UI, "activity.resumed") { "name=" + activity.javaClass.simpleName }
        }
        override fun onActivityPaused(activity: Activity) {
            Trace.note(Trace.UI, "activity.paused") { "name=" + activity.javaClass.simpleName }
        }
        override fun onActivityStopped(activity: Activity) {
            Trace.event(Trace.UI, "activity.stopped") { "name=" + activity.javaClass.simpleName }
        }
        override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) {
            Trace.event(Trace.UI, "activity.saved") { "name=" + activity.javaClass.simpleName + " keys=" + state.size() }
        }
        override fun onActivityDestroyed(activity: Activity) {
            Trace.note(Trace.UI, "activity.destroyed") { "name=" + activity.javaClass.simpleName + " finishing=" + activity.isFinishing }
        }
        // onActivityConfigurationChanged is not on ActivityLifecycleCallbacks at this project's compileSdk, so it
        // is not an override here. The configuration is recorded from the screens themselves where it matters.
    }

    /** What changed, read from the configuration the platform handed us. */
    fun configuration(config: Configuration): String =
        "orientation=" + config.orientation +
            " screen_width_dp=" + config.screenWidthDp +
            " screen_height_dp=" + config.screenHeightDp +
            " smallest_width_dp=" + config.smallestScreenWidthDp +
            " density_dpi=" + config.densityDpi +
            " font_scale=" + config.fontScale +
            " locale=" + config.locales.get(0)?.toString()
}
