// tools/verify/keybytes/run.sh: the REAL KeyBytes (sender/.../KeyBytes.kt) on the JVM, against
// streams that are hostile the way a content provider can be. See run.sh for what each check is.
import com.sachinbaria.easyvoice.sender.KeyBytes
import java.io.InputStream
import java.util.Arrays
import kotlin.system.exitProcess

private var problems = 0
private fun check(ok: Boolean, what: String) {
    if (!ok) {
        problems++
        println("PROBLEM: $what")
    }
}

// A provider that never ends: it hands out bytes for as long as it is asked, and counts them.
private class Endless : InputStream() {
    var pulled = 0L
    override fun read(): Int {
        pulled++
        return 0x41
    }
    override fun read(b: ByteArray, off: Int, len: Int): Int {
        Arrays.fill(b, off, off + len, 0x41.toByte())
        pulled += len
        return len
    }
}

// A provider that serves exactly n bytes and then ends, and counts what it handed out.
private class Exactly(private val n: Int) : InputStream() {
    var pulled = 0L
    private var left = n
    override fun read(): Int {
        if (left <= 0) return -1
        left--
        pulled++
        return 0x41
    }
    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (left <= 0) return -1
        val k = minOf(len, left)
        Arrays.fill(b, off, off + k, 0x41.toByte())
        left -= k
        pulled += k
        return k
    }
}

fun main() {
    val cap = KeyBytes.MAX

    // 1. AN ENDLESS STREAM IS REFUSED, AND REFUSED EARLY: at most the cap plus one buffer is
    // ever pulled out of it. This is the case the old readBytes() lost: the cap ran after the
    // whole stream was already in memory.
    val endless = Endless()
    val refused = try {
        KeyBytes.readAtMost(endless)
        false
    } catch (ex: IllegalArgumentException) {
        true
    }
    check(refused, "an endless stream was accepted")
    check(endless.pulled <= cap + 8192L, "the endless stream was read " + endless.pulled + " bytes before it was refused (cap " + cap + ")")
    println("endless stream: refused after " + endless.pulled + " bytes, cap " + cap)

    // 2. Exactly the cap is a key, not a refusal, and it is not cut short.
    val exact = Exactly(cap)
    val whole = try {
        KeyBytes.readAtMost(exact)
    } catch (ex: IllegalArgumentException) {
        null
    }
    check(whole != null && whole.size == cap, "a stream of exactly the cap was not accepted whole (" + (whole?.size ?: -1) + ")")

    // 3. One byte over the cap is refused, and the refusal comes at the cap, not at the end.
    val over = Exactly(cap + 1)
    val overRefused = try {
        KeyBytes.readAtMost(over)
        false
    } catch (ex: IllegalArgumentException) {
        true
    }
    check(overRefused, "a stream one byte over the cap was accepted")
    check(over.pulled <= cap + 1L + 8192L, "the over-cap stream was read " + over.pulled + " bytes")

    // 4. A small stream comes back exactly, byte for byte.
    val bytes = KeyBytes.readAtMost(Exactly(1234))
    check(bytes.size == 1234 && bytes.all { it == 0x41.toByte() }, "a 1234-byte stream did not come back whole")

    println(if (problems == 0) "harness: every check passed" else "harness: $problems problem(s)")
    exitProcess(if (problems == 0) 0 else 1)
}
