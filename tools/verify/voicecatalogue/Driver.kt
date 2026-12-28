// Drives the catalogue code lifted from PiperVoices.kt (gen.py) on the asset the
// app ships, and on the manifest it was built from.
//
//   Driver.kt <voices.json> <fp16-manifest.json>
//
// WHAT IT PROVES: the app's own parser, not a copy of it, turns the asset into
// every voice the manifest names -- nothing dropped, nothing invented -- and
// each voice it produces can be downloaded and previewed: two files with a size
// and a sha256, a base that is our repository, a preview that is an absolute
// address, and a marker that reads back as the same voice. A voice the app
// cannot speak stays in the asset and is not offered, as before.
import java.io.File
import java.util.Locale
import org.json.JSONObject

// THE APP'S OWN ENTRY TYPE, NOT org.json (2026-12-28). parseEntry and parseCatalog take the app's
// PiperCatalogueEntry and decode through its piperJson now, so this driver reads an entry the same way the app
// does - from its JSON text - and round-trips a marker through the serializer that writes it. PiperJson.kt is
// compiled in beside the lift, in the default package (parse.sh strips its package line), so its names are in
// scope here unqualified.
private fun entryFromJson(text: String): PiperCatalogueEntry =
    piperJson.decodeFromString(PiperCatalogueEntry.serializer(), text)

private fun entryRoundTrip(entry: PiperCatalogueEntry): PiperCatalogueEntry =
    entryFromJson(piperJson.encodeToString(PiperCatalogueEntry.serializer(), entry))

// IsoCodes.localeOf, which the app has and this harness does not need to lift:
// the catalogue only needs a Locale out of a code.
fun localeOf(language: String, country: String = "", variant: String = ""): Locale = Locale(language, country)

private var checks = 0
private val faults = ArrayList<String>()

private fun want(what: String, ok: Boolean, detail: () -> String = { "" }) {
    checks++
    if (!ok) faults.add(what + (detail().let { if (it.isEmpty()) "" else ": $it" }))
}

private fun sha256ish(s: String) = s.length == 64 && s.all { it in "0123456789abcdef" }

