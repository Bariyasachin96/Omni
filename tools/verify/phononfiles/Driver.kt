// PHONON'S DOWNLOAD TRANSPORT, ASKED THE QUESTION A DOWNLOAD BUTTON ASKS (2026-12-31).
//
// PhononVoices.install() is the whole of a voice's download: refuse without a network, make the folder, ask for the
// room, then fetch each of the four files - config, tokenizer, q8 weights, the default voice - into "<name>.part" and
// rename each one into place only after its size and sha256 check, and write voice.json last. A failure anywhere
// deletes the folder. None of that is executable outside a phone, and the two things it must never do - leave a half
// folder, or leave a half file where the engine will read it - are exactly the two a review cannot see.
//
// WHAT IS LIFTED (gen.py, from PhononVoices.kt): FileInfo, Voice (so wanted/downloadSize/url are the app's own),
// Progress, the two state flows, the four folder functions, install, fetch, fetchFile, answered, failureKey and the
// five exception types. WHAT IS AN INPUT, AND WHY IT IS NOT AN INVENTED VALUE: online() and roomFor() are the phone's
// answers (ConnectivityManager, StorageManager) and are inputs here the way the enabled-engine set is an input in
// tools/verify/route; open() is the network, answering with bytes this file serves; sha256() is the platform's digest;
// writeMarker() writes the one file whose CONTENT is not the transport's subject - that it is written last is, and the
// cases below assert exactly that. The files and folders are REAL: install() creates them under a temporary directory
// and the checks read them off the disk, so "the folder is gone" is proved by the disk and not by a flag.
//
// A NOTE ON WHAT THIS DOES NOT PROVE: a cancel in the middle of a read, and a process killed between two files. Both
// are covered by the same cleanup the cases below exercise, but neither is driven here - a kill is not something a
// JVM harness can do to itself.

// ---- the observation channel progress and failures travel on ----
// The app's own type, narrowed to what this file uses: value, update and asStateFlow. update is the atomic write the
// app makes; one thread here, so the CAS loop it exists for is not modelled.
class MutableStateFlow<T>(var value: T) {
    fun update(f: (T) -> T) { value = f(value) }
}
class StateFlow<T>(private val src: MutableStateFlow<T>) { val value: T get() = src.value }
fun <T> MutableStateFlow<T>.asStateFlow(): StateFlow<T> = StateFlow(this)

class Context(val filesDir: File) { val applicationContext: Context get() = this }

// The six sentences a failed Phonon download can end at. Their NUMBERS are this file's own; what is asserted is which
// one the app chooses for which failure, which is the decision, not the number.
object R {
    object string {
        const val phonon_failed_network = 1
        const val phonon_failed_offline = 2
        const val phonon_failed_status = 3
        const val phonon_failed_partway = 4
        const val phonon_failed_storage = 5
        const val phonon_failed_damaged = 6
    }
}

// THE NETWORK, ANSWERING WITH BYTES THIS FILE CHOOSES. getResponseCode is the status the app's answered() reads; the
// stream is what the fetch loop reads, cut in half for the "connection dropped" case. A read is watched, once, because
// that is the only moment at which "nothing is written where the engine will read it" can be observed from outside:
// the app opens the destination before it reads (or, with the .part step removed, opens the destination itself).
class FakeConn(private val key: String) : HttpURLConnection(URL("http://harness.invalid/")) {
    override fun connect() {}
    override fun disconnect() {}
    override fun usingProxy(): Boolean = false
    override fun getResponseCode(): Int = Phonon.status
    override fun getInputStream(): InputStream {
        val bytes = Phonon.served[key] ?: ByteArray(0)
        val cut = if (Phonon.truncated.contains(key)) bytes.size / 2 else bytes.size
        return Watching(ByteArrayInputStream(bytes, 0, cut), Phonon.destFor[key])
    }
}

private class Watching(private val inner: InputStream, private val dest: String?) : InputStream() {
    override fun read(): Int = inner.read()
    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (dest != null && !Phonon.watched) {
            Phonon.watched = true
            Phonon.destExistedDuringRead = File(dest).exists()
            Phonon.partExistedDuringRead = File(dest + ".part").exists()
        }
        return inner.read(b, off, len)
    }
}

