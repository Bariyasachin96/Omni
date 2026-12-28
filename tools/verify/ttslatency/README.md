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

Each row also carries a `stages` object (`PiperEngine.Stages`, 2026-12-27), and
`report.py` prints it as a second table: the voice's load, the phonemes, the
chunker's pieces, the encoder, the first chunk, the chunks' total decode, the
hand-off to the player, and the latent frames of context those chunks re-decoded
(decoder work that is not sound). Those are the numbers that say whether a slow
utterance is the load, the first chunk or the rest of the decoder on this device
and build; the rows above them are unchanged, so a baseline still compares.

**Cold** is the steady state a user meets with the engine not loaded -- the
voice on the phone, `PiperEngine.trim()` just evicted it -- so it carries the
model load. It is a **median of five samples** (2026-12-28), each one after its
own `PiperEngine.trim()`, and the report carries the samples and the first one
beside the median: one cold utterance is a sample of a load that moves with the
machine (641.1 ms and 1,180.4 ms on this same emulator, two runs, no code change
between them), and a run that reports a single number invites a comparison the
data cannot support. Only the first sample has the file out of the page cache,
so the median describes a process-cold, page-cache-warm load -- what a reader
meets all day -- and `firstTtfa` is the number for the first load after a
reboot. `-e evCold N` changes the count. **Warm** is the same words again, loaded. A warmup utterance pays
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

## float16 voices: half the file, on the same device (2026-12-23)

`tools/verify/ttslatency/fp16.sh` runs the same latency test twice in one boot,
changing one thing between the runs: the voice's model file.
`tools/verify/ttslatency/fp16voice.py` makes the second one, weight-only float16,
keeping in float32 the one weight `PiperSplit` reads as an initializer so the
voice can still be cut for streaming.

The voice is installed by the app itself first (`TtsLatencyTest.installVoiceOnly`
-> `PiperVoices.download`), because that is what puts eSpeak NG's data on the
phone; an install written with `run-as` leaves it out and every utterance then
fails with "eSpeak NG has no voice en-us (-4)". Each phase then starts from the
same folder with only its own model in it, and `TtsFp16QualityTest` compares the
two files' output sample for sample on one input.

The first measurement, on the same x86_64 emulator and voice as the baseline
above (run 51183480971, `sdk_gphone64_x86_64`, API 34, `en_US-amy-low`, 10 rounds):

| | fp32 | fp16 |
| --- | --- | --- |
| model file | 63,104,526 B | 32,588,400 B (-48.36%) |
| voice.bytes (model + config, from each report) | 63,108,690 | 32,592,564 |
| cold ttfa | 1098.0 ms | 484.2 ms |
| of which the model load | 1034.7 ms | 422.5 ms |
| label ttfa / total | 63.2 / 915.4 ms | 61.6 / 903.6 ms |
| sentence ttfa / total | 102.9 / 3553.9 ms | 102.1 / 3562.0 ms |
| paragraph ttfa / total | 135.3 / 19539.0 ms | 126.7 / 19509.4 ms |
| spoken from the split halves | yes | yes |

The two files' output on one input (19,200 samples, noise at zero): 16,453
samples differ, the worst by 1008 of 32767 (3.1% of full scale), and the peak
moved from 8250 to 8283. So the file is half the size, the load is 612 ms
shorter, warm speech is unchanged within noise, and the sound is close but not
bit-identical.

What this does not say: an emulator is not a phone, the cold number moves with
the machine (641 ms of model load in one baseline run, 1180 ms in the next), one
voice was measured, and the sample comparison is one fixed input rather than a
sentence phonemised by the app. Whether it sounds the same is the owner's
listening test and an offline A/B, not this table.
