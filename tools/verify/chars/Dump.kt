package com.sachinbaria.easyvoice

// THE TABLE'S OWN ANSWERS, one line per character, for reference.py.
//
// Every column is read out of the app's shipped CharactersData, never copied:
//   code point  CODE_POINTS
//   class       CLASSES through the Class enum
//   owner       OWN through SCRIPT_NAMES, "-" for a character no script owns
//   shared      SHARED, the Script_Extensions mask in SCRIPT_NAMES bit order
//
// The scope is printed too, because it is the one thing here that is the app's
// decision rather than the UCD's: which scripts the app has voices for.
fun main() {
    val cp = CharactersData.CODE_POINTS
    val cls = CharactersData.CLASSES
    val own = CharactersData.OWN
    val shared = CharactersData.SHARED
    val names = CharactersData.SCRIPT_NAMES
    val out = StringBuilder(1 shl 20)
    out.append("#chars\t").append(cp.size).append("\tscripts\t").append(names.joinToString(",")).append('\n')
    for (i in cp.indices) {
        out.append(Integer.toHexString(cp[i]).uppercase().padStart(4, '0')).append('\t')
        out.append(CharactersData.Class.entries[cls[i].toInt()].name).append('\t')
        val o = own[i].toInt()
        out.append(if (o < 0) "-" else names[o]).append('\t')
        out.append(shared[i]).append('\n')
    }
    print(out)
}
