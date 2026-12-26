# The Kotlin port of the detector core

Status on 2026-12-23. The port moves the hand-written C++ out of
`app/src/main/cpp/tts_engine_core.cpp` into Kotlin, and leaves CLD2 — a library,
not hand-written logic — behind a marshalling shim.

## Done and proven

| Piece | Kotlin | Proof | Result |
|---|---|---|---|
| The segmenter (`buildMixChunks`, `processDirect`'s work) | `MixChunker.kt`, `Segmenter.kt`, `SegmenterRules.kt` | `tools/verify/segmenter/run_kotlin.sh` | 202,176 cases, identical to the AutoTTS reference; the 270 pound-sign cases are the documented departure |
| The fold (`normalizeFancyCodepoint`) | `FancyFold.kt` | `tools/verify/normalizer/run.sh`: `FancyFold.mapOf` against AutoTTS's own `clsCLD2.a(int)`, read from `autotts_reference/` and pinned by sha256 | 1,062 mappings over 1,114,112 code points, identical |
| The Unicode data the segmenter reads | `UnicodeData.kt`, `SmartNumberKeywords.kt` | generated from `unicode_tables.h` by `tools/unicode/emit_kotlin.py` / `emit_fold.py` | same UCD 18.0.0 data, 18 KB of tables |
| CLD2 from Kotlin | `Cld2Bridge.kt` + `app/src/main/cpp/bridge/cld2_bridge.cpp` | linked into the `easyvoice` target from 2026-12-25; the five `Cld2Bridge_*` names asserted present per ABI in the built APK by `tools/check/native-exports.sh` | the boundary exists in both ABIs and is checked in every build; the values it returns on a phone are what the detector-checks screen reports |
| The span walk (`nameSpanTexts`, `nameRunAlone`, `nameSharedSentences`, `spanTriples`, `languageSpansFlat`, `foldAndSpansFlat`, `sentenceEndBetween`) | `Spans.kt`, `SpanNamer.kt`, `SharedSentences.kt`, `FixedSlots.kt`, `SharedTables.kt`, `HintTables.kt`, `ScriptHints.kt`, `Detectors.kt`, `Wtf8.kt` | `tools/verify/portreplay/run.sh` | 1,796 recorded cases in four shapes each, 0 differ; 898 of them through `nameSharedSentences`; two negatives fire (guest rule 6, close-score 2) |

`Character` is deliberately NOT the runtime source for the classification:
Android's Unicode data is older than UCD 18 and varies by release, and the
behaviour is pinned. ICU 79.1 does carry exactly Unicode 18.0.0.0 (0 differences
over all 1,112,064 code points for letter, digit, whitespace, mark and
Bidi_Control), but it costs about 10.7 MB of APK data to delete 18 KB of tables,
so it is not a dependency this app takes.

## The switch-over gates: what a device run must show

Three things this box cannot prove, and the switch-over commit names the device
run as a PRECONDITION, not a follow-up: a wrong binding or a wrong family order
live on his phone in between, and he is the one who would find it.

1. `Cld2Bridge.hintedScoreNative` -- the JNI name and the `private` that keeps it
   unmangled. A green window and a successful app compile both cannot see it; from
   2026-12-25 the symbol's PRESENCE is asserted in the built APK by
   `tools/check/native-exports.sh`, and what it RETURNS on a phone is still only the
   detector-checks screen's to say.
2. `Cld2Bridge.detectWindowNative` -- the same, for the detector's own CLD2 entry.
3. The family order. `FamiliesData` carries each family's members in
   `javaHashSetOrder` order, which the generator derived from the core's model of
   ANDROID's HashSet. The gate proves the Kotlin reads the table correctly and
   that the table matches the core's model; whether that model matches Android's
   HashSet is a claim about the platform, and only the phone can settle it. A
   family with more than one routable member has to resolve to the same voice on
   the device as the model says.

## The script context is state, not an argument

`nameSharedSentences` does not take "the language this script was last read in"
as a parameter. It reads and writes process state, keyed by the hint state
(`ScriptContext` in `SharedSentences.kt`, `scriptContext()` in the core): a new
language list starts it afresh, and otherwise it survives every utterance.

That is the engine's behaviour and not a harness artifact. A screen reader reads
a page and then, label by label, its parts, and a label CLD2 cannot place
("ब्लूटूथ", written alike in Hindi and Marathi) is read in the language the page
was. Two things follow for anyone touching this. The hint state has to be built
once and reused while the language list does not change -- the service does that,
and the replay window had to be taught it, because rebuilding per case measures
something the app never does. And a wrong answer for one text can move the next
text's answer, so a window that keeps one counter for two walks in the same case
can report one walk's fault as the other's.

`BreakIterator` stays out of the segmenter: ICU's sentence rules do not know the
danda, the Urdu full stop or our abbreviation rule, and a sentence boundary
decides the voice a shared script gets. `Normalizer` cannot replace the fold:
NFKC is 934 exact, 28 different target and 100 unchanged of the 1,062 mappings,
under ICU as under the JDK.

## Not yet ported

1. `detectWindowOrSpans`: the windowed detector (`detectWindowed`,
   `detectWindowLang`) still native; `firstValidCodePointU16` and the family
   ladder it reads are ported (`Detection.kt`, `Families.kt`).
2. The four setters. CORRECTED 2026-12-25: this said their proof needed a record
   type the corpus does not have, and that was wrong for two days - it parked the
   setters behind a blocker that did not exist. The dump can be built with what is
   already here: `tools/pgo/fakejni.h` is a JNIEnv without a JVM, and
   `tools/verify/replay/recorder.cpp:65-66` and `tools/verify/corebytes/main.cpp:18-19`
   already drive setDetectSets and setLanguageHints through it on the host (the Kotlin
   side of the same setters is driven by `tools/verify/allscripts/Probe.kt`). The shape is: set the same values
   through both implementations, print the hint tables, the iso maps and the
   reading settings, and diff against a committed reference -
   `tools/verify/familyselect` is the worked example.
3. The JNI surface: `setReadingSettings`, `setIsoMap`, `setLanguageHints`,
   `setDetectSets` become Kotlin state; `processDirect`, `nativeFoldAndDetect`,
   `detectWindowOrSpans` disappear; `nativeRewarmTables` stays native.
4. The `EasyVoiceTtsService` call sites, and deleting the C++ only once the span
   path no longer shares its helpers.

## Commands

    tools/bootstrap.sh --harness-tools          # kotlinc into tools/.cache
    tools/ci/clone-cld2.sh                      # CLD2 into app/src/main/cpp
    tools/verify/segmenter/run_kotlin.sh        # the segmenter, against AutoTTS
    tools/check/native-exports.sh <app.apk>     # the JNI names, per ABI, in the built APK

## The audit of the differences (2026-12-23)

Every table was compared against ICU 79.1, which reports Unicode 18.0.0.0 - the
same UCD release these tables are generated from - over all 1,112,064 code
points: letter, mark, digit value, whitespace, Bidi_Control, Cased,
Case_Ignorable, the emoji derivation (Extended_Pictographic + Emoji_Component
minus # * 0-9 and ZWJ), the no-space letters (Line_Break SA/ID/CJ/H2/H3/JL/JV/JT
restricted to letters and marks), the lowercase deltas, and the script slots.
**All 0 differences.** The tables are Unicode 18.0.0.0 to the code point, pinned
at 18 KB - which is why no ICU dependency is needed to be correct.

The only differences are the deliberate departures from AutoTTS, each documented
where it lives: all Nd digits are numbers (AutoTTS used `[0-9]`), L* letters
instead of AutoTTS's block list, and the pound sign joining its number (the 270
known cases in the segmenter harness). The currency rule differs from
General_Category=Sc on 12 code points, all of them AutoTTS parity: U+0024 is
excluded on purpose, and the 11 unassigned code points inside U+20A0-20CF are
currency because AutoTTS's own block rule says so.

