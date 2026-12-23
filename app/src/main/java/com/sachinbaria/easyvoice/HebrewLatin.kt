package com.sachinbaria.easyvoice

// Latin letters inside Hebrew text are read by their English names, which is
// what Hebrew speakers do ("iPhone" -> ei-fon). The names are Hebrew words, so
// Nakdimon points them and the IPA rules speak them like any other word; the
// apostrophe in ג'י is the geresh the rules already turn into dʒ.
object HebrewLatin {
    private val NAMES = mapOf(
        'a' to "איי", 'b' to "בי", 'c' to "סי", 'd' to "די", 'e' to "אי",
        'f' to "אף", 'g' to "ג'י", 'h' to "אייץ'", 'i' to "איי", 'j' to "ג'יי",
        'k' to "קיי", 'l' to "אל", 'm' to "אם", 'n' to "אן", 'o' to "או",
        'p' to "פי", 'q' to "קיו", 'r' to "אר", 's' to "אס", 't' to "טי",
        'u' to "יו", 'v' to "וי", 'w' to "דבליו", 'x' to "אקס", 'y' to "וואי",
        'z' to "זד",
    )

    // How many letters the last call left unspoken (a letter with no name).
    @Volatile var dropped: Int = 0
        private set

    // Every Latin letter as its Hebrew name, a space between letters.
    fun spell(text: String): String {
        var droppedHere = 0
        val out = StringBuilder(text.length * 3)
        for (c in text) {
            val lower = c.lowercaseChar()
            val name = NAMES[lower]
            if (name != null) {
                if (out.isNotEmpty() && !out.last().isWhitespace()) out.append(' ')
                out.append(name)
            } else {
                droppedHere++
                out.append(c)
            }
        }
        dropped = droppedHere
        return out.toString()
    }
}
