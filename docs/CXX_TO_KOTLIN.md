# Our C++ and the Kotlin port: what is left

Written 2026-12-25, after the owner's instruction (249950149): everything we
wrote in C++ - detection, chunking, Unicode detection, anything - has to be
Kotlin.

## The answer in one line

Of our own C++, the detector core is 3,670 lines and a mechanical scan finds 129
top-level definitions in it (two are forward declarations). 104 of those
functions already have a Kotlin implementation that a harness proves identical
to the C++; 24 are still C++ only, 546 lines, and every one of them runs on every
utterance today. Nothing is switched over yet: production runs the C++ end to
end, and the Kotlin runs beside it in the harnesses.

**All 24 of those functions run on every utterance today.** That is the sentence
that explains why the switch-over has not happened: the Kotlin is proven beside
the C++, not instead of it, and until one commit moves the call sites, the phone
runs the C++.

## How to read the status words

- PORTED AND PROVEN: Kotlin exists, and a harness replays recorded answers
  through it and finds zero differences. It does not run in the app yet.
- STILL C++: no Kotlin implementation exists. This is what production runs.
- IN PRODUCTION: what answers when someone speaks to the phone today. For
  detection that is the C++ for all of it, because the switch-over has not
  happened.

Two numbers that are not the same thing, and the difference is the whole story:
23 Kotlin files, 3,586 lines, ported and proven; and 3,670 lines of C++ still
doing the work in the app he is holding.

## 1. Ours, already ported to Kotlin

Each row is a piece the port finished, the Kotlin that holds it, the C++ it
replaces, and the harness that says the two agree.

| Piece | Kotlin | C++ it replaces | What proves they agree |
|---|---|---|---|
| The fold | `FancyFold.kt` (82), `Wtf8.kt` (89) | `normalizeFancyCodepoint` (302 lines), `normalizeFancyText`, `foldCodepoint`, `isFancyTrigger`, `needsFancyFold`, `appendCodepointUtf8`, `utf8ToCodepoint` | normalizer harness: 1,062 mappings, identical |
| The segmenter | `Segmenter.kt` (263), `SegmenterRules.kt` (214), `MixChunker.kt` (375) | `buildMixChunks` (342 lines) and its 22 helpers: `segmentTypeOf`, `splitByPunct`, `matchNumberRun`, `splitByNumber`, `splitByEmoji`, `isClockTimeText`, `nativeClockLengthAt`, `asciiDigitsOf`, `isLatinBufferCp`, `utf16LengthOf`, `lastUtf16Units`, `firstUtf16Units`, `keywordMatchesAnywhere`, `contextHasKeyword`, `lowerCaseRoot`, `hasEnoughDigits`, `looksLikeClockTime`, `isPhoneShaped`, `respaceDigits`, `isEmoji`, `emojiRunLengthAt`, `emojiRunLengthFrom` | segmenter harness: 202,176 cases, identical to the AutoTTS reference |
| The tables | `UnicodeData.kt` (112), `Characters.kt` (88), `CharactersData.kt` (42), `FixedSlots.kt` (80), `SmartNumberKeywords.kt` (63) | `unicode_tables.h` (6,091 lines), `smart_number_keywords.h` (74), plus `isLetterCodepoint`, `decimalDigitValue`, `spanScriptSlot`, `digitAt`, `buildSmartNumberKeywords`, `activeSmartNumberKeywords` | unicode and unicode2 harnesses over all 1,112,064 code points; smartnumber harness |
| The span walk | `SpanNamer.kt` (269), `SharedSentences.kt` (610), `Spans.kt` (157), `SharedTables.kt` (513), `HintTables.kt` (69), `ScriptHints.kt` (59), `Detectors.kt` (57) | `nameRunAlone` (178 lines), `nameSharedSentences` (243), `nameSpanTexts`, `spanTriples`, `languageSpansFlat`, `foldAndSpansFlat`, `chunksSpansFlat`, `scanScriptRuns`, `canonicalLanguage`, `languageSlot`, `slotLanguages`, `letterLangs`, `joinedNeutral`, `kbCounterparts`, `lettersAllow`, `isSentenceEnd`, `runWords`, `smallLetter`, `endsSentence`, `sentenceEndBetween`, `decodeAll`, `cld2Unit`, `cld2Pick`, `cld2HintedScore`, `contextLanguage`, `rememberContext`, `cld2Bytes`, `rebuildScriptLanguageTables`, `firstValidCodePointU16` | portreplay harness: 1,806 recorded cases in four shapes, 0 differ; 898 of them through `nameSharedSentences`; two negatives fire |
| The window's CLD2 call | `WindowedDetector.kt` (30) | `detectWindowLang`, `detectWindowLangUncached` | portreplay's window half: 1,965 windows, 0 differ |
| The family order | `FamilySelection.kt` (39), `Families.kt` (91), `FamiliesData.kt` (31), `IsoCodes.kt` (176) | `familyLangForCp`, `familyForCp`, `familyLangForCpFiltered`, `scriptLangForCpFiltered`, `pickFamilyLang`, `javaHashSetOrder`, `javaFamilyFallback`, `anyLangEnabled`, `toIso3` | scriptfamily harness: 1,806 cases and 15 sets across 1,114,112 code points; familyselect harness: 23 sets (5 for the ok3 shape, 18 gates for the filtered one), 1,310 rows, 0 differ against AutoTTS's own family table (a.java, pinned) |
| The CLD2 boundary | `Cld2Bridge.kt` (77) | nothing: this one is new, not a replacement. Five functions, no logic | linked into the build on 2026-12-25; the five JNI names are asserted present in both ABIs by `tools/check/native-exports.sh` |