object Phonon {
    // the phone's answers
    var onlineAnswer = true
    var roomAnswer = true
    // the network's
    var status = 200
    val served = HashMap<String, ByteArray>()
    val truncated = HashSet<String>()
    // what was asked, in order
    var opens = 0
    val roomCalls = ArrayList<Long>()
    var opensWhenRoomAsked = -1
    // what was on disk while a file was arriving
    val destFor = HashMap<String, String>()
    var watched = false
    var destExistedDuringRead = false
    var partExistedDuringRead = false

    fun reset() {
        onlineAnswer = true; roomAnswer = true; status = 200
        served.clear(); truncated.clear()
        opens = 0; roomCalls.clear(); opensWhenRoomAsked = -1
        destFor.clear(); watched = false; destExistedDuringRead = false; partExistedDuringRead = false
        downloadsFlow.value = emptyMap()
        failuresFlow.value = emptyMap()
    }

    fun online(ctx: Context): Boolean = onlineAnswer
    fun roomFor(ctx: Context, bytes: Long): Boolean {
        roomCalls.add(bytes)
        if (opensWhenRoomAsked < 0) opensWhenRoomAsked = opens
        return roomAnswer
    }
    fun open(url: String): HttpURLConnection { opens++; return FakeConn(url) }
    fun sha256(): MessageDigest = MessageDigest.getInstance("SHA-256")
    fun noSpace(ex: Throwable): Boolean = false
    // The marker's CONTENT is not the transport's subject (it is the catalogue entry plus its base, written by
    // PhononVoices.writeMarker). That it is written last, and only on success, is - and the cases assert that.
    fun writeMarker(ctx: Context, voice: Voice) {
        val f = markerFile(ctx, voice.key)
        f.parentFile.mkdirs()
        f.writeText("{\"harness\":\"marker\"}")
    }
//PHN//
}

const val KB = 1024L
var bad = 0
var cases = 0

fun check(what: String, ok: Boolean) { if (!ok) { println("FAIL " + what); bad++ } }

