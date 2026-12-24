package com.sachinbaria.easyvoice

import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

// ==========================================================================
//  THE LAST SCAN, SAVED SO A NEW PROCESS STARTS WITH IT IN MEMORY
//  (owner, 2026-11-19: "Ram mein le jaane layak ... application ko aur fast")
//
//  After the system cleared the app from memory, the first open showed the
//  scanning page until the one scan had read every engine again, and the first
//  switch to a named voice on each engine fetched that engine's whole voice
//  list across a binder (Google's is hundreds of voices). Both answers were
//  already known -- the last scan had them -- but they lived only in the memory
//  that was cleared: voice_N keeps an engine and a locale, not the voice names
//  under it.
//
//  So the scan's result is saved whole: the engines in their order, the voice
//  rows the screens list (each with the names of its voices), and every voice
//  each engine listed with what TextToSpeech.setVoice uses of it -- read in
//  AOSP: it sends the voice's NAME and puts the ISO3 parts of its LOCALE in the
//  client's params; quality, latency and the network flag are kept as the
//  engine gave them. JSON through org.json, which Android itself carries (no
//  library added to the APK). A locale is kept as its four parts and rebuilt
//  with Locale.Builder when they are well formed (a script survives), else with
//  the constructor -- engines name locales like "hin"/"IND", which Builder
//  refuses.
//
//  Pure on purpose: tools/verify/scanmemory/run.sh round-trips it on the JVM.
// ==========================================================================
object ScanMemory {
    private const val VERSION = 1
    data class SavedVoice(val name: String, val locale: Locale, val quality: Int, val latency: Int, val network: Boolean)
    data class Group(val pkg: String, val engineName: String, val locale: Locale, val variants: List<String>)
    // defaults: the engine's OWN default voice name for one language, as setLanguage answered it,
    // keyed by EngineFinder.defaultVoiceKey(pkg, locale). Saved beside the voices because it is the
    // same kind of thing - what an engine told us - and because a new process must not have to ask
    // again for a name it already has (EasyVoiceTtsService, 2026-12-23).
    // unread: the engines this scan LISTED but could not read. Not inferable from
    // voices, because an unread engine keeps the voices it had, so "has voices"
    // and "was read this time" are different facts and the memory only held the
    // first. bounds: the engine the platform actually bound us to when it refused
    // the one we asked for, per engine, with the reason - the identity the log
    // used to be the only record of (owner, 2026-12-24, logging removed).
    data class Saved(val engines: List<String>, val groups: List<Group>, val voices: Map<String, List<SavedVoice>>,
                     val defaults: Map<String, String> = emptyMap(),
                     val unread: List<String> = emptyList(),
                     val bounds: Map<String, Pair<String, String>> = emptyMap())

    fun encode(saved: Saved): String {
        val root = JSONObject()
        root.put("v", VERSION)
        val engines = JSONArray()
        for (pkg in saved.engines) engines.put(pkg)
        root.put("engines", engines)
        val groups = JSONArray()
        for (group in saved.groups) {
            val variants = JSONArray()
            for (name in group.variants) variants.put(name)
            groups.put(JSONArray().put(group.pkg).put(group.engineName).put(localeParts(group.locale)).put(variants))
        }
        root.put("groups", groups)
        // [package, [voice, ...]] pairs, in the engines' order
        val voices = JSONArray()
        for ((pkg, list) in saved.voices) {
            val rows = JSONArray()
            for (voice in list) rows.put(JSONArray().put(voice.name).put(localeParts(voice.locale))
                .put(voice.quality).put(voice.latency).put(voice.network))
            voices.put(JSONArray().put(pkg).put(rows))
        }
        root.put("voices", voices)
        // Written only when there is something to write, so a memory from before this existed and a
        // memory with no names yet are the same bytes - and an older build reading this text simply
        // never looks for the key. No version bump: nothing here changes the meaning of v1's fields.
        if (saved.unread.isNotEmpty()) {
            val unread = JSONArray()
            for (pkg in saved.unread) unread.put(pkg)
            root.put("unread", unread)
        }
        if (saved.bounds.isNotEmpty()) {
            val bounds = JSONArray()
            for ((pkg, pair) in saved.bounds) bounds.put(JSONArray().put(pkg).put(pair.first).put(pair.second))
            root.put("bounds", bounds)
        }
        if (saved.defaults.isNotEmpty()) {
            val defaults = JSONArray()
            for ((key, name) in saved.defaults) defaults.put(JSONArray().put(key).put(name))
            root.put("defaults", defaults)
        }
        return root.toString()
    }

