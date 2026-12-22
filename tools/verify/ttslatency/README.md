# How long a Piper utterance takes to be heard

    tools/verify/ttslatency/run.sh                 # build, install, measure, print, compare
    tools/verify/ttslatency/run.sh --no-build      # a device that already has the APKs
    tools/verify/ttslatency/run.sh --serial emulator-5554

CI does the same thing on an x86_64 emulator: `.github/workflows/tts-latency.yml`.
The numbers it produced are in `baseline.json`, with the device they came from.

## What it measures, and where

The test (`app/src/androidTest/java/com/sachinbaria/easyvoice/TtsLatencyTest.kt`)
speaks a fixed corpus through `PiperEngine` -- the real ONNX engine, the real
voice files on the phone -- and reads three numbers off the engine's own
callbacks:

| number | from | what it means |
| --- | --- | --- |
| `ttfa` | `speak()` -> `onStart` | time to first audio. `InAppPlayer.begin()` calls `onStart` the moment the first sound has arrived and the track starts. |
| `total` | `speak()` -> `onDone` | the utterance fully heard: synthesis and playback together (the end is the track's marker). |
| `audio` | `onStart` -> `onDone` | the utterance's own length. A `total` far above it says synthesis was still behind when the sound began. |

The corpus is a TalkBack label ("Settings"), a sentence, and a paragraph, so a
baseline covers the three shapes a person actually hears.

**Cold** is the steady state a user meets with the engine not loaded -- the
voice on the phone, `PiperEngine.trim()` just evicted it -- so it carries the
model load. **Warm** is the same words again, loaded. A warmup utterance pays
the one-off work first (unpacking eSpeak NG's tables, splitting the voice into
encoder and decoder), so neither number includes it; that work is paid once per
voice, not per utterance.

**Why the engine and not the TTS service.** INVARIANTS #67 measured the
service's own path at a few milliseconds per utterance (`speak()` -> our
`speak()` 0.29-0.70 ms; chunking and detection 2-3 ms for a whole paragraph), so
the wait a person feels is the engine. The service is exercised separately by
the accessibility checks and the baseline-profile job.

## The first baseline (2026-12-22)

x86_64 emulator (`sdk_gphone64_x86_64`, API 34) on a GitHub-hosted runner,
voice `en_US-amy-low`, 10 rounds:
https://github.com/Bariyasachin96/Omni/actions/runs/51116638515

| case | warm ttfa (median) | min | p90 | total (median) |
| --- | --- | --- | --- | --- |
| label | 52.3 ms | 49.4 | 83.8 | 908.9 ms |
| sentence | 90.6 ms | 83.3 | 101.3 | 3562.0 ms |
| paragraph | 115.3 ms | 107.8 | 174.8 | 19565.4 ms |

Cold: **ttfa 693.4 ms**, of which **641.1 ms is the model load** (cold ttfa
minus the warm median for the same word).

Two things the table hides:

- The first warm round after a cold start is slower than the rest (label 444.8
  ms, sentence 474.2 ms against medians of 52 and 91). The medians are stable;
  the first utterance after the engine was evicted is not.
- `audio` for the label is 840 ms: a short chunk is padded to the track's start
  threshold, so a one-word utterance is heard for longer than the word.

A second run on the same emulator (the gated commit, run 51122127549) put the
warm medians within noise of these -- label 57.5, sentence 93.4, paragraph 120.1
ms -- and the cold number at 1238.0 ms with 1180.4 ms of model load, nearly
double. Warm is the repeatable number; cold moves with the machine (disk and CPU
contention on a shared runner), so read it as "about a second", not as 641 ms.

An emulator is not a phone. The shape and the direction of a change carry over;
the absolute milliseconds do not, and a baseline only compares with a run on the
same device and voice (`report.py` says so instead of calling a difference a
regression).

## What moves these numbers

Everything before the first sound: ONNX Runtime opening the voice (the cold
number), phonemizing, and making the first decoder chunk (8,192 samples, 371 ms
at 22,050 Hz). The playback path's buffer is not in `ttfa` -- it is in `audio`.

## Adding to the corpus

Do not change the texts or the voice without re-taking the baseline: a baseline
is only comparable over the same words and the same voice. Add a case rather
than editing one.
