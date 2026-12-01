package com.sachinbaria.easyvoice

import java.math.BigInteger
import java.text.Normalizer
import java.util.regex.Matcher
import java.util.regex.Pattern
import com.sachinbaria.easyvoice.Py.g

// ==========================================================================
//  TEXT TO IDS FOR THE OTHER VITS VOICES EASY VOICE SPEAKS ITSELF (owner,
//  2026-11-26: "jo acche se chal sakte hain ... Jyada late hi nahin ... fast
//  chalne wale ... vah Sare add kar do"): Ninada's and Meta's MMS. Their
//  models run in PiperEngine like a Piper voice's -- the same split, the same
//  streaming, the same player -- and only the step before the model differs:
//
//  NINADA (gnumanth/ninada 5.1.2, CC-BY-4.0): each language's own character
//  vocabulary, as its studio_g2p.py builds it (pad, punctuation, characters,
//  blank; a character listed twice takes its LAST place, as Python's dict
//  comprehension does), the text cleaned as clean_studio_text does, and the
//  ids interleaved with the blank as studio_text_to_ids does. Long text is cut
//  into the library's own sentence blocks (engine.py split_studio_sentence_
//  blocks, 220 characters, as its stream() asks).
//  Deliberately NOT taken from the library:
//   - the language is the voice's own, never the one its script detection
//     names: a voice cannot switch models, and Easy Voice already sends each
//     script to its own language's voice;
//   - text with letters but none of the voice's script (Latin text to a Hindi
//     voice) is not transliterated by the library's IAST rules: its letters
//     are dropped as any character outside the vocabulary is. Text with no
//     letters at all (digits, punctuation) IS treated as the library treats
//     it (to_native_model_text's digit branch and its IAST punctuation);
//   - a block with no akshara (digits alone) is spoken, not replaced by the
//     library's 0.1 s of room tone: a screen reader must say "5";
//   - no room tone between blocks, no DC blocker, no fades: the model's own
//     sound, scaled as a streamed Piper voice's is.
//
//  MMS (facebook/mms-tts, CC-BY-NC-4.0; the ONNX export of
//  willwade/mms-tts-multilingual-models-onnx): the tokenizer of Hugging Face
//  transformers' VitsTokenizer with normalize = true and no uroman (only
//  languages whose own tokenizer says is_uroman = false are offered): a
//  character outside the vocabulary is lower-cased, anything still outside it
//  is dropped, the ends are stripped, and every id is followed by the blank
//  (id 0). The vocabulary is tokens.txt's first token for each id (sherpa-onnx
//  adds upper-case copies after it). Long text is cut into Ninada's sentence
//  blocks too: MMS has no splitter of its own, and its vocabulary has no
//  punctuation, so one piece per sentence is where its pauses come from.
//
//  Proof: tools/verify/vits/run.sh -- both against the libraries themselves.
// ==========================================================================

// Python's str rules the two ports need (CPython 3.11).
internal object Py {
    // str.isspace(): bidirectional class WS, B or S, or category Zs.
    @JvmStatic fun isSpace(cp: Int): Boolean = when (cp) {
        0x09, 0x0A, 0x0B, 0x0C, 0x0D, 0x1C, 0x1D, 0x1E, 0x1F, 0x20, 0x85, 0xA0, 0x1680,
        0x2028, 0x2029, 0x202F, 0x205F, 0x3000 -> true
        else -> cp in 0x2000..0x200A
    }
    // str.isalpha(): categories Lu, Ll, Lt, Lm, Lo.
    @JvmStatic fun isAlpha(cp: Int): Boolean = Character.isLetter(cp)
    // str.isdigit(): Numeric_Type Decimal (= category Nd) or Digit. The Digit
    // characters that are not Nd, as Python 3.11 (Unicode 14) lists them:
    // superscripts, subscripts, circled and parenthesized digits, Ethiopic,
    // Kharoshthi, Rumi, Brahmi and the digit commas. A No character with a
    // digit's value but Numeric_Type Numeric (Telugu's fraction digits
    // U+0C78..U+0C7E) is NOT a digit there.
    private val DIGIT_NOT_DECIMAL = intArrayOf(
        0x00B2, 0x00B3, 0x00B9, 0x00B9, 0x1369, 0x1371, 0x19DA, 0x19DA, 0x2070, 0x2070, 0x2074, 0x2079,
        0x2080, 0x2089, 0x2460, 0x2468, 0x2474, 0x247C, 0x2488, 0x2490, 0x24EA, 0x24EA, 0x24F5, 0x24FD,
        0x24FF, 0x24FF, 0x2776, 0x277E, 0x2780, 0x2788, 0x278A, 0x2792, 0x10A40, 0x10A43, 0x10E60, 0x10E68,
        0x11052, 0x1105A, 0x1F100, 0x1F10A)
    @JvmStatic fun isDigit(cp: Int): Boolean {
        if (Character.getType(cp) == Character.DECIMAL_DIGIT_NUMBER.toInt()) return true
        var i = 0
        while (i < DIGIT_NOT_DECIMAL.size) { if (cp >= DIGIT_NOT_DECIMAL[i] && cp <= DIGIT_NOT_DECIMAL[i + 1]) return true; i += 2 }
        return false
    }
    @JvmStatic fun codePoints(s: String): IntArray = s.codePoints().toArray()
    @JvmStatic fun length(s: String): Int = s.codePointCount(0, s.length)
    // str.strip()
    @JvmStatic fun strip(s: String): String {
        var start = 0
        var end = s.length
        while (start < end) { val cp = s.codePointAt(start); if (!isSpace(cp)) break; start += Character.charCount(cp) }
        while (end > start) { val cp = s.codePointBefore(end); if (!isSpace(cp)) break; end -= Character.charCount(cp) }
        return s.substring(start, end)
    }
    // re.sub(r"\s+", " ", s)
    @JvmStatic fun collapseSpaces(s: String): String {
        val out = StringBuilder(s.length)
        var inSpace = false
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            if (isSpace(cp)) { if (!inSpace) out.append(' '); inSpace = true } else { out.appendCodePoint(cp); inSpace = false }
            i += Character.charCount(cp)
        }
        return out.toString()
    }
    // Python's re classes for str patterns, as Java regex: \d, \w, \s and \b.
    const val D = "\\p{Nd}"
    const val W = "[\\p{L}\\p{N}_]"
    const val NW = "[^\\p{L}\\p{N}_]"
    const val S = "[\\t\\n\\x0B\\f\\r\\x1C-\\x1F \\x85\\xA0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000]"
    const val NS = "[^\\t\\n\\x0B\\f\\r\\x1C-\\x1F \\x85\\xA0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000]"
    const val B = "(?:(?<=$W)(?!$W)|(?<!$W)(?=$W))"
    @JvmStatic fun compile(regex: String, ignoreCase: Boolean = false): Pattern =
        Pattern.compile(regex, if (ignoreCase) Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE else 0)
    // re.sub with a function.
    @JvmStatic fun sub(pattern: Pattern, text: String, replace: (Matcher) -> String): String {
        val m = pattern.matcher(text)
        if (!m.find()) return text
        val out = StringBuilder(text.length + 16)
        var last = 0
        do {
            out.append(text, last, m.start())
            out.append(replace(m))
            last = m.end()
        } while (m.find())
        out.append(text, last, text.length)
        return out.toString()
    }
    // re.split (Python 3.7+): every match cuts, an empty one too, except an
    // empty match right where the previous match ended.
    @JvmStatic fun split(pattern: Pattern, text: String): List<String> {
        val out = ArrayList<String>()
        val m = pattern.matcher(text)
        var last = 0
        var lastEnd = -1
        while (m.find()) {
            if (m.end() == m.start() && m.start() == lastEnd) continue
            out.add(text.substring(last, m.start()))
            last = m.end()
            lastEnd = m.end()
        }
        out.add(text.substring(last))
        return out
    }
    // A group of a match ("" when it did not take part).
    @JvmStatic fun Matcher.g(index: Int): String = group(index) ?: ""
    // int(s) of a run of decimal digits of any script.
    @JvmStatic fun intOf(s: String): BigInteger {
        val ascii = StringBuilder(s.length)
        var i = 0
        while (i < s.length) { val cp = s.codePointAt(i); ascii.append(Character.forDigit(Character.digit(cp, 10), 10)); i += Character.charCount(cp) }
        return BigInteger(ascii.toString())
    }
}

