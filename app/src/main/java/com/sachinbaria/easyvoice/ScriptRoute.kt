package com.sachinbaria.easyvoice

// A RUN THE CHOSEN VOICE CANNOT SAY IS ROUTED, NOT DROPPED (2026-12-28).
//
// Mixed and multilingual cut a text into script runs and give each run the voice for its own language
// (MixChunker.build, SpanNamer). The other readings do not: auto and Google take one language for a whole locale
// span, and none mode (deleted 2026-12-30, owner, through main) took the requested language for the whole text, so a
// Latin word inside a Chinese sentence
// reaches the Chinese voice as one string. zh_CN-chaowen-medium's frontend is pinyin: it counts the Latin letters
// and says nothing (measured on this tree, 2026-12-28: Pinyin.tokens("iPhone") answers no tokens with
// droppedLatin = 6), and its id map holds pinyin syllables, not one English IPA mark, so eSpeak's phonemes cannot
// be merged into that voice the way HebrewFrontend merges them into the Hebrew one. The word was not
// mispronounced, it was absent, and silence is the one thing this app may not do.
//
// SO THIS IS THE ROUTE, the one mixed mode already takes: the text is walked with the same script walk
// (Spans.scanScriptRuns), a run whose script the chunk's own voice cannot say is cut out, and it is spoken by the
// first language in the user's own list whose voice CAN say it. Every other run stays in the chunk's language, so
// the rest of the utterance is still spoken by the voice the user chose -- which is why this is a route and not a
// substitute voice: replacing the whole chunk's voice to rescue one word would read the user's own text in a
// language they did not choose.
internal object ScriptRoute {

    // One piece of a routed text: the text, the language that speaks it, and whether it left the chunk's language.
    class Piece(val text: String, val lang: String, val routed: Boolean)

    // WHICH FRONTENDS DROP A SCRIPT, BY phoneme_type. Only the rows a measurement stands behind are here, and the
    // list is the whole of the app's knowledge of what a voice can say: a type that is absent answers "says it",
    // because the voice was given the text and nothing in this app drops it.
    //
    //   pinyin     Han only. Latin letters are counted in droppedLatin and not spoken (Pinyin.kt, step 4), and the
    //              id map (85 symbols) has no English IPA, so neither the letters nor eSpeak's answer for them can
    //              reach the model (measured 2026-12-28).
    //   espeak     eSpeak NG phonemizes whatever it is given; a Latin word inside another script's sentence comes
    //   lithuanian back as letters eSpeak knows, and the Lithuanian voices differ only in one substitution.
    //   text       the codepoint frontend, which has no phonemizer to drop anything.
    //   hebrew     HebrewFrontend cuts every non-Hebrew run and hands it to eSpeak (2026-12-27), so it says them.
    //
    // JAPANESE AND THAI ARE NOT ROWS: they are not in SPOKEN_PHONEME_TYPES, so no voice of theirs is spoken at all,
    // and their frontends are a separate piece of work with native libraries behind them.
    fun dropsScript(phonemeType: String, script: Int): Boolean = when (phonemeType) {
        "pinyin" -> script == 1
        else -> false
    }

    // THE ROUTE ITSELF. `lang` is the language the chunk would be spoken in; `candidates` the languages a refused
    // run may be handed to, in the order they are tried; `canSay(language, script)` is the voice's own answer for a
    // language, which is what makes this the same question for every mode and every voice.
    //
    // A list of one piece means nothing had to move, and the caller must leave the chunk exactly as it was: that is
    // the common case (an English voice reading English, a Chinese voice reading Chinese) and it must not cost a
    // chunk boundary, a second utterance or a second voice.
    fun route(
        text: String,
        lang: String,
        candidates: List<String>,
        canSay: (String, Int) -> Boolean,
    ): List<Piece> {
        if (text.isEmpty()) return listOf(Piece(text, lang, false))
        val runs = ArrayList<ScriptRun>()
        Spans.scanScriptRuns(text, runs)
        if (runs.isEmpty()) return listOf(Piece(text, lang, false))

        // Where each run goes. A run the chunk's voice can say stays; a run it cannot goes to the first candidate
        // that can, and when no candidate can, it stays where it was -- the tree's behaviour, and the caller logs it
        // rather than pretending the word will be spoken.
        val destination = ArrayList<String>(runs.size)
        var routed = false
        for (run in runs) {
            if (canSay(lang, run.script)) { destination.add(lang); continue }
            val other = candidates.firstOrNull { it != lang && canSay(it, run.script) }
            if (other != null) { destination.add(other); routed = true } else destination.add(lang)
        }
        if (!routed) return listOf(Piece(text, lang, false))

        // One piece per group of neighbouring runs that go to the same place. The offsets are the runs' own, so
        // every character of the text is in exactly one piece and in its own order.
        val pieces = ArrayList<Piece>()
        var start = 0
        for (i in runs.indices) {
            if (i + 1 < runs.size && destination[i + 1] == destination[i]) continue
            val end = if (i + 1 < runs.size) runs[i + 1].start else text.length
            if (end > start) pieces.add(Piece(text.substring(start, end), destination[i], destination[i] != lang))
            start = end
        }
        return if (pieces.isEmpty()) listOf(Piece(text, lang, false)) else pieces
    }
}
