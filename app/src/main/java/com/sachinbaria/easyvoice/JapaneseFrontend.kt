package com.sachinbaria.easyvoice

// ==========================================================================
//  THE JAPANESE FRONTEND'S SECOND HALF (2026-12-27), and the half that is a
//  port rather than a build.
//
//  Piper's Japanese voices (ja_JP-hi_fi_captain-medium, ja_JP-kokoro-medium) were
//  trained on Piper's phonemize_japanese.py: OpenJTalk analyses the text and
//  hands back FULL-CONTEXT LABELS, and everything after that - which phone is
//  current, the accent phrase boundary, the accent nucleus, the rise, the pause,
//  the sentence end, and the OpenJTalk phone -> IPA table - is plain code. THAT
//  code is here, ported line for line from that file, because it is the part
//  that has to be right for the voice to say the word and not another one.
//
//  WHAT IS NOT HERE YET, and is not a port: OpenJTalk itself (MeCab and the
//  dictionary), which turns Japanese text into those labels and has to be built
//  for Android. Until it is, nothing in the app calls this; the labels come from
//  OpenJTalk on the host, and tools/verify/japanese holds this file against
//  Piper's own output on the same labels. A sentence whose labels this file
//  phonemises exactly as Piper does is a sentence the app will speak the day the
//  native half lands - and the count of those sentences is the progress measure.
//
//  THE PROSODY SYMBOLS ARE NOT DECORATION. Pitch accent is the dominant
//  naturalness lever in Japanese and the id map has a slot for each of them:
//  "↑" a rise, "↓" the accent nucleus, "#" an accent phrase boundary, "," a
//  pause, "." and "?" the ends of a declarative and an interrogative sentence.
// ==========================================================================
object JapaneseFrontend {
    // OpenJTalk's phone inventory as Piper maps it. Palatalised consonants keep
    // ʲ rather than a single symbol (ny -> nʲ, not ɲ) and a long vowel stays two
    // morae, which is what the duration predictor was trained to see.
    private val OPENJTALK_TO_IPA: Map<String, String> = mapOf(
        "a" to "a", "i" to "i", "u" to "ɯ", "e" to "e", "o" to "o",
        "k" to "k", "ky" to "kʲ", "kw" to "kʷ",
        "g" to "ɡ", "gy" to "ɡʲ", "gw" to "ɡʷ",
        "s" to "s", "sh" to "ɕ", "z" to "z", "j" to "dʑ",
        "t" to "t", "ts" to "ts", "ty" to "tʲ", "ch" to "tɕ",
        "d" to "d", "dy" to "dʲ", "n" to "n", "ny" to "nʲ",
        "h" to "h", "hy" to "hʲ", "f" to "ɸ",
        "b" to "b", "by" to "bʲ", "p" to "p", "py" to "pʲ",
        "m" to "m", "my" to "mʲ", "y" to "j", "r" to "ɾ", "ry" to "ɾʲ",
        "w" to "w", "v" to "v",
        "N" to "ɴ",   // ん, the moraic nasal
        "cl" to "ʔ",  // っ, the geminate closure
    )

    // The symbols this frontend adds between phones, all of them in the voices'
    // id map: a rise, an accent fall, a phrase boundary, a pause, and the two
    // sentence ends.
    const val ACCENT_RISE = "↑"
    const val ACCENT_FALL = "↓"
    const val ACCENT_PHRASE_BOUNDARY = "#"
    const val PAUSE = ","
    const val DECLARATIVE_END = "."
    const val INTERROGATIVE_END = "?"
    private val PROSODY = setOf(ACCENT_RISE, ACCENT_FALL, ACCENT_PHRASE_BOUNDARY, PAUSE, DECLARATIVE_END, INTERROGATIVE_END)

    // OpenJTalk writes a devoiced vowel in upper case (desU for です); Piper folds
    // it back, because devoicing is predictable from context and keeping it only
    // enlarges the inventory.
    private const val DEVOICED = "AIUEO"
    private val MORA_FINAL = setOf("a", "i", "u", "e", "o", "A", "I", "U", "E", "O", "N", "cl")

    // The current phone is the field between "-" and "+" of a full-context label.
    private val CURRENT_PHONE = Regex("-(.*?)\\+")
    // The numeric fields, exactly the patterns Piper reads: A's mora position
    // within its accent phrase, F's mora count, and E's question flag.
    private val QUESTION = Regex("!(\\d+)_")
    private val A1 = Regex("/A:([0-9\\-]+)\\+")
    private val A2 = Regex("\\+(\\d+)\\+")
    private val A3 = Regex("\\+(\\d+)/")
    private val F1 = Regex("/F:(\\d+)_")
    // Piper's sentinel for a field that is not set ("xx"), matching ESPnet's.
    private const val NO_FEATURE = -50

    private fun feature(pattern: Regex, label: String): Int =
        pattern.find(label)?.groupValues?.get(1)?.toIntOrNull() ?: NO_FEATURE

    // One sentence's labels in, its OpenJTalk phones with prosody out. This is
    // Piper's _phonemize_sentence, condition for condition.
    fun phones(labels: List<String>): List<String> {
        val phones = ArrayList<String>()
        for ((index, label) in labels.withIndex()) {
            val match = CURRENT_PHONE.find(label) ?: continue
            val raw = match.groupValues[1]
            val phone = if (raw.length == 1 && raw[0] in DEVOICED) raw.lowercase() else raw
            if (phone == "sil") {
                // An utterance boundary. The leading one needs no symbol (the ids
                // prepend BOS); the trailing one carries the intonation.
                if (index == labels.lastIndex) {
                    phones.add(if (feature(QUESTION, label) == 1) INTERROGATIVE_END else DECLARATIVE_END)
                }
                continue
            }
            if (phone == "pau") { phones.add(PAUSE); continue }
            phones.add(phone)
            if (index >= labels.lastIndex) continue
            // A: mora position within the accent phrase, relative to the nucleus
            // (a1 == 0 means this mora IS the nucleus); F: the phrase's morae.
            val a1 = feature(A1, label)
            val a2 = feature(A2, label)
            val a3 = feature(A3, label)
            val f1 = feature(F1, label)
            val a2Next = feature(A2, labels[index + 1])
            if (a3 == 1 && a2Next == 1 && phone in MORA_FINAL) {
                // Last mora of this accent phrase, first mora of the next.
                phones.add(ACCENT_PHRASE_BOUNDARY)
            } else if (a1 == 0 && a2Next == a2 + 1 && a2 != f1) {
                // The accent nucleus, and the phrase continues: pitch falls after.
                phones.add(ACCENT_FALL)
            } else if (a2 == 1 && a2Next == 2) {
                // Mora 1 -> 2 of an accent phrase: pitch rises.
                phones.add(ACCENT_RISE)
            }
        }
        return phones
    }

    // The phones as the voice's phonemes: a prosody symbol is one phoneme, and a
    // mapped phone is its IPA split into codepoints (kʲ is k then ʲ), which is
    // how Piper's own frontend returns them.
    fun phonemes(labels: List<String>): List<String> {
        val out = ArrayList<String>()
        for (phone in phones(labels)) {
            if (phone in PROSODY) { out.add(phone); continue }
            val ipa = OPENJTALK_TO_IPA[phone] ?: continue
            var index = 0
            while (index < ipa.length) {
                val cp = ipa.codePointAt(index)
                out.add(String(Character.toChars(cp)))
                index += Character.charCount(cp)
            }
        }
        return out
    }
}
