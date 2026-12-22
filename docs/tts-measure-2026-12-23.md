# What the TTS measurement found, 2026-12-23

The instrument is `app/src/androidTest/java/com/sachinbaria/easyvoice/TtsMeasureTest.kt`, run by
`.github/workflows/tts-measure.yml` (dispatch only: it was the opt-in for the branch, and it no longer
starts on a push). It runs on an API 34 x86_64 emulator, which is **emulator evidence, not a phone**,
and it measures the `PiperEngine -> InAppPlayer` path only. The service's direct callback path
(`EasyVoiceTtsService` writing into the platform's own AudioTrack) is not measured by it.

Voice: `en_US-amy-low`, 16 kHz, on emulator-5554.

## 1. The ONNX optimisation level: keep ALL_OPT? No.

Same model, both levels, one boot, one round of five inference runs each:

| level | session created | inference average | inference best | samples |
| --- | --- | --- | --- | --- |
| BASIC_OPT | 410 ms | 122 ms | 98 ms | 17,664 |
| ALL_OPT | 506 ms | 104 ms | 84 ms | 17,664 |

The two graphs are **not bit-identical**: 297 of 17,664 samples differ, worst difference 1 (one
least-significant bit, about 1/32768 of full scale). A rounding difference, but not equality.

Decision (2026-12-23): **stay on the level the app uses.** First-word latency is the priority, the
96 ms is paid on every cold voice load, and the 18 ms per inference only repays it after several
chunks. A one-word label is one chunk and would only pay. Any change here also needs the owner's ear
before it ships, because the output is not identical. Do not re-open this without a physical phone
and a listening test.

## 2. The buffer: platform minimum, or the 100 ms floor?

The same two utterances, same boot, same APKs, the size the only difference. Underruns are the
platform's own `AudioTrack.getUnderrunCount`.

| phase | buffer | label underruns (cumulative) | sentence underruns (cumulative) |
| --- | --- | --- | --- |
| platform minimum | 1,464 frames = 91.5 ms | 0 (0) | 0 (1) |
| 100 ms floor | 1,600 frames = 100.0 ms | 1 (1) | 0-1 (1-2) |

**Both sizes ran dry.** Repeated in two separate runs with the same outcome. So on this emulator the
buffer is not the cause of the dryness - the writer stalls, or the emulator's audio HAL does - and the
emulator cannot show that the smaller buffer is safe.

Decision (2026-12-23): **keep a floor of 100 ms**, i.e. the track takes the larger of the platform's
own minimum and 100 ms of the rate. The owner's rule is that no glitch is accepted in exchange for a
smaller buffer, and this evidence cannot distinguish the two. A physical-phone measurement is what can
reopen it.

The per-utterance figures are deltas of a cumulative counter sampled every 25 ms, so they are a lower
bound; the cumulative column is the reliable one.

## 3. What a label and a sentence cost, for reference

onStart and onDone are **callback timestamps**, not presentation. First-presented is only measured
where the track began at zero (a fresh track); after that the track is reused and the head is already
past zero.

| run | onStart callback | onDone callback |
| --- | --- | --- |
| label, cold (first utterance of the process) | 598-1,135 ms | 1,464-1,883 ms |
| label, warm | 100-296 ms | 888-1,172 ms |
| sentence | 206-720 ms | 2,990-3,592 ms |
