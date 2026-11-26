package com.sachinbaria.easyvoice

import android.content.Context

// ==========================================================================
//  THE VOICES EASY VOICE SPEAKS ITSELF: Piper's (PiperVoices, PiperEngine).
//  Supertonic's stood beside them from 2026-11-25 and was removed on 2026-11-26
//  at the owner's word ("super tonic chahie hi nahin ... latency bahut aati hai").
//
//  An in-app engine is an engine NAME, not a package: a voice row of one is spoken in this
//  process, and no TextToSpeech client may ever be built for one (AOSP's initTts
//  binds the DEFAULT engine -- Easy Voice itself -- when the one asked for is not
//  installed). Every place that must tell such a name from an installed engine's
//  asks here, so a third in-app engine is one more line in each function below.
// ==========================================================================
object InAppVoices {
    // SUPERTONIC, REMOVED 2026-11-26: the engine name a language set up on it
    // still carries in the settings (EngineFinder.repointUninstalled moves such a
    // language to the first voice the scan found for it, whatever its Backup TTS
    // switch says: the engine went with an update, not with the user), and the
    // folder its 401 MB model was downloaded to (deleted as the service starts).
    const val REMOVED_SUPERTONIC = "com.sachinbaria.easyvoice.supertonic"
    @JvmStatic fun deleteRemovedFiles(ctx: Context) {
        try { java.io.File(ctx.filesDir, "supertonic").let { if (it.exists()) it.deleteRecursively() } } catch (_: Throwable) {}
    }

    @JvmStatic fun isInApp(pkg: String?): Boolean = pkg == PiperVoices.ENGINE

    @JvmStatic fun engineName(pkg: String?): String? = when (pkg) {
        PiperVoices.ENGINE -> PiperVoices.ENGINE_NAME
        else -> null
    }

    // The voice rows of everything downloaded, for the scan's list.
    @JvmStatic fun rows(ctx: Context): List<EngineFinder.ScanVoice> =
        try { PiperVoices.rows(ctx) } catch (_: Throwable) { emptyList() }

    // Whether anything of the engine is on the phone: Piper, a voice.
    @JvmStatic fun hasVoices(ctx: Context, pkg: String): Boolean = when (pkg) {
        PiperVoices.ENGINE -> PiperVoices.installed(ctx).isNotEmpty()
        else -> false
    }

    // A variant as the Voice setup screen shows it.
    @JvmStatic fun variantLabel(ctx: Context, pkg: String?, variant: String): String = PiperVoices.variantLabel(ctx, variant)

    // Ends the engine's requests up to `order` (its inference and its track).
    @JvmStatic fun stop(pkg: String, order: Long) {
        when (pkg) {
            PiperVoices.ENGINE -> PiperEngine.stop(order)
        }
    }
}
