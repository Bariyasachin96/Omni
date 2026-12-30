package com.sachinbaria.easyvoice

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.os.Build

// THE PACKAGE-MANAGER CALLS THAT TAKE FLAGS, IN THE FORM THE PLATFORM WANTS (2026-12-30).
//
// On API 33 these four calls were deprecated in favour of the typed flag objects
// (developer.android.com/sdk/api_diff/33/changes/android.content.pm.PackageManager: resolveActivity(Intent,int),
// queryIntentActivities(Intent,int), queryIntentServices(Intent,int) and getApplicationInfo(String,int) are each
// "Now deprecated" there, and each gains a ResolveInfoFlags or ApplicationInfoFlags overload).
//
// The typed form does not exist on 26, which is the oldest Android this app installs on, so every call is the typed
// one from 33 and the old one below it. That is the first category tools/check/deprecated-allowlist.txt describes,
// and the four suppressions below are its rows.
//
// THE COMPILER DOES NOT POLICE THIS TODAY, which is why the rule is a grep: these calls compile with no warning and
// no @Suppress (the tree's fourteen suppressions are elsewhere), so a seventh call site added tomorrow would build
// green and be invisible. tools/check/invariants.sh #86 fails on any of the four names in app/src/main outside this
// file.
//
// Nothing here changes an answer: the same flags reach the same call, in the platform's own type.
internal object PackageQueries {

    @Suppress("DEPRECATION")
    fun resolveActivity(pm: PackageManager, intent: Intent): ResolveInfo? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
            pm.resolveActivity(intent, PackageManager.ResolveInfoFlags.of(0L))
        else pm.resolveActivity(intent, 0)

    @Suppress("DEPRECATION")
    fun queryActivities(pm: PackageManager, intent: Intent): List<ResolveInfo> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
            pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0L))
        else pm.queryIntentActivities(intent, 0)

    @Suppress("DEPRECATION")
    fun queryServices(pm: PackageManager, intent: Intent, flags: Int): List<ResolveInfo> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
            pm.queryIntentServices(intent, PackageManager.ResolveInfoFlags.of(flags.toLong()))
        else pm.queryIntentServices(intent, flags)

    @Suppress("DEPRECATION")
    fun applicationInfo(pm: PackageManager, pkg: String): ApplicationInfo =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
            pm.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0L))
        else pm.getApplicationInfo(pkg, 0)
}
