package com.sachinbaria.easyvoice

import android.content.Context

// ==========================================================================
//  THE VOICES EASY VOICE SPEAKS ITSELF: Piper's (PiperVoices, PiperEngine) --
//  only Piper's (owner, 2026-12-03: "onley paper voice hi acche kam kar de yah
//  Sher per vagaira acche se kam nahin kar raha hai").
//  Beside them, each removed at the owner's word: Supertonic (2026-11-25 to 26),
//  Ninada and Meta MMS (2026-11-26 to 2026-12-02), and for one build on
//  2026-12-02 sherpa-onnx, which spoke them all.
//
//  An in-app engine is an engine NAME, not a package: a voice row of one is spoken in this
//  process, and no TextToSpeech client may ever be built for one (AOSP's initTts
//  binds the DEFAULT engine -- Easy Voice itself -- when the one asked for is not
//  installed). Every place that must tell such a name from an installed engine's
//  asks here.
// ==========================================================================
object InAppVoices {
    // ENGINES REMOVED FROM THE APP -- Supertonic (2026-11-26), Meta MMS and
    // Ninada (2026-12-02): the engine name a language set up on one still carries
    // in the settings (EngineFinder.repointUninstalled moves such a language to
    // the first voice the scan found for it, whatever its Backup TTS switch says:
    // the engine went with an update, not with the user) and its name for the log.
    // sherpa-onnx kept Piper's engine name, so a language set up on it is a Piper
    // language again.
    const val REMOVED_SUPERTONIC = "com.sachinbaria.easyvoice.supertonic"
    const val REMOVED_MMS = "com.sachinbaria.easyvoice.mms"
    const val REMOVED_NINADA = "com.sachinbaria.easyvoice.ninada"
    @JvmStatic fun isRemoved(pkg: String?): Boolean = pkg == REMOVED_SUPERTONIC || pkg == REMOVED_MMS || pkg == REMOVED_NINADA
    @JvmStatic fun removedName(pkg: String?): String = when (pkg) {
        REMOVED_MMS -> "MMS"
        REMOVED_NINADA -> "Ninada"
        else -> "Supertonic"
    }

    // As the service starts (off its main thread): the folders the removed
    // engines downloaded to are deleted -- after sherpa-onnx's Piper voices are
    // taken back into Piper's own folder (PiperVoices.adoptSherpaVoices), so a
    // voice downloaded with that build is not downloaded again.
    @JvmStatic fun deleteRemovedFiles(ctx: Context) {
        try { PiperVoices.adoptSherpaVoices(ctx) } catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Piper voices from sherpa-onnx: " + ex.toString()) }
        // Then Piper's folders no voice will ever be read from (a download the
        // process died in): after the take-back, which writes its voice.json last.
        try { PiperVoices.deleteUnfinished(ctx) } catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Piper unfinished folders: " + ex.toString()) }
        for (dir in listOf("supertonic", "mms", "ninada", "sherpa")) {
            try { java.io.File(ctx.filesDir, dir).let { if (it.exists()) it.deleteRecursively() } } catch (_: Throwable) {}
        }
    }

    @JvmStatic fun isInApp(pkg: String?): Boolean = pkg == PiperVoices.ENGINE

    @JvmStatic fun engineName(pkg: String?): String? = if (pkg == PiperVoices.ENGINE) PiperVoices.ENGINE_NAME else null

    // The voice rows of everything downloaded, for the scan's list.
    @JvmStatic fun rows(ctx: Context): List<EngineFinder.ScanVoice> =
        try { PiperVoices.rows(ctx) } catch (_: Throwable) { emptyList() }

    // Whether anything of the engine is on the phone: a voice.
    @JvmStatic fun hasVoices(ctx: Context, pkg: String): Boolean =
        pkg == PiperVoices.ENGINE && PiperVoices.installed(ctx).isNotEmpty()

    // A variant as the Voice setup screen shows it: a Piper voice's name and
    // quality. Any other engine's variant is shown as it is.
    @JvmStatic fun variantLabel(ctx: Context, pkg: String?, variant: String): String =
        if (isInApp(pkg)) PiperVoices.variantLabel(ctx, variant) else variant

