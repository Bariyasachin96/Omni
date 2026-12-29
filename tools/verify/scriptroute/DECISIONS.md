# scriptroute: the decision, and what it rests on (2026-12-28)

## The choice: route the run, do not fall back to another voice

The brief allowed two shapes. This is the first, and the reasons are measured:

1. **A fallback voice changes the language of the user's own text.** For Chinese there IS a voice that can say both
   scripts -- `zh_CN-huayan-medium` and `zh_CN-huayan-x_low` are `phoneme_type "espeak"` with the `cmn` voice, so
   they phonemize Han and Latin alike. But using one to rescue a single word means the whole Chinese sentence is
   spoken by a different voice than the one the user chose: a different speaker, and a different frontend (eSpeak's
   `cmn` instead of the trained pinyin syllables the two pinyin voices were built on). The user's text is the thing
   being read; it should keep the voice they picked.
2. **Routing is what the app already does for this.** Mixed mode cuts the text into script runs and gives each run
   the voice for its language (`MixChunker.build`, `SpanNamer`). Routing reuses that walk (`Spans.scanScriptRuns`)
   and the app's own rule for "the Latin voice" (`SpanNamer.slotLanguages(1, enabled)`), so there is one idea of a
   script run in the app, not two.
3. **The rest of the utterance is untouched, and the harness proves it.** A voice fallback changes every phoneme of
   the sentence. Routing changes nothing but the run: the Chinese pieces are phonemized by the same frontend and
   synthesised by the same model, and `compare.py` asserts the Chinese side still carries exactly the phonemes the
   Chinese-only text does, and that a text with no Latin run is the same audio, hash for hash.

What routing costs: the utterance becomes two or three chunks where it was one, so there is a chunk boundary either
side of the word (mixed mode has the same boundaries today). That is the price of the word being spoken at all.

## What decides "the voice cannot say it"

`ScriptRoute.dropsScript(phoneme_type, script)`, one row per frontend, only where a measurement stands behind it:

| phoneme_type | drops | why |
|---|---|---|
| `pinyin` | Latin (script 1) | `Pinyin.tokens("iPhone")` = no tokens, `droppedLatin` = 6 (measured on this tree, 2026-12-28); id map 85 symbols, none of the English IPA marks |
| `espeak`, `lithuanian`, `text` | nothing | eSpeak NG phonemizes what it is given; the codepoint frontend has no phonemizer |
| `hebrew` | nothing | `HebrewFrontend` cuts every non-Hebrew run and hands it to eSpeak (2026-12-27) |

Japanese and Thai are deliberately absent: not in `SPOKEN_PHONEME_TYPES`, no voice of theirs is spoken, and their
frontends are a separate job with native libraries behind them.

The answer is asked of the voice that will speak the language, never of the language: an engine's voice or an app's
own voice answers "says it" (the text is not ours to judge), and anything unresolvable answers "says it", so a text
is only ever cut when the drop is established.

## Where it runs

`EasyVoiceTtsService.routeLatinRuns` is called once, after the mode branch, for `auto`, `Google` and `none` only:

- mixed and multilingual already split by script run;
- dual already separates Latin by type (`typeCode` 1 goes to `eng`), and its chunks are spoken by type code, so a
  chunk cut there would lose its type;
- Google mode forces the built-in engine on every chunk, and that engine reads its own text, so the pass answers
  "says it" and does nothing;
- the Test button (`bypassed`) is an explicit voice test and is left alone.

## The toolchain it needs

kotlinc 2.5.0 refuses a JDK older than 17, so the harness searches `tools/.cache/jdk` first (then `$JAVA_HOME`,
`/workspace/jdk*`, `/usr/lib/jvm/*`) and uses the first JDK 17+ it finds. On a box with only JDK 11, unpack a Temurin 17
into `tools/.cache/jdk` (gitignored) and the harness runs without any other setup; the models, ORT, org.json and
pinyin4j all land in `tools/.cache` on the first run. Nothing outside `tools/.cache` is written.

## What is NOT proven here

- The service's call site is Android and is not compiled on the host. The route, the walk and the frontend are the
  app's own files, compiled unmodified; the two capability answers the driver gives are read from the two voices'
  real configs, which is what the app does too.
- The device has not run this. The models and ONNX Runtime are the real ones on a desktop.
- A user with no enabled Latin language, or none whose voice can say Latin, gets today's behaviour: the run stays in
  the chunk's language and the log says so. Nothing is faked, and nothing pretends to speak.
