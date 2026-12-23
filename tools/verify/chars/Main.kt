// Every character of every script the app has voices for, against the UCD's own
// record. The names live here, in test data, not in the app: a failure names the
// exact character that broke, and nothing in the APK carries a name string.
import com.sachinbaria.easyvoice.Characters
import com.sachinbaria.easyvoice.CharactersData
import com.sachinbaria.easyvoice.Devanagari
import java.io.File

private var failures = 0
private fun fail(msg: String) { failures++; println("FAIL  $msg") }

fun main(args: Array<String>) {
    val expected = File(args[0]).readLines().filter { it.isNotBlank() && !it.startsWith("#") }
    var checked = 0
    for (line in expected) {
        val f = line.split(';')
        val cp = f[0].toInt(16)
        val wantClass = f[1]
        val wantName = f[2]
        val gotClass = Characters.classOf(cp).name
        checked++
        if (gotClass != wantClass) fail("%04X %s: class %s, expected %s".format(cp, wantName, gotClass, wantClass))
        if (Characters.classOf(cp) == CharactersData.Class.UNASSIGNED) fail("%04X %s is not in the table".format(cp, wantName))
    }
    if (CharactersData.CODE_POINTS.size != expected.size)
        fail("table has ${CharactersData.CODE_POINTS.size} entries, expectations have ${expected.size}")

    // The characters he named, one assertion each, by class.
    fun isCp(cp: Int, want: CharactersData.Class, label: String) {
        if (Characters.classOf(cp) != want) fail("$label U+%04X is %s, expected %s".format(cp, Characters.classOf(cp), want))
    }
    isCp(0x0907, CharactersData.Class.INDEPENDENT_VOWEL, "hrasva i")
    isCp(0x0908, CharactersData.Class.INDEPENDENT_VOWEL, "deergha i")
    isCp(0x093F, CharactersData.Class.VOWEL_SIGN, "hrasva i matra")
    isCp(0x0940, CharactersData.Class.VOWEL_SIGN, "deergha i matra")
    isCp(0x0902, CharactersData.Class.ANUSVARA, "anusvara")
    isCp(0x0901, CharactersData.Class.CANDRABINDU, "candrabindu")
    isCp(0x0903, CharactersData.Class.VISARGA, "visarga")
    isCp(0x094D, CharactersData.Class.VIRAMA, "virama")
    isCp(0x093C, CharactersData.Class.NUKTA, "nukta")

    // The three signs are three classes, not one.
    if (Characters.classOf(0x0901) == Characters.classOf(0x0902) ||
        Characters.classOf(0x0902) == Characters.classOf(0x0903)) fail("anusvara, candrabindu and visarga are not distinct")

    // Hrasva and deergha are the same class and different characters: the UCD's
    // names tell them apart, and the test data is where those names live.
    fun nameOf(cp: Int): String? = expected.firstOrNull { it.startsWith("%04X;".format(cp)) }?.split(';')?.get(2)
    if (nameOf(0x0907) == null || nameOf(0x0907) == nameOf(0x0908)) fail("hrasva and deergha i share a name")
    if (nameOf(0x093F) == null || nameOf(0x093F) == nameOf(0x0940)) fail("hrasva and deergha i matra share a name")

    // What Devanagari shares with other scripts is not Devanagari's own.
    if (Devanagari.containsOwn("\u0964")) fail("the danda counted as Devanagari's own")
    if (Devanagari.containsOwn("\u0965")) fail("the double danda counted as Devanagari's own")
    // The abbreviation sign IS Devanagari's own: Unicode's Script property says so
    // (it has no Script_Extensions entry, so nothing else uses it). The old
    // hand-written table excluded it by class; the script property is the record.
    if (!Devanagari.containsOwn("\u0970")) fail("the abbreviation sign is Devanagari's own but did not count")
    if (!Characters.usedBy(0x0964, "Devanagari")) fail("the danda is not recorded as used by Devanagari")
    if (!Characters.usedBy(0x0964, "Bengali")) fail("the danda is not recorded as used by Bengali")
    if (!Devanagari.containsOwn("\u0915")) fail("a Devanagari letter did not count")
    if (!Devanagari.containsOwn("\u093F")) fail("a matra did not count")
    if (!Devanagari.containsOwn("\u0967")) fail("a Devanagari digit did not count")
    if (!Devanagari.containsOwn("\u0950")) fail("OM did not count")
    if (Devanagari.containsOwn("abc")) fail("Latin text counted as Devanagari")

    // Every other script owns its own letters and does not claim Devanagari's.
    val letters = mapOf(
        "Bengali" to 0x0995, "Gurmukhi" to 0x0A15, "Gujarati" to 0x0A95, "Oriya" to 0x0B15,
        "Tamil" to 0x0B95, "Telugu" to 0x0C15, "Kannada" to 0x0C95, "Malayalam" to 0x0D15,
        "Sinhala" to 0x0D9A, "Arabic" to 0x0628, "Hebrew" to 0x05D0, "Thai" to 0x0E01,
        "Lao" to 0x0E81, "Khmer" to 0x1780, "Myanmar" to 0x1000, "Tibetan" to 0x0F40)
    for ((script, cp) in letters) {
        if (!Characters.owns(cp, script)) fail("%s does not own U+%04X".format(script, cp))
        if (Characters.owns(cp, "Devanagari")) fail("Devanagari claims %s's U+%04X".format(script, cp))
        if (Characters.classOf(cp) == CharactersData.Class.UNASSIGNED) fail("%s's U+%04X is not in the table".format(script, cp))
    }
    // A matra in another script is a matra, not a letter and not a range.
    isCp(0x09BE, CharactersData.Class.VOWEL_SIGN, "Bengali AA matra")
    isCp(0x0ABE, CharactersData.Class.VOWEL_SIGN, "Gujarati AA matra")
    isCp(0x0E48, CharactersData.Class.OTHER_MARK, "Thai mai ek tone mark")

    println("$checked characters checked, ${CharactersData.CODE_POINTS.size} in the table, $failures failures")
    if (failures > 0) System.exit(1)
}