fun main(args: Array<String>) {
    val assetText = File(args[0]).readText()
    val manifest = JSONObject(File(args[1]).readText())
    val base = "https://huggingface.co/sachinbaria/easyvoice/resolve/main/piper-voices/"

    // 1. EVERY VOICE THE MANIFEST NAMES, PARSED ON ITS OWN. parseCatalog filters
    //    what the app cannot speak; this reads each entry the way a marker is
    //    read, so a voice the parser rejects is a fault rather than a shorter list.
    val raw = JSONObject(assetText)
    want("the asset is an object of entries", raw.length() == manifest.length()) { "${raw.length()} entries, ${manifest.length()} voices" }
    val keys = raw.keys()
    while (keys.hasNext()) {
        val key = keys.next()
        want("the manifest names $key", manifest.has(key))
        val voice = PV.parseEntry(entryFromJson((raw.optJSONObject(key) ?: JSONObject()).toString()))
        if (voice == null) { want("$key parses", false); continue }
        want("$key keeps its own key", voice.key == key) { voice.key }
        want("$key has a model", voice.model != null)
        want("$key has a config", voice.config != null)
        val model = voice.model ?: continue
        val config = voice.config ?: continue
        want("$key's model is named after it", model.path == "$key.fp16.onnx") { model.path }
        want("$key's config is named after it", config.path == "$key.fp16.onnx.json") { config.path }
        want("$key's model size is known", model.size > 0) { model.size.toString() }
        want("$key's config size is known", config.size > 0) { config.size.toString() }
        want("$key's model is checked by a sha256", sha256ish(model.sha256)) { model.sha256 }
        want("$key's config is checked by a sha256", sha256ish(config.sha256)) { config.sha256 }
        // THE HEBREW VOICE'S DOWNLOAD IS THREE FILES (2026-12-26): its frontend model, Nakdimon, is fetched with it
        // (PiperVoices.finishInstall), so the size the screen shows and the space the phone is asked for count it.
        // Every other voice is its two files, exactly.
        val nakdimon = if (voice.family == "he") Nakdimon.SIZE else 0L
        want("$key's download is its files", voice.downloadSize == model.size + config.size + nakdimon) {
            "${voice.downloadSize} against ${model.size} + ${config.size} + $nakdimon"
        }
        want("$key comes from our repository", voice.base == base) { voice.base }
        want("$key has a preview that is an address", voice.previewUrl?.startsWith("https://") == true) { voice.previewUrl ?: "none" }
        // An entry that gives a path instead of an address would be resolved
        // against our repository and 404: the catalogue says where the recording
        // is, it does not guess.
        val declared = raw.optJSONObject(key)?.optString("easyvoice_preview", "") ?: ""
        want("$key declares its preview as an address", declared.startsWith("https://")) { declared }
        // The manifest's own numbers are the ones the app will check a download by.
        val m = manifest.getJSONObject(key).getJSONObject("fp16")
        want("$key's model size is the manifest's", model.size == m.getLong("bytes"))
        want("$key's model hash is the manifest's", model.sha256.equals(m.getString("sha256"), ignoreCase = true))
        want("$key's speaker count is the manifest's", voice.speakers.size == if ((manifest.getJSONObject(key).optInt("speakers", 1)) <= 1) 0 else manifest.getJSONObject(key).optInt("speakers", 1))
        // A downloaded voice's marker is its entry, written out and read back.
        val again = PV.parseEntry(entryRoundTrip(voice.entry))
        want("$key's marker reads back", again != null && again.key == key && again.model?.path == model.path &&
            again.config?.sha256 == config.sha256 && again.base == base && again.previewUrl == voice.previewUrl)
    }

    // 2. THE LIST A SCREEN SHOWS: everything speakable, nothing else, in order.
    val voices = PV.parseCatalog(assetText)
    // THE ONE VOICE THIS APP STILL CANNOT SPEAK, BY NAME (2026-12-26). Hebrew left this list when its frontend
    // landed (Nakdimon.kt + HebrewRules.kt, phoneme_type "hebrew"); Japanese needs OpenJTalk and its dictionary
    // and Thai needs TLTK's tone digits, neither of which this tree has. The invariant is the one that matters:
    // every entry in the asset is either offered or named here, so a voice cannot go missing in silence.
    val unspeakable = listOf("ja_JP-hi_fi_captain-medium", "ja_JP-kokoro-medium", "th_TH-tsync2-medium")
    want("every voice in the asset is offered or unspeakable", voices.size + unspeakable.size == raw.length()) {
        "${voices.size} offered + ${unspeakable.size} unspeakable, ${raw.length()} in the asset"
    }
    for (key in unspeakable) want("$key is not offered", voices.none { it.key == key })
    want("the list is sorted by key", voices.map { it.key } == voices.map { it.key }.sorted())
    want("no voice is offered twice", voices.map { it.key }.toSet().size == voices.size)

    // 3. THE PREVIEW OF ONE SPEAKER: rhasspy publishes one recording per speaker,
    //    and the app builds every speaker's address from the voice's own.
    val many = voices.firstOrNull { it.key == "af_ZA-google-medium" }
    want("a voice of nine speakers is in the list", many != null)
    if (many != null) {
        want("it has nine speakers", many.speakers.size == 9) { many.speakers.size.toString() }
        val last = PV.previewUrlFor(many, 8)
        want("its last speaker's recording is its own", last?.endsWith("/speaker_8.mp3") == true) { last ?: "none" }
        want("its default recording is the voice's", PV.previewUrlFor(many, -1) == many.previewUrl)
    }
    val one = voices.firstOrNull { it.key == "hi_IN-pratham-medium" }
    want("a voice of one speaker is in the list", one != null)
    if (one != null) want("it plays its one recording", PV.previewUrlFor(one, -1) == one.previewUrl)

    // 4. THE SCHEME RULE ON A PREVIEW PATH (2026-12-24). A recording is either an absolute address the catalogue
    //    carries or a path beside the model, from a marker written before 2026-12-23, and the app tells them apart
    //    by the string's own scheme rather than by how it starts. Three cases, each its own check, so a break in
    //    one is reported as that one and not as "the preview is wrong":
    //      https        an address, used as it is
    //      http         NOT an address here, so it is a path and is joined onto the base
    //      a bare path  the same, joined onto the base - never null, never the raw string
    fun voiceWith(preview: String?) = PV.Voice(
        "k", "n", "q", "hin", "piper", "English", "Hindi", "India", 1,
        emptyList(), voices.first().entry, base, preview)
    val httpsPreview = "https://example.test/a.mp3"
    val httpPreview = "http://example.test/a.mp3"
    val barePreview = "previews/a.mp3"
    val vHttps = voiceWith(httpsPreview)
    val vHttp = voiceWith(httpPreview)
    val vBare = voiceWith(barePreview)
    want("an https recording is used as it is", vHttps.previewUrl == httpsPreview) { vHttps.previewUrl ?: "none" }
    want("an http recording is treated as a path, not an address", vHttp.previewUrl == vHttp.url(httpPreview)) { vHttp.previewUrl ?: "none" }
    want("a bare path is joined onto the base", vBare.previewUrl == vBare.url(barePreview)) { vBare.previewUrl ?: "none" }
    want("no preview path means no recording", voiceWith(null).previewUrl == null) { voiceWith(null).previewUrl ?: "none" }

    if (faults.isEmpty()) {
        println("ok: ${raw.length()} entries parsed, ${voices.size} offered, $checks checks")
        return
    }
    println("FAIL: ${faults.size} of $checks checks")
    for (f in faults.take(30)) println("  " + f)
    kotlin.system.exitProcess(1)
}
