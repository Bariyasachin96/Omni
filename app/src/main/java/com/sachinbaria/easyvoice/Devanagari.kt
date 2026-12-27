package com.sachinbaria.easyvoice

// WHAT A DEVANAGARI CHARACTER IS.
//
// The classes come from CharactersData, which holds every character of every
// script the app has voices for, so this file only asks the question in
// Devanagari's terms. A hrasva vowel and a deergha vowel are different entries
// with different classes -- "DEVANAGARI LETTER I" and "DEVANAGARI LETTER II" are
// two characters, and the table says so -- and anusvara, candrabindu and visarga
// are three classes, not one.
//
// This is identification and nothing else: no character is rewritten, and what a
// voice pronounces for it is the voice's business. The owner's words, 2026-12-23:
// "पहचानेगा तो सही" -- it has to identify it correctly; the speaking is the TTS's.
//
// NOTHING CALLS THIS YET (2026-12-27). The predicates below have no call site in
// app/, sender/ or the tests, and Characters.kt is reached only from here, so the
// table identifies every character and no decision asks it. Wiring it is a
// behaviour change and not a cleanup - the danda below is the reason, and
// CODE_NOTES, "The character table is identification, and it is not yet a decision",
// names the site and the evidence it would need. Do not wire it without that.
//
// What Devanagari shares with other scripts is not Devanagari's own: the danda,
// the double danda, the two Vedic stress signs and the Vedic tone marks are
// Script=Common or Inherited with Script_Extensions naming Devanagari and a dozen
// other scripts, so they are used by Devanagari and owned by nobody.
internal object Devanagari {

    fun classOf(cp: Int): CharactersData.Class = Characters.classOf(cp)

    // Is this character Devanagari's own, rather than one it shares?
    fun isOwn(cp: Int): Boolean = Characters.owns(cp, "Devanagari")

    fun containsOwn(text: String): Boolean = Characters.containsOwn(text, "Devanagari")

    fun isIndependentVowel(cp: Int) = classOf(cp) == CharactersData.Class.INDEPENDENT_VOWEL
    fun isConsonant(cp: Int) = classOf(cp) == CharactersData.Class.CONSONANT
    fun isVowelSign(cp: Int) = classOf(cp) == CharactersData.Class.VOWEL_SIGN
    fun isAnusvara(cp: Int) = classOf(cp) == CharactersData.Class.ANUSVARA
    fun isCandrabindu(cp: Int) = classOf(cp) == CharactersData.Class.CANDRABINDU
    fun isVisarga(cp: Int) = classOf(cp) == CharactersData.Class.VISARGA
    fun isVirama(cp: Int) = classOf(cp) == CharactersData.Class.VIRAMA
    fun isDigit(cp: Int) = classOf(cp) == CharactersData.Class.DIGIT
}
