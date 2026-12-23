# modegold — what each mode does with the segmentation

`tools/verify/segmenter` proves the segmentation: 163,296 cases, ours against
AutoTTS's. Nothing proved what each mode then *does* with the chunks, which is
where J-29 says the five mode branches live. This harness is that golden.

For a fixed corpus (`corpus.tsv`) it captures, per mode:

* the chunks `buildMixChunks` produces — the boundary and the type — for the three
  configurations the app asks it for (`dual`, `mix`, `multilingual`);
* for every chunk, under every mode int the app has (0 main setup, 1 dual, 2 auto,
  3 google, 4 mix, 5 multilingual): the language the chunk resolves to
  (`languageForDetectedRun`), the engine configured for it (`LangStore.engineFor`
  with that mode int), whether the setup has an engine at all
  (`hasEngineForLang`), and whether the app in front routes it to a voice of its
  own (`appRoutesLanguage`).

The result is one line per chunk per mode in `golden.tsv`:

    id  config  mode=N  type=T  cxxLang=X  detected=L  resolved=R  engine=E  hasEngine=B  routed=B  text=…

## How it is built

Two halves, because the decision is split across the two languages:

* `modegold.cpp` is the C++ half: it `#include`s `core.inc`, the slice
  `tools/verify/make_core_inc.py --until buildMixChunks` cuts out of
  `app/src/main/cpp/tts_engine_core.cpp`, so it calls the app's own
  `buildMixChunks` and not a copy of it.
* `Decision.kt` is the Kotlin half, and `gen.py` lifts `languageForDetectedRun`,
  `hasEngineForLang` and `appRoutesLanguage` into it verbatim from
  `EasyVoiceTtsService.kt`. Against a ref older than J-11, where the routed-app
  test was written out inline and there is no function to lift, `gen.py` supplies
  the same predicate spelled the way that tree spelled it.

## Running it

    tools/verify/modegold/run.sh              # the working tree against golden.tsv
    tools/verify/modegold/run.sh <ref>        # that ref against the same golden
    tools/verify/modegold/run.sh --update     # regenerate golden.tsv from the tree

`KOTLINC=/path/to/kotlinc` if the Kotlin compiler is not in `tools/.cache`.

## What it does not cover, and why

* **The detector.** The language of a chunk of type 0/1/2 comes from CLD2 in the
  app. This harness takes it from the chunk's own script instead (Devanagari →
  `hin`, Tamil → `tam`, Telugu → `tel`, else `eng`), because what it is pinning is
  the decision *after* the detector. CLD2 is covered by `tools/verify/cld2tables`
  and by the segmenter's own cases.
* **The device.** `LangStore.engineFor` is a stub table: `hin` on Google, `eng` on
  Samsung, `mar` on "Disable", everything else unset; and the app in front routes
  `hin` and `tam` (routed *and* with an engine, and routed with *no* engine — the
  case per-app voice exists for). Those are the three answers the callers treat
  differently, not a real phone's settings.
* **The speaking path itself.** This pins the decision, not that a chunk is
  spoken. That is still a device run.

## The corpus is chosen so the negatives can bite

Tamil is in the corpus on purpose. It is a language the app in front routes to a
voice of its own **and has no engine set up for** — the case per-app voice exists
for ("an app may tick a language the main setup does not have"). Without a case
like it, `EV_NEG=noroute` passes vacuously: every routed language in a corpus
where routed languages also have engines gets the same answer with the routed
test and without it. A harness whose negatives can only fail in cases it does not
contain is a green line, not a test.

## The negatives, and what each one proves

Every negative puts one decision back to a wrong answer; the run must then FAIL
and name the mode and the text.

    EV_NEG=chunktype   the C++ half stops typing a number segment (type 0)  -> 109 lines change
    EV_NEG=noengine    the Kotlin half keeps a language with no engine      ->  37 lines change
    EV_NEG=noroute     the routed-app answer is dropped from hasEngineForLang -> 37 lines change