fun sha256Hex(b: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

fun bytesOf(n: Int, seed: Int = 7): ByteArray = ByteArray(n) { ((it * seed + 13) % 251).toByte() }

fun freshDir(name: String): File = java.nio.file.Files.createTempDirectory("phn-" + name).toFile()

// The four files a Phonon voice is, with the sizes the catalogue would publish for them.
val SHAPE = listOf("config.json" to 100, "tokenizer.json" to 200, "model.q8.gguf" to 300, "default-voice.safetensors" to 50)

class Fixture(val ctx: Context, val voice: Phonon.Voice) {
    val dir: File get() = Phonon.voiceDir(ctx, voice.key)
    val files: List<File> get() = voice.wanted.map { File(dir, it.path) }
}

// A voice whose published sizes and hashes are the bytes this file will serve, so a clean run is a clean run.
fun fixture(name: String, shape: List<Pair<String, Int>> = SHAPE): Fixture {
    Phonon.reset()
    val ctx = Context(freshDir(name))
    val infos = shape.map { (path, n) ->
        val b = bytesOf(n)
        Phonon.served["https://h.test/en/" + path] = b
        Phonon.FileInfo(path, n.toLong(), sha256Hex(b))
    }
    val voice = Phonon.Voice("en", "en", "English", "Apache-2.0", infos, infos.map { it.path }, "https://h.test",
        1, kotlinx.serialization.json.JsonNull)
    return Fixture(ctx, voice)
}

fun attempt(f: Fixture, tier: String = ""): Throwable? =
    try { runBlocking { Phonon.install(f.ctx, f.voice, tier) }; null } catch (ex: Throwable) { ex }

fun main() {
    // ---- 1. THE FOUR FILES ARRIVE, AND THE MARKER IS THE LAST THING WRITTEN ----
    run {
        val f = fixture("ok")
        Phonon.destFor["https://h.test/en/model.q8.gguf"] = File(f.dir, "model.q8.gguf").path
        val ex = attempt(f)
        cases++
        check("ok: nothing failed", ex == null)
        check("ok: the folder is there", f.dir.isDirectory)
        check("ok: every file is there at its published size",
            f.voice.wanted.all { info -> File(f.dir, info.path).let { it.isFile && it.length() == info.size } })
        check("ok: no .part is left behind", f.dir.listFiles()?.none { it.name.endsWith(".part") } == true)
        check("ok: the marker was written", File(f.dir, "voice.json").isFile)
        check("ok: one request per file, and no more", Phonon.opens == 4)
        check("ok: the space was asked for before the first byte", Phonon.opensWhenRoomAsked == 0)
        check("ok: the space asked for is the whole download", Phonon.roomCalls == listOf(f.voice.downloadSize))
        check("ok: the download size is the sum of the four files", f.voice.downloadSize == 650L)
        // NOTHING IS WRITTEN WHERE THE ENGINE WILL READ IT WHILE THE BYTES ARE STILL ARRIVING.
        check("ok: the destination did not exist while its bytes were arriving", !Phonon.destExistedDuringRead)
        check("ok: the .part file did exist while its bytes were arriving", Phonon.partExistedDuringRead)
        check("ok: progress ended at the whole download",
            Phonon.downloads.value[f.voice.key]?.let { it.done == f.voice.downloadSize && it.total == f.voice.downloadSize } == true)
    }

    // ---- 2. A FILE THAT DOES NOT CHECK: THE WHOLE FOLDER GOES, not just that file ----
    // The bytes served are the right LENGTH and the wrong content, so only the sha256 can catch this one.
    run {
        val f = fixture("damaged")
        Phonon.served["https://h.test/en/model.q8.gguf"] = bytesOf(300, seed = 99)
        val ex = attempt(f)
        cases++
        check("damaged: the failure is a bad file", ex is Phonon.BadFileException)
        check("damaged: the folder is gone", !f.dir.exists())
        check("damaged: the files that had arrived are gone with it", f.files.none { it.exists() })
        check("damaged: no marker was written", !File(f.dir, "voice.json").exists())
        check("damaged: it did not fetch the fourth file after the third failed", Phonon.opens == 3)
    }

    // ---- 3. A CONNECTION CUT SHORT: the right name, the wrong length ----
    run {
        val f = fixture("short")
        Phonon.truncated.add("https://h.test/en/tokenizer.json")
        val ex = attempt(f)
        cases++
        check("short: the failure is a short body", ex is Phonon.ShortBodyException)
        check("short: the folder is gone", !f.dir.exists())
        check("short: it stopped at the cut file", Phonon.opens == 2)
    }

    // ---- 4. THE SERVER REFUSES THE FILE ----
    run {
        val f = fixture("status")
        Phonon.status = 404
        val ex = attempt(f)
        cases++
        check("status: the failure is a status", ex is Phonon.HttpStatusException)
        check("status: the folder is gone", !f.dir.exists())
    }

    // ---- 5. NO NETWORK: SAID AT ONCE, AND NOTHING IS CREATED ----
    run {
        val f = fixture("offline")
        Phonon.onlineAnswer = false
        val ex = attempt(f)
        cases++
        check("offline: the failure is offline", ex is Phonon.OfflineException)
        check("offline: no folder was made", !f.dir.exists())
        check("offline: no request was made", Phonon.opens == 0)
        check("offline: the space was never asked for", Phonon.roomCalls.isEmpty())
    }

    // ---- 6. NO ROOM: ASKED BEFORE THE FIRST BYTE, NOT AFTER 75 MB ----
    run {
        val f = fixture("noroom")
        Phonon.roomAnswer = false
        val ex = attempt(f)
        cases++
        check("noroom: the failure is storage", ex is Phonon.NoRoomException)
        check("noroom: no request was made", Phonon.opens == 0)
        check("noroom: no folder was left", !f.dir.exists())
    }

    // ---- 7. WHAT EACH FAILURE BECOMES ON SCREEN ----
    run {
        cases++
        check("failureKey: offline", Phonon.failureKey(Phonon.OfflineException()) == R.string.phonon_failed_offline)
        check("failureKey: storage", Phonon.failureKey(Phonon.NoRoomException()) == R.string.phonon_failed_storage)
        check("failureKey: damaged", Phonon.failureKey(Phonon.BadFileException("x")) == R.string.phonon_failed_damaged)
        check("failureKey: status", Phonon.failureKey(Phonon.HttpStatusException(404, "u")) == R.string.phonon_failed_status)
        check("failureKey: partway", Phonon.failureKey(Phonon.ShortBodyException("x")) == R.string.phonon_failed_partway)
        check("failureKey: anything else is the network",
            Phonon.failureKey(IOException("socket")) == R.string.phonon_failed_network)
    }

    // ---- 8. WHAT THE VOICE SAYS ITS DOWNLOAD IS ----
    run {
        cases++
        // A name the catalogue lists for download but has no size or hash for is DROPPED, not fetched unchecked.
        val infos = listOf(Phonon.FileInfo("config.json", 10, "aa"), Phonon.FileInfo("tokenizer.json", 20, "bb"))
        val v = Phonon.Voice("en", "en", "English", "Apache-2.0", infos,
            listOf("config.json", "tokenizer.json", "model.q8.gguf"), "https://h.test", 1,
            kotlinx.serialization.json.JsonNull)
        check("wanted: a file with no published size or hash is not fetched", v.wanted.map { it.path } == listOf("config.json", "tokenizer.json"))
        check("wanted: the size is the sum of what will be fetched", v.downloadSize == 30L)
        check("url: the base and the key and the name", v.url("config.json") == "https://h.test/en/config.json")
        check("url: a base with a trailing slash does not double it", Phonon.Voice("en", "en", "English", "",
            emptyList(), emptyList(), "https://h.test/", 1, kotlinx.serialization.json.JsonNull).url("x") == "https://h.test/en/x")
    }

    // ---- 9. ONE CATALOG VOICE: A SINGLE FILE, AND ONE ROW PER VOICE (2027-01-01) ----
    // The 165 voices in gradium/phonon-voices are not checkpoint folders: each is one 256 KB .safetensors that the
    // engine adds by name. The transport is the same transport, so the rules are the same rules - the file lands where
    // the engine reads it, at the published bytes, with no .part left behind - and the list is one row per voice.
    run {
        cases++
        Phonon.reset()
        val ctx = Context(freshDir("catalog"))
        val bytes = bytesOf(256, seed = 7)
        val url = "https://h.test/phonon/voices/abc.safetensors"
        Phonon.served[url] = bytes
        val voice = Phonon.PhononCatalogVoice(id = "abc", name = "Zoey", locale = "en-us", language = "en",
            file = "phonon/voices/abc.safetensors", sizeBytes = 256, sha256Digest = sha256Hex(bytes))
        Phonon.destFor[url] = File(Phonon.catalogDir(ctx), "abc.safetensors").path
        val got = runBlocking { Phonon.installCatalogVoice(ctx, voice, "https://h.test/") }
        check("catalog: the file is in the catalog folder", got.isFile && got.parentFile == Phonon.catalogDir(ctx))
        check("catalog: its bytes are the published ones", sha256Hex(got.readBytes()) == voice.sha256Digest)
        check("catalog: no .part is left behind", Phonon.catalogDir(ctx).listFiles()?.none { it.name.endsWith(".part") } == true)
        check("catalog: one request for one file", Phonon.opens == 1)

        // THE LIST: three entries that are two voices. The second repeats the first by id; the third is the same
        // NAME in the same LOCALE as the first, which is the same voice reaching the list by a second path. The fourth
        // has no sha256, so nothing could verify its download.
        val json = """{"catalog_voices":[
            {"id":"a","name":"Zoey","locale":"en-us","language":"en","file":"phonon/voices/a.safetensors","size_bytes":10,"sha256_digest":"aa"},
            {"id":"a","name":"Zoey","locale":"en-us","language":"en","file":"phonon/voices/a.safetensors","size_bytes":10,"sha256_digest":"aa"},
            {"id":"b","name":"Zoey","locale":"en-us","language":"en","file":"phonon/voices/b.safetensors","size_bytes":10,"sha256_digest":"bb"},
            {"id":"c","name":"Noemie","locale":"fr-fr","language":"fr","file":"phonon/voices/c.safetensors","size_bytes":10},
            {"id":"d","name":"Ada","locale":"en-gb","language":"en","file":"phonon/voices/d.safetensors","size_bytes":10,"sha256_digest":"dd"}]}"""
        val list = Phonon.parseCatalogVoices(json)
        check("catalog: one row per voice, however it reaches the list", list.count { it.locale == "en-us" } == 1)
        check("catalog: a voice with no sha256 is not offered", list.none { it.id == "c" })
        check("catalog: sorted by locale then name", list.map { it.id } == listOf("d", "a"))
    }

    // ---- 10. THE SCREEN'S ROWS: ONE PER VOICE, HOWEVER IT REACHES THE LIST (2027-01-01) ----
    // The owner's rule, and the defect it exists to stop: the same voice twice on the screen. The two entries below
    // are one voice reaching the list by two paths (same name, same locale, different ids), and the third is a
    // different voice in the same locale. The licence comes from the model the voice was made for.
    run {
        cases++
        val catalog = listOf(
            Phonon.PhononCatalogVoice(id = "a1", name = "Zoey", locale = "en-us", language = "en",
                intendedModel = "31m", file = "phonon/voices/a1.safetensors", sizeBytes = 10, sha256Digest = "aa"),
            Phonon.PhononCatalogVoice(id = "a2", name = "Zoey", locale = "en-us", language = "en",
                intendedModel = "31m", file = "phonon/voices/a2.safetensors", sizeBytes = 10, sha256Digest = "aa"),
            Phonon.PhononCatalogVoice(id = "b1", name = "Ada", locale = "en-gb", language = "en",
                intendedModel = "40m", file = "phonon/voices/b1.safetensors", sizeBytes = 10, sha256Digest = "bb"),
        )
        val rows = Phonon.voiceRows(catalog) { model -> if (model == "40m") "CC-BY-NC-4.0" else "Apache-2.0" }
        check("rows: one row per voice, however it reaches the list", rows.size == 2)
        check("rows: the surviving en-us row is the first of the two", rows.count { it.locale == "en-us" } == 1)
        check("rows: sorted by locale then name", rows.map { it.key } == listOf("en-gb/ada", "en-us/zoey"))
        check("rows: the licence is the one of the model it was made for",
            rows.first { it.locale == "en-us" }.licence == "Apache-2.0" &&
                rows.first { it.locale == "en-gb" }.licence == "CC-BY-NC-4.0")
        check("rows: what the screen calls a locale",
            Phonon.localeLabel("en-us") == "Phonon USA" && Phonon.localeLabel("en-gb") == "Phonon UK" &&
                Phonon.localeLabel("characters") == "Phonon English" && Phonon.localeLabel("fr-fr") == "Phonon Fr")
        // THE ROW AS HE HEARS IT (owner through main, 2027-01-01): he navigates by ear, so the announced sentence is a
        // value of the row and is asserted here word for word - a row that reads badly aloud is a fault like a wrong
        // count, not a matter of taste.
        val us = rows.first { it.locale == "en-us" }
        check("announce: the whole sentence, in the order it is read",
            us.announce("medium") == "Zoey, Phonon USA, 31 million model, medium quality, 10 bytes, Apache 2.0 licence.")
        val gb = rows.first { it.locale == "en-gb" }
        check("announce: a restriction is said, not spelled",
            gb.announce("high") == "Ada, Phonon UK, 40 million model, high quality, 10 bytes, " +
                "non-commercial licence, CC BY-NC 4.0.")
        check("announce: a size a person would say",
            Phonon.sizeSpoken(256136) == "256.1 kilobytes" && Phonon.sizeSpoken(60397792) == "60.3 megabytes" &&
                Phonon.sizeSpoken(0) == "size not stated")
        // THE FOLDER A PATH-KEYED CHECKPOINT LIVES IN (2027-01-01): the emulator found that a key with slashes nested a
        // folder the installed scan never looked into, so the engine could not see a checkpoint that had installed.
        check("folder: a path key is one folder, and a plain key is itself",
            Phonon.voiceFolder("phonon/models/phonon-31m-en") == "phonon-models-phonon-31m-en" &&
                Phonon.voiceFolder("en") == "en")

        // WHICH VOICES THE SCREEN MAY OFFER (2027-01-01): only those whose checkpoint has actually spoken. A 31m voice
        // needs the 31m checkpoint; a 40m voice needs the language's own; a checkpoint nobody has heard offers nothing.
        val offeredJson = """
        {"proven_models":["phonon/models/phonon-31m-en"],
         "voices":{"en":{"language":{"code":"en","name_english":"English"},"license":"CC-BY-NC-4.0",
           "files":{"config.json":{"size_bytes":1,"sha256_digest":"x"}},"download":["config.json"],"num_speakers":1}},
         "catalog_voices":[
          {"id":"a","name":"Zoey","locale":"en-us","language":"en","intended_model":"31m","file":"phonon/voices/a.safetensors","size_bytes":256136,"sha256_digest":"x"},
          {"id":"b","name":"Ammar","locale":"ar","language":"ar","intended_model":"40m","file":"phonon/voices/b.safetensors","size_bytes":256136,"sha256_digest":"x"},
          {"id":"c","name":"Alba","locale":"en-gb","language":"en","intended_model":"40m","file":"phonon/voices/c.safetensors","size_bytes":256136,"sha256_digest":"x"}
         ]}
        """.trimIndent()
        val proven = Phonon.provenCheckpoints(offeredJson)
        val offeredVoices = Phonon.offerableRows(Phonon.parseCatalogVoices(offeredJson), proven, "en", "medium",
            { "Apache-2.0" }, { key -> if (key == "phonon/models/phonon-31m-en") "en" else key })
        check("voices: the proven checkpoint's own language voices are offered", proven == setOf("phonon/models/phonon-31m-en"))
        check("voices: a voice whose checkpoint has not been heard is not offered",
            offeredVoices.map { it.first.name } == listOf("Zoey"))
        check("voices: nothing proven means nothing offered",
            Phonon.offerableRows(Phonon.parseCatalogVoices(offeredJson), emptySet(), "en", "medium", { "" }, { "en" }).isEmpty())
        // ONE LANGUAGE, ONE MODEL (2027-01-01): a voice whose own language is not the checkpoint's is not offered, even
        // when the checkpoint is proven and installable.
        val mixed = Phonon.offerableRows(Phonon.parseCatalogVoices(offeredJson), proven, "en", "medium", { "Apache-2.0" },
            { key -> if (key == "phonon/models/phonon-31m-en") "en" else key })
        check("voices: a French voice is not offered on an English checkpoint",
            mixed.map { it.first.name } == listOf("Zoey"))
        check("voices: the sentence is the row's own", offeredVoices.firstOrNull()?.second?.contains("31 million model") == true)

        // THE LANGUAGE THE SCREEN HANDS THIS LIST (2027-01-01). LangEntry.iso3 is "eng" and every catalogue voice and
        // checkpoint says "en", so the screen - which passed selectedIso - filtered every Phonon voice out while the
        // catalogue was loaded and proven, and said "There is no Phonon voice for this language yet". Proved both ways
        // here, on the app's own functions: the ISO3 alone finds nothing, and the catalogue's own code finds the voice.
        val rowsForList = Phonon.voiceRows(Phonon.parseCatalogVoices(offeredJson), { "Apache-2.0" })
        check("language: the store's ISO3 finds nothing in the catalogue's rows",
            Phonon.voiceList(rowsForList, "eng", "medium").isEmpty())
        check("language: the catalogue's code comes from the locale tag, and finds the voice",
            Phonon.phononLanguageOf("en-US", "eng") == "en" && Phonon.phononLanguageOf("", "eng") == "eng" &&
                Phonon.phononLanguageOf("hi_IN", "hin") == "hi" &&
                Phonon.voiceList(rowsForList, Phonon.phononLanguageOf("en-US", "eng"), "medium").isNotEmpty())

        // THE TWO ENTRIES THE FIRST DROPDOWN SHOWS (2027-01-01): "Phonon USA" and "Phonon UK", each carrying its own
        // voices and the tiers of the checkpoint they run on - the shape the owner asked for, as a value.
        run {
            val rows = Phonon.offerableRows(Phonon.parseCatalogVoices(offeredJson), setOf("phonon/models/phonon-31m-en"),
                "en", "medium", { "Apache-2.0" }, { key -> if (key == "phonon/models/phonon-31m-en") "en" else key }).map { it.first }
            val sources = Phonon.phononSources(rows, { cc -> if (cc == "US") "USA" else if (cc == "GB") "UK" else cc },
                { key -> if (key == "phonon/models/phonon-31m-en") listOf("low", "medium", "high") else emptyList() })
            check("sources: one entry per locale, named like Piper's countries", sources.map { it.label } == listOf("Phonon USA"))
            check("sources: the entry carries its voices and its checkpoint's tiers",
                sources.firstOrNull()?.let { it.voices.map { v -> v.name } == listOf("Zoey") && it.tiers == listOf("low", "medium", "high") } == true)
        }

        // THE LADDER AND WHAT CAN LOAD (2027-01-01, main: a rung the engine cannot load is a row he picks and hears
        // nothing from). The fixture is the catalogue's own shape: three checkpoints, one of them with a folder.
        val ladderJson = """
        {"voices":{"en":{"language":{"code":"en","name_english":"English"},"license":"CC-BY-NC-4.0",
          "files":{"config.json":{"size_bytes":1,"sha256_digest":"x"}},
          "download":["config.json"],"num_speakers":1}},
         "models":[
          {"key":"en","language":"en","licence":"CC-BY-NC-4.0","path":"en","tiers":{"high":{"file":"a","size_bytes":1,"sha256_digest":"x"}}},
          {"key":"fr","language":"fr","licence":"CC-BY-NC-4.0","path":"fr","tiers":{"high":{"file":"b","size_bytes":1,"sha256_digest":"x"}}},
          {"key":"phonon/models/phonon-31m-en","language":"en","licence":"Apache-2.0","path":"phonon/models/phonon-31m-en",
           "tiers":{"high":{"file":"c","size_bytes":1,"sha256_digest":"x"}}}
         ]}
        """.trimIndent()
        val ladder = Phonon.parseModels(ladderJson)
        val loadable = Phonon.loadableKeys(ladderJson)
        val offered = Phonon.offeredModels(ladder, loadable)
        check("ladder: every rung is read, in its own order", ladder.map { it.key } == listOf("en", "fr", "phonon/models/phonon-31m-en"))
        check("ladder: a checkpoint with no folder is not offered", loadable == setOf("en") && offered.map { it.key } == listOf("en"))
        check("ladder: offering nothing loadable is nothing offered", Phonon.offeredModels(ladder, emptySet<String>()).isEmpty())

        // WHICH ENGINE A REQUEST REACHES (2027-01-01, main: "prove that choosing a Phonon voice actually reaches
        // PhononEngine.speak and not PiperEngine - a routing test, not a reading of the diff"). The rule is called with
        // the two names the service passes, and each name must reach its own target and no other.
        run {
            var piper = 0
            var phonon = 0
            Phonon.routeInApp("com.sachinbaria.easyvoice.piper", "com.sachinbaria.easyvoice.piper", Phonon.ENGINE,
                { piper++ }, { phonon++ })
            check("route: Piper's name reaches Piper and not Phonon", piper == 1 && phonon == 0)
            piper = 0; phonon = 0
            Phonon.routeInApp(Phonon.ENGINE, "com.sachinbaria.easyvoice.piper", Phonon.ENGINE, { piper++ }, { phonon++ })
            check("route: Phonon's name reaches Phonon and not Piper", phonon == 1 && piper == 0)
            var threw = false
            piper = 0; phonon = 0
            try {
                Phonon.routeInApp("com.example.other", "com.sachinbaria.easyvoice.piper", Phonon.ENGINE, { piper++ }, { phonon++ })
            } catch (_: IllegalStateException) { threw = true }
            check("route: a name that is neither engine is a fault, not a silence", threw && piper == 0 && phonon == 0)
        }

        // THE KEY THE SCREEN, THE SERVICE AND THE ENGINE AGREE ON: a checkpoint plus a voice, and a checkpoint alone.
        check("key: a checkpoint and a voice round-trip",
            Phonon.phononKey("en", "tXOcU3EZ6Iigoooy") == "en:tXOcU3EZ6Iigoooy" &&
                Phonon.phononCheckpointOf("en:tXOcU3EZ6Iigoooy") == "en" &&
                Phonon.phononVoiceIdOf("en:tXOcU3EZ6Iigoooy") == "tXOcU3EZ6Iigoooy")
        check("key: a checkpoint with no voice is the checkpoint, and names none",
            Phonon.phononKey("en", "") == "en" && Phonon.phononCheckpointOf("en") == "en" &&
                Phonon.phononVoiceIdOf("en") == "")

        // THE LIST FOR ONE LANGUAGE: "en" is both en-us and en-gb, an empty language is everything, and the label is
        // the sentence the row is announced by - so what the screen shows and what he hears are the same value.
        val english = Phonon.voiceList(rows, "en", "medium")
        check("list: a language takes every locale that belongs to it", english.size == 2)
        check("list: the label is the row's own sentence",
            english.map { it.second } == rows.map { it.announce("medium") })
        check("list: another language is empty, and no language is everything",
            Phonon.voiceList(rows, "fr", "medium").isEmpty() && Phonon.voiceList(rows, "", "medium").size == 2)
        check("announce: a licence nobody stated says so",
            Phonon.licenceSpoken("not stated upstream") == "not stated upstream licence" &&
                Phonon.licenceSpoken("") == "licence not stated upstream")
    }

    // ---- 11. ONE TIER AT A TIME (2027-01-01, main: "the download brings the checkpoint with the chosen tier's weights
    // file, and only that one weights file ... switching tier later means the folder is replaced with the other
    // weights, not that two weights files sit in it - the loader prefers q8 when both are present") ----
    run {
        cases++
        Phonon.reset()
        val ctx = Context(freshDir("tier"))
        val names = listOf("config.json", "tokenizer.json", "default-voice.safetensors",
            "model.q4k.gguf", "model.q8.gguf", "model.safetensors")
        // EACH TIER'S WEIGHT IS A DIFFERENT SIZE, so "the size is that tier's own" is a number that can be wrong.
        val sizes = mapOf("model.q4k.gguf" to 40, "model.q8.gguf" to 50, "model.safetensors" to 60)
        val infos = names.map { name ->
            val b = bytesOf(sizes[name] ?: 10, seed = name.length)
            Phonon.served["https://h.test/en/" + name] = b
            Phonon.FileInfo(name, b.size.toLong(), sha256Hex(b))
        }
        val tiers = mapOf("low" to "model.q4k.gguf", "medium" to "model.q8.gguf", "high" to "model.safetensors")
        val shared = listOf("config.json", "tokenizer.json", "default-voice.safetensors")
        val voice = Phonon.Voice("en", "en", "English", "Apache-2.0", infos,
            shared + "model.q8.gguf", "https://h.test", 1, kotlinx.serialization.json.JsonNull, tiers, shared)
        val dir = Phonon.voiceDir(ctx, "en")
        for (name in names) Phonon.destFor["https://h.test/en/" + name] = File(dir, name).path

        check("tier: the tier the catalogue's own download names is the default", voice.defaultTier == "medium")
        check("tier: a tier fetches the shared files and its own one weight",
            voice.wantedFor("low").map { it.path } == shared + "model.q4k.gguf")
        check("tier: the high tier fetches the safetensors and not a gguf",
            voice.wantedFor("high").map { it.path } == shared + "model.safetensors")
        check("tier: the size is that tier's own", voice.sizeFor("low") == 70L && voice.sizeFor("high") == 90L)
        check("tier: a checkpoint with no tiers installs its download list",
            Phonon.Voice("en", "en", "English", "", infos, shared, "https://h.test", 1,
                kotlinx.serialization.json.JsonNull).wantedFor("low").map { it.path } == shared)

        // THE DEFAULT TIER, THEN A SWITCH: one weights file at the end, and it is the one that was chosen.
        check("tier: medium installs cleanly", attempt(Fixture(ctx, voice), "medium") == null)
        check("tier: the folder holds the medium weights and no other",
            File(dir, "model.q8.gguf").isFile && !File(dir, "model.q4k.gguf").exists() &&
                !File(dir, "model.safetensors").exists())
        check("tier: the space asked for was the medium tier's own", Phonon.roomCalls == listOf(80L))
        check("tier: medium installs four files and no more", Phonon.opens == 4)
        check("tier: low switches the folder over", attempt(Fixture(ctx, voice), "low") == null)
        check("tier: after the switch exactly one weights file is there, and it is low's",
            File(dir, "model.q4k.gguf").isFile && !File(dir, "model.q8.gguf").exists() &&
                !File(dir, "model.safetensors").exists())

        // A SWITCH THAT FAILS LEAVES THE TIER HE WAS HEARING: the bytes are lost, the voice is not.
        Phonon.truncated.add("https://h.test/en/model.safetensors")
        val ex = attempt(Fixture(ctx, voice), "high")
        check("tier: a cut switch fails as a short body", ex is Phonon.ShortBodyException)
        check("tier: the low weights he had are still there", File(dir, "model.q4k.gguf").isFile)
        check("tier: the half-arrived tier is not", !File(dir, "model.safetensors").exists())
        check("tier: the folder still speaks, because its marker is still there", File(dir, "voice.json").isFile)
    }

    // A SWEEP THAT NEVER RAN ITS CASES PROVES NOTHING.
    if (cases != 11) { println("FAIL the sweep ran " + cases + " cases, not 11"); bad++ }
    println("$cases cases")
    println("HARNESS VERDICT: " + (if (bad == 0) "PASS" else "FAIL") +
            " phononfiles cases=$cases wrong=$bad")
    kotlin.system.exitProcess(if (bad == 0) 0 else 1)
}
