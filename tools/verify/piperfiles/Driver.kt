// Drives the folder code lifted from PiperVoices.kt (gen.py) on real files.
//   1. Random folders: every voice folder is kept or deleted exactly as an
//      independent reading of the rule says -- a voice that can be read
//      (voice.json, its config, and the whole model or a checked split) stays,
//      a download in progress stays, everything else goes; files beside the
//      folders are never touched.
//   2. A download starting while the clean-up runs: whatever a download writes
//      after it has registered is never deleted.
import java.io.File
import java.util.Random
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Job

class Context(val filesDir: File)
class V(val key: String, val downloadSize: Long)
object EasyVoiceLogger {
    fun shape(text: CharSequence?): String = ""
    const val TAG = "EasyVoice"
    fun error(tag: String, msg: String) {}
    inline fun debug(tag: String, msg: () -> String) {}
}

// The rule written out on its own, from the files alone.
fun readable(dir: File, key: String): Boolean {
    if (!File(dir, "voice.json").isFile || !File(dir, "$key.onnx.json").isFile) return false
    if (File(dir, "$key.onnx").isFile) return true
    val split = File(dir, "split.json")
    if (!split.isFile || !File(dir, "$key.encoder.onnx").isFile || !File(dir, "$key.decoder.onnx").isFile) return false
    return try {
        val json = org.json.JSONObject(split.readText())
        json.optInt("version", 0) == 1 && json.has("peak") && !json.getDouble("peak").isNaN()
    } catch (_: Exception) { false }
}

fun snapshot(dir: File): Map<String, String> =
    dir.walkTopDown().filter { it.isFile }.associate { it.relativeTo(dir).path to it.readText() }

fun main(args: Array<String>) {
    val cases = args.getOrNull(0)?.toInt() ?: 4000
    val races = args.getOrNull(1)?.toInt() ?: 400
    val rnd = Random(20261211)
    val base = File(System.getProperty("java.io.tmpdir"), "ev-piperfiles-" + ProcessHandle.current().pid())
    var kept = 0; var deleted = 0; var keptDownloading = 0; var wrong = 0; var strayTouched = 0
    val splitTexts = listOf("""{"version":1,"peak":0.81,"float16":false}""", """{"version":1,"peak":0.2,"float16":true}""",
        """{"version":2,"peak":0.5}""", """{"version":1}""", "not json", "")
    for (case in 0 until cases) {
        base.deleteRecursively()
        val ctx = Context(File(base, "files"))
        val voices = File(ctx.filesDir, "piper/voices").also { it.mkdirs() }
        PV.downloadsFlow.value = emptyMap(); PV.claimed.clear()
        val stray = File(voices, "stray.txt").also { it.writeText("x") }
        val count = 1 + rnd.nextInt(6)
        val expected = HashMap<String, Boolean>()
        val before = HashMap<String, Map<String, String>>()
        for (i in 0 until count) {
            val key = listOf("hi_IN-rohan-medium", "en_US-kathleen-low", "gu_IN-arjun", "de_DE-dii-high#3", "x")[i % 5] + i
            val dir = File(voices, key).also { it.mkdirs() }
            if (rnd.nextInt(3) != 0) File(dir, "voice.json").writeText("""{"key":"$key"}""")
            if (rnd.nextInt(4) != 0) File(dir, "$key.onnx.json").writeText("{}")
            if (rnd.nextInt(2) == 0) File(dir, "$key.onnx").writeText("model")
            if (rnd.nextInt(2) == 0) File(dir, "$key.encoder.onnx").writeText("enc")
            if (rnd.nextInt(2) == 0) File(dir, "$key.decoder.onnx").writeText("dec")
            if (rnd.nextInt(2) == 0) File(dir, "split.json").writeText(splitTexts[rnd.nextInt(splitTexts.size)])
            if (rnd.nextInt(3) == 0) File(dir, "$key.onnx.part").writeText("partial")
            if (rnd.nextInt(5) == 0) File(dir, "sub").mkdirs()
            val downloading = rnd.nextInt(5) == 0
            if (downloading) {
                if (rnd.nextBoolean()) PV.registerDownload(V(key, 100)) else PV.claimed[key] = true
            }
            expected[key] = downloading || readable(dir, key)
            before[key] = snapshot(dir)
        }
        PV.deleteUnfinished(ctx)
        if (!stray.isFile) strayTouched++
        for ((key, keep) in expected) {
            val dir = File(voices, key)
            val now = dir.exists()
            if (keep && (!now || snapshot(dir) != before[key])) { wrong++; if (wrong <= 5) println("WRONG: $key was to stay as it was") }
            if (!keep && now) { wrong++; if (wrong <= 5) println("WRONG: $key was to be deleted: " + before[key]?.keys) }
            if (keep && now) { kept++; if (PV.downloadsFlow.value.containsKey(key) || PV.claimed[key] != null) keptDownloading++ }
            if (!keep && !now) deleted++
        }
    }
    println("folders: $cases cases, kept $kept (of them a download in progress $keptDownloading), deleted $deleted, wrong $wrong, stray files touched $strayTouched")

    // 2. A download registering itself while the clean-up runs.
    var lost = 0; var registered = 0
    for (round in 0 until races) {
        base.deleteRecursively()
        val ctx = Context(File(base, "files"))
        val voices = File(ctx.filesDir, "piper/voices").also { it.mkdirs() }
        PV.downloadsFlow.value = emptyMap(); PV.claimed.clear()
        val keys = (0 until 24).map { "voice$it" }
        for (key in keys) File(voices, key).also { it.mkdirs() }.let { File(it, "$key.onnx.part").writeText("left by a process that died") }
        val wrote = ConcurrentHashMap<String, Boolean>()
        val order = keys.shuffled(java.util.Random(round.toLong())).take(12)
        val downloader = Thread {
            for (key in order) {
                PV.registerDownload(V(key, 100))
                val dir = File(voices, key).also { it.mkdirs() }
                File(dir, "$key.onnx.json.part").writeText("written after registering")
                wrote[key] = true
            }
        }
        val cleaner = Thread { PV.deleteUnfinished(ctx) }
        if (round % 2 == 0) { cleaner.start(); downloader.start() } else { downloader.start(); cleaner.start() }
        downloader.join(); cleaner.join()
        for (key in wrote.keys) {
            registered++
            if (!File(voices, "$key/$key.onnx.json.part").isFile) lost++
        }
    }
    base.deleteRecursively()
    println("downloads starting during the clean-up: $races rounds, $registered downloads, files deleted after registering $lost")
    val ok = wrong == 0 && strayTouched == 0 && lost == 0 && kept > 0 && deleted > 0 && keptDownloading > 0
    println(if (ok) "ALL PASS" else "FAILED")
    if (!ok) kotlin.system.exitProcess(1)
}
