package com.sachinbaria.easyvoice

import android.content.Context

// ==========================================================================
// THE VOICES EASY VOICE SPEAKS ITSELF ARE PIPER'S, and only Piper's (owner, 2026-12-03). The engines removed beside them are listed below. CODE_NOTES, IN-APP VOICES SLICE ZA.
//
// An in-app engine is an engine NAME, not a package: no TextToSpeech client may ever be built for one, because AOSP's initTts binds the DEFAULT engine - this app - when the one asked for is not installed. CODE_NOTES, IN-APP VOICES SLICE ZB.
// ==========================================================================
object InAppVoices {
    // ENGINES REMOVED FROM THE APP: Supertonic, Meta MMS and Ninada. A language set up on one is repointed by EngineFinder.repointUninstalled whatever its Backup TTS switch says - the engine went with an update, not with the user. CODE_NOTES, IN-APP VOICES SLICE ZC.
    const val REMOVED_SUPERTONIC = "com.sachinbaria.easyvoice.supertonic"
    const val REMOVED_MMS = "com.sachinbaria.easyvoice.mms"
    const val REMOVED_NINADA = "com.sachinbaria.easyvoice.ninada"
    @JvmStatic fun isRemoved(pkg: String?): Boolean = pkg == REMOVED_SUPERTONIC || pkg == REMOVED_MMS || pkg == REMOVED_NINADA

    // As the service starts: the removed engines' folders are deleted AFTER sherpa-onnx's Piper voices are taken back, so a voice downloaded with that build is not downloaded again. CODE_NOTES, IN-APP VOICES SLICE ZD.
    @JvmStatic fun deleteRemovedFiles(ctx: Context) {
        try { PiperVoices.adoptSherpaVoices(ctx) } catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Piper voices from sherpa-onnx: " + ex.toString()) }
        // Then Piper's folders no voice will ever be read from are deleted, after the take-back, which writes its voice.json last. CODE_NOTES, IN-APP VOICES SLICE ZE.
        try { PiperVoices.deleteUnfinished(ctx) } catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Piper unfinished folders: " + ex.toString()) }
        for (dir in listOf("supertonic", "mms", "ninada", "sherpa")) {
            try { java.io.File(ctx.filesDir, dir).let { if (it.exists()) it.deleteRecursively() } } catch (_: Throwable) {}
        }
    }

    // TWO ENGINES SPEAK FROM INSIDE THIS APP (2027-01-01): Piper, and Phonon beside it. Both are names, never packages.
    @JvmStatic fun isInApp(pkg: String?): Boolean = pkg == PiperVoices.ENGINE || pkg == PhononVoices.ENGINE

    @JvmStatic fun engineName(pkg: String?): String? = when (pkg) {
        PiperVoices.ENGINE -> PiperVoices.ENGINE_NAME
        PhononVoices.ENGINE -> PhononVoices.ENGINE_NAME
        else -> null
    }

    // The voice rows of everything downloaded, for the scan's list.
    @JvmStatic fun rows(ctx: Context): List<EngineFinder.ScanVoice> =
        try { PiperVoices.rows(ctx) } catch (_: Throwable) { emptyList() }

    // Whether anything of the engine is on the phone: a voice.
    @JvmStatic fun hasVoices(ctx: Context, pkg: String): Boolean = when (pkg) {
        PiperVoices.ENGINE -> PiperVoices.installed(ctx).isNotEmpty()
        PhononVoices.ENGINE -> PhononTTS.available() && PhononVoices.installed(ctx).isNotEmpty()
        else -> false
    }

    // A variant as the Voice setup screen shows it: a Piper voice's name and
    // quality. Any other engine's variant is shown as it is.
    @JvmStatic fun variantLabel(ctx: Context, pkg: String?, variant: String): String =
        if (isInApp(pkg)) PiperVoices.variantLabel(ctx, variant) else variant

    // THE VOICE A LANGUAGE SET UP ON PIPER SPEAKS WITH: the engine, the voice's key, the speaker (-1 when it has none) and its name for the log. null: no Piper voice for that language is on the phone. CODE_NOTES, IN-APP VOICES SLICE ZF.
    class Choice(val engine: String, val key: String, val speaker: Long, val label: String)
    @JvmStatic fun resolve(ctx: Context, pkg: String, locale: java.util.Locale, variant: String): Choice? {
        if (pkg == PhononVoices.ENGINE) return resolvePhonon(ctx, locale, variant)
        if (pkg != PiperVoices.ENGINE) return null
        val voice = PiperVoices.resolve(ctx, locale, variant) ?: return null
        val speaker = if (PiperVoices.keyOf(variant) == voice.key) PiperVoices.speakerOf(variant) else -1L
        return Choice(pkg, voice.key, speaker, PiperVoices.ENGINE_NAME + " " + voice.key)
    }

    // THE VOICE A LANGUAGE SET UP ON PHONON SPEAKS WITH: the checkpoint folder installed for that language, and the
    // catalog voice the language's variant names. A variant that names a file not on the phone resolves to NOTHING
    // rather than to the checkpoint's own voice: speaking a different voice than the one chosen would sound almost
    // right, which is the worst kind of wrong here (main, 2027-01-01). No Phonon library for this device is also
    // nothing - the caller then says so instead of offering a voice that cannot speak.
    @JvmStatic fun resolvePhonon(ctx: Context, locale: java.util.Locale, variant: String): Choice? {
        if (!PhononTTS.available()) return null
        val checkpoint = PhononVoices.installed(ctx).firstOrNull {
            it.languageCode.equals(locale.language, true)
        } ?: return null
        val id = variant.trim()
        if (id.isNotEmpty() && !PhononVoices.catalogFile(ctx, id).isFile) return null
        val key = phononKey(checkpoint.key, id)
        return Choice(PhononVoices.ENGINE, key, -1L, PhononVoices.ENGINE_NAME + " " + if (id.isEmpty()) checkpoint.nameEnglish else id)
    }

    // The one way the service hands a chunk to an in-app engine: the routing rule itself is PhononVoices.routeInApp,
    // tested with these two names.
    @JvmStatic fun speak(ctx: Context, engine: String, request: PiperEngine.Request) {
        routeInApp(engine, PiperVoices.ENGINE, PhononVoices.ENGINE_NAME,
            { PiperEngine.speak(ctx, request) }, { PhononEngine.speak(ctx, request) })
    }

    // The one way it asks for a voice to be held: a Phonon voice is its own model folder, loaded on the same thread.
    @JvmStatic fun hold(ctx: Context, engine: String, key: String) {
        routeInApp(engine, PiperVoices.ENGINE, PhononVoices.ENGINE_NAME,
            { PiperEngine.hold(ctx, key) }, { PhononEngine.hold(ctx, key) })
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
    @JvmStatic fun delete(ctx: Context, key: String, onDone: (Boolean) -> Unit = {}) = PiperVoices.delete(ctx, key, onDone)

    // The languages of the language list that speak with the voice now, COPIED under the list's lock and RESOLVED outside it - nothing else is taken while LangStore.languages is held (INVARIANTS). CODE_NOTES, IN-APP VOICES SLICE ZG.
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
        if (!isInApp(pkg)) return
        routeInApp(pkg, PiperVoices.ENGINE, PhononVoices.ENGINE_NAME,
            { PiperEngine.stop(order) }, { PhononEngine.stop(order) })
    }
}