// ----- Ninada --------------------------------------------------------------
object NinadaText {
    class Spec(val pad: String, val punctuations: String, val characters: String, val blank: String)

    // Generated by tools/vits/gen_ninada_tables.py from ninada 5.1.2's studio_g2p.STUDIO_SPECS.
    private val SPECS: Map<String, Spec> = linkedMapOf(
        "sa" to Spec("\u003c\u0050\u0041\u0044\u003e", "\u0021\u00a1\u0027\u0028\u0029\u002c\u002d\u002e\u003a\u003b\u00bf\u003f\u0020",
            "\u0029\u090a\u092d\u0950\u092c\u096e\u2022\u0914\u0972\u003f\u007a\u096b\u0940\u002f\u0929\u0920\u0905\u0935\u0907\u0027\u002c\u0921\u0933\u0924\u0033\u00b0\u0020\u091e\u094b\u006e\u0906\u092b\u093c\u094a\u091a\u003a\u2024\u091b\u090d\u0908\u003b\u0913\u0075\u0917\u091d\u0932\u0030\u0968\u0946\u0911\u0931\u0021\u0955\u0022\u0028\u092e\u0930\u007c\u0039\u2026\u0928\u002d\u0944\u0941\u0035\u0943\u0939\u0947\u0945\u0903\u090f\u0918\u096d\u0936\u090e\u0031\u0919\u0960\u0902\u0964\u0967\u0937\u096a\u0063\u0949\u0927\u093e\u093d\u200a\u0915\u093f\u0032\u002e\u090b\u0909\u2013\u0942\u0061\u094d\u0938\u096c\u091c\u0916\u0926\u0925\u0966\u0036\u0038\u0923\u0910\u0948\u095e\u0901\u0073\u096f\u0969\u0034\u094c\u0037\u2014\u091f\u092a\u0922\u092f\u090c\u0961\u0962\u0963\u0965",
            "\u003c\u0042\u004c\u004e\u004b\u003e"),
        "hi" to Spec("\u003c\u0050\u0041\u0044\u003e", "\u0021\u00a1\u0027\u0028\u0029\u002c\u002d\u002e\u003a\u003b\u00bf\u003f\u0020",
            "\u096e\u0922\u0940\u096b\u0942\u0029\u092c\u0916\u201d\u0902\u0928\u095a\u0901\u0958\u0919\u0924\u0031\u0964\u0935\u0032\u091f\u0028\u0911\u0913\u0917\u093c\u092b\u091c\u0039\u094d\u0925\u0941\u0959\u0966\u091b\u091e\u0921\u0035\u095c\u0914\u0967\u0948\u091a\u095e\u0930\u0923\u003f\u0950\u0968\u0932\u0960\u0926\u095f\u092e\u2018\u2013\u0022\u0036\u092d\u0949\u0037\u2019\u0908\u092f\u096a\u096d\u0907\u0936\u094b\u0920\u0033\u096f\u0909\u201c\u095b\u0937\u0969\u093f\u094c\u0034\u090a\u0903\u0939\u095d\u090b\u0905\u0945\u0906\u0910\u090f\u0030\u0915\u096c\u0918\u091d\u0927\u0938\u002c\u0027\u0943\u092a\u0947\u0020\u0038\u093e",
            "\u003c\u0042\u004c\u004e\u004b\u003e"),
        "kn" to Spec("\u003c\u0050\u0041\u0044\u003e", "\u0021\u00a1\u0027\u0028\u0029\u002c\u002d\u002e\u003a\u003b\u00bf\u003f\u0020",
            "\u0c86\u0cbd\u002a\u0cac\u0c9a\u0ca0\u0cb8\u0c82\u0cc1\u0ca3\u0cc2\u0cc6\u0c96\u0c94\u0ca2\u0cad\u0028\u0ca1\u0cbf\u0c9d\u0ca6\u0c88\u0cab\u0cca\u0020\u0c9b\u0c85\u0c90\u0c97\u0c89\u003f\u0ca8\u0cc3\u0ca7\u0c87\u0cc0\u0c9c\u0ca5\u0ccc\u0ca4\u0c8a\u0cbe\u0cc7\u0cd5\u0cb9\u0cb7\u0c95\u0cb2\u0cc8\u0c92\u0cb3\u0caf\u002c\u0c9f\u0caa\u0c93\u0c8e\u0027\u0ce6\u0c8b\u0022\u0ccd\u0cb6\u0cb0\u0c98\u0ccb\u0c9e\u0c8f\u0cb5\u0cae",
            "\u003c\u0042\u004c\u004e\u004b\u003e"),
        "ta" to Spec("\u005f", "\u002e\u002c\u0021\u003f\u003b\u0020",
            "\u0b82\u0b83\u0b85\u0b86\u0b87\u0b88\u0b89\u0b8a\u0b8e\u0b8f\u0b90\u0b92\u0b93\u0b94\u0b95\u0b99\u0b9a\u0b9c\u0b9e\u0b9f\u0ba3\u0ba4\u0ba8\u0ba9\u0baa\u0bae\u0baf\u0bb0\u0bb1\u0bb2\u0bb3\u0bb4\u0bb5\u0bb7\u0bb8\u0bb9\u0bbe\u0bbf\u0bc0\u0bc1\u0bc2\u0bc6\u0bc7\u0bc8\u0bca\u0bcb\u0bcc\u0bcd\u0bd7\u0027\u002d\u0028\u0029",
            "\u003c\u0042\u004c\u004e\u004b\u003e"),
        "te" to Spec("\u003c\u0050\u0041\u0044\u003e", "\u0021\u00a1\u0027\u0028\u0029\u002c\u002d\u002e\u003a\u003b\u00bf\u003f\u0020",
            "\u0c06\u0c27\u0c0f\u0c18\u0062\u0c03\u2026\u0c08\u0c21\u0c2e\u0c16\u0c15\u0c32\u0c0a\u2019\u0c26\u0c12\u002c\u003a\u0c24\u0c40\u0c1e\u00b7\u0c17\u0c48\u0c02\u002e\u0c4a\u0c3f\u0c14\u2022\u0c4d\u0c43\u0c2f\u0964\u0c31\u0c42\u002f\u005b\u0c22\u0c47\u0c38\u0c1d\u003b\u0027\u0c1b\u0c41\u002d\u0c1f\u0c28\u0c33\u0c13\u0c10\u0c25\u201c\u0c2d\u0c2a\u0c3e\u0c37\u0c0b\u0c19\u0c4b\u0c20\u2013\u0c09\u0c23\u0021\u0c1c\u0c2c\u0028\u0022\u0c30\u0061\u201d\u0c0e\u0c01\u0c36\u0c07\u0c2b\u007c\u0c05\u0c39\u002a\u2014\u0c4c\u003f\u02bc\u0029\u0c3c\u2018\u0020\u0c35\u0c1a\u0c46\u0c66",
            "\u003c\u0042\u004c\u004e\u004b\u003e"),
        "ml" to Spec("\u003c\u0050\u0041\u0044\u003e", "\u0021\u00a1\u0027\u0028\u0029\u002c\u002d\u002e\u003a\u003b\u00bf\u003f\u0020",
            "\u0d02\u0d03\u0d05\u0d06\u0d07\u0d08\u0d09\u0d0a\u0d0b\u0d0c\u0d0e\u0d0f\u0d10\u0d12\u0d13\u0d14\u0d15\u0d16\u0d17\u0d18\u0d19\u0d1a\u0d1b\u0d1c\u0d1d\u0d1e\u0d1f\u0d20\u0d21\u0d22\u0d23\u0d24\u0d25\u0d26\u0d27\u0d28\u0d29\u0d2a\u0d2b\u0d2c\u0d2d\u0d2e\u0d2f\u0d30\u0d31\u0d32\u0d33\u0d34\u0d35\u0d36\u0d37\u0d38\u0d39\u0d3d\u0d3e\u0d3f\u0d40\u0d41\u0d42\u0d43\u0d46\u0d47\u0d48\u0d4a\u0d4b\u0d4c\u0d4d\u0d57\u0d60\u0d61\u0d66\u0d67\u0d68\u0d69\u0d6a\u0d6b\u0d6c\u0d6d\u0d6e\u0d6f\u0d7a\u0d7b\u0d7c\u0d7d\u0d7e\u0d7f",
            "\u003c\u0042\u004c\u004e\u004b\u003e"),
        "en" to Spec("\u003c\u0050\u0041\u0044\u003e", "\u0021\u00a1\u0027\u0028\u0029\u002c\u002d\u002e\u003a\u003b\u00bf\u003f\u0020",
            "\u00e2\u002c\u0070\u0047\u0059\u0049\u0026\u201c\u0055\u0053\u0037\u0028\u0039\u2026\u005a\u2013\u0076\u0031\u0079\u0061\u0064\u0048\u004e\u0044\u0060\u0040\u006c\u0077\u201d\u0038\u0030\u0074\u0069\u003f\u0034\u0032\u006d\u004f\u0067\u0043\u0045\u005f\u0058\u0052\u004d\u007a\ufe0f\u006b\u0033\u2018\u0056\u0065\u0050\u0035\u006a\u00e8\u0022\u0072\u004b\u0023\u0046\u2019\u0029\u0073\u0063\u0051\u0027\u004a\u00f4\u0066\u0071\u0020\u0078\u0041\u00bb\u0062\u0054\u006f\u0075\u0068\u006e\u0042\u0057\u004c\u0036\u00e0\u00e9",
            "\u003c\u0042\u004c\u004e\u004b\u003e"),
        "mr" to Spec("\u003c\u0050\u0041\u0044\u003e", "\u0021\u00a1\u0027\u0028\u0029\u002c\u002d\u002e\u003a\u003b\u00bf\u003f\u0020",
            "\u0029\u090a\u092d\u0950\u092c\u096e\u2022\u0914\u0972\u003f\u007a\u096b\u0940\u002f\u0929\u0920\u0905\u0935\u0907\u0027\u002c\u0921\u0933\u0924\u0033\u00b0\u0020\u091e\u094b\u006e\u0906\u092b\u093c\u094a\u091a\u003a\u2024\u091b\u090d\u0908\u003b\u0913\u0075\u0917\u091d\u0932\u0030\u0968\u0946\u0911\u0931\u0021\u0955\u0022\u0028\u092e\u0930\u007c\u0039\u2026\u0928\u002d\u0944\u0941\u0035\u0943\u0939\u0947\u0945\u0903\u090f\u0918\u096d\u0936\u090e\u0031\u0919\u0960\u0902\u0964\u0967\u0937\u096a\u0063\u0949\u0927\u093e\u093d\u200a\u0915\u093f\u0032\u002e\u090b\u0909\u2013\u0942\u0061\u094d\u0938\u096c\u091c\u0916\u0926\u0925\u0966\u0036\u0038\u0923\u0910\u0948\u095e\u0901\u0073\u096f\u0969\u0034\u094c\u0037\u2014\u091f\u092a\u0922\u092f\u090c\u0961\u0962\u0963\u0965",
            "\u003c\u0042\u004c\u004e\u004b\u003e"),
        "bn" to Spec("\u003c\u0050\u0041\u0044\u003e", "\u0021\u00a1\u0027\u0028\u0029\u002c\u002d\u002e\u003a\u003b\u00bf\u003f\u0020",
            "\u098f\u09be\u09b8\u09ce\u09a2\u098a\u099a\u09dd\u09b0\u0996\u09f0\u0998\u09dc\u098b\u0022\u0994\u09b9\u09a8\u09ac\u09ad\u0985\u09a0\u09cd\u0983\u09cc\u099b\u09c3\u09bf\u09a1\u09bc\u0995\u09a4\u09c0\u09c7\u0993\u09b2\u0982\u002c\u0020\u099c\u0989\u003f\u09a5\u099e\u0027\u09ab\u09c1\u0986\u0990\u09df\u0987\u09c2\u09c8\u09af\u0997\u0981\u0999\u099d\u0964\u0988\u09d7\u09a3\u09b7\u09a7\u09b6\u099f\u09aa\u09a6\u09cb\u09ae\u098c\u09bd\u09c4\u09e0\u09e1\u09e6\u09e7\u09e8\u09e9\u09ea\u09eb\u09ec\u09ed\u09ee\u09ef",
            "\u003c\u0042\u004c\u004e\u004b\u003e"),
        "gu" to Spec("\u003c\u0050\u0041\u0044\u003e", "\u0021\u00a1\u0027\u0028\u0029\u002c\u002d\u002e\u003a\u003b\u00bf\u003f\u0020",
            "\u0aa7\u0a8b\u0ab2\u0aed\u0a89\u0a8a\u0a9d\u0a88\u0a9b\u0a8d\u0aa4\u0036\u0a97\u0947\u0aab\u201c\u0037\u0038\u0a96\u0aa5\u0930\u0aaf\u0a9c\u0aa8\u0ae7\u0ab3\u0aa3\u002c\u0ac9\u007d\u0a9e\u0aea\u0a94\u0ab6\u0a9a\u0033\u0abe\u0ae6\u0022\u0028\u0ac5\u0acd\u0aae\u0ab7\u0ae0\u0ae9\u0ab8\u2018\u0905\u0a87\u0aa0\u0ac1\u0915\u0aeb\u0aa6\u0acb\u0ab0\u0027\u0ac0\u0aaa\u0ac8\u0aec\u0abc\u092e\u0a86\u201d\u0acc\u0034\u0029\u0ac2\u0abf\u0ab9\u007b\u0a91\u0a93\u0020\u0a95\u0aa2\u0a83\u0032\u0ac3\u0ac7\u0ab5\u0aad\u093f\u003f\u0a85\u0a8f\u0035\u0aef\u0a98\u0a9f\u0a82\u0aa1\u0a90\u0031\u0aee\u0a81\u0aac\u2019\u0030\u0039\u0ae8\u0a8c\u0a99\u0abd\u0ac4\u0ad0\u0ae1",
            "\u003c\u0042\u004c\u004e\u004b\u003e"),
        "pa" to Spec("\u003c\u0050\u0041\u0044\u003e", "\u0021\u00a1\u0027\u0028\u0029\u002c\u002d\u002e\u003a\u003b\u00bf\u003f\u0020",
            "\u0a01\u0a02\u0a03\u0a05\u0a06\u0a07\u0a08\u0a09\u0a0a\u0a0f\u0a10\u0a13\u0a14\u0a15\u0a16\u0a17\u0a18\u0a19\u0a1a\u0a1b\u0a1c\u0a1d\u0a1e\u0a1f\u0a20\u0a21\u0a22\u0a23\u0a24\u0a25\u0a26\u0a27\u0a28\u0a2a\u0a2b\u0a2c\u0a2d\u0a2e\u0a2f\u0a30\u0a32\u0a35\u0a38\u0a39\u0a3c\u0a3e\u0a3f\u0a40\u0a41\u0a42\u0a47\u0a48\u0a4b\u0a4c\u0a4d\u0a5c\u0a70\u0a71\u0a72\u0a73\u0a66\u0a67\u0a68\u0a69\u0a6a\u0a6b\u0a6c\u0a6d\u0a6e\u0a6f",
            "\u003c\u0042\u004c\u004e\u004b\u003e"),
        "or" to Spec("\u003c\u0050\u0041\u0044\u003e", "\u0021\u00a1\u0027\u0028\u0029\u002c\u002d\u002e\u003a\u003b\u00bf\u003f\u0020",
            "\u0b01\u0b02\u0b03\u0b05\u0b06\u0b07\u0b08\u0b09\u0b0a\u0b0b\u0b0c\u0b0f\u0b10\u0b13\u0b14\u0b15\u0b16\u0b17\u0b18\u0b19\u0b1a\u0b1b\u0b1c\u0b1d\u0b1e\u0b1f\u0b20\u0b21\u0b22\u0b23\u0b24\u0b25\u0b26\u0b27\u0b28\u0b2a\u0b2b\u0b2c\u0b2d\u0b2e\u0b2f\u0b30\u0b32\u0b33\u0b35\u0b36\u0b37\u0b38\u0b39\u0b3c\u0b3d\u0b3e\u0b3f\u0b40\u0b41\u0b42\u0b43\u0b44\u0b47\u0b48\u0b4b\u0b4c\u0b4d\u0b56\u0b57\u0b5f\u0b60\u0b61\u0b71\u0b66\u0b67\u0b68\u0b69\u0b6a\u0b6b\u0b6c\u0b6d\u0b6e\u0b6f",
            "\u003c\u0042\u004c\u004e\u004b\u003e")
    )