A first pass at this audit reported 186 missing lowercase mappings. That was a
fault in the audit's own parser, not in the code: the deltas are signed, and the
parser's regex did not accept a leading minus, so it dropped all 68 negative
ranges. With signed values parsed, the count is 0. Recorded here because the next
person will write the same parser.

## Open questions for the owner (listening, not code)

1. All-Nd digits are read as numbers: a Devanagari "१२३" goes to the number
   voice, where AutoTTS read it as letters of its script. Correct by Unicode,
   different by ear.
2. The pound sign joins its number, where AutoTTS left it as text.
Neither is a port defect; both are one table entry and a harness baseline apart.

## First thing the next run does

`kUniScxMask` is 64-bit slot masks and does not fit an `IntArray`, so
`tools/unicode/emit_kotlin.py` deliberately leaves it out. Emit it as a
`LongArray` with its own parser before porting `nameRunAlone`: truncating it
would drop slot bits above 31 without failing anything.

## Every script, by character (2026-12-23)

`CharactersData.kt` (generated by `tools/unicode/gen_chars.py`) holds one entry
per character of the seventeen scripts the app has voices for: Devanagari,
Bengali, Gurmukhi, Gujarati, Oriya, Tamil, Telugu, Kannada, Malayalam, Sinhala,
Arabic, Hebrew, Thai, Lao, Khmer, Myanmar and Tibetan. 3,545 characters, 26 KB:
a class, the script that owns the character, and the mask of scripts that also
use it. `Characters.kt` is the API: `classOf`, `owns`, `usedBy`, `containsOwn`,
`containsUsed`. `Devanagari.kt` asks the same question in Devanagari's terms.

