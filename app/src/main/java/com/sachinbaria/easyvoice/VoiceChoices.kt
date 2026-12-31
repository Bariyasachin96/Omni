package com.sachinbaria.easyvoice

// THE SETUP SCREEN'S PIPER HALF, AND THE THREE SELECTIONS THAT COMPOSE ONE STORED VALUE (2026-12-31, owner through
// main). The voice list on the setup screen keeps its shape - one row per engine per language - with two changes: a
// Piper entry is labelled by its country ("Piper USA", "Piper UK"), and a country whose voices are all still
// undownloaded appears anyway, because the catalogue ships as an asset (piper/voices.json) and needs no network.
//
// The individual voice, its quality and its speaker are three selections, and together they COMPOSE the variant string
// the app already stores - "<code>-<name>-<quality>", plus "#<speaker id>" for a voice of several speakers. That is not
// a new format: it is exactly the key the catalogue uses and the key PiperVoices.rows already puts in a variant, so no
// stored setting changes meaning and nothing is migrated. It is lossless because every catalogue key is exactly three
// dash-separated parts and no part contains a dash - checked over all 228 entries in the shipped asset, and every one
// recomposes to itself.
//
// WHY THIS IS ITS OWN FILE, unlifted by any harness: the lists are a pure function of the catalogue and what is
// installed, so they can be reasoned about without a screen. PiperVoices, InAppVoices, VoiceRows and EngineFinder are
// each lifted by harnesses (tools/ci/harness-lifts.tsv), and none of them has to change for this.
object VoiceChoices {

    // One voice of one country: the name the list shows ("amy"), the quality tiers it is published in ("low",
    // "medium"), and its speakers - the catalogue's own names with the model ids the engine is given.
    class Voice(val code: String, val name: String, val qualities: List<String>, val speakers: List<Pair<String, Long>>)

    // A Piper country that the catalogue knows and the scan did not report, i.e. nothing of it is on the phone.
    class Country(val code: String, val label: String)

    // The tiers in the order a reader expects them, and the order the quality list shows them in.
    private val TIER_ORDER = listOf("x_low", "low", "medium", "high")

    // "Piper USA", "Piper UK", else the region code itself ("AU", "IN"). The owner's own words for the two he named.
    fun label(region: String): String {
        val short = when (region.uppercase(java.util.Locale.ROOT)) {
            "US" -> "USA"
            "GB" -> "UK"
            else -> region.uppercase(java.util.Locale.ROOT)
        }
        return if (short.isEmpty()) PiperVoices.ENGINE_NAME else PiperVoices.ENGINE_NAME + " " + short
    }

    // The region of a catalogue code: "en_US" -> "US".
    fun regionOf(code: String): String = code.substringAfter('_', "")

    // THE COUNTRIES THE VOICE LIST MUST ADD: every catalogue country for this language whose code the scan did not
    // already report as a Piper row. A country that IS on the phone is already a row, and adding it again would list
    // the same thing twice.
    fun countriesFor(selectedIso: String, catalog: List<PiperVoices.Voice>, scanCodes: Set<String>): List<Country> {
        if (selectedIso.isEmpty()) return emptyList()
        val out = LinkedHashMap<String, Country>()
        for (voice in catalog) {
            val code = voice.code
            if (code in scanCodes || code in out) continue
            if (EngineFinder.iso3Of(voice.locale) != selectedIso) continue
            out[code] = Country(code, label(regionOf(code)))
        }
        return out.values.sortedBy { it.label }
    }

    // THE VOICES OF ONE COUNTRY, from the union of the catalogue and what is on the phone. Installed wins for a voice
    // the catalogue no longer lists: a voice the phone can speak must never disappear from the list because the asset
    // was renamed. Each voice carries every tier it is published in, so the quality list can offer exactly those.
    fun voicesFor(code: String, catalog: List<PiperVoices.Voice>, installed: List<PiperVoices.Voice>): List<Voice> {
        val tiers = LinkedHashMap<String, MutableList<String>>()
        val speakers = HashMap<String, List<Pair<String, Long>>>()
        for (voice in catalog) {
            if (voice.code != code) continue
            tiers.getOrPut(voice.name) { ArrayList() }.add(voice.quality)
            // A voice's speakers are the same in every tier; the first entry that has them answers for all of them.
            if (voice.speakers.isNotEmpty() && speakers[voice.name] == null) speakers[voice.name] = voice.speakers
        }
        for (voice in installed) {
            if (voice.code != code) continue
            tiers.getOrPut(voice.name) { ArrayList() }.add(voice.quality)
            if (voice.speakers.isNotEmpty() && speakers[voice.name] == null) speakers[voice.name] = voice.speakers
        }
        return tiers.entries
            .map { (name, qualities) ->
                Voice(code, name, qualities.distinct().sortedBy { tierRank(it) }, speakers[name] ?: emptyList())
            }
            .sortedBy { it.name.lowercase(java.util.Locale.ROOT) }
    }

    // x_low before low before medium before high; a tier this build does not know sorts last rather than first, so an
    // unknown one cannot take the default slot.
    fun tierRank(quality: String): Int = TIER_ORDER.indexOf(quality).let { if (it < 0) TIER_ORDER.size else it }

    // THE STORED VALUE, composed. Same string the catalogue keys and PiperVoices.rows use.
    fun keyOf(code: String, name: String, quality: String, speakerId: Long): String {
        val key = code + "-" + name + "-" + quality
        return if (speakerId < 0) key else key + SPEAKER_MARK + speakerId
    }

    // The key without its speaker part, for the two questions that are about the voice and not the speaker.
    fun keyWithoutSpeaker(variant: String): String = variant.substringBefore(SPEAKER_MARK)

    // Which voice and tier a stored variant names, or null when it is not a catalogue-shaped key (another engine's
    // variant, or the "*Default" row). Three parts, because every catalogue key has exactly three.
    fun partsOf(variant: String): Triple<String, String, String>? {
        val parts = keyWithoutSpeaker(variant).split('-')
        if (parts.size != 3 || parts.any { it.isEmpty() }) return null
        return Triple(parts[0], parts[1], parts[2])
    }

    // A key has no "#" in it, so the mark is the whole separator and the id is whatever follows it.
    private const val SPEAKER_MARK = '#'
}