    // The languages a Ninada voice is made for.
    @JvmStatic val LANGUAGES: Set<String> get() = SPECS.keys

    // One language's vocabulary (studio_g2p._build_studio_vocabs): pad, the
    // punctuation, the characters, blank -- each a code point except pad and
    // blank; a character listed twice keeps its last place.
    class Vocab(private val ids: Map<String, Int>, val padId: Int, val blankId: Int) {
        fun id(token: String): Int? = ids[token]
    }
    private val vocabs = HashMap<String, Vocab>()
    @JvmStatic fun vocab(lang: String): Vocab = synchronized(vocabs) {
        vocabs.getOrPut(lang) {
            val spec = SPECS[lang] ?: throw IllegalArgumentException("no Ninada language " + lang)
            val list = ArrayList<String>()
            list.add(spec.pad)
            for (cp in Py.codePoints(spec.punctuations)) list.add(String(Character.toChars(cp)))
            for (cp in Py.codePoints(spec.characters)) list.add(String(Character.toChars(cp)))
            list.add(spec.blank)
            val map = HashMap<String, Int>(list.size * 2)
            list.forEachIndexed { index, token -> map[token] = index }
            Vocab(map, map.getValue(spec.pad), map.getValue(spec.blank))
        }
    }

    // _SCRIPT_RANGES: a language's script, for "does the text have it".
    private val SCRIPT_RANGES: Map<String, IntRange> = mapOf(
        "sa" to 0x0900..0x097F, "hi" to 0x0900..0x097F, "mr" to 0x0900..0x097F,
        "bn" to 0x0980..0x09FF, "pa" to 0x0A00..0x0A7F, "gu" to 0x0A80..0x0AFF,
        "or" to 0x0B00..0x0B7F, "ta" to 0x0B80..0x0BFF, "te" to 0x0C00..0x0C7F,
        "kn" to 0x0C80..0x0CFF, "ml" to 0x0D00..0x0D7F, "en" to 0x0041..0x007A
    )
    // g2p.BRAHMIC_BASES, in its order.
    private val BRAHMIC_BASES: List<Pair<IntRange, String>> = listOf(
        0x0900..0x097F to "devanagari", 0x0980..0x09FF to "bengali", 0x0A00..0x0A7F to "gurmukhi",
        0x0A80..0x0AFF to "gujarati", 0x0B00..0x0B7F to "odia", 0x0B80..0x0BFF to "tamil",
        0x0C00..0x0C7F to "telugu", 0x0C80..0x0CFF to "kannada", 0x0D00..0x0D7F to "malayalam"
    )
    private val SCRIPT_FOR_LANG = mapOf("kn" to "kannada", "hi" to "devanagari", "mr" to "devanagari", "ta" to "tamil",
        "te" to "telugu", "ml" to "malayalam", "en" to "latin", "bn" to "bengali", "gu" to "gujarati", "pa" to "gurmukhi", "or" to "odia")