    // Null for anything this build did not write: another version, or text that
    // does not parse -- the scan then simply starts from nothing, as before.
    fun decode(text: String): Saved? = try {
        val root = JSONObject(text)
        if (root.getInt("v") != VERSION) null else {
            val enginesJson = root.getJSONArray("engines")
            val engines = ArrayList<String>(enginesJson.length())
            for (index in 0 until enginesJson.length()) engines.add(enginesJson.getString(index))
            val groupsJson = root.getJSONArray("groups")
            val groups = ArrayList<Group>(groupsJson.length())
            for (index in 0 until groupsJson.length()) {
                val row = groupsJson.getJSONArray(index)
                val variantsJson = row.getJSONArray(3)
                val variants = ArrayList<String>(variantsJson.length())
                for (k in 0 until variantsJson.length()) variants.add(variantsJson.getString(k))
                groups.add(Group(row.getString(0), row.getString(1), localeFromJson(row.getJSONArray(2)), variants))
            }
            val voicesJson = root.getJSONArray("voices")
            val voices = LinkedHashMap<String, List<SavedVoice>>()
            for (index in 0 until voicesJson.length()) {
                val pair = voicesJson.getJSONArray(index)
                val rows = pair.getJSONArray(1)
                val list = ArrayList<SavedVoice>(rows.length())
                for (k in 0 until rows.length()) {
                    val row = rows.getJSONArray(k)
                    list.add(SavedVoice(row.getString(0), localeFromJson(row.getJSONArray(1)), row.getInt(2), row.getInt(3), row.getBoolean(4)))
                }
                voices[pair.getString(0)] = list
            }
            val defaults = LinkedHashMap<String, String>()
            val defaultsJson = root.optJSONArray("defaults")
            if (defaultsJson != null) for (index in 0 until defaultsJson.length()) {
                val pair = defaultsJson.getJSONArray(index)
                defaults[pair.getString(0)] = pair.getString(1)
            }
            val unreadJson = root.optJSONArray("unread")
            val unread = ArrayList<String>(unreadJson?.length() ?: 0)
            if (unreadJson != null) for (index in 0 until unreadJson.length()) unread.add(unreadJson.getString(index))
            val bounds = LinkedHashMap<String, Pair<String, String>>()
            val boundsJson = root.optJSONArray("bounds")
            if (boundsJson != null) for (index in 0 until boundsJson.length()) {
                val row = boundsJson.getJSONArray(index)
                bounds[row.getString(0)] = row.getString(1) to row.getString(2)
            }
            Saved(engines, groups, voices, defaults, unread, bounds)
        }
    } catch (_: Exception) { null }

    private fun localeParts(locale: Locale): JSONArray =
        JSONArray().put(locale.language).put(locale.script).put(locale.country).put(locale.variant)
    private fun localeFromJson(parts: JSONArray): Locale =
        localeFromParts(parts.getString(0), parts.getString(1), parts.getString(2), parts.getString(3))
    fun localeFromParts(language: String, script: String, country: String, variant: String): Locale =
        try {
            Locale.Builder().setLanguage(language).setScript(script).setRegion(country).setVariant(variant).build()
        } catch (_: Exception) {
            localeOf(language, country, variant)
        }
}
