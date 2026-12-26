package android.icu.lang

import java.util.BitSet

// JVM STAND-IN for android.icu.lang.UScript, FOR HARNESSES ONLY. See UCharacter.kt
// in this directory for why it exists and what it does not prove.
//
// getScriptExtensions is the reason a stand-in is needed at all: Script_Extensions
// has no java.lang equivalent (Character.UnicodeScript gives Script only), and the
// span walk's neutral-character rule is Script_Extensions or nothing.
internal object UScript {

    const val COMMON: Int = com.ibm.icu.lang.UScript.COMMON
    const val INHERITED: Int = com.ibm.icu.lang.UScript.INHERITED
    const val LATIN: Int = com.ibm.icu.lang.UScript.LATIN
    const val UNKNOWN: Int = com.ibm.icu.lang.UScript.UNKNOWN

    fun getScript(cp: Int): Int = com.ibm.icu.lang.UScript.getScript(cp)

    fun getScriptExtensions(cp: Int, set: BitSet): Int =
        com.ibm.icu.lang.UScript.getScriptExtensions(cp, set)

    fun getName(scriptCode: Int): String = com.ibm.icu.lang.UScript.getName(scriptCode)

    fun getShortName(scriptCode: Int): String = com.ibm.icu.lang.UScript.getShortName(scriptCode)
}
