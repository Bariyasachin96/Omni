// One case per character: every entry of the Devanagari table is compared with
// tools/verify/devaclass/expected.txt, so a regression names the exact character
// that broke. Then the characters the owner named are asserted one by one.
import com.sachinbaria.easyvoice.Devanagari
import com.sachinbaria.easyvoice.DevanagariData
import java.io.File

private var failures = 0
private fun fail(msg: String) { failures++; println("FAIL  $msg") }

fun main(args: Array<String>) {
    val expected = File(args[0]).readLines().filter { it.isNotBlank() }
    var checked = 0
    for (line in expected) {
        val f = line.split(';')
        val cp = f[0].toInt(16)
        val wantClass = f[1]
        val wantName = f[2]
        val gotClass = Devanagari.classOf(cp).name
        val gotName = Devanagari.nameOf(cp)
        checked++
        if (gotClass != wantClass) fail("%04X %s: class %s, expected %s".format(cp, wantName, gotClass, wantClass))
        if (gotName != wantName) fail("%04X: name '%s', expected '%s'".format(cp, gotName, wantName))
    }
    // Every entry in the table is in the expectations, and nothing else is.
    if (DevanagariData.CODE_POINTS.size != expected.size)
        fail("table has ${DevanagariData.CODE_POINTS.size} entries, expectations have ${expected.size}")

    // The characters he named, one assertion each.
    fun isCp(cp: Int, want: DevanagariData.Class, label: String) {
        if (Devanagari.classOf(cp) != want) fail("$label U+%04X is %s, expected %s".format(cp, Devanagari.classOf(cp), want))
    }
    isCp(0x0907, DevanagariData.Class.INDEPENDENT_VOWEL, "hrasva i")
    isCp(0x0908, DevanagariData.Class.INDEPENDENT_VOWEL, "deergha i")
    isCp(0x093F, DevanagariData.Class.VOWEL_SIGN, "hrasva i matra")
    isCp(0x0940, DevanagariData.Class.VOWEL_SIGN, "deergha i matra")
    isCp(0x0902, DevanagariData.Class.ANUSVARA, "anusvara")
    isCp(0x0901, DevanagariData.Class.CANDRABINDU, "candrabindu")
    isCp(0x0903, DevanagariData.Class.VISARGA, "visarga")
    isCp(0x094D, DevanagariData.Class.VIRAMA, "virama")
    isCp(0x093C, DevanagariData.Class.NUKTA, "nukta")
    // Hrasva and deergha are the same class and different characters: the NAME is
    // what tells them apart, which is the whole point of the table.
    if (Devanagari.nameOf(0x0907) == Devanagari.nameOf(0x0908)) fail("hrasva and deergha i share a name")
    if (Devanagari.nameOf(0x093F) == Devanagari.nameOf(0x0940)) fail("hrasva and deergha i matra share a name")
    // The three signs are three classes, not one.
    if (Devanagari.classOf(0x0901) == Devanagari.classOf(0x0902) ||
        Devanagari.classOf(0x0902) == Devanagari.classOf(0x0903)) fail("anusvara, candrabindu and visarga are not distinct")

    // What Devanagari shares with other scripts is not Devanagari's own.
    if (Devanagari.containsOwn("।")) fail("the danda counted as Devanagari's own")
    if (Devanagari.containsOwn("॥")) fail("the double danda counted as Devanagari's own")
    if (Devanagari.containsOwn("॰")) fail("the abbreviation sign counted as Devanagari's own")
    if (!Devanagari.containsOwn("क")) fail("a Devanagari letter did not count")
    if (!Devanagari.containsOwn("ि")) fail("a matra did not count")
    if (!Devanagari.containsOwn("१")) fail("a Devanagari digit did not count")
    if (!Devanagari.containsOwn("ॐ")) fail("OM did not count")
    if (Devanagari.containsOwn("abc")) fail("Latin text counted as Devanagari")

    println("$checked characters checked, ${DevanagariData.CLASSES.size} in the table, $failures failures")
    if (failures > 0) System.exit(1)
}