    // g2p.detect_script_and_lang's script: the Brahmic script most of the
    // text's code points are in (the first of a tie, in BRAHMIC_BASES' order of
    // first counting), else "iast" when it has an IAST letter, else "latin".
    private fun detectScript(text: String): String {
        val counts = LinkedHashMap<String, Int>()
        for (cp in Py.codePoints(text)) {
            for ((range, name) in BRAHMIC_BASES) if (cp in range) { counts[name] = (counts[name] ?: 0) + 1; break }
        }
        if (counts.isEmpty()) {
            val lower = text.lowercase()
            return if ("\u0101\u012b\u016b\u1e5b\u1e5d\u1e37\u015b\u1e63\u1e6d\u1e0d\u1e47\u1e45\u00f1\u1e41\u1e25".any { lower.contains(it) }) "iast" else "latin"
        }
        var best: String? = null
        var bestCount = -1
        for ((name, count) in counts) if (count > bestCount) { best = name; bestCount = count }
        return best ?: "latin"
    }

    // g2p.iast_to_devanagari for text with NO letters (the only text this port
    // sends there): white space, | and / (danda), ' and \u2019 (avagraha), - , .
    // (a hyphen) and digits are kept as the library keeps them; anything else
    // is dropped.
    private fun iastWithoutLetters(text: String): String {
        val s = Normalizer.normalize(Py.strip(text), Normalizer.Form.NFC).lowercase()
        val cps = Py.codePoints(s)
        val out = StringBuilder()
        var i = 0
        while (i < cps.size) {
            val cp = cps[i]
            when {
                Py.isSpace(cp) -> { out.append(' '); i++ }
                cp == '|'.code || cp == '/'.code -> {
                    if (i + 1 < cps.size && cps[i + 1] == cp) { out.append('\u0965'); i += 2 } else { out.append('\u0964'); i++ }
                }
                cp == '\''.code || cp == 0x2019 -> { out.append('\u093d'); i++ }
                cp == '-'.code || cp == ','.code || cp == '.'.code -> { out.append('-'); i++ }
                Py.isDigit(cp) -> { out.appendCodePoint(cp); i++ }
                else -> i++
            }
        }
        return out.toString()
    }

