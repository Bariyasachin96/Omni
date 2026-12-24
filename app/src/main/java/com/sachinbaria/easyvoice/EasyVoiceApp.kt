package com.sachinbaria.easyvoice

import android.app.Application
import android.content.res.Configuration
import com.sachinbaria.easyvoice.trace.Trace
import com.sachinbaria.easyvoice.trace.TraceEnv
import com.sachinbaria.easyvoice.trace.TraceHooks

// ==========================================================================
//  THE PROCESS ITSELF, SO A LOG CAN SAY WHEN IT STARTED AND WHY (owner,
//  2026-12-24: "what happens after the app updates ... everything, do not leave
//  out a single thing").
//
//  There was no Application class until now, and every process-wide event the
//  tracing needs hangs off one: the first moment of the process, the activity
//  lifecycle, configuration changes, and the memory-pressure callbacks the
//  system sends to the whole process rather than to a component.
//
//  IT DOES NOTHING BUT OBSERVE. No initialisation order is changed: the
//  androidx.startup provider (SettingsPreload) still sets the log file before
//  this runs, and this only attaches the trace layer to what already exists.
//  With logging off every line below returns on its first volatile read.
//
//  REMOVAL: delete this file, the trace package, and the android:name attribute
//  in the manifest.
// ==========================================================================
class EasyVoiceApp : Application() {

    override fun onCreate() {
        super.onCreate()
        Trace.attach(this)
        TraceHooks.processStart(this, "application")
    }

    // The process-wide memory signals. MIUI's kills arrive without these, which is
    // why the next process start also records how the last one ended; when they do
    // arrive, they say the system was already short.
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        TraceEnv.trim(this, level, "application")
    }

    override fun onLowMemory() {
        super.onLowMemory()
        TraceEnv.lowMemory(this, "application")
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        Trace.note(Trace.APP, "configuration") { TraceHooks.configuration(newConfig) }
    }
}
