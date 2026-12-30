# The port against the recorded core: what differed, what it was, and what is left

`tools/verify/oldnewreplay/run.sh` walks oldnew's 104,640 cases through the Kotlin port and
compares every answer against `tools/verify/oldnew/corpus/oldnew.corpus.gz`, which is what the C++
core in this tree answered before it was deleted. 115,104 comparisons (one per case, plus one more
per A row for the fold).

**Today: 0 differ. P 0/62,784, Q 0/31,392, A-windowed 0/10,464, A-fold 0/10,464.** The port answers
what the core answered, everywhere the corpus covers.

Getting there took three reader bugs, one port fix, and one discovery about the corpus itself. Each
is here because the next person will meet the same shapes.

## 1. The reader's own bugs (32,802 -> 1,686)

- **Hints published as ISO3** instead of the two-letter set oldnew/main.cpp publishes
  (`setLanguageHints(arr(set))`). A span the hint used to name came back unknown.
- **An iso map published** that main.cpp never published and that the core starts without.
- **The A-windowed comparison** compared the port's whole array against the recording's first
  element. The recorded element 0 is `answer \x01 log` (tts_engine_core.cpp:2510) and the elements
  after it are the fold's spans, which are part of the answer.

## 2. F1 - the unpaired surrogate (1,152 rows, fixed in the port)

The four corpus texts carrying an unpaired surrogate differed in every one of their 36 P/Q rows, in
all 8 language sets. The recording keeps ONE record with a `?` in it; the port cut three records at
the surrogate and gave the surrogate's record the non-Latin fallback as its language - a voice
switch to Hindi for one garbage character, and a lone surrogate handed to the engine, which a UTF-8
encoder turns into a replacement byte or an error.

**The `?` is the core's own decision, not a transport artifact.** `processDirect` encoded its String
with `javaUtf8Bytes` before cutting a chunk (tts_engine_core.cpp:1558, used at 1671), and that
encoder writes "a surrogate with no partner as '?', which is what the JDK and Android's libcore
write for malformed input" (owner, 2026-10-01). The chunker never saw a surrogate in the core.

Fixed in `JavaUtf8.text`, applied at `PortDirect.records`'s seam, pinned by `JavaUtf8Test`.
Measured: 1,152 -> 0. **Unchanged by everything below**: the re-record left every P and Q row
byte-identical, so this finding stands exactly as measured.

## 3. F2 - "नंबर 9876543210", hi in the recording and mr in the port (28 rows) - the READER's