    // g2p._devanagari_to_target_script, for text with no letters (never "en":
    // English text is not converted).
    private val TAMIL_FOLD = mapOf(
        0x0916 to "\u0915", 0x0917 to "\u0915", 0x0918 to "\u0915", 0x091B to "\u091a", 0x091D to "\u091c",
        0x0920 to "\u091f", 0x0921 to "\u091f", 0x0922 to "\u091f", 0x0925 to "\u0924", 0x0926 to "\u0924", 0x0927 to "\u0924",
        0x092B to "\u092a", 0x092C to "\u092a", 0x092D to "\u092a", 0x0936 to "\u0938", 0x090B to "\u0930\u093f",
        0x0943 to "\u0930\u093f", 0x0902 to "\u092e\u094d", 0x0903 to "")
    private fun devanagariToTarget(dev: String, lang: String): String {
        if (lang == "hi" || lang == "mr") return dev.replace("\u0964", " ").replace("\u0965", " ")
        val base = mapOf("sa" to 0x0C80, "kn" to 0x0C80, "ta" to 0x0B80, "te" to 0x0C00, "ml" to 0x0D00,
            "bn" to 0x0980, "pa" to 0x0A00, "gu" to 0x0A80, "or" to 0x0B00)[lang] ?: 0x0C80
        var s = dev.replace("\u0901", "\u0902")
        if (lang == "bn" || lang == "or") s = s.replace("\u0935", "\u092c")
        else if (lang == "pa") s = s.replace("\u0937", "\u0936").replace("\u090b", "\u0930\u093f").replace("\u0943", "\u0930\u093f")
        if (lang == "ta") {
            val folded = StringBuilder()
            for (cp in Py.codePoints(s)) { val f = TAMIL_FOLD[cp]; if (f != null) folded.append(f) else folded.appendCodePoint(cp) }
            s = folded.toString()
        }
        val out = StringBuilder()
        for (cp in Py.codePoints(s)) {
            if (cp == 0x0964 || cp == 0x0965) { out.append(' '); continue }
            if (cp == 0x093C) { if (lang == "bn" || lang == "pa" || lang == "or") out.appendCodePoint(base + 0x3C); continue }
            if (cp in 0x0901..0x0963) {
                val target = base + (cp - 0x0900)
                val type = Character.getType(target)
                val letterOrMark = Character.isLetter(target) || type == Character.NON_SPACING_MARK.toInt() ||
                    type == Character.COMBINING_SPACING_MARK.toInt() || type == Character.ENCLOSING_MARK.toInt()
                if (letterOrMark) out.appendCodePoint(target)
            } else out.appendCodePoint(cp)
        }
        return out.toString()
    }

    // g2p.to_native_model_text for text with no letters and none of the
    // voice's script (lang is never "sa" or "en" here).
    private fun nativeWithoutLetters(text: String, lang: String, detected: String): String {
        val raw = Normalizer.normalize(text, Normalizer.Form.NFC)
        val phonemic = if (detected == "iast" || detected == "latin") iastWithoutLetters(text) else text
        var native = if (Py.codePoints(raw).any { Py.isDigit(it) }) raw else devanagariToTarget(phonemic, lang)
        // (Hindi's delete_hindi_schwa leaves a text with no letters as it is.)
        if (lang == "ml") native = native.replace("\u0d4c", "\u0d57").replace("\u0d0b", "\u0d31\u0d41")
        else if (lang == "te") native = native.replace("\u0c0b", "\u0c30\u0c41").replace("\u0c19", "\u0c02")
        val digits = StringBuilder()
        for (cp in Py.codePoints(native)) {
            var mapped: String? = null
            for ((range, _) in BRAHMIC_BASES) {
                val lo = range.first
                if (cp in (lo + 0x66)..(lo + 0x6F)) {
                    mapped = if (lang == "pa") String(Character.toChars(0x0A66 + (cp - (lo + 0x66)))) else (cp - (lo + 0x66)).toString()
                    break
                }
            }
            if (mapped == null && lang == "pa" && cp in '0'.code..'9'.code) mapped = String(Character.toChars(0x0A66 + (cp - '0'.code)))
            if (mapped != null) digits.append(mapped) else digits.appendCodePoint(cp)
        }
        native = PUNCT_TO_SPACE.matcher(digits.toString()).replaceAll(" ")
        return Py.strip(Py.collapseSpaces(native))
    }
    private val PUNCT_TO_SPACE: Pattern = Pattern.compile("[\\u0964\\u0965|.,;:!?]+")

    // ----- English (studio_g2p._normalize_english_text) ---------------------

