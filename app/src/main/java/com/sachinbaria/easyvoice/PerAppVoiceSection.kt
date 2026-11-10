package com.sachinbaria.easyvoice

// PER-APP VOICE (owner, 2026-11-10): "Har EK application ke liye alag TTS ...
// WhatsApp ... speech rate aur volume ya pitch ... voice setup wali screen ...
// switch add karunga per app voice ... dropdown ... pahle application, dusra
// TTS, teesra variant."
//
// One voice per app. When the switch is on, Usage Access is granted, and the
// app the user is reading has a setup here, EVERYTHING that app reads is spoken
// with the engine, voice and rate/volume/pitch chosen for it -- the detector's
// per-language routing is bypassed for that app. Every app WITHOUT a setup, and
// the whole feature while the switch is off (the default) or the permission is
// not granted, behaves byte-for-byte as before (owner: "dusri app mein result
// to sem hi milega na" -- yes). The hot-path override and its gating live in
// EasyVoiceTtsService.onSynthesizeTextImpl (appForced); this is only its UI.
//
// Foreground detection is on-device only (UsageStatsManager, the user's own
// Usage Access grant); nothing is collected or leaves the phone.

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.util.Locale

// The user's launchable apps, for the picker. Made visible by the <queries>
// MAIN/LAUNCHER intent, the documented alternative to QUERY_ALL_PACKAGES.
private fun launcherApps(ctx: Context): List<Pair<String, String>> {
    val pm = ctx.packageManager
    val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    @Suppress("DEPRECATION")
    val ris = try { pm.queryIntentActivities(intent, 0) } catch (_: Throwable) { emptyList() }
    return ris.asSequence()
        .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
        .filter { it.first != ctx.packageName }
        .distinctBy { it.first }
        .sortedBy { it.second.lowercase(Locale.getDefault()) }
        .toList()
}

// The (locale, variant) voices an engine offers, from the last scan.
private fun engineVoices(pkg: String): List<Pair<Locale, String>> =
    EngineFinder.lastScanVoices.asSequence()
        .filter { it.pkg == pkg }
        .flatMap { sv -> sv.variants.asSequence().map { sv.locale to it } }
        .distinct()
        .toList()

private fun appLabel(pm: PackageManager, pkg: String): String =
    try {
        @Suppress("DEPRECATION")
        val info = pm.getApplicationInfo(pkg, 0)
        pm.getApplicationLabel(info).toString()
    } catch (_: Throwable) { pkg }

@Composable
fun PerAppVoiceSection() {
    val context = LocalContext.current
    var on by remember { mutableStateOf(EasyVoiceTtsService.perAppVoiceFlag) }
    SectionHeader(stringResource(R.string.per_app_voice_header))
    SettingSwitch(
        label = stringResource(R.string.per_app_voice),
        checked = on
    ) { picked -> on = picked; LangStore.persistPerAppFlag(context, picked) }
    SettingDescription(stringResource(R.string.per_app_voice_description))

    if (on) {
        val hasAccess = EasyVoiceTtsService.hasUsageAccess(context)
        if (!hasAccess) {
            SettingDescription(stringResource(R.string.per_app_usage_access_description))
            EvButton(
                stringResource(R.string.per_app_usage_access),
                Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                try {
                    context.startActivity(
                        Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (_: Throwable) {
                    Toast.makeText(context, R.string.per_app_usage_access, Toast.LENGTH_SHORT).show()
                }
            }
        } else {
            val engines = remember { EngineFinder.lastScanVoices.map { it.pkg to it.engineName }.distinct() }
            if (engines.isEmpty()) {
                SettingDescription(stringResource(R.string.per_app_no_engines))
            } else {
                val apps = remember { launcherApps(context) }
                var appIdx by remember { mutableIntStateOf(0) }
                var engineIdx by remember { mutableIntStateOf(0) }
                var voiceIdx by remember { mutableIntStateOf(0) }
                var speed by remember { mutableIntStateOf(100) }
                var volume by remember { mutableIntStateOf(100) }
                var pitch by remember { mutableIntStateOf(100) }

                val appPkg = apps.getOrNull(appIdx)?.first ?: ""
                // Prefill from an existing setup when the chosen app has one.
                LaunchedEffect(appPkg) {
                    val cfg = EasyVoiceTtsService.perAppVoices[appPkg]
                    if (cfg != null) {
                        val ei = engines.indexOfFirst { it.first == cfg.enginePkg }
                        if (ei >= 0) engineIdx = ei
                        val vs = engineVoices(cfg.enginePkg)
                        val vi = vs.indexOfFirst { it.first.toString() == cfg.localeTag && it.second == cfg.variant }
                        voiceIdx = if (vi >= 0) vi else 0
                        speed = cfg.speed; volume = cfg.volume; pitch = cfg.pitch
                    }
                }

                val enginePkg = engines.getOrNull(engineIdx)?.first ?: ""
                val voices = remember(enginePkg) { engineVoices(enginePkg) }
                val variantDefault = stringResource(R.string.variant_default)

                LabeledDropdown(
                    stringResource(R.string.per_app_choose_app),
                    apps.map { it.second }, appIdx
                ) { appIdx = it }
                LabeledDropdown(
                    stringResource(R.string.per_app_choose_engine),
                    engines.map { it.second }, engineIdx
                ) { engineIdx = it; voiceIdx = 0 }
                LabeledDropdown(
                    stringResource(R.string.per_app_choose_variant),
                    voices.map { (loc, v) -> loc.displayName + " — " + (if (v == "*Default") variantDefault else v) },
                    voiceIdx
                ) { voiceIdx = it }

                ValueSlider(stringResource(R.string.speed), speed, 500) { speed = it }
                ValueSlider(stringResource(R.string.volume), volume, 100) { volume = it }
                ValueSlider(stringResource(R.string.pitch), pitch, 200) { pitch = it }

                val savedToast = stringResource(R.string.per_app_saved, apps.getOrNull(appIdx)?.second ?: appPkg)
                EvButton(
                    stringResource(R.string.per_app_save),
                    Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                ) {
                    val v = voices.getOrNull(voiceIdx)
                    if (appPkg.isNotEmpty() && v != null) {
                        LangStore.persistAppVoice(
                            context, appPkg,
                            LangStore.AppVoice(enginePkg, v.first.toString(), v.second, speed, volume, pitch)
                        )
                        Toast.makeText(context, savedToast, Toast.LENGTH_SHORT).show()
                    }
                }

                val configured = EasyVoiceTtsService.perAppVoices.keys.toList()
                if (configured.isNotEmpty()) {
                    SectionHeader(stringResource(R.string.per_app_configured_header))
                    val pm = context.packageManager
                    configured.forEach { pkg ->
                        val label = appLabel(pm, pkg)
                        val removedToast = stringResource(R.string.per_app_removed, label)
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                            EvButton(stringResource(R.string.per_app_remove), outlined = true) {
                                LangStore.removeAppVoice(context, pkg)
                                Toast.makeText(context, removedToast, Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
            }
        }
    }
}
