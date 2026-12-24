// THE FIXTURE'S SIDE OF THE HARNESS: a Context that serves the assets, a source directory
// the replaced fetch copies from, and the assertions. Everything the install path itself
// does is PiperEngine.kt's own code, lifted above by gen.py.
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.ZipInputStream
import org.tukaani.xz.XZInputStream

class FakeAssets(val root: File) {
    fun open(name: String): java.io.InputStream = FileInputStream(File(root, name))
}
// The lifted code asks for android.content.Context; this is the whole of what it uses -
// the assets and the files directory - so the install path is the app's own, unchanged.
class Context(val assets: FakeAssets, val filesDir: File)

private var catalogLoaded: Catalog? = null
private var espeakReady = false
private var espeakVoiceSet: String? = null

// The app's logger, printing instead of writing a file: every logging line the install
// path has stays where the app has it.
object EasyVoiceLogger {
    const val TAG = "PiperEngine"
    fun debug(tag: String, message: () -> String) { println("  app log: " + message()) }
    fun error(tag: String, message: String) { println("  app log: " + message) }
    fun info(tag: String, message: String) { println("  app log: " + message) }
}

fun sha256Of(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    FileInputStream(file).use { input ->
        val buffer = ByteArray(1 shl 16)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

// THE NETWORK, REPLACED. fetch() is called with the repository URL; this answers with the
// same path under the fixture's source directory, so the install's own checks (size,
// SHA-256, the .part rename) are what run - only the bytes' journey is different.
var fixtureSources: File = File("/nonexistent")
var fetches = 0
fun localSourceFor(url: String): String {
    fetches++
    // the repository path is everything after the commit segment; the URL has the
    // repository name twice, so the LAST "/espeak-ng/" is the one to cut at
    val path = url.substringAfterLast("/espeak-ng/").substringAfter("/")
    return File(fixtureSources, path).absolutePath
}

var failures = 0
fun check(ok: Boolean, what: String) {
    if (ok) println("  ok    " + what) else { println("  FAIL  " + what); failures++ }
}

fun coreEntries(coreAsset: File): List<Triple<String, String, Long>> {
    val out = ArrayList<Triple<String, String, Long>>()
    XZInputStream(FileInputStream(coreAsset).buffered()).buffered(1 shl 16).use { xz ->
        ZipInputStream(xz).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.isDirectory) continue
                val bytes = zip.readBytes()
                val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
                out.add(Triple(entry.name, sha, bytes.size.toLong()))
            }
        }
    }
    return out
}

