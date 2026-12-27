# Where "correct" and the core disagree, and what I recommend

The governing rule from 2026-12-23 13:35: a.java is not the authority and the
core is not the authority, and neither is parity. What a character is and which
script it belongs to are facts. Which *language* a piece of text is written in is
an inference, and an inference has to carry a stated reason. Where a reference
happens to be right we agree with it because it is right.

The family table is the candidate set for that inference: the character's script
(or its identity, where the script alone is not enough) narrows the languages,
and the set the user has enabled decides. Nothing in the table claims that a
character *is* a language; it says which languages would explain it.

## Reason classes for the table's rows

- **script** - the character's Script property names a script, and the family is
  that script's languages. 7,986 code points, where a.java has no answer at all.
  The reason is the UCD's Script property, which is a fact, not an inference.
- **candidate set** - a Latin, Cyrillic, Greek, Arabic or Devanagari letter that
  one or more languages write. The family lists them as candidates in the
  reference's order; the enabled set picks. The diacritic narrows the candidates
  (a-grave is written by French, Catalan and Occitan) but does not name a
  language, and the table does not pretend it does.
- **no vote** - the character carries no language information at all: digits,
  punctuation, symbols, emoji, and the twelve below. It answers nothing, so the
  surrounding text decides.

## The disagreements, with a recommendation each

1. **The twelve fall-through rows** - U+2126 OHM SIGN, U+212A KELVIN SIGN,
   U+212B ANGSTROM SIGN, U+2132 TURNED CAPITAL F, U+214E TURNED SMALL F, and the
   seven Latin ligatures U+FB00-FB06.
   *Core today:* they vote for a language, chosen by whichever branch's gate was
   open - "en" under Latin, "el" for Ohm under Greek, "vi" under CJK for the
   ordinal indicator. *Correct:* one is a unit symbol (kelvin), one is a unit and
   a Greek letter at once (ohm), one is a unit named after a person (angstrom),
   two are phonetic notation (turned F), and the seven are typography (ff, fi,
   fl, ffi, ffl, long s t, st). None of them says anything about the language.
   **Recommendation: removed, as now.** User impact: none; they stop voting and
   the surrounding text decides. No mispronunciation is fixed by this.

2. **U+0933 LLA.** *Core today:* the Devanagari branch carves the code point out
   and answers "mr". *Correct, and decided 2026-12-23:* the behaviour stays and the
   mechanism changes. LLA is Devanagari's letter, and Marathi is what it is
   evidence for: Marathi writes it, Konkani writes it, Nepali transliteration
   writes it, and Hindi quoting a Marathi name writes it. It is rare enough
   elsewhere to be a real signal. So the row is a candidate set of the languages
   that write it - `mr|kok,ne`, Marathi first - with that reason recorded in
   tools/unicode/gen_families.py, not a code-point carve-out inside a branch.
   a.java's own answer is `mr|mr,kok`; ours adds Nepali, which is the only place
   the two differ and the only place a set with Nepali but not Marathi would
   notice. User impact: none in the fifteen sets the gate runs.

3. **Digits.** *Core today:* `0`-`9` return the FAMILY_DIGIT set (en, es, fr, de,
   it, pt, ru, ja, zh, ko, ar, hi). *Decided 2026-12-23 13:42:* a digit is not a
   language marker in any script, so no digit votes - every Nd code point in every
   script, 770 of them. The rows are gone; the rule is stated in the generator.
   *The trace, which is why this changes nothing a user hears:* the digit set is
   consulted only in the family ladder, which is called only from
   `scriptLangForCpFiltered`, which is called only with
   `firstValidCodePointU16(...)` - and that function skips Java whitespace, every
   Nd digit and Latin punctuation. Measured: "1234", "12,345", "1.2.3" and " 42 "
   all return -1, so the family is never asked about a digit; "3 apples" returns
   'a' and "123abc" returns 'a'. So a digits-only utterance already never reached
   the twelve-language set - it was dead code. What fills the gap is the user's own
   answer: `detectWindowThenAggregate` finds the windowed answer unknown, the
   aggregate detector has nothing to weigh, and `IsoCodes.toIso3(detected) ?:
   autoModeF` resolves to the auto-mode language the user set. A known answer
   instead of a pick out of twelve, which is what it already was.

4. **Punctuation and symbols treated as Latin buffer.** *Core today:*
   `isLatinBufferCp` counts U+2000-206F and U+20A0-20CF as Latin, so punctuation
   keeps a Latin run together but also flushes a non-Latin run at every comma.
   *Correct in principle:* punctuation belongs to no script. *Measured, and NOT
   done:* making punctuation neutral - a third state that leaves the chunker's
   buffer as it was - changes **35,880 of 202,176 segmenter cases** and pushes the
   pound-sign count from 270 to 864. The reason is that the buffer has only two
   states today, Latin and not: a neutral character does not merge runs, it exposes
   every symbol between two Latin runs as a non-Latin run of its own, so chunking
   gets finer everywhere. "Hello 😀 world" becomes three chunks - "Hello 😀", " ",
   "world" - where it was one. That is a different chunker, not a more correct one.
   **Recommendation: leave the buffer alone until the span walk is in.** The rule
   that would work needs three states AND a lookahead to the next non-neutral
   character, so that a neutral character is carried across instead of flushing.
   That is a change to the chunker's rule with its own measurement, not a table
   swap, and it should not ride along with a range replacement. The code was
   written, measured and reverted; the tree is at b37b86b.

5. **Emoji and symbols answer "zz".** *Core today:* a family with no languages.
   *Correct:* they carry no language. **Recommendation: keep - it is already the
   no-vote answer, and "zz" is how the family type spells it.**

## What is not on this list

The a.java candidate sets for accented letters (a-grave French, n-tilde Spanish,
sharp s German) are reasonable as *candidate sets* and the enabled set decides
between them, so they stay. Where they would be wrong - a claim that a character
names a language - the table does not make that claim.

Anything the span walk turns up gets added here with the same shape: what the
core does, what is correct, the recommendation, and whether a user would hear it.

6. **firstValidCodePointU16 tests the UTF-16 unit, not the character. REVERSED
   2026-12-25: THE CORE'S UNIT TEST IS WHAT SHIPS. Read this before "fixing" it.**
   *What the core does:* the skip test (whitespace, Nd digit, Latin punctuation) is
   applied to the 16-bit unit, so for a character above U+FFFF it tests a surrogate,
   which is never a digit, and answers the character. An astral digit - Osmanya,
   U+10D40-10D69, the mathematical digits - is therefore not skipped.
   *This note first recommended decoding first and testing the character*, and the
   port was written that way. The corpus then found the case that decides it: a
   window beginning with an astral digit, where the core answers UNKNOWN and the
   decode-first port answered "en" - two cases, same text, different voice. Parity
   with the core is the behaviour the app ships and the thing the replay corpus
   records, so the port was brought back to the unit test on 2026-12-25, and
   `Detection.firstValidCodePoint` says so in its own comment.
   *Why the corpus beats this note:* the note argued from what a digit means; the
   corpus measures what the app does. A correct-looking difference that changes an
   answer is a behaviour change and needs its own decision, not a bug fix. The
   asymmetry is real and stays named here: an astral Nd digit at the start of a
   window is not skipped, so it can vote for a script, while every BMP digit is
   skipped. User impact: none observed - no recorded case has an astral digit as
   the first character of a window.
