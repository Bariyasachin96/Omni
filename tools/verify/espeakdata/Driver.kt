// The app's own setup (gen.py: PiperEngine.unpackEspeak on the real bridge) of
// the shipped eSpeak NG data against an independent reading of the same data --
// the tables by Python's zipfile, the dictionaries by the manifest the build
// wrote -- or against a tree from the builds before (EV_REFERENCE), file by file.
// A damaged copy must be refused, and so must a valid archive whose dictionary
// source was changed: the manifest's SHA-256 catches it.
package com.sachinbaria.easyvoice

import java.io.File
import java.security.MessageDigest

fun tree(dir: File): Map<String, String> {
    val md = MessageDigest.getInstance("SHA-256")
    return dir.walkTopDown().filter { it.isFile }.associate {
        it.relativeTo(dir).path to md.digest(it.readBytes()).joinToString("") { b -> "%02x".format(b) }
    }
}

fun main(args: Array<String>) {
    val asset = File(args[0]); val unpacked = File(args[1]); val work = File(args[2])
    val changed = File(args[3]); val reference = args.getOrNull(4)?.let { File(it) }
    // What the phone must end with: the tables as they are in the asset, and one
    // <name>_dict per manifest line with the build's hash -- and nothing else.
    val want = HashMap<String, String>()
    if (reference != null) {
        want.putAll(tree(reference).mapKeys { "espeak-ng-data/" + it.key })
    } else {
        want.putAll(tree(File(unpacked, "espeak-ng-data")).mapKeys { "espeak-ng-data/" + it.key })
        File(unpacked, "dictsource/manifest").readLines().filter { it.isNotBlank() }.forEach { line ->
            val f = line.trim().split(' ')
            want["espeak-ng-data/" + f[0] + "_dict"] = f[1]
        }
    }
    val out = File(work, "app"); out.deleteRecursively(); out.mkdirs()
    val t0 = System.nanoTime()
    unpackEspeak(asset, out)
    val ms = (System.nanoTime() - t0) / 1_000_000
    val got = tree(out)
    val missing = want.keys - got.keys; val extra = got.keys - want.keys
    val differ = want.keys.intersect(got.keys).count { want[it] != got[it] }
    println("set up by the app's code: ${got.size} files in $ms ms; expected ${want.size}" +
        (if (reference != null) " (the builds before)" else " (the asset's tables + the manifest)") +
        "; missing ${missing.size}, extra ${extra.size}, different $differ")
    (missing.take(3) + extra.take(3)).forEach { println("    $it") }
    // A damaged copy: one byte flipped in the middle.
    val bytes = asset.readBytes(); bytes[bytes.size / 2] = (bytes[bytes.size / 2].toInt() xor 0x55).toByte()
    val bad = File(work, "damaged.xz"); bad.writeBytes(bytes)
    val badOut = File(work, "damaged"); badOut.deleteRecursively(); badOut.mkdirs()
    val refused = try { unpackEspeak(bad, badOut); false } catch (ex: java.io.IOException) { println("a damaged copy is refused: " + ex.javaClass.simpleName); true }
    // A valid archive with one word added to the English list: compiles, but not
    // into the build's dictionary.
    val changedOut = File(work, "changed"); changedOut.deleteRecursively(); changedOut.mkdirs()
    val caught = try { unpackEspeak(changed, changedOut); println("a changed dictionary source was ACCEPTED"); false }
        catch (ex: java.io.IOException) { println("a changed dictionary source is refused: " + ex.message); ex.message?.contains("did not come out as built") == true }
    val ok = got.isNotEmpty() && missing.isEmpty() && extra.isEmpty() && differ == 0 && refused && caught
    println(if (ok) "ALL PASS" else "FAILED")
    if (!ok) kotlin.system.exitProcess(1)
}