What ships is code point to class. No character names ship: the class IS the
identification, and a name string in the app would be data no call site reads.
The UCD's names live in the generator (which derives the class from them) and in
`tools/verify/chars/expected.txt`, which is test data and does not ship, so a
failing case is still reported by name: "FAIL 093F DEVANAGARI VOWEL SIGN I".

A hrasva and a deergha vowel are the same class and different characters. The
class of every one of the 3,545 is checked against the UCD record by
`tools/verify/chars/run.sh`.

Ownership is Unicode's, not a hand rule: the danda, the double danda, the Vedic
stress signs and the Vedic tone marks have Script_Extensions naming Devanagari
and a dozen other scripts, so they are used by Devanagari and owned by nobody,
and `containsOwn` does not count them. The abbreviation sign U+0970, which the
old block table excluded by hand, is Script=Devanagari and is Devanagari's own.

## The script family, from AutoTTS's own answer (2026-12-23)

`FamiliesData.kt` (generated by `tools/unicode/gen_families.py` from a sweep of
AutoTTS's a.java) holds, per code point, the family a.java gives it and the
script families whose being enabled let it answer at all: 528 rows, 12 KB. That
replaces the ninety hand-picked ranges and the two 250-line functions in the core
- a-grave French, n-tilde Spanish, the Devanagari block with U+0933 for Marathi -
which were a copy of a.java that had to be trusted. `Families.kt` is the only
code left: is the gate open, and which enabled member wins.

Where a.java is silent (7,986 code points its Unicode ~6 ranges never reached)
the answer comes from the Script property, is marked in the row, and is counted
separately by the gate. Where the core answered through a fall-through branch -
a branch whose gate was open but whose range did not hold the code point - the
answer is gone: twelve code points, U+2126 OHM SIGN, U+212A KELVIN SIGN, U+212B
ANGSTROM SIGN, U+2132 and U+214E TURNED F, and the seven Latin ligatures
U+FB00-FB06. A detector cannot have two answers for one character, and those
twelve had two.

`tools/verify/family/run.sh` is the gate: it rebuilds a.java, re-sweeps the
families and the eighteen gates, proves the checked-in table against that sweep,
and then compares the Kotlin answer with a.java for fifteen language sets -
identical wherever a.java answers - and with the core, where a difference is
allowed only in the direction of that removal.

The one approximate check left is the family fallback in the C++ core
(`codePoint >= 2304 && codePoint <= 2431`, with U+0933 carved out for Marathi).
It stays until that path is ported, and the table is what it should read then.

## The removal commit: what goes with the C++ (2026-12-25)

The flip puts the service on the port. The commit after it deletes the C++ those
five call sites used to reach - `processDirect`, `detectWindowOrSpans`,
`nativeFoldAndDetect`, their `registerNatives` entries and the Kotlin declarations
- and it deletes four harness stubs and one C++ harness with them, in the same
commit, because a stub or a replay that outlives the code it stood in for measures
a fiction.

**Two of the four harness stubs are gone (2026-12-26).** `oldnew` and `readers` were retired
with the C++ they measured, so of the four described below only `invert` and `speakpipe` still
exist - and they were the two that never reached the seam. The paragraph is kept because the
measurement in it is what said so.

**The four harness stubs.** `oldnew`, `readers`, `invert` and `speakpipe` lift
functions that now call `PortDirect`, so each carries a stub of it. Measured on
this tree, not assumed: `readers` reaches the seam 532,228 times through
`foldAndSpans`, `oldnew` 10,400 times through `windowed` and 64 through
`foldAndSpans`, and **`invert` and `speakpipe` never reach it at all** - they lift
`onSynthesizeTextImpl` but exercise the speak path, not the detector. So those two
are compile-only stubs, and their counters print zero every run to say so. When
the C++ goes, all four go; `oldnew` and `readers` then answer from the port, which
is the comparison worth having.

**`tools/verify/replay`.** It is a C++ harness whose subject IS the native path:
its corpus records what the C++ printed and its gate compares the C++ against that.
After the deletion it would compile a wrapper around nothing, and repointing it at
the Kotlin would make a second, worse `portreplay` - the port's own windows already
compare against the same recorded answers, one window at a time. So `replay` goes
with the C++ in the removal commit, and its message says so.

**What then covers the call sites, and what does not.** `portreplay` measures the
port's functions - `processDirect`, `processDirectOff`, `detectWindowed`,
`chunksSpansFlat`, `spansFlat` - but it does NOT drive
`onSynthesizeTextImpl`: it calls those functions directly, so the wiring that the
flip adds is not covered by any harness. That wiring is covered by two other
things, and they are named here so nobody reads `speakpipe lifts
onSynthesizeTextImpl` as coverage of it: the app compile proves the shapes, and the
build before the removal has to show the three "PORT … answered" lines and zero
"PORT FALLBACK" lines in the log of a real session. If a later change ever makes a
harness drive the service's detection path end to end, that harness becomes the
third - and until then this paragraph is the record that the third does not exist.

**The boundary of the eighteen-set sweep.** The family gate's sweep measured
`Families.resolve` over eighteen NON-empty enabled sets, and those sets are ISO2
codes. `enabledLangs` and the core's enabled set are the same arrays - tellCoreReading
calls setReadingSettings and feedPortSettings together, and setDetectSets publishes
the pair the core gets - so the two sides agree whatever the codes look like. What
the sweep does NOT cover is a region-tagged code ("en-IN"): it would be equally
wrong on both sides rather than different, so it is not a flip risk, but it is not
measured either.

**What the removal rests on, as of 2026-12-25 evening.** Three lines in a real
session's log - "PORT processDirect answered", "PORT detectWindowOrSpans answered",
"PORT nativeFoldAndDetect answered", each with "(fallbacks so far: 0)" - and no
"PORT FALLBACK" line anywhere. TWO of the three are in hand (build 1259, Android 16,
18:07:32-18:10:42: detectWindowOrSpans at 18:08:15.554 and nativeFoldAndDetect at
18:09:43.477, zero FALLBACK). The third is NOT: that session never entered Dual mode
("Dual mode" appears zero times), and Mixed mode reaches `records()` only for a span
with no language, which that text did not have. So the removal is held, and nobody
should read that log as a pass.

**Later the same evening: the third line arrived, and the removal split in two.**
The port-wiring gate (run 51789079625 on 29a907a6, artifact 17850286713) produced all
three "PORT … answered" lines on an emulator, in the order the test drives them, with
"PORT FALLBACK" at zero and `OK (1 test)` in the instrumentation log. What it cannot do
is say WHICH read produced which line, because logcat carries INFO lines only - so the
per-call line now carries the reading mode, the test copies EasyVoiceLogger's file to the
app's external files dir before it asserts, and the gate pulls that file into the
artifact. That is the attribution the paragraph above asks for.

The removal then turned out to be two changes, and the seam went first (2026-12-25):
the three `@JvmStatic` externals, the five lambdas, PortDirect's `native` parameters and
its fallback and counter are gone, so the app names no native detector at all. The four
harness stubs stay and take no lambda: they answer with the probe's recorded answer, which
is what the lambda used to hand back, and the counters still print so a harness still says
whether the seam was reached.

**The C++ bodies are still compiled, and the reason is measured.** Three harnesses link
those three JNI symbols BY NAME and fail at link the moment the definitions go:
`devanagari`, `latency` and `replay` - all three in `harness-run.sh`'s PUSH_SET.
`corebytes`, `oldnew` and `readers` were the others and were retired on 2026-12-26 with the
C++ they measured: oldnew's 104,640 answers are now the corpus `oldnewreplay` reads, and
portreplay holds the reader comparison against a recording that outlives the core.
`allscripts` was the eighth and left on 2026-12-26: it asks `PortDirect` now. `autottslog`
was the other, and left the same day: it holds the Kotlin port against a recording of the
core's answers for `stress.txt` (`tools/verify/autottslog/corpus/stress.core.tsv`, with the
commit, the CLD2 pin and the file hashes in the manifest beside it) instead of linking the
core - the recording step below, taken for one harness.
Two of them are DIFFERENTIAL harnesses: they compare the C++ against the Kotlin, and they
are the only thing that can catch the port drifting from the original. `portreplay` holds
the same comparison at 1,752 recorded cases, so deleting the C++ tonight would shrink the
differential proof by two orders of magnitude in the commit that makes the Kotlin the only
implementation - the same mistake as building a gate after the code it judges, pointed the
other way.

So the order is: the seam (done), then recording the differential corpus at full width
while the C++ still exists, then the deletion in the commit that retires the harnesses that
measure it, written by the owner of `tools/verify`. **The corpus and
`replay/stub/RecordedCld2.kt` survive whatever happens to `replay`**: `portreplay` reads
both, so the record has to outlive the harness that recorded it - and the recording must be
readable by the Kotlin side after the C++ is gone, or it is a dependency with a nicer name
rather than a record.
