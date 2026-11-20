package com.sachinbaria.easyvoice

import android.icu.text.CollationElementIterator
import android.icu.text.Collator
import android.icu.text.RuleBasedCollator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalLocale
import java.util.Locale

// SEARCH THAT IGNORES CASE AND ACCENTS THE WAY THE PHONE'S LANGUAGE DOES (owner,
// 2026-11-20: "jo kuchh hand-written hai ... classes ke through"). The Languages
// screen and the Add app list matched `label.lowercase().contains(query.lowercase())`:
// case was ignored and accents were not, so "francais" did not find "Français" and
// "bokmal" did not find "Norwegian Bokmål".
//
// The phone language's own Collator decides it now -- the class the lists are
// sorted with (LangStore.sortedByName): every LETTER is replaced by its primary
// collation weights, which carry neither case nor accents, and the query's weights
// must appear in the label's. Primary weights are the Collator's notion of "the
// same letter" in that language: Spanish keeps ñ apart from n, Turkish ı from i,
// as their alphabets do.
//
// LETTER BY LETTER, not ICU's StringSearch and not the weights of the whole text --
// measured with ICU4J 79.1, the library behind Android's own Collator, over the
// language names of 48 phone languages and a few app names, every start of every
// word typed as shown and in lower case (tools/verify/namesearch):
//   * StringSearch matches only whole grapheme clusters, so a Devanagari, Tamil,
//     Thai or Burmese name disappeared while its first joined letter was being
//     typed -- "फ़" did not find "फ़्रेंच": 2,302 of 379,874 typed starts not found,
//     1,421 of 14,256,000 pairs the old search found lost;
//   * the weights of the whole text keep the language's contractions (Hungarian
//     "cs", Tamil consonant + pulli, Thai pre-vowels), with the same effect (1,684);
//   * one letter at a time: typed starts not found 0, pairs lost 0, and 4,868
//     pairs found that the old search missed (a letter typed without its accent,
//     and other letters the language counts as the same).
class NameSearch(locale: Locale) {
    private val collator = Collator.getInstance(locale) as RuleBasedCollator
    private val letters = HashMap<Int, IntArray>()

    // The text's primary weights, letter after letter.
    fun weights(text: String): IntArray {
        var out = IntArray(text.length + 4)
        var count = 0
        var at = 0
        while (at < text.length) {
            val letter = text.codePointAt(at)
            at += Character.charCount(letter)
            for (weight in letters.getOrPut(letter) { letterWeights(letter) }) {
                if (count == out.size) out = out.copyOf(count * 2)
                out[count++] = weight
            }
        }
        return out.copyOf(count)
    }

    // One letter alone: its collation elements' primary parts, the ignorable ones
    // (accents, case and other marks the language does not count) left out.
    private fun letterWeights(letter: Int): IntArray {
        val elements = collator.getCollationElementIterator(String(Character.toChars(letter)))
        var out = IntArray(2)
        var count = 0
        var element = elements.next()
        while (element != CollationElementIterator.NULLORDER) {
            val primary = CollationElementIterator.primaryOrder(element)
            if (primary != 0) {
                if (count == out.size) out = out.copyOf(count * 2)
                out[count++] = primary
            }
            element = elements.next()
        }
        return out.copyOf(count)
    }

    companion object {
        // True when `query` appears in `label`, both as weights().
        @JvmStatic
        fun holds(label: IntArray, query: IntArray): Boolean {
            if (query.isEmpty()) return true
            var start = 0
            while (start + query.size <= label.size) {
                var at = 0
                while (at < query.size && label[start + at] == query[at]) at++
                if (at == query.size) return true
                start++
            }
            return false
        }
    }
}

// Which rows a list's search leaves on screen: every row for an empty query, else
// the rows whose label holds it (NameSearch). The phone's language is Compose's
// LocalLocale, so a change of language re-reads the labels (lint
// NonObservableLocale, as the lowercasing before it); the labels' weights are
// worked out once per list, the query's once per change.
@Composable
fun rememberNameMatch(labels: List<String>, query: String): (Int) -> Boolean {
    val locale = LocalLocale.current.platformLocale
    val search = remember(locale) { NameSearch(locale) }
    val labelWeights = remember(labels, search) { labels.map { search.weights(it) } }
    val queryWeights = remember(query, search) { search.weights(query) }
    return { index -> query.isEmpty() || NameSearch.holds(labelWeights[index], queryWeights) }
}
