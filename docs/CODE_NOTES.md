# Code notes

The reasoning behind the code, kept out of the code.

The source carries one short line where a specific line must not be undone — the
trap cases, where a future reader would otherwise delete the line as redundant.
Everything else that used to sit in a comment in the source lives here, organised
by area, so someone about to change an area can read that area's reasoning first
instead of scrolling past it while editing.

Two neighbours, so this file does not repeat them:

- `docs/INVARIANTS.md` — the rules that must hold across the app, each with the
  bug that proved it, and the ones a checker enforces.
- `docs/AUTOTTS_MAP.md` — the correspondence between AutoTTS's code and ours,
  for anyone comparing the two.

How to read an entry: **Decisions** say what was chosen and why, with the
owner's dated words where there are any. **Measurements** give the number and
how it was measured, so it can be re-run rather than trusted. **Traps** say what
looks wrong and is not, or what must not be undone.

---

## The speech service — EasyVoiceTtsService.kt

### Foreground notification and audio focus

**Decisions**

- The notification channel is built with `NotificationChannelCompat` from
  androidx.core (owner, 2026-09-23: a library rather than code written by hand).
  `NotificationChannel` is API 26 against minSdk 24 — the second of the two
  Android 7 crashes found on 2026-09-10 — and the Compat builder carries that
  check itself: below 26 `createNotificationChannel` does nothing, which is what
  the hand-written guard and its separate API-26 method did. Its defaults were
  read in core 1.19.0 and are the platform's own (the default notification
  sound, no lights, no vibration, badge on), so the channel is unchanged.
- An utterance is finished with `done()` alone, with no AudioTrack per utterance
  (owner, 2026-10-14: *"yah TalkBack wala jo audio wala hai na vah to jugaadu
  lag raha hai ... 1 MS ka bhi latency nahin hona chahie"*). Easy Voice plays
  nothing itself; the engine each chunk is handed to plays it.

**Traps**

- **Do not add `start()` to `finishCallback`.** In AOSP's
  `PlaybackSynthesisCallback`, `done()` with no `start()` dispatches the
  caller's `onDone` at once (and logs one `Log.w`, "done() was called before
  start() call"), and `stop()` with no `start()` dispatches `onStop` at once.
  `start()` would queue a `SynthesisPlaybackQueueItem` whose `run()` builds a
  real AudioTrack in this process (`BlockingAudioTrack`: `createTrack` in
  audioserver plus a native thread), writes nothing to it, then stops and
  releases it — on every swipe, in audioserver beside the engine's own
  `createTrack` for the same words, and with the screen reader's `onDone` held
  behind that release. All it would give the caller is `onStart` (and
  `onBeginSynthesis`), and TalkBack uses `onStart` only for its latency
  statistics: `FailoverTextToSpeech` → `SpeechControllerImpl` runs utterance
  start actions that nothing registers (`SpeakOptions.setStartingAction` has no
  caller in the tree) and `TtsLogger`'s is empty; its queue moves on
  `onDone`/`onStop` alone. `isSpeaking()` is unchanged either way, because
  `SynthHandler` holds the item for as long as `onSynthesizeText` waits.
  DELIBERATE DEPARTURE: AutoTTS starts the callback in the engine's `onStart`.
- **Only the keep-alive starts the callback.** Its `audioAvailable()` refuses
  every buffer of silence without `start()`. The format declared is the format
  of the sound that goes into it: `callbackRate` is the rate of the PCM the
  direct path writes, and 16 kHz only while the callback carries nothing but the
  keep-alive's silence (an utterance another engine speaks; the framework names
  no sample rate or channel count, and silence has no pitch). It used to declare
  16 kHz always — the owner's "16 kbps" (2026-12-22) — which is a pitch an
  octave's fraction low the moment real sound of another rate is written under
  it. Its caller starts it under `syncLock` and only while the utterance is
  still running: `start()` after a `done()` would queue an item no `done()` ever
  finishes, and that blocks AOSP's playback thread.
- **The direct path: Piper's own sound into the service's output**
  (`writeToCallback`, from `speakChunk`). AOSP builds the client's track from
  the format started there and from the request's own attributes (TalkBack's
  carry `FLAG_LOW_LATENCY`) and plays what is written with its own buffer, so
  there is no player, no 100 ms buffer and no marker between the model and the
  reader. The rate is the voice's, taken from the first piece: declaring
  anything else is what makes a voice sound low (22,050 played as 16,000 is
  three quarters of the pitch). The volume is applied to the samples here,
  because the client's track has no per-voice volume of ours. False means it
  could not take it (stopped, or the callback refused), and the request ends
  there.
- **The 100% branch** (owner, 2026-12-23): the gain is the per-voice share,
  `ownParams[2] / 100`, coerced to 0..1 just above, so the branch is entered
  only at exactly 1.0 — and multiplying a short by `1.0f` is exact for every one
  of the 65,536 values it can hold, so the bytes are identical either way.
  Below 1.0 the multiply stays, and on this path it is the only place the
  per-voice share is applied: the request's own volume is AOSP's
  `KEY_PARAM_VOLUME`, on the client's track.