    private val EN_ONES = arrayOf("zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine",
        "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen")
    private val EN_TENS = arrayOf("", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")
    private val EN_ORD = mapOf("one" to "first", "two" to "second", "three" to "third", "five" to "fifth",
        "eight" to "eighth", "nine" to "ninth", "twelve" to "twelfth")
    private val TRILLION: BigInteger = BigInteger.valueOf(1_000_000_000_000L)

    @JvmStatic fun intToWords(n: BigInteger): String {
        if (n.signum() < 0) return "minus " + intToWords(n.negate())
        if (n >= TRILLION) return n.toString().map { EN_ONES[it - '0'] }.joinToString(" ")
        return intToWords(n.toLong())
    }
    private fun intToWords(n: Long): String {
        if (n < 20) return EN_ONES[n.toInt()]
        if (n < 100) { val t = (n / 10).toInt(); val r = (n % 10).toInt(); return if (r == 0) EN_TENS[t] else EN_TENS[t] + " " + EN_ONES[r] }
        if (n < 1000) { val h = (n / 100).toInt(); val r = n % 100; return if (r == 0L) EN_ONES[h] + " hundred" else EN_ONES[h] + " hundred " + intToWords(r) }
        if (n in 1900..2099 && n % 100 != 0L && n !in 2001..2009) {
            val hi = n / 100; val lo = n % 100
            val loStr = if (lo < 10) "oh " + EN_ONES[lo.toInt()] else intToWords(lo)
            return intToWords(hi) + " " + loStr
        }
        if (n < 1_000_000) { val k = n / 1000; val r = n % 1000; return if (r == 0L) intToWords(k) + " thousand" else intToWords(k) + " thousand " + intToWords(r) }
        if (n < 1_000_000_000) { val m = n / 1_000_000; val r = n % 1_000_000; return if (r == 0L) intToWords(m) + " million" else intToWords(m) + " million " + intToWords(r) }
        val b = n / 1_000_000_000; val r = n % 1_000_000_000
        return if (r == 0L) intToWords(b) + " billion" else intToWords(b) + " billion " + intToWords(r)
    }
    private fun ordinalToWords(n: BigInteger): String {
        val words = intToWords(n).split(' ').toMutableList()
        val last = words[words.size - 1]
        words[words.size - 1] = EN_ORD[last] ?: if (last.endsWith("y")) last.dropLast(1) + "ieth" else last + "th"
        return words.joinToString(" ")
    }
    private fun digitWord(cp: Int): String = EN_ONES[Character.digit(cp, 10)]

    private val D = Py.D
    private val B = Py.B
    private val S = Py.S
    private val UNIT_RULES: List<Pair<Pattern, String>> = listOf(
        Py.compile("(?<=$D)$S*kHz$B", true) to " kilohertz",
        Py.compile("(?<=$D)$S*MHz$B", true) to " megahertz",
        Py.compile("(?<=$D)$S*GHz$B", true) to " gigahertz",
        Py.compile("${B}kHz$B", true) to "kilohertz",
        Py.compile("${B}MHz$B", true) to "megahertz",
        Py.compile("${B}GHz$B", true) to "gigahertz",
        Py.compile("(?<=$D)$S*Hz$B", true) to " hertz",
        Py.compile("(?<=$D)$S*ms$B", true) to " milliseconds",
        Py.compile("(?<=$D)$S*MB$B", true) to " megabytes",
        Py.compile("(?<=$D)$S*GB$B", true) to " gigabytes",
        Py.compile("(?<=$D)$S*KB$B", true) to " kilobytes"
    )
    private val ORDINAL = Py.compile("$B($D{1,12})(st|nd|rd|th)$B", true)
    private val LOWER_UPPER = Py.compile("([a-z])([A-Z])")
    private val CAPS_WORD = Py.compile("([A-Z]+)([A-Z][a-z])")
    private val LETTER_DIGIT = Py.compile("([A-Za-z])($D)")
    private val DIGIT_LETTER = Py.compile("($D)([A-Za-z])")
    private val ABBREVIATIONS: List<Pair<Pattern, String>> = listOf(
        "${B}mrs\\." to "missus", "${B}mr\\." to "mister", "${B}ms\\." to "miss", "${B}dr\\." to "doctor",
        "${B}prof\\." to "professor", "${B}st\\." to "saint", "${B}vs\\." to "versus", "${B}inc\\." to "incorporated",
        "${B}corp\\." to "corporation", "${B}ltd\\." to "limited", "${B}co\\." to "company", "${B}jr\\." to "junior",
        "${B}sr\\." to "senior", "${B}dept\\." to "department", "${B}univ\\." to "university", "${B}no\\." to "number",
        "${B}approx\\." to "approximately", "${B}etc\\." to "et cetera", "${B}e\\.g\\." to "for example",
        "${B}i\\.e\\." to "that is", "${B}rs\\." to "rupees", "${B}cached$B" to "cashed", "${B}caches$B" to "cashes",
        "${B}caching$B" to "cashing", "${B}cache$B" to "cash"
    ).map { (regex, words) -> Py.compile(regex, true) to words }
    private val THOUSANDS_COMMA = Py.compile("(?<=$D),(?=$D{3}$B)")
    private val CURRENCY_DECIMAL = Py.compile("([\\x24\u20ac\u20b9])($D+)\\.($D{2})$B")
    private val CURRENCY_WHOLE = Py.compile("([\\x24\u20ac\u20b9])($D+)$B")
    private val DOTTED = Py.compile("$B$D+(?:\\.$D+)+$B")
    private val WHOLE_NUMBER = Py.compile("$B($D{1,12})$B")

    private fun currencyNames(symbol: String): Array<String> = when (symbol) {
        "$" -> arrayOf("dollar", "dollars", "cent", "cents")
        "\u20ac" -> arrayOf("euro", "euros", "cent", "cents")
        else -> arrayOf("rupee", "rupees", "paise", "paise")
    }

    @JvmStatic fun normalizeEnglish(text: String): String {
        var t = text
        for ((pattern, words) in UNIT_RULES) t = Py.sub(pattern, t) { words }
        t = Py.sub(ORDINAL, t) { ordinalToWords(Py.intOf(it.g(1))) }
        t = Py.sub(LOWER_UPPER, t) { it.g(1) + " " + it.g(2) }
        t = Py.sub(CAPS_WORD, t) { it.g(1) + " " + it.g(2) }
        t = Py.sub(LETTER_DIGIT, t) { it.g(1) + " " + it.g(2) }
        t = Py.sub(DIGIT_LETTER, t) { it.g(1) + " " + it.g(2) }
        for ((pattern, words) in ABBREVIATIONS) t = Py.sub(pattern, t) { words }
        t = Py.sub(THOUSANDS_COMMA, t) { "" }
        t = Py.sub(CURRENCY_DECIMAL, t) { m ->
            val names = currencyNames(m.g(1))
            val whole = Py.intOf(m.g(2))
            val cents = Py.intOf(m.g(3))
            val parts = ArrayList<String>()
            if (whole.signum() > 0 || cents.signum() == 0) parts.add(intToWords(whole) + " " + (if (whole == BigInteger.ONE) names[0] else names[1]))
            if (cents.signum() > 0) {
                val sub = if (cents == BigInteger.ONE) names[2] else names[3]
                parts.add(if (parts.isNotEmpty()) "and " + intToWords(cents) + " " + sub else intToWords(cents) + " " + sub)
            }
            parts.joinToString(" ")
        }
        t = Py.sub(CURRENCY_WHOLE, t) { m ->
            val names = currencyNames(m.g(1))
            val value = Py.intOf(m.g(2))
            intToWords(value) + " " + (if (value == BigInteger.ONE) names[0] else names[1])
        }
        t = t.replace("&", " and ").replace("%", " percent ").replace("\u20b9", " rupees ").replace("$", " dollars ").replace("\u20ac", " euros ")
        t = Py.sub(DOTTED, t) { m ->
            val parts = m.group().split('.')
            if (parts.size == 2) {
                intToWords(Py.intOf(parts[0])) + " point " + Py.codePoints(parts[1]).joinToString(" ") { digitWord(it) }
            } else parts.joinToString(" point ") { p ->
                when {
                    p == "0" -> "zero"
                    Py.length(p) > 1 && p.startsWith("0") -> Py.codePoints(p).joinToString(" ") { digitWord(it) }
                    else -> intToWords(Py.intOf(p))
                }
            }
        }
        t = Py.sub(WHOLE_NUMBER, t) { intToWords(Py.intOf(it.g(1))) }
        return t
    }

    // ----- cleaning (studio_g2p.clean_studio_text) ---------------------------

    private val SANSKRIT_ACCENTS = Pattern.compile("[\\u0951-\\u0954\\u1cd0-\\u1cff]")
    private val SA_AVAGRAHA = Pattern.compile("${Py.S}*\\u093d+")
    private val AUX_SYMBOLS = Pattern.compile("[<>()\\[\\]\\x22]+")  // \x22: the double quote
    private val KN_VISARGA_I = Pattern.compile("\\u0cbf\\u0c83(?=[${Py.S.drop(1).dropLast(1)},.;:!?\\u0964\\u0965]|$)")
    private val KN_VISARGA_U = Pattern.compile("\\u0cc1\\u0c83(?=[${Py.S.drop(1).dropLast(1)},.;:!?\\u0964\\u0965]|$)")
    private val KN_VISARGA = Pattern.compile("\\u0c83(?=[${Py.S.drop(1).dropLast(1)},.;:!?\\u0964\\u0965]|$)")
    private val TRAILING_CLAUSE = Pattern.compile("[,;${Py.S.drop(1).dropLast(1)}]+$")
    private val TRAILING_SENTENCE = Pattern.compile("[.,!?;${Py.S.drop(1).dropLast(1)}]+$")
    private val MALAYALAM_CHILLU = listOf(
        "\u0d23\u0d4d\u200d" to "\u0d7a", "\u0d28\u0d4d\u200d" to "\u0d7b", "\u0d30\u0d4d\u200d" to "\u0d7c",
        "\u0d32\u0d4d\u200d" to "\u0d7d", "\u0d33\u0d4d\u200d" to "\u0d7e", "\u0d15\u0d4d\u200d" to "\u0d7f",
        "\u0d23\u0d4d\u200c" to "\u0d7a", "\u0d28\u0d4d\u200c" to "\u0d7b", "\u0d30\u0d4d\u200c" to "\u0d7c",
        "\u0d32\u0d4d\u200c" to "\u0d7d", "\u0d33\u0d4d\u200c" to "\u0d7e", "\u0d15\u0d4d\u200c" to "\u0d7f"
    )

    @JvmStatic fun clean(text: String, lang: String): String {
        val lc = lang
        var t = Py.strip(Normalizer.normalize(text, Normalizer.Form.NFC))
        if (t.isEmpty()) return ""
        if (lc == "en") {
            t = normalizeEnglish(t)
        } else {
            val range = SCRIPT_RANGES.getValue(lc)
            val cps = Py.codePoints(t)
            if (cps.none { it in range } && cps.none { Py.isAlpha(it) }) {
                // No letters and none of the voice's script: the library's own
                // conversion (to_native_model_text), which for such text only
                // touches digits and punctuation. Text with letters of another
                // script is NOT converted (see the head of this file).
                t = if (lc == "sa") iastWithoutLetters(t) else nativeWithoutLetters(t, lc, detectScript(t))
            }
        }
        when (lc) {
            "sa" -> {
                t = SANSKRIT_ACCENTS.matcher(t).replaceAll("")
                t = SA_AVAGRAHA.matcher(t).replaceAll("\u093d")
                t = t.replace("||", "\u0965").replace("|", "\u0964")
            }
            "hi" -> {
                t = SANSKRIT_ACCENTS.matcher(t).replaceAll("")
                t = t.replace("||", "\u0964").replace("|", "\u0964").replace("\u0964\u0964", "\u0964")
            }
            "mr" -> {
                t = SANSKRIT_ACCENTS.matcher(t).replaceAll("")
                t = t.replace("\u0965", "\u0964")
            }
            "bn" -> t = t.replace("\u09f1", "\u09ac").replace("\u0965", "\u0964")
            "gu" -> t = t.replace("\u0965", ".").replace("\u0964", ".")
            "pa" -> {
                t = t.replace("\u0a74", "\u0a07\u0a71\u0a15 \u0a13\u0a05\u0a70\u0a15\u0a3e\u0a30")
                t = t.replace("\u0965", ".").replace("\u0964", ".")
            }
            "or" -> t = t.replace("\u0965", ".").replace("\u0964", ".")
            "kn" -> {
                t = KN_VISARGA_I.matcher(t).replaceAll("\u0cbf\u0cb9\u0cbf")
                t = KN_VISARGA_U.matcher(t).replaceAll("\u0cc1\u0cb9\u0cc1")
                t = KN_VISARGA.matcher(t).replaceAll("\u0cb9")
                t = t.replace("\u0c83", "\u0cb9\u0ccd")
                t = t.replace("\u0c99\u0ccd\u0cae", "\u0c82\u0c97\u0ccd\u0cae")
                t = t.replace("\u0c99\u0ccd", "\u0c82").replace("\u0c99", "\u0c82\u0c97")
                t = t.replace("\u0cb1", "\u0cb0").replace("\u0cc4", "\u0cc3").replace("\u0cde", "\u0cb3").replace("\u0cd6", "\u0cc8")
                    .replace("\u0ce0", "\u0c8b").replace("\u0c8c", "\u0cb2").replace("\u0ce1", "\u0cb2").replace("\u0c81", "\u0c82")
            }
            "ta" -> t = t.replace("\u0bd0", "\u0b93\u0bae\u0bcd").replace("\u0bb6", "\u0bb8")
            "ml" -> {
                for ((sequence, atomic) in MALAYALAM_CHILLU) t = t.replace(sequence, atomic)
                t = t.replace("\u0d4e", "\u0d7c").replace("\u0d54", "\u0d02").replace("\u0d3a", "\u0d31").replace("\u0d44", "\u0d43")
            }
        }
        t = t.replace("\u200c", "").replace("\u200d", "").replace("\ufeff", "")
        t = t.replace("\u201c", "\"").replace("\u201d", "\"").replace("\u2018", "'").replace("\u2019", "'")
            .replace("\u2013", " ").replace("\u2014", ", ").replace("\u2026", ".").replace(";", ",").replace(":", ",").replace("-", " ")
        if (lc in setOf("kn", "ta", "te", "ml", "en", "gu", "pa", "or")) t = t.replace("\u0965", ".").replace("\u0964", ".")
        else if (lc in setOf("hi", "mr", "bn")) t = t.replace("\u0965", "\u0964")
        t = t.lowercase()
        t = AUX_SYMBOLS.matcher(t).replaceAll("")
        t = Py.strip(Py.collapseSpaces(t))
        if ((lc == "ml" || lc == "ta") && t.isNotEmpty()) {
            if (t.endsWith(",")) {
                val stem = Py.strip(TRAILING_CLAUSE.matcher(t).replaceAll(""))
                if (stem.isNotEmpty()) t = "$stem ,"
            } else {
                val stem = Py.strip(TRAILING_SENTENCE.matcher(t).replaceAll(""))
                if (stem.isNotEmpty()) t = "$stem . ."
            }
        }
        return t
    }

    // studio_text_to_ids, in the voice's own language: the blank, then each
    // character's id followed by the blank.
    @JvmStatic fun ids(text: String, lang: String): LongArray {
        val vocab = vocab(lang)
        val raw = ArrayList<Int>()
        for (cp in Py.codePoints(clean(text, lang))) vocab.id(String(Character.toChars(cp)))?.let { raw.add(it) }
        if (raw.isEmpty()) raw.add(vocab.id(" ") ?: vocab.padId)
        val out = LongArray(raw.size * 2 + 1) { vocab.blankId.toLong() }
        for (i in raw.indices) out[2 * i + 1] = raw[i].toLong()
        return out
    }

    // ----- sentence blocks (engine.split_studio_sentence_blocks) -------------

    private const val BLOCK_CHARS = 220
    private val SPACE_INNER = Py.S.drop(1).dropLast(1)
    private val ABBREV_PROTECT = Py.compile("$B(?:Dr|Mr|Mrs|Ms|Prof|St|vs|Inc|Corp|Ltd|Co|Jr|Sr|Dept|Univ|No|etc|e\\.g|i\\.e|ie|approx|Rs)\\.", true)
    private val BLOCK_SPLIT = Py.compile(
        "(?<=\\|\\|)(?:${Py.S}+|(?=[^$SPACE_INNER|]))" +
        "|(?<=[\\u0964\\u0965])(?:${Py.S}+|(?=[^$SPACE_INNER\\u0964\\u0965]))" +
        "|(?<=[\\n.?!])(?:${Py.S}+|(?=[^$SPACE_INNER\\p{Nd}.?!,]))")
    private val PUNCT_ONLY = Py.compile("[\\u0964\\u0965|.?!;,$SPACE_INNER\\-\\u2014\\u2013:\\ue000]+")
    private val CLAUSE_SPLIT = Py.compile("(?<=[,:;\\u2014\\u2013])${Py.S}+")

    // The text of a chunk as the library cuts it before each model run: whole
    // sentences, at most BLOCK_CHARS characters, a long one cut at its commas or
    // between words.
    @JvmStatic fun blocks(text: String): List<String> {
        val cleaned = Py.strip(Py.collapseSpaces(text))
        if (cleaned.isEmpty()) return emptyList()
        val max = maxOf(80, BLOCK_CHARS)
        val protected = Py.sub(ABBREV_PROTECT, cleaned) { it.group().replace(".", "\ue000") }
        val rawBlocks = ArrayList<String>()
        for (part in Py.split(BLOCK_SPLIT, protected)) {
            val p = Py.strip(part)
            if (p.isEmpty()) continue
            if (PUNCT_ONLY.matcher(p).matches()) {
                if (rawBlocks.isNotEmpty()) rawBlocks[rawBlocks.size - 1] = rawBlocks.last() + " " + p
                continue
            }
            if (Py.length(p) <= max) rawBlocks.add(p) else rawBlocks.addAll(splitLong(p, max))
        }
        val merged = ArrayList<String>()
        for (item in rawBlocks) {
            if (merged.isNotEmpty() && Py.length(merged.last()) < 10 && Py.length(merged.last()) + 1 + Py.length(item) <= max) {
                merged[merged.size - 1] = merged.last() + " " + item
            } else merged.add(item)
        }
        val out = merged.map { it.replace("\ue000", ".") }
        return out.ifEmpty { listOf(cleaned) }
    }

    // engine._split_long_unpunctuated
    private fun splitLong(segment: String, max: Int): List<String> {
        val text = Py.strip(segment)
        if (Py.length(text) <= max) return if (text.isNotEmpty()) listOf(text) else emptyList()
        val subParts = Py.split(CLAUSE_SPLIT, text)
        if (subParts.size > 1) {
            val packed = ArrayList<String>()
            var cur = ""
            for (sp in subParts) {
                val s = Py.strip(sp)
                if (s.isEmpty()) continue
                if (cur.isEmpty()) cur = s
                else if (Py.length(cur) + 1 + Py.length(s) <= max) cur = "$cur $s"
                else { packed.addAll(splitLong(cur, max)); cur = s }
            }
            if (cur.isNotEmpty()) packed.addAll(splitLong(cur, max))
            if (packed.size >= 2 && wordCount(packed.last()) <= 2 &&
                Py.length(packed[packed.size - 2]) + 1 + Py.length(packed.last()) <= (max * 1.2).toInt()) {
                val tail = packed.removeAt(packed.size - 1)
                packed[packed.size - 1] = packed.last() + " " + tail
            }
            return packed
        }
        val words = text.split(' ')
        val length = Py.length(text)
        val chunks = maxOf(2, ceilDiv(length, maxOf(40, max)))
        val target = ceilDiv(length, chunks)
        val out = ArrayList<String>()
        var buf = ""
        for (w in words) {
            if (buf.isEmpty()) buf = w
            else if (Py.length(buf) + 1 + Py.length(w) <= target || out.size == chunks - 1) buf = "$buf $w"
            else { out.add(buf); buf = w }
        }
        if (buf.isNotEmpty()) out.add(buf)
        if (out.size >= 2 && wordCount(out.last()) <= 2) {
            val tail = out.removeAt(out.size - 1)
            out[out.size - 1] = out.last() + " " + tail
        }
        return out
    }
    private fun ceilDiv(a: Int, b: Int): Int = (a + b - 1) / b
    // len(s.split()): runs of white space.
    private fun wordCount(s: String): Int {
        var count = 0
        var inWord = false
        for (cp in Py.codePoints(s)) { if (Py.isSpace(cp)) inWord = false else { if (!inWord) count++; inWord = true } }
        return count
    }

    // A chunk's model inputs: one per sentence block.
    @JvmStatic fun pieces(text: String, lang: String): List<LongArray> = blocks(text).map { ids(it, lang) }

    // The text a voice's split is checked with (never spoken): `sample` (Piper's
    // test sentence for the language) when the voice reads at least eight of its
    // characters, else letters of the voice's own vocabulary in words of four --
    // so the check runs the model on real input in the voice's own script.
    // (Piper has no sentence for most of these languages, and the English name
    // it fell back to is no input for an Indic voice.)
    @JvmStatic fun calibration(lang: String, sample: String): String {
        val vocab = vocab(lang)
        val space = vocab.id(" ")?.toLong()
        if (sample.isNotEmpty()) {
            val ids = ids(sample, lang)
            if ((1 until ids.size step 2).count { ids[it] != space } >= 8) return sample
        }
        val spec = SPECS.getValue(lang)
        return VitsCalibration.wordsOf(Py.codePoints(spec.characters).filter { Character.isLetter(it) }.map { String(Character.toChars(it)) })
    }
}

// Letters in words of four, at most 32 -- a split check's input (see
// NinadaText.calibration and MmsText.calibration).
internal object VitsCalibration {
    @JvmStatic fun wordsOf(letters: List<String>): String =
        letters.distinct().take(32).chunked(4).joinToString(" ") { it.joinToString("") }.ifEmpty { "a" }
}

// ----- MMS -------------------------------------------------------------------
object MmsText {
    // A voice's vocabulary from its tokens.txt ("<token> <id>" a line; the token
    // can be a space): the first token of each id is the model's own, as Meta's
    // vocab.json has it (the export adds upper-case copies after it). `pad` is
    // id 0's token -- the tokenizer's pad_token, a character of the language in
    // most voices (Hindi's is \u092b); `language` is the voice's ISO 639-3 code.
    class Vocab(val ids: Map<String, Int>, val multi: List<String>, val pad: String, val language: String)

