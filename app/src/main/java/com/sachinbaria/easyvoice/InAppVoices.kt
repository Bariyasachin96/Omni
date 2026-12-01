package com.sachinbaria.easyvoice

import android.content.Context

// ==========================================================================
//  THE VOICES EASY VOICE SPEAKS ITSELF: Piper's (PiperVoices), and since
//  2026-11-26 Ninada's and Meta MMS's (VitsVoices) -- all spoken by PiperEngine.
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

    @JvmStatic fun isInApp(pkg: String?): Boolean = pkg == PiperVoices.ENGINE || VitsVoices.familyOfEngine(pkg) != null

    @JvmStatic fun engineName(pkg: String?): String? = when (pkg) {
        PiperVoices.ENGINE -> PiperVoices.ENGINE_NAME
        else -> VitsVoices.familyOfEngine(pkg)?.engineName
    }

    // The voice rows of everything downloaded, for the scan's list.
    @JvmStatic fun rows(ctx: Context): List<EngineFinder.ScanVoice> =
        (try { PiperVoices.rows(ctx) } catch (_: Throwable) { emptyList() }) +
            (try { VitsVoices.rows(ctx) } catch (_: Throwable) { emptyList() })

    // Whether anything of the engine is on the phone: a voice.
    @JvmStatic fun hasVoices(ctx: Context, pkg: String): Boolean = when (pkg) {
        PiperVoices.ENGINE -> PiperVoices.installed(ctx).isNotEmpty()
        else -> VitsVoices.familyOfEngine(pkg)?.let { VitsVoices.installed(ctx, it).isNotEmpty() } ?: false
    }

    // A variant as the Voice setup screen shows it.
    @JvmStatic fun variantLabel(ctx: Context, pkg: String?, variant: String): String =
        if (VitsVoices.familyOfEngine(pkg) != null) VitsVoices.variantLabel(ctx, variant) else PiperVoices.variantLabel(ctx, variant)

    // THE VOICE A LANGUAGE SET UP ON AN IN-APP ENGINE SPEAKS WITH: the engine,
    // the voice's key (PiperEngine's), the speaker of a Piper voice with
    // several (-1 otherwise), and its name for the log. null: nothing of the
    // engine for the language is on the phone.
    class Choice(val engine: String, val key: String, val speaker: Long, val label: String)
    @JvmStatic fun resolve(ctx: Context, pkg: String, locale: java.util.Locale, variant: String): Choice? {
        if (pkg == PiperVoices.ENGINE) {
            val voice = PiperVoices.resolve(ctx, locale, variant) ?: return null
            val speaker = if (PiperVoices.keyOf(variant) == voice.key) PiperVoices.speakerOf(variant) else -1L
            return Choice(pkg, voice.key, speaker, PiperVoices.ENGINE_NAME + " " + voice.key)
        }
        val family = VitsVoices.familyOfEngine(pkg) ?: return null
        val voice = VitsVoices.resolve(ctx, family, locale, variant) ?: return null
        return Choice(pkg, voice.key, -1L, family.engineName + " " + voice.key)
    }

    // The keys of every downloaded voice of every in-app engine (for the
    // service's start: one not yet split for streaming is split then).
    @JvmStatic fun allKeys(ctx: Context): List<String> =
        PiperVoices.installed(ctx).map { it.key } + VitsVoices.Family.values().flatMap { f -> VitsVoices.installed(ctx, f).map { it.key } }

    // Whether a voice is split for streaming (PiperEngine.prepare otherwise).
    @JvmStatic fun isSplit(ctx: Context, key: String): Boolean =
        if (VitsVoices.familyOfKey(key) != null) VitsVoices.splitInfo(ctx, key) != null else PiperVoices.splitInfo(ctx, key) != null

    // The Test button's sentence for an in-app voice (they have no engine app to
    // ask): Piper's own test sentence for the language.
    @JvmStatic fun sample(ctx: Context, locale: java.util.Locale): String = PiperVoices.sample(ctx, locale)

    // Ends the engine's requests up to `order` (its inference and its track):
    // every in-app engine is PiperEngine.
    @JvmStatic fun stop(pkg: String, order: Long) {
        if (isInApp(pkg)) PiperEngine.stop(order)
    }
}
