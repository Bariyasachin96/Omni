# The span walk: what each function needs, and what a window for it must show

Written 2026-12-23 for the replay-harness work, so a window can be built that
means something. Every function below is in `app/src/main/cpp/tts_engine_core.cpp`.
"Window" means: a harness that fails when the port is broken, not one that passes
because it tests nothing.

Already ported and gated, with windows that fail on a broken copy (proved by
breaking each on purpose and watching it go red):

| function | gate | cases |
| --- | --- | --- |
| `spanScriptSlot` | `tools/verify/spans` | 1,114,112 code points |
| `scanScriptRuns` | `tools/verify/spans` | 4,390 texts |
| `firstValidCodePointU16` | `tools/verify/firstvalid` | 1,112,076 texts |

## The remaining functions

### `nameRunAlone` (2575, 543 lines) - the big one
- **Inputs:** the whole text, one `ScriptRun` (offset, bytes, script), and the
  hint state. **Output:** a language code string, or "".
- **CLD2 answers it needs:** `ExtDetectLanguageSummary(bytes, len, plain, hints,
  0x4000, lang3, percent3, score3, textBytes, reliable)` - once per run - plus
  `LanguageCode()` to turn the answer into a string, and `UNKNOWN_LANGUAGE` as the
  "no answer" value.
- **Window:** for each case, record the exact `ExtDetectLanguageSummary` answer for
  that run's bytes and hints, then compare the two implementations' returned
  language. Cases must include: a run that is the whole text, a run inside Latin,
  a run whose answer is UNKNOWN, a run whose answer is a language the hints did
  not name, and the three-way branch on `lang3` when the top answer is not usable.

### `nameSharedSentences` (3118, 243 lines) - PORTED
- **Inputs:** the named texts, an index, the languages of the sentence, the hint
  state. **Output:** rewrites the pieces of the shared text.
- **CLD2 answers it needs:** `LanguageCode()`, the enum values `HINDI`,
  `MARATHI`, `NEPALI`, the whole-sentence answer (`cld2Unit`) and the hinted
  score (`cld2HintedScore`). THIS LINE SAID "no detector call of its own" and it
  was wrong: the function asks CLD2 for every sentence, and asks it again for the
  Hindi/Marathi/Nepali tiebreak, which is why the port needed one new native call
  (`Cld2Bridge.hintedScoreNative`).
- **Ported as:** `SharedSentences.kt` (2026-12-25, `3bd5d2b`).
- **Window:** `tools/verify/portreplay/run.sh`, the spansFlat window: all 1,796
  recorded cases, four shapes each, 0 differ, 898 of them through this function.
  Two negatives fired before the commit: the guest rule removed, 6 records
  differ; the close-score tiebreak removed, 2 records differ.
- **A fact about the window, not the port:** `recorder.cpp` rebuilds the hints
  only when the case's language list changes, so consecutive cases with the same
  list share one hint state -- and the per-script context lives with it. The
  window has to rebuild on the same rule or it disagrees on 5 of the 1,796.

### `nameSpanTexts` (3361, 19 lines)
- **Inputs:** the texts and the hint state. **Output:** fills each text's pieces.
- **CLD2 answers it needs:** none directly; it calls `nameRunAlone` and
  `nameSharedSentences`.
- **Window:** it is covered by the two above; a window of its own would be a
  duplicate.

### `spanTriples` (3380, 272 lines)
- **Inputs:** one `SpanText`, and whether to blank the whole. **Output:** the
  lang / latin / text triples the JNI returns.
- **CLD2 answers it needs:** none. Pure text surgery over what the naming left.
- **Window:** the strongest available - it is pure, so it can be diffed over a
  corpus of texts with no detector at all: build the same `SpanText` on both sides
  from the same runs and compare the triples.

### `foldAndSpansFlat` (3457, 33 lines)
- **Inputs:** text, singleStops, alreadyFolded, forRecord. **Output:** the triples.
- **CLD2 answers it needs:** none of its own; it folds, scans runs, names them.
- **Window:** end-to-end over text, once the naming functions are gated.

### `chunksSpansFlat` (3490, ~60 lines) - PORTED
- **Inputs:** the chunk list, singleStops. **Output:** triples per chunk.
- **CLD2 answers it needs:** none of its own. This line said "it calls
  `foldAndSpansFlat` per chunk" and that was wrong too: it names the chunks' runs
  TOGETHER (`nameSpanTexts` over every named chunk), so a sentence of a shared
  script that an English word or a number cuts into chunks is one sentence, named
  once. Naming them one at a time is a negative that fires.
- **Ported as:** `SpanNamer.chunksSpansFlat` (2026-12-25, `990078e`).
- **Window:** the spansFlat window's second half, 1,796 records in both shapes
  over the utterance's own chunks from the app's segmenter, 0 differ. Negatives:
  chunks named one at a time, 6 records differ; singleStops ignored, 26 differ.

### `detectWindowed` (2412, 163 lines)
- **Inputs:** UTF-16 text, latin and non-latin fallbacks, disableAdvanced.
- **Output:** one language code, "UNKNOWN" when nothing answers.
- **CLD2 answers it needs:** `detectWindowLang` (the windowed detector) per 64-unit
  window, and `scriptLangForCpFiltered` (now `Families`) for the fallback.
- **Window:** record the per-window detector answers, then compare the whole
  walk - including which window answered and which fallback ran.

### `detectWindowLang` (2183, 229 lines)
- **Inputs:** the window bytes. **Output:** a language code or "UNKNOWN".
- **CLD2 answers it needs:** `DetectLanguageSummaryV2` with the hint code, plus the
  language-code mapping for the languages the app knows (the 50-odd enum names).
- **Window:** the replay stub, over windows that are: plain Latin, plain
  non-Latin, mixed, too short to decide, and a language the app does not ship.

### The JNI surface (`nativeFoldAndDetect`, `detectWindowOrSpans`, the setters)
- **Window:** the one end-to-end run with CLD2 linked for real, at the end.

## What a replay corpus must carry (agreed 2026-12-23)

1. The CLD2 commit and a hash of its headers and generated tables, so a corpus
   from a different build says it is stale instead of passing.
2. The exact inputs - bytes, hints, flag word, encoding - never a reconstruction.
3. A stub that fails loudly on an input it has no record for. A default answer is
   the defect this whole night has been about.