fun main(args: Array<String>) {
    val assets = File(args[0])
    val sources = File(args[1])
    val files = File(args[2])
    fixtureSources = sources
    files.deleteRecursively(); files.mkdirs()
    val ctx = Context(FakeAssets(assets), files)

    println("== the core unpacks as the archive holds it")
    val ready = ensureEspeak(ctx)
    check(ready, "ensureEspeak answered true")
    val dir = espeakDir(ctx)
    var unpacked = 0
    for ((name, sha, size) in coreEntries(File(assets, CORE_ASSET))) {
        val f = File(dir, name)
        check(f.isFile && f.length() == size && sha256Of(f) == sha, "core entry " + name + " is there with the archive's bytes")
        unpacked++
    }
    check(unpacked > 0, "the core archive had entries to check (" + unpacked + ")")
    check(File(dir, "version").readText().trim() == File(assets, DATA_VERSION_ASSET).readText().trim(),
        "the version stamp holds the asset's version")
    check(tablesHere(dir), "the four tables are where eSpeak looks for them")

    println("== a language's files land where eSpeak looks, with the catalogue's bytes")
    val cat = catalog(ctx)
    val one = cat.languages.values.firstOrNull { it.code.lowercase() != SHARED_LANGUAGE && it.sources.isNotEmpty() }
        ?: cat.languages.values.firstOrNull { it.sources.isNotEmpty() }
    if (one == null) { println("  FAIL  the catalogue has no language with sources"); failures++ }
    else {
        val before = fetches
        // THE INSTALL ANSWERS WITH A REASON, NOT A BOOLEAN (2026-12-24): null when the language is
        // ready, and which half failed when it is not (PiperEngine.SetupFailure). A failure here says
        // which half, instead of "answered false".
        val installed = fetchLanguage(ctx, dir, one, cat) ?: compileLanguage(dir, one)
        check(installed == null, "fetchLanguage + compileLanguage (" + one.code + ") answered ready" +
            (installed?.let { " (" + it.label() + ")" } ?: ""))
        val langFile = File(dir, one.langFile)
        val langNeed = cat.files[one.langFile]
        check(langNeed != null && langFile.isFile && langFile.length() == langNeed.size && sha256Of(langFile) == langNeed.sha256,
            "the language file is at " + one.langFile + " with the catalogue's SHA-256 and size")
        for (path in one.sources) {
            val local = File(File(dir, "dictsource"), path.substringAfterLast('/'))
            val need = cat.files[path]
            check(need != null && local.isFile && local.length() == need.size && sha256Of(local) == need.sha256,
                "the source " + path.substringAfterLast('/') + " is in dictsource/ with the catalogue's bytes")
        }
        check(fetches > before, "the install fetched what was missing (" + (fetches - before) + " files)")
        // ready() also wants the compiled dictionary of the catalogue's size, and this
        // harness does not compile one (espeaktree.sh does). So the marker rule is checked
        // for a language with no dictionary, and the compile's half is left where it is.
        if (one.dict == "-") check(ready(dir, one), "the language now reads as ready")
        else println("  note  ready() also needs the compiled dictionary, which espeaktree.sh proves; not asserted here")

        println("== a second install of the same language fetches nothing")
        val again = fetches
        val second = fetchLanguage(ctx, dir, one, cat) ?: compileLanguage(dir, one)
        check(second == null, "fetchLanguage + compileLanguage (" + one.code + ") answered ready the second time" +
            (second?.let { " (" + it.label() + ")" } ?: ""))
        check(fetches == again, "nothing was fetched again (" + (fetches - again) + " files)")

        println("== a language that fails takes only its own sources with it")
        // ONE LANGUAGE'S FAILURE IS NOT ANOTHER LANGUAGE'S (2026-12-24). Both halves used to call
        // sources.deleteRecursively() on the whole dictsource directory, so a single failed fetch left every
        // other language unable to compile - a multi-language outage out of one error. The app now calls
        // deleteOwnSources(dir, one). This proves it by failing a REAL fetch for a language the catalogue
        // cannot serve, and then looking for the other language's files.
        //
        // The failure is the real one: `zz_rules` has no catalogue entry, so fetchLanguage throws
        // SetupReason(CATALOGUE) from the same line every missing entry throws from, and the catch that
        // cleans up is the catch that used to empty the directory.
        val broken = LanguageData("zz", one.langFile, "zz", "", 0L, listOf("dictsource/zz_rules"))
        val survivor = File(File(dir, "dictsource"), one.sources.first().substringAfterLast('/'))
        survivor.parentFile?.mkdirs()
        survivor.writeText("a file that belongs to another language")
        val survivorBytes = survivor.readText()
        val answer = fetchLanguage(ctx, dir, broken, cat)
        check(answer?.code == SetupFailure.CATALOGUE,
            "a language the catalogue cannot serve answers CATALOGUE, not something else (" + answer?.label() + ")")
        check(survivor.isFile && survivor.readText() == survivorBytes,
            "the other language's source is still there after a failed fetch (" + survivor.name + ")")
        check(File(File(dir, "dictsource"), "zz_rules").let { !it.exists() },
            "the failed language left none of its own sources behind")
    }

    println("== a stale version stamp unpacks the tables again, even with every table there")
    // THE STAMP IS WHAT IS UNDER TEST, not the tables: every table is present and one holds
    // the wrong bytes, so only a re-unpack restores it. Deleting a table would have passed
    // whether or not the stamp is read at all.
    val stale = File(dir, "version")
    stale.writeText("not-the-version-in-the-asset")
    File(dataDir(dir), "phondata").writeBytes(ByteArray(4))
    espeakReady = false
    check(ensureEspeak(ctx), "ensureEspeak answered true on the stale tree")
    val restored = File(dataDir(dir), "phondata")
    val wanted = coreEntries(File(assets, CORE_ASSET)).first { it.first == "espeak-ng-data/phondata" }
    check(restored.isFile && restored.length() == wanted.third && sha256Of(restored) == wanted.second,
        "the tables were unpacked again, over the stale ones")
    check(stale.readText().trim() == File(assets, DATA_VERSION_ASSET).readText().trim(),
        "the stamp was rewritten to the asset's version")

    println()
    if (failures > 0) { println("FAILED (" + failures + ")"); kotlin.system.exitProcess(1) }
    // THE VERDICT NAMES ITS INPUTS (2026-12-24). This harness has two paths - the tree's own assets and a synthetic
    // fixture - and its green once came from the fixture while CI, which builds the real ones, was red. A pass that
    // does not say which data it read is a pass nobody can trust, so the verdict says it.
    println("PASS: the install writes the tree the catalogue describes (assets: ${args.getOrNull(3) ?: "not stated"})")
}
