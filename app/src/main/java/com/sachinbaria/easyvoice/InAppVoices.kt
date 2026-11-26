package com.sachinbaria.easyvoice

import android.content.Context

// ==========================================================================
//  THE VOICES EASY VOICE SPEAKS ITSELF: Piper's (PiperVoices, PiperEngine) and
//  Supertonic's (SupertonicVoices, SupertonicEngine), side by side (owner,
//  2026-11-25: "Piper voice ka section alag aur yah Jo super tonic Hai Uska
//  section alag").
//
//  Both are engine NAMES, not packages: a voice row of either is spoken in this
//  process, and no TextToSpeech client may ever be built for one (AOSP's initTts
//  binds the DEFAULT engine -- Easy Voice itself -- when the one asked for is not
//  installed). Every place that must tell such a name from an installed engine's
//  asks here, so a third in-app engine is one more line in each function below.
// ==========================================================================
object InAppVoices {
    @JvmStatic fun isInApp(pkg: String?): Boolean = pkg == PiperVoices.ENGINE || pkg == SupertonicVoices.ENGINE

    @JvmStatic fun engineName(pkg: String?): String? = when (pkg) {
        PiperVoices.ENGINE -> PiperVoices.ENGINE_NAME
        SupertonicVoices.ENGINE -> SupertonicVoices.ENGINE_NAME
        else -> null
    }

    // The voice rows of everything downloaded, for the scan's list.
    @JvmStatic fun rows(ctx: Context): List<EngineFinder.ScanVoice> =
        (try { PiperVoices.rows(ctx) } catch (_: Throwable) { emptyList() }) +
        (try { SupertonicVoices.rows(ctx) } catch (_: Throwable) { emptyList() })

    // Whether anything of the engine is on the phone: Piper, a voice; Supertonic,
    // its model.
    @JvmStatic fun hasVoices(ctx: Context, pkg: String): Boolean = when (pkg) {
        PiperVoices.ENGINE -> PiperVoices.installed(ctx).isNotEmpty()
        SupertonicVoices.ENGINE -> SupertonicVoices.isInstalled(ctx)
        else -> false
    }

    // A variant as the Voice setup screen shows it.
    @JvmStatic fun variantLabel(ctx: Context, pkg: String?, variant: String): String =
        if (pkg == SupertonicVoices.ENGINE) SupertonicVoices.styleLabel(ctx, variant) else PiperVoices.variantLabel(ctx, variant)

    // Ends the engine's requests up to `order` (its inference and its track).
    @JvmStatic fun stop(pkg: String, order: Long) {
        when (pkg) {
            PiperVoices.ENGINE -> PiperEngine.stop(order)
            SupertonicVoices.ENGINE -> SupertonicEngine.stop(order)
        }
    }
}
