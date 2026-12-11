// The app's own unpack (gen.py) of the shipped eSpeak NG data against an
// independent reading of the same data, file by file; a damaged file must be
// refused, never unpacked short.
import java.io.File
import java.security.MessageDigest

fun tree(dir: File): Map<String, String> {
    val md = MessageDigest.getInstance("SHA-256")
    return dir.walkTopDown().filter { it.isFile }.associate {
        it.relativeTo(dir).path to md.digest(it.readBytes()).joinToString("") { b -> "%02x".format(b) }
    }
}

fun main(args: Array<String>) {
    val asset = File(args[0]); val reference = File(args[1]); val work = File(args[2])
    val out = File(work, "app"); out.deleteRecursively(); out.mkdirs()
    val t0 = System.nanoTime()
    unpack(asset, out)
    val ms = (System.nanoTime() - t0) / 1_000_000
    val got = tree(out); val want = tree(reference)
    val missing = want.keys - got.keys; val extra = got.keys - want.keys
    val differ = want.keys.intersect(got.keys).count { want[it] != got[it] }
    println("unpacked by the app's code: ${got.size} files in $ms ms; reference ${want.size}; missing ${missing.size}, extra ${extra.size}, different ${differ}")
    // A damaged copy: one byte flipped in the middle.
    val bytes = asset.readBytes(); bytes[bytes.size / 2] = (bytes[bytes.size / 2].toInt() xor 0x55).toByte()
    val bad = File(work, "damaged.xz"); bad.writeBytes(bytes)
    val badOut = File(work, "damaged"); badOut.deleteRecursively(); badOut.mkdirs()
    val refused = try { unpack(bad, badOut); false } catch (ex: java.io.IOException) { println("a damaged copy is refused: " + ex.javaClass.simpleName); true }
    val ok = got.size == want.size && missing.isEmpty() && extra.isEmpty() && differ == 0 && got.isNotEmpty() && refused
    println(if (ok) "ALL PASS" else "FAILED")
    if (!ok) kotlin.system.exitProcess(1)
}