    // THE VOICE A LANGUAGE SET UP ON PIPER SPEAKS WITH: the engine, the voice's
    // key (PiperEngine's), the speaker of a voice with several (-1 otherwise),
    // and its name for the log. null: no Piper voice for the language is on the
    // phone.
    class Choice(val engine: String, val key: String, val speaker: Long, val label: String)
    @JvmStatic fun resolve(ctx: Context, pkg: String, locale: java.util.Locale, variant: String): Choice? {
        if (pkg != PiperVoices.ENGINE) return null
        val voice = PiperVoices.resolve(ctx, locale, variant) ?: return null
        val speaker = if (PiperVoices.keyOf(variant) == voice.key) PiperVoices.speakerOf(variant) else -1L
        return Choice(pkg, voice.key, speaker, PiperVoices.ENGINE_NAME + " " + voice.key)
    }

    // The keys of every downloaded voice (for the service's start: one not yet
    // split for streaming is split then).
    @JvmStatic fun allKeys(ctx: Context): List<String> = PiperVoices.installed(ctx).map { it.key }

    // Whether a voice is split for streaming (PiperEngine.prepare otherwise).
    @JvmStatic fun isSplit(ctx: Context, key: String): Boolean = PiperVoices.splitInfo(ctx, key) != null

    // The Test button's sentence for a Piper voice (there is no engine app to
    // ask): Piper's own test sentence for the language.
    @JvmStatic fun sample(ctx: Context, locale: java.util.Locale): String = PiperVoices.sample(ctx, locale)

    // ----- THE DOWNLOADED VOICES SCREEN (owner, 2026-12-02: "downloaded voice ...
    // list Nahin dikh rahi hai ... delete voice ka ... button ... Jab fir se
    // Dekhte Hain To Nahin Dikhta Hai ... uski Ek vaisi list honi chahie") -----

    // A voice's language as the download screens name it: "Hindi, India".
    @JvmStatic fun languageLabel(ctx: Context, voice: PiperVoices.Voice): String {
        val name = LangStore.languageName(voice.locale).ifEmpty { voice.nameEnglish }
        val country = LangStore.countryName(voice.locale.country).ifEmpty { voice.countryEnglish }
        return if (country.isEmpty()) name else ctx.getString(R.string.name_and_detail, name, country)
    }

    // The voice and its quality: "rohan, Medium".
    @JvmStatic fun voiceLabel(ctx: Context, voice: PiperVoices.Voice): String =
        ctx.getString(R.string.name_and_detail, voice.name, PiperVoices.qualityLabel(ctx, voice.quality))

    // Both: "Hindi, India, rohan, Medium" -- what the list, its Delete button and
    // the deleted message say.
    @JvmStatic fun fullLabel(ctx: Context, voice: PiperVoices.Voice): String =
        ctx.getString(R.string.name_and_detail, languageLabel(ctx, voice), voiceLabel(ctx, voice))

    // Its files' size on the phone (the two halves, once split for streaming).
    @JvmStatic fun sizeOnPhone(ctx: Context, key: String): Long = try {
        PiperVoices.voiceDir(ctx, key).walkTopDown().filter { it.isFile }.sumOf { it.length() }
    } catch (_: Throwable) { 0L }

    // Off the phone, and out of memory.
    @JvmStatic fun delete(ctx: Context, key: String) = PiperVoices.delete(ctx, key)

    // The languages of the language list that speak with the voice now (so its
    // row can say so before it is deleted). The entries are copied under the
    // list's lock and resolved outside it (INVARIANTS: nothing else is taken
    // while LangStore.languages is held).
    @JvmStatic fun languagesUsing(ctx: Context, key: String): List<String> {
        val entries = ArrayList<Triple<String, String, Pair<String, String>>>()
        synchronized(LangStore.languages) {
            for (i in 0 until LangStore.languages.size) {
                val e = LangStore.languages[i]
                if (!e.disabled && isInApp(e.enginePkg)) entries.add(Triple(e.displayName, e.enginePkg, e.localeTag to e.variant))
            }
        }
        val out = ArrayList<String>()
        for ((name, pkg, tagAndVariant) in entries) {
            val choice = try { resolve(ctx, pkg, EngineFinder.parseStoredLocale(tagAndVariant.first), tagAndVariant.second) } catch (_: Throwable) { null }
            if (choice?.key == key && name !in out) out.add(name)
        }
        return out
    }

    // Ends Piper's requests up to `order` (its inference and its track).
    @JvmStatic fun stop(pkg: String, order: Long) {
        if (isInApp(pkg)) PiperEngine.stop(order)
    }
}