The one thing no harness can prove is what a device returns. That is why the
detector-checks screen exists, and it is why the family row passing on the phone
mattered.

## 2. Ours, still in C++ and still running

24 functions, 546 lines, in four groups. All of them run on every utterance.

### A. The JNI plumbing, 195 lines

`JNI_OnLoad` (17), `registerNatives` (28), `stringClassRef` (15),
`newJavaString` (10), `jstringToStd` (20), `javaUtf8Bytes` (49),
`toJavaStringArray` (39), `constantJavaString` (25).

What it does: turns Java strings and arrays into C++ and back, and registers the
eight entry points. What depends on it: every native call in the app. What it
takes to port: nothing, because there is nothing to port. It exists only because
the work is on the other side of a JNI call, and it goes when the last of that
work does.

### B. The state the four setters hold, 203 lines

`setReadingSettings` (49), `setLanguageHints` (43), `setIsoMap` (26),
`setDetectSets` (17), `currentReading` (5), `emptyHintState` (6),
`currentHintState` (29), `scriptLanguageHintOf` (4), `scriptLanguageFallbackOf`
(9), `jStringArrayToSet` (15).

What it does: the service hands the engine the enabled languages, the ISO maps,
the reading settings and the detect sets at start-up and whenever they change,
and the detection reads that state. What depends on it: every detection.
What it takes to port: a state dump, and NOTHING IS BLOCKING IT (corrected
2026-12-25, after `docs/PORT_KOTLIN.md` claimed for two days that it needed a
record type nobody had). The dump can be built with what is already in the tree:
`tools/pgo/fakejni.h` is a JNIEnv with no JVM, and three harnesses already drive
these exact setters through it on the host - `tools/verify/replay/recorder.cpp:65-66`
(setDetectSets, setLanguageHints), `tools/verify/corebytes/main.cpp:18-19`, and
`tools/verify/evdirect.h` (setReadingSettings with processDirect). The same three setters
are driven in Kotlin by `tools/verify/allscripts/Probe.kt`, which asks PortDirect. So the shape is: set the same values
through the C++ and through the Kotlin, print the hint tables, the iso maps and
the reading settings, and diff them against a committed reference, the way
`tools/verify/familyselect` already does. Work, not a blocker.

### C. The windowed pipeline, 136 lines

`detectWindowed` (39), `isUnknownWord` (16), `detectWindowOrSpans` (67),
`nativeFoldAndDetect` (14).

What it does: `detectWindowed` walks the text in 64-character windows and asks
CLD2 about each; `detectWindowOrSpans` is the entry the service calls. What
depends on it: every utterance, through `EasyVoiceTtsService.kt:3797`. What it
takes to port: the pieces it calls are already Kotlin (`WindowedDetector`,
`SpanNamer`, `SharedSentences`), so this is the driver and its wiring. This is
the next patch in the port's own plan.

### D. Page warming, and the Piper boundary, which stay native by design

`nativeRewarmTables` (12) with `image_warm.h` (311), and `piper_bridge.c` (406
lines, 7 JNI functions).

Page warming is three kernel hints (`madvise`) on a worker thread, so the first
detection after a cold start does not page 6 MB of CLD2 tables in while the
screen reader waits. It is not logic, and there is nothing to port: it is the
boundary doing what only the boundary can do.

`piper_bridge.c` is ours, but it is a marshalling surface onto eSpeak NG, which
is not ours, the same way `cld2_bridge.cpp` is a surface onto CLD2. Both stay.

## 3. Not ours: the CLD2 library

`tools/ci/clone-cld2.sh` fetches it at build time: 24 source files, and the
tables in the built library are 6,275,711 bytes, 95 percent of the library. We
call four functions: `ExtDetectLanguageSummary`, `DetectLanguageSummaryV2`,
`LanguageCode`, `GetLanguageFromName`.

It cannot become Kotlin, and the reason is not effort. It is 6 MB of precomputed
hash tables and a scorer from 2014; a Kotlin rewrite would be a different
detector with different answers, and the port's whole contract is that the
answers do not change. The Kotlin port reads CLD2 through the thinnest boundary
that JNI allows, which is `cld2_bridge.cpp`: five functions, bytes in, numbers
out.

## What is left, honestly

- The port work that remains is group C (the windowed driver, 136 lines, next
  patch) and group B (the setters, 203 lines, whose dump the tree can already
  build - see B).
- Group A disappears when the C++ does. Group D stays on purpose.
- The switch-over itself is one commit after that: `detectWindowOrSpans`,
  `processDirect` and `nativeFoldAndDetect` stop existing, and the service calls
  the Kotlin. That commit is also where the device run is a precondition rather
  than a follow-up, because a wrong binding or a wrong family order would live
  on the phone in between.

So: 546 lines of our C++ are still native. About 340 of them are real port work
(the setters and the windowed driver); the other 200 are JNI plumbing that
disappears when the C++ does. The rest of what is native is a boundary onto a
library that is not ours, and it stays.

## Appendix: every file of ours under app/src/main/cpp

| File | Lines | What it is |
|---|---|---|
| `tts_engine_core.cpp` | 3,670 | the detector core: 129 functions, the subject of this document |
| `bridge/cld2_bridge.cpp` | 127 | the JNI boundary onto CLD2, linked into the build 2026-12-25 |
| `piper_bridge.c` | 406 | the JNI boundary onto eSpeak NG (Piper's phonemizer) |
| `image_warm.h` | 311 | page warming for CLD2's tables |
| `unicode_tables.h` | 6,091 | generated UCD data, also generated into `UnicodeData.kt` |
| `smart_number_keywords.h` | 74 | generated keyword table, also in `SmartNumberKeywords.kt` |

`cld2_src/` and `espeak_src/` are fetched at build time and are not ours.
