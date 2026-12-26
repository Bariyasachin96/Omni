# The reader's differences from the recorded core, named one by one

`tools/verify/oldnewreplay/run.sh` walks oldnew's 104,640 cases through the Kotlin port and
compares every answer against `tools/verify/oldnew/corpus/oldnew.corpus.gz`, which is what the
C++ core in this tree answered before it was deleted.

At base `5a2680f6` it compares **115,104** answers (one per case, plus one more per A row for the
fold) and **1,686** of them differ. **On landing/fixedSlots at ca628a9b it is 506**: P 0, Q 0,
A-windowed 506, A-fold 0. A count is not a verdict. This file names every difference, says where
it is, and says what was decided about it.

Nothing here is inferred from a sample: each family below was read from
`EV_DUMP=/tmp/diffs.txt tools/verify/oldnewreplay/run.sh`, which writes every differing case with
its id, its text and both answers.

## F1 - an unpaired surrogate (1,152 rows) - DECIDED AND FIXED

Where: P 768 and Q 384 - every one of the 36 P/Q rows of the 4 texts that carry an unpaired
surrogate (`lone high \uD800 in the middle`, `\uDC00 lone low at the start`, `trailing lone high
\uD83D`, `\u0928\u092E\u0938\u094D\u0924\u0947 \uDE00 ...`), in all 8 language sets.

The recording keeps ONE record and the surrogate is a `?` inside it. The port cut the text into
three records at the surrogate and gave the surrogate's record the non-Latin fallback as its
language - a voice switch to Hindi for one garbage character.

**The `?` is the core's own decision, not a transport artifact.** `processDirect` encoded its
String with `javaUtf8Bytes` before cutting a chunk (`tts_engine_core.cpp:1558`, used at 1671), and
that encoder writes "a surrogate with no partner as '?', which is what the JDK and Android's
libcore write for malformed input" (owner, 2026-10-01). So the chunker never saw a surrogate in
the core. The port read the String straight into the chunker and was the first version of this
program to see one.

Decision: **the port follows the recording.** An unpaired surrogate is not text; giving it a run
of its own invents a language for a character that has none, and it hands the engine a lone
surrogate, which a UTF-8 encoder turns into a replacement byte or an error. `JavaUtf8.text` does
the one step the core did for itself, at `PortDirect.records`'s seam, and `JavaUtf8Test` pins it.
Measured after the fix: **F1 1,152 -> 0.**

## F2 - "नंबर 9876543210" is named hi by the core and mr by the port - THIS READER'S, NOT THE PORT'S

Was 28 rows: P 24 and A-fold 4, block 589, text `\u0928\u0902\u092C\u0930 9876543210`, the one
language set where Hindi and Marathi are both enabled. **Now 0.**

The port does not differ from the core here. The difference was this reader's own state, and the
experiment that showed it ran the port alone in one process:

    1. "नंबर 9876543210" fresh                                 -> mr
    2. a sure Hindi sentence, then the same target             -> hi   (the recording's answer)
    3. the same target after re-publishing the hints           -> mr

oldnew/main.cpp publishes `setDetectSets` and `setLanguageHints` BEFORE its texts loop - once per
language set - so the core kept one hint state, and one process-wide ScriptContext, across all 327
texts of a set. A not-sure unit (this text is one lettered word, and Devanagari's kSureWords is 3)
is read in "the language the script was last read in". The reader published the setters once per
BLOCK, and a new HintState CLEARS ScriptContext, so every block started empty and the unit fell
through to CLD2's pick, mr. The core, with the context its set had built, answered hi. Same CLD2
answer, same letter mask, different state.

The mask was the obvious suspect and the wrong one: `lettersAllow` was never reached, because the
context comes first in the not-sure chain.

## F3 - the windowed detector names where the core answered UNKNOWN (416 rows) - 404 DECIDED, 12 OPEN

Unchanged by the F2 fix: these did not move when the context was made right, so they are their own
rows and not F2's question in another path.

Where: A-windowed, all at `dis=0` (advanced detection ON), over 59 texts - emoji sequences,
variation selectors, math alphanumerics, a BOM, a leading no-break space. The port answers
`en` 344, `hi` 70, `mr` 2.

**404 of the 416: the port's answer is the language the recording's own fallback named first.**
The core said UNKNOWN and fell through to the fold, whose first span is `en` for those texts; the
port answers `en` from the window and never reaches the fold. Same language, different path - the
phone speaks what it would have spoken.

Decision: **ship the port's answer for those 404, as a named departure.** The reason is not that
the port is newer: it is that the reading is identical to the one the core itself produced on the
fallback path, and only the route differs.

The other **12** are a row of their own and are NOT covered by that reason: the port says `hi`
where the recording's fold names `en` first (`Hello नमस्ते`, `Hello 12345 नमस्ते`, ...). Open.

## F4 - both programs name a language, and they differ (90 rows) - 8 DECIDED, 82 OPEN

Where: A-windowed, `dis=0`. The pairs, counted: `en->hi` 66, `en->gu` 4, `ar->en` 4,
`zh-Hant->zh` 4, `ja->zh` 4, `hi->mr` 2, `ur->ar` 2, `fa->ar` 2.

Three different things are inside this one count and they are not decided together:

- **`ar->en` on `\uFEFF123 Hello` (4 rows) - the port is right, the recording is wrong.** A BOM,
  digits and the word Hello, and the core answered **Arabic**. This is the first place the corpus
  is wrong rather than merely different: until here the recording was the reference by
  definition, and this is where it stops being automatically right. The port answers English.
- **`zh-Hant->zh` and `ja->zh` (8 rows) - the port's, decided.** The recording carries a code
  with a script subtag, or names Japanese for a text of kanji and digits. The port answers a
  plain language from the enabled set, which is the only shape a three-letter engine set can use.
- **`en->hi` 66, `en->gu` 4, `hi->mr` 2, `ur->ar` 2, `fa->ar` 2 (76 rows) - open, and their own
  rows.** They did NOT move when F2's context bug was fixed, so they are not F2 in another path:
  mixed-script texts where the recording names the Latin part and the port names the other script,
  in the windowed answer rather than in the span walk.

## What this means for the gate

P, Q and A-fold are zero, so the whole remaining difference is the windowed detector's answer:
506 of 115,104.

The gate cannot be `differ == 0` while any of the above is open, and a gate that is red for known
reasons teaches people to ignore it. When the families are decided the reader gets a departures
list - family, exact count, and the reason - and passes only when every difference is one of the
named ones, with each family's count matched exactly, so a new difference of a known kind cannot
hide inside a known bucket. That is the speakpipe baseline's shape, not a tolerance.

Until then this is a reader, not a gate: it is run by hand with `EV_DUMP` and read.