    @JvmStatic fun parseTokens(text: String, language: String = ""): Vocab {
        val byId = java.util.TreeMap<Int, String>()
        for (line in text.split('\n')) {
            val l = line.removeSuffix("\r")
            if (l.isEmpty()) continue
            val cut = l.lastIndexOf(' ')
            if (cut < 0) continue
            val id = l.substring(cut + 1).toIntOrNull() ?: continue
            byId.putIfAbsent(id, l.substring(0, cut))
        }
        val ids = LinkedHashMap<String, Int>()
        for ((id, token) in byId) ids.putIfAbsent(token, id)
        return Vocab(ids, ids.keys.filter { Py.length(it) > 1 }, byId[0] ?: "", language)
    }

    // VitsTokenizer's tokenize (normalize = true, no uroman, no phonemizer):
    // prepare_for_tokenization, then the split on its special tokens, then
    // _tokenize with add_blank on each piece. The pad token is a special token,
    // so where it is in the text it is one token with no blank of its own: its
    // neighbours' blanks stand beside it (at the ends, and between two pads,
    // there is one blank fewer than interspersing every character would give).
    // Empty when nothing of the text is in the vocabulary.
    @JvmStatic fun ids(text: String, vocab: Vocab): LongArray {
        // normalize_text: a vocabulary token where one starts, else the
        // character lower-cased.
        val normalized = StringBuilder(text.length)
        var i = 0
        outer@ while (i < text.length) {
            for (token in vocab.multi) if (text.startsWith(token, i)) { normalized.append(token); i += token.length; continue@outer }
            val cp = text.codePointAt(i)
            val one = String(Character.toChars(cp))
            if (vocab.ids.containsKey(one)) normalized.append(one) else normalized.append(one.lowercase())
            i += Character.charCount(cp)
        }
        // _preprocess_char: Romanian's comma-below t as its cedilla t.
        val prepared = if (vocab.language == "ron") normalized.toString().replace("\u021b", "\u0163") else normalized.toString()
        // Only the vocabulary's characters, the ends stripped.
        val kept = StringBuilder(prepared.length)
        for (cp in Py.codePoints(prepared)) { val one = String(Character.toChars(cp)); if (vocab.ids.containsKey(one)) kept.append(one) }
        val filtered = Py.strip(kept.toString())
        val out = ArrayList<Long>(filtered.length * 2 + 1)
        val padId = (vocab.ids[vocab.pad] ?: 0).toLong()
        var start = 0
        while (start <= filtered.length) {
            val at = if (vocab.pad.isEmpty()) -1 else filtered.indexOf(vocab.pad, start)
            val end = if (at < 0) filtered.length else at
            if (end > start) {
                out.add(0L)
                for (cp in Py.codePoints(filtered.substring(start, end))) {
                    out.add((vocab.ids[String(Character.toChars(cp))] ?: 0).toLong())
                    out.add(0L)
                }
            }
            if (at < 0) break
            out.add(padId)
            start = at + vocab.pad.length
        }
        return out.toLongArray()
    }

    // A chunk's model inputs: one per sentence block (Ninada's splitter: MMS
    // has none), a block with nothing to say left out.
    @JvmStatic fun pieces(text: String, vocab: Vocab): List<LongArray> =
        NinadaText.blocks(text).map { ids(it, vocab) }.filter { it.isNotEmpty() }

    // The text a voice's split is checked with (never spoken), as
    // NinadaText.calibration: `sample` when the voice reads at least eight of
    // its characters, else letters of its own vocabulary.
    @JvmStatic fun calibration(vocab: Vocab, sample: String): String {
        val space = vocab.ids[" "]?.toLong()
        if (sample.isNotEmpty() && ids(sample, vocab).count { it != 0L && it != space } >= 8) return sample
        return VitsCalibration.wordsOf(vocab.ids.keys.filter { Py.length(it) == 1 && Character.isLetter(it.codePointAt(0)) })
    }
}