The port does not differ from the core here. Run in one process, one hint state:

    1. "नंबर 9876543210" fresh                            -> mr
    2. a sure Hindi sentence, then the same target         -> hi   (the recording's answer)
    3. the same target after re-publishing the hints       -> mr

oldnew/main.cpp publishes `setDetectSets` and `setLanguageHints` BEFORE its texts loop - once per
language set - so the core kept one hint state, and one process-wide ScriptContext, across all 327
texts of a set. A not-sure unit (this text is one lettered word; Devanagari's kSureWords is 3) is
read in "the language the script was last read in". The reader published the setters once per BLOCK,
and a new HintState CLEARS ScriptContext, so every block started empty and the unit fell through to
CLD2's pick, mr.

A harness that publishes them once per block and a core that publishes them once per set are running
DIFFERENT PROGRAMS, and the difference shows up only in the not-sure chain. Nobody would find that
from the numbers: it needed one case run twice in one process with one variable changed.

## 4. The 506 windowed differences - the CORPUS's, and the corpus is now re-recorded

After F1 and F2 the reader still found 506 differences, all in the windowed answer. They split into
six families by shape, and each was given a count and a reason. Every one of them was the recording's.

The evidence is the core's own log, which is INSIDE the corpus: element 0 of every recorded A row
carries it after a `\x01`. Case 796, text "OTP 483920 है, किसी को मत बताना 🔒":

    [CLD2] cld2DetectWindow windowLen=34 ... snip='OTP 483920 है...'
    [CLD2] cld2DetectWindow rawOut='hi|OTP 483920 है, ...' → result=hi
    [SCRIPT] a.e cp=U+4f → en

CLD2 answered `hi` and the core took it as its tentative result; then the [SCRIPT] line fired for the
window's first character, `O`, and gave `en` - which is what the corpus records. That line only runs
when the CLD2 answer is not a language the caller has, and the caller's set was `{hin, eng, guj}`.
The core's `toIso3` maps a two-letter code only when the iso map has it (tts_engine_core.cpp:1744,
the map starts EMPTY at 1743), and **the recorder never published one**. So `hi` stayed `hi`, missed
the set, and the gate rejected it. The port asks Locale, answers `hin`, and accepts. The app
publishes that map at startup (LangStore), so the core never runs that way on a phone.

494 of the 506 differing A rows show exactly this - a two-letter rawOut followed by a [SCRIPT] line.
The corpus was recording a state the product is never in.

**So it was re-recorded** (the commit that replaces it says what the first recording got wrong):
main.cpp now publishes the app's mapping, and the new corpus is byte-identical across two runs with
the same traversal - 327 texts, 8 sets, T=2616 P=62784 Q=31392 A=10464, 104,640 cases - and a
manifest that carries an `iso-map` line so its provenance says which state the answers came from.

**Blast radius, measured by diffing the two recordings row by row: 1,976 rows changed and every one
is an A row. Not one P or Q row changed.**

## The gate

The reader is a gate, and the gate is a table in `CorpusCheck.kt`, not a tolerance:

- **The list is empty**, because there is nothing to excuse: against the re-recorded corpus every
  comparison agrees.
- **The mechanism stays**, because it is the part that can fail. A difference today belongs to no
  family, so it fails BY NAME, and naming one is a decision with a reason and a count.
- It passes only when every difference belongs to a named family, each family's count is exact, and
  the counts add up to the run's own differ count.

Run both ways, not just the green one: PASS at `differ=0 departures=0`, and against the OLD corpus it
fails with every family listed by name and `THE LIST DOES NOT ADD UP: the families name 0, this run
has 506`.

## 5. The dual arm retired, and the family that makes a mode deletion say its name (31,392 rows, 2026-12-30)

The owner deleted dual and multilingual mode on 2026-12-30, and this harness went red the moment it did: Q
31,200/31,392, every one a `dual=1` case where the recording has an answer and the port has nothing, because the
port no longer has a dual path to answer with. That is not a defect in the port and not a threshold that moved. It
is a recording of a mode the app no longer has meeting a port that no longer implements it.

So the Q arm - the dual half of this traversal, `for (dual in 0..1)` - is RETIRED, and the retirement is a counted,
printed fact rather than a quiet skip: the run says `retired-dual=31392 (dual mode deleted 2026-12-30; those rows are
read and not compared)`. The rows are still read, so the block accounting and every traversal assertion are exactly
what they were; what stops is the comparison. The 8 "sets" in the corpus header are LANGUAGE sets and none of them
is a mode; the mode axis is the `dual` loop, and that is where the deletion lands.

THE PART THAT MATTERS MORE THAN THE GREEN. When those rows differed, the classifier put all 31,200 into
`unclassified` and the run could only say "THE LIST DOES NOT ADD UP: the families name 0, this run has 31200". A
whole mode disappeared and the harness could not say so. There is now a family for exactly that shape -
`the-port-answered-nothing-where-the-recording-has-an-answer` - pinned at 0 in DEPARTURES. It is a LABEL, not a
tolerance: with the retirement removed, the same run prints

  MISMATCH the-port-answered-nothing-where-the-recording-has-an-answer: 31200 (expected 0)

and fails by name. The next deletion will read like that instead of vanishing into a catch-all.

AND THE HALF THAT FAILS IF THE MODE COMES BACK. Retiring rows only removes a question. The run also asks the port
directly for both deleted modes, with a text the corpus uses, and fails by name if either answers anything:
`deleted modes answer nothing: dual and multilingual each produced no records, as they must`. With the port's dual
branch restored, it prints `FAIL  a mode that no longer exists answered again: dual=[4 1 0 eng ...]` and the verdict
is FAIL, so the retirement is not a hole either.

Multilingual is in neither arm of this corpus - the traversal only ever published "mix" or "dual" - so there were no
rows to retire for it; the assertion above still asks it directly, which is the only place this harness can see it.
