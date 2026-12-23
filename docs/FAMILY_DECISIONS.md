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

3. **ASCII digits vote for a language.** *Core today:* `0`-`9` return the
   FAMILY_DIGIT set (en, es, fr, de, it, pt, ru, ja, zh, ko, ar, hi). *Correct:*
   a digit is not a language marker in any script; every language writes 0-9.
   **Recommendation: digits do not vote.** This is the one that would be
   user-visible: an utterance that is only digits ("1234") currently picks a
   voice from that list; with no vote, the detector and the surrounding text
   decide. I am not making this change on my own - it changes what a user hears
   for numeric-only text, so it is his call.

4. **Punctuation and symbols treated as Latin buffer.** *Core today:*
   `isLatinBufferCp` counts U+2000-206F, U+20A0-20CF and Latin-1 punctuation as
   Latin. *Correct:* punctuation belongs to no script; the chunker's buffer rule
   should read the punctuation table, which it now can. **Recommendation: keep
   the block in the chunker only as long as the chunker's gate is unchanged, and
   move it with the span walk.** User impact: chunk grouping only, no voice
   change measured.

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
