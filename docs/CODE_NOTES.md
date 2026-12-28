# Code notes

The reasoning behind the code, kept out of the code.

THE RULE, IN THREE SENTENCES, BECAUSE IT WAS BEING APPLIED DIFFERENTLY BY EACH PERSON WHO WROTE A COMMENT
(owner, 2026-12-25). Narration, restating and history come out of the code: a comment that says what the next
line already says, or what the code used to do, is the code saying it twice. Reasoning, decisions and
measurements go here, in the area's section below, organised by area, so someone about to change an area reads
that area's reasoning first instead of scrolling past it while editing. One exception stays: a warning tied to a
specific line, short, on that line, because a document nobody opens while editing that line protects nothing.

Two sides of it, so the boundary is visible rather than argued:

- **On the line, the exception.** `flat.add("0")  // the retired kind field` - three words telling the next
  reader not to delete a field that looks redundant, on the field itself. Delete the comment and someone
  deletes the line; open this file and they would not have known to look.
- **Here, the reasoning.** The trap entry below on `finishCallback`, with the AOSP internals that make it a
  trap. The line itself carries the short version - "an utterance that produced no audio ends as an error, not
  as a done" - and a pointer to this file, which is the whole pattern. The argument lives here; the
  warning and the way to the argument live on the line. Some of 2026-12-25's new comments still carry more than
  their line needs; the pass that trims them follows the port, not the other way round.

Two neighbours, so this file does not repeat them:

- `docs/INVARIANTS.md`, the rules that must hold across the app, each with the
  bug that proved it, and the ones a checker enforces.
- `docs/AUTOTTS_MAP.md`, the correspondence between AutoTTS's code and ours,
  for anyone comparing the two.

How to read an entry: **Decisions** say what was chosen and why, with the
owner's dated words where there are any. **Measurements** give the number and
how it was measured, so it can be re-run rather than trusted. **Traps** say what
looks wrong and is not, or what must not be undone.

---

## The speech service: EasyVoiceTtsService.kt

### Foreground notification and audio focus

**Decisions**

- The notification channel is built with `NotificationChannelCompat` from
  androidx.core (owner, 2026-09-23: a library rather than code written by hand).
  `NotificationChannel` is API 26 against minSdk 24, the second of the two
  Android 7 crashes found on 2026-09-10, and the Compat builder carries that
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
  releases it: on every swipe, in audioserver beside the engine's own
  `createTrack` for the same words, and with the screen reader's `onDone` held
  behind that release. All it would give the caller is `onStart` (and
  `onBeginSynthesis`), and TalkBack uses `onStart` only for its latency
  statistics: `FailoverTextToSpeech` → `SpeechControllerImpl` runs utterance
  start actions that nothing registers (`SpeakOptions.setStartingAction` has no
  caller in the tree) and `TtsLogger`'s is empty; its queue moves on
  `onDone`/`onStop` alone. `isSpeaking()` is unchanged either way, because
  `SynthHandler` holds the item for as long as `onSynthesizeText` waits.
  DELIBERATE DEPARTURE: AutoTTS starts the callback in the engine's `onStart`.
- **AND `error()` BEFORE `done()` WHEN NOTHING WAS SPOKEN (2026-12-26).** The paragraph above is about a
  PLAYBACK client, and it is still right for the interrupt: the screen reader's `speak("", ..., null)` asked
  for nothing, so that branch keeps its bare `done()`. A client that asked for a FILE is a different AOSP
  class with a different ending: `FileSynthesisCallback.done()` writes the WAV header from `mSampleRateInHz`
  and `mAudioFormat`, which only `start()` sets, so both are 0 and `AudioFormat.getBytesPerSample(0)` throws
  `IllegalArgumentException("Bad audio format 0")` BEFORE `dispatchOnSuccess`. The client gets neither
  `onDone` nor `onError` and waits for ever. That is what the emulator matrix's client column had been
  reporting as "no callback within 120 s" on all twelve API levels for a week; run 51902738931, API 36, has
  it in one place - the language refusal at 05:33:57.025 and "Synthesis ended with error: Bad audio format 0"
  at 05:33:57.032. `finishCallback` now calls `error()` first whenever the callback was never started, so
  the client is told; the guard `stopsSeen > stopsAtLastEnd` keeps that away from an utterance the client
  already stopped, because both `FileSynthesisCallback.error` and `PlaybackSynthesisCallback.error` overwrite
  the STOPPED status and the client would get `onError` for an interrupt it asked for. `start()` is still not
  added, for the reasons above.
- **Only the keep-alive starts the callback.** Its `audioAvailable()` refuses
  every buffer of silence without `start()`. The format declared is the format
  of the sound that goes into it: `callbackRate` is the rate of the PCM the
  direct path writes, and 16 kHz only while the callback carries nothing but the
  keep-alive's silence (an utterance another engine speaks; the framework names
  no sample rate or channel count, and silence has no pitch). It used to declare
  16 kHz always, the owner's "16 kbps" (2026-12-22), which is a pitch an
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
  only at exactly 1.0, and multiplying a short by `1.0f` is exact for every one
  of the 65,536 values it can hold, so the bytes are identical either way.
  Below 1.0 the multiply stays, and on this path it is the only place the
  per-voice share is applied: the request's own volume is AOSP's
  `KEY_PARAM_VOLUME`, on the client's track.

### A chunk waits for its engine to finish starting

**Decisions**

- After every cold start of the process - boot, Clear all, a memory kill, an
  update - the screen reader binds the service and speaks at once, while every
  engine's client is still being built (state 0) or restored (state 1).
  `loadVoice` only takes state 2, so those first utterances found "TTS is not
  ready" and were dropped in silence, which is exactly the moment a blind user
  needs to hear where they are. The synthesis thread (the first chunk) and the
  speak thread (a next chunk) now wait for that one engine to settle (owner,
  2026-10-01: *"package se jo scan ... restore ... kuchh to problem ho rahi hai
  ... start aur close ... koi gap"*).
- **No new clock.** The wait ends only on events that already exist: the
  engine's init or restore answering (`initFinished`, or the restore listener
  calling `engineSettled`), the 30 s init and restore watchdogs (they settle the
  state too), an interrupt (`onStop` sets `isStopped` and notifies `syncLock`),
  the next utterance (a new generation), and `onDestroy`. It waits on
  `syncLock`, which every one of those already notifies.
- **The fast path** in `awaitEngineStarting`: once every engine has answered
  there is nothing to wait for, and asking which engine the language uses walks
  the whole language list on every load. A wrapper only ever enters state 0 or 1
  on the main looper (pool fill, restore), and the loop re-reads the state under
  `syncLock`, so skipping can only miss a start that also began after this
  utterance asked - which the old code would equally have found settled.
- **One wait loop for both callers** (2026-11-11): the language's engine and an
  app's own engine waited in two copies of the same loop. `note` only marks the
  log line.

**Measurements**

- The Test-button case that used to wait here: up to the engine's 30 s init
  watchdog when the engine never answered, measured 28.8 s on the JVM.

**Traps**

- AOSP's queued `LoadLanguageItems` run on the synthesis thread outside
  `onSynthesizeText`, where an interrupt does not reach our `onStop`, so they do
  not wait.
- The wait is called BEFORE `onLoadLanguage` takes `this`, so no lock is held
  while waiting.
- **The Test utterance must not wait here** (2026-12-11). It is Easy Voice's own
  request, and AOSP stops only the caller's own current item on a flush
  (`TextToSpeechService.stopForApp` -> `maybeRemoveCurrentSpeechItem`), so while
  it waited the screen reader's speech queued behind it. Voice setup waits for
  the engine on its own screen (`VoiceSetupActivity.testWhenReady`, on
  `engineEvents`) and speaks once it has settled; this thread never waits for a
  Test.

### The two ways an utterance ends

`endSynthesis` and `unlockSynthesis` are AutoTTS's `O(cb,int)` and `r0(int)`.
Owner, 2026-09-17: *"on stop wala bahut sari jagahon per ... on done on event is
sab chijen lagi hui hai ... call back yah thoda ek bar research karke complete
karo properly TTS ka jo properly jo system hota hai na exactly A to Z."*

**Decisions**

- The count was the complaint: this file had NINETEEN places that wrote
  `synchronized(syncLock) { isStopped = true; syncLock.notifyAll() }` by hand.
  AutoTTS has four, and three of them are these two functions plus the
  empty-text flush. Our sites already wrote the identical log lines, in the
  identical order, with the identical guard; they spelled the body out instead
  of calling the function. The repair was a refactor with no behaviour change
  that moves towards AutoTTS rather than away from it.
- Eight sites are now `endSynthesis()`: #2/#3, #4, #5, #6, #7, #8, #9, #14. Two
  are `unlockSynthesis()`: #12 and #14.
- `n` is a `String`, not an `Int`, because one site computes its own number
  (`if (next.typeCode == 1) 2 else 3`), exactly as AutoTTS's caller does.

**Traps**

- What deliberately did NOT move, because the body genuinely differs: our own
  `onStop()` override and the empty-text flush set BOTH flags (AutoTTS's `q0`, a
  third shape); `releaseWaitWithoutSpeaking` and the `onSynthesizeText`
  catch-all finish the callback themselves (AutoTTS's `N`, which also STARTED
  it, and nothing starts an utterance's callback since 2026-10-14; see
  `finishCallback`); `onEngineProcessGone` releases on an event rather than at
  an exit.
- `O(cb, n)` calls `done()` only if the callback has already started and has not
  finished; ours calls it whenever it has not finished, because nothing starts
  it. That is the one intended difference between the two.

### The callback is answered before the synthesis thread is released (2026-12-27, piper #82)

**The mechanism, read in AOSP (main and android16-release).** A `synthesizeToFile` request is served by
`SynthesisToFileOutputStreamSpeechItem`: `playImpl()` runs our `onSynthesizeText`, then `SynthesisSpeechItem.playImpl`'s
safety net (`if (hasStarted() && !hasFinished()) done()`), then closes `mFileOutputStream` as its last statement.
`FileSynthesisCallback.closeFile()` only drops its own reference ("File will be closed by the SpeechItem in the speech
service"), so the real channel belongs to the SpeechItem and is closed the moment our method returns. `done()` sets
`mDone` under `mStateLock` and then, OUTSIDE the lock, does `fileChannel.position(0)` and writes the WAV header; on a
closed channel that throws `ClosedChannelException`, the framework logs "Failed to write to output file descriptor",
and returns ERROR without `dispatchOnSuccess`. The client therefore waits for an `onDone` that never comes while our
own log says `done-audio-carried`.

**So `done()` is reachable twice on one request and reachable after the close.** Twice: the framework's safety net and
our own answer both call it (the loser gets "Duplicate call to done()"). After the close: whenever our answer is
dispatched from a thread other than the synthesis thread, because the synthesis thread has already returned.

**The fix, and what it does not change.** `endSynthesis` answered the client and then released the synthesis thread;
the two are swapped, so the release cannot happen while `finishCallback` is still running and the framework cannot
close the stream before `done()` has written it. Unchanged: the boundary (`stopsAtLastEnd`) is still written inside
`finishCallback` before the release, the tail still answers `-3` when nothing spoke, and a playback client is
unaffected because `PlaybackSynthesisCallback.done()` only enqueues.

**History, because it is the reason this order was avoided before.** Port wiring #117 rejected answering before the
notify. That was before #118 moved the boundary into `finishCallback`; at the time the boundary was written only in
`onSynthesizeText`'s finally, so answering first moved it. It is not this order, and port wiring is the check that
says so.

**The split between the harness and the device test, written down so neither is read as the other (2026-12-27).**
`tools/verify/endsynth` lifts `endSynthesis`, `finishCallback`, `unlockSynthesis` and the tail of `onSynthesizeText`
and drives them over a REAL `FileChannel` with AOSP's two callback classes, by their own names, so
`position(0)` on a closed channel really throws. What it protects is the ORDER: the answer finishes before the
release, therefore no schedule can land the close under it, and the harness takes the worst schedule the device can
produce - a released synthesis thread runs to its close before the answering thread's next statement - so the pass
is not a lucky interleaving and `EV_NEG=releasefirst` (the two statements swapped back) fails every file-client case
with `ClosedChannelException`. What it cannot protect is the ASSUMPTION: that AOSP closes the stream when
`onSynthesizeText` returns. The harness *is* that assumption, written in its fake `SpeechItem`. `PiperSpeakTest:t4c`
is the only thing that checks it against the platform. So a green `endsynth` means "this tree answers before it
releases"; it does not mean the device path is covered, and it does not make t4c redundant. If AOSP ever changed,
`endsynth` would stay green and t4c would go red - which is the shape of the evidence, not a gap in it.

### The word iterator's locale changes nothing (2026-12-27, item withdrawn)

The audit item: `PiperText.expandAbbreviations` asks for `BreakIterator.getWordInstance()` with no argument, which is
the phone's default locale rather than the voice's, and it should pass `ULocale.forLocale(locale)` so the
dictionary-based scripts get their dictionaries. It was measured instead of assumed, and it is not true of the ICU that
ships now: in ICU 79.1 the dictionary break engines are in the default word rules, so Thai, Lao, Khmer, Burmese,
Japanese, Chinese, Han and the two scripts the app actually ships break **identically** with and without the locale --
8 cases, 0 differences. The change would have been a no-op on the text path, so it was withdrawn rather than landed.

`tools/verify/icuwords` holds the measurement and fails the day a future ICU makes the locale matter for any of those
scripts, because then `PiperText` really does need the argument.

**What it looked like.** The item was written from ICU's own documentation, which describes dictionary breaking as
chosen by the locale. That was true of the older BreakIterator configuration and is not true of the rule set the library
ships now. Reading the documentation is not measuring the library.

### The settings read at cold start is bounded by the preload (2026-12-27, kept as it is)

The audit entry said `LangStore.prefs()` is a blocking DataStore read on cold start - it is `runBlocking {
settingsStore.data.first() }` on the main thread, called from the service's `onCreate` - and that it should
be moved off the main thread. It should not, and the reason is that the move has already been made.

**What the tree already does.** `LangStore.SettingsPreload` is an `androidx.startup` Initializer, registered in
AndroidManifest, so it runs at process start before the service or any screen. Its `create` starts the settings
read on a background scope and keeps the Deferred (`LangStore.preload`), and `PiperVoices.reconcile` launches
its own work on a scope (`PiperVoices`). So the read is in flight before anything asks for it, and `.first()` in
`prefs()` is answered from DataStore's in-memory value rather than from the disk. What is left is a bounded wait on a
read already started, whose worst case is the service starting before that read finishes - the guide's own pattern for
a synchronous read, which is what the comment above `prefs()` says.

**What removing it would cost.** `onCreate` would have to return before it has settings, so `loadAllSettings`, the
language sets, the flags and the engine pool would each need a defined answer for a bind or a speak that arrives in
that window. That is the synthesis path, and the failure there is not a frame of jank: it is the wrong voice, or no
voice, on the first utterance after a cold start. Silence is the one outcome this app may not produce, which is why the
bounded wait is the better trade.

**The test such a change would need**, so it is not reopened without one: cold start, speak immediately, and the stored
settings and the right voice were the ones used. Until that exists and passes on a device, the current shape is correct
and this entry is the reason it stays.

### SilentText stays (2026-12-27, decided)

Two inventories disagreed about `SilentText` (`ComposeTheme.kt`): the UI one said keep it, the dependency audit said
it was a free swap for Compose's `Text` with `clearAndSetSemantics`. It stays, and the reason is the mechanism rather
than a preference.

`clearAndSetSemantics` clears the PROPERTIES of a node; the node itself still exists. Inside a control that merges its
descendants, that is the defect the component was written for: the role and the caller's `contentDescription` go to a
FAKE child node and the focused node carries neither, so TalkBack sometimes reads the fake instead of the control,
another reader states the role twice (the owner's "button button", 2026-09-03), and a reader that looks only at the
focused node hears nothing. `SilentText` draws the words with Compose's own `TextMeasurer` and `drawText` in a `Layout`
with no content, so there is no semantics child at all and the control's own role, state, click and name land on the
one focused node.

The swap would therefore reintroduce exactly the class of bug the file's header records, on every control that uses it.
It is used only where the drawn words are already the control's name; text that nothing else speaks stays a `Text`.

### The onPause settings write is already queued (2026-12-27, decided, and the entry was stale)

The entry said the four screens' `onPause` makes a blocking disk write on the main thread - `runBlocking { launch { edit
}.join() }` - and that it should be recorded as an exception or moved to `onStop`. Neither is needed: it was changed on
2026-11-20 and the change is in the file. `LangStore.persistEverything` ends in `writeLater(ctx) { it += editor }`, and
the comment above it records the measurement that made the owner change it - DataStore 1.3.0, 1.0-1.5 ms with nothing
changed and ~2.4 ms with one value, with a process killed inside that window able to lose the last change, and the file
never torn because DataStore writes a temporary file and renames it.

So `LangStore.write` (the blocking one) is no longer on the screen-leave path at all; its remaining caller is the scan's
persistence in `EngineFinder`, where the next thing may be the process going away and the wait is the point. Moving the
write to `onStop` would not remove a block, because there is no block left to remove.

### Audio attributes, built once

**Decisions**

- `USAGE_ASSISTANCE_ACCESSIBILITY` + `CONTENT_TYPE_SPEECH`, built once
  (2026-09-24). The same attributes were built four times over: the old audio
  focus request and the three places that install them on an engine client. Three
  of those spelled the constants as `11` and `1`, a leftover from an
  API-15 check jar that had no `AudioAttributes` (the values were right).
  `AudioAttributes` is immutable, so one instance serves every caller.

### The foreground service and its flag

**Decisions**

- The foreground service no longer waits for the notification permission
  (2026-09-24). It used to return at once when `POST_NOTIFICATIONS` was not
  granted, so on Android 13+ a user who switched "Show persistent notification"
  on and then said "Don't allow" got nothing at all: no foreground service, and
  Android free to stop Easy Voice again. Android's own page says otherwise,
  verbatim: *"Apps don't need to request the POST_NOTIFICATIONS permission in
  order to launch a foreground service. However, apps must include a
  notification"* : which is still passed. With the permission off the
  notification is kept out of the drawer (the app is listed in the Task Manager
  instead) and the service is foreground all the same.
- **The flag alone** (owner, 2026-10-01). Only this service starts its foreground
  state, a new instance starts without it, and stopping the service removes it,
  so `foregroundStarted` is exact, and that is the reasoning the OFF branch of
  `onSynthesizeText` already uses. The `activeNotifications()` binder call it
  replaces ran on EVERY utterance while the switch was on and the start had been
  refused.
- **A refused start is not retried from an utterance.** From the background
  Android 12+ refuses it every time, so each retry was an exception and a log
  line per utterance. It is cleared by `onStartCommand` (an app screen asked,
  which Android allows), and a new instance starts with it clear.

**Traps**

- `InlinedApi` is suppressed with a reason, not to hide a defect: the type is an
  int constant (API 29) compiled into the call, and `ServiceCompat`'s own source
  passes it on only at 29+ (`Api29Impl`/`Api34Impl`) and calls the plain
  `startForeground(id, notification)` below that, so on API 24-28 the number is
  never handed to the platform.
- One call for every API level: `ServiceCompat.startForeground` picks the
  platform overload itself.
- A refusal is still logged by class and message: a TTS engine is NOT on Android
  12's exemption list for starting a foreground service from the background, so
  `ForegroundServiceStartNotAllowedException` is a real outcome when this runs
  from an utterance.
- `ex.toString()`, never `ex.message`: `toString()` carries the class and is
  never empty, and `message` can be.

### Audio attributes in a request

**Decisions**

- `inAppAttributes` mirrors AOSP's `AudioOutputParams.createFromParamsBundle`:
  the request's `audioAttributes`, else its stream type (default
  `STREAM_MUSIC`) with `CONTENT_TYPE_SPEECH`, after the two switches : "Force to
  use audio accessibility stream" plays the chunk as accessibility speech, and
  "strip audio attributes" drops the request's.
- The bundle key is `@hide`: `"audioAttributes"`, which the reader's own
  `TextToSpeech` client merges in from `setAudioAttributes`. `BundleCompat` reads
  the typed parcelable on every API level; a bundle that cannot be read answers
  false, i.e. ours are forced as before.

### Lifecycle and onCreate

**Decisions**

- `onCreate` is ordering-critical: context, logger and the logging flag come
  before `super.onCreate()`, and the language sets are pushed only after
  `loadAllSettings` has filled them.
- **One settings snapshot for the whole start** (owner, 2026-11-20): the logging
  flag, the engine order, the voice list, the language list and
  `ensureSettings`'s four loaders each took their own read, eight blocking reads
  in all.
- **The foreground start moved AFTER `loadAllSettings`** (owner, 2026-10-01). The
  flag is a static that `loadAllSettings` fills, so in a fresh process (boot,
  Clear all, a memory kill: exactly when it matters) it was still false above,
  and the foreground service only started at the first utterance. AutoTTS has
  the same order (`onCreate` tests `a0` before `n.q()` loads it); a DELIBERATE
  DEPARTURE.
- The version line at the top mirrors `AutoTtsService.onCreate`'s `c3.a0.c` and
  `c3.a0.b`, so every log a user shares names the build it came from. "Unknown"
  and -1 are what `a0` answers when PackageManager cannot find the package.

**Traps**

- **Every step is guarded separately** (2026-09-11), and this is the most
  catastrophic failure in the whole app: a throw anywhere in `onCreate` leaves
  the TTS service dead, the phone with no voice at all, and START_STICKY
  restarting it straight back into the same state. Two real crashes of exactly
  this shape were found on 2026-09-10 (`AudioFocusRequest` and
  `NotificationChannel`, both API 26 against minSdk 24), and both were total for
  every Android 7 device. Guarding separately rather than the block as a whole
  is the point: these steps are independent, so a device where one fails should
  still get the others.
- **No audio focus here any more** (owner, 2026-10-15: what the screen reader
  does itself, we do not). AutoTTS's `l0()` asked for permanent `AUDIOFOCUS_GAIN`
  the moment the service was created, i.e. every time the process started:
  whatever was playing (music, a podcast) got `AUDIOFOCUS_LOSS` and stopped for
  good, and it did nothing for the speech, which the engine plays in its own
  process. The reader takes focus for its own speech: TalkBack's
  `SpeechControllerImpl.handleSpeechStarting` requests
  `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` and `handleSpeechCompleted` abandons it,
  around every utterance. From Android 15 the request was refused in the
  background anyway. DELIBERATE DEPARTURE.
- **`ex.message ?: ex.toString()`, never `message!!`** (2026-09-10). It was
  `ex.message!!`, AutoTTS's `Objects.requireNonNull(exception2.getMessage())`
  byte for byte, and that is what makes it a defect rather than a style point: a
  great many exceptions carry a NULL message (a bare SecurityException, a
  framework NullPointerException, any `throw Foo()`), so on the one path that
  exists to REPORT a failure it would throw a second exception, out of
  `onCreate`, and take the whole TTS service down with it. The phone would then
  have no voice at all. The reachability argument (the whole body of
  `startForegroundIfPossible` sits in its own `catch (Exception)`) is real but it
  is not a licence to leave a landmine on the reporting path; the owner asked for
  it fixed and the cost of being wrong is total. AutoTTS's own `p0()` uses the
  same `?: ""` shape at the identical site.

### Staying started, so Android brings Easy Voice back after a kill

Owner, 2026-11-11: *"Xiaomi jaise devices mein app apne aap band ho jaati hai ...
Android ka jo source hai usi ko chhan maro"*.

**Decisions**

- The service starts ITSELF while it is in use: `startService` of its own class,
  the documented way a bound service also becomes started. Android allows that
  only while our uid is active (`ActiveServices.startServiceLocked` →
  `getAppStartModeLOSP`: a uid that is not idle), which it is whenever the system
  binds us for a screen reader (IMPORTANT_FOREGROUND) or a screen of ours is in
  front. Then a kill is followed by Android's own restart ("start-requested"), and
  the screen reader's next attempt finds us running.
- It ends by itself too: when nothing binds us any more the uid goes idle and
  `ActiveServices.stopInBackgroundLocked` stops the service ("Stopping service due
  to app idle"). Nothing of ours keeps it: no clock, no notification, no
  permission.
- **Two tries per service instance**: from `onCreate`, and at the first utterance
  if the start has not arrived. Android's own restart after a kill creates us
  while the uid is still idle, so the `onCreate` try is refused there; that is
  harmless, because the restart keeps the service started itself
  (`onStartCommand` with a null intent sets `keptStarted`). Hence a debug line,
  not an error.
- The exit-reason log (2026-10-08) exists because a "it suddenly stopped speaking"
  report is very often one of Android 11+'s own process-exit reasons, and until
  then the log could not say which.

**Traps**

- **Read in AOSP main, not assumed**, and the finding is the whole reason this
  code exists: `ActiveServices.scheduleServiceRestartLocked` brings a service
  back after a process dies ONLY if it was STARTED and not stop-if-killed
  (START_STICKY), or while a BIND_AUTO_CREATE connection is still there;
  `bringDownServiceIfNeededLocked` cancels the restart once neither is left. Easy
  Voice was never started, only BOUND: TalkBack's `TextToSpeech` binds us through
  the system (`TextToSpeechManagerPerUserService`, a `ServiceConnector.Impl`), and
  `ServiceConnector.binderDied()` calls `unbind()` the moment our process dies. So
  no connection was left either, and the START_STICKY we have always returned
  never applied: after ANY kill, an OEM's or the low-memory killer's, Easy Voice
  stayed dead until TalkBack tried again, and then started cold while TalkBack was
  speaking.
- **Why that mattered for the reader, not just for us**: TalkBack's
  `FailoverTextToSpeech` counts every failed speak against the dead client
  (`trySpeak` returns ERROR, `attemptTtsFailover`), and at
  `MAX_TTS_FAILURES = 3` it moves to the next engine (Google) and stays there
  until `TTS_DEFAULT_SYNTH` changes or TalkBack restarts. A cold start that takes
  a few utterances is all it needs.
- **The exit-reason read went with the logging layer** (2026-12-24). It was a
  binder call (`ActivityManager.getHistoricalProcessExitReasons`, the platform's
  own record, with no androidx form) plus a settings write (`last_exit_logged`)
  on every process start, and its only product was log lines. With no logger
  there is nothing left to read it for. `backgroundWork` stays: it has other
  users (`preloadInAppVoices`).
- `backgroundWork` is cancelled in `onDestroy` (structured concurrency). A
  throwaway `CoroutineScope(...).launch` belongs to nothing, which is the
  GlobalScope pattern kotlinx.coroutines warns about, outliving the service that
  started it. `SupervisorJob`: one failed job does not cancel the others.

### The detector's answer, and the marker that is still on it

**Traps**

- **`detectWindowOrSpans` still returns `<language>\u0001<log text>`, and the strip
  in `detectWindowThenAggregate` is NOT dead code.** The logging layer was removed
  on 2026-12-24, and the two halves of this crossing moved differently: the Kotlin
  side stopped passing a logging flag (it passes a literal `false` now, so the
  payload is always empty) and stopped printing the payload, while the native side
  was never opened and still appends the marker unconditionally
  (`tts_engine_core.cpp`, `flat.push_back(result + "\x01" + log)`). The strip is
  therefore the only thing between the answer and a language string ending in
  `\u0001`. Delete it as "dead logging code" and every windowed answer becomes
  `en\u0001`, which is not a language: it falls through to `aggregateOf`, then to
  the script family, and the reader hears the wrong voice in auto and Google mode
  with nothing failing anywhere. The append and the strip go in one commit or
  neither does.
- **What proves the removal itself changed nothing:** modegold, `PASS: 576 golden
  lines unchanged`, on the removal tree and on its parent; and
  `tts_engine_core.cpp` is byte-identical between the two (`git diff --stat`
  empty). scriptfamily and the segmenter harness read the same file, so their
  answers cannot have moved either.

### The version line, the notification switch, and the kinds of start

**Decisions**

- **The version in the log line comes from the build** (2026-09-24). It used to be
  `c3.a0.a/b/c` ported: ask PackageManager for our OWN `PackageInfo`, a binder
  call with an API-33 branch for `PackageInfoFlags`, and "Unknown" / -1 for a
  lookup that cannot fail for the package asking about itself.
  `BuildConfig.VERSION_NAME` / `VERSION_CODE` are written by AGP from the same
  `versionName` / `versionCode` in `app/build.gradle.kts`, so the line prints the
  same two values, the way the About screen already reads them.
- **"Show persistent notification" takes effect the moment it is switched on**
  (2026-09-24). It used to wait for the next utterance, which is in the
  background, where Android 12+ may refuse a foreground start, so the one setting
  that keeps Easy Voice alive through Clear all and battery optimization could
  stay off without a word. The app's screens now send a start
  (`applyForegroundSetting`) while they are showing, and Android lets an app on
  screen start its foreground service.
- **The start is no longer undone when the switch is off** (2026-11-11). It was
  (`stopSelf`), so that "off" meant "only as long as the system keeps us bound".
  The service now keeps itself started while it is in use (`keepStarted`), because
  the start is what makes Android restart it after a kill; the switch decides only
  the FOREGROUND state and its notification. Android ends the start itself once
  nothing uses us.

**Traps**

- Three kinds of start arrive in `onStartCommand`: a screen's
  (`applyForegroundSetting`), ours (`ACTION_KEEP_STARTED`), and Android's restart
  after a kill (`intent == null`: START_STICKY with no pending start). Only a
  screen's clears an earlier foreground refusal, because Android lets a screen in
  front start the foreground service while the other two arrive from the
  background, where `onCreate` has just tried.
- Switching the notification off must not become `stopSelf` again: the foreground
  state and the start are two different things, and the second is what survives a
  kill.

### The recall waits for the whole walk, not for onCreate

Owner, 2026-12-23: *"jaise hi main application ko update karta hun ... turant
Google TTS mar jata hai, vo bind hi nahin ho pata"*.

**Decisions**

- A start does not recall by itself; the walk's own end does, and that is the
  first moment every engine the walk knows is bound. A warm process (the walk
  long over) recalls at once, which is what a screen opening the app needs. An
  empty pool recalls nothing: calling the reader back with no engine of ours
  behind it is the same teardown with nothing to lose.
- A start that cannot recall yet is KEPT, not dropped (2026-12-23): the walk's
  end will recall, and the first reason to arrive names the event that started
  this process. Without it the end would report only that the engines were ready,
  which is true of every cold start and names no cause.

**Traps**

- `onCreate` binds only the FIRST wave: the engines a language is set up on
  (`startNextInitEngine` → `startEngineClient`). Every other installed engine is
  bound later, and only once EVERY first-wave init has landed (`initFinished` →
  `startEngineClient`, when `initializingIndex` reaches `firstWaveSize`).
  `onCreate` and `onStartCommand` are back-to-back messages on the main looper
  (`handleCreateService`, then `handleServiceArgs`), and each first-wave init is
  a binder round trip through the system's TTS manager, so the second wave is
  certainly not bound when the start's recall runs.
- **What recalling early costs**, from AOSP and recorded as docs/INVARIANTS.md
  #45 and #49: the recall (`notifyChange` of `TTS_DEFAULT_SYNTH`) reaches
  TalkBack's `FailoverTextToSpeech.updateDefaultEngine` → `setTtsEngine`, whose
  first act is `attemptTtsShutdown` on the client it failed over to; and
  `ActiveServices` brings a service that is neither STARTED nor bound down at once
  (`bringDownServiceIfNeededLocked` → `isServiceNeededLocked`). The engine torn
  down mid-sentence is the one that comes back refusing every language and never
  answering, which is the reported symptom, on every engine the walk had not
  reached yet.
- **The trade, stated**: an engine whose init never lands holds the recall back
  until its own 30 s watchdog gives up (`startEngineClient`'s `postDelayed`), so a
  reader that failed over can wait that much longer than it used to. That is the
  price of never calling it back before we hold anything, and it is the right way
  round: late speech is recoverable, an engine torn down under its own sentence is
  not.

### The engine pool: an unresolvable engine name binds the user's default engine, and reports SUCCESS

That is the fact the whole class is shaped around. An engine name the system
cannot resolve makes AOSP's `initTts()` fall through step 1 and bind the USER'S
DEFAULT engine instead, which is Easy Voice, and report SUCCESS. So a restore
"worked" while producing a client pointed back at us, and the init guards and
`rawPkg` both exist because of it. A reader who does not know this will read
`rawPkg` as defensive noise and delete it.

`EngineWrapper` holds one `TextToSpeech` client per installed engine. `state == 2`
means ready.

**Decisions**

- **`rawPkg` beside `pkg`.** `pkg` is AutoTTS's own loose comparison key: every
  lookup in this file matches on it, so it must stay stripped. But it is NOT a
  package name any more: `_` is legal in an Android package, and `com.x.my_tts`
  normalises to `com.x.mytts`, which is not installed. Construct a
  `TextToSpeech` with `rawPkg`; compare engines with `pkg`. Comparing a RAW
  package name against a wrapper's is the exact defect that made
  `onEngineProcessGone` unable to match its own engine, which is why
  `isSameEnginePkg` strips both sides through `normPkg`. Equal strings
  normalise equally, so the common case - the client bound to exactly the
  package it was built for - answers without `normPkg`'s four `String.replace`
  allocations (owner, 2026-10-01).
- **`audioAttrSet` is ours, and it is cleared.** True means "the client currently
  in `tts` has had our `USAGE_ASSISTANCE_ACCESSIBILITY` attributes installed on
  it". It is cleared wherever `tts` is replaced, in `RestoreInitListener`.
- **One restore per episode (owner, 2026-09-23).** Read `restoreEngine` before
  changing any of the six flags:
  - `restoring` a restore of THIS engine is in flight.
  - `restoreSpent` this episode's one restore has been used. Only an event
    clears it: the engine spoke, its process came back, its package was updated,
    or Easy Voice was chosen in the system's TTS settings.
  - `processGone` our keep-alive binding saw the process die and has not seen it
    come back. A restore now would only wait for the same restart, so it waits
    for the event.
  - `restoreWanted` an event that hands the restore back arrived WHILE a restore
    was in flight. If that restore fails, it is made once more instead of the
    event being lost.
  - `needRetryUsed` the one extra restore a language may ask for after a restore
    FAILED with the engine's process up has been used. Given back with the
    restore by every event (`rearmRestore`), so it is at most two per episode.
    The owner's words for it (2026-10-01): "update karta hun ... tab kaam nahin karta". Nothing else
    hands the restore back when the engine simply answered badly once - no death, no package event, no
    scan while the app stays closed - so the language stayed silent until the app was opened.
  - `notInstalled` the engine's package was gone when a restore's init never
    answered (J-21). Not a timeout: no restore is tried again until an event
    says it is back, which `rearmRestore` clears.
- **The refusal cache describes the client**, so `forgetClientState` clears it.
  `refusedLocale` is the last locale this client refused while provably live,
  set by `setLanguageFailed`; `refusedLasting` says waiting will not end that
  refusal (the engine lists voices and none installed for that language, and is
  false while it has no voices at all yet or one for it); `refusedIso3` is the
  refused locale's ISO3 language so that a success of the same language in
  another spelling (a voice's `hi_IN` against a refused `hin_IND`) is recognised
  by `loadSucceeded`; `refusedWhy` is what the engine itself said when it first
  refused.

**Traps**

- **The constructor defect.** `restoreEngine` used to hand `pkg` straight to the
  `TextToSpeech` constructor, and that is the SECOND way into the defect the init
  guards catch: an engine name the system cannot resolve makes AOSP's `initTts()`
  fall through step 1 and bind the USER'S DEFAULT engine instead, Easy Voice, and
  report SUCCESS. So for any engine with an underscore in its package, every
  restore produced a client pointed back at us. Hence `rawPkg`.
- **Do not copy AutoTTS's flag.** AutoTTS's `k0.h` is the same `audioAttrSet`,
  but it is only ever set to true (`AutoTtsService` noexc, three sites) and
  never cleared, which is wrong for a field that describes a client object
  AutoTTS itself replaces on restore.
- **Why `refusedWhy` is kept at all (owner's log, 2026-11-25).** The refusal
  above is asked about once, so every later failure of that language logged only
  "again -- kept", and a log switched on after the first refusal (the owner's,
  after an update) never showed the engine's own answers at all. It is kept with
  the refusal, printed with every repeat, and in the "Logging on" summary.
- **The refusal cache must not outlive the refusal (2026-11-21).** It is cached
  so that a language the engine refuses does not pay a `getVoices` marshal per
  chunk: "the same answer from the same client until that client is replaced or
  its process dies". It was not. An engine that refused while it was still
  loading its voices (a cold start), or before its voice data was downloaded,
  later loads that language, and the refusal stayed. The next failure of that
  language on this client then skipped the probe, so a dead client was "kept"
  instead of restored, and reused the old "lasting", with which Invert TTS moves
  the language off that engine for good. A success is the engine's own answer
  that the refusal is over. Another language's success leaves it alone, and that
  is what keeps the marshal off mixed text.

#### loadSucceeded, and the client's voice

**Decisions**

- **A load of the refused language succeeding ends the refusal.** That is the
  engine's own answer that the refusal is over, and it is why the refusal cache
  cannot be trusted on its own (see the trap above). It matches the same language
  in another spelling through `refusedIso3`, and another language's success
  leaves the refusal alone, which is what keeps the `getVoices` marshal off mixed
  text.
- **`getVoice()` is answered locally.** It is NOT a local read in AOSP:

  ```
  public Voice getVoice() { ... return getVoice(service, voiceName); }
  private Voice getVoice(service, name) { List<Voice> voices = service.getVoices(); ... }
  ```

  so every call marshals the engine's ENTIRE voice set across a binder and then
  picks one entry out of it by name, client-side. For Google TTS that is hundreds
  of `Voice` objects, each with a name, a Locale, two ints, a boolean and a
  feature Set. It is the same expensive call the 2026-09-02 pass already cached
  for the VARIANT SCAN, and it was left uncached here until 2026-09-11.
- **The mirror is exact, not approximate.** The name `getVoice()` looks up is
  `mParams[KEY_PARAM_VOICE_NAME]`, which AOSP writes in exactly two places:

  | call | what AOSP writes | what we record |
  | --- | --- | --- |
  | `setVoice(v)` | on SUCCESS only, `param = v.name` | `currentVoice = v` |
  | `setLanguage(loc)` | on success, `param = the engine's own getDefaultVoiceNameFor(...)`, a name we are never told | `currentVoiceKnown = false`, ask next time |
  | a failed call | writes nothing | leave both alone |
  | a replaced `tts` | a new client with no params | `null`, known |

  So a binder call happens only where the answer is genuinely unknown, and never
  on the repeat path.
- **`paramLocale`** is the current voice's locale as `loadVoice` last read it
  from the client's params while the voice NAME was unknown. It is kept exactly
  as long as `voiceNow()` would keep the voice it reads: dropped whenever a
  `setLanguage` makes the voice unknown again, and dropped with the client.
- **`namedBy` is whose named voice the client is on** (per-app voice, owner
  2026-11-11: *"WhatsApp ke liye Samantha ... Telegram ke liye Lekha ... donon app
  mein alag-alag kaam nahin kar rahe"*). 0: the engine's own default voice for
  its language (the last change was a `setLanguage`), or nothing loaded yet. 1: a
  named voice a language's MAIN setup asked for (`setVoice`). 2: a named voice an
  APP's voice, or its Test, asked for. With 2 the main setup puts its own voice
  back; an app's load puts back the engine's default over any named voice.
- **`appLoaded`** records that the last change to the client's voice was an app's
  load (its own voice or its Test), named or the engine's default. "Use dedicated
  engines" keeps whatever a language loaded first (`loadVoiceDedicated`'s guard);
  a voice an app put on the engine is not that, so the language's own voice is
  loaded back first and then kept again.

**Traps**

- **A `*Default` request whose locale matches the current voice does nothing at
  all.** So once two apps, or an app and the main setup, put different voices of
  ONE engine and ONE language on the client, the named one stayed for whoever
  came next. `namedBy` is what tells the main setup to put its own voice back.
  Nothing sets 2 without an app's voice, so without per-app voice every load is
  decided exactly as it was before.

#### The client was replaced: forgetClientState

**Decisions**

- **Its contract is "the client in `tts` was replaced"**, and all four replacement
  sites go through it. A new `TextToSpeech` is a new connection with empty
  `mParams`, so `getVoice()` would answer null, and the old engine's `Voice`
  objects belong to the old connection. It clears `currentVoice`,
  `currentVoiceKnown`, `localeSet`, `paramLocale`, the four refusal fields,
  `namedBy` and `appLoaded`.
- **`localeSet` joined this set on 2026-09-16, and it is the "use dedicated
  engines" silence** (owner: *"jaise hi maine on kiya tha to vah sabhi TTS bolna
  band ho gaya tha"*). `localeSet` means "`setLanguage` or `setVoice` has
  succeeded on the client currently in `tts`"; replace `tts` and that is simply
  no longer true. `RestoreInitListener` already clears `voiceName`, `locale` and
  `audioAttrSet` for exactly this reason, and `localeSet` is the one field of
  that set the 2026-09-03 pass missed. Putting it HERE rather than at the
  listener is what stops it being missed again.

**Traps**

- **A stale `true` is fatal, not untidy.** `loadVoiceDedicated`'s first act is
  `if (dedicated && localeSet) return`, so with the switch ON a wrapper carrying
  a stale true is never handed a language or a voice again and, far worse, never
  calls `setLanguage` or `setVoice` at all. Those two calls are the only things
  that can notice the client is dead, and their failure branch is the only thing
  that calls `restoreEngine`. The ordinary `loadVoice` path heals itself after a
  bad restore: it tries, fails, and restores again. The dedicated path cannot,
  because it returns before it can discover anything. The engine stays at
  `state == 2` holding a client that can never speak, nothing in the app looks at
  it again, and only force-stopping the process clears it.
- **AutoTTS leaves its `k0.f` stale here too**, and its restore listener
  (noexc:2404-2406) clears only `e` and `d`. This is the same deliberate
  departure already taken for `audioAttrSet` on 2026-09-03, on the same reasoning
  and at the same site: a flag that describes a client must not outlive the
  client it describes.

#### paramsLocaleNow: the deprecated call that must stay

**Decisions**

- **`TextToSpeech.getLanguage()` stays, deprecated since API 21, and is
  allowlisted with this reason** (`tools/check/deprecated-allowlist.txt`, entry
  3). Its body is "No service call, but we're accessing mParams": it returns
  (language, country, variant) with no binder call at all.
- **Its replacement is not the same read.** `getVoice().getLocale()` marshals
  `getVoices()`, about 470 voices on Google TTS, and this runs on the load path
  right after `setLanguage`, the path the 2026-12-17 commit cleared of exactly
  that marshal so logging would stop slowing language switching. `getVoice()`
  also answers null when the params hold no voice name, or the named voice is no
  longer installed, which would send the caller on to `voiceNow()` and two more
  marshals where this pays none.
- **`voiceNow()` is the pair's other half**: it answers `currentVoice` while
  `currentVoiceKnown`, and asks the client once otherwise.

**Traps**

- **It answers null where `getLanguage` answered the params' locale (2026-12-23).**
  `getLanguage` reported the client's own locale even with no engine voice behind
  it; this asks the engine and gives up when the engine has no language, which is
  the case `getVoice` needs the named voice in the engine's cached list for. Its
  only caller (`loadVoice`) handles the null, so this is a narrower path, not a
  crash. It is written down here so nobody "restores" the old behaviour.
- **`tools/verify/voicenow/run.sh` fails on any increase in the marshal count**,
  so a future edit that reaches for `getVoice()` here is caught rather than
  reviewed.

## The segmenter and the Unicode tables: Segmenter.kt, SegmenterRules.kt, FancyFold.kt, SharedSentences.kt

### Unicode: the platform classes and our tables

**Decisions**

- **The app asks the platform's direct class, and never asks the phone anything at runtime.** The owner,
  2026-12-26, twice: use the platform's own Unicode classes rather than pulling in `android.icu`; no version
  probe, no ICU version check. So `Segmenter` asks `Character.getType`, `Character.isLetter`,
  `Character.digit` and `Character.isWhitespace`, and `SegmenterRules.lowerCaseRoot` is
  `String.lowercase(Locale.ROOT)` - the documented functions, not tables standing in for them.
- **Our table answers exactly where the platform says UNASSIGNED.** `if (Character.getType(cp) ==
  Character.UNASSIGNED) return UnicodeData.inRanges(...)`. That is the one thing a direct class cannot do: a
  platform only knows the Unicode version it carries, and says UNASSIGNED for a character added after it,
  where our UCD 18 table has an answer. This is why the app can be newer than the phone without probing it.
- **Three sites stay ours, deliberately.** `Segmenter.isEmoji`, `FancyFold.fold` and
  `SharedSentences.smallLetter` are not restatements of a platform property, and the nearest platform answer
  is measurably different - see the measurements below. `SegmenterRules.keywordMatchesAnywhere` also stays
  ours, but for a different reason: it is AutoTTS's own six-block list, and the derived table that replaced it
  is wider (see the no-space entry below).
- **`android.icu` survives in harnesses only, and only for `Script_Extensions`.** `tools/verify/androidstub/`
  carries one class, `android.icu.lang.UScript`, delegating to ICU4J; `Script_Extensions` has no `java.lang`
  equivalent, so the span walk cannot be gated on a JVM without it. Nothing in `app/` asks `android.icu`
  directly for these lookups any more.

**Measurements** (each re-runnable; the harnesses that produced them are named)

- **Fold vs NFKC: 4,089 answers differ** over every code point - `android.icu.text.Normalizer2` NFKC changes
  every accent, every ligature, every Hangul syllable. `FancyFold` is AutoTTS's own specification
  (`clsCLD2.a`), which the voices were tested against, not a Unicode property.
- **Emoji vs the platform property: 660 characters differ** that both sides know, measured against ICU 72.1,
  because Unicode 18's `emoji-data` is smaller than Unicode 15's - U+2605 BLACK STAR is emoji in 15 and not
  in 18. A swap would start or stop an emoji run on those 660. The property constants also arrived in later
  ICU releases than the one API 24 shipped.
- **Small letter vs LOWERCASE: 550 characters differ** that both sides know. The core asks "cased, with no
  lowercase mapping", which is not "is this lowercase"; after an abbreviation's full stop that decides whether
  the sentence goes on.
- **The five swaps changed no answer**: `tools/verify/segmenter` gives 202,176 cases, 7,272 of them by design
  (a clock time that ends a text, 2026-11-04), the pound sign's 270 known difference, and IDENTICAL otherwise
  - the same figures before and after the platform lookups replaced the tables.
- **`lowerCaseRoot`'s hand-written copy answered the same as the platform's function** on every code point and
  on 4,000 strings built from sigma, case-ignorables and U+0130, which is why deleting it was safe. The copy
  reimplemented Lowercase_Mapping, U+0130's special mapping and Final_Sigma over three tables - the same shape
  as the `emit_kotlin.py` bug of the same day, where a hand-kept table stood in for a documented function and
  silently dropped 186 code points.

**Traps**

- **The UNASSIGNED fallback stops being a fallback if the platform ever overtakes us.** It is sound only
  while our table is newer than any phone's. Regenerate the tables from an older UCD, or wait for a platform
  release that carries a newer one, and the same check becomes a silent truncation: the platform answers for a
  character it half-knows and the table is never asked. Whoever moves the UCD version moves the sentence on
  `Segmenter.isLetter` with it.
- **The no-space keyword test is wider than AutoTTS's six blocks, and nothing gated the reach.** The derived
  `UnicodeData.noSpaceScript` covers 97,049 code points the blocks never did and misses 1,334 inside them
  (Thai, Myanmar and Khmer digits and punctuation, CJK punctuation to U+3005, Hangul jamo, compat
  ideographs). It can only change an answer if a keyword STARTS in one of those 1,334, and none does today -
  `NoSpaceKeywordReachTest` is that fact as a gate, and it names the keyword the day one does.

### Every generated table, which kind it is, and who reads it (2026-12-27)

UnicodeData.kt is eighteen tables emitted by `tools/unicode/emit_kotlin.py` from `unicode_tables.h`. Five of them
have no reader in the app, and one of those has no reader anywhere at all. That is not automatically a defect:
four are dead for a reason recorded elsewhere, and `attach` never had a reader. But the difference matters,
because on 2026-12-27 a patch was written to "fix" one of them by wiring it up, and that patch had to be
reverted - it reversed an owner decision of 2026-12-26 and left a code comment citing this file for the opposite
of what this file says.

**The three kinds, which is the rule to apply before touching any of these:**

- **Restates a documented function.** The platform's own class decides and the table answers only where the
  platform says UNASSIGNED, so the app can be newer than the phone. Do NOT read the table in place of the
  function: that is the owner's decision of 2026-12-26, and it is the first bullet of the section above.
- **Encodes a decision.** A measured difference from the nearest platform property, or a set this project chose.
  The table IS the behaviour, it must be read, and the reason belongs beside its rows - `DecisionSets.kt` and
  `gen_decisions.py` are the pattern.
- **Dead after a decision, or never read.** Delete it in its own diff, or leave it with this note. Never wire it
  up to prove it works: a green harness on a table nothing asks for proves the table is right and nothing about
  the app, which is exactly how the javaSpace patch got written.

| table | read by | kind |
| --- | --- | --- |
| `emoji` | `Segmenter.isEmoji` | decision - 660 characters differ from the platform property |
| `bidiControl` | `MixChunker` | decision - the core's four ranges, not the UCD property |
| `letter` | `Segmenter.isLetter`, UNASSIGNED only | restates `Character.isLetter` |
| `mark` | `Segmenter.isMark`, UNASSIGNED only | restates `Character.getType` |
| `digit` | `Segmenter.digitValue`, UNASSIGNED only | restates `Character.digit` |
| `punctSpace` | `Segmenter.isPunctOrSpace`, UNASSIGNED only | restates `Character.getType` |
| `lowerDelta` | `SharedSentences` | restates the core's lowercase delta |
| `cased` | `SharedSentences` | restates the core's cased test |
| `latin` | `Segmenter.isLatinBufferCp` | decision - the buffer's script part |
| `currency` | `Segmenter.isCurrencySymbol` + `DecisionSets.currencyBlock` | decision |
| `noSpaceScript` | `SegmenterRules.keywordMatchesAnywhere` | decision - wider than AutoTTS's six blocks, reach gated |
| `fold` | `FancyFold.fold` | decision - AutoTTS's `clsCLD2.a`, 4,089 differ from NFKC |
| `spanSlot` | `Spans.scriptSlot` | decision - the core's slot table |
| `javaSpace` | **nothing** | dead: the port asks `Character.isWhitespace` by the 2026-12-26 decision |
| `noSpace` | **nothing** | dead: superseded by `noSpaceScript`, see the no-space entry above |
| `caseIgnorable` | **nothing** | dead: its only reader was `lowerCaseRoot`, replaced by `String.lowercase(Locale.ROOT)` |
| `familyScript` | **nothing** | dead: superseded by `FamiliesData`, which carries the same rows |
| `attach` | **nothing, in Kotlin or C++** | never had a reader: `kUniAttach` is defined in the header and read by no file |

**The C++ still reads four of the five.** `kUniJavaSpace`, `kUniNoSpace`, `kUniCaseIgnorable` and
`kUniFamilyScript` are all read by `tts_engine_core.cpp`, which is why they stay in the header; the Kotlin
emission is the side that carries dead data, and that is the side a deletion would touch.

### The character table is identification, and it is not yet a decision (2026-12-27)

CharactersData identifies every character of the seventeen scripts the app has voices for: 3,545 characters, one
class each, the owning script and the scripts that share it, gated by `tools/verify/chars`. **No decision in the
app asks it.** `Characters.kt` is read only by `Devanagari.kt`, and `Devanagari` is read by nothing - not `app/`,
not `sender/`, not the tests. Nine of the twenty-one classes have a predicate there; the other twelve are not
named outside the table.

So the owner's instruction - every character identified by name rather than by range - is met in the data and not
yet in the code: the decisions still identify characters by range and by platform category. That is a state, not
a bug, and this note exists so nobody reads "identified" as "wired". `gen_chars.py` used to assert "every class
here has a reader ... a class with no reader does not ship"; that was true when it was written and it is false
now, and the file says so.

**The one site a wiring would touch, and why it is a decision.** `PiperText.isDevanagari` asks
`Character.UnicodeBlock.DEVANAGARI` (PiperText.kt). The table's `Characters.owns(cp, "Devanagari")` answers a
different question, and the two disagree on **49 code points**:

- **6 inside the block that the table does not call Devanagari's own**: U+0951-U+0954, the Vedic stress signs
  (Script=Inherited), and U+0964, U+0965, the danda and double danda (Script=Common). The block test counts a
  danda as Devanagari; the table does not, because a shared character belongs to no script.
- **43 outside the block that the table does**: U+A8E0-U+A8FF (Devanagari Extended, 32 characters) and
  U+11B00-U+11B0A (Devanagari Extended-A, 11), the Vedic extensions Devanagari actually owns.

`isDevanagari` gates the currency and decimal rewrites in `PiperText.prepare`, so the disagreement is audible on a
text whose only Devanagari character is a danda or a Vedic stress sign - the block test rewrites "₹500 ।"
as Hindi and the table would not. On ordinary Hindi prose the two agree, because a letter settles it.

**The evidence a wiring would need**, the same standard as the four decided sets and the span walk: an exhaustive
comparison of the two predicates over all 1,112,064 code points, stating the 49; and the corpus that exercises
`PiperText.prepare` (`tools/verify/speechtext`) run before and after with every changed output named. If that
corpus shows no change the wiring is a table swap with a measurement behind it; if it shows one, it is the
owner's decision, like the buffer move.

**Is there another site?** No: `UnicodeBlock` appears once in `app/`, in that line. Everywhere else the segmenter
asks a platform *category* by the 2026-12-26 decision, which is the right answer for a category and the wrong one
for ownership - and ownership is the question this table answers.

## The native side: tts_engine_core.cpp, piper_bridge.c

### The lifetime invariant: native state, and who re-establishes it

**The invariant, in one sentence.** The native libraries keep process-wide state, and every piece of it is
re-established by a call the Kotlin side makes on service start - so a Kotlin flag that says "the native side
is ready" must be true exactly when the native state it describes is set, and both must die together.

**What the state is, and who sets it**

| Native state | Set by | Re-established |
|---|---|---|
| `g_reading`, `g_readingMutex` (tts_engine_core.cpp) | `setReadingSettings` | every service start, and before every utterance's settings change |
| `g_iso2to3`, `g_iso2to3Mutex` | `setIsoMap` | every service start, and retried once per utterance |
| `g_hintState` | `setLanguageHints` / `setDetectSets` | every service start |
| `g_data_dir`, `g_lock` (piper_bridge.c:54-55) | `espeakInit` | the first Piper utterance of the process, through `PiperEngine.ensureEspeak` |
| `g_compile_status`, `g_compile_detail` | `espeakCompile` | each compile; read by `espeakCompileStatus` / `espeakCompileMessage` |

**Why `espeakInit` on every service start is load-bearing, not defensive.** `PiperEngine.espeakReady` is a
process-lifetime flag: while the process lives, `ensureEspeak` returns early and does NOT call `espeakInit`
again, because the native side still holds `g_data_dir` and eSpeak's own tables. That is correct only because
the flag and the native state are both process-lifetime. The moment one of them is reset without the other -
a new process with a stale flag cannot happen, but a native reload or a `fork` would do it - the app would
phonemise against eSpeak state that is not there. So the rule is: if anything ever resets `espeakReady`, it
must call `espeakInit` first, and if anything ever re-initialises eSpeak, `espeakReady` must be cleared with
it. `espeakInit` is idempotent for the same directory (`strcmp` against `g_data_dir`, piper_bridge.c:172), so
calling it again is safe and cheap; NOT calling it when the state is gone is the failure.

**What happens if the service dies mid-utterance.** The process survives a service destroy in the ordinary
case, so the native state survives with it and the next service instance finds eSpeak initialised. If the
PROCESS dies, everything goes together - the library is unloaded with the process, `espeakReady` goes with it,
and the next start initialises from scratch. There is no path where one outlives the other today, and that is
the property to keep.

**The bug this invariant exists for, because it already happened once.** `initIsoMaps` used to keep a Kotlin
map as its own "done" marker and push it to the core in a `try` whose failure was swallowed
(the SERVICE SLICE BW entry records it in full). One transient `OutOfMemoryError` or
`UnsatisfiedLinkError` left the flag set and the native ISO map EMPTY FOR THE LIFE OF THE PROCESS: every
`toIso3` answered the code unchanged, no detected language resolved to an engine's language, and the app read
everything in the fallback voice until it was force-stopped. The flag now means "the push succeeded", and the
push is retried once per utterance, so a transient failure is repaired by the next thing the user reads.
That is the shape to avoid everywhere on this boundary: a Kotlin-side flag that records an INTENTION rather
than a completed native call.

**Traps**

- **The build flags are load-bearing and were once inert.** AGP builds the release library as CMake's
  RelWithDebInfo, and CMake appends `CMAKE_CXX_FLAGS_RELWITHDEBINFO` (`-O2 -g`) AFTER `CMAKE_CXX_FLAGS`, so
  `-Oz -g0` lost to it for months until 2026-09-24. The per-config flags are now only `-DNDEBUG`. Any future
  flag added there has to be checked in `compile_commands.json`, not assumed from the file.
- **`-Oz` and full LTO were PROVEN, not argued.** They change codegen, so the behaviour harnesses were re-run
  under the exact release flags - segmenter over 163,296 cases, normaliser over 1,114,112 code points, script
  family over 15 sets of 1,114,112 - and came back IDENTICAL, with `nm -D` finding 7 of 7 JNI entry points on
  the most aggressive build. That is the standard for any future optimisation of this library: a flag that
  changes codegen is measured against the harnesses, not justified by its name.
- **The per-call allocation in `piper_bridge.c` is known and left alone on purpose.** `espeakPhonemes` mallocs
  and reallocs its output buffer per call and `bytes_to_cstr` mallocs the input. At one call
  per chunk that is not a latency problem, and reusing the buffers is a change to a native path that nothing
  has measured on a phone - so it waits for a device measurement (ttslatency) rather than for a tidy-up.

---

## The app's messages: InAppMessage.kt

**The change (owner, 2026-12-26).** Every Toast in the app - 31 call sites in 9 files - now goes through
`InAppMessage.show(...)`, and the surface behind it is material3's `Snackbar`, drawn once by `EasyVoiceTheme` so
every screen has it without a line of its own. No message text changed: the same `R.string` is passed at every
site, and only the mechanism did.

**Decisions**

- **The reason is a duration, not a look.** A Toast cannot be given more time than `LENGTH_SHORT` or
  `LENGTH_LONG`, so `AccessibilityManager.getRecommendedTimeoutMillis` (API 29) - the API for exactly this, and
  never read anywhere in the app before today - could not reach a message at all. The people who lost messages
  were those using "Time to take action" and low-vision users reading the text on screen.
- **Nothing about the timing, the announcement or the surface is written here.** Read in the artifacts this build
  resolves, not recalled: material3 1.5.0's `SnackbarHost` computes a snackbar's time as
  `SnackbarDuration.toMillis(hasAction, accessibilityManager)` -> `accessibilityManager.calculateRecommendedTimeoutMillis(...)`
  (`SnackbarHost.kt`, the call at the end of `toMillis`), and compose-ui 1.13.1's `AndroidAccessibilityManager`
  answers it with `AccessibilityManager.getRecommendedTimeoutMillis` on API 29+ and the original timeout below 29
  (`AndroidAccessibilityManager.android.kt`). So the version gate is the library's, and the app has no
  `Build.VERSION` check and asks the phone nothing. The same host sets `liveRegion = LiveRegionMode.Polite` and
  `paneTitle` on the visible snackbar (`SnackbarHost.kt`, `FadeInFadeOutWithScale`), which are the two documented
  replacements for an announcement (INVARIANTS #5) - so TalkBack reads the message as it arrives, as it read the
  Toast.
- **`long = true` keeps the caller's intent.** Toast's two lengths become Material's own values: Short is 4 s and
  Long 10 s, and either is then extended to what the person's accessibility setting asks for. The 8 sites that
  chose `LENGTH_LONG` keep a longer message than the 23 that chose `LENGTH_SHORT`.
- **Newest replaces the last, which is what a Toast did.** `SnackbarHostState.showSnackbar` QUEUES behind the
  snackbar on screen, so the host is keyed on the message: a new message cancels the effect showing the old one,
  and `showSnackbar`'s own contract ("If the caller is cancelled, the snackbar will be removed from display and/or
  the queue") takes it off. This matters at one place above all: `ValueSlider` emits a message on every step of a
  drag, and a queue there would run minutes behind the finger.
- **No action, and no dismiss action, on purpose.** Material's dismiss affordance is an `IconButton` whose name
  lives on the child `Icon` - a merged control with a semantics child, which is the "button, button" shape
  INVARIANTS #7 forbids and `AccessibilityChecksTest.assertEveryControlIsOneNode` fails on. With neither, the
  surface adds no pressable node at all, so the sweep sees the same controls it saw before.
- **A message posted with no screen composed waits for the next one.** The state holds it and the next screen that
  composes shows it; the alternative, dropping it, would lose exactly the message the app has no other channel
  for. The one site that can fire off the main thread (`LangStore.warnWriteRefused`) already posts to the main
  looper, and the screens it can happen on are the ones in front.
- **The tab strip is covered while a message shows, and that is the one behaviour change worth knowing.** The host
  sits at the bottom of the theme's box, which is where the Toast drew, so on the main screen a message lies over
  the tab row for its duration. A Toast's window is not touchable and taps went through to the row; a snackbar's
  `Surface` is in the app's own window and absorbs them. TalkBack is unaffected - a double-tap activates the
  focused control wherever it is - but a sighted tap on the strip during those seconds does nothing. The
  alternative is each screen's `Scaffold(snackbarHost = ...)` slot, which places it above the bottom bar, but that
  is one host per screen plus a flag to stop the theme drawing a second, and a screen that forgot it would silently
  lose its messages. One host that always exists was chosen over that; if the owner finds the overlap a problem,
  this is the entry to reopen.

**Traps**

- **Do not give the snackbar an action or a dismiss action** - see above; it breaks INVARIANTS #7 and the sweep.
- **Do not add `liveRegion`, `paneTitle` or a timer by hand.** material3 sets both semantics and reads the
  recommended timeout; a second live region would say every message twice, which is the complaint that produced
  INVARIANTS #6 and the 2026-09-03 "button button" report.
- **Do not "fix" the replace rule into a queue.** `SnackbarHostState` queues by design and that is the wrong
  behaviour for a slider.
- **`InAppMessage.show` is the only way a message is shown.** `invariants.sh` #26 no longer carves Toast out, so a
  Toast coming back fails the check (its negative case is in `selftest.sh`).

**Not proven here.** This patch was written on a machine with no Android SDK, so nothing in it has been compiled:
`tools/check/ktcheck.py`, `ktresolve.py`, `ktimports.py` and `invariants.sh` were run and report the same findings
as the untouched landing tip (none from this change), and the first real compile is CI's.

## The voice install: PiperVoices.kt, PiperSplit.kt, PiperEngine.kt

**The download's progress is the platform's own template on Android 16 and above (`VoiceDownloadNotice.kt`, 2026-12-28).** The second of the audit's three open decisions was "Notification.ProgressStyle (API 36) instead of the hand-built progress notification", and this is the one that is a real platform route. `NotificationCompat.ProgressStyle` is in androidx.core 1.20.0, which is already in the APK: no new dependency, and the only dex it adds is that one class, in a library the app already ships. It also needs no `SDK_INT` branch of ours, because below 36 the compat style's `apply()` is the exact call it replaces - `builder.setProgress(100, min(progress, 100), indeterminate)`, read in that library's `NotificationCompat.java`, with 100 the default max when no segments are set - so Android 7 to 15 render as they did, and 16 and above get the platform's progress template, its tint and its tracker. What changes on 16 and above is what the shade shows; the words, the tap, the tag, the channel and the ongoing flag are the same lines.

**A voice's files move into place with okio's `atomicMove` (2026-12-27).** Every promotion of a `.part` file used
`File.renameTo`, which answers a boolean and is not atomic anywhere: a marker half-written is a voice
`readInstalled` cannot see, and `deleteUnfinished` then deletes it, so a language set up on that voice goes silent.
`okio.FileSystem.SYSTEM.atomicMove` is `java.nio.file.Files.move(ATOMIC_MOVE)` where the platform has it (API 26
and above) and `renameTo` below, and it answers by throwing. Each call site keeps its own message and its own
`.part` delete, so a failure behaves exactly as before. `okio` is already a declared dependency (3.18.2), so the
APK does not grow. The logger's rotation keeps `renameTo` on purpose: it rotates a file that is being appended to,
where the atomic move buys nothing and a throw on a busy file would lose a log line.

**The move is written out at each site rather than in one helper.** Three of the harnesses lift single functions
out of these files and compile them on their own (`tools/verify/piperfiles`, `espeakunpack`, `voicepromote`), and
a top-level helper is one more name every such lift would have to carry; `espeakunpack`'s own guard said so on the
first attempt, reading the helper's extension receiver as a function named `File`. Two lines at each site cost
less than a lift list that has to be kept in step from four places.

## Keeps: where hand-writing is the answer, and why

The platform audit of 2026-12-26 listed fifteen places where a library, a generator or a framework call was
rejected on purpose, and the accessibility re-run of the same day added a sixteenth of the other kind, a platform
component rejected because the hand-written line is better. A keep nobody recorded is a decision that gets reopened in six months by whoever reads the
hand-written code as debt, so each one is here, under the area it belongs to, with the evidence that settles it.

### The speech service

**The engine pool is hand-written (`EasyVoiceTtsService.kt`, the pool and its keep-alive).** The platform gives an
app no way to pool `TextToSpeech` clients, and the pool is what keeps a reader speaking when one engine dies,
refuses, or is replaced mid-sentence: refusal, retry, recovery and the keep-alive are all in there, each with the
bug that taught it. It is long because that behaviour is long, not because it is unfinished.

**The player is hand-written on AudioTrack (`InAppPlayer.kt`).** It plays PCM the app already has and reports its
own head position, underrun count, starved windows and write times - the numbers the latency work is read from. A
media library would play the same bytes and measure none of it, and the measurements are why the player exists.

**Audio focus is hand-written (`AudioFocus.kt`, 327 lines).** The API 26 `AudioFocusRequest` and the pre-26 path
are both here. `androidx.media`'s `AudioFocusRequestCompat` wraps only the REQUEST; the duck/pause/resume policy
stays ours either way, and what this file has to get right is written down against AOSP's `AudioDeviceBroker` and
`AudioService` - on 24/25 the legacy request is CLASSIFIED as media while the sound itself keeps the accessibility
attributes, and that distinction is what decides its route and its volume. A dependency would not remove the part
that carries the risk.

**There is no scheduler and no job queue, deliberately.** Every piece of background work has a platform owner
already: downloads are `DownloadManager`'s, the post-update restart is `ACTION_MY_PACKAGE_REPLACED`
(`AppUpdatedReceiver`, `EasyVoiceTtsService.afterAppUpdated`), and the rest is the TTS service the system binds.
WorkManager would bring Room and SQLite along for work that needs neither.

### The segmenter and the text

**Segmentation is hand-written (`Segmenter.kt`, `MixChunker.kt`, `PiperText.kt`, `SharedSentences.kt`).**
`BreakIterator`'s boundaries are not the core's, and 202,176 cases are byte-identical today; the swap would change
what is spoken, which is the one thing this app may not change.

**`Wtf8.kt`, `JavaUtf8.kt`, `FancyFold.kt`, `Characters.kt`, `UnicodeData.kt` stay ours for BYTE COMPATIBILITY,
not because a class is missing.** ART's modified UTF-8 writes lone surrogates and `C0 80`, which no `Charset` can
write; and the core wrote `'?'` where the port must write `'?'` (oldnewreplay F1: 1,152 differing answers before
that fix). The standard class is not the same answer here.

### The app

**`EngineFinder.engineCalls` is unlimited on purpose (`EngineFinder.kt`).**
`Dispatchers.IO.limitedParallelism(Int.MAX_VALUE)` is not counted against IO's 64 threads, which DataStore also
needs: a wedged engine holds its own thread, not one the settings read is waiting for. The library's own rule
("Elasticity for limited parallelism") is what makes that true, read in kotlinx-coroutines 1.11.0's `Dispatcher.kt`.

**No `androidx.navigation`, and it stays that way.** Eleven activities and nine screens, with no nav graph. The
defect Navigation exists to prevent is row identity, and that is a key on the list - landed 2026-12-26 as
`rowKeysOf` (see the row-key entry above). Navigation would rewrite every screen's entry and exit in an app whose
back behaviour is deliberate.

**Nothing in the UI is hand-rolled (`EvActivity.kt`, `ComposeTheme.kt`).** The two things that look like gaps are
decisions with their reasons on the line: dynamic colour is deliberately NOT used (`ComposeTheme.kt` - it would
derive the palette from the wallpaper, which is the opposite of a stated pitch-black theme), and
`currentWindowAdaptiveInfoV2` is called because the non-V2 call is deprecated (`ComposeTheme.kt`).

**The dropdown's chosen row stays hand-written, and material3 1.5.0's `SelectableDropdownMenuItem` was rejected on
measured grounds (`VoiceScreen.kt`).** The component carries exactly the two things that row declares by hand,
a role and a selected state, and it was tried because the rule is to use the platform wherever it is genuinely
better. It is not better here: its `selected` parameter is a plain Boolean, so an UNSELECTED item still publishes
`selected = false`, and TalkBack then speaks a negative state on all 136 languages the chosen one is not - the
2026-09-29 complaint returning. The four hops, read in the artifacts the app compiles against, not from memory:
material3 1.5.0 `Menu.kt` hands `selected` to `Surface(selected = ...)`; `Surface.kt` applies
`Modifier.selectable(selected = ...)`; foundation 1.13.1 `selection/Selectable.kt` sets
`selected = this@SelectableNode.selected` with no test on the value; compose ui 1.13.1
`AndroidComposeViewAccessibilityDelegateCompat.android.kt` writes a non-Tab `Selected` into `info.isChecked`,
and `getInfoIsCheckable` makes any node carrying it checkable. What the row does instead is the only
shape that says nothing about the other rows: `selected = true` on the chosen item alone, and no `Selected` property
at all on the others. The swap becomes right the day the library can express "no state" rather than a plain Boolean.
**The rule this work is about is "use the platform where it is genuinely better", and this is a case where the
platform's component is worse than what we wrote. Recording that is not a fallback or a compromise, it is the rule
working.**

**The voice marker is the catalogue entry's own JSON, and org.json stays with it (`PiperVoices.kt`,
`PiperEngine.kt`).** `voice.json` is written as `voice.entry.toString()` - the catalogue entry verbatim - and
read back by the same parser. A typed kotlinx-serialization model drops every field it does not name, so the file
the app writes at install time changes bytes; a downgrade then reads a marker with no `base` and no `preview` and
falls back to `LEGACY_SOURCE`, so that voice reinstalls from the wrong place. That is a user losing a voice so that
a file reads more tidily, and it is why the "free swap" (the runtime is already in the APK for ScanMemory) is not
free once the marker is in the picture. THIS IS A PERSISTED FORMAT, NOT A LIBRARY CHOICE: a change that wants typed
config later starts with a version key and reads both shapes, and that is a different decision from this one.

### The store and the build

**DataStore over Room or a native store (`LangStore.kt`, `ScanMemory.kt`).** MEASURED, not assumed: MMKV 2.4.3
ships no armeabi-v7a, which this app does; MMKV 1.3.17 costs about +160 KB on arm64 and +125 KB on v7a over
DataStore's whole 106,036-byte share of the release dex, and carrying both stores for the migration costs more
again. Nothing gets faster either - settings are read once per process into statics and the speaking path never
reads the store. The `language_N` keys stay because they are AutoTTS's own format, which is a compatibility
requirement rather than a preference. The owner's decision (2026-12-16: *"DataStore hi rehne do"*) rests on that
measurement.

**TWO DEFAULTS FOR A MISSING `_disabled` FLAG DISAGREE, AND THEY MEET ON EVERY FRESH INSTALL (`LangStore.kt`,
`LangStore.kt`).** For a language with NO stored `<iso3>_disabled` key, `rebuildFromScan` defaults it to CLEARED
(`entry.disabled = storedDisabled ?: true`, the owner's 2026-11-04 request: the Languages screen used to open with
all ~137 boxes ticked) and `loadLanguages` defaults it to ENABLED (`?: false`). They answer oppositely.

AND THEY DO MEET, on real data, on every fresh install - an earlier version of this note said they could not, and
that was wrong: the scan saves `language_0..` for every scanned language with NO `_disabled` key at all
(the same shape as `checkedStatesFor`), so the next process that calls `loadLanguages` reads every one of
them back as TICKED. The window:
  - `loadAllSettings` or `LangStore.ensureLoaded` loads the stored
    list: EVERYTHING TICKED, which is the state the owner asked to be rid of;
  - the first `rebuildFromScan` in that process clears all of them except what the reading mode requires, and writes
    the flags, so the state is never stored.
Between those two calls the list is everything-ticked. A screen does not draw it - `LanguagesActivity` calls
`ensureList` in `onCreate` before it renders (`LanguagesActivity.kt`), and the same is true of the other two
screens - but anything that READS the list in that gap sees it, and the service can answer a client there.

The seeding work of 2026-12-26 lives in the same flags and in the same direction: the seed writes
`<iso3>_disabled = false` for the languages it leaves on, which is what holds a fresh install's language through the
next rebuild instead of letting it be cleared. Recorded rather than changed: one side is the owner's own decision,
and aligning them without a failing case would be a guess dressed as a fix.

**ICU over java.time, and NO core-library desugaring (`app/build.gradle.kts:289`, `EasyVoiceLogger.kt`).**
Desugaring was on from 2026-10-07 for one thing - `java.time` in the logger - and cost a 175 KB dex (72 KB of the
APK) for one timestamp line. `android.icu.text` is ICU4J inside the framework from API 24 = minSdk, with the same
pattern letters and the same text; `tools/verify/logger` compares the two logger versions file against file. The
build decision is the keep: desugaring comes back the moment something newer than API 24 is used casually, and
that is what this entry is here to stop.

**`java.text.ListFormat` is not on Android, so the ICU formatter stays and it is not a hand-written thing being kept (`PerAppScreens.kt`, 2026-12-28).** The whole-app platform audit of 2026-12-26 left this as one of three decisions for the owner: "java.text.ListFormat (API 35) instead of the ListFormatter branch". Read on 2026-12-28: the class does not exist in Android's `java.text` at all. The platform's own package page lists the package's twenty classes and ListFormat is not among them, and the API-35 diff for the package adds no class, only changes to AttributedCharacterIterator, CharacterIterator and Normalizer.Form. It is a JDK 22 class that Android's libcore has not adopted, so there is no newer platform class to move to: `android.icu.text.ListFormatter` (API 26) is the only list formatter the platform has, and it is what the app already calls. Below API 26 the names are joined with commas because that is the oldest Android this app installs on; the ICU class cannot be called there and the newer one does not exist anywhere. Nothing hand-written, nothing to swap.

**The desugaring question closes the same way, and the decision in it is the owner's, not the audit's (2026-12-28).** Re-read against his rule of 25 December - use the platform wherever it can be used, hand-write only if nothing turns up - java.time is a NEWER platform class, not a replacement for a hand-written one: every date and time call in the tree already goes through the platform (`android.icu.text.SimpleDateFormat` in the logger, `GregorianCalendar` and `DateFormatSymbols` in PiperText's date rewriting, `System.currentTimeMillis` for the two durations). So the rule has nothing to act on here. What core-library desugaring would buy is a different spelling of the same platform call, and what it costs is the 175,536 dex bytes - 72 KB of the APK - measured in the entry above and taken back out by the owner himself on 2026-11-06 ("APK ki size aur kam"). Re-opening it needs his word, not a newer class.

**The swaps that already happened must not be undone.** `Collator`, `CollationElementIterator`,
`LocaleDisplayNames`, `LruCache`, okio's hex over `DigestInputStream`, `Formatter.formatFileSize` and
`TextAutoSize` were each hand-written once and are now the platform's or the library's (`LangStore.kt`,
`NameSearch.kt`, `LangStore.kt`, `IsoCodes.kt`, `PiperVoices.kt`, `DownloadVoicesActivity.kt`,
`MainActivity.kt`). The accents case is why the direction is one-way: `lowercase().contains()` missed
"francais" for "Français", and `Collator` does not.

### Open: the fresh-install language is enabled by the rebuild and off 36 s later (2026-12-26)

A phone that installs Easy Voice, picks it as the system TTS engine and never opens the app refused every client
utterance: "Language is not supported: eng". The rule that fixes it now lives in `rebuildFromScan` - a phone that
has never been given a starting point gets the device's own languages enabled as the list is built, in the same
line that enables what the reading mode requires, with the flags and the `languages_seeded` mark written in one
edit. The seed function that used to try to do this afterwards is deleted and must not come back: six runs showed it
deciding correctly on a list that was not the list clients were answered from.

THE TWO LINES THAT DEFINE WHERE THIS STANDS (run 51923797600, API 36, one pid):

    rebuild: voices 81, mode 3, required [eng], never configured true, device [eng], enabled 1 of 70, flags 70,
             list 167736012 version 0
    language eng is not available: list 70, entries for it 1, of them enabled 0, mode 3, list 167736012 version 2

SETTLED, AND NOT TO BE RE-LITIGATED:
- the rule RUNS and is correct: it enabled eng on the list it built, and wrote all 70 flags;
- the mark is irrelevant to this failure - it fired on the first pass, so nothing was skipped by it;
- the list object is the SAME at both ends, so nothing replaces the list behind the caller's back;
- no `rebuild` line and no `loadLanguages` line sits between them, so neither of those two writers ran again;
- `available` stays the checkbox list (owner, 2026-12-26: the list is the app's interface, the voice matter is
  separate) - do NOT answer a client from the scan rows;
- in mode 3 the list is built only from the built-in engine's voices (`rebuildFromScan`, `modeInt == 3 && !pkg
  .equals(builtInEngine)`), so it is not answering for another engine's capability there;
- neither harness covers the rule (it needs a real LocaleList and a real DataStore): t0 on API 36 is its only proof.

THE THREE VALUES, FROM RUN 51929794560 ON 3cc719c8 (2026-12-26, t0 still red, parked at the owner's word):
  09:51:13.058  rebuild: voices 81, mode 3, required [eng], never configured true, device [eng], enabled 1 of 70, flags 70, list 146626070 version 0
  09:51:13.498  flags read back: eng_disabled wrote false, the store says false
  09:51:49.233  language eng is not available: ... entry [eng|disabled=true|engine=], the store says eng_disabled=false
So: THE WRITE LANDS AND THE STORE AGREES WITH IT - and the entry the client is refused on is disabled anyway. That is
case 2 of the three: the list is not the list. And the version numbers say nothing replaced or re-attached the list
after the rebuild (0 -> 2 is the load and the rebuild, and the refusal is still 2), so the entry was disabled inside
the pass that logged "enabled 1 of 70".

THE CONTRADICTION IS NOW NARROW AND NAMED, and it is where the next session starts: either the entry the client is
asked about is not the entry that made the count 1, or `disabled` moved on an attached entry without the setter
(LangEntry.disabled bumps listVersion when attached - sameDerivedContent compares it, so a change would show). The one
probe that separates those: dump every entry whose `disabled` disagrees with its stored flag, at the point of use.
START TOMORROW HERE.

OPEN, ONE LINE WIDE: the version moved 0 -> 2 between the two lines - one `replaceAll` attached the built list, and
one more write went through an ATTACHED entry's setter. Either an entry was replaced inside the same list by another
`replaceAll`, or an entry's `disabled` was written by a path that is not one of the two screens, `setLanguageOn`, or
the rebuild. The refusal line now dumps the entry (`entry [eng|disabled=...|engine=...]`), which separates those
two: a changed engine package means the entry was replaced; an unchanged package with `disabled=true` means the
setter is the culprit.

RULED OUT 2026-12-26 (was written as resolved, and the run disproved it): THE SNAPSHOT WAS NOT THE CAUSE. `EasyVoiceTtsService.onCreate` reads the settings once and passed that snapshot to
`loadAllSettings`, whose language load (`EasyVoiceTtsService.loadAllSettings`) then rebuilt entries from it. The rebuild's
`_disabled` flags are written through DataStore AFTER that snapshot, so on a phone carrying an earlier run's data the
snapshot said `eng_disabled = true` and the loader believed it - while the rebuild, one function earlier, had
correctly enabled eng. The rebuild was never wrong; the reader was reading a photograph. Both reload paths now take a
fresh `LangStore.prefs(...)`, and a line at that load prints the flag from the fresh read and from the snapshot.

THE FIX DID NOT TURN t0 GREEN. Run 51928588497 on be6c5abc, verbatim:
  09:39:05.475  languages from a fresh read, not the onCreate snapshot: no required language, the snapshot said -
  09:39:09.634  rebuild: ... never configured true, device [eng], enabled 1 of 70, flags 70, list 206344074 version 0
  09:39:42.571  language eng is not available: ... list 206344074 version 2, entry [eng|disabled=true|engine=]
The load ran BEFORE the rebuild and the version never moved past the rebuild's own attach, so no third write happened
and the entry is disabled inside the list the rebuild built. The fresh read is still the right change (both reload
paths now agree), but it is not the fix, and this note is not to be read as one.

ALSO RULED OUT: no OFF path has a caller that can run without a screen. `entry.disabled = true` exists only in
LanguagesActivity (338, 428) and MainActivity (210, 225); the only non-screen caller of `setLanguageOn` is
`checkedStatesFor`, and that sets enabled, not cleared.

FOUR FACTS THIS ESTABLISHED, SO THEY ARE NOT RE-DERIVED:
- the rebuild collects its flags AFTER the rule that enables (in `rebuildFromScan`: the default, then the rule, then the
  flags), so one pass produces one state;
- `loadLanguages` builds FRESH entries (`parseLanguages` in LangStore.kt) and `replaceAll` refills the SAME
  ArrayList in `replaceAll` - which is why the list identity holds while the version moves and the entries do
  not;
- `LangStore.loadLanguages` (`disabled = <iso>_disabled ?: false`) can only yield `disabled = true` from an explicit TRUE
  on disk - a missing flag reads as ENABLED, not cleared;
- `sameDerivedContent` (LangStore.kt) DOES compare `disabled`, along with iso3, enginePkg and enginePkgs -
  so the version counter cannot miss a flag change, and the version numbers in the logs can be trusted to mean what
  they say;
- the "never configured" mark is read at the rebuild from the store (`val settings = prefs(ctx)` inside
  `rebuildFromScan`), never from the onCreate snapshot.

IF IT IS THE SETTER: the honest answer is that something outside the screens writes that flag and has not been
found. The alternative worth preferring to another round of logging is to remove the per-entry `disabled` flag as a
decider altogether and let the rebuild be the only thing that decides what is on - the owner's own rule ("if
something is not necessary, remove it") applied one level down.

### Comments trimmed out of the source, 2026-12-26 (the reasoning, kept)

The rule is in this file's header: narration, restating and history out of the code; reasoning, decisions and
measurements here; a warning tied to a line stays on that line, short. Ten blocks were moved out of
`LangStore.kt` and `EasyVoiceTtsService.kt` in the first pass, 137 comment lines out and one pointer line left where
a reader needs it. What they said, so nothing is lost:

- THE FRESH-INSTALL DEFAULT (LangStore, above the `storedDisabled ?: true` line): the device's languages start on,
  everything else off. The owner settled it in his own words on 2026-12-26 - "on install not all boxes should be
  ticked, the person ticks what they want, and the default-language ones being on is fine" - which also reads the
  2026-11-04 request correctly: not "tick nothing" but "do not open with everything ticked".
- THE FLAG HISTORY (LangStore, above the flags write): the flags a rebuild decides used to be kept only in memory and
  what was written was `persistDisabled()`, the flags of the list in memory BEFORE the rebuild. On a fresh install the
  scan saved `language_0..` with no `_disabled` key, the next process read them all back as ticked, and the next
  rebuild wrote that "ticked" for every one of them - every language on the phone until the user cleared them. Now
  the flags this rebuild decided are the ones written, for each language whose stored flag was missing or changed.
- THE ERROR-BEFORE-DONE TRAP (service, `finishCallback`): AOSP's `FileSynthesisCallback` throws
  `IllegalArgumentException("Bad audio format 0")` out of `dispatchOnSuccess` when the callback never started, our
  catch swallowed it, and a client pre-rendering with `synthesizeToFile` hung forever. Every failure path now ends
  through `finishCallback`, which calls `error()` when the callback never started and `done()` when it did. The
  empty-text branch keeps a bare `done()` as the one documented exception.
- NOTHING KNOWN IS NOT "NOT SUPPORTED" (service, `loadLanguage`): an empty language list means the scan has not been
  applied in this process, which is every new user. Answering "unsupported" from that is a guess and it silenced
  them (run 51909270746: refusal at 06:35:59, "Scan finished: 70 languages" at 06:36:03). It is answered once, here,
  because five callers ask the same question.
- THE SNAPSHOT (service, `loadAllSettings`): the language list must not be loaded from the onCreate settings read,
  because the rebuild writes its `_disabled` flags after that read.
- THE SEED IS GONE (service, `reloadLanguagesIfMissing`): a phone that has never been set up is served by the rebuild
  itself; the separate seed that used to rescue it afterwards was deleted rather than repaired.
- PERFETTO (service, `traced`): the synthesis path carries `android.os.Trace` sections now.
- FINISHED WITHOUT BEING STARTED (service, the `stopsSeen` guard): the 2026-10-14 report and the AOSP internals that
  make a second `done()` after a stop look like a success are in the trap entry above; the line carries the warning.

SECOND SLICE (same day): three blocks at the top of `LangStore.kt`, 33 lines out, 6 in.
- THE SETTINGS ARE DATASTORE, AND ONLY DATASTORE (owner, 2026-10-07: "jo library behtarin hai vahi use karte hain,
  shared preferences nahin use karna"; 2026-10-08: "shared preferences, retry ... kuchh bhi purana nahin rakhna"). The
  library's own delegate makes the one store for the process in files/datastore/easy_voice_settings.preferences_pb,
  and a damaged file is replaced with an empty one by ReplaceFileCorruptionHandler instead of crashing. THERE IS NO
  MIGRATION FROM THE OLD XML: every build since 2026-10-07 moved it on first start and deleted it, so a phone that
  jumps straight from an older build starts with default settings.
- THE SCAN RESULT HAS ITS OWN FILE: it used to be one ~49 KB string inside the settings file, so every settings write
  rewrote it - measured, 49,040 of the file's 49,075 bytes were the scan, and one setting change rewrote all of them
  (tools/verify/scanblob). Its own DataStore, same corruption handler, and LangStore.migrateScan is the one move.
- THE PRELOAD'S ENTRY POINT IS androidx.startup's provider (2026-10-08): it creates SettingsPreload as the process
  starts, before the TTS service's onCreate and before any screen, and only starts the background read. AND THE LOG
  FILE IS SET THERE TOO (2026-12-11, found by running the Advanced tab with no TTS service: Share logs answered "No
  log file to share" with logging on): only the service's onCreate set it, so in a process a SCREEN started every
  line the screens and the scan logged was dropped.

WHAT IS LEFT FOR THE NEXT PASS, SAID PLAINLY: this was the first slice - the blocks added or rewritten on
2026-12-26 in the two files that carry the language and synthesis paths. The older narration in those two files and
in the rest of the app (the screens, EngineFinder, PiperEngine, the native bridge) has not been trimmed, and it is
where most of the remaining comment volume is.

THIRD SLICE (same day): six blocks in `LangStore.kt`, 162 comment lines out, 26 in, no code line touched (the diff's
every removed line is a comment). Line numbers below are the ones before the slice.
- THE LOCK ON THE LANGUAGE LIST (`replaceAll`): `languages` is a shared static in a one-process app, so the settings
  screens on the main thread, the synthesis thread inside `reloadLanguagesIfMissing` and Android's BINDER threads
  inside `onGetVoices` / `onIsValidVoiceName` / `onIsLanguageAvailable` all reach it. The engine-facing three walk it
  by index under `synchronized(languages)` so a rebuild cannot tear the walk, but `clear()` + `addAll()` was written
  bare at all five write sites, so the writer never took the lock the readers wait on: a clear landing between a
  reader's size read and its get() is not a lost element, it is IndexOutOfBoundsException thrown inside a binder
  call. AutoTTS does NOT have this hole at the site that matters - its P() is
  `synchronized (c3.n.c) { if (!w || c.isEmpty()) { log(...); e0(); } }`, holding the list monitor ACROSS the
  loader, so e0's own clear and refill are inside it. Ours moved the reload out of that monitor on purpose -
  holding it across `loadLanguages` would take `this` while holding `languages`, and `onLoadLanguage` takes them
  the other way round - so this is our refactor's hole, not AutoTTS's, the same split as
  releaseWaitWithoutSpeaking and the double scan. The list is built outside the monitor and only the swap is
  inside it, so nothing else is ever taken while holding it.
- THE LIST IS BUILT FROM ITS INPUTS (`ListInputs`): every return to the main screen, every visit to the System
  voice configuration tab, every Voice setup, Languages and Mode settings screen rebuilt the whole list from the
  scan and the stored settings - after a save the screen waited for - and threw the language index away, although
  the list in memory already was that list (owner, 2026-11-20: "Ram mein ... vah Charon chijon kar do"). It is ONE
  list now, every language of the scan for the mode, kept in memory; the screens that show only the selected
  languages filter it (voiceView), where the list used to be rebuilt as a second, shorter list. It is rebuilt only
  when one of its inputs changed: the scan applied (a new list object, compared by identity), the reading mode, the
  languages the mode needs (requiredLangs), Google mode's built-in engine, and the phone's language - the names
  (languageNames, by the DISPLAY locale) and their order (the Collator, by the default locale) come from it. Any
  other way the list is replaced (the service's loadLanguages) forgets this, so the next screen builds it again. A
  rebuild reads every language's settings from the stored copy, so the list in memory is saved first, WAITING: the
  write queue is one at a time and in order, so that also lands every save still queued (taps, a screen's leave)
  before the read. That wait is on this rare path only.
- NAMES AS A LIST SHOWS THEM (`languageName`): `Locale.getDisplayLanguage()` is ICU's display name with no context
  (owner, 2026-11-20: "aur bhi aise classes ... sab kuchh kar do") - read in libcore: getDisplayLanguage ->
  com.android.icu.util.LocaleNative -> ICU getDisplayLanguage on the two BCP 47 tags, after answering the code
  itself for "" and for a code BCP 47 cannot hold. Where the phone's language writes language names in lower case
  inside a sentence, that is the name it gave - French "anglais", Spanish "inglés", Russian "английский" - at the
  head of every row. ICU's LocaleDisplayNames, told the name is an item of a list or a menu
  (DisplayContext.CAPITALIZATION_FOR_UI_LIST_OR_MENU), applies the language's own CLDR rule for that place:
  "Anglais", "Inglés", "Английский". Measured with ICU4J 79.1 over 305 codes in 906 phone languages
  (tools/verify/langnames): 239,084 names identical, 37,246 differ in their capitals only (cs da es fi fr hr it kgp
  pt ru sk sv uk yrl), none otherwise; country names identical everywhere (231,030). One LocaleDisplayNames per
  phone language, kept with the names table. The same answers as libcore's for what is not a name: "" for no code,
  and the code itself for one BCP 47 cannot hold (a language of other than two or three letters, "und"; a region of
  other than two letters or three digits). The language subtag alone is named, as the row it names is keyed by it:
  the JDK's old spelling of Nynorsk, Locale("no", "NO", "NY"), is BCP 47 "nn-NO", and getDisplayLanguage() called
  it Norwegian Nynorsk in the row "nor" (tools/verify/rebuild found it; the names table is per language subtag).
- ONE ROW PER LANGUAGE, AND THE PER-VOICE WORK (`rebuildFromScan`): every setting of a language is keyed by its
  three-letter code - "zho_disabled", "zho" (its voice), "zho_speed" - but the list was de-duplicated by the DISPLAY
  NAME alone, and one code arrives under several names: Google lists Mandarin as zh_CN ("Chinese"), an engine that
  keys its voices with three letters lists zho_CHN (Android names that "zho") or cmn, and cmn / hak / gan / lzh all
  fold to zho (owner, 2026-11-04: "Chinese language select Nahin ho rahi ... jahan jahan per bhi problem ... Sabhi
  language"). Each name became its own row, all of them over the one "zho_disabled": ticking one row was undone by
  the other row's flag when the list was saved, and onRowToggled always changed the FIRST row of that code, so such
  a language could never be ticked at all, and in Voice setup each row edited the same settings. The same holds for
  any language two engines spell differently (de and deu, nb and nob, ff and ful ...). Now a voice whose code
  already has a row joins that row (its engine is added, as a second voice of the same name always was), and the
  row is named after the code's two-letter language when it has one (zho -> "Chinese", deu -> "German"), so the
  name no longer depends on which engine was scanned first; a voice whose OWN name another code already took is
  still left out, as before. THE PER-VOICE WORK (owner, 2026-10-01): this runs over every scanned voice - hundreds -
  each time the Configuration tab, the Languages screen or Voice setup builds its list, and it did three things per
  voice that grow with the list: an ArrayList.contains over every name seen so far, a walk of `out` for the
  language's first entry, and a fresh display-name and ISO lookup although both depend only on the locale's
  language subtag. A HashSet answers the same "seen?", a map remembers the first entry of each iso3 as it is added
  (the walk's answer: the FIRST entry with that iso3, compared ignoring case), and the names come from
  languageNames, worked out once per language for the phone's language (2026-11-19). Same entries, same order
  (tools/verify/rebuild/run.sh).
- THE ONE SETTINGS LOAD (`ensureSettings`): AutoTTS has one settings screen, NewSettingsActivity, and it both loads
  (onCreate) and persists (onPause -> n.t). We split that screen into four activities and all four persist in
  onPause, but only MainActivity loads. Android restores the TOP activity of a task after the process is killed, not
  the whole stack, so ModeSettings / Languages / VoiceSetup can each come back in a process where nothing has loaded
  - statics at their declared defaults, modeInt 0, every mode language "", every Advanced flag false - and their
  onPause would then write all of that over the user's real settings: a silent wipe, and for someone whose only TTS
  engine this is, not a recoverable one. The guard is `autoLang`, because that is exactly the marker the service's
  loadAllSettings guards loadModeLangs with: it is "" only before anything has loaded, and both loaders end with
  `ifEmpty { deviceIso3 }`, so it can never be empty afterwards. That matters more than convenience - reloading
  over a LIVE edit is its own bug, the one that made the service route to the previously stored language while the
  UI showed the new one, and this cannot do that: if anything is loaded, it returns immediately. THE ONE LOAD, FOR
  EVERYONE (owner, 2026-11-19: "Ram mein le jaane layak"): the main screen read the mode, the flags and the logging
  switch from the file on EVERY open - a rotation included - and the service read the mode and the flags again when
  it started, though this process already held them. DataStore keeps the file in memory after its first read, so
  that cost little; what it could do is worse: a change still on its way to the file (writeLater) was overwritten in
  memory by the older copy. The service comes through ensureSettings; a screen through ensureLoaded, which is
  ensureSettings and what a screen shows besides.
- A SCREEN IN A NEW PROCESS (`ensureLoaded`, INVARIANTS #53): 2026-12-16, found by recreating every screen in a
  fresh process. Android ends the app in the background and, when the user returns, recreates the screen they were
  on in a new process: nothing in memory but what that screen loads, and every screen comes through here first
  (onCreate), before it builds a list. (1) THE SAVED SCAN, BEFORE THE SCREEN DRAWS: screens build their lists from
  the scan (ensureList), and a new process has it only once the preload's read is applied on the main thread -
  which, on a phone, comes AFTER the screen's onCreate: the screen's launch is already queued on the main thread
  behind the process start, and reading and parsing the saved scan takes longer. The screen then built nothing and
  never looked again: Voice setup said "This mode has no voice settings.", the Languages list "No languages match
  your search." with nothing typed, Mode settings showed both preferred languages blank, an app's voice was "not
  found in the last scan" - until the screen was left and opened again. So a screen waits for this process's read
  (the preload's, started at the process start; one is started if none was) and applies it itself, now. Once a scan
  is applied this costs one read of a field; the wait is at most what remains of the read, once per process. The
  service does not come here: it needs the scan only for named voices, and its start is what a screen reader is
  waiting on. (2) NO SCAN AT ALL (none saved, or it could not be read): the list the file holds, as the service
  holds it, named - the file keeps the codes, not the names (a rebuild names them from the scan), so a list read
  from it showed " (hin)" on every screen; such a list is named here the way the App voice configuration names a
  code it has no entry for (appLanguageName).

FOURTH SLICE (same day): three blocks in `EasyVoiceTtsService.kt`, 240 comment lines out, 25 in, no code line touched.
Nothing in the restore / keep-alive machinery was touched - that is the liveness agent's, and its blocks are left
whole even where they are long.
- THE STOP ORDER CARRIES ITS GENERATION (`EngineWrapper.stop`, `forGeneration`): THE CLIENT IS CAPTURED, NOT READ
  INSIDE THE RUNNABLE (2026-09-16). `tts!!` inside the lambda is a read of the wrapper's FIELD at the moment the
  worker runs it, which can be long after the call: stopExec is ThreadPoolExecutor(core 1, max 5, an UNBOUNDED
  LinkedBlockingQueue), and an unbounded queue's offer() never fails, so execute() never reaches addWorker and the
  pool can never grow past one - maximumPoolSize = 5 is dead config, and every stop and shutdown for this engine
  runs strictly FIFO on ONE thread behind whatever is queued. restoreEngine is the site where that matters, because
  it is the only one that REUSES the wrapper: it queues stop() and shutdown() and then immediately builds a
  replacement client, and RestoreInitListener assigns `tts = <the new client>` on the main looper. If the queued
  shutdown has not run by then - one stop already ahead of it is enough - it reads the field and shuts down THE
  BRAND NEW CLIENT, leaving the wrapper at state 2 holding an unbound client. Capturing removes the window
  outright; a null client is nothing to shut down, which is also what the old `tts!!` achieved by throwing an NPE
  into its own catch and logging a failure that had not happened. initAllEngines and onDestroy were never exposed
  to this: neither reassigns the wrapper's client afterwards.
  A STOP ORDERED FOR ONE UTTERANCE MUST NOT LAND ON THE NEXT ONE (owner, 2026-09-17: "explore by touch karte hain
  vahan per ... stop ho jata hai ... jahan per on stop do bar do teen bar ho raha hoga na usko sahi karo"). stopExec
  is one thread, and our onStop() override queues here and then releases the wait in its finally. AOSP calls
  stopForApp SYNCHRONOUSLY on the binder thread before the next item can play, so the screen reader's NEXT utterance
  can already be speaking by the time this runnable runs - and then it stops THAT one, and the engine's onStop for
  it is not stale (it carries the LIVE utterance's id and matches its expectedId exactly). Explore-by-touch is a
  continuous stream of interrupts, which is exactly where the owner saw it. The late stop is REDUNDANT as well as
  harmful, which is what makes skipping it correct rather than convenient: every speakChunk issues
  speak(..., QUEUE_FLUSH, ...), so the new utterance has already flushed what the old one left. NO CLOCK: the
  generation advancing IS the event; `forGeneration < 0` is unconditional, which is what the two shutdown callers
  (initAllEngines and restoreEngine) need. THE CORNER LEFT, stated rather than hidden: if the interrupt is followed
  by an utterance that resolves NO engine (engineIndex < 0), that generation never issues a speak, so nothing
  flushes the old audio and the skipped order is not replaced by anything - it needs the pool in the state where
  nothing can speak at all, and it is bounded by the reader's next interrupt.
- THE SELF-BOUND CLIENT (`calledFromOwnClient`): the cause is fixed where the client is accepted - the two init
  listeners and EngineFinder.boundEngineOf - but that test reads a NON-SDK field, and a platform that blocks it
  makes boundEngineOf answer "the engine we asked for" and the guard pass. This backstop cannot be blocked. WHAT THE
  LOOP IS, CORRECTED 2026-09-23: the first version refused a loadVoice that re-entered itself on one stack, on the
  belief that the 707 cycles in the owner's log (2026-09-21, 1.644 seconds, not one onSynthesizeText) were one call
  nesting 707 deep. THE LOG SAYS OTHERWISE in one line: "Set voice 3: eng_USA res = 0 ... -success" (onLoadVoice
  RETURNS) and only THEN "onLoadVoice eng" - nested calls would print every onLoadVoice first and every -success at
  the unwind. Each cycle finishes before the next begins, because AOSP's Stub loadVoice ENQUEUES a LoadVoiceItem on
  our own SynthHandler and returns (TextToSpeechService.loadVoice -> enqueueSpeechItem(QUEUE_ADD, new
  LoadVoiceItem(...))): the self-bound client's setLanguage queued one more onLoadVoice for our own synthesis
  thread, every time, for ever. The old refusal could not fire on that - its flag was cleared by the finally before
  the queued item ran. WHAT DOES RUN INLINE, and is the detector now: an in-process binder call is a direct Java
  call (Stub.asInterface answers queryLocalInterface, i.e. our own Stub object), so the part of setLanguage /
  setVoice that is NOT queued runs on the calling thread - isLanguageAvailable, getDefaultVoiceNameFor, the
  loadVoice binder method's onIsValidVoiceName, and getVoices. The log shows exactly those inside one loadVoice at
  one timestamp; for a REAL engine those four are answered in ANOTHER process and can never reach our overrides on
  this thread. So: one of our engine-facing overrides running while THIS thread is inside loadVoiceImpl <=> the
  client loadVoice is driving is bound to us. Nothing in loadVoiceImpl, loadVoiceOriginal or loadVoiceDedicated
  calls those overrides directly - onLoadLanguage asks onIsLanguageAvailable BEFORE it calls loadVoice, outside the
  flag - which makes the equivalence exact rather than likely. THE ANSWER IS "NOT SUPPORTED": a refused
  isLanguageAvailable makes setLanguage return LANG_NOT_SUPPORTED BEFORE it reaches the binder loadVoice, so no
  LoadVoiceItem is queued; and a negative result is what loadVoice's own failure branch turns into restoreEngine(),
  which rebuilds the client from rawPkg. setVoice fails the same way through onIsValidVoiceName.
- THE onStop WAIT (`SynthListener.onStop`, the LOG ONLY block): this is AutoTTS's shape (its listener's onStop is a
  bare log, decompiled_java_noexc/.../AutoTtsService.java). It DID release the wait for one commit on
  2026-09-03 and was REVERTED the same day, because it broke explore-by-touch on the owner's device: "thoda sa bhi
  agar next element per jata hun ... to jo pehla text hai vah bilkul stop ho jata hai ... button read hi nahin
  karta". WHY IT BROKE: a screen reader interrupts by stopping us and immediately sending the next utterance, and
  the engine's onStop for the OLD utterance lands on a binder thread afterwards; the released version guarded that
  with `if (id != expectedId) return`, believing expectedId identified the utterance - IT DOES NOT. expectedId is
  "${utteranceId}_${chunkCounter}" where utteranceId is
  (request?.params?.getString("utteranceId")).toString(), a STATIC and literally the string "null" when the caller
  sets no param, so consecutive utterances shared the id, the stale callback matched the NEW listener's expectedId,
  and it set isStopped on an utterance that had not spoken yet. Explore-by-touch is a continuous stream of
  interruptions, which is why it failed there every time and survived a slower swipe. The hang it was written for is
  real in principle - AOSP's SynthesisSpeechItem.stopImpl() dispatches onStop and NEITHER onDone NOR onError - but
  it was found by reading, never in any log the owner sent, while the regression was immediate and total. THE ID IS
  UNIQUE NOW (synthesisGeneration is bumped once per onSynthesizeText and can never repeat, since 2026-09-09), so
  `id != expectedId` would finally be a correct guard - and it was tried AGAIN on 2026-09-17 (owner: "explore by
  touch karte hain vahan per ... stop ho jata hai ... vah problem fir se a gai hai") and was wrong for a second
  reason: the callback it fires on is NOT stale. Our own onStop() override QUEUES wrapper.stop() on the one stopExec
  thread and releases the wait immediately; the reader's NEXT utterance can already be speaking when that queued
  stop runs, so it stops the NEW one, and the engine dispatches onStop carrying the NEW utterance's id, which
  matches its expectedId exactly. The release cut off a live utterance: the 2026-09-03 regression, reproduced from
  the other end. THE ROOT CAUSE IS FIXED WHERE IT BELONGS instead - EngineWrapper.stop skips an order whose
  generation is spent - so the spurious onStop is gone with the late stop, and the utterance that used to park
  because nothing followed it is never stopped in the first place. `parked=` on a matching id IS the hang and
  anything else is a stale callback doing no harm, so one line in a log the owner already shares still settles
  whether anything is left. TO REVERT this block: delete from `if (id != expectedId) return` down and the
  diagnostic line above it goes back to doing the whole job.

FIFTH SLICE (same day): four blocks in `EasyVoiceTtsService.kt`, 156 comment lines out, 28 in, no code line
touched. Restore and keep-alive blocks still untouched.
- THE NOTIFICATION IS A DOOR (`buildNotification`): 2026-12-24. It carried no contentIntent, so a tap did nothing
  at all: the one permanent piece of this app a user can see was the one piece they could not use to reach it. The
  same contentIntent was proposed independently by the accessibility audit (0002-fgs-notification-content-intent).
  AND IT IS A DOOR THE APP OTHERWISE DOES NOT HAVE: App Standby puts an app the user has not interacted with into
  the "rare" bucket and, after 8 days on Android 13+, into "restricted"
  (developer.android.com/topic/performance/appstandby); in the rare bucket network access is disabled and jobs get
  10 minutes in a rolling 24 hours, and in the restricted bucket one job a day (power-details, "Resource limits
  based on app standby bucket"). One of the interactions that promotes an app back to "active" is "the user taps on
  a notification that your app sends", and that page says plainly that "if the users can't interact with app
  notifications, users are unable to trigger the app's promotion to the active bucket". A TTS engine is used
  without ever being opened, so 8 days of screen reading with the app never in front is this app's normal life;
  with no contentIntent the only route back to "active" is opening the app from the launcher, which is the one
  thing its users never do. The BAL change the old CLAUDE.md note ("BAL restrictions extended to IntentSender")
  said the app was clear of does not touch this one: a notification's contentIntent is the case BAL allows,
  because the user tapped it. FLAG_IMMUTABLE, as Announcements.kt does; CATEGORY_SERVICE and setShowWhen(false)
  because a permanent service notification is not an event; the Intent fully qualified, as this file names it
  everywhere else. NO setForegroundServiceBehavior HERE, AND THAT IS A DECISION: Android 12+ defers a foreground
  service's notification for 10 s by default and the flag exists to opt out, but a mediaPlayback service is already
  in the platform's always-immediate mask - AOSP ActiveServices.java, "Foreground service types that always get
  immediate notification display ... static final int FGS_IMMEDIATE_DISPLAY_MASK =
  ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK | ..._PHONE_CALL | ..._CONNECTED_DEVICE |
  ..._MEDIA_PROJECTION" - so the flag would be a no-op that reads like a fix, which is the defect class this file
  has been bitten by before.
- THE LANGUAGE IS LOADED EARLY (`prefetchedLang`): THE NEXT CHUNK'S LANGUAGE IS LOADED WHILE THIS ONE IS STILL
  SPEAKING (owner, 2026-09-16: "alag-alag bhashaen read karne ke liye jo TTS change hote hain to vah time thoda
  lagata hai ... switching bahut fast honi chahie"). WHERE THE TIME WENT, read out of AOSP rather than guessed: the
  chain after chunk N's audio stopped was serial - onDone (binder) -> post to the main looper ->
  onLoadLanguage(N+1) -> loadVoice -> setLanguage/setVoice -> speak() - and TextToSpeech.setLanguage is FOUR
  blocking binder round trips: service.isLanguageAvailable(...), service.getDefaultVoiceNameFor(...),
  service.loadVoice(...), getVoice(service, voiceName), the last a FULL service.getVoices() marshal of the engine's
  entire voice set - hundreds of Voice objects for Google TTS - which exists only so getLanguage() reports the
  right locale afterwards, something nothing in this app reads. It cannot be removed from inside the framework, so
  the only lever is WHEN it runs. IT IS SAFE TO RUN EARLY, by AOSP's own contract: TextToSpeechService.Stub
  loadVoice and loadLanguage both enqueue at QUEUE_ADD and only QUEUE_FLUSH calls stopForApp, and
  isLanguageAvailable / getDefaultVoiceNameFor are plain binder methods answered off the binder thread pool, never
  touching SynthHandler - so nothing on this path can flush, stop or delay an utterance already playing, on this
  engine or any other. IT RUNS ON THE ENGINE THAT IS SPEAKING TOO (owner, 2026-10-01: Hindi and Gujarati both on
  one engine paid the four calls after every switch). It used to stop at a different engine, because loadVoice
  restored the engine whenever setLanguage failed and a restore shuts the client down, which would have cut the
  chunk it was playing; that is no longer so - setLanguageFailed / setVoiceFailed KEEP a client that is connected
  and bound to its own engine, and only clientIsDead shuts one down (getVoices answers null, or the client was
  re-bound, i.e. the engine is already gone and so is the chunk it was playing), and speakChunk never speaks
  through a re-bound client. Proof: tools/verify/prefetch/run.sh lifts the whole loadVoice family and runs it in
  the old order and this one against an AOSP-shaped engine - 200,000 scenarios x logging off/on, every chunk
  spoken with the same engine, language and voice, none cut, every wrapper / restore / recover the same; negatives:
  an engine that applied a load to the playing utterance, and setLanguageFailed shutting a live client down, are
  both caught. The result is REMEMBERED, not just the fact of loading, so onDone's three branches keep every check
  they had, LANG_NOT_SUPPORTED and its release of the parked thread included: they ask `loadOrPrefetched`, which
  answers from the prefetch only when it was for the same language.
- THE NEXT CHUNK IN THE ENGINE'S QUEUE (`AheadChunk`, owner, 2026-10-01: "court mein jo donon chijen ... properli
  test ... simulator bhi aap banaa sakte hain ... complete karke kariye"): when the next chunk goes to the SAME
  engine that is speaking now it is handed to that engine with QUEUE_ADD while this one plays, instead of after
  onDone. AOSP's TextToSpeechService runs a queued item's synthesis while the one before it is still playing (its
  playback queue holds about half a second of audio), so the engine's own time to first audio - and our onDone ->
  post -> speak round trip - is no longer a gap between chunks. The request is built exactly as speakChunk would
  build it then: the client's rate and pitch live in its mParams, which speak() copies, so setting them for the
  next chunk does not touch the one playing. It is done only when onDone would have spoken it with nothing in
  between: the language it needs is already loaded by the prefetch with an answer that is not "not supported",
  that load put engineIndex on the engine now speaking, and the client is live and bound to it. EVERY WAY BACK:
  onDone of the chunk in front promotes the queued one (its listener alone on the client, as speakChunk leaves
  it); the chunk in front FAILS (onError) - the queued one is stopped at once and taken back (cancelAhead) before
  the error is handled, so the error path sees exactly the queue it saw before; the engine DIES - the queued one
  died with it, taken back, then the retry as before; the queued one fails before its turn - held, and handled
  when the chunk in front is done; an interrupt flushes the engine, which takes both.
  tools/verify/speakpipe/run.sh drives the real code against an AOSP-shaped engine and compares it with the code
  before this.
- THE ACCESSIBILITY STREAM (`buildParams`): "Force to use audio accessibility stream" DID NOT WORK whenever the
  screen reader supplied its own audio attributes, and that is most of the time. Traced through AOSP rather than
  guessed: TextToSpeech.setAudioAttributes() stores the attributes in the client's own mParams
  (`TextToSpeech.setAudioAttributes()` in AOSP), and speak() then merges them with the bundle we hand it -
  `Bundle bundle = new Bundle(mParams); bundle.putAll(params);` - so mParams is the BASE and our bundle OVERWRITES
  it. The bundle we forward is a copy of the caller's request params, so TalkBack's own
  KEY_PARAM_AUDIO_ATTRIBUTES landed on top of the accessibility attributes this switch had just set, and the
  downstream engine's TextToSpeechService.AudioOutputParams.createFromParamsBundle read the caller's, never ours:
  the switch was silently a no-op. Forcing the accessibility stream therefore means clearing the caller's
  attributes out of the forwarded bundle too - exactly what the strip option already does - and letting mParams
  through; the two switches share the line because they need the same removal for opposite reasons (strip so the
  engine falls back to Engine.DEFAULT_STREAM, STREAM_MUSIC + CONTENT_TYPE_SPEECH; force so our
  USAGE_ASSISTANCE_ACCESSIBILITY survives). Since 2026-10-15 force is off for a request whose own attributes
  already ask for the accessibility stream - TalkBack's do - see where isForceAccessibility is read: those are
  forwarded as they are. THE KEYS: KEY_PARAM_STREAM, KEY_PARAM_UTTERANCE_ID and KEY_PARAM_VOLUME are public in
  TextToSpeech.Engine and used by name; "pitch", "rate", "language", "country", "variant", "voiceName" and
  "audioAttributes" are the same class's @hide keys, not in the SDK (read from API 37's android.jar with javap),
  so they stay as the literal strings AOSP itself defines them as.

SIXTH SLICE (same day): three blocks in `EasyVoiceTtsService.kt`, 92 comment lines out, 20 in, no code line touched.
Restore, keep-alive and the package-update recall are still untouched.
- THE EXCEPTION NET AROUND THE WHOLE METHOD (`onSynthesizeText`): an exception thrown out of here killed the
  process, and a dead process is a silent phone (2026-09-11, owner: "achanak se bolna band ho jata hai"). AOSP does
  not catch anything on this path: SynthesisSpeechItem.playImpl() calls onSynthesizeText directly, SpeechItem.play()
  calls playImpl, and play() is invoked from a Runnable on SynthHandler, a plain HandlerThread - an uncaught
  Throwable there goes to the default handler and takes the whole engine process down, and the screen reader's
  TextToSpeech then loses its binding and stays mute until it is re-initialised, which for the owner is "it
  suddenly stopped and only a restart fixes it". The body is 570 lines and most of it was NOT inside the one try it
  had, which covered segmentation only: everything before it (reloadLanguagesIfMissing, the foreground check, the
  params bundle read, which unparcels another app's Bundle) and everything after it (onLoadLanguage, the queue
  fill, the whole of speakChunk with its loadVoice call, its Bundle copy and its parcelable put) was bare. So the
  whole method moved into onSynthesizeTextImpl and the wrapper is the net: it converts "the process dies and the
  phone goes silent" into "this one utterance is dropped", judged by the same test the owner set for
  releaseWaitWithoutSpeaking - it can never fire while speech is healthy, so it costs nothing on the happy path and
  cannot cut an utterance short. Throwable, not Exception, on purpose: the failures that actually reach here are
  Errors - NoClassDefFoundError from an API above minSdk (two found on 2026-09-10), OutOfMemoryError raised by the
  JNI guards added the same day, and ArrayIndexOutOfBounds/NPE from the races that session closed - and catching
  Exception alone would have held none of the first two. The catch does what every other "this utterance cannot
  speak" exit does: release the parked thread, then finish the callback; both are idempotent (finishCallback tests
  hasFinished, the wait rechecks isStopped) so the normal ending is unaffected.
- THE WAIT IS RELEASED BY HAND WHERE NOTHING SPEAKS (`releaseWaitWithoutSpeaking`): DELIBERATE DEPARTURE, the fix
  for "beech mein TTS ruk jata hai, force stop karne ke baad phir chalta hai" (owner, 2026-09-03). onSynthesizeText
  ends by parking THE SCREEN READER'S ONE synthesis thread on syncLock until a callback sets isStopped or isFlushed;
  both are false at the top of every utterance, so the wait is only ever released by an engine that has actually
  been handed the text, and every exit from speakChunk that does NOT reach speak() has to release it by hand. The
  `isStopped || isFlushed` returns are safe because whoever set the flag already notified; three were not.
  engineIndex = -1 ("TTS is not ready") is set whenever no wrapper matches the package in state 2 - exactly what
  restoreEngine leaves behind while an engine re-initialises after a failed setLanguage - so the NEXT utterance hit
  "mTTSIndex out of range", logged it, finished the callback and returned into the wait with both flags false, no
  speak() issued, no callback coming, and speakingPkg null so onEngineProcessGone could not match either: the
  thread parked for ever, and since a screen reader has ONE synthesis thread the whole device went silent until our
  process was killed. AutoTTS does not hang here, and not because it releases anything: its two guards
  (noexc, two sites) are inline in onSynthesizeText and `return` from the METHOD, so the wait is never entered;
  ours is a shared local fun used for the first chunk AND for the next-chunk step, where `return` only leaves
  speakChunk. The hang is our refactor's, not AutoTTS's, which is why fixing it is not a parity break.
- USAGE ACCESS (`usageAccessKnown`, `usageAccessWatched`): decided the way the system itself decides it
  (2026-11-11). AOSP's UsageStatsService (BinderService.hasQueryPermission) allows a query when the app op is
  ALLOWED, and when it is DEFAULT it asks the PACKAGE_USAGE_STATS permission instead; this read only ALLOWED, so a
  phone where the op stays DEFAULT and the permission is granted (a grant through adb or a device policy, some
  makers' builds) was told "no access" and per-app voice never ran there. The op is read with
  checkOpNoThrow(String, int, String) on every Android: deprecated at API 29 for unsafeCheckOpNoThrow and current
  again - in the SDK 37 jar unsafeCheckOpNoThrow is the deprecated one (read with javap). ANSWERED FROM MEMORY ON
  THE SPEAKING PATH (owner, 2026-11-19: "Ram mein le jaane layak ... application ko aur fast"): with App
  configuration on, the question went across a binder to AppOps before the first word every time the 800 ms
  foreground answer had aged. The answer changes only when usage access is switched for this app, and
  AppOpsManager.startWatchingMode reports exactly that - read in AOSP main: public, "you can watch op changes only
  for your UID", the callback arriving on a binder thread. So the answer lives in memory (the screens read the same
  one) and is forgotten on that callback; the generation stops an answer read just before a change from being kept
  after it, and the callback lands long before a user switching access in Settings can come back to the app. The
  watch is registered once, before the first read, under a lock (two threads ask: the synthesis thread and the
  screens), and an answer is kept only once the watch is in place and only if no change arrived while it was being
  read - were Android ever to refuse the watch (it does not for our own uid), nothing would be kept rather than an
  answer that could go stale. The PACKAGE_USAGE_STATS permission itself changes only with a reinstall or an adb
  grant, which starts or follows a new process.

THE FOUR-LEVEL t4 LIE, DIAGNOSED 2026-12-26 (not fixed yet; the branch is named, the decision is not made).

WHAT THE MATRIX SHOWED: t4_aTtsClientGetsAudio fails on all twelve levels in two shapes. Seven (24, 28, 29, 30, 31,
32, 34, 35) end "the client's utterance ended with error -1 although the app offers the language" - the refusal
reported as a failure, which is the gate working. Four (25, 26, 33, 36) end "the client got onDone but no audio was
written: 44 bytes (onStart=true)" - 44 bytes is a bare WAV header, so start() fired, no audio followed, and done()
told the client it succeeded.

WHICH BRANCH, AND WHY IT IS NOT API BEHAVIOUR: it is the LATE-STOP PROBE, `speakChunk`, the
`if (first && stoppedBeforeStart && callback != null)` block. `stoppedBeforeStart` is set when a stop landed between
utterances (stopsSeen != stopsAtLastEnd at the top of onSynthesizeText), which is a RACE with the harness's own
disable/re-enable and its interrupts - and a race explains exactly why the four are not a contiguous band and why
the level has nothing to do with it.
The probe calls `callback.start(probeTrackRate, ENCODING_PCM_16BIT, 1)` to ask "was this utterance stopped?", because
PlaybackSynthesisCallback has no getter for STOPPED and start() answers errorCodeOnStop() on a stopped callback. When
it answers SUCCESS the utterance IS spoken - and the callback has now been STARTED by the probe, at the DEVICE's
output rate (probeTrackRate), not at the voice's.
Then `writeToCallback` refuses every piece of the real sound:
    if (!callbackCarriesAudio) { if (cb.hasStarted()) return false   // "Somebody else started it"
so nothing is ever written, the file keeps its header, and `finishCallback` sees hasStarted() == true and calls
done(). onStart fired (the probe), onDone says success, the file is 44 bytes. That is the four-level shape exactly,
including the onStart=true cell.

TWO THINGS THE TODO ASKED TO ESTABLISH:
1. Not API-level behaviour - established above: it is the stop-between-utterances race, and the probe is the only
   place that starts a callback before any sound of the utterance exists.
2. Reachable on a genuine synthesis failure too, or only behind the language gate? THE PROBE IS NOT BEHIND THE GATE
   AT ALL: it runs for any utterance whose stop landed in the gap, on a healthy engine, on a supported language, with
   no refusal involved. So it is a SECOND lie with its own mechanism - not t0 wearing a done. It needs its own line
   here, which is what this is.

WHY I HAVE NOT PATCHED IT IN THIS PASS, and what the patch has to decide. The obvious change - error() in
finishCallback when hasStarted() && !callbackCarriesAudio && !stopped - is right for a FILE client, whose sink IS the
callback and whose file is empty. It is WRONG for the case the probe was built for: an utterance whose sound plays on
the engine's own track or the player's (the direct sink is excluded once the callback has started) is genuinely
heard, and telling that client onError would make a screen reader fail over to Google TTS for an utterance the user
heard. So the branch cannot be decided by "started but no audio" alone; it has to know whether this utterance's
sound had a sink of its own. The candidates are: record on the probe that this callback carries no sound of ours and
end it with error() only when the sound was never handed to a real sink either; or do not start the client's callback
for the probe at all and answer the stop question another way (start() is the only call that answers it, which is why
the probe exists). The owner's rule that decides the shape: "no bare number is a rate" - the probe may not start at
the voice's rate because the voice's rate is not known yet, and the sound cannot be re-based into a stream that
started at the device's.
WHAT MUST NOT HAPPEN: a blanket error() in finishCallback. It would convert every "started by the probe, heard on
the engine's track" utterance into a failure and fail a screen reader over to another engine for no reason.
NOT CHASED, AS INSTRUCTED: why the language gate refuses on a fresh install (t0). Only the reporting.

THE THREE FACTS ASKED FOR BEFORE SHAPE (b), READ OUT OF THE CODE ON 2026-12-26 (no code change made).

1. WHERE stopsSeen IS INCREMENTED: in the service's own `onStop()` override, inside
   `synchronized(syncLock)`, in the same monitor entry that sets `isStopped = true; isFlushed = true`,
   captures `speakingPkg` and `synthesisGeneration`, and notifies the parked synthesis thread. AOSP reaches it
   synchronously on the reader's binder thread through stopForApp -> current.stop() -> stopImpl(), before the next
   item's runnable is posted.
2. IS THE PREVIOUS UTTERANCE'S STOP ALREADY CONSUMED WHEN THE NEXT onSynthesizeText STARTS: yes. The wrapper's
   `finally` block sets `stopsAtLastEnd = stopsSeen` as the previous utterance RETURNS, with the comment
   that says it: "Every stop counted so far belonged to this utterance (AOSP had it current until now); one counted
   after this line arrived between utterances, and the next onSynthesizeText asks whose it was."
3. THEREFORE IS stoppedBeforeStart EVER TRUE FOR A STOP THAT BELONGS TO THE CURRENT UTTERANCE: no, and it cannot be.
   `stoppedBeforeStart = stopsSeen != stopsAtLastEnd` is evaluated ONCE, inside the same monitor entry
   that bumps `synthesisGeneration` and clears the flags, and `stopsAtLastEnd` there is the value the PREVIOUS
   utterance left behind. A stop that arrives for the current utterance lands after that line and does not touch the
   captured val - it is handled by isStopped/isFlushed, which is a different mechanism and is correct. So a true
   stoppedBeforeStart always names a stop that landed in the gap between two utterances, and the callback that stop
   belongs to is the one the PREVIOUS item was given.

WHAT THAT MEANS FOR SHAPE (b): the question the probe asks - "was this callback stopped?" - is asked of the callback
object the client handed to THIS utterance, about a stop that belonged to the last one. Whether that object is the
same one AOSP stopped is a fact about the CLIENT, not about us: a client that reuses one SynthesisCallback across
utterances can hand us an object that is already stopped, and one that makes a new one per speak cannot. Our code
cannot tell which. That is exactly why starting it "to ask" is the wrong instrument: it CONSUMES the fresh callback
for a question whose answer does not belong to this utterance. The honest shape (b) is therefore: stop asking the
callback, and if the gap stop did in fact mark this callback stopped, AOSP's own start() will answer it at the first
piece of sound - `writeToCallback` already handles a refused start with a line and an error, and `startCallback`
already returns without starting at an unknown rate.
THE ONE THING THAT KEEPS SHAPE (b) FROM BEING TRIVIAL, stated so the next pass does not trip on it: the 2026-11-04
report ("speaking a stopped utterance") is the reason the gap stop is looked at at all, and the guard that came
before the probe read the unknown as "stopped" and DROPPED every utterance after a late stop with no done(), no
start() and no error. Shape (b) must not restore that drop; it must speak, and let a genuinely stopped callback
refuse at start() and be reported as a failure by the path that already exists.
GATE REQUIRED BEFORE IT LANDS, BOTH HALVES (the parent's): t4 on the four levels shows a failure rather than a
44-byte success, AND t3/t6 still show done with real audio - the sentence the user heard must still be reported as
heard. The second half needs a device run; no local harness can show a screen reader's callback being stopped.

WHAT THE HARNESS CANNOT LIFT, LEARNED BY TRYING IT (2026-12-26, and it decides the shape).
I implemented the fallback shape (a) on a scratch branch - a `callbackProbeStarted` field, set where the probe's start()
answers SUCCESS, and finishCallback calling error() only when that flag is set and neither the callback nor the
direct sink carried the sound. INVARIANTS held, and speakpipe did not compile it:
    if (probe == TextToSpeech.SUCCESS) callbackProbeStarted = true
                                                       ^^^^^^^^^^^^^^^^^^^^
    did not compile
because speakpipe's gen.py lifts a NAMED SET of functions and fields out of the real file, and a new class field is
not in that set. So shape (a) cannot be proven by any harness we have without editing tools/verify/speakpipe, which is
CI health's to write, not mine. Shape (b) REMOVES code and adds no field, so the lift still compiles - which is one
more reason (b) is the right shape, and the reason to keep it that way: if shape (b) needs a new field, speakpipe has
to be told about it in the same change or the harness silently stops covering the path.
AND ONE MISTAKE, RECORDED RATHER THAN HIDDEN: the commit that carried this experiment (cad8dde8) was pushed to
landing/fixedSlots by a shell slip - the `git checkout landing/fixedSlots && ...` chain failed on the dirty tree, and
the commands AFTER the heredoc in that same call were a separate list, so they ran anyway and pushed the unproven
shape (a) code with a message that said the opposite. It was reverted in the commit that carries this paragraph; the
tip's service file is byte-identical to c4a13c33 again. Fixed forward, not rewritten, and nothing else was on the
branch at the time.

SHAPE (b) RETIRES INVARIANTS #30, AND THAT IS A DECISION, NOT AN IMPLEMENTATION DETAIL (2026-12-26).
I wrote shape (b) - the probe no longer starts the client's callback; the utterance speaks, and a genuinely stopped
callback refuses at AOSP's own start() at the first piece of sound - and `tools/check/invariants.sh` answered:
    FAIL  #30 an interrupt can be lost or land on the wrong utterance: a stop before the utterance is not answered
          by its callback at the first chunk
The mechanical check is right, and it is not a stale check: #30 says a stop that lands before the utterance IS
answered by its callback at the first chunk, and that is precisely what the probe was built to do for the 2026-11-04
report. Shape (b) says the opposite - the question is not asked, because asking it spends the callback and produces
the 44-byte lie on API 25, 26, 33 and 36.
SO THE TWO CANNOT BOTH HOLD, and the choice is not mine to make in a file:
  * shape (b) + #30 re-recorded: the stop in the gap is answered by start()'s refusal at the first piece of sound
    rather than by a probe, and the invariant's text changes with the device evidence that the sentence the user
    heard is still reported as heard;
  * shape (a) kept, #30 kept: the probe stays and finishCallback learns to call error() when the probe started the
    callback and no other sink carried the sound - provable only after tools/verify/speakpipe is taught the new
    field, which is CI health's file.
The working tree was reverted; nothing of shape (b) is in the tip. The exact replacement text is in this session's
history and the shape is one block: keep the hasFinished() drop, delete the `if (!callback.hasStarted())` probe and
its two outcomes, leave probeTrackRate in place because tools/verify/speakpipe/gen.py lifts it by name and removing
it breaks the lift.

SEVENTH SLICE (same day): two blocks in `EasyVoiceTtsService.kt`, 47 comment lines out, 12 in, no code line touched.
Restore, keep-alive, the package-update recall, and the late-stop probe's own comment (which the shape decision
above depends on) are all left whole.
- AN APP'S OWN VOICE IS LOADED AHEAD TOO (`prefetchAppVoice`, owner, 2026-11-19: "kisi application ke liye ...
  language aur voice setup kar rakhe ... swiping mein ... system mein ... turant bolane lag jata hai, to aisa nahin
  ho raha hai, thoda time lagata hai"). Until then a chunk read with an app's voice was loaded only when its turn
  came (speakChunk's forced load): after the chunk before it had ENDED the load ran - setVoice or setLanguage,
  binder calls and the engine's own load queued in front of the speech - and only then the speak; and such a chunk
  could never be queued ahead on the engine that was speaking. So an app's text was read in pieces with a gap at
  every change of voice, where the same text without the app's voices ran on. It is that same forced load (same
  engine, locale, variant, exact), made while the chunk before is still being heard - the language prefetch's
  reason and AOSP's guarantee: a load only changes the client's own params and queues the engine's load at
  QUEUE_ADD, behind what is playing, so the chunk on the speaker is untouched (tools/verify/prefetch proves app
  loads too). Under the service's monitor and not for an utterance that has ended, as the language prefetch's load
  is (loadLanguage), so a reader's setLanguage on a binder thread cannot interleave with it; it does not wait for an
  engine that is still starting - that chunk's own load in speakChunk does, as before.
- THE NATIVE METHODS LIVE HERE (`init { System.loadLibrary }`, owner, 2026-09-09: "vah sari native method aa jaaye,
  alag se class na bane"): they used to sit in a `NativeEngine` object, which survived R8 as its own class in the
  decompiled APK - a class carrying native methods cannot be renamed or merged away, because JNI resolves by symbol
  name. @JvmStatic ON A COMPANION `external fun` IS THE ONE FORM THAT WORKS, and the other two were compiled and
  rejected rather than reasoned about (kotlinc 2.4.20, read back with javap): an instance member makes the native
  method belong to the class but needs an instance, and nine call sites are instance methods while three are here;
  a plain companion member lands the native on EasyVoiceTtsService$Companion, so the separate class is still there
  and the symbol gains _00024Companion; @JvmStatic puts `public static final native` on EasyVoiceTtsService ITSELF -
  one class, callable unqualified from both scopes. System.loadLibrary is safe where it is, verified too: the
  companion's init block compiles INTO EasyVoiceTtsService.<clinit> (javap shows the ldc "easyvoice" + invokestatic
  System.loadLibrary right there), so touching any of these statics initialises the class and loads the library
  first; it is not left to the companion being touched separately.

EIGHTH SLICE (same day): one block in `EngineFinder.kt`, 57 comment lines out, 13 in, no code line touched. It is
the block above `boundEngineOrNull`, and it was not only long - THE FIRST FORTY LINES DESCRIBED CODE THAT NO LONGER
EXISTS. They explained the reflective read of TextToSpeech.mCurrentEngine, the once-per-process Field lookup, and the
DiscouragedPrivateApi suppression, all under a last paragraph that says the reflection was removed on 2026-12-24. A
reader would have gone looking for a reflection that is not there. What the block said, kept here in full:
- THE 3-ARG TextToSpeech CONSTRUCTOR SILENTLY FALLS BACK TO ANOTHER ENGINE, AND ON THIS APP'S OWN PHONE THAT OTHER
  ENGINE IS US. Read out of AOSP rather than recalled: `TextToSpeech.initTts()` is
  `public TextToSpeech(Context context, OnInitListener listener, String engine) { this(context, listener, engine,
  null, true);   // useFallback = TRUE }`, and initTts() then reads, verbatim: step 1 tries the requested engine,
  and if it "is not installed" OR connectToEngine fails, `mUseFallback` being true means it FALLS THROUGH; step 2 is
  `connectToEngine(getDefaultEngine())`, which sets `mCurrentEngine = defaultEngine` and returns SUCCESS. AOSP's own
  comment three lines below: "NOTE: The API currently does not allow the caller to query whether they are actually
  connected to any engine." Easy Voice IS the default engine on any phone where it is doing its job, so an engine
  that cannot bind for a moment - mid-update, or frozen by an OEM battery manager - hands back SUCCESS and a client
  bound to EASY VOICE while the caller still believes it holds that engine. Driving such a client calls straight
  back into our own service.
- THE REFLECTION THAT USED TO ANSWER IT (2026-09-23 to 2026-12-24, now deleted): there is no public getter, so
  `mCurrentEngine` was read reflectively - the app's ONE reflection, a READ and never a write, wrapped so a non-SDK
  block degrades to "assume we got the engine we asked for". It was not blocked then: `@UnsupportedAppUsage private
  volatile String mCurrentEngine` with NO maxTargetSdk, the "unsupported" list, readable by an app at any targetSdk
  with a logcat warning. The Field was looked up ONCE per process because the speak site asks per chunk, which also
  meant a platform that did block it would log the stack trace once, not once per chunk into the file the owner
  shares. lint's DiscouragedPrivateApi was suppressed on that statement for that reason.
- THE NAMED "WE CANNOT TELL" STATE (owner via main, 2026-12-23): boundEngineOf answers the expected package when the
  platform will not say which engine a client is on. Right for the SERVICE - refusing to speak because a private
  field became unreadable is worse, and the service has a reflection-free backstop of its own - but wrong for the
  SCAN, which decides whether an engine can be listed: a check that fails open on the exact thing it exists to
  detect is worse than no check, so the scan asks boundEngineOrNull and treats null as its own answer.
- THE REFLECTION IS GONE (2026-12-24, the owner's instruction: "remove all the old ways, use only the official
  ones"). The platform offers no official replacement, so the capability goes with it: THE SCAN CAN NO LONGER DETECT
  A SILENT FALLBACK - a client the platform quietly bound to the default engine instead of the one we asked for now
  looks like the engine we asked for. What is left is the named state, said once per process, so a reader of the log
  knows the question was asked and could not be answered rather than inferring it from silence. Do not re-add the
  field thinking it was dropped by accident: it was removed, and this is the record.

NINTH SLICE (same day): one block in `EngineFinder.kt`, 39 comment lines out, 11 in, no code line touched. The
header over `EngineService` / `installedEngines`. What it said, kept here:
- THE SYSTEM'S OWN LIST OF VOICE ENGINES, ASKED IN ONE PLACE (2026-09-24). Five places used to ask the package
  manager "which apps are voice engines", each in its own way - three queryIntentServices with different flags and
  four copies of `resolveService(...) != null`. They are these two functions now, shaped after AOSP's own TtsEngines
  (the class behind TextToSpeech.getEngines(), which is PUBLIC API since API 14 - this comment said @hide until
  2026-12-23, and that wrong belief is why the empty-list floor fell back to reading Settings.Secure instead of
  asking the framework): an engine is an app with a service for TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE; its
  name is that service's label; it is a system engine when its app is in the system image; and the intent filter's
  priority ranks it.
- ONE query, WITHOUT MATCH_DEFAULT_ONLY (owner, 2026-11-20: "jo bhi item mili hai sabhi fix kar do"). THE WIDTH
  COMES FROM OMITTING MATCH_DEFAULT_ONLY, NOT FROM MATCH_ALL (audit, 2026-12-23): this comment used to credit
  MATCH_ALL, and for a SERVICE query that flag is a no-op - it is read only for activities' browser candidates.
  MATCH_ALL is still passed because it costs nothing and says the intent of the call, but nothing depends on it. It
  replaced the union of three AutoTTS B0() calls - MATCH_ALL, GET_META_DATA and no flags - three binder calls to the
  package manager each time. Read in AOSP (android-7.0.0_r1, android-10.0.0_r1 and main) before dropping two: a
  service query is filtered by updateFlagsForResolve and the service resolver's isEnabledAndMatches /
  PackageUserState.isMatch, which read the direct-boot, system-only, disabled, uninstalled, any-user,
  known-packages and instant-app flags and nothing else; MATCH_ALL is read only for activities' browser candidates,
  and GET_META_DATA only fills ServiceInfo.metaData, which nothing here reads. The three answered the same services
  in the same order, and the first pass gave every label, system flag and priority (the later two only repeated
  packages already seen). The order is the system's own resolution order - the scan walks engines in it, so it is
  NOT re-sorted here.
- The manifest's <queries> TTS_SERVICE intent makes every engine visible, in the background as well as the
  foreground (QUERY_ALL_PACKAGES went on 2026-10-08: AOSP's AppsFilter matches that intent against each app's own
  manifest, so no engine needs the Play-restricted permission).

TENTH SLICE (same day): one banner in `EngineFinder.kt`, 38 comment lines out, 13 in, no code line touched. The
header over ScanState / scanIfOwed. What it said:
- ONE SCAN, IN THE BACKGROUND, ITS RESULT KEPT IN MEMORY (owner, 2026-11-19: "jitni bhi double double scanning Jagah
  Jagah per ho rahi na vah Sab Hata Dena sirf ek hi Jagah per scanning honi chahie vah bhi Ram Ke Andar").
  WHAT WAS DOUBLE: the main screen started a scan of its own in EVERY onCreate - a rotation and a return to the app
  included - although this process already held a finished scan and nothing had changed; when the service's
  background scan was still walking, the screen's scan superseded it, so the engines were read twice and the first
  walk's work was thrown away; and the service put its own scans off while the app was open, because the screen
  scanned anyway.
  NOW there is one scan (runScan) and one way into it (scanIfOwed), and no screen starts one: a scan runs only when
  a change no finished scan has covered is owed - the process starting, a TTS engine installed, updated, turned on
  or off, or removed (this object's own package receiver), Easy Voice being chosen in the system's TTS settings (the
  service), and the app coming back from an engine's voice data screen or the system's TTS settings
  (rescanWhenBack), where voices are installed; never over a running one (it is asked again when that one ends), and
  never while the service's startup walk is still building every engine's client (the walk's end asks again, and the
  scan then reads those clients instead of binding every engine a second time); the result lives in memory -
  lastScanVoices, lastScanEngines and scanState, which the screens read - so opening the app shows it at once and
  reads nothing, and only a process with no finished scan at all shows the scanning page, which waits for this same
  scan.
- THE PACKAGE RECEIVER LIVES AS LONG AS THE MEMORY IT GUARDS. It was the service's alone, so an engine changed while
  the app was open without the service (Easy Voice not the screen reader's engine), or after the service had
  stopped, reached nobody - the screen's scan on every open hid that. Registered once per process here, with the
  application context, it numbers every engine change for as long as this process and the result in its memory live;
  a new process starts with the process-start change owed.

ELEVENTH SLICE (2026-12-26): one block in `PiperEngine.kt`, 75 comment lines out, 14 in, no code line touched.
- A VOICE THE ENGINE IS GOING TO SPEAK WITH IS LOADED AND HELD, NOT WARMED UP (owner, 2026-12-23: "warm wali cheez
  theek nahi lag rahi ... warm-cold ka jhanjhat hi na ho, seedha chal jaye ... memory ki dikkat nahi hai, 8 GB, 6 GB,
  4 GB par bhi chal jayega"). THE MEASURED FACTS BEHIND IT: a cold first word was 475 ms on API 30 and 752 ms on API
  34, and 87% of it was this load; everything the synthesiser does once the voice is in memory is 40-150 ms. So the
  load must not be on an utterance's path at all. hold() is the answer, and it is the same load preload() does - the
  difference is that a held voice is not evicted to make room (load) and is not closed when the phone reports memory
  pressure (trim). Nothing is warmed, nothing is made "cold" on purpose, and no path is different for the first
  utterance: the voice is simply there. What it costs is the voice's own resident memory for as long as the process
  lives, which the owner has accepted; tools/verify/producertrace printed it.
- THE HELD SET IS EVERY LANGUAGE THE USER HAS ENABLED, WITH NO CAP AND NO REFUSAL (owner, 2026-12-23: "koi bhi
  language ho sakti hai" - nothing is Hindi and English only - and at 11:46, shown what a second voice costs: "har
  enabled language ki voice hold hogi, chahe kitni bhi ho, koi dikkat nahi ... sab kuch chalta rahe"). A fixed count
  was the first answer and it was arbitrary; a memory budget was the second, and it was a quiet degradation he does
  not want - a language that is enabled but not held pays its load on every switch, which is the very thing this
  work removes. So holdAll() loads every enabled language's voice, in the language list's order, and they all stay.
- WHAT IS MEASURED IS SAID, NOT ENFORCED. Each voice's added PSS is logged as it is held, and the whole set is
  logged by name with its total at the end, so the cost of the decision is on the record. The reference figure
  (HELD_REFERENCE_BYTES) is only a scale in that line: the log says when a set has grown past what was measured, and
  nothing is closed because of it. IF A VOICE CANNOT BE ALLOCATED, THAT IS AN ERROR, NOT A POLICY: logged with the
  voice's name and the exception, and named again in a summary, so a failure looks like a failure instead of a
  language that quietly went back to loading on every utterance.
- THE PRICE OF HOLDING EVERYTHING, SAID PLAINLY: a fatter process is likelier to be reclaimed, and a reclaim costs
  the FULL load again - 475 ms on API 30 and 752 ms on API 34 measured, worse on a phone - for EVERY language at
  once. That is the trade the owner took, knowingly, and it is why the reclaim numbers stay in this file. Android's
  own accounting is PSS (the platform's killer and its trim callbacks look at the process's total, not at what ONNX
  Runtime thinks it allocated), so the per-voice figure is PSS and the budget is stated in the same units. The
  reclaim thresholds are per-device and cannot be measured on an emulator; what is knowable is the per-voice cost
  and that trim callbacks are the platform's own pressure signal (this service hears them in onTrimMemory).
- THE FIGURES, WHICH ARE NO LONGER REPRODUCIBLE FROM THIS REPOSITORY: measured by ProducerTraceTest on the
  producer-latency branch, API 30 and API 34. THAT TEST AND ITS OUTPUT ARE BOTH GONE (2026-12-25): the test went
  with the trace layer on 2026-12-24 (CLAUDE.md's absorbed-statements list), and the producer-out/*.txt files it
  printed were deleted on 2026-12-25 because not one of them named the commit it measured - the folder's own rule
  says such a file says nothing. The successor that observes the producer again is the latency workstream
  (todo-01MAGHCW7P8SD78GTCAZMDC10N). What was measured, in PSS: the FIRST held voice +62 MB / +64 MB PSS (native +72
  / +73 MB); a SECOND voice beside it +123 MB (API 30) / +182 MB (API 34) PSS, native +143 / +145 MB. The second is
  the number that matters, because a reader with two languages holds two, and it is larger than the first because
  the first voice's ONNX Runtime arena has room to spare and the second cannot share it - so a held set is nearer
  100-180 MB per voice than the 60 the first one costs.
- THE SCALE COMES FROM THE PHONE, NOT FROM A NUMBER WE PICKED (owner via main, 2026-12-23). A fixed 400 MB was right
  for a 4 GB phone and needlessly tight for an 8 GB one, and no fixed figure is right for both. So the reference is
  the larger of the measured 400 MB (the floor, so a small device is never held to less than the measurement covers)
  and twice the memory class - the platform's own statement of how much this process may hold in the heap, doubled
  because the voices are NATIVE, not Java, and the measurement above shows native running at about the PSS figure.
  Every hold line prints the reading and both figures it came from, so a 4 GB phone holding two voices and an 8 GB
  phone holding four are both explained by the log. It closes nothing and refuses nothing.

TWELFTH SLICE (2026-12-26): the header banner of `PiperEngine.kt`, 44 comment lines out, 14 in, no code line
touched. It is the file's own statement of what the engine is, so the whole of it is kept here:
- A PIPER VOICE SPEAKING (owner, 2026-11-25: "inbuild hi Rakhna Hai"). TEXT TO SOUND, as Piper itself does it -
  OHF-Voice/piper1-gpl's phonemize_espeak.py, phoneme_ids.py and voice.py, read in piper-tts 1.8.0: (1) eSpeak NG
  gives the text's IPA phonemes clause by clause, each with its terminator and whether it ends a sentence
  (piper_bridge.c); (2) every "(xx)" language-switch flag is removed, the terminator appended (and a space after
  , : ;), and the string split into code points after NFD, a sentence end closing a sentence, the voice's vowel
  clusters joined back; (3) each sentence becomes ids: ^ _ then each phoneme's ids followed by _, then $ (a phoneme
  the voice does not know is skipped); (4) the model runs on them (ONNX Runtime): input, input_lengths, scales =
  [noise_scale, length_scale, noise_w] from the voice's config, and sid for a voice with several speakers; (5) the
  sound is scaled to its own peak, clipped, and made 16-bit.
- ONE difference, on the owner's word: the sentences of a chunk are not read one by one but JOINED, as Piper's
  training joins them (see pieces). DELIBERATELY NOT TAKEN from Piper: [[ phonemes ]] blocks in the text (a screen
  reader's text is text: wiki markup would be read as phonemes), and Arabic's diacritizer (another model; Arabic
  reads without it).
- THE SOUND IS PLAYED HERE, AND IT HAS TO BE: by the in-app player (InAppPlayer.kt, which says why), its end an
  EVENT - the track's marker at the chunk's last frame, no clock. TWO THREADS: "EasyVoicePiper" turns text into
  sound (and loads voices), and the player's "EasyVoicePiperPlay" writes the sound and receives the marker, so a
  long chunk's next piece is made while this one plays.
- STOP is by ORDER: every request carries the utterance's order (rising, also across service instances), and
  stop(order) ends every request up to it - a running inference is told to terminate, the track is paused and
  flushed - while a newer utterance's request is left alone.
- ONE SPEAK PIPELINE (owner, 2026-12-08: "speak wala Jo system Hai vah Ek Hi Jagah ka use Karen"): the service hands
  Piper the NEXT chunk while the one in front of it is still heard, as it hands an engine its next chunk with
  QUEUE_ADD - `held`: made at once, in order, on the synthesis thread, and kept by the player until the service lets
  it play (startHeld). The chunk is the real next request, made from its own text by Piper's own steps; a chunk the
  service takes back (cancel) is dropped, its inference ended.

THIRTEENTH SLICE (2026-12-26): one block in `PiperEngine.kt`, 27 comment lines out, 10 in, no code line touched.
ONNX RUNTIME'S OPTIONS FOR A VOICE'S MODEL(S), in full:
- No arena and no memory pattern: a voice's inputs change length with every text, and an arena keeps the largest
  one's memory for the life of the process - this process, which the screen reader needs.
- EXCEPT A SPLIT VOICE'S DECODER (`keepWorkingMemory`; owner, 2026-12-02: "phone ki memory se bilkul najdeek ...
  Karnal se bilkul najdi Ho Taki fast chale", then "Jaise abhi yah fast Kiya Hai Vaisa Sab Kuchh fast kar do ... Ram
  jyada hi hai"). Without an arena every run asks the kernel for fresh pages for its working memory and frees them
  after it: measured, x86 4 threads, hi_IN-rohan-medium, 15.8 s of speech in six chunks: 268-275 ms without, 228-239
  ms with (13% less; 13,792-17,248 page faults a 288-frame chunk without, 0 with); a request's first chunk - what a
  swipe waits for - 14-15 ms either way. The kept memory is given back to the kernel at the end of each request
  (runStoppable's `giveBack`): RAM while speaking +86-94 MB against +32-52, after it +40-49 against +32-35 - not an
  arena's memory for good. The ENCODER keeps the old way: measured, it gains nothing (a stream of labels: 20.2-21.4
  ms in all three ways, 0 page faults either way). Where the file is makes no difference: the same decoder from its
  file and from bytes already in RAM ran 2,452 and 2,567 ms (a model is read into memory once, when it loads).
- No spinning: after a run ONNX Runtime's threads otherwise busy-wait for the next one, and a split voice's two
  models each have their own: the decoder's first chunk then waited for the encoder's spinning threads (measured,
  x86 4 cores, hi_IN-rohan-medium, a new 1-9 word label each time: first chunk 43 ms spinning, 15 ms not). On a
  phone it also spends battery for nothing.

FOURTEENTH SLICE (2026-12-26): one block in `PiperEngine.kt`, 30 comment lines out, 7 in, no code line touched.
- ONE REQUEST'S CLOCK (libpiper's stream_* fields): when its first chunk was ready, how much sound it has made since,
  the decoder's last speed, and how much sound one latent frame makes (hop / sample rate).
- A HEAVY DECODER NEVER GOES INTO libpiper's SPIRAL (owner, 2026-12-02: a voice that "बड़े-बड़े text per chal Nahin
  Raha ... Atak Atak Ke Chalti Hai", then "Jo run time per Kam Nahin kar raha hai ... sab Kuchh Sahi kar do"). libpiper
  sizes a chunk so that making it takes half the sound not yet played, at least 24 frames - and every chunk decodes
  16 frames of context on each side, so a 24-frame chunk decodes 56 (2.3x its own). With a decoder that makes a frame
  in r of the frame's own time, the buffer of a 32-frame start is too small for libpiper's rule once r passes 1/3, the
  chunks fall to 24, and from r above 24/56 = 0.43 every one of them takes longer to make than to play: a gap after
  every quarter second - the stutter. (Measured, x86, per second of speech: Piper medium 0.03 s on four threads, 0.07
  on one; a "high" voice's decoder several times that - and a phone is slower, so a high voice on a slow phone can
  cross 0.43.)
- So before each chunk the rest of the piece is played through on paper, with the decoder's last speed (`outcome`):
  with libpiper's chunks, and with chunks that keep up (`keepUp`: the smallest made in at most STREAM_KEEP_UP of its
  own playing time, (n + 32) r <= 0.8 n; when that one is not ready before the sound runs out, one chunk large enough
  that the ones after it follow without a gap, r (keepUp + 32) - one pause instead of a pause every chunk; a decoder
  slower than 0.8 of real time takes the largest chunk, the least context made again). libpiper's chunk is taken
  whenever its way leaves no gap, or no more gaps and silence than the other way. For r <= 0.34 keepUp is at most 24
  and the two ways are the same: a fast voice - every Piper voice measured on x86 - streams exactly as libpiper.

FIFTEENTH SLICE (2026-12-26): the header of `app/src/main/cpp/piper_bridge.c`, 31 comment lines out, 15 in, no code
line touched. The first native-bridge slice. What it said:
- THE eSpeak NG HALF OF THE INBUILT PIPER VOICES (owner, 2026-11-25). A Piper voice is a neural network that reads
  PHONEMES, and the phonemes it was trained on are eSpeak NG's IPA. This file is the whole bridge, and it is a
  transcription of Piper's own one - OHF-Voice/piper1-gpl src/piper/espeakbridge.c, read 2026-11-25 - in JNI instead
  of Python: initialize(dir) calls espeak_Initialize(AUDIO_OUTPUT_SYNCHRONOUS, 0, dir, 0) ONCE per data directory (a
  second call frees and reloads the phoneme tables while the voice still points into the old ones - Piper's own
  comment); set_voice(name) is espeak_SetVoiceByName; get_phonemes(t) is
  espeak_TextToPhonemesWithTerminator(&t, espeakCHARS_AUTO, espeakPHONEMES_IPA, &terminator) until t is NULL, each
  clause with its terminator (. ? ! , : ;) and whether it ends a sentence. And one of our own, espeakCompile: the
  data's dictionaries compiled on the phone from their sources, once, with espeakCompileStatus and
  espeakCompileMessage carrying what a refused compile said.
- Text goes in and phonemes come out as UTF-8 BYTES, never through NewStringUTF/GetStringUTFChars: JNI's modified
  UTF-8 writes a character above U+FFFF as two 3-byte halves, which eSpeak's UTF-8 reader would not decode.
- eSpeak NG keeps global state, so every call holds one mutex; the Kotlin side also calls it from one thread only.
- GPL-3.0-or-later, as eSpeak NG is (see CLAUDE.md, the Piper sections).
KEPT ON THE LINE, because it is a trap rather than an explanation: the UTF-8-bytes rule. The bridge's own error codes
(the -1/-3/-4/-5 table and the four things -5 can be, at the pinned eSpeak commit) were NOT touched - that block sits
directly over the #defines it explains and a reader needs it where the codes are defined.

SIXTEENTH SLICE (2026-12-26): one block in `PiperEngine.kt`, 23 comment lines out, 8 in, no code line touched.
- ONE CHUNK, ONE PIECE (owner, 2026-11-25: "hamara Easy Voice break kar raha tha vah theek tha ... voice ke liye
  tukra wala logic nahin sahi hai"). Easy Voice already cuts the text by language; a chunk is not cut again into
  sentences. Its sentences' ids are JOINED and the model reads them at once - exactly the form Piper's own training
  gives a text of several sentences (piper1-gpl train/vits/dataset.py: itertools.chain of phonemes_to_ids of each
  sentence, each with its own ^ _ ... $). Measured with hi_IN-rohan-medium: sentence by sentence put about half a
  second of the model's own silence at every sentence end (160 Hindi characters: 16.7 s of speech against 12.9 s
  joined); joined, the pauses are the ones it learned.
- UP TO MAX_IDS. One reading costs time before the first word and memory for as long as it runs, both growing with
  its length (x86, 4 threads, joined: 160 characters 0.60 s and +245 MB; 470 characters 1.97 s and +665 MB; 800
  characters 5.05 s and +943 MB - a phone is slower, and that memory is in the process the screen reader depends on).
  So a chunk longer than that - a long message, a page - is read in pieces at its sentence ends, each piece made
  while the one before plays. A sentence is never cut (it is read whole, as Piper reads it) unless it alone is
  longer than MAX_SENTENCE_IDS - text with no sentence end, which Piper would read at once whatever its length - and
  then at its last clause mark (, ; :) or space. So a chunk has more pieces than Piper's own sentences only for such
  a sentence, and a label, a notification or a short message is one piece.

SEVENTEENTH SLICE (2026-12-26): one block in `PiperEngine.kt`, 19 comment lines out, 9 in, no code line touched.
- A language's data, set up for a download that is finishing (PiperVoices.download) and awaited by the download, so a
  voice is marked installed only once it can speak. A Cancel ends the wait; the setup itself finishes and serves the
  next voice.
- THE NETWORK IS NOT eSPEAK NG'S THREAD'S WORK (2026-12-24). This used to post the whole setup - the language file and
  every dictionary source, each with a 30 s read timeout, and then the compile - onto the synthesis thread, the one
  every utterance is queued behind. So a screen reader asking for a word while the Piper screen said "Preparing the
  voice" waited behind the network: up to 30 s per file, on a link that had merely gone quiet. The bytes are fetched
  on the IO dispatcher; eSpeak NG's own work - its start, its reload, the dictionary compile - still runs on its
  thread, in the same order, and the caller still waits for one answer: null when the language is ready, and the
  reason it is not (SetupFailure) when it is not.
- WHY THE SETUP FAILED, AS A VALUE (2026-12-24). The screen says one sentence - "eSpeak NG's data could not be set up"
  - and until this existed every way of failing ended in the same `false`: a file that never arrived, one that arrived
  as the wrong bytes, a compiler that refused, a dictionary that compiled into something else. A test could not tell
  the network from the app with it, and neither could the next person to read the screen. One code per site that can
  fail, and no site invents one.

SERVICE SLICE AS (2026-12-28): EasyVoiceTtsService.kt, the locale answers cached by their string. 1 comment block,
2 comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
how a stored locale tag is turned into a Locale, and why the answer is cached.

- The block is the note on parsedLocales, parseVoiceNameAsLocale and NO_LOCALE. Its argument is already in the
  SERVICE SLICE AP entry below, line for line - the same tags parsed again on every language switch, a Locale
  being immutable and compared by value, NO_LOCALE standing in for null because a cache holds no null, and the bound
  being androidx.collection's own LruCache at 256 rather than a hand-written cap (owner dates 2026-10-06 and
  2026-11-19). Nothing was moved that was not already recorded there; the cited label was checked and exists.
- One line stays at the cache, pointing at the AP entry.

SERVICE SLICE AR (2026-12-28): EasyVoiceTtsService.kt, the parsed voice list and its two lookups. 2 comment blocks,
5 comment lines out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
how the list is read: each entry split once, the two lookups taken at parse time.

- Both blocks are the notes on VoiceEntry and ParsedVoices. Their argument is already in the SERVICE SLICE AP entry
  below, line for line - the four callers that walked voiceList and split every entry, findEngineForLocale's three
  walks, the owner dates (2026-10-01, 2026-11-20), and the fact that a walk's answer is the first entry in list order.
  Nothing was moved that was not already recorded there; the label both blocks cited was checked and exists.
- One line stays at each site, pointing at the AP entry: that the split is per list and repeats only when the list is
  replaced or grows, and that the two maps are the lookups the walks used to make.

SERVICE SLICE FU (2026-12-28): EasyVoiceTtsService.kt, the record over voiceLoadFailed. 1 comment block, 4 comment
lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - what a
failed load records, and who reads it.

- SET WHEN THE LOAD JUST MADE COULD NOT PUT THE LANGUAGE ON ITS ENGINE: the engine had no live client (the "TTS is not
  ready" path), or setLanguage failed. Read by onLoadLanguage straight after its own loadVoice, on the same thread and
  under the same monitor, to decide whether to use another engine (switchToAlternative, FAIL_LOAD).
- It says the load failed, not that it will keep failing: an engine that is away leaves voiceLoadLasting false, so a load
  that failed only because the engine was not there yet is retried rather than moved.

SERVICE SLICE FV (2026-12-28): EasyVoiceTtsService.kt, the record over voiceLoadLasting. 1 comment block, 5 comment
lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - which
failures will not end by waiting.

- AND THAT FAILURE WILL NOT END BY WAITING: the engine answered and has no data for the language, or lists voices and
  none installed for it (setLanguageFailed). An engine that is away - not ready, restoring, dead, or up and still
  loading its voices - leaves it false, so waiting is still worth something for those.
- Read with voiceLoadFailed, by failureIsLasting (SERVICE SLICE AU): FAIL_LOAD takes this flag, FAIL_SPEAK takes
  engineUpAndAnswering. An in-app voice that could not speak is not evidence about the language's engine, and AU says
  why.

SERVICE SLICE FW (2026-12-28): EasyVoiceTtsService.kt, the record over inAppWrappers. 1 comment block, 4 comment
lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - what the
utterance listener is built over when an in-app voice speaks.

- NO CLIENT, NEVER IN THE POOL: an in-app chunk is spoken through PiperEngine, so its wrapper carries tts null and is
  kept out of the engine pool entirely. Its name - the in-app engine's (Piper) - is what speakingPkg holds while it
  speaks, so every check the listener makes reads it as it reads an engine's and nothing in the listener needs an in-app
  branch.
- One per engine: the wrapper is keyed by that name, so a second chunk in the same voice reuses the same wrapper.

SERVICE SLICE FX (2026-12-28): EasyVoiceTtsService.kt, the record over a failed load's teardown. 1 comment block, 4
comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
when a failed load's engine is stopped and shut.

- NOT UNDER THE SENTENCE HE IS HEARING (owner via main, 2026-12-24). This is a load that failed, and the chunk in his ear
  belongs to this same engine: stopping and shutting it here cuts that chunk to fix a load for the NEXT one.
- So the decision is recorded now and the teardown waits: endSynthesis performs it when the sentence ends.

SERVICE SLICE FY (2026-12-28): EasyVoiceTtsService.kt, the record over the recorded default voice. 1 comment block, 4
comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
the one marshal a language's recorded default voice costs.

- THE ONE MARSHAL THIS COSTS, ONCE PER ENGINE AND LANGUAGE: ask the engine which voice its own answer chose, and keep
  the name.
- getVoice() reads the client's params and then the engine's list, so it is asked only when no name is recorded yet
  (recordedDefault null) - never on the speaking path, and never again for this language once the name is held.

SERVICE SLICE FZ (2026-12-28): EasyVoiceTtsService.kt, the record over the wrapper-locale test. 1 comment block, 5
comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
why the locale comparison runs even when the wrapper's locale is null.

- g0 RUNS THE COMPARISON UNCONDITIONALLY: the wrapper's locale can be null, and n.e(null) is "zxx" while n.d(null) is
  "". Skipping the whole test on null is not the same thing - a request whose own iso3 also resolves to "zxx" would match
  and AutoTTS would do nothing, where a null check falls through to setLanguage.

SERVICE SLICE GA (2026-12-28): EasyVoiceTtsService.kt, the record over a load in the middle of a split. 1 comment
block, 6 comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One
behaviour - why a stopped or flushed split loads no language.

- INTERRUPTED WHILE THE TEXT WAS BEING SPLIT (owner, 2026-11-04: "TTS ke pass text jaldi pahunch nahin raha"): this
  utterance will not speak - speakChunk's commit refuses it - and the reader's next one waits in AOSP's queue behind this
  thread.
- A language load here can be several binder calls (setLanguage on *Default is four), all of them in front of the next
  word. There is nothing to load for an utterance that will not speak, so the speak loop ends it at once.

SERVICE SLICE GB (2026-12-28): EasyVoiceTtsService.kt, the record over callbackId. 1 comment block, 7 comment lines
out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - the callback id
is built in one place.

- THE CALLBACK ID, IN ONE PLACE (2026-12-25). Four sites in onSynthesizeTextImpl built this string by hand - the ahead
  chunk, the ordinary chunk, the Piper chunk and the engine's speak - and the four were verified identical character for
  character before folding, retry suffix included: the utterance, the generation, the chunk, and "_r<retry>" only when a
  retry happened.
- The format is copied verbatim, so each listener still matches the id its own speaker declared. Four copies is how one
  of them gets changed and the other three stop matching their own listeners, which costs a chunk its end.

SERVICE SLICE GC (2026-12-28): EasyVoiceTtsService.kt, the record over the boost on the TTS entry point. 1 comment
block, 7 comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One
behaviour - where the boost sits relative to the guard.

- THE BOOST MOVED INSIDE THE GUARD (owner via main, 2026-12-24). It is a function call sitting on the TTS entry point,
  and it stood outside the try: a Throwable escaping there is the process dying with no voice, on the one method where
  that is least affordable (INVARIANTS #29).
- Moving it in changes nothing it does: the boost is a priority nudge for the synthesis thread that starts on the
  delegate call just below, and it still runs before the delegate, in the same order.
- WHAT IS STILL BEFORE THE GUARD, and why none of it can escape: mayAwaitEngine.set is a ThreadLocal write and
  synthesizingNow is a field write. Nothing else stands between the platform and the guard.

SERVICE SLICE GD (2026-12-28): EasyVoiceTtsService.kt, the record over the trace section on the entry point. 1 comment
block, 5 comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One
behaviour - why the traced section sits inside the guard.

- INSIDE THE GUARD, because nothing that can throw stands between the platform and this guard: Trace.beginSection is a
  framework call, and a Throwable there is a dead process and a screen reader with no voice.
- The first version of this put the beginSection before the try and the app's own invariant checker caught it on the
  push. THE BLOCK CITED INVARIANTS #27, WHICH IS AN ENGINE INIT OWNING ITS CLIENT - the rule it means is #29, nothing may
  escape a framework entry point on the speaking path, and the kept line cites that.

SERVICE SLICE GE (2026-12-28): EasyVoiceTtsService.kt, the record over languageDiffersFromParams. 1 comment block, 8
comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
when a request's language provably differs from the client's params.

- WHAT THE PARAMS ARE, in localeMatches' own comparison: the current voice's ISO3 language, ISO3 country and variant,
  which AOSP computed from that voice's locale with the same getISO3Language / getISO3Country calls - "" where those
  threw, and a candidate that throws answers false there, as "" never equals a requested code here.
- True only when the request's ISO3 language provably differs from the params' (which getLanguage() gives as ISO3). A
  locale that cannot answer counts as "not provably different", so the caller keeps the old read rather than moving a
  language on a guess.

SERVICE SLICE GF (2026-12-28): EasyVoiceTtsService.kt, the record over one rearmRestore pass. 1 comment block, 4
comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
what rearmRestore does to each engine in the pool in one pass.

- rearmRestore hands every engine's restore back, restores one without a client (-1) now, and marks one being restored
  (1) for one more try if that restore fails. An engine whose first start is still running (0) or that is ready (2) is
  left as it is: there is nothing to restore, and nothing of its own has failed.

SERVICE SLICE GG (2026-12-28): EasyVoiceTtsService.kt, the record over the segmenter's answer. 1 comment block, 4
comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
why preflightLanguage takes the type and language from the segmenter alone.

- languageForSegmentKind IS GONE: it applied the number/punctuation/emoji mode ints a second time, after buildMixChunks
  had already applied them exactly as c3.d0.t does. The resolved type and language now come straight from the segmenter,
  which is what AutoTTS reads.

SERVICE SLICE GH (2026-12-28): EasyVoiceTtsService.kt, the record over the aggregate's map. 1 comment block, 5 comment
lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - why the
per-language totals are a plain HashMap and what settles a tie.

- A PLAIN HashMap, AS clsCLD2.f USES: both best-so-far scans below replace only on a strict >, so an exact tie is
  settled by whichever entry entrySet() yields first, and that is HashMap's bucket order, not insertion order.
- Kotlin's HashMap is java.util.HashMap, so the same keys inserted in the same order iterate in the same sequence, which
  is what makes the answer reproducible at all.

SERVICE SLICE GI (2026-12-28): EasyVoiceTtsService.kt, the record over a processDirect record. 1 comment block, 6
comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
how forEachDetectedRun reads a record, and what a record without a crossing means.

- A processDirect record of type 0, 1 or 2 at flat[at], n fields: type / kind / lang / text, then (owner, 2026-10-01,
  one crossing per span) the chunk's fold and spans, exactly what nativeFoldAndDetect would answer for that text.
- A record without them - the empty chunk, which the core skips - is detected here as before: an empty text is one "un"
  span without the core, anything else one trip into it (fold and spans together).

SERVICE SLICE GJ (2026-12-28): EasyVoiceTtsService.kt, the record over detectLanguageAggregate. 1 comment block, 4
comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
how the aggregate language is chosen.

- AutoTTS 5.7.7.26 clsCLD2.f, in our own code: ask for every span the detector can see, add up how much text each
  language covers, and take the biggest - except that a real language beats "un" even when "un" covers more, which is
  what the two separate best-so-far candidates below are for.

SERVICE SLICE GK (2026-12-28): EasyVoiceTtsService.kt, the record over appChunkVoices. 1 comment block, 4 comment
lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - the voice
each chunk of an app's utterance is spoken with, and why the speak thread reads it without a lock.

- THE CHUNKS SPOKEN WITH AN APP'S VOICE, AND THAT VOICE: its rate, volume and pitch are read from it live, as a
  language's are read from its LangEntry, so a change on the app's voice screen reaches the next chunk.
- Filled before the chunks are queued and never changed after, so the speak thread reads it without a lock.

SERVICE SLICE GM (2026-12-28): EasyVoiceTtsService.kt, the record over the marker strip. 1 comment block, 4 comment
lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - what is
left of the core's log marker now that wantLog is false.

- THE MARKER AND ITS LINES ARE GONE WITH wantLog (2026-12-25). The core appends its own log text after a \u0001 marker
  only when wantLog is true, and it is false now, so a line that printed those would never print.
- What is kept is the strip: the answer is the text before a marker if one is ever there.

SERVICE SLICE GO (2026-12-28): EasyVoiceTtsService.kt, the record over the misspelt log lines. 1 comment block, 4
comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
why two log lines keep AutoTTS's own spelling of "Language".

- 5.7.7.26 fixed AutoTTS's "Languge" typo at seven of its nine sites and left it at two: the mix preflight's
  language-is-not-supported line and the auto/Google one. Those two are these two, and the misspelling is kept so a log
  search that follows AutoTTS's own text still finds them.

SERVICE SLICE GQ (2026-12-28): EasyVoiceTtsService.kt, the record over a language the app in front has its own voice
for. 1 comment block, 4 comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the
tip. One behaviour - how such a language's chunks are set up.

- A LANGUAGE THE APP IN FRONT HAS ITS OWN VOICE FOR IS READ WITH IT: the chunk carries the app's engine, voice and
  variant (the same forced load the Test button uses), and its rate, volume and pitch come from the app's voice
  (appChunkVoices, SERVICE SLICE GK). The language is the one speakChunk speaks it as.

SERVICE SLICE GR (2026-12-28): EasyVoiceTtsService.kt, the record over a restore handed back when an engine spoke. 1
comment block, 4 comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip.
One behaviour - what a real speak says about an engine's episode.

- THE ENGINE REALLY SPOKE, SO ITS EPISODE IS OVER and its one restore is handed back: an event that means exactly "it
  worked", instead of a "healthy for N seconds" clock.
- True whichever utterance it belongs to, so it is not gated on the utterance.

SERVICE SLICE GS (2026-12-28): EasyVoiceTtsService.kt, the record over a chunk the engine could not say. 1 comment
block, 5 comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One
behaviour - which failures are handed to another engine and where the hand-over is posted.

- THE ENGINE COULD NOT SAY THIS CHUNK. Unless the failure is not the engine's - ERROR_OUTPUT (-5) is the audio device and
  ERROR_INVALID_REQUEST (-8) the request itself, and another engine would fail both the same way - the chunk goes to
  another engine.
- The hand-over is posted off this binder callback, because that may build a client.

SERVICE SLICE GT (2026-12-28): EasyVoiceTtsService.kt, the record over a hand-over after the direct path has spoken. 1
comment block, 6 comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip.
One behaviour - why a chunk whose sound already reached the client is not spoken again elsewhere.

- THE SOUND IS ALREADY IN THE CLIENT'S OWN QUEUE (the direct path): another engine speaking this chunk again would play
  over the end of it, so the utterance is ended instead, which is what this does anyway when no backup is left.
- Before the first piece the callback has not been started, so a hand-over is as safe as it ever was.

SERVICE SLICE GU (2026-12-28): EasyVoiceTtsService.kt, the record over a late failure from an earlier utterance. 1
comment block, 7 comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip.
One behaviour - why a failure is only acted on while its utterance is still the current one.

- ONLY WHILE THIS IS STILL THE UTTERANCE (owner, 2026-11-04). A chunk the interrupt did not stop in time can fail after
  the reader's next utterance has begun - on another engine, whose client this listener does not hear - and endSynthesis
  sets flags every utterance shares: the new one ended at once, its text cut.
- Its own callback is finished either way.

SERVICE SLICE GW (2026-12-28): EasyVoiceTtsService.kt, the record over the branch that ends without speaking. 1 comment
block, 4 comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One
behaviour - why this branch releases the parked thread itself.

- SAME HOLE AS THE TWO GUARDS ABOVE: this branch ends the utterance without speaking, so the parked synthesis thread has
  to be released here too (releaseWaitWithoutSpeaking, before the error line). Its sibling branch, the auto/Google one
  just below, always did.

SERVICE SLICE GX (2026-12-28): EasyVoiceTtsService.kt, the record over when an app-voice chunk may go ahead. 1 comment
block, 4 comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One
behaviour - the gate a chunk with an app's own voice passes before it is spoken ahead.

- A CHUNK WITH AN APP'S OWN VOICE GOES AHEAD ONLY WHEN THAT VOICE IS THE LOAD THE PREFETCH MADE (prefetchAppVoice), as a
  language's chunk goes only when its language is. The checks of engineIndex below then hold for both.

SERVICE SLICE GY (2026-12-28): EasyVoiceTtsService.kt, the record over the commit on the ahead path. 1 comment block, 4
comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
what an interrupt before and after the commit does to the chunk.

- THE COMMIT, as speakChunk's (owner, 2026-11-04). An interrupt before it: the chunk is taken back unspoken. After it:
  onStop stops this engine (speakingPkg is it), and if that stop ran before the add landed, the check after the add stops
  it again.

SERVICE SLICE GZ (2026-12-28): EasyVoiceTtsService.kt, the record over the collapsed finish block. 1 comment block, 4
comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
why four cases share one block here.

- WAS FOUR LINES WITH TWO EARLY RETURNS, identical in all four cases - null callback, not started, already finished, and
  started-and-unfinished - because the block ends in `return` either way, so the guards' only effect was the done() call.

SERVICE SLICE HA (2026-12-28): EasyVoiceTtsService.kt, the record over the moderate trim level. 1 comment block, 4
comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
why the running-moderate release is scoped to API 34 and up.

- MODERATE IS A 34+ LEVEL HERE (2026-12-23): it is the lowest of the running levels and so arrives far more often than
  RUNNING_CRITICAL did, and an API 24-33 phone was never missing the old ones. Scoping it keeps the promise above - an
  older phone releases the voice exactly where it used to.

SERVICE SLICE HC (2026-12-28): EasyVoiceTtsService.kt, the record over setReadingSettings' two arrays. 1 comment block,
6 comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
the positional contract of the settings the core holds.

- THE SEGMENTER'S SETTINGS, HELD BY THE CORE UNTIL THE NEXT CALL (owner, 2026-11-20). codes = latinFallback,
  nonLatinFallback, mode, numberSpecific, punctuationSpecific, emojiSpecific, neutralDefault; values = numberMode,
  punctuationMode, emojiMode, punctuationInFlow, smartNumber, smartNumberGroupSize, neutralType, disableAdvancedDetection,
  detect, singleStops (booleans 0/1).
- The order is the JNI contract: both arrays are positional, so a new setting goes on the end of its own array and
  nowhere else.

SERVICE SLICE HD (2026-12-28): EasyVoiceTtsService.kt, the record over the native detector entry points. 1 comment
block, 6 comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One
behaviour - why three native functions are no longer declared to the app.

- processDirect, nativeFoldAndDetect AND detectWindowOrSpans ARE NO LONGER DECLARED HERE (2026-12-25). The app reads
  through PortDirect, in Kotlin, and naming the native entry points was the last thing that made the C++ the app's
  detector.
- The C++ bodies are still compiled, because eight harnesses in tools/verify link those three symbols by name - deleting
  them is its own change, with the retirement of those harnesses in it. Nothing below this line calls them.

SERVICE SLICE HG (2026-12-28): EasyVoiceTtsService.kt, the record over dualLoadLang. 1 comment block, 7 comment lines
out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - one mapping from a
chunk's type code to the language a dual-mode chunk loads.

- THE LANGUAGE A DUAL-MODE CHUNK LOADS, BY ITS TYPE CODE (J-29, 2026-12-23). The mapping was written out at three places
  in the speaking path - the prefetch, the queue-ahead and onDone's own advance - with "the same three branches" beside
  two of them.
- Three copies of one rule is how the rule drifts, and a drift here loads the wrong language before the chunk that needs
  it. One function; the callers keep their own comments about WHEN the load runs, which is what actually differs.

SERVICE SLICE HH (2026-12-28): EasyVoiceTtsService.kt, the record over a span's language. 1 comment block, 7 comment
lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - converting
a LocaleSpan's language before the language list is asked about it.

- THE SPAN'S LANGUAGE, AS THE LIST KEYS IT (2026-11-11). A LocaleSpan names its language with the locale's two-letter
  code ("hi"); the language list, the engines and appRoutedLangs are keyed by three ("hin").
- The check compared the two-letter code with that list (AutoTTS's Q(e0.b()) does the same), so it never matched and
  every span was read in the auto-mode language, whatever it said.

SERVICE SLICE HI (2026-12-28): EasyVoiceTtsService.kt, the record over setUpAlternative's write. 1 comment block, 5
comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
what an alternative engine is stored as, and when the next utterance sees it.

- THE SAME WRITE THE VOICE SETUP SCREEN MAKES when a voice is picked there: "<iso3>" = "<pkg>#<locale>", and the variant
  back to the engine's default, because a variant name belongs to the engine it came from.
- The in-memory entry is updated under the list monitor (this -> languages, the order onLoadLanguage already uses), so
  the very next utterance routes to it.

SERVICE SLICE HJ (2026-12-28): EasyVoiceTtsService.kt, the record over the detector's log switch. 1 comment block, 4
comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
why wantLog is passed as false to the native windowed call.

- wantLog IS FALSE (2026-12-25). It is the native detector's own switch, and asking for it would let the logging setting
  change what the detector RETURNS - the one thing this restore must not do.
- False is exactly what the app passed before the restore, so a logged run stays the same program as a shipped one.

SERVICE SLICE HK (2026-12-28): EasyVoiceTtsService.kt, the record over forEachRecord. 1 comment block, 7 comment lines
out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - how a
processDirect answer is walked, and why it is walked in place.

- processDirect's ANSWER, ONE RECORD AT A TIME: each record is the number of fields that follow, then the fields (type,
  kind, lang, text and, for a detected chunk, its fold and spans). A count that runs past the end ends the walk rather
  than reading what is not there.
- READ IN PLACE (owner, 2026-10-07, item 5): the block gets the record's first field and its field count, so no list,
  view or run object is made per record or per span - the answer is walked by index, once.

SERVICE SLICE HL (2026-12-28): EasyVoiceTtsService.kt, the record over forEachRun. 1 comment block, 7 comment lines
out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - one reader for
the two shapes a fold-and-detect answer arrives in.

- THE RUNS OF A FOLD-AND-DETECT ANSWER: flat[first] is the folded text, lang / latin / text triples follow up to end.
  One reader for both carriers - nativeFoldAndDetect's array and a processDirect record - so the two cannot read the same
  answer two ways.
- sameAs (processDirect records only, owner 2026-10-01): the core sends the fold, and a span covering the whole fold, as
  "" there, because both are the record's own text; a real fold or span text is never empty.

SERVICE SLICE HM (2026-12-28): EasyVoiceTtsService.kt, the record over the order of the startup work. 1 comment block,
8 comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
why buildEngineList runs after the languages, the mode and the built-in engine.

- AFTER THE LANGUAGES, THE MODE AND THE BUILT-IN ENGINE (2026-11-21). buildEngineList puts the phone language's engine
  first (engineFor(the device language, the mode)) and falls back to the built-in engine when nothing is stored; it ran
  first, so in a fresh process the language list was still empty, modeInt was 0 and EngineFinder.attach had not run.
- No engine was put first, and engine_0 - whatever the scan stored first, used or not - was started in the first wave as
  "the phone language's engine" (usedEnginePkgs).

SERVICE SLICE HN (2026-12-28): EasyVoiceTtsService.kt, the record over the two settings readers. 1 comment block, 5
comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
why the Kotlin detector and the native fallback are fed from one place.

- THE SAME VALUES GO TO BOTH (2026-12-25). The Kotlin detector reads EngineSettings; the native path, still linked and
  the fallback, reads its own copy through setReadingSettings.
- Feeding both from one place is what makes the next commit a change of READER rather than of behaviour, and what lets
  the fallback answer with the settings the ported path was given.

SERVICE SLICE HQ (2026-12-28): EasyVoiceTtsService.kt, the record over piperAheadGeneration. 1 comment block, 4 comment
lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - what the
field holds and who reads it.

- THE UTTERANCE (ITS GENERATION) THAT HAS A PIPER CHUNK QUEUED AHEAD OF ITS TURN - behind a chunk of any engine, which
  speakingPkg names (2026-12-08, queuePiperAhead). It is written under syncLock with the commit and read by onStop in the
  same monitor, so an interrupt stops Piper as well as the engine that was speaking.

SERVICE SLICE HS (2026-12-28): EasyVoiceTtsService.kt, the record over foldAndDetect's answer. 1 comment block, 7
comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
what the detector's array holds, and what a throw from it leaves behind.

- nativeFoldAndDetect: element 0 is the folded text, the triples follow. It is the only route to the span detector (owner,
  2026-09-30: no second path).
- If it throws, the text goes on unfolded as ONE "un" span, so the caller reads it in the preferred language (Latin when
  its first code point is Latin/Common/Inherited, as the detector's script-0 rule does). Answering the folded text alone -
  the first version - gave the mix and multilingual loops no span at all, and that chunk was never spoken.

SERVICE SLICE HU (2026-12-28): EasyVoiceTtsService.kt, the record over a death during the utterance. 1 comment block, 5
comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
where a death that arrives mid-utterance is handled.

- THE ENGINE'S PROCESS DIED WHILE THIS UTTERANCE HELD IT. It runs on the speak thread with every other step of this
  utterance (they share currentPair, the queue and the chunk queued ahead, none of which is locked), so the answer is
  always "handled here".
- When no other engine can take the chunk, the wait is released here, as onEngineProcessGone did.

SERVICE SLICE HV (2026-12-28): EasyVoiceTtsService.kt, the record over makeListener. 1 comment block, 5 comment lines
out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - why the listener
is a function with those two parameters.

- ONE CHUNK'S LISTENER. It used to be built inline in speakChunk; it is a function because the chunk queued AHEAD needs
  the very same listener, built the very same way. `mine` is that ahead chunk, or null.
- `appVoice` is the app's voice the chunk is spoken with, or null: an app's language has its OWN Backup TTS switch (see
  handOver).

SERVICE SLICE HW (2026-12-28): EasyVoiceTtsService.kt, the record over the posted step's generation check. 1 comment
block, 6 comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One
behaviour - why the generation is compared here and not only the id.

- POSTED WHILE THIS UTTERANCE WAS LIVE. It runs on the speak thread, which is neither the synthesis thread nor the binder
  thread, so an interrupt in between means it arrives after the utterance ended and the next one has already refilled
  chunkQueue.
- The id check above cannot see that: the id was true when we posted, which is why the generation is compared here too
  (INVARIANTS #26).

SERVICE SLICE HY (2026-12-28): EasyVoiceTtsService.kt, the record over what the core holds. 1 comment block, 9 comment
lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - the
per-utterance push is skipped when the core already holds the same sets.

- WHAT THE CORE HOLDS NOW (owner, 2026-10-01: "jab badle tabhi bhejo"). The per-utterance push marshalled both arrays
  across JNI and rebuilt two unordered_sets in C++ every time, though the language list changes only when a settings
  screen rebuilds it.
- Compared as SETS: the core stores them as unordered_sets, so order cannot change what it holds, and enabledIso2 is one
  HashSet refilled in place whose iteration order may move. A push that throws is not remembered, so the next utterance
  tries again; pushLanguageSets (= s0) always sends, as AutoTTS's s0 does, and records what it sent.

SERVICE SLICE IA (2026-12-28): EasyVoiceTtsService.kt, the record over wedged. 1 comment block, 5 comment lines out, 1
in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - what the failed-build
count now means, and what it no longer does.

- `wedged` IS A DESCRIPTION NOW, NOT A REFUSAL (owner, 2026-12-24). Three clients that could not answer is evidence that
  the engine is COLD, and cold is the one state where the rebuild has to keep being asked for, so it refuses nothing any
  more (the guard that once read it is gone).
- It is still counted, still logged, and cleared by a sound (onStart).

SERVICE SLICE IB (2026-12-28): EasyVoiceTtsService.kt, the record over a client that spoke nothing. 1 comment block, 6
comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
which evidence makes a client stale, and what stops the refresh becoming a storm.

- A SENTENCE THAT DID NOT SPEAK IS THE PLAINEST EVIDENCE OF A STALE CLIENT (owner, 2026-12-23: "whatever happens ... the
  client should restore again, meaning refresh again"; and his phone: "Hindi does not read at all").
- This used to answer "kept" - a client that still lists voices was believed - so a client that answered every call and
  spoke nothing was never refreshed, and no ask ever happened. It refreshes now. The coalescing in restoreEngine
  (restoring, restoreWanted) is what stops a storm: one refresh per client at a time, and the utterance that failed is
  handed on as before.

SERVICE SLICE IC (2026-12-28): EasyVoiceTtsService.kt, the record over RunLangMemo. 1 comment block, 8 comment lines
out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - what a detected
run's language costs once it is memoised.

- A DETECTED RUN'S FINAL ISO3, as the mix and multilingual loops add it: iso3OfCode(languageForDetectedRun(...)). The
  answer depends only on the run's language and latin flag within one utterance, so with a memo it is worked out once per
  (language, latin) instead of once per run - each time an ISO conversion and a walk of the language list (owner,
  2026-10-01).
- While logging is on the callers pass no memo, so the log keeps every getEngine4Language block it had. One map per latin
  flag (owner, 2026-10-07): the key is the language itself, no string is joined.

SERVICE SLICE ID (2026-12-28): EasyVoiceTtsService.kt, the record over the ahead Piper chunk being spoken. 1 comment
block, 6 comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One
behaviour - the commit the ahead chunk passes before it is heard.

- A PIPER CHUNK QUEUED AHEAD BECOMES THE ONE SPOKEN: the same commit as speakChunk's Piper branch - still this utterance,
  and speakingPkg names Piper, so an interrupt from here on stops it - and then it may be heard (startHeld).
- Before a failure it held is handed over too: the hand-over looks at speakingPkg.

SERVICE SLICE IE (2026-12-28): EasyVoiceTtsService.kt, the record over waiting for an app's engine. 1 comment block, 4
comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
who waits for the app's engine after a cold start, and who does not.

- After a cold start the app's engine may still be starting, as a language's may: it is waited for the same way
  (awaitEngineStarting).
- The Test (bypassed) never waits here: Voice setup has already waited for its engine on its own screen (2026-12-11).

SERVICE SLICE IF (2026-12-28): EasyVoiceTtsService.kt, the record over preloadInAppVoices. 1 comment block, 5 comment
lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - what is
loaded at startup, and where the work runs.

- THE PIPER VOICES THE LANGUAGE LIST USES, LOADED AS THE SERVICE STARTS (owner, 2026-11-25): a model takes a second or
  two to load, and the first utterance after a reboot or a kill should not wait for it.
- At most PiperEngine.KEEP_LOADED, the order the list has them in, on PiperEngine's own thread; the list is read here, the
  voices on the phone off this thread.

SERVICE SLICE IG (2026-12-28): EasyVoiceTtsService.kt, the record over perAppVoiceFlag. 1 comment block, 8 comment
lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - the one
condition under which an app's voice is used at all.

- PER-APP VOICE (owner, 2026-11-10). When the master switch is ON and the app in front has languages set up for it,
  those languages are read with THE APP'S voice for each (engine, voice, variant, speed, volume, pitch).
- Every language not set up for the app, every app with nothing set up - and the whole service when the switch is OFF or
  Usage Access is not granted - behaves exactly as before: a pure override, never a change to the normal path. The map is
  replaced whole, never changed in place, like backupLangs (LangStore's per-app functions are its only writers).

SERVICE SLICE IH (2026-12-28): EasyVoiceTtsService.kt, the record over an engine the scan has just added. 1 comment
block, 7 comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One
behaviour - why nothing is restored through the system at that point.

- NO RESTORE THROUGH THE SYSTEM HERE (owner, 2026-11-19: "system se jo ... scanning ke time per vah Nahin Rakhna hai").
  Nothing is asked for an engine the scan has just added: the client the pool builds for it IS the ask.
- The events that restore it afterwards are a language that needs it, its package changing, and Easy Voice being chosen
  in the settings.

SERVICE SLICE II (2026-12-28): EasyVoiceTtsService.kt, the record over refreshEnabledLangs. 1 comment block, 8 comment
lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - why only
the detect sets are pushed per utterance and never the hints.

- PER UTTERANCE, DETECT SETS ONLY - pushing the hints from here was a regression: LangStore.languages is a shared static
  that the settings screens rebuilt then, and not always whole (a two-entry Dual list, an enabled-only list), so
  re-deriving the hints on every utterance let a visit to the Configuration tab leave CLD2 hinting at two languages for
  the rest of the process.
- Since 2026-11-20 it is one list, built only when its inputs change (LangStore.ensureList), and the rule stands. AutoTTS
  rebuilds its hint set (c3.n.f) only inside s0(), which it never calls from onSynthesizeText.

SERVICE SLICE IK (2026-12-28): EasyVoiceTtsService.kt, the record over routedNow. 1 comment block, 8 comment lines out,
1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - the set of languages
the app in front reads with its own voice, and when it counts as unchanged.

- EVERY LANGUAGE THE APP READS WITH ITS OWN VOICE NOW, routed as the app's and handed to the detector for this utterance.
  Nothing at all when there is no app setup: applyAppLanguages returns at once unless an earlier utterance left an app's
  languages in the detector.
- The same set as the last utterance's is kept AS THE SAME OBJECT, which is how applyAppLanguages knows nothing changed
  (owner, 2026-11-20). Each language is still decided afresh above: an engine can go away at any moment, and that decision
  is the only way to notice it.

SERVICE SLICE IL (2026-12-28): EasyVoiceTtsService.kt, the record over the hand-over's backup gate. 1 comment block, 8
comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
whose backup switch decides whether a failed chunk is retried elsewhere.

- SWITCH OFF: straight to endSynthesis on this thread, which is exactly what onError did before the hand-over existed.
- THE SWITCH IS THE CHUNK'S OWN (2026-11-11). A chunk spoken with an app's voice asked the MAIN language's switch here, so
  an app with Backup TTS on (and the main one off) ended at the engine's error instead of being retried elsewhere -
  retryChunkElsewhere, which this gate guards, reads the app's switch. Read live, as backupFor is.

SERVICE SLICE IM (2026-12-28): EasyVoiceTtsService.kt, the record over the app voice loaded ahead. 1 comment block, 5
comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
which load the chunk at the head of the queue may use.

- ITS APP VOICE ALREADY LOADED while the chunk before was heard (prefetchAppVoice) - that load is this one, and engineIndex
  is where it put it, as loadOrPrefetched uses a language's prefetch.
- The mark is for the chunk at the head of the queue, so whatever was taken it is spent now.

SERVICE SLICE IN (2026-12-28): EasyVoiceTtsService.kt, the record over the recall's log line. 1 comment block, 4 comment
lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - why that
line is written at INFO.

- AT INFO, SO A FIELD REPORT CAN BE SETTLED FROM LOGCAT (owner, 2026-12-23: "engines stop binding after an update"). This
  is the one event that answers whether the recall ran and why.
- At debug it reached the log file only when logging was switched on, and never logcat at all. One line, nothing else.

SERVICE SLICE IO (2026-12-28): EasyVoiceTtsService.kt, the record over the package receiver. 1 comment block, 5 comment
lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - who owns
the package broadcast, and how the service's half reaches it.

- ONE RECEIVER FOR THE PROCESS, BOTH JOBS ON IT (2026-12-24). This class used to register a receiver of its own for the
  same four package actions plus the voice-data one: one broadcast delivered twice while the service ran, and this half of
  it missing entirely while it did not.
- EngineFinder's receiver lives as long as the process, so it hands this half here, through the running instance.

SERVICE SLICE IP (2026-12-28): EasyVoiceTtsService.kt, the record over an engine that lists no voices. 1 comment block, 5
comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - what
is done when an engine answers with an empty voice list, and what is not.

- SAID PLAINLY, BECAUSE IT IS THE ONLY THING THAT WORKS (owner, 2026-12-24: "force stop karta hun to Google mar jata hai
  ... chalna shuru ho jata hai"). An engine that answers with an empty voice list is stuck INSIDE ITS OWN PROCESS, and
  nothing this app can call repairs that: the process has to go.
- Telling him beats silence, and it is not an engine switch - the words for this language end here, with a reason on
  screen.

SERVICE SLICE IQ (2026-12-28): EasyVoiceTtsService.kt, the record over the foreground read. 1 comment block, 4 comment
lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - which
source says whether this service is in the foreground.

- THE FLAG, NOT isForegroundActive(): with the switch OFF (the default) that asked the notification service over binder on
  EVERY utterance (owner, 2026-09-30: "bulane mein der"). Only this service starts its foreground state and a new instance
  starts without it, so the flag alone is exact.
- ServiceCompat.stopForeground with STOP_FOREGROUND_REMOVE, the value 1 this once passed by hand.

SERVICE SLICE IS (2026-12-28): EasyVoiceTtsService.kt, the record over a stop that belongs to this utterance. 1 comment
block, 4 comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One
behaviour - what happens when the stop that ended the wait is this utterance's own.

- THIS UTTERANCE'S STOP, NOT THE UTTERANCE BEFORE'S: it must not be spoken. It ends here, before any engine has the text,
  with the flags set and the parked synthesis thread released so the reader's next utterance is not held behind it.
- And with a line at INFO, which logcat carries and the log file carries, because the reason this took a whole evening to
  find is that the drop left no line a person could see.

SERVICE SLICE IX (2026-12-28): EasyVoiceTtsService.kt, the record over appLoaded. 1 comment block, 5 comment lines out,
1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - why an app's load does
not count as the language's first load.

- The last change to the client's voice was an APP's load (its own voice or its Test), named or the engine's default.
- "Use dedicated engines" keeps whatever a language loaded first; a voice an app put on the engine is not that, so the
  language's own voice is loaded back first and then kept again.

SERVICE SLICE IY (2026-12-28): EasyVoiceTtsService.kt, the record over an engine that lists no voices. 1 comment block, 5
comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - what
a cold engine's answer means for the client we hold.

- COLD, SO THE SAME ACTION setLanguageFailed TAKES (owner, 2026-12-24: one rule, applied everywhere). An engine that lists
  no voices has not answered, and the answer to a cold engine is to let go of the client we hold so the system can build it
  fresh - not to keep it, and not to restore over the connection we never dropped.
- releaseHeldEngine defers itself when this engine is holding the sentence he is hearing, and the deferred release is
  performed by endSynthesis.

SERVICE SLICE JF (2026-12-28): EasyVoiceTtsService.kt, the record over the refusal test. 1 comment block, 7 comment
lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - how often
the engine's voice set is read to test a language.

- ASKED ONCE, NOT ON EVERY CHUNK (2026-09-23). The test below reads the engine's WHOLE voice set across a binder -
  hundreds of Voice objects on Google TTS - and a language the engine refuses fails here on every chunk of it.
- -1 needs no test at all (it is only ever the engine's own answer, above); and a refusal already found to come from a
  live client is the same answer from the same client until that client is replaced or its process dies, both of which
  clear refusedLocale.

SERVICE SLICE KN (2026-12-28): EngineFinder.kt, the record over the package table. 1 comment block, 13 comment lines out,
2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - how an engine is named,
and which context the naming uses.

- NO PACKAGE NAME IS WRITTEN IN THIS APP (owner, 2026-09-24: "kisi bhi TTS ka package name likhane ki jarurat nahin ...
  package name change hote rahte hain ... pura system sahi uthao"). The table of forty engine packages that sat here
  (AutoTTS's c3.v) is gone: an engine is named by Android's own label for its TTS service, and a package that is not
  installed at all is named from the package itself (friendlyName). "Which engine is ours" and "which engine is the phone's
  built-in one" are asked of the system too (isSelfEngine, builtInEngine).
- THE APPLICATION CONTEXT, for the two questions that need the package manager from places that have no Context
  (LangStore.engineFor runs on binder threads). The APPLICATION context only - never an Activity or the Service, which is
  what the 2026-09-10 appCtx leak held.

SERVICE SLICE KO (2026-12-28): EngineFinder.kt, the record over attach. 1 comment block, 9 comment lines out, 1 in, no code
line touched: stripped of comments the file is identical to the tip. One behaviour - how often the engine list is asked of
the package manager.

- ASKED ONCE, NOT ON EVERY SCREEN (owner, 2026-10-01). Every screen's onCreate, the service's onCreate and loadMode all came
  through here, and each re-asked the package manager three times for every engine AND loaded every engine's label -
  another app's resources, on the main thread - although nothing about the engines had changed.
- The answer can only change when a package changes, and this object's own package receiver refreshes it then for as long
  as the process lives (2026-11-19: a scan no longer asks again), so attach asks only the first time in this process.

SERVICE SLICE KP (2026-12-28): EngineFinder.kt, the record over builtInEngineKnown. 1 comment block, 5 comment lines out, 1
in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - telling an unanswerable
question from an answered one.

- WAS THE QUESTION ANSWERABLE AT ALL (J-51, 2026-12-23). builtInEngine is empty for two different reasons and only one of
  them is an answer: the query was answered and this phone has no engine, or the package manager could not be asked.
- A caller about to ACT on the empty field - LangStore.loadMode changes the stored mode with it - has to be able to tell
  them apart.

SERVICE SLICE KQ (2026-12-28): EngineFinder.kt, the record over engineLabel. 1 comment block, 9 comment lines out, 1 in, no
code line touched: stripped of comments the file is identical to the tip. One behaviour - which name an engine is given.

- THE ENGINE'S OWN NAME, AS ANDROID GIVES IT (2026-09-24). The scan has always names every engine with
  resolveInfo.loadLabel - the label of the engine's TTS service, the same name Android's own TTS settings list it under.
- Before this, the Voice setup screen named an engine one way and the Configuration list another, and an engine newer than
  the old table got a name built from its package. This answers what Android answers: the last scan's label, else the
  installed service's own label (cached; a label changes only with an update), and for a package that is not installed at
  all - an imported configuration can name one - a name built from the package itself.

SERVICE SLICE KR (2026-12-28): EngineFinder.kt, the record over scanLabels. 1 comment block, 5 comment lines out, 1 in, no
code line touched: stripped of comments the file is identical to the tip. One behaviour - how the last scan's label is
looked up.

- The last scan's label for a package: the FIRST voice of that package in lastScanVoices, as `firstOrNull { it.pkg == pkg }`
  gave it - but looked up in a map built once per scan result, instead of walking every scanned voice for every row of the
  Configuration list on every recomposition (owner, 2026-10-01). A new scan result is a new list, which rebuilds it.

SERVICE SLICE KS (2026-12-28): EngineFinder.kt, the record over the unknown-name row. 1 comment block, 4 comment lines out,
1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - what the row says when
an engine's name is unknown.

- NOT A NAME DERIVED FROM THE PACKAGE (J-55, 2026-12-24). friendlyName() turned "com.foo.tts" into "Foo Tts" and the row
  drew it as the engine's own name, so a reader heard a name the engine never called itself.
- The row now says the name is unknown and names the package, which is the one fact here.

SERVICE SLICE KT (2026-12-28): EngineFinder.kt, the record over forget. 1 comment block, 5 comment lines out, 1 in, no code
line touched: stripped of comments the file is identical to the tip. One behaviour - when the name and "is it ours" caches
are dropped.

- A PACKAGE THAT CHANGED IS ASKED AGAIN (2026-09-24). Both caches were kept for the life of the process: an engine updated
  to a new label kept its old name, and a package removed and installed again signed by someone else kept its old "is it
  ours" answer.
- The service's package receiver calls this on every add, replace, change and removal.

SERVICE SLICE KV (2026-12-28): EngineFinder.kt, the record over queryEngines. 1 comment block, 6 comment lines out, 1 in, no
code line touched: stripped of comments the file is identical to the tip. One behaviour - the two special values of the
query's answer.

- Null only when the package manager could not be asked at all (the query threw), which callers that would otherwise MOVE a
  configuration read as "unknown", never as "not installed".
- withLabels = false leaves `label` empty: loadLabel opens the ENGINE's own resources, which is the slow part of this
  question, and only callers that show a name need it.

SERVICE SLICE KX (2026-12-28): EngineFinder.kt, the record over FrameworkEngines. 1 comment block, 8 comment lines out, 1
in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - how the framework's own
engine answers are read.

- THE FRAMEWORK'S OWN ANSWERS, PUBLIC SINCE API 14 (owner via main, 2026-12-23). getEngines() and getDefaultEngine() are
  INSTANCE methods of TextToSpeech, not statics - asking them as TextToSpeech.getEngines() does not compile, which is why
  these go through one instance.
- The instance is constructed with OUR OWN package, so the connection its constructor opens is to us and no other engine's
  process is started; both calls read TtsEngines on the context and do not wait for that connection. Neither binds or wakes
  another app the way getVoices/synthesize can, which is why they may run where the scan runs.
- getEngines() is filtered by package visibility under our uid, so it can only ever be a SUBSET of installedEngines():
  never present it as more.

SERVICE SLICE KY (2026-12-28): EngineFinder.kt, the record over engineCalls. 1 comment block, 22 comment lines out, 1 in, no
code line touched: stripped of comments the file is identical to the tip. One behaviour - where every blocking call into
another engine runs, and which dispatcher it runs on.

- EVERY CALL INTO ANOTHER ENGINE THAT CAN BLOCK RUNS HERE, NOT ON THE MAIN THREAD (2026-09-24). getVoices,
  isLanguageAvailable, setLanguage and synthesizeToFile are binder calls into the engine's own process and wait for its
  answer; an engine that is wedged answers never. On the main thread that froze the screen - and the 30 s timeout meant to
  give up on such an engine runs on that same thread, so it could not fire: "Easy Voice isn't responding". shutdown() takes
  the same lock those calls hold (TextToSpeech.mStartLock), so it goes here too.
- kotlinx.coroutines' IO dispatcher (owner, 2026-10-07: the library's pool, not one of ours): made for blocking calls, it
  grows a thread per waiting call, so an engine that never answers keeps only its own thread and every other engine is
  still read - what the hand-made cached pool did.
- ITS OWN ELASTIC VIEW, NOT Dispatchers.IO ITSELF (2026-10-08). Plain IO is capped at 64 threads SHARED with everything on
  it, and DataStore runs its file work there too: engines that never answer would hold IO threads and could starve the
  settings read the TTS service waits for. A view from Dispatchers.IO.limitedParallelism is NOT counted against IO's 64,
  and a parallelism at or above the scheduler's maximum returns the unlimited IO scheduler under the given name (read in
  kotlinx-coroutines 1.11.0, UnlimitedIoScheduler.limitedParallelism).

SERVICE SLICE KZ (2026-12-28): EngineFinder.kt, the record over friendlyName. 1 comment block, 4 comment lines out, 1 in, no
code line touched: stripped of comments the file is identical to the tip. One behaviour - the name built from a package.

- A name for an engine with no label of its own, from its package: each part capitalised, joined by spaces, a leading
  com/org/net/io/ru/jp left out.
- Kotlin's own joinToString and replaceFirstChar (2026-12-16; it was a StringBuilder loop of ours - the same names for
  1,000,000 inputs).

SERVICE SLICE LA (2026-12-28): EngineFinder.kt, the record over the scan's state. 1 comment block, 10 comment lines out, 1
in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - what belongs to one scan
and what the running flag means.

- THE SCAN'S STATE IS PER SCAN, NOT SHARED (owner, 2026-09-09: "double triple baar jab bhi application open karte hain to 2
  3 4 5 6 7"): its index, failed lists, dedupe map and clients are runScan's own locals. Two scans used to run at once over
  shared fields and supersede each other by a generation number; since 2026-11-19 only one ever runs (scanIfOwed), so
  there is nothing left to supersede.
- A scan is walking the engines, or has read them and its result waits to be applied (runScan's finalize). No scan starts
  while one is: scanIfOwed is asked again when it ends. Set when a scan starts, cleared when its result is applied.

SERVICE SLICE LB (2026-12-28): EngineFinder.kt, the record over changeSeq and coveredSeq. 1 comment block, 8 comment lines
out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - how the app knows a
scan is still owed.

- WHAT A SCAN STILL OWES (owner, 2026-10-01: "scanning ... background aur foreground mein ... chhote mote gap"). Every change
  that needs the engines read again - the process starting, a TTS engine installed, updated or removed - takes the next
  number; a scan covers every change numbered up to the value it saw when it started.
- So a scan is owed exactly while changeSeq > coveredSeq, whoever's scan it is (the main screen's or the service's). It
  starts at 1 with nothing covered: the process starting is the first change, and the first scan to finish in it covers it.

SERVICE SLICE LD (2026-12-28): EngineFinder.kt, the record over engineChanged. 1 comment block, 4 comment lines out, 1 in, no
code line touched: stripped of comments the file is identical to the tip. One behaviour - which package changes need a new
scan.

- A TTS engine's package changed (main thread: a receiver runs there). One the running scan will read anyway - it has not
  reached that engine yet, or the package is gone and applying the result drops it - owes nothing.
- Any other is numbered, and the next scan covers it.

SERVICE SLICE LE (2026-12-28): EngineFinder.kt, the record over applyHeld. 1 comment block, 7 comment lines out, 1 in, no
code line touched: stripped of comments the file is identical to the tip. One behaviour - when a scan result may be applied.

- WHEN A RESULT MAY BE APPLIED. Applying rebuilds the language list, and a screen opened from the main screen (Languages,
  Voice setup, Mode settings, an app's configuration) holds entries of the list it opened with: replaced under it, its
  changes would land on entries nothing reads any more.
- So a result is applied at once only while the main screen is the one in front, or while none of the app's screens shows;
  otherwise it waits for the main screen to come back or for the app to close - events, not a delay.

SERVICE SLICE LF (2026-12-28): EngineFinder.kt, the record over resultApplied. 1 comment block, 4 comment lines out, 1 in, no
code line touched: stripped of comments the file is identical to the tip. One behaviour - what an applied result sets off.

- A result was applied (scanRunning cleared, its changes covered, the lists rebuilt and saved).
- The running service adds any engine it found that its pool does not have yet; the result is in memory, so the screens that
  show it hear about it; and a change that arrived during the scan is scanned now.

SERVICE SLICE LG (2026-12-28): EngineFinder.kt, the record over the scan's log line. 1 comment block, 5 comment lines out, 1
in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - why that line is written at
INFO.

- AT INFO, NOT DEBUG, BECAUSE THIS IS THE ONE LINE A READER OF LOGCAT NEEDS (owner via main, 2026-12-23). A debug line reaches
  only the app's own log file, so neither the owner reading adb logcat nor the engine-scenarios harness could see that a scan
  had finished and saved.
- The harness was left comparing the saved file with what it held before, which calls a correct scan "not written" whenever
  its answer is the same as the last one. One line per scan is the cost.

SERVICE SLICE LH (2026-12-28): EngineFinder.kt, the record over the downloaded Piper voices. 1 comment block, 6 comment lines
out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - how a downloaded or
deleted in-app voice reaches the voice rows.

- THE DOWNLOADED PIPER VOICES JOIN THE VOICE ROWS (owner, 2026-11-25). A download or a delete changes them; they are put into
  the last scan's rows the way a scan's result is applied - now while the main screen is in front or no screen of ours shows,
  else when it is back or the app closes (applyHeld) - so a screen holding entries of the language list is never rebuilt
  under.
- Every scan result and the saved scan bring them too.

SERVICE SLICE LI (2026-12-28): EngineFinder.kt, the record over voiceDataChanged. 1 comment block, 5 comment lines out, 1 in,
no code line touched: stripped of comments the file is identical to the tip. One behaviour - the change that arrives with no
package event.

- A CHANGE THE PLATFORM ANNOUNCES WITH NO PACKAGE EVENT: voice data installed inside an engine that was already there. One
  event, one way in - the change is numbered here and the scan that runs covers it, now or when the startup walk ends.
- The service used to also set rescanOnReturn for the same event, so a scan that was already owed ran once for the ask and
  again on the return.

SERVICE SLICE LJ (2026-12-28): EngineFinder.kt, the record over mainScreen. 1 comment block, 5 comment lines out, 1 in, no
code line touched: stripped of comments the file is identical to the tip. One behaviour - what a resume of the main screen
does.

- A RESUME DOES THREE THINGS, IN ONE ORDER: a return from installing voices is counted, a held result is applied, and an
  owed scan starts. The scan starts for one of two reasons - no scan has finished in this process at all (the scanning page
  is showing), or that return.
- NOTHING IS OWED ON AN ORDINARY OPEN, so a resume that follows a finished scan reads nothing.

SERVICE SLICE LL (2026-12-28): EngineFinder.kt, the record over isSelfEngine. 1 comment block, 6 comment lines out, 1 in, no
code line touched: stripped of comments the file is identical to the tip. One behaviour - which packages count as ours.

- OURS, ASKED OF THE SYSTEM: our own package, or any package signed with our own certificate. An older install of this app
  under its previous package name is one of those, and a package-name fragment could never say so reliably.
- PackageManager.checkSignatures compares the signing certificates, and the answer is cached per package because a
  certificate changes only with a reinstall. Why a cached answer is re-asked when a package changes: "a package that
  changed is asked again", above.

SERVICE SLICE LM (2026-12-28): EngineFinder.kt, the record over GOOGLE_NAMESPACE. 1 comment block, 15 comment lines out, 1
in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - which engine Google mode
reads with.

- GOOGLE'S OWN TTS WHENEVER IT IS INSTALLED (owner, 2026-12-02: "Samsung ka phone hoga to Samsung ka TTS dhundhega ...
  Google ko to Leta hi Nahin Hai ... Google ka TTS to aana hi chahie Har halat mein").
- THE ENGINE IS ONE WHOSE PACKAGE IS IN GOOGLE'S NAMESPACE - a vendor's prefix rather than one package name, so a renamed
  Google engine is still found. Among those, engines in the system image first, then the intent filter's priority.
- UNTIL 2026-12-02 THE ANSWER WAS ONLY WHAT AOSP RANKS FIRST. TtsEngines.getEngines() sorts installed engines with
  EngineInfoComparator - engines in the system image first, then by priority - and on a phone whose maker's engine ranks
  above Google's (Samsung's, Xiaomi's) Google mode, its language list, its voice rows and its restores all named the maker's
  engine. That ranking is the answer now only on a phone without Google's TTS.
- Ours is never it. Empty when the phone has neither, which is where "Google installed" used to be false. Asked on the first
  attach and on a package change.

SERVICE SLICE LN (2026-12-28): EngineFinder.kt, the record over builtInEngine. 1 comment block, 7 comment lines out, 1 in, no
code line touched: stripped of comments the file is identical to the tip. One behaviour - an engine that answered before its
voices were loaded.

- AN ENGINE THAT ANSWERED BEFORE ITS VOICES WERE LOADED IS NOT A FAILURE (J-22, 2026-12-23). It used to be retried the way an
  ERROR was, with a fresh bind, which starts the same race again and, when it lost twice, left the engine out of the list the
  scan persists.
- IT IS ASKED AGAIN ON THE CLIENT IT ALREADY ANSWERED ON, eight times at a quarter second: two seconds is far past any real
  engine's voice load, and the per-engine bound still covers an engine that never answers at all.

SERVICE SLICE LO (2026-12-28): EngineFinder.kt, the record over pickBuiltIn. 1 comment block, 11 comment lines out, 1 in, no
code line touched: stripped of comments the file is identical to the tip. One behaviour - Google's own engine, or none.

- GOOGLE'S OWN, OR NONE (2026-12-23). One rule in one place, so a harness can drive it. It used to end
  `?: ranked.firstOrNull { it.system }`, so a phone with no Google engine had mode 3 speaking with the maker's engine while
  the screen said "it only uses Google's voices" - a lie the field told, not a behaviour anyone chose (owner, 2026-12-23:
  every phone has Google TTS, so fetch it properly and run with it; nothing special is built for its absence).
- AN EMPTY ANSWER IS NOT A FALLBACK: the speaking path already treats an empty built-in engine as "no forced engine" and
  speaks with the engine the language loaded (EasyVoiceTtsService, the forced-load branch), which is the behaviour the J-51
  fix depends on.

SERVICE SLICE LP (2026-12-28): EngineFinder.kt, the record over refreshBuiltInEngine. 1 comment block, 5 comment lines out, 1
in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - where the rule for asking
the built-in engine again lives.

- ONE ENTRY, ONE CONDITION. Every caller used to carry its own test for when the answer may be asked again - attach asked
  only while it was unknown, the package receiver asked every time - so the rule lived in two places. It lives here now:
  asked when it is not known yet, or when the caller says the reason it may have changed (a package was installed,
  replaced or removed).

SERVICE SLICE LQ (2026-12-28): EngineFinder.kt, the record over the process-start query. 1 comment block, 14 comment lines
out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - what the answer means
when the package manager cannot be asked, and why this is not the scan's query.

- NULL MEANS THE PACKAGE MANAGER COULD NOT BE ASKED AT ALL. The answer stays what it was and the next attach asks again,
  which is how a first failure heals without the user opening a screen: the service's own onCreate calls attach(), and
  attach() asks again while this is false.
- WITHOUT LABELS, AND THAT IS WHY THIS IS NOT THE SCAN'S QUERY (2026-12-24, asked and answered). The scan asks the same
  question with labels (getEngines -> installedEngines), so a process start asks the package manager twice. The two cannot
  share one answer: a label is another app's resource, loaded on the thread that asks, and this runs on the main thread at
  process start (attach, from a screen's onCreate or the service's). Taking the labelled answer here would move every
  engine's label load onto that thread; taking this one there would lose the names the language list shows. Two queries, one
  on the main thread and cheap, one on the scan's thread with the labels it needs.

SERVICE SLICE LR (2026-12-28): EngineFinder.kt, the record over the failed query's log line. 1 comment block, 4 comment
lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - what is said
when the package manager cannot be asked at all.

- The answer stays what it was and the next attach asks again; this line is the only trace of a query that failed, and
  without it a phone whose package manager refused looked exactly like a phone with no Google engine.

SERVICE SLICE LV (2026-12-28): EngineFinder.kt, the record over the signed-with-our-key log line. 1 comment block, 4 comment
lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - what is said
about an engine the platform lists and that is ours.

- AN ENGINE THE PLATFORM LISTS AND THAT IS SIGNED WITH THIS APP'S KEY IS DROPPED HERE AS OURSELVES, BY DESIGN (owner via
  main, 2026-12-23) - it is the fact that would have answered the question in one minute.
- SILENT FOR OUR OWN APPLICATION ID, which the platform lists on every phone that has this app installed and which is not
  news; any other package is logged as US rather than as a broken engine.

SERVICE SLICE LW (2026-12-28): EngineFinder.kt, the record over lastScanUnread. 1 comment block, 4 comment lines out, 1 in,
no code line touched: stripped of comments the file is identical to the tip. One behaviour - the engines a scan listed but
could not read.

- The engines THIS scan listed but could not read, persisted beside the list because it cannot be inferred from the voices:
  an unread engine keeps the ones it had (2026-12-24, so the harness can assert it from memory instead of from a log line
  that no longer exists).

SERVICE SLICE LX (2026-12-28): EngineFinder.kt, the record over knownVoices. 1 comment block, 9 comment lines out, 1 in, no
code line touched: stripped of comments the file is identical to the tip. One behaviour - where every engine's voices are
kept.

- EVERY ENGINE'S VOICES AS THE LAST SCAN READ THEM (owner, 2026-11-19: "Ram mein le jaane layak"), by package: what
  TextToSpeech.setVoice uses of a voice - read in AOSP, it sends the NAME to the engine and puts the ISO3 parts of the
  LOCALE in the client's params - with quality, latency and the network flag as the engine gave them.
- THE SPEAKING PATH SETS A NAMED VOICE FROM HERE AND NEVER ASKS AN ENGINE FOR ITS VOICE LIST (Google's is hundreds of
  voices); the scan is the one place engines' voices are read, and it is run again whenever they can have changed.
- Saved with the scan (ScanMemory), so a new process has them before its own scan.

SERVICE SLICE LY (2026-12-28): EngineFinder.kt, the record over defaultVoiceNames. 1 comment block, 9 comment lines out, 1
in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - the engine's own default
voice name for a language.

- THE ENGINE'S OWN DEFAULT VOICE NAME (owner, 2026-12-23: setVoice with the engine's own default name, no ranking of ours).
  A client cannot ask for it: TextToSpeech.getDefaultVoice() answers only for the engine's CLIENT-default language, and
  getDefaultVoiceNameFor is on ITextToSpeechService, the engine side (AOSP TextToSpeech 1817-1837).
- WHAT DOES ANSWER IT IS setLanguage ITSELF: on success it stores the name the engine chose in its own params. So the load
  that succeeds BY LANGUAGE records that name here - once per engine and language, one voice-list marshal in the whole life
  of the install - and every later load of that language sets THAT name. That is why a setLanguage that starts refusing (the
  owner's own log: -2 nine times in 22 s) no longer costs the language its voice.
- Saved with the scan, for the same reason the voices are.

SERVICE SLICE LZ (2026-12-28): EngineFinder.kt, the record over rememberDefaultVoice. 1 comment block, 4 comment lines out,
1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - the thread the name is
written on, and who checks it again.

- Main thread, and only from a load that just succeeded by language, so the write is one entry in a map that is otherwise
  read-only, then the scan memory written whole by the same writer the scan uses.
- THE NAME IS RE-CHECKED BY ITS CALLER against the recorded voices before it is ever set: a name from a previous process may
  be gone, and a gone name falls back to setLanguage.

SERVICE SLICE MA (2026-12-28): EngineFinder.kt, the record over voiceByName and knownVoice. 1 comment block, 10 comment
lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - how a named
voice is found.

- A NAMED VOICE BY ITS NAME, FROM A MAP (owner, 2026-11-20: "jo bhi item mili hai sabhi fix kar do"). Every switch to a
  named voice compared the name with every voice of the engine (Google's ~470), ignoring case, and built a new Voice.
- Each engine's voices are kept once per scan result in a map ordered by String.CASE_INSENSITIVE_ORDER - Java's own
  comparator, equal exactly where String.equalsIgnoreCase is (read in libcore: both compare char by char, equal, or equal
  upper case, or equal lower case of the upper case) - the first voice of a name winning, as the walk's first match did.
- Each Voice is built once: setVoice reads only its name and Locale, so one object serves every switch.

SERVICE SLICE MB (2026-12-28): EngineFinder.kt, the record over readMemory and applyMemory. 1 comment block, 16 comment
lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - the saved scan
coming back into memory as the process starts.

- THE SAVED SCAN, BACK IN MEMORY AS THE PROCESS STARTS (owner, 2026-11-19). LangStore.preload reads the settings file off
  the main thread the moment the process starts and hands the saved scan here, still off it: it is parsed, and engines no
  longer installed are left out (the package manager knows; a removal while the process was dead sent nobody a broadcast).
- It goes into memory on the main thread, where a scan's result is applied too, and only if no scan has been applied in this
  process by then - a fresh result always wins. The screens then show it at once (scanState), the speaking path sets named
  voices from it, and the process-start scan still runs once, in the background, to bring it up to date.
- IN TWO STEPS (2026-12-16), so a SCREEN can take it before it draws: the read (readMemory, off the main thread, inside the
  preload) and the apply (applyMemory, on the main thread). The preload posts the apply; a screen that opens before that post
  has run waits for the read and applies it itself (LangStore.ensureLoaded) - see there for why it must.

SERVICE SLICE MC (2026-12-28): EngineFinder.kt, the record over the Restored fields. 1 comment block, 4 comment lines out, 1
in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - the scan's read outcomes
carried through the saved memory.

- The scan's own read outcomes travel through the same round trip as everything else: which engines it could not read, and
  which engine the platform bound us to instead. Without these the persistence added to ScanMemory would have nothing to
  land in when a new process starts.

SERVICE SLICE MD (2026-12-28): EngineFinder.kt, the record over the unavailable marks in applyMemory. 1 comment block, 6
comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
restoring the marks, not only the rows.

- THE UNAVAILABLE MARKS COME BACK TOO (2026-12-24, found by tools/check/restored-fields.py). A scan saves why an engine
  could not be used and which engine the platform bound instead; readMemory carried it in `bounds`, and applyMemory - the
  only thing that puts a restored memory on the statics - never read it. So a preloaded memory had the rows but not their
  sentences: an engine the phone would not connect to was shown as an ordinary engine until a fresh scan marked it again.
- The mark is compared by value, so restoring one that is already there changes nothing and logs nothing.

SERVICE SLICE ME (2026-12-28): EngineFinder.kt, the record over rowsByIso3 and rowsFor. 1 comment block, 6 comment lines
out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - how a language's
voice rows are found.

- A LANGUAGE'S VOICE ROWS FROM AN INDEX (owner, 2026-11-20: "Ram mein ..."). Voice setup asked every scan row for its
  three-letter code on every language it showed - each open, each Previous/Next, each swipe; the index is built once per
  applied scan (lastScanVoices is a new list each time, so it is compared by identity) and keeps the rows in scan order, as
  the walk found them.
- The lists it hands out are never changed by their readers.

SERVICE SLICE MF (2026-12-28): EngineFinder.kt, the record over mergeVoice. 1 comment block, 22 comment lines out, 1 in, no
code line touched: stripped of comments the file is identical to the tip. One behaviour - how one voice joins the scan's
rows.

- ONE VOICE INTO THE SCAN'S ROWS, FOUND THROUGH A MAP (owner, 2026-11-20: "jo bhi item mili hai sabhi fix kar do"). A row is
  an engine's voices of one language and country. The voice joins the row of its engine whose ISO3 language and country
  equal its own, compared as String.equalsIgnoreCase compares them (the map's order, rowKeyOrder), else it starts a new row
  with "*Default" first; its name is added once.
- IT USED TO WALK EVERY ROW of the list for every voice, rebuilding each row's Locale from its ISO3 codes (normalizeLocale)
  and asking ICU for the codes of that copy - two native calls and a new Locale per row per voice, on the main thread - and
  after adding a row it walked the whole list again to put the name in it.
- MEASURED ON THE LIFTED CODE: an engine shaped like Google's (431 voices, 75 languages) asked ICU 33,039 times and built
  15,798 Locales in one scan; now 150 and none.
- WHY THE ANSWER IS THE SAME: the copy's codes are the row's own codes (a code is three letters or empty, and Locale answers
  a three-letter code itself), equalsIgnoreCase is an equivalence (String.CASE_INSENSITIVE_ORDER is equal exactly where it
  is), and a row is only ever added where none matched, so the first matching row the walk found is the one row of its key -
  the map gives the same rows, in the same order, with the same names (tools/verify/scanmerge). Each voice now asks for its
  own two codes once, and those come from the Locale cache (IsoCodes.cachedIso3Language).

SERVICE SLICE MG (2026-12-28): EngineFinder.kt, the record over repointUninstalled's condition. 1 comment block, 5 comment
lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - which languages
are repointed off an engine that is gone.

- Only for a language whose Backup TTS is on (EasyVoiceTtsService.backupLangs), and for one set up on a removed in-app
  engine whatever its switch says (InAppVoices.isRemoved: Supertonic 2026-11-26, Meta MMS 2026-12-02).
- With no voice of the language in the scan, that one goes back to not set up instead of naming an engine that will never
  exist again.

SERVICE SLICE MH (2026-12-28): EngineFinder.kt, the record over previousEngines. 1 comment block, 22 comment lines out, 1 in,
no code line touched: stripped of comments the file is identical to the tip. One behaviour - which engines the walk reads
first.

- THE ENGINES THE LAST SAVED SCAN FOUND, from every place they are kept, in the order the walk should read them (J-12,
  2026-12-23).
- THREE SOURCES, AND WHY EACH ONE IS HERE. They agree in the normal case; they differ only in the windows where one of them
  is the only survivor: lastScanEngines is this process's own scan result, or the scan saved by the last one - the newest,
  so it goes first; the service's engineList is the live list the service is binding from, built by buildEngineList from the
  stored list WITH THE DEVICE'S DEFAULT ENGINE PREPENDED - the one entry the stored list can lack, when the engine chosen in
  the system's TTS settings could not be read by the last scan; the stored engine_N list is the durable one persistAll
  writes, and the only one that survives a process started on a sub-screen before the service has built its list.
- A UNION AND NOT A PRECEDENCE. "The newer result wins" cannot be expressed on sets without dropping engines the newer scan
  merely could not READ - an engine mid-update is absent from the scan result and present in the other two, and dropping it
  is the defect the union was added for. So nothing is dropped and the order is the precedence: the newest result first.

SERVICE SLICE MI (2026-12-28): EngineFinder.kt, the record over the two package-manager exceptions. 1 comment block, 6
comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - a
refused query is not the answer "not installed".

- "NOT INSTALLED" IS AN ANSWER; A REFUSED QUERY IS NOT (owner via main, 2026-12-23). NameNotFoundException is the package
  manager SAYING there is no such app. Any other exception is the question not being asked, and it used to be read as "not
  installed" - which at the empty-list floor below means "decline, and persist an empty engine list", so a package-manager
  hiccup could write silence to disk.
- The two are caught apart, and an unasked question answers TRUE: every caller either keeps an engine or drops one, and
  keeping costs a stale row where dropping costs a silent phone.

SERVICE SLICE MJ (2026-12-28): EngineFinder.kt, the record over EnginePresence. 1 comment block, 25 comment lines out, 1 in,
no code line touched: stripped of comments the file is identical to the tip. One behaviour - what a package is, as far as the
system is concerned.

- ONE ANSWER TO "WHAT IS THIS PACKAGE, AS FAR AS THE SYSTEM IS CONCERNED" (owner, 2026-12-23, via main: "for this too
  PackageManager is used, right? Use PackageManager properly for everything"). Package-level state is decided here and only
  here, from PackageManager calls and nothing else - not from binding to it to see whether it answers, not from getVoices
  returning something, not from an isLanguageAvailable probe.
- WHY THIS IS NOT A BOOLEAN: a disabled application still resolves getApplicationInfo, so a yes/no answered YES for an
  engine the system will not bind - the same fault as a log line claiming a state the client is not in.
- EACH STATE AND THE CASE THAT PRODUCES IT: NOT_INSTALLED - getApplicationInfo threw NameNotFoundException, the package is
  not here; INSTALLED_BUT_DISABLED - it resolves and its ApplicationInfo says enabled = false, present and the system will
  not run it; INSTALLED_NOT_A_TTS_ENGINE - present and enabled and the package manager's own TTS query returns no enabled
  service for it, which covers "it never was an engine" and "its engine service is disabled at the component level";
  PRESENT_AS_TTS_ENGINE - present, enabled, and listed as an engine; UNKNOWN - the package manager could not be asked at
  all. A FIFTH STATE, because the old code treated this as "installed" on purpose: nothing is dropped and no empty engine
  list is written from a question that was never answered. Folding it into either of the others would turn an unasked
  question into an answer.
- AND THE TWO QUESTIONS THIS DOES NOT ANSWER, deliberately: whether the FRAMEWORK can see and bind it (an engine with no
  CATEGORY_DEFAULT on its filter is present as a TTS engine and invisible to TextToSpeech - run 51339650800), and whether it
  is WORKING (a present engine can answer nothing at all - the owner's fault). Those stay where they are, with their own
  names.

SERVICE SLICE MK (2026-12-28): EngineFinder.kt, the record over isInstalled and isKnownAbsent. 1 comment block, 8 comment
lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - which answer
counts as evidence that a package is gone.

- AN ANSWER THAT COULD NOT BE READ IS NOT AN ANSWER (2026-12-24). UNKNOWN used to count as installed, so a package manager
  that threw made every engine look present.
- THE CALLERS ASK THE QUESTION THEY MEAN. Every one of them wants "is this package KNOWN to be gone", because only a
  NOT_INSTALLED answer is evidence - the rule that stopped Google vanishing after one bad read (2026-09-23) - and a change
  the package manager could not explain must still be numbered rather than swallowed as covered.
- isInstalled stays as the probe the package-visibility harness asserts on.

SERVICE SLICE ML (2026-12-28): EngineFinder.kt, the record over the built-in engine's place in runScan. 1 comment block, 5
comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - why a
scan does not ask the built-in engine again.

- The built-in engine is NOT asked again here (owner, 2026-11-19: "Ram mein le jaane layak"): it changes only with a
  package, and the package receiver - registered by the attach above, alive with the process - asks again on every one.
- A scan used to cost three more package-manager queries for an answer memory already held.

SERVICE SLICE MM (2026-12-28): EngineFinder.kt, the record over the walk's pacing. 1 comment block, 5 comment lines out, 1
in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - when the walk waits for
speech.

- THE WALK'S PACING: the scan reads an engine only while nothing is being spoken (ScanYield) - once memory holds a scan
  result. With nothing in memory, the scanning page and the voices set from memory are waiting for exactly this scan, so it
  does not wait for speech.
- Its watchdog counts walking time only.

SERVICE SLICE MN (2026-12-28): EngineFinder.kt, the record over voiceWeights in publishScan. 1 comment block, 4 comment
lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - when the
weights are cleared.

- Cleared when the result is applied, not when the scan starts: a scan can start while Voice setup is open (2026-11-19), and
  the order a pick there just set must not go from under it. Applying happens only while no such screen is in front.

SERVICE SLICE MO (2026-12-28): EngineFinder.kt, the record over an engine the scan did not list. 1 comment block, 10 comment
lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - an installed
engine the system did not list keeps its place.

- AN ENGINE THE SYSTEM DID NOT LIST THIS TIME BUT THAT IS STILL INSTALLED KEEPS ITS PLACE (2026-09-24, owner: "TTS mis ho
  jata hai ... uske voice delete ho jaate hain"). During an update the package is briefly not a TTS service at all, so
  queryIntentServices leaves it out - and a scan that ran then (the background scan can, now) saved the lists without it: its
  voices gone, its languages dropped from the language list, and the service no longer binding it.
- It is added here as an engine this scan could not read, which keeps the voices it had exactly as a failed read does. Only a
  package that is really gone - the package manager has no such app - is dropped.

SERVICE SLICE MP (2026-12-28): EngineFinder.kt, the record over frameworkVisible's mark. 1 comment block, 4 comment lines
out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - the engine the
framework cannot see at all.

- THE ENGINE THE FRAMEWORK CANNOT SEE AT ALL, marked once per scan, from one query (owner via main, 2026-12-23). This is the
  other half of the silent fallback: an engine with no DEFAULT category on its TTS filter is found by this app's MATCH_ALL
  query and by nothing in TextToSpeech, so asking for it falls through to the default engine and the user is told nothing.

SERVICE SLICE MQ (2026-12-28): EngineFinder.kt, the record over the settings snapshot in publishScan. 1 comment block, 5
comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - one
read of the settings for the whole publish.

- ONE settings snapshot for every read this publish makes: it took one here, two per engine that could not be read, one more
  in repointUninstalled, and persistAll one after that (owner, 2026-11-20).
- persistAll reads nothing now - its only read was Voice setup's rows, which it no longer writes.

SERVICE SLICE MR (2026-12-28): EngineFinder.kt, the record over the empty-list floor. 1 comment block, 27 comment lines out,
1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - an empty list is never
written over a platform that names an engine.

- AN EMPTY LIST IS NEVER WRITTEN OVER A PLATFORM THAT NAMES AN ENGINE (owner via main, 2026-12-23). Engine scenario 1 of run
  51267731211: Google's engine disabled, a second engine installed and listed by the platform, and this scan persisted an
  EMPTY list - so nothing bound and every language went silent. The rule is: the app either lists what the platform lists or
  records why it dropped each one.
- THE SECOND OPINION IS THE FRAMEWORK'S OWN, ON PUBLIC API (owner via main, 2026-12-23): TextToSpeech.getDefaultEngine() and
  TextToSpeech.getEngines() are public since API 14 - the comment above said @hide, which is what made this fall back to a
  raw settings read.
- getDefaultEngine() IS STRICTLY BETTER THAN tts_default_synth: it returns the setting's engine only if that engine is
  installed, and otherwise the highest-ranked system engine - it answers "which engine would the framework actually bind",
  not "which name is written down".
- WHAT IT IS NOT: getEngines() runs under OUR uid, so package visibility filters it exactly as it filters our own query. It is
  a subset of our own answer, not a superset and not a way around visibility. It is still worth asking, because it is the
  framework's own filter (a service with no CATEGORY_DEFAULT is absent from it, and the framework would never bind such a
  service), so a disagreement between the two lists is a fact worth logging.
- AND IF IT IS STILL EMPTY, this says SO IN WORDS. The silence was the defect: a scan that wrote an empty list and logged
  nothing looked exactly like a scan that never finished.

SERVICE SLICE MS (2026-12-28): EngineFinder.kt, the record over an engine this scan did not read. 1 comment block, 17
comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - what
survives a failed read, and what does not.

- A FAILED ENGINE IS STILL INSTALLED - it came out of this scan's own queryIntentServices - so it stays in the engine list
  and keeps the voices it had (2026-09-23). Dropping it is what made Google vanish from the list and fall silent after one
  bad attempt: the persisted engine list lost it, so the service never bound it again. Its voices come from the previous
  scan in this process, or, in a fresh process, from the voice_N entries the last good scan saved. An engine with nothing on
  record simply contributes nothing, which is what happened before.
- EVERY ENGINE THIS SCAN DID NOT READ SUCCESSFULLY COUNTS, not just the ones in `failed`: the 180 s watchdog firing
  finalizes with engines the walk never reached, and those used to be saved with no voices at all - the whole list wiped.
- AN ENGINE UNINSTALLED WHILE THE SCAN RAN IS DROPPED HERE, whether it was read or not: its voices are not kept from
  before, and none it answered earlier in this scan survive either. This is what lets a package REMOVED mid-scan be left to
  this scan instead of a second one.

SERVICE SLICE MT (2026-12-28): EngineFinder.kt, the record over the kept configuration of an unread engine. 1 comment block,
7 comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - a
language's own setting is kept as a voice when the engine could not be read.

- THE CONFIGURATION IS THE LAST RECORD AND IT IS KEPT TOO. voice_N is rewritten by every persist, so a build that once
  dropped an engine from the scan left it with no voice_N history at all - and then this engine contributed nothing, its
  languages lost the voice, and the owner heard Google "go away" for every language configured on it.
- Each language's own "<pkg>#<locale>" key names the voice it was set up with, so that voice is kept as well.

SERVICE SLICE MU (2026-12-28): EngineFinder.kt, the record over repointing a language off an engine that is gone. 1 comment
block, 9 comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour
- which engine a language moves to when its own is no longer installed.

- A LANGUAGE WHOSE ENGINE IS NO LONGER INSTALLED MOVES TO THE FIRST ONE THIS SCAN FOUND FOR IT (owner, 2026-09-23: "system
  mein jo TTS available ho usko scan karke ... jo pahle mil jaaye scanning mein vah setup ho jaaye").
- Only an engine the package manager no longer resolves as a TTS service - uninstalled or disabled - counts: one that is
  installed but could not be read this time keeps its place, because moving languages off an engine that merely hiccuped is
  how Google's configuration used to vanish. The service does the same at speaking time for an engine that dies while it
  runs.

SERVICE SLICE MV (2026-12-28): EngineFinder.kt, the record over the scan memory write. 1 comment block, 5 comment lines out,
1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - how the result is saved.

- The result is saved whole, so the next process starts with it in memory. Only the snapshot is taken here (each row's names
  copied); the JSON is built, compared and written on the write queue.
- A name recorded for an engine that is gone goes with it, so the memory does not grow names for engines the phone no longer
  has.

SERVICE SLICE MW (2026-12-28): EngineFinder.kt, the record over the framework's list in the walk. 1 comment block, 11 comment
lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - the framework's
own list when our own query comes back empty.

- THE FRAMEWORK'S OWN LIST WHEN OURS COMES BACK EMPTY (owner via main, 2026-12-23). Added BEFORE the walk starts, so an
  engine the floor lists is read and BOUND by the same walk every other engine goes through: a bind is the only thing that
  proves an engine bindable, and this way there is exactly one of them, in the one place that already knows how.
  publishScan's floor stays as the last word for the case where even this found nothing.
- TextToSpeech.getEngines() runs under OUR uid, so it is a SUBSET of the query above, not a way around package visibility: it
  can only ever add what our own query missed for a different reason (the framework's own filter, which drops a service with
  no CATEGORY_DEFAULT - a service the framework would never bind either).

SERVICE SLICE MX (2026-12-28): EngineFinder.kt, the record over startEngine's attempt. 1 comment block, 20 comment lines out,
1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - one attempt owns its
engine, its listener, its timeout and its client.

- ONE ENGINE, ONE LISTENER, ONE TIMEOUT, ONE CLIENT - all captured together (owner, 2026-09-09, explicitly overriding rule 5
  here: "properly sources ke through fix karo ... latency bilkul nahin aani chahie").
- WHAT WAS WRONG: ONE shared listener read the mutable `index`, and the 30 s timeout advanced the walk WITHOUT shutting the
  abandoned client down - so a slow engine's onInit was attributed to the NEXT engine, masked its own timeout, marked the
  wrong index failed, skipped an engine, and left every abandoned client bound for the process's life.
- THE FIX IS AOSP'S OWN (TextToSpeech.java): shutdown() on a connecting client is unbindService(), after which
  onServiceConnected never arrives - so shutting the abandoned client down at timeout PREVENTS the late callback and
  releases the binding. dispatchOnInit nulls the listener (onInit fires at most once), and every inline dispatchOnInit is
  ERROR, so `cell[0]` is set by the time SUCCESS can come.
- `handled` is the belt to shutdown()'s braces: a callback already queued on the main looper can still land. Both run on the
  main thread, so the check is a plain read - no lock, no clock, nothing to tune.
- NO LATENCY IS ADDED: the 30 s and 180 s timeouts are AutoTTS's own and untouched; this only stops abandoned work from
  continuing.

SERVICE SLICE MY (2026-12-28): EngineFinder.kt, the record over liveClient. 1 comment block, 4 comment lines out, 1 in, no
code line touched: stripped of comments the file is identical to the tip. One behaviour - which client the waits read.

- The client this attempt is reading: cell[0] when the walk bound one itself, or the service's ready client when one was lent
  (2026-10-01). The waits in applyRead read the SAME client again, so they need whichever it was (J-22).

SERVICE SLICE MZ (2026-12-28): EngineFinder.kt, the record over retryOrFail. 1 comment block, 16 comment lines out, 1 in, no
code line touched: stripped of comments the file is identical to the tip. One behaviour - one retry, then this scan gives the
engine up.

- ONE RETRY, THEN GIVE UP ON THIS SCAN ONLY (2026-09-23, owner: "Google baar-baar skip ho jata hai ... Google fir ismein
  dikhta hi nahin hai"). A single failed attempt used to drop the engine from the scan, and finalizeScan then PERSISTED the
  list without it: its languages vanished and, through persistEngines, the service stopped binding it at all, so every
  language configured on it went silent until some later scan happened to succeed.
- The causes are all transient - an engine mid-update or frozen, the system session answering ERROR, a read that came back
  null - and one fresh bind clears them. The 30 s timeout does NOT retry: an engine that hung once would cost the scan
  another 30 s.
- AN EMPTY VOICE LIST IS NOT ONE OF THEM ANY MORE (J-22, 2026-12-23): the engine answered SUCCESS and had nothing loaded
  yet, so a fresh bind starts the same race over. That case waits on the client it already answered on - see applyRead.

SERVICE SLICE NA (2026-12-28): EngineFinder.kt, the record over applyRead's first guard. 1 comment block, 5 comment lines
out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - who owns the step
when two answers arrive.

- The per-engine timeout got there first: it already released the client and moved the walk on. Checked rather than taken
  over, because the empty-list wait below runs with that bound still armed (J-22) - and the attempt is claimed here, once, so
  a second answer cannot drive the same step twice.

SERVICE SLICE NB (2026-12-28): EngineFinder.kt, the record over noVoicesWhy. 1 comment block, 5 comment lines out, 1 in, no
code line touched: stripped of comments the file is identical to the tip. One behaviour - the reason a read gave no voices,
said as it was established.

- null and empty are different failures, and the log said "no voices yet" for both.
- A THROW IS NOT "CONNECTION LOST" (owner via main, 2026-12-23). This line used to give a cause it had never established: on
  the owner's rig the read threw a NullPointerException and the log said the connection was lost, which sent two people
  looking at the wrong thing for an hour.

SERVICE SLICE NC (2026-12-28): EngineFinder.kt, the record over WHY_WEDGED. 1 comment block, 5 comment lines out, 1 in, no
code line touched: stripped of comments the file is identical to the tip. One behaviour - the third reason an engine's voices
cannot be used.

- THE ENGINE THAT STOPPED ANSWERING (2026-12-24). WHY_BOUND's sentence says the phone would not connect, and for a wedged
  engine that is false: the phone DID connect and the engine then answered with nothing.
- The service marks it here so the person hears why its voices cannot be used - this used to be a log line, and when the
  logging went it was the only report the engine had.

SERVICE SLICE ND (2026-12-28): EngineFinder.kt, the record over unavailableVersionState. 1 comment block, 9 comment lines
out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - the mark moves a
Compose state, not just a number.

- THE MARK MOVES A COMPOSE STATE, NOT JUST A NUMBER, SO THE SCREEN CANNOT MISS IT (owner via main, 2026-12-23). The voice
  list builds its row text once and only rebuilds it when the row list changes; a scan that marks an engine while that
  screen is open leaves the rows exactly as they were, so a plain counter read there would show the sentence only after the
  user left the screen and came back.
- A mark that does not appear when the condition does is the same silent failure the sentence exists to fix, which is why
  this is a state and not an AtomicInteger. A Compose state is written safely from the scan's own thread and read by
  VoiceScreen inside composition, so the write invalidates the screen and the row text is built again.
- This object carries it rather than the UI because the mark is set deep in the scan, and a second copy of the truth in the
  UI layer is how the two drift apart.

SERVICE SLICE NE (2026-12-28): EngineFinder.kt, the record over the name in markUnavailable's line. 1 comment block, 4
comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - the
engine's name goes into the log as well as its package.

- THE NAME AS WELL AS THE PACKAGE (owner via main, 2026-12-23): a person reading logcat sees "Speech Services by Google",
  not only com.google.android.tts.
- engineLabel reads the engine's label out of its APK through PackageManager and never starts or binds its process, so this
  is safe on the path where we have just decided not to bind it again.

SERVICE SLICE NF (2026-12-28): EngineFinder.kt, the record over frameworkVisible. 1 comment block, 6 comment lines out, 1 in,
no code line touched: stripped of comments the file is identical to the tip. One behaviour - what the framework itself can
see.

- WHAT THE FRAMEWORK ITSELF CAN SEE (owner via main, 2026-12-23). AOSP's TtsEngines.getEngineInfo - the call behind
  TextToSpeech's isEngineInstalled - asks with MATCH_DEFAULT_ONLY, so a service whose TTS intent filter has no
  android.intent.category.DEFAULT is invisible to TextToSpeech while this app's own MATCH_ALL query still finds it.
- The app keeps listing such an engine, because hiding something the user can see in their system settings makes the app
  silently disagree with the platform; it says instead why the engine cannot speak.
- Null means the question could not be asked, and nothing is marked from that.

SERVICE SLICE NG (2026-12-28): EngineFinder.kt, the record over a cold engine in applyRead. 1 comment block, 13 comment
lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - an engine that
lists no voices yet is asked once and left alone.

- A COLD ENGINE IS NOT A BROKEN ONE (owner via main, 2026-12-24). This used to ask again on the same client eight times,
  250 ms apart, then fail the engine for this scan. His 1222 log shows what that costs: Google spoke Hindi at 12:14:37, was
  idle while another engine talked, and at 12:15:06 listed zero voices - a cold process, not a wedged one. Eight asks inside
  two seconds cannot outwait a cold start, and counting to eight is exactly the clock-driven behaviour he has ruled out. So
  it is asked ONCE.
- The empty answer is recorded as cold and the engine is left alone: it is NOT failed for this scan and its saved voice list
  is NOT touched, so nothing is dropped from the language list and nothing is poisoned. The next thing that asks is the
  utterance that needs the engine, and by then it is warm because we are speaking to it.
- release() here shuts only the temporary client THIS scan built for the read; it is not the engine's own client and it is
  not the release that put Google back to sleep.

SERVICE SLICE NH (2026-12-28): EngineFinder.kt, the record over the last binding. 1 comment block, 5 comment lines out, 1
in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - when the scan's temporary
client may be shut.

- ONE BINDING MUST SURVIVE (owner via main, 2026-12-24). A client may be shut when another binding to that engine survives
  it, and never when it is the last one: shutting the last one lets the process die, which is exactly what put Google back to
  sleep.
- So the scan's temporary client is shut only when the app still holds a live client of its own for this engine; when it does
  not, the temporary one IS the last binding and it stays open.

SERVICE SLICE NI (2026-12-28): EngineFinder.kt, the record over the silent-fallback branch. 1 comment block, 5 comment lines
out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - a silent fallback is
not retried.

- A SILENT FALLBACK IS FINAL FOR THIS SCAN (owner via main, 2026-12-23). The 3-arg constructor falls back to the platform's
  default engine when the engine asked for will not connect, and re-binding with the SAME constructor does exactly the same
  thing - the retry cost two binds and up to 60 s to arrive back here.
- A transient read failure is still retried; this is not that.

SERVICE SLICE NJ (2026-12-28): EngineFinder.kt, the record over reading while another engine speaks. 1 comment block, 4
comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - an
engine is not read while another one holds the utterance.

- NOT WHILE ANOTHER ENGINE IS SPEAKING (2026-12-24, his 1215 log): a background read of an engine that is not the one
  holding the utterance is exactly the touch that put Google in the state it is in.
- This engine is left unread for THIS pass and picked up by the next one (the scan is re-armed by every change, and by the
  end of the walk), so nothing is lost but the overlap.

SERVICE SLICE NK (2026-12-28): EngineFinder.kt, the record over the OnInitListener hand-off. 1 comment block, 5 comment
lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - which thread
the callback is handled on.

- ERROR arrives on a BINDER thread: every client here connects through SystemConnection, whose
  ITextToSpeechSessionCallback.onError calls dispatchOnInit inline.
- Everything above is main-thread state (`handled`, `failed`, the walk, the next constructor, the progress line), so it is
  handed to the main looper - inline when already there.

SERVICE SLICE NL (2026-12-28): EngineFinder.kt, the record over the service's ready client. 1 comment block, 4 comment lines
out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - the client the read
uses when the service already holds one.

- A READY CLIENT THE SERVICE ALREADY HOLDS IS READ INSTEAD OF A NEW ONE (owner, 2026-10-01; see
  EasyVoiceTtsService.liveClientFor).
- cell[0] stays null, so release() never shuts the service's client down; a retry (no voices) builds its own, exactly as
  before.

SERVICE SLICE NM (2026-12-28): EngineFinder.kt, the record over a dead ready client. 1 comment block, 4 comment lines out, 1
in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - telling the service its ready
client answered nothing.

- A ready client of the service that answers nothing is dead (see EasyVoiceTtsService.onLiveClientFailed); told before this
  read retries with a fresh client, so that client's answer gives the engine's restore back.

SERVICE SLICE NN (2026-12-28): EngineFinder.kt, the record over the guarded constructor. 1 comment block, 5 comment lines out,
1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - the constructor call that
can throw.

- THE CONSTRUCTOR IS GUARDED (2026-09-10): `new TextToSpeech(...)` reads Settings.Secure, resolves the engine and binds it,
  so it can throw when that engine is mid-update.
- The recovery is what the timeout does: mark this engine failed and advance the walk.

SERVICE SLICE NO (2026-12-28): EngineFinder.kt, the record over the context a scan's client is built with. 1 comment block, 8
comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - which
context the scan's clients hang off.

- THE APPLICATION CONTEXT, NOT THE SCREEN (2026-09-24). Up to Android 11 a TextToSpeech binds the engine with the context it
  is given; the main screen scans with ITSELF as that context, so rotating the phone or closing the screen mid-scan destroyed
  the Activity and unbound every engine still being read ("has leaked ServiceConnection") - the scan then failed them and
  saved the lists without their voices.
- The scan outlives the screen by design, so its clients hang off the application.

SERVICE SLICE NP (2026-12-28): EngineFinder.kt, the record over the second engine list that is gone. 1 comment block, 7
comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - the
engine list comes from the package manager once.

- THE ENGINE LIST IS THE PACKAGE MANAGER'S, ONCE (2026-09-30, owner: "koi chijen double double nahin honi chahie"). A second
  list used to be asked for first: a TextToSpeech bound to OUR OWN service, only to call getEngines() - which asks the
  package manager the same TTS-service question getEngines(ctx) above already asked.
- It cost a bind of Easy Voice on every open, and when it failed the whole scan finalized having read no engine at all.

LANGSTORE SLICE NQ (2026-12-28): LangStore.kt, the record over the three fields listVersion is built from. 1 comment block, 5
comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - why the
version moves from a setter rather than from each call site.

- The three fields the detector's language sets are built from. Writing any of them moves listVersion, so the per-utterance
  push can tell "nothing changed" without walking the list (owner, 2026-10-01) - a setter rather than a bump at each call
  site, because the list is edited from the UI, the scan and the loaders.
- Only while the entry IS in LangStore.languages: a rebuild fills a fresh list before replaceAll swaps it in, and those
  writes bumped the version on every screen resume although replaceAll found the content identical.

LANGSTORE SLICE NR (2026-12-28): LangStore.kt, the record over the disabled probe. 1 comment block, 13 comment lines out, 1
in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - who clears an attached
entry's disabled flag, and the one line that settles it.

- WHO CLEARS AN ATTACHED ENTRY (2026-12-26). The fresh-install refusal comes down to one entry: on API 36 the list holds 70
  entries, the store says eng_disabled=false, the rebuild logged "enabled 1 of 70" - and the entry the client is refused on
  reads disabled=true ("entries that disagree with the store: 1 of 70 [eng(entry=true,store=false)]").
- The version moves 0 -> 2 after the rebuild, which is one bump more than the swap itself: replaceAll bumps it once when the
  content differs, and the second bump is a setter on an attached entry. WHICH setter that was is NOT known, and the counter
  cannot say: iso3, enginePkg and disabled all bump listVersion on an attached entry, so it proves a write happened and
  names none of them.
- This probe is what settles it, and only it can: it prints the caller's four frames, at error because the emulator workflow
  lifts only E/ lines into its annotation, on the false -> true transition of an attached entry - so the rebuild's own fresh
  entries, built before replaceAll attaches them, never print. An OFF tick from the Languages screen does print, and that is
  accepted: one diagnostic line on a path the person drove, and a probe that stays quiet is what cost an evening.

LANGSTORE SLICE NS (2026-12-28): LangStore.kt, the record over prefs(). 1 comment block, 6 comment lines out, 1 in, no code
line touched: stripped of comments the file is identical to the tip. One behaviour - the settings snapshot, and what happens
when the read fails.

- THE SETTINGS AS THEY ARE NOW: DataStore's own snapshot (data.first()), read once per process - the app reads its settings
  into the statics and the screens read on open, so this is never per utterance.
- A READ THAT FAILS IS HANDLED EXACTLY THE WAY THE LIBRARY SAYS: catch(), emit emptyPreferences(), rethrow anything else.
  Without it one failed read was a TTS service that could not start (onCreate reads here first).
- AND WHILE IT RUNS ON DEFAULTS IT WRITES NOTHING (`readFailed`): persisting those defaults would put them over the user's
  real settings the moment the file can be read again.

LANGSTORE SLICE NT (2026-12-28): LangStore.kt, the record over preload. 1 comment block, 5 comment lines out, 1 in, no code
line touched: stripped of comments the file is identical to the tip. One behaviour - reading ahead, and what comes back with
it.

- READ AHEAD, OFF THE MAIN THREAD (2026-10-08): the guide's own advice for a synchronous read - start it early and
  asynchronously, so the blocking read later is answered from memory. SettingsPreload (an androidx.startup Initializer) calls
  this as the process starts, before the service's onCreate or the first screen.
- THE SAVED SCAN COMES BACK WITH IT (owner, 2026-11-19): the last scan's result is read here off the main thread
  (EngineFinder.readMemory) and applied on it (EngineFinder.applyMemory), before anything reads an engine.

LANGSTORE SLICE NU (2026-12-28): LangStore.kt, the record over migrateScan. 1 comment block, 5 comment lines out, 1 in, no
code line touched: stripped of comments the file is identical to the tip. One behaviour - the order the scan's move has to
happen in.

- THE ONE MOVE, IN THE ORDER IT HAS TO HAPPEN (2026-12-25): read the scan out of the settings file, write it to the scan's
  own file, and only THEN remove it from the settings file - the removal is the one write that still pays the whole ~49 KB,
  and doing it before the copy lands would lose the scan outright.
- A DOWNGRADE FINDS NOTHING and rescans on first start: a slower first open, and the engine's default voice until the scan
  lands. Accepted, and written here so it is not rediscovered.

LANGSTORE SLICE NV (2026-12-28): LangStore.kt, the record over the stored list's reader. 1 comment block, 4 comment lines
out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - how the stored list
is read back.

- e0() reads language_0 upward and stops at the FIRST empty key: no cap and no tolerance for a gap.
- Three things that were here instead are gone because none of them is AutoTTS's and two were doing real damage - a
  64-language cap that lost every language past it, an emptyRun tolerance that read back the stale keys of a longer list, and
  two "keep the previous state" returns (e0 always clears and replaces).

LANGSTORE SLICE NW (2026-12-28): LangStore.kt, the record over Index. 1 comment block, 5 comment lines out, 1 in, no code
line touched: stripped of comments the file is identical to the tip. One behaviour - the language list indexed in memory.

- THE LANGUAGE LIST, INDEXED IN MEMORY (owner, 2026-11-19: "Ram mein le jaane layak ... application ko aur fast"): every
  lookup walked the whole list under its monitor, several times per utterance. Now each is a map read, built under the same
  monitor the first time a lookup needs it after the list was replaced or a code, engine or disabled flag was written
  (listVersion, read BEFORE building).
- Every other field is read from the entry itself, so an edit is seen at once. tools/verify/langstore checks every lookup
  against the walk it replaced.

LANGSTORE SLICE NX (2026-12-28): LangStore.kt, the record over the `later` write. 1 comment block, 4 comment lines out, 1 in,
no code line touched: stripped of comments the file is identical to the tip. One behaviour - which writes wait, and what a
waiting write costs.

- `later`: a tap or a screen opening, where nothing reads these keys back before the next waiting write - and every write
  goes through the one queue, so that write runs after this one has (owner, 2026-11-11).
- A waiting write is a whole-file rewrite and an fsync on the main thread: 2.7 ms median, 8.4 ms p90 for one changed flag
  (DataStore 1.3.0 on a desktop; a phone's flash is slower), on every tick of the Languages list.

LANGSTORE SLICE NY (2026-12-28): LangStore.kt, the record over the empty-list guard. 1 comment block, 4 comment lines out, 1
in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - a process with no list in
memory writes nothing.

- NO LIST IN THIS PROCESS, NOTHING TO WRITE (2026-12-16): only the service loads the stored list (loadLanguages) and only a
  screen with a scan known builds one (ensureList), so a process a SCREEN started holds an empty list until then.
- Writing it made language_0 the terminator and emptied the stored list: 20 of 20 such restarts lost all 12 languages, 0
  with this guard. The engine and voice lists have had the same guard since 2026-09-23.

LANGSTORE SLICE NZ (2026-12-28): LangStore.kt, the record over the skipped write's notice. 1 comment block, 5 comment lines
out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - a write that did not
happen is said out loud, once.

- A WRITE THAT DID NOT HAPPEN IS SAID OUT LOUD, ONCE (2026-12-26). The guard below is right - writing a list this process
  never built empties the stored one - but a silent no-op looks exactly like a write that happened, which is the shape this
  file already fixed for a failed read.
- Said once, so a screen toggling before the list is built cannot fill the log with it. The notice lives INSIDE the guard,
  and the guard stays the function's second line and still returns: invariants #52 pins that shape, not the wording.

LANGSTORE SLICE OA (2026-12-28): LangStore.kt, the record over clearConfiguration. 1 comment block, 4 comment lines out, 1
in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - what undoing a language's
setup does.

- Everything "set up" means for one language, undone: the chosen voice, the variant and the three sliders, in memory AND in
  prefs.
- The stored keys have to be removed rather than blanked, because rebuildFromScan reads them straight back in.

LANGSTORE SLICE OB (2026-12-28): LangStore.kt, the record over sortedByName. 1 comment block, 7 comment lines out, 1 in, no
code line touched: stripped of comments the file is identical to the tip. One behaviour - names are sorted by the Collator's
own keys.

- SORTED BY THE COLLATOR'S OWN KEYS (owner, 2026-11-19: "manual code likhane ki jarurat nahin hai ... library ke hisab se").
  Each name used to be folded by hand first (NFD, every combining mark removed) and the folds compared with the Collator; a
  Collator already compares accents and case only where the base letters tie, and \p{M} includes the Indic vowel signs and
  the virama, so Hindi, Gujarati, Marathi, Bengali, Tamil and Telugu names sorted as if their matras were not there (117 to
  126 of 184 names out of place), Russian й became и, and Swedish ä/ö, Polish ó and Turkish İ moved.
- A CollationKey is the library's own way to compare each name once (tools/verify/sortkeys/run.sh).

LANGSTORE SLICE OC (2026-12-28): LangStore.kt, the record over the per-language name cache. 1 comment block, 5 comment lines
out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - a language's names are
worked out once per phone language.

- A LANGUAGE'S NAMES, KEPT IN MEMORY PER PHONE LANGUAGE (owner, 2026-11-19): what a list needs of a voice's language depends
  only on the locale's language subtag and on the phone's language, and every rebuild and every scan asked the locale data
  for them again (some 150 languages).
- Each subtag is worked out once for the phone's language and kept for the process; when that changes, the table starts
  afresh. getDisplayLanguage() names in the DISPLAY category's default locale, so that is the key (tools/verify/rebuild runs
  under four default locales).

LANGSTORE SLICE OD (2026-12-28): LangStore.kt, the record over the disabled flag's default. 1 comment block, 5 comment lines
out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - a scanned language
starts cleared.

- Default TRUE = start cleared. AutoTTS defaults this to false, so every scanned language arrived ticked and the Languages
  screen opened with all ~137 boxes checked; the user asked for the opposite.
- The line below already re-enables whatever the mode requires, so the default language stays ticked and nothing else does.
  Only where the key has never been written: an install with choices saved keeps them.

LANGSTORE SLICE OE (2026-12-28): LangStore.kt, the record over what starts on. 1 comment block, 4 comment lines out, 1 in, no
code line touched: stripped of comments the file is identical to the tip. One behaviour - which languages are enabled on a
phone that has never been set up.

- WHAT STARTS ON, IN ONE PLACE: what the reading mode requires, and - on a phone that has never been set up - the device's
  own languages, the only choice such a phone has made and the only way a client that binds before any screen opens gets
  served.
- The second half runs ONCE per phone (the mark is written with the flags), so a person who later turns every language off
  keeps them off.

LANGSTORE SLICE OF (2026-12-28): LangStore.kt, the record over loadMode's fallback. 1 comment block, 8 comment lines out, 1
in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - an empty built-in engine is
not by itself a reason to leave Google mode.

- A QUESTION THAT COULD NOT BE ANSWERED IS NOT AN ANSWER (J-51, 2026-12-23): this used to fall back to mode 0 whenever the
  engine field was empty, and modeInt is what putMode/persistAll write back - so one refused package-manager query moved the
  user off the mode he chose, for good.
- The field is empty for two reasons and only one is an answer: the query WAS answered and this phone has no other engine
  (builtInEngineKnown; mode 3 has nothing to speak with), or the query could not be asked at all - the mode stays 3, because
  nothing has been learned.
- attach() asks again on the next screen, on the service's start and on every package change, and until one answers an empty
  built-in engine means "no forced engine": the utterance is spoken with the engine its language loaded, the path Auto takes.

LANGSTORE SLICE OG (2026-12-28): LangStore.kt, the record over the advanced-detection default. 1 comment block, 6 comment
lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - the
advanced-detection switch arrives OFF, against AutoTTS.

- "Disable advanced language detection" arrives OFF (owner, 2026-09-02: "already by default off hona chahie, hamare mein on
  rahata hai") - the `?: false` loadFlags reads it with. A DELIBERATE DEPARTURE: AutoTTS's own default is ON (c3/n.java:
  getBoolean("disable_advanced_detection", true)). Do not "restore" it to true.
- With it ON, detectWindowOrSpans takes the detector's first reliable answer and stops - no check that the language is one
  the user enabled, and no script-family fallback; OFF, the answer must be in the enabled set or a.e(cp, n.f) resolves the
  window by its script. ON is the cruder path and can route a span to a language never ticked.

LANGSTORE SLICE OH (2026-12-28): LangStore.kt, the record over backupLanguagesIn. 1 comment block, 2 comment lines out, 1 in,
no code line touched: stripped of comments the file is identical to the tip. One behaviour - where the backup-TTS set lives.

- BACKUP TTS IS A PER-LANGUAGE SETTING (owner, 2026-10-06): the set of iso3 codes it is on for, one comma-separated key, read
  into EasyVoiceTtsService.backupLangs, the static every reader uses. Nothing stored means off everywhere.

LANGSTORE SLICE OI (2026-12-28): LangStore.kt, the record over the notification migration. 1 comment block, 6 comment lines
out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - the new default
reaching a phone that already stores false.

- THE NEW DEFAULT HAS TO REACH A PHONE THAT ALREADY HAS A false (2026-12-25, bug 3). putFlags writes show_notification on
  every persist, so a phone that has ever left a screen holds an explicit false written by the OLD default, and
  `?: notificationDefaultOn()` never applies to it: on Android 17 that phone runs no foreground service and the inbuilt
  voices stay silenced.
- The switch now records that the USER chose (NOTIFICATION_CHOSEN_KEY), so a stored false without that marker is the old
  default and the new default applies once; a phone whose owner turned it off carries the marker and keeps their choice.

LANGSTORE SLICE OJ (2026-12-28): LangStore.kt, the record over where "dedicated engines" is read. 1 comment block, 5 comment
lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - the dedicated
engines switch is loaded with every other setting.

- "Use dedicated engines" is loaded HERE, with every other setting, once per process (2026-12-16). It was read only by the
  service's voice-list loader, and only when that list was still empty, so a process a screen started showed the switch OFF
  on Voice setup and the first save wrote false over the stored true (putVoiceList writes it): a round-trip test lost it in
  10 of 20 such restarts, 0 now.
- AutoTTS reads it in its service only too, and carries the same hole.

LANGSTORE SLICE OK (2026-12-28): LangStore.kt, the record over forgetting an app. 1 comment block, 3 comment lines out, 1 in,
no code line touched: stripped of comments the file is identical to the tip. One behaviour - what deleting an app's
configuration removes.

- An app and everything set up for it, gone: off the list, and every key it has - its language list and the voice of every
  language it ever had, ticked now or not.
- Matched by those exact shapes, so another app whose package merely starts the same way ("com.x" and "com.x_y") is
  untouched.

LANGSTORE SLICE OL (2026-12-28): LangStore.kt, the record over APP_KEY_SHAPES. 1 comment block, 5 comment lines out, 1 in, no
code line touched: stripped of comments the file is identical to the tip. One behaviour - the shapes are a list, one line
each.

- THE SHAPES ARE A LIST, ONE LINE EACH (2026-12-23): the first one-voice-per-app design's six keys (app_<pkg>_engine,
  _locale, _variant, _speed, _volume, _pitch) were retired on 2026-11-10 and are no longer matched - nothing has written them
  since, and an install that still holds them keeps three unused strings rather than losing a setting it can reach.
- A new shape is one line here. "[a-z]{3}" is the language code as the settings key it: three letters, which is what every
  stored row and every engine uses (IsoCodes.toIso3).

LANGSTORE SLICE OM (2026-12-28): LangStore.kt, the record over the engine list's guard. 1 comment block, 4 comment lines out,
1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - no scan in this process
means nothing is written.

- NO SCAN IN THIS PROCESS, NOTHING TO WRITE (2026-09-23). lastScanEngines is filled only by a finished scan, and four screens
  persist in onPause without scanning. Writing then put "end" at engine_0 and handed the running service an EMPTY engine
  list, so the next service start bound only the device language's engine and every other engine - Google on the owner's
  phone - was never bound again. persistVoiceList has always had this guard.

LANGSTORE SLICE ON (2026-12-28): LangStore.kt, the record over the numbered-key reader. 1 comment block, 6 comment lines out,
1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - one reader for a list
stored as numbered keys.

- ONE READER FOR A LIST STORED AS NUMBERED KEYS (2026-12-23). The engine list and the voice list are stored the way AutoTTS
  stored them - engine_0..n-1 with engine_n = "end", voice_0..n-1 with voice_n = "" - and four places parsed that shape by
  hand, each with its own stop rule and none with a bound.
- This is the one parser: it stops on a missing key or on the terminator (an empty value stops it too), and it never reads
  past `limit` entries, so a corrupt or hand-edited file cannot make a startup path loop. The stored shape itself does not
  change: the keys are shared with every saved installation.

LANGSTORE SLICE OO (2026-12-28): LangStore.kt, the record over one commit for the voice rows. 1 comment block, 4 comment
lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - the rows are
collected and committed once.

- ONE COMMIT FOR ALL ROWS (owner, 2026-10-01): this was one synchronous disk write PER ROW - dozens on a language with many
  voices, on the main thread, on every Previous/Next.
- The only read below (the language's own key) happens at index 0, before any write, so collecting the puts and committing
  once leaves the same file. THE STORED COPY IS READ ONLY FOR THAT QUESTION, AND ONLY WHEN NO VOICE WAS PICKED (owner,
  2026-11-20).

LANGSTORE SLICE OP (2026-12-28): LangStore.kt, the record over when a language's own key is written. 1 comment block, 6
comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - the
language's voice key is written on a choice, not on every persist.

- THE LANGUAGE'S OWN KEY IS WRITTEN ONLY ON A CHOICE (2026-09-23). This ran on every persist - every onPause, every
  Previous/Next - so merely opening Voice setup wrote whatever row happened to be first over the configuration: in Google
  mode the rows are Google's alone, so a language set up on any other engine was rewritten to Google, and with Google unread
  the other way round.
- Now it is written when the user picked a voice here, or when nothing was stored yet (the first-use default AutoTTS relies
  on). The order weight is still written every time; it only sorts the list.

LANGSTORE SLICE OQ (2026-12-28): LangStore.kt, the record over persistAll. 1 comment block, 6 comment lines out, 1 in, no
code line touched: stripped of comments the file is identical to the tip. One behaviour - Voice setup's rows are written by
Voice setup alone.

- VOICE SETUP'S ROWS ARE WRITTEN BY VOICE SETUP ALONE (owner, 2026-11-20): currentVoiceRows describes the language last open
  on that screen and stays in memory after the screen is gone, and this function used to write them on every call, so that
  language's voice was written again over any change made since - a "Delete configuration" made after visiting the language
  came back at the next start, and after a pick a move by Invert TTS or by the scan was put back
  (tools/verify/persist/run.sh, "after a visit").

LANGSTORE SLICE OR (2026-12-28): LangStore.kt, the record over persistEverything's single editor. 1 comment block, 4 comment
lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - one commit
instead of seven.

- ONE COMMIT, NOT SEVEN (owner, 2026-10-01): every onPause, and every Previous/Next on Voice setup, made seven synchronous
  disk writes on the main thread, one per part.
- The parts write disjoint keys in the same order into one editor, and the one read among them is of a key none of the parts
  before it writes (tools/verify/persist/run.sh).

LANGSTORE SLICE OS (2026-12-28): LangStore.kt, the record over the queued write. 1 comment block, 5 comment lines out, 1 in,
no code line touched: stripped of comments the file is identical to the tip. One behaviour - the file is the copy, memory is
the truth.

- QUEUED, NOT WAITED FOR (owner, 2026-11-20). Memory is the truth since the settings are read once per process; this is its
  copy on disk. Every leave of four screens and every Previous/Next on Voice setup used to stand the main thread still until
  the file was written (DataStore 1.3.0: 1.0-1.5 ms with nothing changed, ~2.4 ms with one value).
- A process killed within milliseconds of leaving a screen can lose that last change; the file itself is never torn (DataStore
  writes a temporary file and renames it).

LANGSTORE SLICE OT (2026-12-28): LangStore.kt, the record over turning a language back on. 1 comment block, 6 comment lines
out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - one place that clears
both of the ways a language is off.

- ONE PLACE THAT TURNS A LANGUAGE BACK ON (2026-12-24). "A language is off" had TWO carriers: `disabled`, which the Languages
  and Home screens write, and the "Disable" sentinel in `enginePkg`, which the voice setup screen's Disable row writes. Every
  ON path cleared `disabled` and nothing else, so a language switched off from that row and on anywhere else kept enginePkg =
  "Disable", and every consumer returns early on that string, so it never spoke again.
- Every ON path calls this, so a fourth ON path added later cannot forget the sentinel, which is the failure mode that
  produced the bug.

LANGSTORE SLICE OU (2026-12-28): LangStore.kt, the record over loadPlan. 1 comment block, 4 comment lines out, 1 in, no code
line touched: stripped of comments the file is identical to the tip. One behaviour - what one language load needs, under one
lock.

- What one language load needs, under ONE lock (owner, 2026-10-06: "double double ... ek hi bar mein"): available =
  isAvailable(raw), rawEngine = engineFor(raw, modeInt), and locale / engine / variant from voiceTargetFor(lang, modeInt).
- `raw` is the code as the caller passed it, `lang` its iso3; they are usually the same string.

SHAREDSENTENCES SLICE OV (2026-12-28): SharedSentences.kt, the record over the opt-in. 1 comment block, 4 comment lines out,
1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - why the opt-in sits on one
function.

- ULongArray IS STILL EXPERIMENTAL (unsigned ARRAYS are, though ULong itself has been stable since Kotlin 1.5), so the two
  masks below need the opt-in.
- The annotation sits on this function and not on the file because these are the only two declarations that need it.

SHAREDSENTENCES SLICE OW (2026-12-28): SharedSentences.kt, the record over runWords. 1 comment block, 4 comment lines out, 1
in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - where a run's words are cut.

- runWords (tts_engine_core.cpp:2910): the words of [from, to): cut at whitespace, and after a sentence end that a letter
  follows with no space between.
- A full stop between digits ("3.5") ends nothing: a digit after it takes that back.

SHAREDSENTENCES SLICE OX (2026-12-28): SharedSentences.kt, the record over a cased letter written small. 1 comment block, 5
comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - when a
full stop after an abbreviation does not end a sentence.

- A letter of a script with case, written small: after an abbreviation's full stop ("натис. для") the sentence goes on, where
  after a sentence's it would start with a capital (tts_engine_core.cpp:2942).
- "Cased with no lowercase mapping", which is not the platform's LOWERCASE property: 550 differ. CODE_NOTES, "Unicode: the
  platform classes and our tables".

SHAREDSENTENCES SLICE OY (2026-12-28): SharedSentences.kt, the record over a sign that says nothing there. 1 comment block, 4
comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - which
letter is a letter beside a sign its own language does not use.

- A letter beside one sign that says nothing there (tts_engine_core.cpp:2841): Bengali's ra as reph or ra-phala looks like
  Assamese's, and Assamese text has it; Devanagari's candra e after aa is Hindi's other spelling of the candra o, not
  Marathi's candra e.

SHAREDSENTENCES SLICE OZ (2026-12-28): SharedSentences.kt, the record over the letters test. 1 comment block, 7 comment
lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - which languages
the text's letters rule out.

- Which of `langs` write every letter (and CLDR mark) of the text, as bits (tts_engine_core.cpp:2874). A letter none of them
  writes, or a character the table has nothing for, rules nothing out; an open language is never ruled out; 0 when two
  letters rule each other out.
- `lettersOnly`: a word's own letters and marks alone, not the punctuation around them. `fold`: the same letter on another
  keyboard counts too.

SHAREDSENTENCES SLICE PA (2026-12-28): SharedSentences.kt, the record over cld2Unit. 1 comment block, 6 comment lines out, 1
in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - one sentence's CLD2 answer,
and that a null is a failure.

- cld2Unit: CLD2's answer for one sentence, asked with the per-script hint (UNKNOWN wherever two or more enabled languages
  write the script).
- NO ANSWER IS A FAILURE, not a default: the core always has CLD2 in process, so a null here means the port asked something
  the core never asked, and a plausible answer would hide it.

SHAREDSENTENCES SLICE PB (2026-12-28): SharedSentences.kt, the record over cld2Pick. 1 comment block, 4 comment lines out, 1
in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - which of CLD2's names is
taken.

- cld2Pick (tts_engine_core.cpp:3043): the first of `langs` CLD2 names for a sentence - its summary, then its top three, each
  covering at least one percent - that `allowed` allows, and whether that is CLD2's own first answer.

SHAREDSENTENCES SLICE PC (2026-12-28): SharedSentences.kt, the record over the per-slot context. 1 comment block, 5 comment
lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - the language a
script was last read in.

- THE LANGUAGE A SCRIPT WAS LAST READ IN, per slot, for the life of the process; a new language list starts afresh
  (tts_engine_core.cpp:3071).
- A screen reader reads a page and then, label by label, its parts: a label CLD2 cannot be sure of ("ब्लूटूथ", written alike
  in Hindi and Marathi) is read in the language the page was.

ISOCODES SLICE PD (2026-12-28): IsoCodes.kt, the record over the three codes CLD2 spells differently. 1 comment block, 18
comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - CLD2's
code goes to the voice's iso3.

- CLD2 ANSWERS IN ITS OWN SPELLING; THE VOICES USE ANOTHER (owner, 2026-11-06: "Norwegian, Filipino aur Javanese ke code
  jodna ... ab apna design hai to theek ho sakta hai"). CLD2 names Norwegian "no", Tagalog "tl" and Javanese "jw", while the
  installed voices - and Locale - spell them "nb"/nob, "fil" and "jv"/jav. So a span CLD2 named reached neither the enabled
  voice nor the detector's own hint tables, and the text fell to the script's first enabled language (English for a Latin
  set).
- These three send CLD2's code to the voice's iso3; toIso3 feeds BOTH the Kotlin routing and the core's own iso map
  (iso2Pairs -> setIsoMap, so auto mode routes too), and the core's canonicalLanguage() now matches the hint/filter side on
  the same equivalences (nb/no, fil/tl, jv/jw).
- This REPLACES the 2026-09-09 note that left "jw" unhandled for AutoTTS (c3.e) parity: that pair was kept only because rule
  5 then governed detection, and the owner retired rule 5 on 2026-11-03 ("ab apna design hai"). The fourth pre-1989 pair (jw)
  is ours to add now, together with the two code-vocabulary fixes it belongs with.

ISOCODES SLICE PE (2026-12-28): IsoCodes.kt, the record over the script languages. 1 comment block, 5 comment lines out, 1
in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - a language known by its own
three-letter code.

- The language of every script in use today (CLDR's, UnicodeTables): one of three letters with no ISO 639-1 code (sat, mni,
  lif ...) is known by itself, as codesWithoutIso2 are, so a span the detector names after its script reaches that language's
  voice (owner, 2026-10-16).
- Nothing the tables above already know is touched.

ISOCODES SLICE PF (2026-12-28): IsoCodes.kt, the record over normalizeTag. 1 comment block, 4 comment lines out, 1 in, no
code line touched: stripped of comments the file is identical to the tip. One behaviour - the tag is split by the library.

- KOTLIN'S OWN SPLIT AT THE FIRST SEPARATOR (2026-12-23). The loop that walked the tag to find the first '-' or '_' was
  substringBefore written out by hand.
- "en-US" and "en_US" both answer "en", and a tag that starts with a separator still answers "" exactly as the loop did.

ISOCODES SLICE PG (2026-12-28): IsoCodes.kt, the record over foldChinese. 1 comment block, 9 comment lines out, 1 in, no code
line touched: stripped of comments the file is identical to the tip. One behaviour - the Chinese fold lives in one place.

- THE CHINESE FOLD, IN ONE PLACE (2026-12-25). Mandarin, Literary Chinese, Gan and Hakka are named "zho" to an engine that
  offers Chinese; the other Chinese variants (wuu, hsn, cjy, nan, mnp) are NOT folded and never were. Four sites outside this
  file - EngineFinder.iso3Of, EasyVoiceTtsService.localeIso3 and its stored-tag path, and LangStore.loadModeLangs - carried
  their own copy of exactly this test, character for character. They now call this.
- It takes and returns any string unchanged unless it is one of the four: the call sites pass the three-letter code an engine
  reported, and the fold answers the same for every input the old copies saw, two-letter codes and the empty string included
  (tools/verify/toiso3's fold table, which is a gate).

ISOCODES SLICE PH (2026-12-28): IsoCodes.kt, the record over localeOf. 1 comment block, 10 comment lines out, 1 in, no code
line touched: stripped of comments the file is identical to the tip. One behaviour - the current Locale factory where the
phone has it.

- EVERY LOCALE THE APP BUILDS GOES THROUGH HERE, with the CURRENT method wherever the phone has it (owner, 2026-10-13: "jo
  old method hai vah saari mat use karo ... jitni bhi new method hai vah saari use karo"). Locale.of is the factory that
  replaced the constructors (Java 19; Android from API 36).
- Below Android 16 the constructor is the only way to build a Locale from these three parts (Locale.Builder rejects what
  engines actually send, such as three-letter countries), so a phone on Android 16+ uses the new method and an older one the
  method it has. Both build the same object: BaseLocale.getInstance with the same old-ISO-code conversion and the same
  compatibility extensions (checked: tools/verify/toiso3 runs both over every code the app meets).

ISOCODES SLICE PI (2026-12-28): IsoCodes.kt, the record over the iso3 code cache. 1 comment block, 12 comment lines out, 1 in,
no code line touched: stripped of comments the file is identical to the tip. One behaviour - a code's answer is remembered,
bounded, and computed by the cache itself.

- A LANGUAGE CODE AS THE SETTINGS AND THE ENGINES KEY IT: three letters. A two-letter code becomes its ISO 639-2 code through
  Locale, anything else is kept as it is, and the Chinese macrolanguage codes fold to "zho".
- Called several times per chunk with the same few codes. A code's answer never changes within a process (Locale's ISO tables
  are fixed), so it is remembered: a two-letter code built a Locale and looked it up every time (owner, 2026-10-01). Same
  answers - tools/verify/toiso3.
- Bounded, because a client could send endless odd codes: androidx.collection's LruCache (owner, 2026-11-19: "manual code
  likhane ki jarurat nahin hai"), which computes a missing answer itself (create) and keeps the 512 codes used most recently,
  where the hand-written cap kept the first 512 it ever saw for good.

ISOCODES SLICE PJ (2026-12-28): IsoCodes.kt, the record over the separator before the lookup. 1 comment block, 8 comment
lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - the part before
the first separator is looked up.

- THE PART BEFORE THE FIRST '-' OR '_' FIRST, because that is what the core's toIso3 did (tts_engine_core.cpp:1744, "One
  copy: the part before any '-' / '_'"). This function did not, and the windowed detector reads it through
  PortDirect.windowed: a detected "zh-Hant" or "sr-ME" was answered as itself, matched no ISO3 set (which holds "zho" and
  "srp"), and routed as if the phone had no voice for it. The core answered "zho" and "srp".
- A code with no separator, and a three-letter code the maps do not know, still answer exactly what they answered before - the
  case is left alone too, which is the core's one difference that no caller can reach, because every caller lowercases first
  and the harness pins the uppercase answers as they are.

ISOCODES SLICE PK (2026-12-28): IsoCodes.kt, the record over the owner's map before ICU. 1 comment block, 9 comment lines
out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - which table answers a
code first.

- THE OWNER'S MAP FIRST, then ICU: "no" must answer "nob", not ICU's "nor". The core was handed this map through setIsoMap
  (iso2Pairs), so the core's toIso3 answered "nob" and this seam did not - the owner's Norwegian fix (2026-11-06) was
  bypassed exactly where the windowed detector asks. The map is the app's own decision about three codes CLD2 spells
  differently; ICU is the fallback for a two-letter code the map does not carry, which is what this function did for every
  code before.
- ONLY FOR THE SPELLING THE APP AND CLD2 USE. toIso3 lowercases the code it is given (normalizeTag), and this function must
  keep answering an uppercase code exactly what it answered before - no caller can reach the difference, since every caller
  lowercases first, and the harness pins those answers as they are. So the map is consulted for a code that is already lower
  case, and ICU for anything else.

ISOCODES SLICE PL (2026-12-28): IsoCodes.kt, the record over the per-Locale ICU answer. 1 comment block, 20 comment lines
out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - a Locale's ISO3
language and country, asked of ICU once per value.

- A LOCALE'S ISO 639-2 LANGUAGE AND ISO 3166 ALPHA-3 COUNTRY, asked of ICU once per Locale value (owner, 2026-11-20: "jo bhi
  item mili hai sabhi fix kar do"). On Android both getters are NATIVE ICU calls for a two-letter code: libcore's Locale.java
  answers getISO3Language with ICU.getISO3Language(lang) and getISO3Country with ICU.getISO3Country("en-" + region), and both
  are `native` in libcore/icu/ICU.java (read in AOSP main, 2026-11-20); a three-letter code is returned without them.
- WHY IT WAS WORTH IT: one language switch asked them three to nine times for the same two Locales, every
  mix/multilingual/dual utterance asked them for the phone's own Locale, and the scan asked them twice for every entry it
  compared a voice with. A Locale value's answer never changes (it depends only on the language or the region), so it is
  kept: the first call asks ICU, every later one reads memory.
- NO_CODE REMEMBERS "the getter threw" (MissingResourceException for a code ICU does not know), and the two functions throw
  again then, so every caller keeps the answer its own catch gave - same value or same failure as calling the getter itself
  (tools/verify/isocache). Bounded like iso3OfCode, with androidx.collection's LruCache.
- The one-time tables built from Locale.getISOLanguages/Countries (IsoCodes' own maps, LangStore.twoLetterOf, VoiceRows'
  country map) and iso3OfCodeUncached, the code cache's own compute, still ask the getters: each asks once per code and keeps
  the result itself.

SERVICE SLICE KW (2026-12-28): EngineFinder.kt, the record over Unavailable. 1 comment block, 13 comment lines out, 1 in, no
code line touched: stripped of comments the file is identical to the tip. One behaviour - the mark on an engine the platform
will not connect us to.

- AN ENGINE THAT IS INSTALLED AND THAT THE PLATFORM WILL NOT CONNECT US TO (owner via main, 2026-12-23). pkg is the engine
  we were actually bound to: the scan sees the silent fallback (the 3-arg constructor hands back a client on the platform's
  default engine when the engine asked for will not connect), and the voice list says so on that engine's row, because a
  silent fallback the user never hears about is the complaint itself. IN MEMORY ON PURPOSE: a fresh process rescans and
  rebuilds this, and a stale mark is worse than no mark. Cleared by the next scan that reads the engine, and by a package
  change (forget).
- TWO REASONS, BECAUSE THEY ARE TWO DIFFERENT THINGS TO A USER: an engine the framework cannot see at all, and an engine
  that was asked for and handed back as another. The advice differs - one is only the engine's own developer's to fix, the
  other can change on its own - so the mark carries which one it is.
- A DATA CLASS so a second scan that finds the same reason does not count as a change: compared by value, an unchanged mark
  neither bumps the version nor logs again.

SERVICE SLICE JH (2026-12-28): EasyVoiceTtsService.kt, the record over appVoiceMemo. 1 comment block, 4 comment lines
out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - where the app's
voice for a language is decided.

- ONE decision per language for the whole utterance, so a first-chunk load below and the forcing after the split cannot
  disagree: the app's voice when one is chosen and its engine is one we hold (ready or still starting), else null - the
  language's main voice.
- A dead or uninstalled engine therefore costs the app its own voice, never the speech.

SERVICE SLICE JD (2026-12-28): EasyVoiceTtsService.kt, the record over applyForegroundSetting. 1 comment block, 6 comment
lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - what
switching "Show persistent notification" does, and what it no longer does.

- Switched on one of the app's own screens (the Advanced tab). ON: a start is sent while the screen shows, so the
  foreground service begins now rather than on the next utterance in the background. OFF: only a running service is told,
  so switching it off never creates one just to stop it again.
- OFF ended the STARTED state too from 2026-11-06 to 2026-11-11 (stopSelf). It no longer does: the service keeps itself
  started while it is in use, so that Android restarts it after a kill (keepStarted), and OFF only drops the foreground
  state and its notification.

SERVICE SLICE IT (2026-12-28): EasyVoiceTtsService.kt, the record over disableAdvancedFlag's initializer. 1 comment
block, 5 comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One
behaviour - why the advanced-detection switch starts OFF.

- OFF, AS THE STORE LOADS IT AND AS THE OWNER ASKED (2026-12-24). This initializer said `true` while LangStore's loadFlags
  reads the key with `?: false`, so on a fresh install the app ran the CRUDER detection path - the detector's first answer,
  with no check that the language is one the user enabled - until a stored value arrived to correct it.
- The owner's instruction is written where the load is (LangStore: "arrives OFF ... do not restore it to true"); this
  field was the one place that disagreed.

SERVICE SLICE IJ (2026-12-28): EasyVoiceTtsService.kt, the record over this utterance's identity. 1 comment block, 8
comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
where the identity is taken, and where a stop from before it is answered.

- THIS UTTERANCE'S IDENTITY, for the rest of this method and for every closure it creates, taken in the SAME monitor
  entry that resets the flags (owner, 2026-11-04). Separately, a late step of the utterance before (a posted next chunk)
  could run between the two, find the flags cleared and the generation still its own, and speak.
- stoppedBeforeStart: an onStop() came after the last utterance ended and before this line - see stopsSeen. It is
  answered in speakChunk, at the first chunk, where the callback can be asked (2026-12-25).

SERVICE SLICE HZ (2026-12-28): EasyVoiceTtsService.kt, the record over the prefetch after a switch. 1 comment block, 7
comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
why a prefetch is dropped when the retry has just loaded the language elsewhere.

- A PREFETCH IS "THE LAST LOAD", and it is only reusable while it still is: switchToAlternative has just loaded this
  chunk's language on another engine and moved engineIndex there.
- Kept, the next chunk would be spoken (or queued ahead) on the engine this retry chose, with the language loaded on a
  different one. Dropped, the next chunk loads again - and the retry's own speak() starts that load at once. The same for
  an app's voice loaded ahead (prefetchAppVoice).

SERVICE SLICE HO (2026-12-28): EasyVoiceTtsService.kt, the record over the span's resolved type. 1 comment block, 8
comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
how a chunk's type decides which language it is read in.

- AutoTTS BRANCHES ON THE TYPE d0.t RESOLVED, never on what the text looks like. A type of 3, 4 or 5 survives only when
  that mode int is 3 ("Specific language"), and the caller then maps 3 -> K, 4 -> M, 5 -> O, which is already the
  language the segmenter put in this chunk.
- Types 0, 1 and 2 all go to clsCLD2.e, and modes 1 and 2 rely on that: the segment was re-typed so it MERGES with the
  Latin or the non-Latin run and is detected together with it.

SERVICE SLICE HE (2026-12-28): EasyVoiceTtsService.kt, the record over enabledIso2. 1 comment block, 7 comment lines
out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - why the enabled
set is one HashSet for the life of the process.

- c3.n.f: ONE HashSet FOR THE LIFE OF THE PROCESS, cleared and refilled by s0() rather than replaced. That is not a
  detail - a HashMap's table never shrinks on clear(), so the iteration order of a later refill depends on how large the
  set has ever been.
- The order decides WHICH 64 codes survive nativeSetLanguageHints' cap when more than 64 languages are enabled; a fresh
  HashSet each time would always iterate at the small table size and keep a different 64.

SERVICE SLICE GV (2026-12-28): EasyVoiceTtsService.kt, the record over the lookup AutoTTS makes and throws away. 1
comment block, 5 comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip.
One behaviour - why no language is asked for here any more.

- AutoTTS ASKS Q(lang) HERE AND DISCARDS THE ANSWER: it feeds only a fallback by segment type that cannot fire, every
  chunk of these modes carrying a language and a type of -1. Its log lines were the one effect.
- With the language index (2026-11-19) the lookup is not made at all.

SERVICE SLICE GL (2026-12-28): EasyVoiceTtsService.kt, the record over findAppBackup. 1 comment block, 5 comment lines
out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - which engine an
app's backup TTS picks.

- AN APP'S BACKUP TTS (per-app voice, 2026-11-10, second pass: the app's voice screen has every option the main one
  has). The same search as the main Backup TTS - findBackupEngine: the last scan's voices, then every live engine,
  loaded at "*Default" - and the engine found is set up for the APP's language (setUpAppAlternative), never the main one.

SERVICE SLICE FR (2026-12-28): EasyVoiceTtsService.kt, the record over the entry line. 1 comment block, 8 comment lines
out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - what arrives is
logged before anything can return, so a request that leaves no line can be placed.

- WHAT ARRIVED, BEFORE ANYTHING CAN RETURN (2026-12-27, matrix #87). t4e's request produced no line of any kind on seven
  API levels, and every path in this service that answers a client or refuses one logs when it does - so a request that
  logs nothing either never reached this method or left it before the first line, and nothing outside the service can tell
  those two apart. This is that boundary, and it is here rather than deeper because every other line this path writes is
  downstream of it: a request that logs this line and then nothing has an early return to find, and a request that never
  logs it was never delivered to us at all. It names the id the client gave and the callback's class, which is the one fact
  that decides what the rest of the path will do with the request. workStart is read before it so the timing is not
  charged for the log.

SERVICE SLICE FQ (2026-12-28): EasyVoiceTtsService.kt, the record over appRoutesLanguage. 1 comment block, 8 comment
lines out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - one
predicate answers "is this language the app in front's own?", because three copies of it drift apart.

- IS THIS LANGUAGE THE APP IN FRONT'S OWN? (J-11, 2026-12-23) The same test was written out three times - in
  hasEngineForLang, in languageForDetectedRun and in the auto branch of buildMixChunks - with the same shape, which is how
  the three drift apart. One predicate, beside the field it reads: appRoutedLangs is replaced whole at the top of every
  utterance on the synthesis thread, and every reader of it is on that thread. The isNotEmpty() the three copies carried
  is gone because an empty set contains nothing: the two tests answer the same.

SERVICE SLICE FP (2026-12-28): EasyVoiceTtsService.kt, the record over taking a client away. 1 comment block, 7 comment
lines out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - a scan's
omission is not enough to take a live engine's client away; the package manager has to agree.

- AND ONLY WHEN THE PACKAGE MANAGER AGREES (2026-12-24): a scan can leave an engine out for a moment (mid-update it is
  briefly not a TTS service, and publishScan already adds those back), and taking a live engine's client away on the
  strength of one omission is how a language goes silent for no reason. The scan says which engines it kept; the package
  manager says whether the package is really gone.
- KNOWN GONE, not "not installed" (2026-12-24): with UNKNOWN read as absent, one unreadable answer would take a live
  engine's client away.

SERVICE SLICE FO (2026-12-28): EasyVoiceTtsService.kt, the record over pendingClients. 1 comment block, 7 comment lines
out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - clients whose init
has not arrived are held, so onDestroy can release them too.

- CLIENTS WHOSE INIT HAS NOT ARRIVED (2026-11-21). Built by the startup walk and by a restore, held by their cell until
  their init hands them to a wrapper. onDestroy shut down only what the wrappers hold, so a client still connecting then
  was never released, and its late init - on a dead service - put it into the pool and started the walk's second wave: new
  clients and keep-alive bindings after onDestroy, none of them ever released. Main looper only.

SERVICE SLICE FN (2026-12-28): EasyVoiceTtsService.kt, the record over onLiveClientFailed. 1 comment block, 8 comment
lines out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - a live
client that answers nothing to the scan is dead, and is handled like a refused speak.

- THE SCAN FOUND OUR READY CLIENT NOT ANSWERING (EngineFinder, through the companion). It read getVoices() on the client
  liveClient handed it and got nothing back, which a connected client never answers (an engine with no voices answers an
  empty set). Same evidence as a refused speak, and the same handling: clientIsDead takes the client out of use and asks
  for the engine's restore, which runs now if our binding sees the engine's process up and otherwise when that process
  comes back. The scan's own answer restores nothing (owner, 2026-11-19; see easyVoiceChosen).

SERVICE SLICE FM (2026-12-28): EasyVoiceTtsService.kt, the record over the release that is not undone. 1 comment block, 7
comment lines out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - the
release stands, and the very next line must not restore the same instance.

- AND THEN IT IS NOT RESTORED (2026-12-24, his 1215 log). The release decides "this engine instance has no voices" and the
  very next line used to refresh it: clientIsDead -> restoreEngine -> bindEngineKeepAlive on the SAME instance, which is
  the connection the release had just dropped. That is how a release is defeated - his log shows the guard saying "not
  released again" eight times over sixteen restores and no first sound from Google at all. So the decision stands: the
  client is shut down and left, and the system gets its chance to build a fresh engine. The next load asks again; if it
  answers, we speak.

SERVICE SLICE FL (2026-12-28): EasyVoiceTtsService.kt, the record over voicesOf. 1 comment block, 6 comment lines out,
2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - one voice-list read
answers every reader in a load.

- THE ENGINE'S VOICE LIST, READ ONCE PER LOAD. The three readers below (this one, a refused setLanguage, a refused
  setVoice) ask the same client the same question inside one load, so the first read answers for all of them. What can
  change an engine's list between those points is a voice-data install (its own broadcast, which starts a new load) or the
  client being replaced (cleared by forgetClientState); neither can happen between two reads of one load.

SERVICE SLICE FK (2026-12-28): EasyVoiceTtsService.kt, the record over piperChoice. 1 comment block, 7 comment lines
out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - the in-app voice
the last load chose is held instead of an engine index.

- THE IN-APP VOICE THE LAST LOAD CHOSE (owner, 2026-11-25: inbuilt Piper voices; since 2026-12-03 Piper's alone), or null
  when it chose an engine's client. Such a voice is no engine in the pool: loadVoice sets this instead of engineIndex
  (which it sets to -1), and speakChunk speaks the chunk through PiperEngine - its key, and the speaker of a Piper voice
  with several. Like engineIndex it is "the last load": the prefetch of the next chunk sets it.

SERVICE SLICE FJ (2026-12-28): EasyVoiceTtsService.kt, the record over the notification's title. 1 comment block, 4
comment lines out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - the
one word the app says outside a screen is a resource, and the icon half of the audit item is not.

- THE ONE WORD THE APP SAYS OUTSIDE A SCREEN, NOW A RESOURCE (2026-12-27, audit item 8). It was a literal here and the only
  string in the app that no resource held, so nothing could reach it. The words are unchanged: the same title, in
  strings.xml. The ICON half of that item is not in this patch - a monochrome drawable and how it reads in the shade are a
  device check, not a string.

SERVICE SLICE FI (2026-12-28): EasyVoiceTtsService.kt, the record over RESTORE_INIT_BOUND_MS. 1 comment block, 5
comment lines out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - why
a restore's init gets 30 s, and how the number is meant to be replaced.

- HOW LONG A RESTORE'S INIT MAY TAKE BEFORE THE CLOCK GIVES IT UP (J-21). It is 30 s because EngineFinder's scan uses 30 s
  and that is the only number the app had; it is NOT derived from anything. The restore logs the time every init actually
  took (RestoreInitListener), so a week of the owner's own use can set this above the slowest legitimate answer instead of
  guessing it.

SERVICE SLICE FH (2026-12-28): EasyVoiceTtsService.kt, the record over setVoiceFailed's answer. 1 comment block, 9
comment lines out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - what
setVoiceFailed's true and false each mean.

- setVoice FAILED. Its -1 is ERROR, which is both runAction's dead-client answer and a live engine refusing that voice (not
  downloaded, or gone since the scan). The same test as setLanguageFailed tells them apart: a client that still answers
  getVoices() through its own engine is kept, because a restore cannot give an engine a voice it does not have.
- TRUE when the ENGINE ANSWERED - it listed voices - and only the name was refused: the client is kept. FALSE when it has
  not answered: a client with no connection is dead and its restore is asked for, and one that lists NO voices is a cold
  engine, which is let go of so the system can build it fresh.

SERVICE SLICE FG (2026-12-28): EasyVoiceTtsService.kt, the record over voicePath. 1 comment block, 5 comment lines out,
2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - the log says which of
three ways chose the client's voice.

- WHICH OF THE THREE WAYS CHOSE THIS CLIENT'S VOICE, for the utterance log line: a recorded voice set by name, the engine's
  own default name for the language (2026-12-23), or the language itself (setLanguage). A log then says at a glance whether
  the name path carries the load, and the owner's -2 case shows as "by the engine's own default name" after the first
  success instead of as a refusal.

SERVICE SLICE FF (2026-12-28): EasyVoiceTtsService.kt, the record over probeTrackRate. 1 comment block, 8 comment lines
out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - the rate the
late-stop probe opens its track at, and why it is not one of ours.

- THE RATE THE LATE-STOP PROBE OPENS THE UTTERANCE'S OWN TRACK AT, AND WHY IT IS NOT A RATE OF OURS (2026-12-25). The probe
  has to call start(), which takes a rate, before any sound of this utterance exists - and the track carries NONE of our
  sound (it plays on the engine's own track or the player's), so the only honest rate for it is the device's own output
  rate. requestRate IS NOT THIS: it is `(request?.speechRate ?: 100) / 100.0f`, the client's speech-rate PERCENTAGE, a
  speed multiplier that names no Hz - 1.0f passed here is one frame per second. SynthesisRequest has no sample-rate field.
  It cannot become a playback rate later either: once the callback has been started the direct sink is excluded by its own
  condition, so every piece still goes to the track that carries it, at the voice's own rate.

SERVICE SLICE FE (2026-12-28): EasyVoiceTtsService.kt, the record over done() for a playback client. 1 comment block, 5
comment lines out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - a
playback client that never reported started is still a success, and done() alone answers it.

- SPOKEN, AND THE CLIENT IS A PLAYBACK CLIENT: a wrapped engine never receives its own sound - our service calls Google
  TTS's speak() as an ordinary client, Google plays through its own AudioTrack in its own process and hands its client
  progress callbacks only - so hasStarted() false is the NORMAL shape here, not a failure. done() alone is success: the
  person heard the sentence, and telling the client error() after that is the worst thing this method can do.

SERVICE SLICE FD (2026-12-28): EasyVoiceTtsService.kt, the record over iso3Memo. 1 comment block, 5 comment lines out,
2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - a chunk's ISO3 is
worked out once and kept with the language it came from.

- toIso3(lang) worked out once per chunk (owner, 2026-10-06): the prefetch, the queue-ahead, speakChunk and onDone each
  converted the same chunk's language again. Keyed by `lang` itself, so a chunk whose language is reassigned converts the
  new one; one immutable pair, so a reader on another thread sees a key and its value together or neither.

SERVICE SLICE FC (2026-12-28): EasyVoiceTtsService.kt, the record over applyAppLanguages' early return. 1 comment block,
5 comment lines out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
nothing is sent when nothing changed since the last call.

- NOTHING CHANGED SINCE THE LAST CALL (owner, 2026-11-20): the same app languages (the caller keeps an equal set as the
  same object) over the same main sets (every push replaces them) with the core still holding what that call sent. Every
  utterance with an app in front copied the main sets, compared them and built the hints again.

SERVICE SLICE FB (2026-12-28): EasyVoiceTtsService.kt, the record over the language hints. 1 comment block, 6 comment
lines out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - the same
hints in the same order are not sent again.

- THE SAME HINTS IN THE SAME ORDER ARE NOT SENT AGAIN (owner, 2026-10-01). setLanguageHints builds a new HintState, and a
  new HintState drops the native CLD2 answer cache's span table - so every screen resume, which rebuilds an identical
  list, emptied the cache the next utterance would have hit. Order is compared, not just membership: it decides which 64
  survive the native cap.

SERVICE SLICE EZ (2026-12-28): EasyVoiceTtsService.kt, the record over walkList. 1 comment block, 8 comment lines out,
2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - the startup walk
indexes its own copy of the engine list, not the one the settings screens replace.

- THE WALK OWNS ITS LIST (2026-09-23). The walk indexes a list by initializingIndex across many main-looper messages, and
  it used to index the companion's engineList - which LangStore.persistEngines REPLACES from the settings screens in this
  same process. A scan finishing mid-walk swapped the list under it, so the next step constructed the wrong engine at the
  wrong index, or ran off the end and left every later engine at state 0 for the life of the process. The walk takes a
  copy and reads only that.

SERVICE SLICE EY (2026-12-28): EasyVoiceTtsService.kt, the record over the speak thread. 1 comment block, 7 comment
lines out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - every step
after an utterance's first chunk runs on one thread, and nothing else does.

- THE SPEAK THREAD (owner, 2026-10-01). Every step of an utterance after its first chunk - the next chunk, the prefetch,
  the chunk queued ahead, the hand-over after an error or an engine's death - runs here, one at a time, as it used to on
  the main looper. Those steps share currentPair, the queue and the queued chunk without locks, so they must stay on ONE
  thread; this one does nothing else, so the settings screens, a restore or a scan on the main thread can no longer hold
  the next chunk up.

SERVICE SLICE EX (2026-12-28): EasyVoiceTtsService.kt, the record over feedPortSettings. 1 comment block, 8 comment
lines out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - the ported
setters are fed in parallel and a failure there must not stop speech, and the helper sits at file scope.

- THE KOTLIN STATE IS FED IN PARALLEL, AND A FAILURE THERE MUST NOT STOP SPEECH (2026-12-25). The native path is still the
  one that answers in this commit, so anything thrown while feeding the ported setters would turn a working utterance into
  a crash and gain nothing.
- AT FILE SCOPE ON PURPOSE. It was first written inside the class, and three of the five call sites live in the companion
  object, which cannot see an instance method: the app compile said so in as many words - "Unresolved reference
  'feedPortSettings'" three times, at the three companion call sites, while the two in the class resolved. A helper both
  halves of one file call belongs to neither of them.

SERVICE SLICE EW (2026-12-28): EasyVoiceTtsService.kt, the record over notificationDefaultOn. 1 comment block, 7 comment
lines out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - on API 37
and above the persistent notification starts ON, and one function answers that question.

- ANDROID 17 AND ABOVE: THE FOREGROUND SERVICE IS THE DEFAULT (2026-12-24, the build the owner asked for). From API 37 the
  platform silences an app's own audio playback unless a foreground service of type mediaPlayback is up while the app is in
  the background, so "Show persistent notification" is ON there from the start rather than OFF; below 37 nothing changes,
  because nothing there needs it and the switch is the owner's choice. One place answers the question, so the stored
  default, the field's own initial value and any later reader cannot disagree.

SERVICE SLICE EV (2026-12-28): EasyVoiceTtsService.kt, the record over startFromVisibleMoment. 1 comment block, 6
comment lines out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - the
start made at a moment the platform counts, and that it adds to the others rather than replacing them.

- THE START THAT HAPPENS WHILE THE APP IS VISIBLE (owner, 2026-12-23, via main: "for foreground services there are already
  APIs ... use them"). While-in-use capability is conferred by starting the service while the app is on screen, and today
  every other start is a background one: from onCreate after TalkBack binds us, and from recallWhenBound. This is the same
  start made at a moment the platform counts, and it is ADDITIVE - nothing is removed, because the started state is what
  makes the system restart us after a kill. Whether it can be the only start is a measurement (open the app, leave it, kill
  it, see whether the service comes back), not an opinion.

SERVICE SLICE EU (2026-12-28): EasyVoiceTtsService.kt, the record over liveClientFor. 1 comment block, 8 comment lines
out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - the scan reads a
live engine through the client we already hold instead of binding a second one.

- THE SCAN READS A LIVE ENGINE THROUGH THE CLIENT WE ALREADY HOLD (owner, 2026-10-01). EngineFinder built a NEW
  TextToSpeech per engine for every scan - the background scan right after a cold start included, so every engine was
  bound twice exactly while the first utterances waited. A client that is ready (state 2), not mid-restore and still bound
  to its own engine answers getVoices the same way; the scan reads it off the main thread and never shuts it down.
  Anything less than that and the scan builds its own client, as before.

SERVICE SLICE ET (2026-12-28): EasyVoiceTtsService.kt, the record over onTrimMemory's suppression. 1 comment block, 8
comment lines out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - the
annotation goes on the function, not on the first read.

- THE SUPPRESSION COVERS THE WHOLE FUNCTION, NOT ONE STATEMENT (2026-12-23, run #1163). TRIM_MEMORY_RUNNING_CRITICAL,
  TRIM_MEMORY_COMPLETE and TRIM_MEMORY_RUNNING_MODERATE are ALL deprecated in API 35, and the annotation sat on the first
  val only, so -Werror failed the build on the MODERATE read while the deprecated-API gate counted the file's suppressions
  and passed: a gate that counts per file cannot see which line an annotation covers, and the compiler can. One annotation
  on the function covers both reads, and the count in tools/check/deprecated-allowlist.txt stays three.

SERVICE SLICE ES (2026-12-28): EasyVoiceTtsService.kt, the record over the foreground-read line. 1 comment block, 7
comment lines out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - why
the one number the owner asked for is logged at INFO.

- AT INFO, NOT DEBUG (2026-12-23). This is the one number the owner asked for - how long the app-in-front read takes -
  and debug never reaches logcat, so a phone's log could not show it: the harness wrote the logging switch into the app's
  own store, correctly, and the line still never appeared because the file log is only written when that switch is on.
  One line per utterance, the same precedent as the recall line and the playback trace. The switch still governs
  everything else.

SERVICE SLICE EQ (2026-12-28): EasyVoiceTtsService.kt, the record over the running service. 1 comment block, 6 comment
lines out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - what the
running reference is for, and why it is weak.

- THE RUNNING SERVICE, WEAKLY, for the settings scan (EngineFinder, same process): it reads engines through our live
  clients, hands their voices over, reports a live client that does not answer, and says when it has finished. Weak and
  cleared in onDestroy, so it never keeps the service alive - the 2026-09-10 appCtx leak was a STRONG static reference to
  it.

SERVICE SLICE EP (2026-12-28): EasyVoiceTtsService.kt, the record where the first-sound stamp used to be. 1 comment
block, 6 comment lines out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One
behaviour - the first sound is not timed here any more, and why.

- THE ENGINE'S FIRST SOUND IS NOT TIMED HERE (2026-12-25). The stamp this read was gated on the logging switch, so a
  logged run was a different program; it is one of the three flag branches that did not come back with the log. The
  listener routes the engine's own audio through unchanged, and the latency workstream reintroduces the measurement with
  a consumer (todo-01MAGHCW7P8SD78GTCAZMDC10N).

SERVICE SLICE EO (2026-12-28): EasyVoiceTtsService.kt, the record over the dropped request that the client stopped
itself. 1 comment block, 6 comment lines out, 2 in, no code line touched: stripped of comments the file is identical to
the tip. One behaviour - why nothing is called on the callback when the client asked for the stop.

- NOTHING IS SENT, AND THAT IS NOT SILENCE: the client's own onStop is its answer. done() here would be inert rather than
  harmful - FileSynthesisCallback.done() and PlaybackSynthesisCallback.done() both return errorCodeOnStop() at their first
  STOPPED check, before mDone is set and before any dispatch, on android-11.0.0_r1 and on master alike - but calling it
  would record "answered" against a request the framework already answered. error() is the one that WOULD be harmful: it
  assigns mStatusCode, and the client would get onError for the interrupt it asked for.

SERVICE SLICE EM (2026-12-28): EasyVoiceTtsService.kt, the record over queueNextAhead's guard. 1 comment block, 7
comment lines out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
why the whole of queueNextAhead is wrapped, and what the catch has to undo.

- A THROW HERE MUST NOT KILL THE SPEAK THREAD (service audit C3, 2026-12-23). This runs on the speak HandlerThread's
  looper, and an uncaught exception there ends that thread for good: the first chunk speaks, the rest of the text never
  does, and only force-stopping the app brings it back - "bolte bolte ruk jata hai, force stop karke phir chalta hai". The
  body makes real binder calls (boundEngineOf reads a field through reflection, tts.speak crosses the binder) with no
  guard of its own. handingAhead is cleared on the way out because a throw between setting it and publishing the chunk
  ahead leaves the parked synthesis thread waiting for a hand-over that never comes.

SERVICE SLICE EL (2026-12-28): EasyVoiceTtsService.kt, the record over the one line per utterance. 1 comment block, 7
comment lines out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
what the per-utterance line says, and why it costs no call.

- ONE LINE PER UTTERANCE, AND IT ANSWERS THE QUESTION THREE OF US ARGUED ABOUT (owner via main, 2026-12-23): which voice
  is speaking and at what rate. It reads only values already in hand - the requested variant, the voice this client is
  KNOWN to hold, and the rate/pitch multipliers - so it adds no binder call: asking the client for its voice (voiceNow)
  would marshal the whole voice list on the speaking path, which is the cost this app has spent the day removing. The
  ENGINE'S OWN OUTPUT RATE IS NOT PRINTABLE from a chained client - the engine plays its own audio - so the line prints
  the callback rate we would declare for our own sound, and says so.

SERVICE SLICE EK (2026-12-28): EasyVoiceTtsService.kt, the record over the engine-settled ticks. 1 comment block, 6
comment lines out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - a
Test waits on its own screen for its engine, and the synthesis thread never does.

- THE TEST BUTTON WAITS ON ITS OWN SCREEN (2026-12-11). Ticks every time an engine of the running service answers
  (engineSettled); Voice setup collects it with coroutines and asks engineStarting again on each tick, so a Test of a
  voice whose engine is still starting is spoken once that engine has answered, and the synthesis thread - which the
  screen reader shares - never waits for it.

SERVICE SLICE EJ (2026-12-28): EasyVoiceTtsService.kt, the record over the prefetch's engine check. 1 comment block, 6
comment lines out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
the prefetch loads a language only on the engine that is speaking.

- NEVER INTO ANOTHER ENGINE'S SENTENCE (2026-12-24, his 1215 log at 08:56:29.836). This prefetch loads the NEXT chunk's
  language while the current one is still playing - which is right when the next chunk goes to the SAME engine, and wrong
  when it goes to another: the load is a setVoice and a setLanguage into that engine from inside someone else's
  utterance, and it was the FIRST thing we ever did to Google in that session. A different engine waits for its own turn:
  the next utterance's load starts the moment this one ends (onDone -> speakChunk), so nothing is lost but the overlap.

SERVICE SLICE EG (2026-12-28): EasyVoiceTtsService.kt, the record over the binder-thread guard. 1 comment block, 8
comment lines out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
why the whole of this callback is inside a try.

- THE BINDER-THREAD HALF IS GUARDED TOO (2026-09-11). This is the engine's own oneway callback, so an escape is logged by
  Binder.execTransact and does NOT crash - it just stops. And stopping here is the hang: the post below is what ends the
  utterance when the queue is empty and what starts the next chunk, so losing either leaves the synthesis thread parked
  with no callback left to come.

SERVICE SLICE EF (2026-12-28): EasyVoiceTtsService.kt, the record over the chunk being spoken. 1 comment block, 9
comment lines out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
the chunk is kept while it is being spoken, so a failing engine can hand it over.

- THE CHUNK BEING SPOKEN, KEPT SO A FAILING ENGINE CAN HAND IT OVER (owner, 2026-09-23: "usi dauran ... turant usi kshan
  per"). When the engine the chunk went to fails it - onError, speak() failing, its process dying, its client re-bound
  elsewhere, or no client at all - the same chunk is put back at the head of the queue and spoken again on the engine
  switchToAlternative chooses, which also updates the setting. Every engine that failed this utterance is excluded from
  the search, so it always ends; the id gets a retry suffix, so a late callback from the failed engine cannot match the
  new attempt.

SERVICE SLICE EE (2026-12-28): EasyVoiceTtsService.kt, the record over handingAhead. 1 comment block, 11 comment lines
out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - the window
between a chunk leaving the queue and being published as the one ahead, and the utterance that ended inside it.

- A CHUNK BETWEEN THE QUEUE AND `ahead` (2026-12-16). queueNextAhead and queuePiperAhead take the next chunk off
  chunkQueue and publish it in `ahead` only after building its listener and parameters. In between the queue is empty and
  nothing is ahead, and onDone's binder-thread ending read exactly that as "no more text": it ended the utterance, the
  chunk being queued was taken back after the end, and the rest of the text was never spoken (found by the JVM torture
  test: Gujarati then Hindi on one engine, the Hindi lost). Set with the pop and cleared with the publish, both under
  chunkQueue's monitor; onDone reads it under the same monitor and, while a hand-over is in flight, leaves the step to the
  speak thread, which runs after the hand-over.

SERVICE SLICE ED (2026-12-28): EasyVoiceTtsService.kt, the record over the stale-callback guard. 1 comment block, 9
comment lines out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
why a callback for an interrupted utterance arrives at the next utterance's listener.

- STALE CALLBACK. setOnUtteranceProgressListener stores ONE volatile listener per TextToSpeech and the framework reads it
  at dispatch time, so a callback for the utterance we just interrupted is delivered to the listener the NEXT utterance
  installed - carrying the next utterance's `callback` and `chunkQueue` in its closure. Acting on it spoke the new
  utterance's chunk against the old, already finished callback, which is the text that gets cut off. The id is unique
  now, so this tells the two apart.

SERVICE SLICE EC (2026-12-28): EasyVoiceTtsService.kt, the record over backupLangs. 1 comment block, 12 comment lines
out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - what the Backup
TTS switch holds, per language, and who reads it.

- "BACKUP TTS", PER LANGUAGE (owner, 2026-10-06; it was one global switch on the Advanced tab from 2026-09-23). Shown as
  "Invert TTS" since 2026-11-12 (the owner's name; the key and these names stay, so nothing stored changes). It holds the
  iso3 codes it is on for, set on the Voice setup screen of each language: an immutable set replaced whole, so a reader on
  any thread sees one consistent answer. It gates every automatic engine substitution for THAT language -
  switchToAlternative, retryChunkElsewhere, the onError hand-over and the scan's repointUninstalled. Off (the default,
  empty) is the behaviour from before the feature: the configured engine is kept.

SERVICE SLICE EB (2026-12-28): EasyVoiceTtsService.kt, the record over applyAppLanguages. 1 comment block, 12 comment
lines out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - an app's
own languages are held in the detector while that app is in front.

- AN APP'S LANGUAGES IN THE DETECTOR (per-app voice, owner 2026-11-10: "add language per click karta hun ... Puri list
  aani chahie"). An app may tick a language the main setup does not have; while that app is in front the detector must be
  able to name it, so the core holds the main sets and hints PLUS the app's languages - the same additions ticking them
  on the Configuration tab would make - and the main ones again as soon as no such app is in front. Called once per
  utterance with the languages the app in front reads with its own voice (none: no app). Nothing is sent when nothing
  changes: compared, as the per-utterance push is, with what the core holds. With no app languages and none left in the
  core, it returns before taking the lock - the switch off costs one boolean read.

SERVICE SLICE EA (2026-12-28): EasyVoiceTtsService.kt, the record over pushDetectSetsOnly. 1 comment block, 11 comment
lines out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - the detect
sets are pushed per utterance, and not even built when the language list has not changed.

- THE DETECT SETS ALONE. This has no AutoTTS counterpart: their detector reads c3.n.c and c3.n.f live from Java, ours
  lives in C++ and has to be told, so the sets are refreshed per utterance. The HINTS are not refreshed here, and that
  distinction matters - see pushLanguageSets.
- NOT EVEN BUILT when the list has not changed (owner, 2026-10-01): the sets come only from entries' iso3 / engine /
  disabled and from which entries are in the list, and LangStore.listVersion moves on every one of those writes. Read
  BEFORE the walk, so a change during it leaves the recorded version behind and the next utterance builds again.
  Recorded only when the core holds the sets (sendDetectSets true), so a push that threw is retried.

SERVICE SLICE DZ (2026-12-28): EasyVoiceTtsService.kt, the record over HINT_TARGET_NANOS. 1 comment block, 12 comment
lines out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - ADPF's
target for one utterance's work, and that 1 ms is a chosen number rather than a measurement.

- ADPF's target for one utterance's work (see boostSynthesisThread): under it the scheduler eases off, over it it raises
  the CPU floor.
- 1 ms IS A CHOSEN TARGET, NOT A MEASURED ONE AND NOT A PLATFORM CONSTANT (2026-12-23). The session's work is measured
  from entering onSynthesizeText to the first speak() the engine accepts, and nothing waits on this number - it only
  decides how eagerly the scheduler helps. The app already reports each utterance's actual duration back (reportWork31);
  nothing reads those reports out or compares them with this target, and that comparison is what would settle the value.

SERVICE SLICE DY (2026-12-28): EasyVoiceTtsService.kt, the record over the detected code. 1 comment block, 9 comment
lines out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - the whole
detected code is kept, not its first two letters.

- THE WHOLE CODE, NOT ITS FIRST TWO LETTERS (owner, 2026-10-16: "sabhi mod mein"). AutoTTS cut every answer to two
  letters to drop a subtag (zh-Hant, sr-ME, xx-Olck), and that also cut a three-letter language into a different one: fil
  (Filipino) into fi (Finnish), kok (Konkani) into ko (Korean), sat (Santali) into sa (Sanskrit), new (Newari) into ne
  (Nepali). toIso3 already drops a subtag itself (normalizeTag cuts at '-' or '_'), so the two-letter answers and the
  subtagged ones resolve exactly as before. DELIBERATE DEPARTURE.

SERVICE SLICE DX (2026-12-28): EasyVoiceTtsService.kt, the record over Fallbacks. 1 comment block, 10 comment lines
out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - the reading
settings are worked out when they change, not on every utterance.

- THE READING SETTINGS, WORKED OUT WHEN THEY CHANGE (owner, 2026-11-20: "jo bhi item mili hai sabhi fix kar do"). Every
  mix, multilingual and dual utterance normalized the two fallback languages and the three specific ones, looked up the
  auto language's code and the phone's own, and handed seven strings to processDirect - each read across JNI twice -
  though they change only when the user changes a setting. The fallbacks are now kept with the settings they come from
  (one comparison per utterance), and the segmenter's settings are handed to the core only when they differ from what it
  was last told (setReadingSettings); processDirect takes the text.

SERVICE SLICE DV (2026-12-28): EasyVoiceTtsService.kt, the record over the speaking engine's stop. 1 comment block, 9
comment lines out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
what onStop stops, and the condition it deliberately does not use.

- ONLY THE ENGINE THAT IS SPEAKING (owner, 2026-10-14). Nothing of this utterance plays until speakingPkg is set, so
  with none there is nothing to stop. Queued on its own thread (EngineWrapper.stop), because onStop must return at once.
  Stamped with the generation: a newer utterance that has already flushed that engine makes this stop spent, so it
  cannot cut the new one. NOT gated on isSpeaking() (AutoTTS's third condition, dropped 2026-09-02): that binder query
  answers false between a speak() and the engine's first audio, exactly when a fast swipe lands.

SERVICE SLICE DU (2026-12-28): EasyVoiceTtsService.kt, the record over the bypass branch's prefix. 1 comment block, 12
comment lines out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
what an empty engine and an empty locale in the prefix mean, and the runtime read that was removed.

- AutoTTS's bypass branch runs f0 only when the prefix actually carried an engine or a locale, and hands the parsed
  fields straight through:
      if (!engine.isEmpty() || !locale.isEmpty())
          f0(engine, j0(locale), variant, false);
  An empty engine means "keep the last one" inside loadVoice, and j0("") is Locale(""). Ours used to substitute the
  resolved engine and, with no locale in the prefix, read one back out of the stored settings - a runtime read, which is
  exactly what the settings-live-in-statics rule forbids, and on the Test button of all places: the user changes a voice
  and presses Test before anything has been persisted.

SERVICE SLICE DT (2026-12-28): EasyVoiceTtsService.kt, the record over the last chunk's ending. 1 comment block, 11
comment lines out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
the last chunk is ended here, on the binder thread, with no hop.

- THE LAST CHUNK ENDS HERE, ON THE BINDER THREAD (owner, 2026-10-01). With nothing queued and nothing queued ahead, the
  posted step below would only reach speakChunk(false), find the queue empty and call endSynthesis #7 - one thread hop
  later, while the screen reader's synthesis thread (and its next utterance behind it) waits. Same checks, same ending,
  no hop. Nothing can refill the queue after this point: a pending queueNextAhead finds it empty, and a retry only
  follows an error, not this onDone. A queueNextAhead already past its pop holds handingAhead: then the posted step
  below decides, after the hand-over.

SERVICE SLICE DS (2026-12-28): EasyVoiceTtsService.kt, the record over detectWindowThenAggregate. 1 comment block, 7
comment lines out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
the detector's two answers crossed in one call.

- ONE CROSSING DOES BOTH (owner, 2026-10-01). Auto and Google mode read clsCLD2.d's windowed answer and, when that is
  unknown, clsCLD2.f's (5.7.7.26's third step). detectWindowOrSpans answers the windowed result and, only when it is
  unknown, the fold and spans clsCLD2.f weighs up - the same thing nativeFoldAndDetect would have answered for this text.
  The two early answers (empty text, a lone character under quick read) are clsCLD2.d's own, made here without the core,
  exactly as before.

SERVICE SLICE DP (2026-12-28): EasyVoiceTtsService.kt, the record over installedForLang. 1 comment block, 10 comment
lines out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - which
refused voice load is lasting, and which is only for now.

- LASTING OR FOR NOW (Invert TTS, 2026-11-12; failureIsLasting). A live engine that lists voices and NONE installed for
  this language cannot speak it, and waiting will not change that. One with no voices at all is still loading them - a
  cold start after a reboot, an update or a kill, the log line "SUCCESS with 0 voices" (2026-09-23) - and one that has
  an installed voice for the language refused only for now. A voice listed with KEY_FEATURE_NOT_INSTALLED
  ("notInstalled", AOSP TextToSpeech.Engine: "may need to download additional data to be fully functional") is not one
  it can speak.

SERVICE SLICE DO (2026-12-28): EasyVoiceTtsService.kt, the record over the stop's spent-generation test. 1 comment
block, 10 comment lines out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One
behaviour - when a stop ordered for an older utterance is skipped, and why the test is a flush rather than a
generation comparison.

- A STOP ORDERED FOR AN OLDER UTTERANCE RUNS ONLY IF NO NEWER UTTERANCE HAS FLUSHED THIS ENGINE SINCE (owner,
  2026-10-01). If one has, that flush already ended the old audio, and the stop would cut the NEW utterance - the
  explore-by-touch regression of 2026-09-17. If none has - the new utterance has not reached this engine yet, or speaks
  on another one - the old audio is still playing, and skipping the stop (as the old test
  `forGeneration != synthesisGeneration` did) left it playing over the new utterance. Under `speakLock`, so a flush
  cannot slip in between the test and the stop.

SERVICE SLICE DL (2026-12-28): EasyVoiceTtsService.kt, the record over loadVoices. 1 comment block, 9 comment lines
out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - the client's
voice list is read once per load, not once per question.

- ONE VOICE-LIST READ PER LOAD (2026-12-24). One load asks the engine for its voice list at up to three places - a
  refused setVoice, a refused setLanguage, and the stale-client test on a successful load - and every read marshals
  EVERY Voice the engine has (hundreds on Google TTS) across a binder. They are one question to one client inside one
  load, so the first answer is kept in loadVoices (with loadVoicesRead saying it was read) and the others use it. It is
  cleared by forgetClientState, because the client it describes is gone, and at the top of EVERY function that can read
  it: loadVoiceImpl, loadVoiceOriginal and loadVoiceDedicated. Each clears it itself, so a new load can never answer
  from the last one's read.

SERVICE SLICE DK (2026-12-28): EasyVoiceTtsService.kt, the record over synthesisGeneration. 1 comment block, 12
comment lines out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
who writes the utterance's generation, and why the read-modify-write needs no lock.

- ONE WRITER, SO NO LOCK. Three threads touch the speaking state - the screen reader's synthesis thread runs
  onSynthesizeText, the target engine's callbacks arrive on our own binder threads, and onDone posts the next-chunk step
  to the main looper - and before the generation existed nothing said which utterance an arriving callback belonged to.
  Only onSynthesizeText writes it, and AOSP guarantees exactly one writer: SynthHandler is a single HandlerThread,
  SpeechItem.play() throws on a second call, and playImpl() is the only caller of onSynthesizeText. The
  read-modify-write therefore needs no lock; @Volatile is for the readers. What the readers do with it is INVARIANTS
  #26: the id where the engine hands it back, the generation where it does not.

SERVICE SLICE DJ (2026-12-28): EasyVoiceTtsService.kt, the record over answerDropped. 1 comment block, 12 comment lines
out, 2 in, no code line touched: stripped of comments the file is identical to the tip. NOTHING MOVED - INVARIANTS #75 (A
request that is dropped is answered, never left silent) already carries the whole argument: the five places t4e found on
seven of twelve API levels (run 52095998379), the silence a client told nothing sits in, that what it is told is decided
in finishCallback (done() with no error when the client itself stopped us, because AOSP has already sent onStop, and -3
when the app dropped it), and that the framework has no "cancelled". The site keeps two lines: the rule, and the pointer to
the invariant.

SERVICE SLICE DI (2026-12-28): EasyVoiceTtsService.kt, the record over the onLoadLanguage guard. 1 comment block, 12
comment lines out, 4 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - why
onLoadLanguage does nothing until the startup walk has begun.

- NOT BEFORE THE STARTUP WALK HAS BEGUN (2026-12-15). AOSP's own TextToSpeechService.onCreate ends with
  onLoadLanguage(the default locale), i.e. inside our super.onCreate(), before initAllEngines has built the pool. In a
  process whose language list is already loaded - a screen opened first, or this service made again in a living process -
  that load found no engine, and this added it with a restore. initAllEngines, a moment later, clears the pool: the
  restore's client then landed in a wrapper nothing held and was never shut down, not even by onDestroy - one more client
  to the engine per service start, for the life of the process. The walk starts that engine itself. Found running the real
  service on the JVM with fake engines: 3 clients for 2 engines, one left open.

SERVICE SLICE DH (2026-12-28): EasyVoiceTtsService.kt, the record over EngineWrapper.release. 1 comment block, 12 comment
lines out, 4 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - what happens
to a wrapper's stop thread when the wrapper leaves the pool.

- THIS WRAPPER LEAVES THE POOL (2026-11-21: the owner's bug list, "har engine ka ek thread kabhi band nahi hota").
  stopExec's one thread is a CORE thread, prestarted, and a ThreadPoolExecutor never ends a core thread by itself
  (keepAliveTime applies to core threads only with allowCoreThreadTimeOut). The service is destroyed and created again
  inside one process - a screen reader unbinding and binding, an engine's update - and each new instance builds a new
  pool, so every engine wrapper ever made kept its "TtsStop" thread for the life of the process.
- release() queues the client's shutdown behind whatever is still queued (a stop ordered a moment ago runs first) and
  then lets the thread end: ThreadPoolExecutor.shutdown() runs what was queued and takes nothing new.

SERVICE SLICE DG (2026-12-28): EasyVoiceTtsService.kt, the record over the foreground read's timing. 1 comment block, 13
comment lines out, 4 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - why
the whole retained history is read every time, and what the timing next to it is for.

- THE WHOLE HISTORY, IN ORDER, EVERY TIME (J-24, 2026-12-23). AOSP's UsageStatsService stores an event from its handler
  with the time it HAPPENED, so an event can land in the store after a read that already ran past its time. Re-reading the
  whole retained history every time means such an event is in the next read whatever its timestamp; a moving window is
  exactly what used to walk past it.
- DIAGNOSTIC, NOT A DECISION (J-24, 2026-12-23): how long this read actually takes on the phone, in milliseconds. The
  number cannot be worked out from here - it is a binder call whose cost is the events it returns and the service-side
  walk over the store's retention - so the owner's own phone is where it is measured, and nothing below reads this value.

SERVICE SLICE DF (2026-12-28): EasyVoiceTtsService.kt, the record over the language-hint rebuild. 1 comment block, 14
comment lines out, 4 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - who
rebuilds the detector's two-letter hints, and from where.

- AutoTtsService.s0, "updateLanguage2LetterCodes": it rebuilds the enabled two-letter set from the language list and pushes
  it to the detector - `n.f.clear(); n.f.addAll(codes); clsCLD2.i(c3.n.f);`, which is nativeSetLanguageHints.
- AutoTTS runs it from eleven places - every radio in onRadioButtonClicked, the Modes and Voices tab builds, and the
  service's own list loader - so it is a companion function here rather than a private method: the settings screens
  rebuild the list too, and they have no service instance to call.
- Ours used to push the hints only in onCreate, so a mode switch left the native detector running on the hints it was
  given at process start.

SERVICE SLICE DE (2026-12-28): EasyVoiceTtsService.kt, the record above the promote-time prefetch. 1 comment block, 13
comment lines out, 4 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - when
the next chunk's load and queueing ahead may start for a chunk that was queued ahead.

- THE NEXT CHUNK'S WORK STARTS HERE (owner, 2026-11-19: "turant"). From this moment the chunk in front is done and this one
  is the current one - nothing can take it back - which is the earliest the next chunk's load and its queueing ahead may
  start (the chunk queued ahead held the one prefetch slot until now). It used to wait for this chunk's onStart, which
  comes later whenever this chunk's first audio was not ready when the chunk in front ended: the next chunk's load and
  synthesis then began that much later (speakpipe, before this line: the chunk after such a chunk began 1.3-1.6 ms later
  at 17 boundaries). A chunk spoken the ordinary way starts this work at its speak(); this is the same moment for a chunk
  queued ahead. The onStart post stays for the order where it comes first, and does nothing when this already queued the
  next one (it holds the slot).

SERVICE SLICE DD (2026-12-28): EasyVoiceTtsService.kt, the header of ChunkJoiner. 1 comment block, 14 comment lines out,
4 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - when two neighbouring
pieces of text become one speak().

- ONE speak() FOR NEIGHBOURING TEXT OF ONE LANGUAGE (owner, 2026-11-06: "switching or fast kar dena hai ... latency bilkul
  bhi nahin chahie"). The segmenter cuts the text wherever the script buffer changes, and a symbol outside c3.w's Latin
  blocks - an arrow, a music note, a CJK middle dot - is a non-Latin piece of its own. Each detected run became its own
  chunk, so its own speak(): its own utterance in the engine, with its own synthesis start, its own AudioTrack and its own
  sentence-final pause. "Tap → next" was three utterances and "lua・13 new messages from 7 chats" three, all of them
  English (the real core, 2026-11-06). Neighbouring DETECTED runs whose final language is the same are now one chunk, the
  text joined exactly as it was.
- Nothing else joins: a locale span, and a number, punctuation or emoji piece read in its "Specific language" (types
  3/4/5), stay chunks of their own and end the run. Mixed and multilingual modes; dual and auto build no such runs. Proof:
  tools/verify/runjoin/run.sh lifts this class.

SERVICE SLICE DB (2026-12-28): EasyVoiceTtsService.kt, the record over chunkCounter. 1 comment block, 15 comment lines
out, 4 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - why chunkCounter
is volatile, on the owner's override.

- @Volatile ADDED ON THE OWNER'S OVERRIDE (2026-09-10). This file used to record it as "left alone deliberately" because
  AutoTTS's K is a plain static and rule 5 forbids a "defensive" change. The owner has reversed that, and the read is
  genuinely cross-thread: speakChunk WRITES it (`if (currentChunk == 1) chunkCounter = 1`) and READS it into expectedId,
  and speakChunk is reached from three threads - the synthesis thread for the first chunk and the SPEAK THREAD from
  onDone's post (which also does chunkCounter++; until 2026-10-01 that was the main looper, and an empty queue was ended
  on a BINDER thread directly). The main-looper write and the binder-thread read are ordered only by the two binder round
  trips that happen to sit between them, which is a practical barrier and not a guarantee. A stale read builds the wrong
  expectedId, and every callback for that chunk is then dropped by the id guard - silence, not a crash, which is the
  failure this app can least afford to leave to luck.

SERVICE SLICE DA (2026-12-28): EasyVoiceTtsService.kt, the record over the stoppedBeforeStart log line. 1 comment block,
15 comment lines out, 2 in, no code line touched: stripped of comments the file is identical to the tip. NOTHING MOVED -
CODE_NOTES already carries it under WHOSE WAS THE STOP THAT CAME BETWEEN UTTERANCES (owner, 2026-11-04): the two things
an onStop() after the last utterance can be and that only this utterance's callback tells them apart, that the counter
cannot answer it and used to pretend to (stopsSeen against stopsAtLastEnd is a bare count with no utterance identity, and
the generation onStop records is this one's minus one either way), the measurement (run 51793930889, stops 2/1, the stop
a client's shutdown left behind charged to the utterance 14 ms later), and why start() cannot be asked here (callbackRate
is 0 until the first piece, and no bare number is a rate since 2026-12-23) with the question answered in speakChunk at
probeTrackRate. The site keeps two lines pointing at the entry.

SERVICE SLICE CZ (2026-12-28): EasyVoiceTtsService.kt, the record over speakRefused. 1 comment block, 15 comment lines
out, 4 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - a ready client
that refuses to speak, and how the refusal is told from a refusal of the request.

- A READY CLIENT THAT REFUSES TO SPEAK (owner, 2026-11-11: "update ... vah Nahin chalta hai ... ram ko clear Karke ...
  Chalna shuru ho jata hai"). Only a failed setLanguage / setVoice, a re-bound client and our binding's death notice ever
  took a ready (2) wrapper out of use. But a load that finds the voice already in place makes no call at all (the
  params-locale and "Do nothing!" paths), and a client whose system session went away answers every call with its error
  value - AOSP TextToSpeech.Connection.runAction: `if (mService == null) return errorResult`, no reconnect - so speak()
  failed on every utterance, the wrapper stayed at 2, and nothing looked at it again: every event that hands a restore
  back acts only on a -1 wrapper. Only this process dying cleared it.
- Now the refusal is checked the way setVoiceFailed checks a refused voice: a client that still answers getVoices()
  through its own engine is kept (the engine refused this request); one that does not is dead, and its engine's restore is
  asked for.

SERVICE SLICE CY (2026-12-28): EasyVoiceTtsService.kt, the record over finishCallback. 1 comment block, 15 comment lines
out, 2 in, no code line touched: stripped of comments the file is identical to the tip. NOTHING MOVED - SERVICE SLICE B
already carries every paragraph of it, in more detail: the "-9" row and the three things that answer it, the line that
reported the argument -3 for a client handed done(), the outcome decided once in a variable, the callback's class name as
the fact that matters most (FileSynthesisCallback for synthesizeToFile, PlaybackSynthesisCallback for speak), the file's
size deliberately absent because the file is the client's, a file client's answer being whether audio went in rather than
whether the callback was opened (the 44-byte header with error null, and callbackCarriesAudio as the input that closes
it), and the matrix with the one branch per outcome. The site keeps two lines: the outcome is decided once and logged
once, and the matrix is in the entry.

SERVICE SLICE CX (2026-12-28): EasyVoiceTtsService.kt, the record over stopsSeen and stopsAtLastEnd. 1 comment block, 15
comment lines out, 4 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - a
stop that arrives between two utterances, and the two counters that see it.

- AN INTERRUPT THAT ARRIVES BETWEEN TWO UTTERANCES (owner, 2026-11-04): "jaldi-jaldi swipe karta hai to ... pahla wala text
  bolna jari rakhta hai fir dusra wala text bolata hi nahin hai jab tak pahla wala text band nahin ho jata ... kabhi
  kabhar." Read in AOSP (TextToSpeechService, the same in android-7.0.0_r1, android-10.0.0_r1 and main):
  SynthesisSpeechItem.playImpl sets mSynthesisCallback under its lock and only THEN calls our onSynthesizeText; stopImpl,
  on the reader's binder thread, calls synthesisCallback.stop() and then our onStop() as soon as that callback is set. So
  the reader's next swipe can run our onStop() for an utterance whose onSynthesizeText has not reached its first line yet
  - and that first line used to set isStopped/isFlushed back to false. The stop was lost: the utterance spoke to its end
  with the synthesis thread parked on it, and the next utterance waited in AOSP's queue behind it - the report, exactly.
- stopsSeen counts every onStop(); stopsAtLastEnd is its value when the last onSynthesizeText returned. Both under
  syncLock. (Where each is read, and why this utterance's own count is captured rather than read from stopsAtLastEnd, is
  in the entry on the count an utterance began with.)

SERVICE SLICE CW (2026-12-28): EasyVoiceTtsService.kt, the record over mainHandler. 1 comment block, 15 comment lines
out, 4 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - one main-looper
handler for the whole service, and why it is asynchronous.

- THE SERVICE'S ONE MAIN-LOOPER HANDLER (2026-09-23). There were three - the init walk's, onMainThread's and the
  restores' - plus a new Handler built for every chunk spoken, all on the same looper. One does all of it; every post is
  removed by identity (removeCallbacks(runnable)), never by clearing the queue, so they cannot disturb each other.
- ASYNCHRONOUS, from androidx (HandlerCompat.createAsync: the public Handler.createAsync on API 28+, the hidden async
  constructor below it). The settings screens run in this same process, and while one is drawing, the view system puts a
  SYNC BARRIER on the main queue that holds every ordinary message until the frame is done. The next chunk's hop, the
  engine init callbacks and the restores go past that barrier instead of waiting behind a frame. Same thread and the same
  order among our own posts; the only thing that changes is that UI drawing can no longer delay speech.

SERVICE SLICE CV (2026-12-28): EasyVoiceTtsService.kt, the record over recallScreenReader. 1 comment block, 17 comment
lines out, 4 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - telling the
screen reader to look at the default-engine setting again, and why that is enough to bring it back.

- TALKBACK COMES BACK TO EASY VOICE BY ITSELF (2026-11-11). Read in TalkBack's source (FailoverTextToSpeech): after three
  failed speaks it moves to the next installed engine and stays there; what brings it back is its ContentObserver on
  Settings.Secure.TTS_DEFAULT_SYNTH, whose updateDefaultEngine() switches to the system's default engine - and does
  NOTHING when it is already on it ("if (ttsEngine == null || !ttsEngine.equals(defaultTtsEngine))"). So when Easy Voice
  IS the default engine, telling that setting's observers to look again (ContentResolver.notifyChange, flags 0: no sync)
  brings TalkBack back if a kill moved it away, and changes nothing if it did not.
- Allowed for any app: AOSP's ContentService.notifyChange -> checkContentProviderAccess, where the "settings" provider is
  exported and asks no permission. Nothing is written.
- Sent at the moments a screen reader may have moved away: Android restarting us after a kill, the app being opened, Easy
  Voice being updated (afterAppUpdated), and this process's engines becoming ready (the startup walk's end, 2026-11-21: a
  reader that failed over while we were starting cold comes back once we can answer).
- What recalling early costs, and why the walk's end is the moment for the last of them, is already recorded: CODE_NOTES'
  "what recalling early costs" (INVARIANTS #45 and #49) and the entry on recalling only once Easy Voice holds its engines.

SERVICE SLICE CU (2026-12-28): EasyVoiceTtsService.kt, the record above afterAppUpdated. 1 comment block, 15 comment lines
out, 3 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - what an update does
to this service, and what brings it back.
- THE UPDATE PATH, moved here because it was recorded nowhere: PackageFreezer's forceStop on install, TalkBack's
  three-failure failover to Google, and ACTION_MY_PACKAGE_REPLACED. THE CORRECTION THAT MATTERS: the update does NOT start
  this service - recallWhenBound starts nothing when no instance exists; what brings the process back is the reader's own
  connection, and the recall at the end of the startup walk is what tells it to look.
- The other half of the block was already recorded and nothing moved for it: how a foreground start becomes legal
  (owner, 2026-11-06: the service is started again whenever one of the app's screens shows, from EvActivity.onResume) is
  the "HOW A FOREGROUND START BECOMES LEGAL" bullet - the Android 15 getFgsAllowStart_new() reasons, [no-binding] and
  [by-bindings] and not [in-bind-service], TalkBack binding us through the system so the binder is system_server, the
  owner's 2026-09-17 report, REASON_PROC_STATE_TOP as the documented exemption and the START_STICKY consequence - and the
  platform limit itself is the Android 17 entry.

SERVICE SLICE CT (2026-12-28): EasyVoiceTtsService.kt, the record over onLowMemory. 1 comment block, 17 comment lines
out, 3 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - when a loaded
Piper voice is given back.

- MEMORY IS SHORT WHILE THE SCREEN READER NEEDS US: a loaded Piper voice is tens of megabytes, given back here (the next
  chunk loads its voice again).
- THE LEVELS THAT SAID SO STOPPED ARRIVING (2026-12-23). TRIM_MEMORY_RUNNING_CRITICAL and TRIM_MEMORY_COMPLETE are
  deprecated in API 35, and from API 34 the platform stopped delivering them, so on Android 14+ the old branch could never
  be true: a loaded voice was never given back at all, in the process a screen reader depends on. What is still delivered
  is used instead - onLowMemory(), which the system still calls when it is genuinely short, and
  TRIM_MEMORY_RUNNING_MODERATE, the highest running level that still arrives. The two old levels are asked for only BELOW
  API 34, where they still arrive, and TRIM_MEMORY_RUNNING_MODERATE only from API 34 up, so an older phone behaves exactly
  as it did - it is not made to release its voice at a level it used to ignore. TRIM_MEMORY_UI_HIDDEN is deliberately not
  one of them: a screen of ours closing says nothing about memory, and giving the voice back there would put a model load
  in front of the next thing the user hears.

SERVICE SLICE CS (2026-12-28): EasyVoiceTtsService.kt, the note above PiperEngine.holdAll. 1 comment block, 18 comment
lines out, 2 in, no code line touched: stripped of comments the file is identical to the tip. NOTHING MOVED - the ELEVENTH
SLICE entry (PiperEngine.kt) already carries every part of it: a voice the engine will speak with is held, not warmed up
(owner, 2026-12-23: "warm-cold ka jhanjhat hi na ho, seedha chal jaye"), with the measured cold first word (475 ms on API
30, 752 ms on API 34, 87% of it the load); the held set is every enabled language with no cap and no refusal (owner at
11:46); the cost is logged per voice and in total; and the price - a reclaim costs the full load again for every language,
which is why the reclaim numbers stay in this file. The site keeps two lines: the first voice in the list is the one the
engine speaks with, and the rest stay preloaded rather than held.

SERVICE SLICE CR (2026-12-28): EasyVoiceTtsService.kt, the note above the prefetch post in onStart. 1 comment block, 9
comment lines out, 2 in, no code line touched: stripped of comments the file is identical to the tip. NOTHING MOVED -
CODE_NOTES' THE POST AFTER A TAKEN CHUNK IS MADE ONLY WHEN A CHUNK IS WAITING (owner, 2026-10-14: "aur bhi aisi chijen ...
faltu mein time badhati hogi ... usi jagah per") already argues it: the engine has the chunk and everything until its last
word is free time to load the next chunk's language and hand it over, so that work starts now rather than at onStart;
prefetchNextLanguage and queueNextAhead return at once on an empty queue; the speak thread is the one thread that owns the
prefetch slot and the ahead chunk; and nothing can refill the queue behind that check without posting itself. The site
keeps the two lines that say why this branch is only for a chunk queued ahead - until it is promoted, the chunk in front
holds the one prefetch slot - and points at the entry.

SERVICE SLICE CQ (2026-12-28): EasyVoiceTtsService.kt, the prose under the SETTINGS banner. 1 comment block, 12 comment
lines out, 2 in, no code line touched: stripped of comments the file is identical to the tip. NOTHING MOVED - both halves
are already recorded, and the block's own subject was the banner's.
- ONE SNAPSHOT PER LOADER is CODE_NOTES' THE SNAPSHOT entry: the language list must not be loaded from the onCreate
  settings read, because the rebuild writes its `_disabled` flags after that read.
- ONCE PER PROCESS (owner, 2026-11-19: "Ram mein le jaane layak") is that entry's THE ONE LOAD, FOR EVERYONE paragraph:
  the mode and the flags were read again here even when the app had loaded them, and the language list was replaced by
  the file's, so a change the app had made but not yet saved (writeLater) went back to the older copy the moment the
  service started - the Test button starts it; ensureSettings now reads only in a process that has read nothing, and the
  language list only when there is none.
- The banner itself stays: SETTINGS, loaded once into the companion statics and never re-read from prefs on the synthesis
  path, with INVARIANTS #4 as the reason.

SERVICE SLICE CP (2026-12-28): EasyVoiceTtsService.kt, the record over clientIsDead. 1 comment block, 18 comment lines
out, 4 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - taking a client out
of use, and when its session is shut down.

- THE CLIENT IN THIS WRAPPER CAN NO LONGER BE USED. It stops being selectable at once - state -1, so no loader hands it
  another chunk and nothing speaks into a dead connection - and the engine's ONE restore is asked for. Whether that runs
  now or when the engine's process is back is restoreEngine's decision, not the caller's.
- The client is shut down HERE rather than when the restore runs, which may be much later: a client that reconnected
  behind our back (runAction's reconnect) holds a live session - to Easy Voice itself, or through the system's TTS
  manager, which keeps its own binding to the engine until the client asks to disconnect. Nothing waits for that to be
  released.
- `releaseUtterance`: the client was found dead BY THE SENTENCE IT WAS HOLDING (a refused speak, the scan finding it not
  answering), so the utterance is released before the client is taken out of use rather than at its next error callback.
  The two calls that used to stand side by side at those sites are one call now, in the one order that is safe:
  onEngineProcessGone marks the wrapper BEFORE it releases, so the hand-over cannot pick this same client again, and the
  marking then finds it already at -1 and only shuts the client down.

SERVICE SLICE CO (2026-12-28): EasyVoiceTtsService.kt, the record over queuePiperAhead. 1 comment block, 20 comment lines
out, 4 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - a Piper chunk made
ahead of the one playing.

- A PIPER CHUNK QUEUED AHEAD (owner, 2026-12-08: "paper voices ki bhi apni speak wali aur Hamara speakpipe wala Agar
  donon mix hota hai ... processing Thodi Jyada Ho Jaati Hai To time Jyada Lagta Hai ... speak wala Jo system Hai vah Ek Hi
  Jagah ka use Karen"). An engine's next chunk on the same engine has been queued ahead since 2026-10-01 (QUEUE_ADD): the
  engine makes it while the one in front plays, and it is heard the moment that one ends. A Piper chunk was handed over
  only when the one in front had ENDED, and was heard only after its own first synthesis (phonemes, encoder, first decoder
  chunk): a silence at every change into a Piper voice and between two Piper chunks. Now it goes the same way: the same
  id, listener, rate, pitch, volume and commit as speakChunk's Piper branch, handed to PiperEngine HELD - made at once,
  its sound kept in memory - and let play by promote when the chunk in front ends, on whichever engine that one is (Piper
  plays on its own track, so it can wait; an engine's chunk queued on ANOTHER engine could not, and still is not). The
  commit does not move speakingPkg (the chunk in front still speaks); it records the utterance in piperAheadGeneration,
  so an interrupt stops Piper too. The request is the real next chunk, made from its own text by Piper's own steps, not a
  guess made ahead (CLAUDE.md, 2026-12-03).

SERVICE SLICE CN (2026-12-28): EasyVoiceTtsService.kt, the record over the stop/release monitor entry. 1 comment block, 20
comment lines out, 4 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - what
the release does to a stop that arrives on the reader's binder thread.

- THE RELEASE, AND WHAT IT NEEDS TO KNOW, IN ONE MONITOR ENTRY (owner, 2026-11-04: "stop wala sahi tarike se nahin hai ...
  jaldi-jaldi swipe"). AOSP runs stopForApp -> current.stop() -> stopImpl() -> this override SYNCHRONOUSLY on the reader's
  binder thread, before the next item's runnable is posted. Three things happen under syncLock, together: stopsSeen counts
  it, so an interrupt that lands before an utterance's first line is still seen by that utterance; the flags end the
  utterance and wake the parked synthesis thread; and speakingPkg and the generation are read. They used to be read BEFORE
  the release, outside the monitor, so a chunk committed in between (speakChunk sets speakingPkg under this same monitor
  now) could be spoken with nothing left to stop it. Read here, after a commit or before it: a commit before means its
  engine is stopped below; a commit after finds the flags set and does not speak.
- The queue is cleared FIRST: once the thread is woken the next utterance may fill it, and a clear after that would drop
  its chunks. Each step on its own try (2026-09-11): the release must run whatever throws before it, or the reader's one
  synthesis thread stays parked.

SERVICE SLICE CM (2026-12-28): EasyVoiceTtsService.kt, the record above the pool following the scan. 1 comment block, 20
comment lines out, 4 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - what
happens to the pool when the scan's result is applied.

- THE POOL CHANGED, SO THE BINDINGS FOLLOW IT - one decision, after the loop, instead of one bind per engine it happened
  to add.
- AND IT FOLLOWS THE SCAN IN THE OTHER DIRECTION TOO (owner, 2026-12-24). The loop above only ADDS: an engine uninstalled
  while this process lived kept its wrapper for the rest of the process, client and all, so a language still configured on
  it asked a package that is not there on every utterance - setLanguage -2, a restore, a bind that cannot connect, the
  30 s watchdog - until the process died. The scan already knows which engines are gone: it drops them from
  lastScanEngines and moves their languages to another engine (repointUninstalled), and persistEngines has just replaced
  engineList with what it kept. So the pool is told the same thing, once, when that result is applied.
- MARKED, NOT REMOVED. engineIndex and walkList are indexes into this list, and dropping an entry would move every engine
  after it; `notInstalled` is the flag restoreEngine already refuses on, and rearmRestore clears it the moment an event
  says the engine is back (an install, a package change, Easy Voice being chosen).
- AND ONLY ON A LIST THAT NAMED SOMETHING: an applied scan that lists no engine at all is the floor's own last word (see
  publishScan), and reading it as "every engine is gone" would release the whole pool.

SERVICE SLICE CL (2026-12-28): EasyVoiceTtsService.kt, the record above the language's one extra restore. 1 comment
block, 20 comment lines out, 3 in, no code line touched: stripped of comments the file is identical to the tip. NOTHING
MOVED - this is a delete-with-pointer, and the three paragraphs it held are all recorded already.
- The 2026-10-01 half is the `needRetryUsed` bullet ("the one extra restore a language may ask for after a restore FAILED
  with the engine's process up has been used. Given back with the restore by every event (rearmRestore), so it is at most
  two per episode"), which now also carries the owner's own words and the reason he gave them; added there with this
  patch because it was the one thing in the block that was not recorded anywhere.
- The 2026-11-11 half - waiting on our own binding is right only while that binding can still see the process come back -
  is in the restoreEngine entry: the AOSP reading of a bind parked in mPendingBringups while the package is frozen for its
  install, and of a maker's auto-start control refusing one app starting another's process, with the note that a restore
  used to wait for that binding and refuse otherwise, so its languages stayed silent until this process died.
- The 2026-12-24 half - the binding that used to answer "is its process back" is gone, and with it the wait that hung on
  it - is the same entry's EVERY CLIENT GOES THROUGH THE SYSTEM and NOTHING IS WAITED FOR ANY MORE bullets.
- The three lines kept at the site say what the code does: one extra restore per episode when a language needs it, never
  one per utterance, and no wait on a binding any more.

SERVICE SLICE CK (2026-12-28): EasyVoiceTtsService.kt, the banner over boostSynthesisThread and createHintSession31.
1 comment block, 21 comment lines out, 4 in, no code line touched: stripped of comments the file is identical to the
tip. One behaviour - telling the scheduler which threads the screen reader is waiting on.

- THE SCHEDULER IS TOLD WHICH THREADS THE SCREEN READER IS WAITING ON (owner, 2026-10-07: "Karnal level per ... bahut
  jyada hi fast").
- AOSP builds the synthesis thread at THREAD_PRIORITY_DEFAULT (TextToSpeechService.SynthThread: super(SYNTH_THREAD_NAME,
  Process.THREAD_PRIORITY_DEFAULT)), and onSynthesizeText runs on it - segmentation, detection, the language load and the
  first speak(). It is raised to THREAD_PRIORITY_AUDIO, the priority the speak thread already has, once, the first time
  this thread enters (the thread lives as long as the service). A phone busy with something else no longer runs that work
  after its own.
- Android 12+: an ADPF hint session (PerformanceHintManager) for the synthesis and speak threads. Each utterance reports
  how long its work took, from entering onSynthesizeText to the first speak() accepted; the kernel's scheduler raises
  those threads' CPU floor (uclamp) when that is over the target and lowers it again when it is under. The target is the
  session's required parameter, not a wait: nothing here waits. A device that does not support it answers null and
  nothing changes.

SERVICE SLICE CJ (2026-12-28): EasyVoiceTtsService.kt, the record of `appCtx` and `googleEngineIndex` in the companion.
1 comment block, 21 comment lines out, 3 in, no code line touched: stripped of comments the file is identical to the tip.
One behaviour - two companion fields that nothing read, and why one of them leaked the service.

- `appCtx` USED TO SIT HERE AND IT LEAKED THE WHOLE SERVICE (2026-09-10). It was `lateinit var appCtx: Context`,
  assigned `appCtx = this` on the first line of onCreate, and read by NOTHING - swept for readers across the whole app
  and there are none. It is the vestige of AutoTTS's `this.h = this`, and the difference is the whole defect: AutoTTS's
  `h` is an INSTANCE field, so it dies with the service, and it exists because `c3.l0.b(this.h)` - the licence gate, which
  is this project's standing carve-out (docs/jugaad.md J-32) - reads it. Ours was moved into the COMPANION during the
  port, which makes it a static holding a strong reference to the Service object for the life of the process, surviving
  onDestroy and every restart of the service. Our refactor's bug, not AutoTTS's, and with no reader there is nothing to
  keep.
- `googleEngineIndex` SAT HERE TOO, AND IT WAS THE SAME MISTAKE (J-03, 2026-12-23). AutoTTS's instance field `h` - the
  index of the built-in engine in its walk - was moved into this companion by the port, where it was a static that
  nothing ever read: the walk keeps `walkList` and `initializingIndex`, which is what it actually uses. Written once in
  initFinished and read by no one, it only invited the next reader of the walk to keep it in step by hand. Deleted with
  its one assignment.

SERVICE SLICE CI (2026-12-28): EasyVoiceTtsService.kt, the note over the foreground-app read. 1 comment block, 22 comment
lines out, 4 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - how the app
in front is found for the per-app voice, and what that read costs.

- The foreground app the user is reading, for the per-app voice feature. THERE IS NO TIMER HERE ANY MORE (J-24,
  2026-12-23; owner: "timing only adds delay, I want no delay and the work correct"). It used to keep the answer for
  800 ms, then read a ten-minute window that moved forward, with five seconds of slack for events the store received late
  - three timers, and every one of them could answer with the previous app: a switch that happened inside any of those
  windows was invisible. The read is now the whole history the store holds, every time, and the last resume in it is the
  answer. Nothing is cached, so nothing can be stale, and a late-stored event is inside the next read by construction
  rather than by a slack constant.
- WHAT IT COSTS, said plainly: below Android 15 the full query sends every event of every app in the store's history
  (Android 15 filters it to resumes in the system, UsageEventsQuery), so on those phones this is one expensive read per
  utterance where there used to be a cached answer. That is the trade the owner chose, and it is the only correct route
  available: see docs/jugaad.md J-24 for why no event callback exists for a non-system app (ActivityManager's
  uid-importance listener is @SystemApi; an AccessibilityService is a different kind of app; the maintained libraries
  wrap this same query).

SERVICE SLICE CG (2026-12-28): EasyVoiceTtsService.kt, the `answered` notes above the refusal-cache fields. 1 comment
block, 15 comment lines out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One
behaviour - what the engine's "answering" meant, and why nothing records it any more.

- `answered`: THE ENGINE'S LAST ANSWER, AS EVIDENCE RATHER THAN AS A CONNECTION (owner, 2026-12-24, his 1227 log).
  "Answering" has exactly two proofs: setLanguage returned SUCCESS, or the client LISTED VOICES. The two opposite proofs
  are a refusal (-2) and an empty list, and either of them makes the engine COLD whatever else is true about its
  connection. For forty minutes his Google gave both while this file called it "connected and answering", kept the client,
  and then refused the restore that asks again - 21 times. It was set where an answer is actually read (languageLoaded,
  setLanguageFailed, setVoiceFailed, clientListsNoVoices, speakRefused, onStart), and NOT cleared by forgetClientState:
  the question is about the engine INSTANCE the release let go of, and a new client on that instance does not change what
  the engine last answered. setVoice's return value is not the answer either: AOSP's setVoice passes LANG_NOT_SUPPORTED
  as runAction's errorResult, so a client that is gone answers -2, and ERROR (-1) comes back from the engine refusing
  that name OR from an engine with no voices to load - the cold Google in that same log, which said
  "setVoice(hi-IN-language) = -1 (the engine answered and refused this name)", "is connected and answering -- kept, not
  restored", and then "isLanguageAvailable = -2, voices = 0" 2 ms later. So setVoiceFailed reads the voice list the way
  setLanguageFailed does: one read, on a path that has already failed, never per utterance (INVARIANTS #32).
- `answered` IS GONE (2026-12-27). It was written at seven places and read at none: its only reader was
  releasedEngineRefusesRebuild, deleted the same day. What it was for is answered where it happens: each decision below
  reads the engine's answer at the moment it arrives and acts on that value, rather than on a field recording that some
  answer once came back. Nothing here is left to record.

SERVICE SLICE CF (2026-12-28): EasyVoiceTtsService.kt, the record above endSynthesis's finishCallback call. 1 comment
block, 22 comment lines out, 3 in, no code line touched: stripped of comments the file is identical to the tip. NOTHING
MOVED - this is a delete-with-pointer, and the block itself said where it belonged: its own last line pointed at
finishCallback's comment, and CODE_NOTES already carries both halves it argued.
- The mark and the wake being one step (2026-12-27, t0's race) is in CODE_NOTES, "TWO NOTIONS OF 'THE UTTERANCE ENDED'
  LIVE IN THIS PAIR OF FUNCTIONS": which utterance the engine itself ended is held as that utterance's own callback,
  because the tail of onSynthesizeText answers -3 when nothing spoke and is woken by endSynthesis's notify, so without
  the mark it can answer a sentence that played (run#72: 2 of 5 clients told -3 after 60,960 frames were delivered), and
  the identity is the callback instance compared with !==.
- The client being answered before the synthesis thread is released (2026-12-27, piper #82) is the section of that name:
  SynthesisToFileOutputStreamSpeechItem closes the FileOutputStream as playImpl's last statement, FileSynthesisCallback's
  closeFile only drops its own reference, so done() on a closed channel throws ClosedChannelException, the framework logs
  "Failed to write to output file descriptor" and returns ERROR without dispatchOnSuccess, and the client waits for an
  onDone that never comes while our log says done-audio-carried. The order the old notify warned about is recorded there
  too: that boundary moved into finishCallback at #118, so it is still written before the release.
- The line kept at the site is the short version CODE_NOTES' own trap entry says belongs there: an utterance that
  produced no audio ends as an error, not a done().

SERVICE SLICE CE (2026-12-28): EasyVoiceTtsService.kt, the undo of the force-accessibility switch in buildParams. 1
comment block, 23 comment lines out, 4 in, no code line touched: stripped of comments the file is identical to the tip.
One behaviour - what happens when the force switch is turned back OFF.

- TURNING THE SWITCH BACK OFF HAS TO UNDO IT, which is the other half of the same AOSP fact and is NOT free.
  DELIBERATE DEPARTURE (owner request, 2026-09-03). setAudioAttributes writes into the client's mParams and there is no
  way to take it back out: `TextToSpeech.setAudioAttributes()` in AOSP answers ERROR for a null argument and leaves mParams untouched, and
  mParams lives as long as the TextToSpeech object. So an engine that was ever spoken to with the force switch on keeps
  USAGE_ASSISTANCE_ACCESSIBILITY in its mParams for the life of the process, and getParams() hands it downstream whenever
  the merged bundle carries no attributes of its own - either because the strip switch just removed the caller's, or
  because the caller never set any. The user turns the switch off and still hears the accessibility routing.
- Overwriting the key is the only way to beat mParams in that merge, so we put back exactly what AOSP itself would have
  built had the key been absent: TextToSpeechService's AudioOutputParams.createFromParamsBundle falls back to
  `setLegacyStreamType(KEY_PARAM_STREAM, default Engine.DEFAULT_STREAM = STREAM_MUSIC = 3).setContentType(CONTENT_TYPE_SPEECH = 1)`.
  Inert unless this wrapper really is carrying our attributes (`!isForceAccessibility && wrapper.audioAttrSet &&
  !params.containsKey("audioAttributes")`).

SERVICE SLICE CD (2026-12-28): EasyVoiceTtsService.kt, the banner over splitByLocaleSpans. 1 comment block, 21 comment
lines out, 4 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - where the
text is cut into chunks when locale spans are on.

- LOCALE SPANS (began as AutoTTS e0.g). The text is cut where a LocaleSpan begins and ends. Until 2026-11-11 it carried
  e0.g's two quirks, and with them three faults (ours now, rule 5 retired on 2026-11-03): `prevEnd = end + 1` dropped the
  character right after every span (a span's end is exclusive, so that character belongs to what follows); spans were
  taken in the order they were SET, not in the order of the text (SpannableString.getSpans), so one set out of order
  repeated or skipped text, and a span inside another repeated it; and LocaleSpan.getLocale() is null for a span built
  from an empty LocaleList, where `!!` threw the whole utterance away.
- Now: spans in text order, an overlap spoken once, the gap between two spans kept whole, a span with no locale detected
  like unmarked text. A piece of only white space - a gap or a span - says nothing and is no chunk (it was an empty
  speak() to an engine); a text that is nothing else stays one chunk, as before. Proof: tools/verify/localespans.
- The callers' half of this is in the mix and multilingual branches: the span's language is the locale's TWO-letter code
  and the language list is keyed by three letters - see spanLang there.

SERVICE SLICE CC (2026-12-28): EasyVoiceTtsService.kt, the banner over startupScan. 1 comment block, 23 comment lines
out, 4 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - why the service
starts no scan of its own, and the one thing it cannot do.

- THE SERVICE STARTS NO SCAN OF ITS OWN ANY MORE (owner, 2026-11-19: "sirf ek hi jagah per scanning honi chahie vah bhi
  Ram Ke Andar"). The scan runs in the background from its start in 2026-09-24 ("jaise hi RAM clear ho jaaye to
  automatically scanning shuru ho jaani chahie"), and the service's start is still one of the events that asks for it: the
  process starting is the first change EngineFinder counts, and the end of the startup walk (every engine then has a
  ready client of ours, which the scan reads instead of binding every engine again) asks EngineFinder's scanIfOwed. So
  does Easy Voice being chosen in the system's TTS settings (easyVoiceChosen). An engine's package changing is counted by
  EngineFinder's own receiver, which lives as long as the process. Deciding whether a scan runs, when, and when its
  result is applied is EngineFinder's alone; the service only adds to its pool the engines a finished scan found
  (onScanFinished). The scan itself restores nothing (owner, 2026-11-19): restores come from events, and from Easy Voice
  being chosen.
- WHAT IT CANNOT DO, stated: if the phone's maker does not let Easy Voice start by itself (Auto-start on Xiaomi, Oppo,
  Realme, Vivo, Huawei and others), the system never starts the service after a restart or a RAM clear, and nothing
  inside the app can run until the app or a screen reader starts it.

SERVICE SLICE CB (2026-12-28): EasyVoiceTtsService.kt, the record above resumedQueryAnswered. 1 comment block, 24
comment lines out, 4 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
how the last app brought to the front is found, and why one query is enough once the filtered one has answered.

- THE LAST APP BROUGHT TO THE FRONT in [begin, end). ACTIVITY_RESUMED is the current name of MOVE_TO_FOREGROUND (the same
  value, 1; a constant the compiler copies in, so it is read on every Android). From Android 15 the system filters the
  events itself (UsageEventsQuery with only that type): ten minutes of every event used to be sent across to us for every
  utterance burst, and only these few are needed. If that query finds nothing - or a phone cannot answer it - the full
  query runs as before, so the answer is never different from the old one (until the filtered query has answered on this
  phone: below).
- ONE QUERY, NOT TWO, ONCE THE FILTERED ONE HAS ANSWERED ON THIS PHONE (owner, 2026-11-19: per-app swipes "thoda time
  lagata hai"). Staying in one app - every swipe but the first after a switch - the filtered query finds no resume, and
  the full query ran after it every time: two binder calls into UsageStatsService before the first word. Read in AOSP
  main: queryEvents and queryEventsWithFilter both reach queryEventsHelper -> queryEventsWithQueryFilters ->
  UserUsageStatsService.queryEvents, with the same permission check, the same flags (instant apps, shortcuts, locus,
  notifications) and the same events; the type filter only skips the other types. So on a phone where the filtered query
  works, its "no resume" IS the full query's. It is trusted once it has found one resume (resumedQueryAnswered); until
  then, and whenever it throws, the full query runs as before - a build that answers it wrongly keeps the old two queries.

SERVICE SLICE CA (2026-12-28): EasyVoiceTtsService.kt, the record of the removed engine-gone fallback above
findEngineForLocale. 1 comment block, 24 comment lines out, 4 in, no code line touched: stripped of comments the file is
identical to the tip. One behaviour - what was removed there and why it must not come back.

- THE ENGINE-GONE FALLBACK WAS HERE AND IS REMOVED (owner, 2026-09-17: "vah sahi tarike se hua nahin hai ... to usko code
  hata dena, uski jarurat nahin hai"). It was `engineIsLive(pkg)` plus `findLiveEngineForLocale(locale)`, called from
  onLoadLanguage: when the configured engine was not in the pool at state 2, it searched voiceList for another LIVE
  engine speaking the same language and silently used that instead. It was a DELIBERATE DEPARTURE - AutoTTS's `d0` falls
  back only when the engine string is EMPTY, never when it names something absent - and it did not do what the owner
  asked for on his device, so the departure is withdrawn and this path is AutoTTS's again.
- DO NOT REINSTATE IT WITHOUT THE OWNER ASKING. The gap it aimed at is real and is written down so the next session does
  not rediscover it as a bug: a LangStore entry keeps the package it was configured with, so if that engine is
  uninstalled or mid-update, `engineFor` still answers it, `loadVoice` finds no wrapper at state 2, `engineIndex` goes to
  -1 and the utterance ends through `releaseWaitWithoutSpeaking`. That language stays silent until the engine is back or
  the configuration changes. THAT IS AutoTTS'S BEHAVIOUR TOO. Repairing it properly is a STORAGE change - the stored
  entry re-pointed and persisted, which is what a fresh engine scan already does - not a substitution made silently on
  the speaking path, which is what this was and is why it did not hold up.

SERVICE SLICE BZ (2026-12-28): EasyVoiceTtsService.kt, the invert-TTS header above engineGoneForGood. 24 comment lines
out, 1 in, no code line touched: stripped of comments the file is identical to the tip. NOTHING MOVED - this is a
delete-with-pointer. The argument is already in CODE_NOTES, FORTY-EIGHTH SLICE (2026-12-26), which records this very
header's first trim (38 lines to 24) and holds the owner's 2026-11-12 quote, the four-row table (gone for good,
FAIL_AWAY, FAIL_LOAD, FAIL_SPEAK) in full sentences, and the staying-costs-nothing paragraph. What was left at the site
restated that entry clause for clause, so it is one pointer line now rather than a second copy of the argument.
Checked before deleting: each of the 24 lines has its claim in the FORTY-EIGHTH SLICE entry - the table's four rows,
the stand-in rule (a failing stand-in must not cost the language its engine), walkPending, Google mode never moving a
setting, and an in-app voice being gone for good when nothing of it is left on the phone.

SERVICE SLICE BY (2026-12-28): EasyVoiceTtsService.kt, the episode's restore. 1 comment block, 25 comment lines out, 4 in,
no code line touched: stripped of comments the file is identical to the tip. One behaviour - what languageLoaded is for:
two shapes of a stale client, one restore path with no budget, and the log tags that name the trigger.

- THE EPISODE'S RESTORE, BOUGHT BY EVIDENCE (G2/G3, 2026-12-23). One place, because there are TWO shapes that identify a
  stale client and they must spend the same budget and say the same thing: a SUCCESSFUL load on a client that lists no
  voices, and a REFUSAL while the engine itself says the language IS available - the owner's shape on 1185:
  isLanguageAvailable(hin) = 0 and setLanguage(hi_IN) = -2, nine times in 22 seconds, because the client's cached list
  holds an hi_IN voice whose locale is zxx, so the platform cannot find the name. The second was the missing one:
  clientListsNoVoices was only asked on the success path, so his case never reached it - the same mistake as 463f5f3e, in
  the other branch.
- ONE RESTORE PATH, AND NO BUDGET (owner, 2026-12-23: "why are you making double clients? There should be only ONE client.
  And whatever happens -- update, or restore, or closed, or anything at all -- the client should restore again, meaning
  refresh again. That is how it should work."). This function used to decide whether the episode could still afford a
  restore: the first was bought, the second was "the SECOND and last", and after that it returned in silence until an event
  handed the budget back. The one event that matters is the one a wedged-but-alive engine never produces - Google's client
  goes stale while its process stays up - so the state it created was permanent: a stale client, no line saying why nothing
  was done, and nothing but killing the process to clear it (Clear all from Recents fixed the owner's phone; an app update
  broke it again). Now every refusal that names a stale client asks for the one restore path, and the only guard left is
  the coalescing inside it (restoring, restoreWanted), which stops two refreshes at the same instant rather than counting
  them.
- THE THREE TRIGGERS ARE NAMED IN THE LOG (owner via main, 2026-12-23), because his next log has to say WHICH one his phone
  is on instead of us inferring it from a build that works: refresh[ask-refused] (the engine refused the language it says
  is available), refresh[spoke-nothing] (the sentence did not speak on a client that answers every call), and
  refresh[stale-client] (the language loaded and the client lists no voices at all). Each site logs its own tag and calls
  clientIsDead directly (2026-12-24): the wrapper that used to sit here was the budget's last remains, and a wrapper whose
  body is "log, then call" is a name to keep in step with the thing it wraps.

SERVICE SLICE BX (2026-12-28): EasyVoiceTtsService.kt, Easy Voice chosen makes every engine ready. 1 comment block, 28
comment lines out, 4 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - what
TTS_DEFAULT_SYNTH turning into this package means, and what happens on it.

- EASY VOICE CHOSEN IN THE SYSTEM'S TTS SETTINGS MAKES EVERY ENGINE READY (owner, 2026-11-19: "system ka jo Text tu speech
  output Mein jakar Ham Jab yah iji voice ko chalu karte hain use time per hi yah sari prakriya Ho Jaani chahie").
- READ IN AOSP'S Settings, main, not assumed: TtsEnginePreferenceFragment's picking an engine runs updateDefaultEngine(),
  which builds `new TextToSpeech(mContext, mUpdateListener, engine)` - that binds this service, so this process is running
  - and only on that client's SUCCESS does onUpdateEngine() write Settings.Secure.TTS_DEFAULT_SYNTH. And SettingsProvider
  notifies observers only when a value really changes (SettingsState.Setting.update: "Is something gonna change?" ->
  false, no notify). So TTS_DEFAULT_SYNTH turning INTO this package is exactly "the user has just chosen Easy Voice", and
  it reaches this observer while Settings' own client still holds the service. No clock.
- AT THAT MOMENT EVERYTHING IS MADE READY: every engine's restore is handed back, every engine without a client is
  restored through the system at once, and the engines are scanned again. When the choice itself started this process, the
  startup walk is building every engine's client and startupScan runs when it ends, so the scan waits for that instead of
  competing with it (the change is counted first, so that scan covers it).
- A notifyChange THAT LEAVES THE VALUE AS IT WAS - recallScreenReader's own, or Settings writing the same engine again - is
  not a choice and does nothing. Choosing another engine does nothing either.

SERVICE SLICE BW (2026-12-28): EasyVoiceTtsService.kt, the "already done" flag. 1 comment block, 27 comment lines out, 4
in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - the two defects in
initIsoMaps' guard and why the map it tested is gone.

- THE "ALREADY DONE" FLAG USED TO BE SET BEFORE THE WORK, AND THE MAP IT TESTED WAS A PLAIN HashMap WRITTEN FROM TWO THREADS
  (2026-09-11): `if (isoToIso3.isNotEmpty()) return` was the flag, the loop that filled isoToIso3 set it, and `try {
  setIsoMap(...) } catch (_: Throwable) {}` was the actual work.
- TWO DEFECTS, AND THE FIRST ONE IS PERMANENT. If setIsoMap threw - an OutOfMemoryError out of the JNI reads guarded on
  2026-09-10, or an UnsatisfiedLinkError - the Kotlin map was already full, so the guard was satisfied and THE NATIVE SIDE
  KEPT AN EMPTY ISO MAP FOR THE LIFE OF THE PROCESS. Every toIso3() in the core then answers the code unchanged, so no
  detected language resolves to anything the engine list knows and the app reads everything in the fallback language, or
  nothing at all, until it is force-stopped. One transient failure, permanent damage.
- SECOND: initIsoMaps is called from onCreate on the main thread AND from every onSynthesizeText on the synthesis thread,
  and java.util.HashMap is not safe for concurrent writes - two threads resizing one together is the classic livelock,
  which on this path is a spinning synthesis thread and a silent phone.
- BOTH GO AWAY by making the flag mean what it says and dropping the map, which had no other reader: it existed only to
  build the two arrays and to be its own "done" marker. The retry is free - onSynthesizeText calls this once per
  utterance, so a transient failure is repaired by the next thing the user reads instead of lasting until a restart.

SERVICE SLICE BV (2026-12-28): EasyVoiceTtsService.kt, the stop pool. 1 comment block, 28 comment lines out, 4 in, no code
line touched: stripped of comments the file is identical to the tip. One behaviour - the shape of stopExec and the three
departures from AutoTTS's pool.

- AutoTTS's c3.k0.java is ThreadPoolExecutor(0, 5, 60s, LinkedBlockingQueue, h0) with daemon "TtsStop" threads, and
  k0.m() is just i.execute(new i0(this)). Queuing is right: onStop() must return promptly, so the binder call into the
  other engine cannot happen on the caller's thread.
- DELIBERATE DEPARTURE (owner request, 2026-09-02): the core size is 1, not 0, and the thread is prestarted. With a core
  of 0 the FIRST stop after an idle spell has to construct a thread before it can even issue the stop, which is pure added
  delay on the one call that must not be slow. One idle daemon thread per engine wrapper is the price, and it is blocked on
  the queue.
- AT AUDIO PRIORITY (owner, 2026-10-15: "lamba rasta ... directly"). On every interrupt onStop() hands the speaking
  engine's stop to this thread, and the reader's next utterance then speaks to the same engine under the same speakLock,
  so when the stop holds the lock the next word waits for it. The thread was made at the default priority (nice 0) while
  the synthesis and speak threads run at THREAD_PRIORITY_AUDIO, so on a busy phone (a swipe is exactly when TalkBack and
  the focus highlight are drawing) the stop could be scheduled late and hold the next word up behind it. Same priority as
  the two threads it serves; nothing it does changes.
- ONE THREAD, SAID ONCE (2026-12-25). It was ThreadPoolExecutor(1, 5, 60 s, unbounded queue): an unbounded queue's offer()
  never fails, so execute() never reaches addWorker and the pool can never grow past one - the maximum of 5 and the 60 s
  keep-alive were configuration that could not be reached. The numbers now say what the code does. Nothing changes at run
  time: no thread above the core ever existed, so there is no keep-alive to shorten, and prestartCoreThread still makes the
  one thread now, at audio priority. What the one-thread shape means for a stop landing on the next utterance is in the
  FOURTH SLICE entry ("a stop ordered for one utterance must not land on the next one").

SERVICE SLICE BU (2026-12-28): EasyVoiceTtsService.kt, the engine says yes and the client says no. 1 comment block, 12
comment lines out, 4 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - what
isLanguageAvailable answering while setLanguage refuses means, and why that case is tested first.

- THE ENGINE SAYS YES AND THE CLIENT SAYS NO (2026-12-23, the owner's log on 1185): the engine answers isLanguageAvailable
  = 0 - available - while this same call returns -2. WHAT THE TWO ANSWERS MEAN IS READ OFF AOSP, NOT GUESSED
  (TextToSpeech.java 1579-1630): setLanguage asks the engine FOUR questions - isLanguageAvailable, getDefaultVoiceNameFor,
  loadVoice(name), then getVoice(name) against a freshly read getVoices() - and returns -2 at three of them after the first
  has already said yes. Which one disagreed is recorded nowhere.
- THE "zxx" THE LOG PRINTED is not a locale any list holds: it is this file's own placeholder for "no voice was read",
  because getVoice() answers null when no voice name was ever written into the client's params and setLanguage writes that
  name only after all four pass (the placeholder is written up in SERVICE SLICE Q).
- SO THE HONEST READING IS "the platform's own answers contradicted each other and this client ended up with no voice at
  all" - a client to replace, not an engine to blame. It is tested BEFORE the empty-list case because his list is NOT
  empty.

SERVICE SLICE BT (2026-12-28): EasyVoiceTtsService.kt, a client that lists no voices. 1 comment block, 19 comment lines
out, 4 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - what an empty
voice list buys, and the log that showed why.

- A CLIENT THAT LISTS NO VOICES HAS NOT ANSWERED (owner via main, 2026-12-23). The rule below was written for a COLD
  engine - "SUCCESS with 0 voices" after a reboot - and it keeps the client and waits. On the owner's phone the same shape
  is a STALE client: Google's process was killed (his log, 17:00:06, ten engines inside 300 ms), the client still answers,
  its voice list is empty, and it never speaks again until Easy Voice's own process dies - which is why Clear all from
  Recents fixed it and an app update, which kills the process, broke it again.
- SO AN EMPTY VOICE LIST NO LONGER MEANS "be patient" on its own: it buys ONE restore, through the same one restore path
  every other refusal uses (clientIsDead -> restoreEngine) - the engine spoke, its process came back, it was updated - so
  this cannot become the 2026-09-23 loop of ten restores that gave an engine up for the life of the process. A cold engine
  costs one restore and settles; a stale client is replaced and speaks.
- HIS OWN PHONE DEMONSTRATED IT BEFORE WE WROTE IT. In the log of 2026-12-23 the only time Google spoke Hindi in the whole
  file - 17:00:22, first sound 1799.9 ms - was 2.5 seconds after "com.google.android.tts restored" at 17:00:19, on the
  fresh client that restore built. The same engine then went stale again and hung, five times, with no onStop at all:
  never stopped, never started. The five utterances on the other engine that produced no sound in that log all DO have an
  onStop - they were cut off by the next announcement, which is the app working normally. That is the difference between
  "we stopped it" and "it never started".

SERVICE SLICE BS (2026-12-28): EasyVoiceTtsService.kt, the "again -- kept" short cut. 1 comment block, 7 comment lines
out, 3 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - why a refusal is
examined every time instead of being answered from the first.

- THE "AGAIN -- KEPT" SHORT CUT IS GONE (owner, 2026-12-23: "whatever happens -- update, or restore, or closed, or
  anything at all -- the client should restore again, meaning refresh again"). It existed because the test below reads the
  engine's whole voice list, and a refused language fails on every chunk of it. But it also meant that only the FIRST
  refusal of a given client could ever refresh it: every later one was answered from the memory of the first, with the
  client stale the whole time. His phone's shape is exactly that - the same refusal nine times in 22 s - so each refusal
  is examined now, and the cheap answers (-1, a call, a session) still cost no read.

SERVICE SLICE BR (2026-12-28): EasyVoiceTtsService.kt, a live engine that says no. 1 comment block, 25 comment lines out,
4 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - the test that decides
whether a refused setLanguage costs the engine its client.

- A LIVE ENGINE THAT SAYS NO IS NOT RESTORED (2026-09-23, owner: "force stop karta hun to Google mar jata hai ... aapko
  find karna chahie ki TTS mar kyon jaate hain"). The owner's log: Google failed setLanguage on every Hindi chunk, the
  restore answered "not applicable" because its ten were already spent, yet speak() on the SAME client returned SUCCESS - a
  dead client cannot do that - and the scan's fresh clients got SUCCESS from Google with ZERO voices. AOSP's setLanguage
  returns LANG_NOT_SUPPORTED (-2) not only for a dead client but also when the engine's getDefaultVoiceNameFor is empty or
  its getVoices() lacks that name, i.e. an engine that is up but has not loaded its voices yet, which is a cold Google
  after a reboot or after this app was force-stopped.
- RESTORING THAT ENGINE shut its client down and built a new one, over and over, while it was still starting: each one a
  new session through the system's TTS manager, and after ten the engine was given up on for the life of the process. It
  never helped - the engine was alive - and it kept the engine from ever settling.
- THE TEST IS AOSP's OWN: getVoices()'s runAction error result is NULL (no connection, or the call threw), while a
  connected engine answers a Set, empty or not. So connected AND bound to the engine we asked for keeps the client; the
  next utterance calls setLanguage again (curLocale stays unknown) and speaks the moment the engine has its voices, while
  dead or re-bound elsewhere (the AOSP fallback to the default engine, i.e. us) restores exactly as before. The -1 / -2
  taxonomy behind it is in "a negative setLanguage is not always a dead client".

SERVICE SLICE BQ (2026-12-28): EasyVoiceTtsService.kt, the recall waits for the engines. 1 comment block, 28 comment
lines out, 4 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - why the
screen reader is recalled only after this process holds its engines, and what holds them now.

- THE SCREEN READER IS RECALLED ONLY ONCE EASY VOICE HOLDS ITS ENGINES (owner's log, 2026-11-25: "jaise hi application ko
  update kiya ... us TTS se koi language read nahin kari" - Google TTS refused Hindi, setLanguage = -2, and never answered
  a speak, not even with onStop, until its process was killed; the same as "force stop karta hun to Google mar jata hai",
  2026-09-23, and "ram ko clear karke ... fir chalna shuru ho jata hai", 2026-11-11).
- THE ORDER WAS THE FAULT, and it is read in the sources rather than assumed: during the install our process is dead, so
  TalkBack fails over to the next engine - Google - and reads the installer's own screens with it (see afterAppUpdated
  above); the recall (notifyChange of TTS_DEFAULT_SYNTH) reaches TalkBack's FailoverTextToSpeech.updateDefaultEngine ->
  setTtsEngine, whose first act is TextToSpeechUtils.attemptTtsShutdown(tts), so its Google client is shut down AT ONCE
  while it may still be speaking; that client was the only binding Google's TTS service had (ours died with our process),
  and AOSP's ActiveServices brings a service that is neither started nor bound down - so Google's service was destroyed
  mid-sentence, re-created a moment later in the same process by our own bind, and Google came out of that refusing Hindi.
- RECALLING AFTER THIS PROCESS HOLDS ITS ENGINES is what keeps Google's service alive through the recall (onCreate's
  initAllEngines builds the first wave before it returns; onStartCommand always runs after onCreate). CORRECTED
  2026-12-27: this used to say "our own keep-alive binding to every engine", and that binding is gone. What holds them now
  is our own CLIENTS - a TextToSpeech per engine, built by the walk - so TalkBack leaving Google still takes away one
  binding of two: the service stays, and TalkBack's request is only stopped (stopForApp). So the recall still goes through
  the service's own start: onStartCommand does it.

SERVICE SLICE BP (2026-12-28): EasyVoiceTtsService.kt, who is speaking. 1 comment block, 35 comment lines out, 4 in, no
code line touched: stripped of comments the file is identical to the tip. One behaviour - the engine named as speaking, the
wait its death has to unblock, and why that wait has no clock.

- onSynthesizeText ends by parking the SCREEN READER'S synthesis thread on syncLock until the utterance listener sets
  isStopped or isFlushed. If the target engine accepts a speak() and then never calls back, that thread parks forever -
  the screen reader has one synthesis thread, so from that moment the whole device stops speaking. AutoTtsService:2165 has
  the same bare o.wait() and the same defect.
- THERE IS NO TIMEOUT HERE, AND THERE MUST NEVER BE ONE. A clock cannot tell "this engine is dead" from "this paragraph is
  long", so any number picked is a guess that either cuts off real speech or leaves the hang in place. Android already
  reports the real event.
- WHY AN EVENT IS ENOUGH, read from AOSP rather than assumed: TextToSpeechService dispatches onDone, onError or onStop for
  every speech item it processes, and dispatchOnError(ERROR_SERVICE) even for items it refuses, so a live engine ALWAYS
  calls back; the one path with no callback is the engine's process going away, where TextToSpeech's own
  Connection.onServiceDisconnected just sets mService = null and tells the app nothing (dispatchOnInit(ERROR) fires only
  if a connect was still in flight), which is exactly why this hung.
- WE USED TO HOLD OUR OWN BINDING to every engine, and the old comment said so - bindEngineKeepAlive was called for each
  one as the pool is built, and Android called onServiceDisconnected / onBindingDied on it the moment that process died.
  IT IS DELETED (2026-12-24): the research on the documented path says the client's own answers are the signal - speak
  returning ERROR, the listener's onError, getLanguage() null - and that our binding was what kept a wedged engine alive.
  What the comment described as a free signal was the mechanism that made the death never happen.
- speakingPkg names the engine currently holding the utterance, so the connection callback can tell "the engine I am
  waiting on died" from "some other engine in the pool died", and it is cleared when the utterance ends.
- WHO IS SPEAKING, MIRRORED FOR THE SCAN (2026-12-24): the scan must not read an engine while another one holds the
  utterance, and speakingPkg is an instance field, so it is one property over speakingPkgField - every existing assignment
  keeps working and there is exactly one place that can forget to mirror it.

SERVICE SLICE BO (2026-12-28): EasyVoiceTtsService.kt, the first utterance waits for the first scan. 1 comment block,
13 comment lines out, 4 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
why awaitFirstScan holds the synthesis thread, for how long, and what it does when the scan does not come.

- THE FIRST UTTERANCE WAITS FOR THE FIRST SCAN, BOUNDED (owner's outcome, 2026-12-26: "an engine installed before its
  screen is opened still speaks"). t0 measured the other order: a fresh install, a client that speaks before anything has
  scanned, an empty language list, no engine, and a -4 for a list that does not exist yet. The scan's own result is the
  event - resultApplied() rebuilds and saves the lists, then moves scanState.applied - so this waits on exactly that, and
  on nothing else.
- WHY THIS THREAD: onSynthesizeText runs on AOSP's synthesis thread, which exists to do this utterance's work. The wait is
  NOT in loadLanguage, where it would sit inside synchronized(this) on a binder call from the CLIENT's thread - it would
  hold the service monitor and block the client, which is the one thing this must not do.
- WHAT IT COSTS: the synthesis thread, for up to RESTORE_INIT_BOUND_MS - the same 30 s every engine start gets, rather
  than a new number. The client's speak() has already returned SUCCESS, so no client blocks; other utterances of this
  service queue behind ours, once, on a cold start.
- AND IT FALLS THROUGH, never fails: the utterance then ends through the no-engine exits with a code (-4), so the client
  is told something it can act on. A scan whose result is held (applyOrHold, when a screen of ours is up and the main
  screen is not) makes this run to the bound, and the log line says which of the two happened.
- THIS ENTRY ALSO REPAIRS SLICE BN'S RANGE. BN replaced 24 lines of the reload banner and the paragraph here began two
  lines before its end, so BN took this paragraph's first two lines with it: "THE FIRST UTTERANCE WAITS FOR THE FIRST
  SCAN, BOUNDED" and "t0 measured the other order". Both are restored in full above, which is why this entry opens with
  them; the site keeps the pointer instead. No other line was lost - BN's diff was 24 comment lines out and 3 in, and the
  file's comment count moved by exactly 21.

SERVICE SLICE BN (2026-12-28): EasyVoiceTtsService.kt, the language list reloaded at the point of use. 1 comment block,
24 comment lines out, 3 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
why reloadLanguagesIfMissing exists and why the reload runs outside the list monitor.

- AutoTtsService.P(), new in 5.7.7.26 and called from exactly here - after the opening log line and before anything else:
  `synchronized (c3.n.c) { if (!this.w || c.isEmpty()) { log(...); this.e0(); } }`. `w` is set at the end of e0(), the
  loader. So the list is reloaded at the point of use if it was never loaded or has come back empty, rather than
  synthesising with nothing to route by. Ours loaded once in onCreate and never looked again, so a service that started
  before the scan had written anything kept an empty list for the rest of its life.
- THE GUARD IS READ UNDER THE LIST'S MONITOR AND THE RELOAD RUNS OUTSIDE IT, deliberately. Holding the list monitor across
  loadLanguages would take `this` while holding `languages`, and onLoadLanguage takes them the other way round - `this`
  first, then `languages` inside LangStore.loadPlan / engineFor. Android calls onLoadLanguage on binder threads, so the
  two orders can meet and deadlock, and speech would stop with no error at all. AutoTTS has no such hazard: its P() holds
  only the list monitor and e0() re-enters the same one.

SERVICE SLICE BM (2026-12-28): EasyVoiceTtsService.kt, the dedicated-engine guard. 1 comment block, 38 comment lines out,
4 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - what the guard before
a dedicated load pins, and the defect that used to sit in the flag it reads.

- THIS GUARD PINS ONE VOICE PER ENGINE, NOT PER LANGUAGE, and until 2026-09-11 it was the only path in the app that could
  keep the wrong voice while writing NOTHING to the log.
- IT IS AutoTTS's, byte for byte: h0 (noexc:1023) wraps its whole body in `if (!bl || !((k0)f.get(d)).f)`, which is
  `if (dedicated && localeSet) skip` written the other way round, and `localeSet` is assigned at the SAME seven sites in
  both apps (three in loadVoice, one in loadVoiceOriginal, three here). The guard itself is parity and stays.
- WHAT WAS A DEFECT WAS THE FLAG IT READS, fixed upstream in forgetClientState() (2026-09-16): restoring an engine replaces
  `tts` without clearing localeSet, so this guard returned for a client that had never had a language loaded into it, and
  because the guard returns BEFORE any setLanguage or setVoice, nothing could discover the client was dead - so the
  restoreEngine those failures trigger never ran either. The plain loadVoice path heals itself from a bad restore because
  it does make those calls and does see them fail; this path could not, which is why "Use dedicated engines" went
  permanently silent where the normal path only stuttered.
- WHAT IT MEANS is worth stating, because it matches a real report: "Use dedicated engines" assumes one engine per
  language. Put Hindi, Gujarati and Marathi all on Google TTS and the FIRST to load pins that engine's voice; every other
  language on it is skipped here and speaks in the first one's voice for the life of the process, whatever the detector
  said. The owner reported exactly that on 2026-09-11 (Marathi read in the Hindi voice, either order), and detection was
  measured clean - tools/verify/devanagari/run.sh.
- THE LINE BELOW IS A LOG, NOT A BEHAVIOUR CHANGE: without it the one path that can silently keep the wrong voice left no
  trace at all, so no log the owner sends could name it.
- A VOICE AN APP PUT ON THE ENGINE (appLoaded) is not the voice this guard keeps: the language's own voice is loaded back
  first, then kept.

SERVICE SLICE BL (2026-12-28): EasyVoiceTtsService.kt, what the walk's end does. 2 comment blocks, 5 comment lines out,
3 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - the two things
initFinished must not do, and the reason it reports.

- A DESTROYED SERVICE STARTS NOTHING: not the second wave, not the scan. The guard is the first statement, so nothing
  below it runs once the service is going away.
- THE WALK'S END REPORTS THE REASON, NOT THE MOMENT (2026-12-23). After an update the pending why is "Easy Voice was
  updated", so the INFO line a field log carries names the update rather than "all engines are ready". It is cleared as
  it is used: this walk's end has no business reporting a start that belongs to an earlier one.

SERVICE SLICE BK (2026-12-28): EasyVoiceTtsService.kt, the branch with no engine to hold. 1 comment block, 6 comment
lines out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - what the
walk does when there is no engine to hold yet.

- NO ENGINE TO HOLD: the scan is asked for, and the reader is NOT called back (recallWhenEveryEngineIsHeld). A reader told
  to come back with nothing of ours behind it is the teardown that silences the engine it leaves - the same rule as the
  walk's own recall, at the one branch that had no engine to point at. startupScan's result can fill the pool later, and
  the walk's end recalls then.

SERVICE SLICE BJ (2026-12-28): EasyVoiceTtsService.kt, every engine is held again. 1 comment block, 14 comment lines
out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - why every engine
is bound and started rather than only the ones a language uses.

- Nothing moved. The whole paragraph is already in docs/INVARIANTS.md #52, which the block's own last line names: the
  owner's 2026-12-10 words, build 1042 holding only the engines a language used (no client, no keep-alive, no start) with
  BIND_INCLUDE_CAPABILITIES and the binding's callbacks on their own thread; the regression showing in the two updates
  whose dying process ran that code (1042 -> 1043 -> 1044) because what decides whether an engine's service survives an
  update is what the dying process held (ActiveServices.killServicesLocked); the engines it no longer held including
  other TTS apps that bind Google themselves (a router such as AutoTTS), which our process used to keep up and start
  (keepEngineStarted), so their own bindings outlived our death; and all three pieces undone, every engine bound and
  started as through build 1041.
- Two lines stay at the site, pointing at INVARIANTS #52 and at this entry.

SERVICE SLICE BI (2026-12-28): EasyVoiceTtsService.kt, the two waves. 1 comment block, 9 comment lines out, 2 in, no code
line touched: stripped of comments the file is identical to the tip. One behaviour - which engines start at a cold start,
and what starts the rest.

- TWO WAVES (owner, 2026-10-01: "process over kar raha ho ... latency"). Every installed engine used to be bound and built
  at once at a cold start, the ones no language uses included, so the first utterance waited behind that crowd. The
  engines a language is set up on start now; the rest start the moment the last of those has answered - its init, its
  failure or its 30 s watchdog, which initFinished counts. An EVENT, not a clock. No language maps to a second-wave
  engine, so nothing waits for one; until it starts it is state 0, which only awaitEngineStarting reads, and only for a
  language's own engine.

SERVICE SLICE BH (2026-12-28): EasyVoiceTtsService.kt, the startup-walk banner over startNextInitEngine. 1 comment block,
28 comment lines out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
one step of the walk and the three decisions behind it.

- Nothing moved. All four paragraphs are already in the FORTY-NINTH SLICE entry ("the startup-walk header"), line for
  line: one step of the walk constructs walkList[initializingIndex] and skips (at -1) any engine whose constructor throws;
  state = -1 rather than 0, because 0 is invisible to every recovery path (onEngineProcessBack acts on -1 only and
  initAllEngines runs once from onCreate), so a constructor that threw mid-update left the engine dead for the life of the
  process; the 30 s watchdog with shutdown() and the one-shot flag, so an engine that never answers does not hold every
  engine after it at 0; and every engine starting at once, since each client owns its cell, index, one-shot flag and
  watchdog, with initializingIndex counting finished inits so walkPending and recoverEngineNotReady keep their meaning.
  The block's own last line already pointed there ("The whole account: CODE_NOTES, "the startup walk"").
- Two lines stay at the site, pointing at the entry.

SERVICE SLICE BG (2026-12-28): EasyVoiceTtsService.kt, the first engine's constructor. 1 comment block, 22 comment lines
out, 3 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - why the walk's
first construction is wrapped, and why its recovery is the listener's own.

- THE FIRST ENGINE'S CONSTRUCTOR IS GUARDED NOW (2026-09-10), and it was the last bare one in the app. restoreEngine's own
  comment even claimed "initAllEngines already guards the identical call" - it did not: only EngineInitListener's walk over
  engines 2..N was wrapped, and engine ONE was constructed bare, right here.
- A TextToSpeech constructor does real work: it reads Settings.Secure, resolves the engine and calls bindService, so it
  throws when that engine is mid-update - exactly what a Play Store update of a TTS engine produces, because the package
  is briefly unresolvable. And this runs from the SERVICE's onCreate, which does not wrap it either, so the throw killed
  onCreate: the TTS service dead at startup, the phone with no voice at all, and START_STICKY restarting it straight back
  into the same state.
- THE RECOVERY IS NOT INVENTED - it is byte for byte the loop EngineInitListener already uses for every OTHER engine: log,
  step initializingIndex, try the next one. On the happy path this is what the old code did, statement for statement. A
  wrapper left in the pool at state 0 is inert: loadVoice* only ever matches state == 2 and onEngineProcessBack only acts
  on state == -1, which is already true of the listener's failure path.

SERVICE SLICE BF (2026-12-28): EasyVoiceTtsService.kt, the two notes at the top of restoreEngineMain. 2 comment blocks,
5 comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
why this builds a client at all, and why nothing is waited for first.

- Nothing moved. Both blocks are the notes on the rebuild and on going through the system, and their argument is already
  in the SERVICE SLICE AA entry line for line: the release drops our client, the started service and our binding, and
  then SOMETHING HAS TO ASK, because AOSP builds an engine for a TextToSpeech constructor and for nothing else - so
  refusing the rebuild left his phone with a released engine and no replacement (his 1216 log: "not ready" at startup,
  three refusals, zero constructions); nothing refuses it since 2026-12-27 and the bound on a cycle is the count at
  FAILED_BUILDS_MAX, not a refusal. And the two waits that used to stand there were about our own keep-alive binding,
  which is gone (2026-12-24), so what is left is the constructor's bind, which is the system's.
- One line stays at the site, pointing at the AA entry.

SERVICE SLICE BE (2026-12-28): EasyVoiceTtsService.kt, how a restore reaches the engine. 1 comment block, 29 comment
lines out, 5 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - why every
client goes through the system's TTS manager rather than our own binding, and what restoreEngine's two flags mean.

- THROUGH THE SYSTEM, NOT AFTER OUR OWN BINDING (owner, 2026-11-11: "Google TTS ... update ... scan Karke restore bhi
  nahin kar raha hai ... ram ko clear Karke ... fir Chalna shuru ho jata hai"). Every client we build goes through the
  system's TTS manager (TextToSpeech's public constructor: isSystem = true; TextToSpeechManagerPerUserService binds the
  engine), and system_server starts the engine's process itself. Our keep-alive binding used to be the other path, an
  app's own bind, and two things could keep it from ever seeing the process come back, read in AOSP main (ActiveServices):
  a bind made while the package is FROZEN for its install is parked in mPendingBringups (deferServiceBringupIfFrozenLocked)
  and is brought up only by a PACKAGE_CHANGED for that package (BroadcastController ->
  schedulePendingServiceStartLocked), or dropped when the record is brought down; and a phone maker's auto-start control
  may refuse one app starting another app's process, and our bind is such a start while the system's is not. The binding
  is gone (2026-12-24); the reasoning is kept because it is why every client goes through the system and nothing waits on
  a bind of ours.
- BEFORE THIS, a restore waited for that binding (processGone / engineProcessUp) and refused otherwise - also when the
  engine's package had just been replaced and when the settings scan had just read the engine through a fresh client.
  Nothing else could start the engine (the reader speaks to us, not to it), so its languages stayed silent until this
  process died.
- `viaSystem`: the event says the engine can be reached (its package was installed, replaced or changed; the scan read
  it), so the restore is made now and the system brings the engine up. It is read by the restore's own log line, which
  says whether this one came from an event; its other half, the released instance, is gone (2026-12-27).
- `quiet`: the wrapper stays at -1 while the restore is in flight, so no utterance waits for a restore whose engine may
  still be mid-install (awaitEngineStarting waits on 0 and 1 only).
- THE DANGLING LINE CARRIED IN THE PREVIOUS SLICE, ANSWERED FROM THE CODE RATHER THAN GUESSED. `easyVoiceChosen` is a
  real function, called from onDefaultEngineChanged when Settings.Secure.TTS_DEFAULT_SYNTH turns into our package. It
  logs "Easy Voice was chosen in the system's TTS settings", rearms every engine's restore with viaSystem = true, bumps
  EngineFinder.changeSeq and asks for the scan; INVARIANTS.md records it in the restoreSpent row and in the
  scan-trigger row. So the line names one of the events that hands a restore back - what the NO BUDGET bullet is about -
  and no sentence of the block it came from survives to say what it was doing there. It is recorded, not explained.

SERVICE SLICE BD (2026-12-28): EasyVoiceTtsService.kt, what a restore is now. 1 comment block, 22 comment lines out,
4 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - the shape the restore
took, and the budget it lost.

- WHAT IT IS NOW, per engine: `restoring` instead of the global slot, so every engine that needs one restores at the same
  time, and one engine's slow bind never holds another's back.
- NO BUDGET (owner, 2026-12-23: "the client should restore again, meaning refresh again. That is how it should work."). A
  restore used to be spent once per episode and handed back only by an event; an engine that stayed alive and wedged never
  produced one, so the client stayed stale until its process was killed. Every event below still refreshes, and a refusal
  that names a stale client refreshes too. What is coalesced, not counted, is a second refresh while one is in flight
  (restoring, restoreWanted).
- A KNOWN-DEAD PROCESS used to be waited for: `processGone` was set by the keep-alive binding's death callbacks, and the
  restore ran from onServiceConnected instead of racing the system's restart. That binding is gone (2026-12-24), so what
  waits now is the next event, below.
- STATE 1 WHILE IN FLIGHT, so no loader picks the wrapper (they all match state 2) and recovery does not start a second
  one (it acts on -1 only).
- NO CAP, NO COUNTER AND NO CLOCK on the speaking path: nothing can loop, because nothing but an event can hand the
  restore back.
- IT RUNS ON THE MAIN LOOPER, like every callback that ends it: the flags are then only ever touched on one thread, and a
  caller on the synthesis or binder thread never builds a TextToSpeech inside onLoadLanguage.
- The block carried one dangling line with no sentence around it - "Easy Voice was chosen in the system's TTS settings
  (easyVoiceChosen)". It is kept here verbatim rather than dropped, and the next slice's entry says why it is dangling.

SERVICE SLICE BC (2026-12-28): EasyVoiceTtsService.kt, what a restore is for. 1 comment block, 26 comment lines out,
3 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - why a dead engine's
client is replaced rather than repaired, and what the restore used to do instead.

- WHAT A RESTORE IS FOR, read from AOSP rather than assumed. Every client connects through the system's
  TextToSpeechManagerService, whose session connection does, when the engine's process dies:
  `if (!connected) { runSessionCallbackMethod(mCallback::onDisconnected); ...; mCallback = null; }` so the client's
  Connection loses mService AND mServiceConnection, and nothing ever reconnects it - the manager has dropped the
  callback. A client whose engine died is dead for good, and building a new one is the only cure. That is what a restore
  is. It cures NOTHING else: a live engine that says no (no voice data, still loading its voices) is kept, never
  restored - setLanguageFailed / setVoiceFailed decide that first.
- WHAT WAS WRONG WITH THE OLD ONE, AutoTTS's shape carried over: one global slot (restoringIndex), so a second engine
  could not be restored while the first was in flight; ten tries per engine, refilled every time the engine said
  anything (onStart) or reconnected; and called from every failure path, so a language on a broken engine tore that
  engine down again on every utterance until the ten ran out - each teardown a new session through the system's TTS
  manager, each cutting off whatever else the engine was saying. And on a process death it restored TWICE: once from
  onServiceDisconnected, while the process was still down and the new bind could only wait for the system's own restart
  (a bind to a service pending restart does nothing, ActiveServices.bringUpServiceLocked), and again from
  onServiceConnected when it came back.

SERVICE SLICE BB (2026-12-28): EasyVoiceTtsService.kt, what a late onInit does. 2 comment blocks, 4 comment lines out,
2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - what the walk's init
listener does with a callback that arrives too late.

- ONE SHOT: an onInit that lands after the watchdog gave up on this engine belongs to a step the walk has already left.
  The compareAndSet on `done` decides it once; the callback shuts down the client it carries and returns, so it touches
  no wrapper and cannot advance a walk that has moved on.
- A SERVICE DESTROYED MEANWHILE releases the client and touches no wrapper, as RestoreInitListener does: the destroyed
  flag is checked once the client is out of pendingClients, so a service that is going away shuts that client down
  instead of writing it into the pool.

SERVICE SLICE BA (2026-12-28): EasyVoiceTtsService.kt, the guard around EngineInitListener's body. 1 comment block,
5 comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
why this listener's body is wrapped in a catch at all.

- GUARDED 2026-09-11 FOR THE SAME TWO REASONS AS RestoreInitListener: this runs on the main looper, so an escape is a
  process death; and this is also the only thing that advances the pool walk, so every engine after the one that threw
  would never be initialised, and every language on those engines would answer "TTS is not ready" for the life of the
  process.

SERVICE SLICE AZ (2026-12-28): EasyVoiceTtsService.kt, each init owns its client. 1 comment block, 25 comment lines out,
3 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - what EngineInitListener
captures, and the cross-engine bug the shared field it replaced caused.

- EACH INIT OWNS ITS CLIENT, and the shared field it replaces was a real cross-engine bug (2026-09-09). `initializingTts`
  was ONE field written by the pool walk here AND by restoreEngine, and read back by both listeners in their onInit - with
  no mutual exclusion between them, because initAllEngines and restoreEngine each take `this` while the listeners do not.
  Both run on the main thread, so they interleave at message boundaries, which is exactly where this landed: the pool walk
  constructs TextToSpeech(engine3) and returns to the looper; engine5 dies, onServiceDisconnected runs restoreEngine, which
  overwrites the field; engine3's onInit arrives and does enginePool[3].tts = <engine5's client>. Engine 3's wrapper then
  holds a client bound to engine 5, so every utterance routed to engine 3 is spoken by engine 5 - wrong voice, wrong
  language - and once the restore lands too, two wrappers share one client and each one's setLanguage/setVoice clobbers
  the other's.
- THE HOLDER ARRAY is the same shape the engine scan uses, and for the same AOSP reason: onInit can fire INLINE on the
  constructing thread, but only ever with ERROR (TextToSpeech.java 871, 877, 907, 2385, 2476 - the only dispatch that can
  carry SUCCESS is inside SetupConnectionAsyncTask.onPostExecute, which is always asynchronous). So on SUCCESS the
  constructor has long returned and cell[0] is set; on the inline ERROR path cell[0] is still null, and storing null there
  is strictly better than storing some other engine's client on a wrapper we are marking dead.

SERVICE SLICE AY (2026-12-28): EasyVoiceTtsService.kt, where the pool walk's init listeners run. 1 comment block, 18
comment lines out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
why the two listeners the walk constructs hand to onMainThread before touching anything.

- onInit IS NOT ALWAYS ON THE MAIN THREAD, and both listeners assume it is (2026-09-23, read from AOSP main). The public
  TextToSpeech(Context, OnInitListener, String) constructor passes isSystem = TRUE, so every client connects through
  SystemConnection: the system's TextToSpeechManagerService binds the engine for us and answers over
  ITextToSpeechSessionCallback. A SUCCESS still arrives on the main thread (SetupConnectionAsyncTask.onPostExecute), but
  SystemConnection's onError does dispatchOnInit(ERROR) on the BINDER thread that callback lands on, and dispatchOnInit
  calls the listener inline when there is no executor.
- SO AN ENGINE THAT COULD NOT BE BOUND - mid-update, frozen, missing - ran these listeners on a binder thread, where they
  grow enginePool (a plain ArrayList the main thread also walks), step initializingIndex, and construct the NEXT engine's
  client while the main thread may be doing the same. Everything they touch is main-thread state, so they are moved onto
  it. On the main thread already, nothing changes: the body runs inline exactly as before.
- The restore's own listener has the same fact recorded in the SERVICE SLICE AJ entry ("ERROR ARRIVES ON A BINDER
  THREAD"); this one is the walk's pair, not that listener.

SERVICE SLICE AU (2026-12-28): EasyVoiceTtsService.kt, which failures are lasting. 2 comment blocks, 4 comment lines
out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - how
failureIsLasting decides, and why an in-app chunk is not evidence.

- AN IN-APP CHUNK THAT FAILED TO SYNTHESIZE OR PLAY IS NOT A LASTING FAILURE OF THE LANGUAGE'S SETTING. The in-app voice
  is the app's own, not an engine that can be away, so a chunk it could not speak says nothing about the language's
  engine. engineUpAndAnswering answers false for it, so a FAIL_SPEAK on an in-app voice moves the setting only through
  engineGoneForGood - nothing of the voice left on the phone (InAppVoices.hasVoices). A FAIL_LOAD still goes through
  voiceLoadLasting like any other engine.
- THE ANSWERS THAT NEED NO CALL FIRST. failureIsLasting answers false for an empty package, and otherwise decides from the
  kind: FAIL_LOAD takes voiceLoadLasting, FAIL_SPEAK takes engineUpAndAnswering, every other kind is false. Only when
  that answer says "stay for now" is the package manager asked (engineGoneForGood, one binder call) - the one answer
  that can turn a stay into gone for good. The || short-circuits, so an engine the kind already condemns is never asked.

SERVICE SLICE AX (2026-12-28): EasyVoiceTtsService.kt, an in-app voice in the backup search. 1 comment block, 2 comment
lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - why step 1
loads an in-app voice without asking whether it is live.

- A DOWNLOADED IN-APP VOICE OF THE LANGUAGE (PIPER) IS READY WHENEVER IT IS ON THE PHONE. Every other engine has to be
  live before step 1 of the backup search loads the language on it - live() checks the pool, the state, and that the
  client is still bound to that package - because an engine app can be killed or re-bound between the scan and now. An
  in-app voice is not an engine app: it has no client that can be live or not, so it is loaded directly.

SERVICE SLICE AW (2026-12-28): EasyVoiceTtsService.kt, the backup search. 1 comment block, 18 comment lines out, 3 in,
no code line touched: stripped of comments the file is identical to the tip. One behaviour - how findBackupEngine finds
an engine for a language the current one could not speak.

- THE BACKUP SEARCH, REWRITTEN (owner, 2026-10-06: "purana delete karke bilkul nai tarike se ... acche se likhna"). One
  question per engine, in a fixed order, and the language LOADED on the first engine that can take it - loadVoice is the
  only thing that proves an engine can speak it now. `tried` grows with every engine asked, so nothing is asked twice
  and the search always ends. It answers the engine and the locale it was loaded with.
- THE ORDER. 1. The voices the last full scan saved, in scan order - the user's own engines first, with the locale the
  scan found for the language. 2. Every engine that is live right now, asked isLanguageAvailable. 3. Installed TTS
  services that are not live are brought up (bound and restored) for the NEXT chunk: a bind is asynchronous, so this
  chunk cannot wait for one, and the next finds it live in step 2.
- IT IS LOADED AT "*Default", the variant setUpAlternative stores, so the backup speaks this chunk with the voice the
  next utterance will get too. It used to pass "", which loadVoice treats as "keep the voice this engine already has" -
  another language's named voice could be kept.

SERVICE SLICE AV (2026-12-28): EasyVoiceTtsService.kt, the stand-in kept across utterances. 1 comment block, 6 comment
lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - what
appStandInCache holds and when it is dropped.

- THE ENGINE STANDING IN FOR AN APP'S LANGUAGE WHILE ITS OWN IS AWAY IS KEPT FROM ONE UTTERANCE TO THE NEXT, keyed
  "appPkg|iso3" -> (engine, locale). The search that finds it also loads the language on it - loadVoice is what proves an
  engine can speak it now - so kept, the search and that load run once per outage, instead of on every utterance for
  every language of the app: the cost the old rewrite paid every time.
- Dropped when the app's own engine is usable again, or when the stand-in itself cannot be used.
- The rest of the invert-TTS record is in the INVERT TTS bullet of the per-utterance entry: the app's voice keeps naming
  its own engine, so it is back the moment that engine is; the key is built only where a stand-in can be involved
  (owner, 2026-11-20); and the app's voice is MOVED to the stand-in only when its engine is gone for good
  (failureIsLasting), not while the startup walk has simply not reached it.

SERVICE SLICE AT (2026-12-28): EasyVoiceTtsService.kt, the alternative engine and its scan. 1 comment block, 24 comment
lines out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - what
happens to a language whose engine stops working: the scan, its order, and when the setting moves.

- A TTS THAT STOPS WORKING HANDS ITS LANGUAGE TO ANOTHER ONE, AT THAT MOMENT (owner, 2026-09-23: "achanak se vahan per
  kuchh TTS ki awaaz nahin a rahi hai ... Google TTS nahin chal raha hai to automatically scan karen aur use language ke
  liye jo bhi TTS available ho pahle ... vah setup ho jana chahie usi time per ... aur settings bhi update ho jaani
  chahie"). DELIBERATE DEPARTURE -- AutoTTS stays on the configured engine and says nothing.
- CALLED FROM TWO PLACES, BOTH AT THE MOMENT OF FAILURE: onLoadLanguage, when its load could not put the language on its
  engine (no live client, or setLanguage failed -- including "no voice data"), and the speak path, when the engine fails
  the chunk it was given (onError, speak() failing, its process dying, its client re-bound elsewhere). The speak path
  then says the same chunk again on the engine chosen here.
- THE SCAN, DONE THEN AND THERE: first the voices the last full scan saved (voice_N, in scan order -- "jo pahle mil
  jaaye scanning mein"), then every engine that is live right now, asked directly with isLanguageAvailable. An engine
  that is not live is asked to come back and skipped for this chunk. Easy Voice itself and every engine already failed
  for this chunk are skipped, so the search always ends.
- THE SETTING IS UPDATED AT ONCE (setUpAlternative) -- except in Google mode, whose engine is fixed, and while the
  startup walk has simply not reached the configured engine yet, which is not a failure. The invert-TTS switch narrows
  this further: what a failure is worth is in the FORTY-EIGHTH SLICE entry.

SERVICE SLICE AQ (2026-12-28): EasyVoiceTtsService.kt, the voice list handed to a client. 1 comment block, 5 comment
lines out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - what
onGetVoices answers and how often it builds it.

- BUILT ONCE PER LANGUAGE-LIST VERSION (owner, 2026-10-01): a screen reader's every setLanguage asks for the whole list,
  and it was rebuilt - one Voice and one Locale per language - each time. The names come only from iso3 and disabled, and
  LangStore.listVersion moves on every write to either. A Voice is immutable; each caller gets its own list.

EIGHTEENTH SLICE (2026-12-26): the palette block in `ComposeTheme.kt`, 90 comment lines out, 13 in, no code line
touched. It is the most load-bearing comment in the UI and it all moves here:
- THE APP IS PITCH BLACK, AND THE PALETTE IS STILL THE LIBRARY'S (owner, 2026-09-17): "Set a pure, pitch-black
  background across all screens ... use a small, regular-weight light purple font for option labels. For buttons, use
  a dark purple background with white text."
- THIS REVERSES THE 2026-09-08 DECISION recorded here, which took lightColorScheme()/darkColorScheme() unmodified and
  let isSystemInDarkTheme() choose between them. It has to reverse it: a light purple label is a light purple label on
  black and nothing at all on white, so the request only means one thing if there is ONE scheme. The app is black
  whatever the phone is set to, exactly as before 2026-09-08, and the two window themes and the bar-icon style go back
  with it. Do not "restore" the system-following version without the owner asking.
- THE OWNER'S OTHER INSTRUCTION WAS TO LOOK FOR THIS IN THE LIBRARY FIRST ("pahle to library aur open source se hi
  hamen pata karna chahie"), so the pinned material3-android-1.4.0 jar was searched rather than the docs:
  `unzip -l material3-android-1.4.0.jar | grep -iE "amoled|contrast|subheader"` returned NOTHING - 1,367 classes and
  not one of them. So there is no shipped AMOLED scheme, no contrast-level API and no list-subheader composable in
  this version; androidx.preference is still View-only at 1.2.1 with no Compose form (checked in Google Maven's own
  group-index.xml), and adopting it would break INVARIANTS #28, which fails the build on any android.view.*. Nothing
  to adopt - but the VALUES are all still the library's, and that is what stops this being a hand-picked palette.
- EVERY COLOUR IS A MATERIAL TONE, READ OUT OF THE JAR'S OWN BYTECODE. PaletteTokens builds each tone with
  Color(r, g, b), so `javap -c` over the pinned artifact gives the exact values rather than a recalled hex:
  PaletteTokens.Neutral0 #000000 (the pitch black), Primary80 #D0BCFF (the light purple), Primary40 #6750A4 (the dark
  purple), Primary100 #FFFFFF (the white). Two of those already sit where they are needed, which is why the override
  list is six roles rather than fourteen: `primary` in the dark scheme IS Primary80, so the "light purple" the owner
  asked for is the colour the library was already handing this app for accents, outlined-button labels, sliders,
  radios and switches - the option labels are simply pointed at it; and Primary40 + Primary100 is Material's own
  primary/onPrimary pair out of the LIGHT baseline scheme (ColorLightTokens, same javap run), so "dark purple
  background with white text" is a pairing the library ships and guarantees, not two hexes chosen to look nice.
- MEASURED, against floors of 4.5 for text and 3.0 for a UI component: body text onSurface #E6E0E9 on black 16.20;
  option label primary #D0BCFF on black 12.32; description onSurfaceVariant #CAC4D0 on black 12.32; outlined label
  primary on black 12.32; FILLED BUTTON white on #6750A4 6.44; app bar title white on #6750A4 6.44; button FILL
  #6750A4 against the page 3.26; control outline outline #938F99 on black 6.63; error text error #F2B8B5 on black
  12.30; menu text #E6E0E9 on surfaceContainer 12.57. Every one clears, and most by a wide margin - a pure black page
  is the easiest background in the palette to sit on, which is why this change IMPROVES nearly every ratio the table
  above it used to record.
- THE ONE THING THIS RULES OUT: the obvious way to get a dark purple button is to set primary = #6750A4 and let
  Material's Button default to it. That breaks the OUTLINED button, whose label is also primary: #6750A4 on black is
  3.26:1, fine for a fill and a FAILURE for text, and ATF's TextContrastCheck would catch it on the next CI run. So
  primary stays the light purple and the filled button states its own colours through ButtonDefaults.buttonColors -
  the library's own hook. See EvButton at the bottom of this file.
- TWO FILLS STILL READ BELOW 3.0 AND BOTH ARE DECORATION: the menu's surfaceContainer (1.29 against the page) and the
  divider's outlineVariant (2.25). ATF checks TEXT against its background and IMAGES against theirs and has NO check
  for a fill against the page; the menu carries 12.57:1 text and the divider carries nothing. The menu is in fact
  better separated than it was - on the old #141218 page that same fill measured about 1.09.
- DYNAMIC COLOUR IS STILL DELIBERATELY NOT USED. dynamicDarkColorScheme is in 1.4.0 behind @RequiresApi(S) and would
  derive the palette from the user's wallpaper - the opposite of a stated pitch-black theme - and it would also mean
  the accessibility job measured whatever the emulator's wallpaper produced instead of what the app ships.

SERVICE SLICE AP (2026-12-28): EasyVoiceTtsService.kt, the voice list is parsed once. 3 comment blocks, 25 comment lines
out, 5 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - how the engine
voice list is read: split once, the two lookups taken at that moment, and the locale answers cached by their string.

- THE VOICE LIST, SPLIT ONCE (owner, 2026-10-01). loadVoice, loadVoiceDedicated, findEngineForLocale and
  switchToAlternative each walked voiceList - every voice of every engine, hundreds - calling split("#") on every entry,
  and findEngineForLocale walked it THREE times, building a Locale and its ISO codes for every entry each time. That ran
  on the main looper between two chunks. Each entry is now split once, and its Locale and ISO codes are worked out the
  first time something asks, for as long as the list lasts. A new list (persistVoiceList assigns one) or a grown one
  (loadVoiceList appends to the empty list it starts from) is parsed again. The answers are the ones split /
  parseVoiceNameAsLocale / localeIso3 / isO3Country give: tools/verify/voicelist/run.sh.
- WITH THE SPLIT LIST, TWO LOOKUPS ARE MADE WHEN IT IS PARSED (owner, 2026-11-20: "jo bhi item mili hai sabhi fix kar do"):
  the first entry of an engine and locale, and the first entry of an engine. A load walked the whole list for them -
  loadVoice for every load that was not "Do nothing!", which is every utterance of a *Default language, and
  loadVoiceDedicated likewise - and the walk's answer is exactly the first entry in list order (tools/verify/voicelist).
- ANSWERS CACHED BY THE STRING (owner, 2026-10-06): every language switch parsed the same few stored locale tags again - a
  split and a new Locale each - and loadVoiceDedicated parsed one per list entry. A Locale is immutable and compared by
  value, so handing back the same object is the same answer; NO_LOCALE stands in for null (a cache holds no null). Bounded
  like iso3OfCode's: androidx.collection's LruCache, which parses a missing tag itself (create) and keeps the 256 used most
  recently (owner, 2026-11-19: the library's cache, not a hand-written cap).

NINETEENTH SLICE (2026-12-26): the second palette block in `ComposeTheme.kt`, 44 comment lines out, 11 in, no code
line touched.
- THE APP FOLLOWS THE PHONE AGAIN (owner, 2026-09-22): "jab ham system se light mode karte hain to app light mode mein
  nahin jaati hai, to uska sab kuchh sahi tarike se complete kar do."
- THE PITCH-BLACK REQUEST IS NOT REVERSED - IT IS NOW THE DARK HALF. Dark mode is byte for byte the scheme below and
  always was; what was missing is that there was no light half at all, so a phone switched to light stayed black. The
  two schemes are THE SAME SIX OVERRIDES over Material's own light and dark baselines, which is what keeps this one
  decision rather than two palettes: background/surface Neutral0 #000000 <-> Neutral100 #FFFFFF; primaryContainer
  Primary40 #6750A4 <-> Primary40; onPrimaryContainer Primary100 #FFFFFF <-> Primary100; secondaryContainer Primary40
  <-> Primary40; onSecondaryContainer Primary100 <-> Primary100.
- THE BUTTON DELIBERATELY DOES NOT FLIP. "dark purple background with white text" was asked for as the button, not as
  a dark-mode button, and #6750A4 + #FFFFFF is Material's own LIGHT baseline primary/onPrimary pair - so keeping it in
  both schemes is the library's own guaranteed pairing either way, and the app looks like one app. Light's baseline
  primaryContainer (#EADDFF with #21005D on it) would have made the button pale and the top app bar with it.
- THE OPTION LABELS NEED NO CALL-SITE CHANGE, and that is the point of pointing them at colorScheme.primary rather
  than a hex: in dark, primary IS Primary80 #D0BCFF, the light purple that was asked for, 12.32:1 on black; in light,
  primary is Primary40 #6750A4, 6.68:1 on white. The role carries the intent across both schemes; a literal could not
  have.
- MEASURED, both schemes, against 4.5 for text and 3.0 for a UI component: body onSurface on the page 14.35 dark /
  16.10 light; option label primary on the page 12.32 dark / 6.68 light; description onSurfaceVariant 10.91 dark /
  9.19 light; white on the #6750A4 button 6.44 both; button FILL vs the page 3.26 dark / 6.68 light; control outline
  on the page 5.87 dark / 4.61 light. AccessibilityChecksTest runs ATF's TextContrastCheck over every screen in BOTH
  schemes on every CI run, so these are re-measured on the real app rather than trusted from this table.
- Built once, at class-init: these are ordinary functions, not composables, so there is no reason to rebuild 48
  colours on every composition.

SERVICE SLICE AO (2026-12-28): EasyVoiceTtsService.kt, what onLoadLanguage does with the plan. 4 comment blocks, 26
comment lines out, 6 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
the four decisions inside onLoadLanguage: the guard that must not exist, the voice it loads, the line that says why that
engine, and the catch around the load.

- NO "IS THE SERVICE SET UP YET" GUARD HERE, AND THERE MUST NOT BE ONE: if it were ever false this method would report
  the language available and load no voice at all, silently. AOSP's own TextToSpeechService.onCreate ENDS with
  onLoadLanguage(defaultLocale[0], defaultLocale[1], defaultLocale[2]), so the earliest possible call is our own
  super.onCreate(), after the logger and the logging flag, and no binder call can arrive before onCreate returns.
  AutoTTS's onCreate has the same shape - logger, version log, super.onCreate(), and only then e0()/n.o()/n.q().
- THE VOICE IS THE LANGUAGE'S OWN, FROM THE PLAN; with no engine set up for it, the auto-mode language's locale and engine.
- WHY THIS ENGINE (owner, 2026-12-24): the language, the engines that were candidates, the one that won and the fact that
  decided it. This is the question of the whole day, answerable from the file: why Google, and why not something else.
  Every value is read here.
- THE LOAD IS CAUGHT, AND IT WAS SILENT UNTIL 2026-09-11: this is the one place a "wrong voice" or "no voice" bug can
  start - a throw here means the voice was never loaded, engineIndex may already have been written, and the utterance
  goes on to speak with whatever the engine happened to be set to. Catching is right, because this runs on binder threads
  where an escape is returned to the CALLER, i.e. it would surface as a crash inside the screen reader - but swallowing it
  without a line meant the log the owner shares said nothing about it. Throwable for the same reason as everywhere else on
  this path.

TWENTIETH SLICE (2026-12-26): the window-insets block in `ComposeTheme.kt`, 37 comment lines out, 10 in, no code line
touched.
- WINDOW INSETS, ONE PLACE, EVERY SCREEN. targetSdk is 37, and from Android 15 (API 35) the system draws every app
  edge to edge and ignores android:statusBarColor and android:navigationBarColor - which values/styles.xml still sets,
  and which do nothing there. So content starts at y = 0, under the status bar; the owner's screenshot of "English
  (eng) voices" sitting on top of the clock was exactly that.
- This is the ONLY place the app pads for insets, and it is enough for every screen - present and future - because of
  two library guarantees, both read from androidx rather than assumed: (1) Modifier.windowInsetsPadding CONSUMES what
  it pads (WindowInsetsPadding.kt: "Any insets consumed by other insets padding modifiers or [consumeWindowInsets] on
  a parent layout will be excluded from [insets]. [insets] will be consumed for child layouts as well."); (2)
  Material3's Scaffold SUBTRACTS what an ancestor consumed (Scaffold.kt:
  `safeInsets.insets = contentWindowInsets.exclude(consumedWindowInsets)`), so MainActivity's Scaffold hands out an
  innerPadding of zero here instead of padding a second time. Nothing had to be told about anything.
- safeDrawing, not systemBars: it is systemBars.union(ime).union(displayCutout) (WindowInsets.android.kt), so it
  also clears the punch-hole or notch - which is what makes one device's usable top edge lower than another's, and
  why this looked like a Xiaomi-only bug - and moves content off the keyboard.
- The window itself is declared edge to edge in EvActivity, with androidx's own enableEdgeToEdge(), so there is ONE
  window shape on every API level the app installs on and this padding is exercised everywhere rather than only on
  Android 15 and up; that file's note covers the two SystemBarStyles and why the defaults were wrong for a
  permanently dark app.

SERVICE SLICE AN (2026-12-28): EasyVoiceTtsService.kt, the log line that says whether the list is the list the store
describes. 1 comment block, 6 comment lines out, 2 in, no code line touched: stripped of comments the file is identical
to the tip. One behaviour - the second of the two lines logged when a language is refused.

- WHICH ENTRIES DISAGREE WITH THE STORE (2026-12-26). The line above says what the asked language's entry holds; this says
  whether the LIST is the list the store describes. Two candidates remain: the entry the client is asked about is not the
  entry that made the count, or `disabled` moved on an attached entry without the setter. A mismatch names the second; a
  list whose entries all agree names the first. A missing flag reads as ENABLED here, exactly as `LangStore.loadLanguages` reads
  it, so this compares the same two values the loader does.

TWENTY-FIRST SLICE (2026-12-26): the haptics block in `ComposeTheme.kt`, 31 comment lines out, 11 in, no code line
touched.
- THE SYSTEM'S OWN HAPTIC TICK WHEN SOMETHING TURNS ON OR OFF (owner, 2026-09-29): "Android mein koi switch on off
  karte hain ... halka sa haptic hota hai ... vah system se ... jo system mein set ho vaisa hi."
- This is Compose's own LocalHapticFeedback, not a vibrator of ours. Read at the source
  (PlatformHapticFeedback.android.kt): every HapticFeedbackType maps to a platform HapticFeedbackConstants value and
  goes out through ViewCompat.performHapticFeedback(view, constant) with NO flags, so: the feel is the phone's own -
  the OEM decides what TOGGLE_ON feels like; the user's setting is obeyed (Android's haptics guide: "All haptic
  feedback methods respect the user's touch feedback settings by default", and performHapticFeedback honours
  Settings.System.HAPTIC_FEEDBACK_ENABLED, so touch feedback off in Settings means nothing happens here either); and
  no VIBRATE permission is needed, so the manifest does not change. Below Android 14, which has no TOGGLE_ON /
  TOGGLE_OFF, HapticFeedbackConstantsCompat falls back to CONTEXT_CLICK / CLOCK_TICK - androidx's choice, not ours.
- WHICH TYPE WHERE, by each type's own KDoc: ToggleOn / ToggleOff - "toggled a switch or button into the on / off
  position": every Switch, the language checkboxes, the "My languages" chip, and a radio button being chosen;
  SegmentTick - "switching between a series of potential choices, for example items in a list": picking a dropdown
  item. Nothing else ticks - not plain buttons, not tabs, not the sliders, which would buzz on every value through a
  drag.
- It is called from the component's own onValueChange / onClick, so a finger and a screen reader's double tap feel
  the same tick.

SERVICE SLICE AM (2026-12-28): EasyVoiceTtsService.kt, what loadLanguage's body needs and when it asks. 1 comment block,
16 comment lines out, 4 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
the single lookup that decides a load, and the staleness question the prefetch is asked.

- onLoadLanguage's body needs ONE lookup in the language index (LangStore.loadPlan, owner 2026-10-06; an index, not a
  walk, since 2026-11-19): availability, the target voice, and - for the prefetch (`needEngine`) - whether the raw code
  has an engine; null then means "no engine", decided before anything is loaded. Logging on or off, the same path: the
  log records what the plan says. tools/verify/langstore proves loadPlan.
- `stale` (owner, 2026-10-06): the prefetch passes "my utterance has ended". It is asked AFTER the monitor is taken,
  because that is where a stale prefetch used to lose the time: it waited for the lock behind some other load, a swipe
  ended its utterance meanwhile, and Java monitors are not fair - it could win the lock over the NEW utterance's own load
  and then make an engine's whole setLanguage (four binder calls) for a chunk that will never be spoken, while the new
  utterance waited. Its result was never used either way (loadOrPrefetched belongs to the utterance that started it), so
  skipping it changes nothing that is heard.

TWENTY-SECOND SLICE (2026-12-26): the "Remove animations" block in `ComposeTheme.kt`, 31 comment lines out, 10 in, no
code line touched.
- Colour and motion -> "Remove animations", the accessibility setting for people with motion sickness, photosensitivity
  or seizure triggers. The startup spinner is the only animation the app owns, and it is hidden outright when the
  setting is on.
- THE VALUE COMES FROM COMPOSE, not from a hand-read of Settings.Global, and that is a real difference rather than
  tidying: androidx already reads exactly this setting and, unlike a one-shot read, keeps watching it
  (WindowRecomposer.android.kt): `private fun Context.readAnimationScale() =
  Settings.Global.getFloat(contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)`, plus
  Settings.Global.getUriFor(ANIMATOR_DURATION_SCALE) and a ContentObserver, into a StateFlow collected into
  MotionDurationScaleImpl._scaleFactor - and it puts that MotionDurationScale into the Recomposer's own coroutine
  context (`Recomposer(contextWithClockAndMotionScale)`), which is the context rememberCoroutineScope() hands back.
  `_scaleFactor` is a mutableFloatStateOf, so reading it HERE subscribes: switch "Remove animations" on while the
  scan screen is open and the spinner goes at once. The old read could not do that.
- The try/catch is the documented contract, not caution: MotionDurationScaleImpl throws
  `error("MotionDurationScale scale factor requested before recomposer loop start")` if it is asked before the
  recomposer's ON_CREATE launch has run.
- Compose's own animations already handle a scale of 0 - InfiniteTransition suspends on `if (durationScale == 0f)` and
  waits for it to come back - so the spinner would FREEZE rather than spin without this. Hiding it is deliberately
  more than the library does: a frozen ring says nothing, and the scan headline and the polite live region below it
  carry the whole message anyway.

SERVICE SLICE AL (2026-12-28): EasyVoiceTtsService.kt, the TextToSpeechService API surface. 2 comment blocks, 13
comment lines out, 4 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
what this service answers when a client asks whether a language is available, and why two of AutoTTS's branches have no
counterpart here.

- THE SURFACE'S SHAPE: onIsLanguageAvailable answers only 0 or -2, which is why two whole branches of AutoTTS's d0 are
  unreachable and must not be ported. The correspondence between AutoTTS's code and ours is docs/AUTOTTS_MAP.md.
- NOT SUPPORTED IS A CLAIM ABOUT A LIST, SO IT NEEDS ONE (2026-12-26). AOSP asks isLanguageAvailable FIRST and asks
  loadLanguage only when the answer is >= LANG_AVAILABLE (TextToSpeech.java, setLanguage), so a -2 here stops the client
  before loadLanguage's own empty-list answer (answer AVAILABLE and let speak fail with a reason) is ever reached
  - and the client's speak() then returns its own -1 without our speak path running at all. That is t0: an engine
  installed before its screen was opened said "not supported" about a language it had never looked at. While no list
  exists in this process AND a scan is owed, the honest answer is the one loadLanguage already gives, so the client's
  setLanguage succeeds and the refusal, when there is one, carries a reason from the speak path. Nothing here waits: this
  is a binder call on the client's thread.

TWENTY-THIRD SLICE (2026-12-26): the role/state/click block in `ComposeTheme.kt`, 52 comment lines out, 15 in, no code
line touched.
- ROLE, STATE AND CLICK COME FROM THE COMPONENTS, NEVER FROM US. Owner, 2026-09-29: "not selected, selected, switch on,
  switch off ... manually kyon karna hai jab components available hai ... jis chij ke liye components available hai
  vah components use karo."
- `evControl` used to live here. It was `clearAndSetSemantics` followed by the control's role, its on/off or selected
  state and its click action, all declared a second time by hand - a copy of what `toggleable`, `selectable`, `Button`,
  `Tab` and `FilterChip` already declare. It is GONE, and each control takes those three from its own component (read
  in androidx's Clickable.kt, Toggleable.kt and ExposedDropdownMenu.kt): Modifier.toggleable(value, role =
  Switch/Checkbox, onValueChange) gives role, ToggleableState, onClick, disabled and one merged focus stop;
  Modifier.selectable(selected, role = RadioButton, onClick) gives role, Selected, onClick, disabled and one merged
  focus stop; Button / OutlinedButton / ExtendedFloatingActionButton give Role.Button and click; Tab gives Role.Tab and
  Selected; FilterChip gives Role.Checkbox and Selected; menuAnchor(PrimaryNotEditable) gives Role.DropdownList and
  click.
- The words a reader speaks for those states - "On", "Off", "Selected", "Not selected", "Switch", "Tab" - are
  androidx's own string resources (state_on, state_off, selected, not_selected, switch_role, tab). That is why they
  show up in a resource viewer of the APK. None of them is ours: strings.xml holds one string, app_name.
- WHAT IS STILL OURS, and none of it is a state: the NAME, as Modifier.semantics { contentDescription = ... } with the
  visible Text silenced (INVARIANTS #7) - a merged node with children carries no name of its own for a reader that
  looks only at the focused node, the "button, button, button" of 2026-08-19, and it ADDS without clearing, so the
  component's role, state and click stay the component's; collectionItemInfo on a list row, because no component sets
  it on a lazy item or a menu item and a row's position in its list has no other source; and the slider's "100 of
  500", because the library's only fallback is a percentage and 100 on Speed is the engine's normal rate, not "20
  percent".
- WHAT THIS GIVES BACK, stated plainly: the role word now reaches a reader through the component's own fake role
  child, which TalkBack walks. A reader that looks only at the focused node may again not say "button" or "switch" -
  the report of 2026-09-03 that `evControl` was written for. If the owner's other screen reader goes quiet on roles
  again, this is why.
- THE DROPDOWN'S "Expanded"/"Collapsed" WENT TOO. material3's Modifier.expandable states them only for a
  SecondaryEditable anchor; for a PrimaryNotEditable one - ours - it sets the DropdownList role and the click and
  nothing else. The menu that opens is its own window, and a screen reader announces a window as it appears.

SERVICE SLICE AK (2026-12-28): EasyVoiceTtsService.kt, what handleInit does with the client it just built. 2 comment
blocks, 10 comment lines out, 4 in, no code line touched: stripped of comments the file is identical to the tip. One
behaviour - the two things this listener does to a fresh client before it is used.

- DELIBERATE DEPARTURE (owner request, 2026-09-03): audio attributes live in the client's mParams, and this is a brand new
  client, so whatever the old one carried is gone. AutoTTS never clears k0.h here, which left the force-accessibility
  switch dead on this engine after a restore made while it was OFF. The flag itself, and why it is ours to clear, is in
  "Do not copy AutoTTS's flag".
- THE AOSP FALLBACK, REFUSED: the public constructor passes useFallback = true, so an engine missing at this instant -
  exactly when a restore runs - binds the default engine, i.e. Easy Voice, and reports SUCCESS. The wrapper goes to -1 and
  the client is left for the next event. The fallback itself is read out in the constructor-defect entry and in the
  re-bind entry; this is the place that refuses it.

TWENTY-FOURTH SLICE (2026-12-26): the SilentText block in `ComposeTheme.kt`, 32 comment lines out, 13 in, no code line
touched.
- SilentText: a label that is DRAWN and adds nothing to the semantics tree. Owner, 2026-09-30: "components use karo ...
  but properly accessible karo Sabhi screen reader ke sath", after fast swiping stopped reading items in full and
  another reader said "button button".
- Why a Material Button, Tab, FilterChip, DropdownMenuItem or FAB did that, read in Compose UI 1.12.1: every `Text` -
  `clearAndSetSemantics { }` included - is a layout node WITH a semantics node. So the merging control has children,
  and then (a) SemanticsNode.emitFakeNodes hangs the role and our contentDescription on two FAKE child nodes, and (b)
  the accessibility delegate puts neither the class name nor the contentDescription on the node the reader is focused
  on (its gate is `replacedChildren.isEmpty()`). TalkBack walks the fakes, and during a fast swipe or an auto-scroll it
  sometimes read the fake instead of the whole control; a reader that walks them differently said the role twice; one
  that looks only at the focused node heard nothing.
- This draws the label with Compose's own TextMeasurer and drawText, so the control has NO semantics children: the
  component's own role, state and click land on the ONE focused node, together with the name the caller puts on it.
  Nothing is re-declared by hand - the component still owns all of it. Colour and style resolve exactly as Material's
  Text does (explicit colour, else the style's, else LocalContentColor), and the text follows the font scale because
  the style is in sp. Measured with the parent's width, so it wraps like Text; drawn by measuring again at the
  laid-out width, which is a TextMeasurer cache hit. Baselines are published so Material layouts that align on them
  still can.
- USE IT ONLY INSIDE A CONTROL THAT CARRIES THE SAME WORDS AS ITS NAME. Text that nothing else speaks must stay a Text.

SERVICE SLICE AJ (2026-12-28): EasyVoiceTtsService.kt, the restore's init listener. 4 comment blocks, 10 comment lines
out, 4 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - what
RestoreInitListener captures, where its callbacks arrive, and what it must not do twice.

- ITS OWN CLIENT AND ITS OWN WRAPPER, CAPTURED: several restores can be in flight at once, so nothing here may read a
  shared field to learn which restore it is finishing.
- ERROR ARRIVES ON A BINDER THREAD (SystemConnection's onError dispatches inline); everything below is main-thread state,
  which is why onInit hands straight to onMainThread.
- ONE SHOT. A callback that arrives after the watchdog gave this client up must touch nothing - it releases its own
  client. The belt and braces around that are in "and every step has a 30 s watchdog now": shutdown() on the abandoned
  client prevents the late callback, and this flag discards one already queued.
- HOW LONG A RESTORE'S INIT ACTUALLY TOOK (J-21): the number the bound should be derived from, logged for every restore
  so a week of the owner's use can set it instead of the 30 s guess.

TWENTY-FIFTH SLICE (2026-12-26): the "role and the non-TalkBack reader" record in `ComposeTheme.kt`, 59 comment lines
out, 10 in, no code line touched. It says of itself "KEEP THE FINDINGS, so this is not rediscovered a third time", so
all five are here in full.
- `EvRoleClass` used to live here. It is gone, and so is the last `accessibilityClassName` in the app, because the
  owner asked for the UI to rest on the library alone ("apne haath se kuchh bhi nahin") and because the one place it
  survived was describing a list row as a button. That row is a list item now and says so through
  `collectionItemInfo`, which is the library's own way of naming what it is. See ConfigurationScreen.kt.
- 1. The delegate applies a Role only under `if (semanticsNode.isFake || semanticsNode.replacedChildren.isEmpty())`,
  and it does so before `accessibilityClassName`, which is applied last and UNGATED
  (AndroidComposeViewAccessibilityDelegateCompat, the role block and the final AccessibilityClassName let). Every
  merged control with a text child fails that gate, so its role goes to a FAKE ROLE CHILD (SemanticsNode.emitFakeNodes,
  guarded by unmergedChildren.isNotEmpty()) which the service receives as its own virtual node. TalkBack walks those
  children; a reader that inspects only the focused node does not.
- 2. So putting accessibilityClassName on a node that ALSO has a Role states the role TWICE. The owner heard exactly
  that on 2026-09-03: "button button", and the dropdown twice. Never do it again.
- 3. An IconButton is the case that already works everywhere, and why is worth knowing: Icon(contentDescription =
  null) adds NO semantics modifier, so the button has no semantics children, replacedChildren is empty, the gate
  PASSES and info.className = "android.widget.Button" lands on the real node. One source, every reader.
- 4. What is still not reachable, checked rather than assumed: there is no roleDescription semantics API - in the
  version the BOM pins, SemanticsPropertiesAndroid has exactly three members (AccessibilityClassName,
  CredentialRequest @RequiresApi 34, TestTagsAsResourceId; compose ui api/1.12.0-beta01.txt), and a TAB is announced
  by Compose with roleDescription = "Tab" and no class name at all, so on a non-TalkBack reader the tab role cannot be
  reached from this app (android.app.ActionBar$Tab was tried and the owner's second reader does not recognise it); the
  fake child cannot be suppressed, because Compose has no API to unset a Role a Material component already set; and
  `clearAndSetSemantics` passed to a component as its modifier is NOT the way in - LayoutNode.calculateSemantics
  Configuration walks tailToHead and a clearing node RESETS the config, and our modifier is at the head, so it would
  wipe the component's own onClick, role and disabled state. That is the bug that once made the Configuration rows
  unopenable.
- 5. The one shape that DOES put the role on the focused node for every reader is clearing the node and declaring
  role, state and click again by hand. That was shipped as `evControl` on 2026-09-04 and removed on 2026-09-29,
  because the owner wants those three from the components, not written by us.

SERVICE SLICE AI (2026-12-28): EasyVoiceTtsService.kt, what an engine package update does. 2 comment blocks, 13 comment
lines out, 4 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - the two
package actions that reach the pool, and why only one of them does the work.

- ONE REBIND PER UPDATE (2026-09-30, "koi chijen double double nahin honi chahie"). An update sends ADDED(replacing) and
  then REPLACED; both used to unbind and bind the keep-alive and ask for the restore, the second while the first bind was
  still connecting. The ADDED half is skipped here, as EngineFinder's receiver skips it; REPLACED does the work.
- AN ENGINE'S PACKAGE WAS INSTALLED, REPLACED OR CHANGED (the install is over: the system sends these after it, AOSP
  InstallPackageHelper's post-install step). The restore it gives back goes through the system at once (rearmRestore):
  before 2026-11-11 it waited for our own binding to connect, and a binding that never did - parked while the package was
  frozen, or refused by the phone maker - left the engine silent until this process died. That binding was deleted on
  2026-12-24, so the broadcast is now the only report there is.

TWENTY-SIXTH SLICE (2026-12-26): the EvButton block in `ComposeTheme.kt`, 27 comment lines out, 12 in, no code line
touched.
- EvButton: ONE button type, used everywhere there is a button. Owner, 2026-09-04: "jo action button diye gaye hain ...
  vah sahi tarike se jo bhi screen reader agar main use kar raha hun, vah achhe se read kar rahe hain ... yah jo button
  wale system hai jahan par bhi buttons hai to us type ke buttons laga dene chahie taki har screen reader achhe se
  read kare."
- So there is exactly one of them. Every button in the app goes through this function, which means the accessible name,
  the role, the disabled state and the icon placement are decided in ONE place and cannot drift apart screen by screen
  - which is what had happened: eleven call sites each repeating `.semantics { contentDescription = ... }` and each
  silencing its own label with `clearAndSetSemantics`.
- It is a Material3 Button or OutlinedButton and nothing else. The Button itself declares the role, the click action
  and the disabled state; the only thing added here is the NAME on the focused node (INVARIANTS #7), with the label
  Text silenced so it is not read twice.
- `outlined = true` is the Material emphasis ladder, not decoration: the spec orders the styles elevated > filled >
  filled tonal > outlined > text, so a screen with two actions uses filled for the one it wants pressed and outlined
  for the other. `iconRes` is placed LEADING and through the icon slot, which is where the spec puts it ("They should
  be placed on the leading side of the button, before the label text"), and it carries no description of its own
  because the label beside it already names the action.

SERVICE SLICE AH (2026-12-28): EasyVoiceTtsService.kt, an engine's voice data was installed. 3 comment blocks, 18
comment lines out, 5 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
the event that says voice data changed inside an engine that was already installed, and what it re-arms.

- THE DOCUMENTED EVENT FOR "THIS ENGINE'S VOICES CHANGED" (owner, 2026-12-23, via main: "for detection too ... remove that
  too"). A package event says an ENGINE was installed or updated; it says nothing about VOICE DATA being downloaded inside
  an engine that was already there, which is the common case for a Google voice and the one that changes what getVoices()
  answers. TextToSpeech.Engine.ACTION_TTS_DATA_INSTALLED is the platform's own broadcast for exactly that, so we stop
  inferring it from a call that failed.
- AN ENGINE'S VOICE DATA WAS INSTALLED, SO EVERY CLIENT'S ANSWER MAY HAVE CHANGED (2026-12-23). The broadcast carries no
  package name - it is sent by the engine's own data-install screen - so this is deliberately every wrapper rather than
  one: a client that listed no voices now lists some, and a client that refused a language may accept it. The restore
  budget is handed back rather than spent, and the scan is asked to run again, because the voice list is what the voice
  rows and the language list are built from. This is the documented event; the watchdog beside the restore stays as the
  guard for the promise the platform does not always keep (onInit always arriving).
- ONE WAY IN (2026-12-23). This used to mark the return (rescanWhenBack) AND ask for a scan now, so an event that arrived
  while a scan was already owed ran one then and another when the main screen came back. The change is numbered and the
  scan that runs covers it - now, or when the startup walk ends - which is easyVoiceChosen's own shape (see its note
  above).

TWENTY-SEVENTH SLICE (2026-12-26): the pager block in `MainActivity.kt`, 45 comment lines out, 14 in, no code line
touched. It also carried the same paragraph twice, which is its own reason to trim it.
- A plain Box, NOT a HorizontalPager, and this is a hard rule. A pager is a scroll container, and the Compose delegate
  goes out of its way to make every scroll container auto-scrollable for TalkBack:
      // Talkback defines SCROLLABLE_ROLE_FILTER_FOR_DIRECTION_NAVIGATION, so we need to assign a role for auto scroll
      // to work. Node with collectionInfo resolved by Talkback to ROLE_LIST and supports autoscroll too
      if (!semanticsNode.hasCollectionInfo()) info.className = "android.widget.HorizontalScrollView"
  Either branch lands the node in TalkBack's FILTER_AUTO_SCROLL (ROLE_LIST / ROLE_GRID / ROLE_SCROLL_VIEW /
  ROLE_HORIZONTAL_SCROLL_VIEW / ROLE_DROP_DOWN_LIST), the set it scrolls by itself when linear navigation runs off the
  end - so reading past the last language row jumped to the next tab, and reading back past the first jumped to the
  previous one. userScrollEnabled = false does remove that action, but it also removes pageLeft/pageRight and the
  touch gesture with it, which cost the deliberate two-finger swipe: one switch, both jobs.
- A Box publishes no scroll semantics at all, so there is nothing for TalkBack to scroll: the page is a boundary.
  Modifier.draggable adds no semantics either - unlike Modifier.scrollable - and still sees the two-finger swipe,
  because TalkBack forwards it as ordinary touch. The drag is accumulated and acted on once when it ends, so one flick
  moves exactly one tab.
- THE SWIPE IS BACK (owner, 2026-09-17: "ye swiping wala aapne hataya hai, vah fir se laga do yaar, tab jo hai vah
  swipe nahi ho rahi hai"). It was removed earlier the same day on their instruction that moving between tabs is
  navigation and navigation is TalkBack's job; they have tried it without and want the gesture back. The TabRow's tabs
  remain real role-Tab controls, so this is an ADDITIONAL way to move, not the only one.

VOICE SETUP SLICE (2026-12-28): VoiceSetupActivity.kt, 30 comment blocks, 124 comment lines out, 83 in, no code line
touched. Stripped of comments the file is identical to the tip. The VOICE SETUP SLICE of 2026-12-26 already recorded
the saved position, the Test's own audio, the wait on its own screen, the reader's attributes, the swipe, the sample
resolver, setTitle and the client release; those keep one to three sentences and the pointer. What lived only in the
code is below.

- THE SCREEN WRITES ONLY ROWS IT LOADED ITSELF (owner, 2026-11-20). Rows an earlier visit left in memory are dropped
  before the first frame, so a pause before VoiceRows.load has run - a process restored straight onto this screen -
  writes none of them over a configuration changed since.
- PERSIST BEFORE SWITCHING LANGUAGE, and this is the trap in the file. persistVoiceSetup writes this screen's rows -
  the language's own key with row 0 - and reads LangStore.currentVoiceRows, which holds ONE language at a time:
  VoiceRows.load replaces it for the language we are about to move to. Skip the write and everything configured before
  the last Next is silently thrown away.
- key() THROWS THE SUBTREE AWAY when the language changes, and that is load-bearing: VoiceScreen holds the voice rows,
  the variant and the three slider values in plain remember blocks, which would otherwise survive the switch and show
  the previous language's settings.
- THE SAVED POSITION IS RESTORED ONLY WHEN THERE IS A SAVED STATE, and it is clamped to the list, because the list is
  rebuilt here and could have shrunk; on entry the intent's own index is the answer and the restore must not fight it.
  applyTitle() is deliberately not called there: on entry the window already announces the manifest title, and a second
  one during startup made the screen introduce itself twice.
- THE SAMPLE'S TWO GUARDS: getStringExtra unparcels the whole Bundle and it comes from ANOTHER app, so a class this
  process cannot load is a BadParcelableException that would land on the Test button; and only a LANG_AVAILABLE answer
  counts, as in Android's own Settings (TextToSpeechSettings.onSampleTextReceived), with only a sentence in the
  language's own script accepted (EngineSample.fitsLanguage), because an engine that did not recognise the language
  answered with its English one. "" is written on EVERY answered launch, including a null one, so a declining engine is
  asked once; only a launch that never happened leaves the key absent.
- A LAUNCH ALREADY IN FLIGHT (2026-11-21): a press while the engine's sentence is on its way waits for it, because the
  answer so far is "" - "the engine has none" - and a second press said "This voice engine has no sample sentence".
  Its replay takes the first one's place, so the latest press is the one spoken, and for another language the replay
  asks again once the first answer is in.
- AN IN-APP VOICE (Piper's) HAS NO ENGINE APP TO ASK: it uses Piper's own test sentence for the language, shipped with
  the app (InAppVoices.sample), and for a language Piper has none for (Marathi, Urdu ...) the phone's built-in engine's
  sentence, asked the usual way.
- THE AUDIO IS ASKED FOR BEFORE THE CLIENT IS ASKED TO SPEAK, so the sentence is the newest request and whatever is
  playing ducks for it instead of being talked over; and it is given back on every ending - done, error, or this screen
  leaving - because a request that outlives its sound keeps the next app's music ducked. A Test stopped from here has
  its audio given back by whoever stopped it, and a Test still waiting for its engine belongs to the language being
  left: it is dropped, never said later.
- registerForActivityResult HAS TO RUN BEFORE THE ACTIVITY IS STARTED, which is why the launcher is assigned in
  onCreate above setContent - the documented place - and why the one thing only an Activity can do lives in this file
  while the rest of the sample reasoning is on EngineSample.
- whenReady ANSWERS FALSE TO SPEAK NOW and true when the Test is kept, to be said once the test client is up and the
  voice's engine is no longer starting; it is asked again at every engine event, so an engine that goes from its start
  into a restore is waited for again. Rebuilding LangStore.languages is what lang_index indexes, and its size is the
  list Configuration shows - the same list this screen walks.

TWENTY-EIGHTH SLICE (2026-12-26): the slider block in `VoiceScreen.kt`, 40 comment lines out, 12 in, no code line
touched.
- THE SLIDER IS AUTOTTS'S OWN MECHANISM, AND AOSP'S (owner, 2026-09-10: "han bilkul kar dijiye AutoTTS slider"). Read
  out of c3/k.java and confirmed against AbsSeekBar; every line traces to one of them.
  the range: AutoTTS calls setMax(500)/setMax(100)/setMax(200) and NEVER calls setMin, so each bar runs 0..max. Ours
  does too, and that zero is load-bearing (see below). the floor: 10 is NOT part of the range - P1() enforces it inside
  onProgressChanged by calling setProgress(10), so a drag to 3 snaps back to 10, and our clamp in onValueChange is that
  same snap-back. - and +: I1/J1 pitch, K1/L1 speed, M1/N1 volume all move by FIVE, floor 10, cap getMax(), then Toast
  "<n> of <max>". one swipe: AOSP decides this, not us - AbsSeekBar's performAccessibilityActionInternal answers
  SCROLL_FORWARD and SCROLL_BACKWARD with `int range = getMax() - getMin(); int increment = Math.max(1,
  Math.round((float) range / 20));` (AOSP's `AbsSeekBar`), and setMax() seeds mKeyProgressIncrement the same way
  so a D-pad matches; with a range of 0..500 that is a whole 25, 5 on Volume, 10 on Pitch. the write: straight into the
  live LangStore entry, no persist here - AutoTTS's onStartTrackingTouch and onStopTrackingTouch are both empty and the
  value reaches disk with n.y() later.
- THIS REPLACED TWO NUMBERS OF OUR OWN, AND THE REASON THEY EXISTED IS WORTH KEEPING. The buttons used to move 1 and a
  swipe used to move 5, both asked for on 2026-09-02 after the owner heard a swipe "aage piche ho jata hai" - up then
  down did not return. That was real, and its CAUSE was the range: ours started at the floor, 10..500, so Compose's own
  increment was (max-min)/20 = 24.5, and an Int cannot keep the half. Starting at 0 makes every increment a whole
  number, so the defect cannot arise, and the hand-written setProgress override that used to work around it is GONE -
  Material3's own sliderSemantics answers the action now, and its code carries the comment "This is to keep it
  consistent with AbsSeekbar.java: return false if no change from current." That is the library doing what the owner
  asked for.
- Do not reintroduce a step size of ours here without the owner saying so.

SERVICE SLICE AG (2026-12-28): EasyVoiceTtsService.kt, the package broadcast as the report. 2 comment blocks, 13 comment
lines out, 4 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - what tells
this service that an engine's package changed, and who listens for it.

- THE ENGINE'S PACKAGE WAS INSTALLED, UPDATED OR CHANGED. An update kills the engine's process and the keep-alive's
  re-bind in onBindingDied can fail while the package is being replaced - after which no binding exists to report the
  return, and the engine used to stay dead until something restored it on speculation. The system's own package
  broadcast IS that report. Registered at runtime (a manifest receiver cannot get these since API 26), not exported:
  AOSP delivers a system broadcast to a non-exported receiver anyway - ActivityManager.checkComponentPermission, "Root,
  system server get to do everything".
- AN ENGINE'S PACKAGE CHANGED, OR ITS VOICES WERE INSTALLED: EngineFinder's own receiver - one for the process - hands
  both here (see the statics below), on the main thread. This class registered a second receiver for the same broadcasts
  until 2026-12-24: one broadcast delivered twice, to do one rearm and one change number.

TWENTY-NINTH SLICE (2026-12-26): the dropdown block in `VoiceScreen.kt`, 42 comment lines out, 14 in, no code line
touched.
- THE MENU IS MATERIAL'S OWN NOW, not a Button plus a DropdownMenu wired together here. ExposedDropdownMenuBox owns
  everything that used to be hand-written on this control: role = Role.DropdownList and the accessibility click action,
  from Modifier.expandable inside menuAnchor; opening on touch, in the Initial pointer pass; Enter / space / arrow key
  handling; BackHandler(enabled = expanded), so back closes the menu; focus, and exposedDropdownSize, which measures
  the menu against the anchor instead of leaving it to size itself; and a scrollState on the menu, which a
  137-language list needs. The two expand/collapse ACTIONS added on 2026-09-03 are GONE with it: TalkBack announced
  the state twice, once from stateDescription and once from the action it was offering, which is what the owner heard.
- onClick is deliberately EMPTY. menuAnchor consumes the gesture in the Initial pass and toggles the menu itself, so a
  real onClick here would toggle a second time and the menu would open and shut in one tap.
- Two things are added, and both are what the accessibility guideline REQUIRES of a dropdown (owner, 2026-09-30:
  "accessibility ki guideline padhakar hi karna chahie tha"): the NAME (INVARIANTS #7), because this node merges its
  children and carries no name of its own; and the EXPANDED / COLLAPSED state. W3C's combobox pattern: "When the
  combobox popup is not visible, the element with role combobox has aria-expanded set to false. When the popup element
  is visible, aria-expanded is set to true." Compose has no expanded property, and material3 1.4.0's own
  Modifier.expandable answers this with `stateDescription = if (expanded) expandedDescription else
  collapsedDescription` - the words "Expanded" / "Collapsed" - but only on its SecondaryEditable branch; for this
  PrimaryNotEditable anchor it sets the DropdownList role and the click and states nothing. So the library's own line
  is written here, with the library's own words. (Its string resources are private to the aar - public.txt is empty -
  so the words are spelled out.)
- The 2026-09-29 removal of this state was wrong: a component that does not supply a state the guideline requires is
  not a reason to leave the state out. What made TalkBack say it twice on 2026-09-03 was the expand/collapse ACTIONS
  beside it, and those stay gone.
- Held here rather than inside the menu so the measured position survives the menu closing and reopening.

THEME SLICE (2026-12-27): ComposeTheme.kt, 20 comment blocks, 194 comment lines out, 48 in, no code line touched.
Stripped of comments the file is identical to the tip. This file's arguments were already recorded - the palette
(EIGHTEENTH and NINETEENTH SLICES), the window insets (TWENTIETH), and the named entries "the palette", "the app
follows the phone again", "window insets", "remove animations", "role, state and click", "the system's own haptic
tick", "the role and the non-TalkBack reader", "SilentText" and "EvButton". The banner blocks here were the largest
single source of narration in the file: eleven of them restated an argument this document already holds, so they
are now one to three lines each, carrying the rule and the pointer.

WHAT THE SHORT LINES KEEP, because each is a warning rather than a description:
- One scheme, not the phone's, with every colour a Material TONE read out of the pinned jar's bytecode with javap
  rather than a recalled hex; and the later decision that the pitch-black palette is the DARK half of two schemes
  that share the same six overrides.
- Both roles for the page colour: `background` is what Surface paints, `surface` is what Scaffold, ListItem and every
  Material container default to, and leaving one at Neutral6 puts a #141218 rectangle on a #000000 page.
- The button pair is `primaryContainer`, which is also what the top app bar draws, so the bar follows that one line.
- The filter chip's fill is its only boundary, because FilterChip sets selectedBorderColor to Transparent: the pair
  gives 3.26:1 with a 6.44:1 label where the baseline's #4A4458 measured 2.26:1.
- isSystemInDarkTheme is the same predicate SystemBarStyle.auto uses for the bar icons, so the window and the colours
  cannot disagree, and the parameter stays explicit so AccessibilityChecksTest renders both schemes.
- The Surface fills the whole window so the colour paints behind both bars, and only the content is inset.
- Window insets: targetSdk 37 and Android 15+ draw every app edge to edge, so content starts under the status bar;
  this is the only place the app pads, because windowInsetsPadding CONSUMES what it pads and Material3's Scaffold
  SUBTRACTS what an ancestor consumed. safeDrawing rather than systemBars: it also clears the notch and moves content
  off the keyboard.
- Window size classes: read currentWindowAdaptiveInfoV2(), not the deprecated currentWindowAdaptiveInfo - androidx's
  own api/current.txt lists V2 as the replacement - and it is the WINDOW, never the device, so it is read per
  composition rather than cached. A short window is Google's own worked example: medium width, compact height.
- The content measure is capped at the expanded breakpoint and centred, because Material's answer to a wider window is
  a second PANE, not a wider line; and it is nullable rather than Dp.Unspecified on purpose, because Dp.Unspecified is
  Dp(NaN), NaN never equals NaN, so `x == Dp.Unspecified` is ALWAYS false.
- Remove animations: the startup spinner is the only animation the app owns; the value comes from Compose, so reading
  it SUBSCRIBES and the spinner goes the moment the setting is switched, which a one-shot read of Settings.Global
  could not do; hiding it is more than the library does, because at a scale of 0 Compose FREEZES the ring.
- Role, state and click come from the components, never from us; what is still ours is the NAME (INVARIANTS #7),
  collectionItemInfo and the slider's "100 of 500".
- The haptic: LocalHapticFeedback, not a vibrator, so the feel is the phone's, the user's touch-feedback setting is
  obeyed and no VIBRATE permission is needed; only a toggle and a dropdown item tick.
- Never put accessibilityClassName on a node that also has a role: it states the role twice, which is the "button
  button" the owner heard on 2026-09-03.
- SilentText, and the rule that keeps it honest: use it only inside a control that carries the same words as its name,
  because text nothing else speaks must stay a Text.
- EvButton: one button type, `outlined = true` as the Material emphasis ladder rather than decoration, the icon leading
  through the icon slot with no description of its own, and a longer name where several buttons share one label - it
  must still contain the label (WCAG 2.5.3, Label in Name).
- The filled button reads the CONTAINER pair rather than primary/onPrimary, and that is why the theme overrides
  `primaryContainer`: making primary the dark purple would repaint the OutlinedButton's label, which is `primary`
  too, and #6750A4 on a black page is 3.26:1 - fine for a fill, a failure for text, and ATF's TextContrastCheck
  fails the build on it. Only the two enabled colours are named, so a greyed-out button keeps ButtonDefaults' own
  onSurface-at-12%/38% treatment instead of a dark purple that still looks pressable.
- The colour tokens on the three palette constants are inline comments on the constants themselves and stay: they name
  the Material tone each hex came from, which is the only thing that makes a hex auditable.

THIRTIETH SLICE (2026-12-26): the dropdown's file-header block in `VoiceScreen.kt`, 31 comment lines out, 11 in, no
code line touched.
- Material's own exposed dropdown menu, with an OutlinedButton as the anchor. This WAS a hand-wired OutlinedButton plus
  a DropdownMenu, with the role, the expanded state and the click all written here; the owner asked for the library
  component instead (2026-09-03: "properly library ke through hi karvaiye ... apne haath se kuchh bhi nahin").
- NO LazyColumn in here, and it must not come back. A DropdownMenu sizes itself to its widest item, which means it
  asks its content for an INTRINSIC width, and a lazy list is a SubcomposeLayout that cannot answer that:
  IllegalStateException: Asking for intrinsic measurements of SubcomposeLayout layouts is not supported... such as
  lazy lists, BoxWithConstraints, TabRow. The exception suggests "adding a size modifier ... to fast return the
  queried intrinsic measurement", and that was tried - width(280.dp) on the list - and the app still crashed in the
  same place. The menu's measurement is not something a size modifier on the child can satisfy here, so the lazy list
  is out: a crash is worse than a verbose announcement, and this arrangement is the one that ran for many builds. The
  long-list announcement problem is therefore still open and is being solved elsewhere, not by nesting a lazy list in
  a menu.
- OptIn is REQUIRED and its absence is what broke build 827. androidx-main has dropped @ExperimentalMaterial3Api from
  ExposedDropdownMenuBox, menuAnchor and ExposedDropdownMenu, and reading it there is how this was missed - but the
  version the BOM actually pins is material3 1.4.0, where all three still carry it, and the annotation is Level.ERROR
  so the compile fails outright. This is the trap CLAUDE.md already records for TabRow: check the api/*.txt of the
  version the BOM pins, NEVER androidx-main.

VOICE SCREEN SLICE (2026-12-27): VoiceScreen.kt, 40 comment blocks, 196 comment lines out, 46 in, no code line
touched. Stripped of comments the file is identical to the tip: every removed line was a comment. Like the main
screen, this file was already trimmed on 2026-12-26 and the long versions are back at the tip, so the biggest blocks
were reasoning that is recorded below - the slider (TWENTY-EIGHTH SLICE), the dropdown (TWENTY-NINTH), the file
header (THIRTIETH), the menu item's name (THIRTY-FOURTH) and the slider with its buttons and the app's own screen
(SIXTY-FOURTH). Those keep one or two short lines naming the trap and the pointer.

WHAT ONLY LIVED IN THE CODE UNTIL NOW, AND LIVES HERE NOW:
- THE LABEL IS ANNOUNCED AS PART OF THE BUTTON, not on its own: it used to be a separate leaf node with the button
  named by its VALUE alone, which is what a user heard three times on the mode settings screen - "Select language for
  reading numbers / punctuations / emojis" all default to "Auto language" - and Google's DuplicateSpeakableTextCheck
  reports exactly that as a warning. clearAndSetSemantics rather than hideFromAccessibility, whose own KDoc says to
  use the former for content redundant with its parent.
- THE MENU IS MATERIAL'S OWN NOW, with onClick deliberately EMPTY: menuAnchor consumes the gesture in the Initial
  pass, so a real onClick would toggle again and the menu would open and shut in one tap. What is added by hand is
  the name (INVARIANTS #7) and the expanded/collapsed state, because material3 states it only on its
  SecondaryEditable anchor. Removing that state on 2026-09-29 was wrong: a component that does not supply a required
  state is not a reason to leave it out.
- THE LIST OPENS AT THE LANGUAGE ALREADY CHOSEN, at an offset that is MEASURED rather than computed: a label can wrap
  to two lines, so 48dp per item drifts further wrong the further down the answer is. onGloballyPositioned on the
  selected row reports where it really is, positionInParent() is taken inside the content Column so it does not move
  when the menu scrolls, and the effect is keyed on the measurement as well as on `expanded`, because layout has not
  happened when the menu first composes.
- BOTH collectionInfo AND collectionItemInfo ARE DECLARED BY HAND, on a plain Column: without them a reader has no
  structure for the list and cannot say where you are in it, which is what made a fast swipe through 130 languages
  unintelligible. Neither comes free from a lazy list either - LazyLayoutSemantics sets collectionInfo and nothing
  else. collectionInfo is also what makes the menu a TalkBack CONTAINER (Role.java resolves a node carrying it to
  ROLE_LIST, which is in FILTER_CONTAINER and the auto-scroll set), so without it a 137-language menu is a list you
  can only leave by swiping to the end.
- THE CHOSEN ITEM CARRIES SELECTED, AND THE OTHERS CARRY NOTHING: the check icon means W3C's listbox pattern requires
  aria-selected on the item "visually indicated as the currently selected value", and material3 1.4.0's
  DropdownMenuItem has no selected parameter. Only on the chosen item, never `false` on the others.
- THE SLIDER'S ZERO IS LOAD-BEARING: the range runs 0..max because AutoTTS never calls setMin, the floor of 10 is a
  snap-back inside the change callback, +/- move by five, and one swipe is AOSP's (getMax() - getMin()) / 20. With the
  range starting at the floor the increment was 24.5 and an Int cannot keep the half - the "aage piche ho jata hai"
  the owner heard on 2026-09-02 - so starting at 0 is what makes every increment whole and what removed the
  hand-written setProgress override. Do not reintroduce a step size of ours here without the owner saying so.
- MATERIAL3 1.5.0's SLIDER TAKES A SliderState (BOM 2026.11.01, 2026-11-20): the value-and-callback overload is
  deprecated and allWarningsAsErrors stops the build on it. Read in 1.5.0's Slider.kt: with an onValueChange the
  state is NOT written by a drag or by a reader's setProgress, so the value stays the caller's - the -/+ buttons,
  Default and the next language move it - and the state is told on every composition. That is the deprecated
  overload's own body. sliderSemantics, the swipe increment and our state description are unchanged.
- THE SLIDER'S VALUE IS ROUNDED, THEN CLAMPED: roundToInt, not toInt, and then the same clamp the AutoTTS floor
  applies. Ours replaces the library's percentage in the state description, which would be wrong here: 100 on Speed
  is the engine's own rate, not 20 per cent.
- THE MINUS AND PLUS BUTTONS HAVE WHOLE NAMES (owner, 2026-11-20): they were "Decrease " + the slider's name lowered
  in the phone's language, so a translation had to take a lowered word into its sentence - German writes its nouns
  with a capital, and other languages change the word's form or order. Each button has its own string.
- THE SCREEN'S HEADING NAMES THE LANGUAGE YOU OPENED, not the generic "Voices": the window title was the only thing
  saying which language these voices belonged to, announced once on entry and easy to miss while setting up several
  languages in a row. In an app it names the app too.
- THE TEST BUTTON IS STANDARD SIZE AND CENTRED (owner, 2026-09-17: "test button jo hai vah bilkul beecho-beech rahana
  chahie"). Modifier.align is a ColumnScope member, so it is called on the scope and never imported - importing it is
  an unresolved reference, the scope-only trap ktimports was taught to catch - and that is also why this is not a Row
  with Arrangement.Center: the scope answers it with no extra layout node.
- THE TEST CLICK IS WRAPPED because speakTest reaches into a TextToSpeech client that may already be dead; 5.7.7.26
  wraps its own Test click in a try/catch that toasts "Test unknown error", and before this the whole settings screen
  went down with it.
- THE SLIDERS ARE WRITTEN TO THE OBJECT THE SERVICE READS, so Test hears them at once, and saved to the file when the
  screen is left or the language changes (VoiceSetupActivity.persistCurrent).
- BACKUP TTS LIVES HERE, ONE PER LANGUAGE (owner, 2026-10-06: "voice wali activity ... us language ke liye ... switch
  hai uske upar rakhna"). It was one switch for every language on the Advanced tab. Named "Invert TTS" since
  2026-11-12, and shown only with a voice chosen, like Test and the sliders: with "*Disabled" there is no chosen TTS
  for it to stand in for.
- THE "Experimental" HEADING IS GONE (owner, 2026-09-17: "experimental ki heading lagi hui hai ... vah heading hata
  deni chahie"): it named a section of exactly one switch, so heading navigation stopped on it to announce a group
  with a single member - the same reason "Preferred languages" and "Numbers, punctuation and emojis" were dropped on
  2026-09-03. Its description is its own focus stop and goes through SettingDescription, which is also what fixes its
  colour: it was a bare Text and drew in `onSurface` while every other description draws in `onSurfaceVariant`.
- PREVIOUS AND NEXT ARE HIDDEN WITH ONE LANGUAGE, where both could never do anything, and DISABLED rather than
  removed at the ends, so the layout does not shift and a reader hears "disabled", which is how you know you are at
  the first or last language.
- THE MODE-SETTINGS DROPDOWN IS DISABLED WITH SMART NUMBERS (AutoTTS does the same, c3.k.D0.setEnabled): passing it
  to the button is what marks the node disabled for a reader, and the menu has no other way in, so the whole control
  goes with it.

THIRTY-FIRST SLICE (2026-12-26): the mode-settings-button block in `MainActivity.kt`, 36 comment lines out, 13 in, no
code line touched.
- The selected mode's settings sit in the corner rather than on the selected radio's own row, where the control moved
  down the list every time the mode changed (owner, 2026-09-09). See ModesScreen.
- The VISIBLE label is the short "Settings" while the ACCESSIBLE name is the whole "<Mode> settings" - the same string
  the screen it opens uses as its first heading, so what you hear here is what you land on there. WCAG 2.5.3 Label in
  Name asks the accessible name to CONTAIN the visible label, which it does; the reverse mismatch is the one that had
  to be fixed on the Add language FAB, where the visible word was absent from the name entirely. The label is kept
  short on purpose: "Auto language detect settings" is 29 characters and an extended FAB is a single line, so
  spelling the mode out visibly would stretch the button across a compact screen.
- A MODE THAT IS NOT A ROW GETS NO BUTTON EITHER (owner, 2026-09-09: "Agar Google hidan hai Google mod to uska button
  bhi hidan Hona chahie"). ModesScreen draws exactly four rows - it skips "none" and "google" - so those two are the
  modes the list will not show, and offering a corner button that names one of them and opens its settings contradicts
  the point of hiding it. "Google TTS settings" was reachable from here on a fresh install, because LangStore.loadMode
  defaults auto_mode to 3 when Google TTS is present.
- The test is derived from the same list ModesScreen walks rather than repeated by hand, so a mode added or unhidden
  there cannot leave this button behind.
- What it costs, stated rather than hidden: Google mode's own "Select preferred language" is then unreachable while
  google is in force. That is the owner's standing decision for this mode - it stays selected and stays invisible - and
  it is the same trade they already made when they rejected drawing the google radio to keep that setting reachable.

================================================================================
THE DAY'S TALLY, 2026-12-26 (for tomorrow's first reader, so nothing here needs a transcript)
================================================================================

THIRTY-ONE SLICES, and every one of them is its own commit: the first two (0eedef3c, 2125999a) before the matrix
came back, then twenty-nine more in the evening. Each was gated before it was committed - `tools/check/invariants.sh`
every time, plus the harness that lifts the file it touched (langstore, prefetch, speakpipe, piperfiles, enginefinder),
and each diff checked in BOTH directions to prove that every removed and every added line is a comment. Nothing was
pushed that had not passed. Pushes were batched three at a time, as the day's process change asked.

WHAT MOVED, measured from 613033f6 (the commit before the first slice) to the tip. Comment lines before -> after, and
file lines before -> after:

  file                    lines           comment lines
  LangStore.kt            1771 -> 1613    750 -> 592
  EasyVoiceTtsService.kt  7585 -> 7141   3917 -> 3473
  EngineFinder.kt         1888 -> 1791    912 -> 815
  PiperEngine.kt          2008 -> 1852    742 -> 586
  piper_bridge.c           406 -> 390     148 -> 132
  ComposeTheme.kt          708 -> 410     492 -> 194
  MainActivity.kt          927 -> 873     432 -> 378
  VoiceScreen.kt           744 -> 668     373 -> 297
  ------------------------------------------------------------------
  total                  16037 -> 14738  7766 -> 6467

1,299 lines out of the code and 1,299 comment lines out of it: the two figures agree exactly, which is the arithmetic
proof that no code line was touched anywhere in the pass. This file grew by about the same amount, because that is
where the reasoning went.

TWO BLOCKS WERE WRONG, NOT MERELY LONG, and they are the argument for doing this at all:
- `EngineFinder.kt`, above `boundEngineOrNull`: forty lines explaining the reflective read of
  TextToSpeech.mCurrentEngine - the once-per-process Field lookup, the DiscouragedPrivateApi suppression, "there is no
  public getter so it is read reflectively" - under a final paragraph saying the reflection was REMOVED on 2026-12-24.
  A reader would have gone looking for it, and the next person to notice would have "restored" it.
- The same file's engine-list header carried the belief that TextToSpeech.getEngines() was @hide until 2026-12-23 -
  and the comment itself says that wrong belief is why the empty-list floor read Settings.Secure instead of asking the
  framework.
A third, smaller: `MainActivity.kt`'s pager block carried the same paragraph twice.

JUDGED RATHER THAN DECIDED (the trim rule's exception, used rather than avoided), each named where it lives:
- the error-before-done trap and the finished-without-started guard keep a short warning ON their lines;
- the late-stop probe's own comment block and the direct-sink condition in `speakChunk` were LEFT WHOLE - they are the
  evidence the shape (b) / #30 decision rests on;
- every restore, keep-alive and package-update-recall block in the service was left whole: that is the liveness
  agent's work, not mine;
- `piper_bridge.c`'s error-code table (-1/-3/-4/-5 and the four things -5 can be) was left whole, because it sits over
  the #defines it explains;
- `probeTrackRate` and its reasoning were left whole for the same reason as the probe block;
- the "do not reintroduce a step size" line, the "no LazyColumn in a menu" ban, the "do not re-add the reflection" and
  the "never put accessibilityClassName on a node that also has a role" all stay on their lines as short warnings.

COUNTS CORRECTED BEFORE THEY WERE PUSHED, which is the behaviour that makes the numbers above trustworthy: slices 11,
12, 14, 15, 18, 19, 20, 22, 24, 26, 27, 28, 30 had a drafted count that disagreed with the diff, and every one was
corrected to what the diff says before the commit left the machine. Thirteen corrections out of thirty-one, which is
why the numbers are taken from the diff and never from the draft.

LANDED FROM CI HEALTH, AS DELIVERED AND UNMODIFIED: 277 (the cache comment carries the measured verdict), 278 (the
comment stops standing behind a count it cannot prove), 279 (the speakpipe lift says what its named set does when a
field it does not know appears), 280 (a harness whose own build failed is red, not skipped).

STILL OPEN, PARKED BY THE OWNER FOR TOMORROW'S FIRST ITEM: shape (b) for the four-level 44-byte lie (the late-stop
probe starting the client's callback and the sound then having nowhere to go), then ONE piper dispatch covering both
halves on 25, 26, 33, 36, then #30 rewritten with CI health's four replacement assertions - and if the second half of
that gate fails, the lie stays and we think again. The probe path was not touched all evening.

THIRTY-SECOND SLICE (2026-12-26, second sitting): the tab block in `MainActivity.kt`, 38 comment lines out, 14 in, no
code line touched.
- ONE TAB OF THE MAIN SCREEN (owner, 2026-12-03, when there were five: all on screen, "Jaise four tab dekh rahi thi
  vaise 5 tab bhi ... compose ka ... Jo automatically size Tay ho sakti hai screen ke hisab se"; four again since
  2026-12-08, About and help being back in the three-dot menu).
- It is material3's Tab as material3 builds it - a Column that is `selectable(role = Role.Tab)` with a bounded ripple,
  the icon above the label (material3 1.5.0, Tab.kt) - with two things from the library changed, both read at the
  source: (1) the label is a Text with Compose's own auto-size, so it takes the size that fits this tab's share of the
  screen - Material's tab label size (titleSmall) wherever it fits (a tablet, a TV, most labels on a phone), smaller
  only where a phone's share is too narrow. material3's own Tab could not carry it: its text slot pads the label 16dp
  on each side (Tab.kt HorizontalTextPadding), which left 40-50dp of a phone's fifth, and TextAutoSize runs only
  inside a Text (its TextAutoSizeLayoutScope is sealed), while a Text in material3's Tab is a semantics CHILD: the
  delegate (ui 1.13.1, AndroidComposeViewAccessibilityDelegateCompat:657) then gives the Tab role to a fake child
  node, which TalkBack walks and other screen readers do not (INVARIANTS #7). (2) the NAME goes LAST, as a clearing
  node - the pattern every list row here uses (LanguageCheckRow): semantics are merged tail to head
  (LayoutNode.calculateSemanticsConfiguration), so the clear drops the icon and the label from the tree and the
  selectable, head-ward, still writes the Tab role, the selected state and the click on top. One node, named by the
  title alone, no ", N of M": PrimaryTabRow applies `selectableGroup()` (TabRow.kt TabRowImpl) and every tab is
  Selected or not, so the delegate derives "1 of 4" itself (owner, 2026-09-09: "jo already TalkBack announce karti
  chijen hain vah rakhni hi nahin hai").
- Colours are the row's: icon, label and ripple take LocalContentColor, which PrimaryTabRow provides - what
  material3's Tab showed, selected or not.
- THE CONFIGURATION TAB'S OWN TWO TABS ARE THIS TAB TOO (owner, 2026-12-09), in a SecondaryTabRow and with no icon
  (iconRes null): a text tab, as material3 draws a secondary row's, at least SmallTabHeight (48dp, Tab.kt) tall so a
  finger finds it, its label centred in it.

SERVICE SLICE AF (2026-12-28): EasyVoiceTtsService.kt, how an event gives the restore back. 2 comment blocks, 12 comment
lines out, 4 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - the event
that arrives while a restore is in flight, and what is left of the flag that used to answer it.

- THE ONE WAY AN EVENT GIVES THE RESTORE BACK. While a restore is in flight the event is remembered (restoreFailed
  answers it) instead of dropped. `viaSystem`: the event says the engine should be started now rather than after our own
  binding sees its process - its package was installed, replaced or changed, or Easy Voice was just chosen in the
  system's TTS settings (see restoreEngine). The keep-alive binding that sentence was written about went on 2026-12-24;
  what the flag still does is make the restore's own log line say so, and its other half, the released instance, is gone
  (2026-12-27).
- THE RELEASE'S ANSWER USED TO BE SPENT HERE (see releasedEngineRefusesRebuild): a client built after a release set
  newClientAfterRelease, and the guard read it. Nothing writes that flag any more (2026-12-24: it was gated on the
  released instance, which is no longer remembered), so the guard cannot answer yes. What that leaves is stated at the
  guard itself; the flag is kept for now because the harnesses read it, and removing it is a separate,
  behaviour-relevant change. The guard's own history, and why it was deleted rather than re-armed, is in SERVICE SLICE M.

THIRTY-THIRD SLICE (2026-12-26): the app-bar block in `MainActivity.kt`, 26 comment lines out, 9 in, no code line
touched.
- THE BAR IS ALWAYS COMPOSED NOW, AND DROPPING IT ON A SHORT WINDOW BECAME A REAL REGRESSION THE MOMENT IT GAINED
  ACTIONS (found in review, 2026-09-17, before it shipped). It used to read `if (!compactHeight) TopAppBar(...)`, on
  Google's own worked example for compact height - "decide whether to show the top app bar based on window size
  class" - and that was right while the bar held nothing but the app's name and a decorative icon.
  `evIsCompactHeight()` is a window shorter than 480dp, which is an ordinary phone IN LANDSCAPE and either half of a
  portrait split-screen.
- The overflow menu is the app's ONLY route to About and to the system TTS settings (it holds the TTS settings and
  About and help; the donation is on the About page). So on a rotated phone the bar vanished and took both
  destinations with it: no gesture, no swipe and no focus traversal could reach the build number and the version,
  which are the two facts the owner is asked for when they report a bug, and nothing on screen would have said they
  existed. AccessibilityChecksTest could not catch it either - the emulator runs portrait, so `compactHeight` is false
  under every test.
- The guidance still holds for a bar that is only a title. It does not hold for one that is a destination. 64dp is
  what a short window now pays to keep two screens reachable.

CONFIGURATION SCREEN SLICE (2026-12-28): ConfigurationScreen.kt, 16 comment blocks, 107 comment lines out, 59 in, no
code line touched. Stripped of comments the file is identical to the tip.

- IT IS A TAB IN MainActivity's PAGER, not its own screen any more: the Scaffold and the Add language button live in
  MainScreen, which owns the only Scaffold - Material puts a floating action button in the Scaffold, and nesting a
  second one inside a pager page would fight the first for placement. THE PER-APP SCREENS USE THIS SAME LIST (owner,
  2026-11-10: "jaise abhi karte hain vaise hi"): the Per-app voice tab lists the chosen apps with it and an app's own
  screen its languages; `statuses`, `topContent` and `listHeader` are theirs, and each default is what this tab has
  always shown.
- THE HEADING AND THE INSTRUCTION SIT ABOVE THE LIST, not inside it: a LazyColumn publishes collectionInfo covering
  everything it holds, so as item {} entries they counted as members of the language collection and shifted every row's
  position. The heading is NOT "Languages", which is the heading of the screen the Add language button opens - a reader
  heard the same word on both and could not tell them apart by heading alone. An empty intro is left out, because the
  per-app tab says its piece under its switch instead.
- THE ROWS ARE KEYED BY WHAT THEY ARE, NOT BY WHERE THEY SIT (2026-12-26). items(count) alone makes position the
  identity, so everything remembered inside a row - the open three-dot menu, a reader's focus, the scroll anchor -
  belongs to the position, and an insertion above it moves that state onto a different language. The menu is the one
  that bites: its clicks close over the row's index, so a menu left open across an insertion deletes or disables the
  language that moved into its place. THE KEY IS THE ROW'S OWN LABEL WITH A SUFFIX FOR A REPEAT: a language is listed
  once, but an APP's name can repeat (two packages can carry one label) and a duplicate key is a LazyColumn crash
  rather than a wrong row, so the second and later copies get #2, #3.
- TWO SIBLINGS, NOT A ROW WITH A BUTTON INSIDE IT (owner, 2026-09-30: every reader, fast swipes read in full). The
  language row and its three-dot button used to be parent and child, so the row had a semantics child and its name
  reached a reader only through a fake child node. Side by side, the row drops its own children (the two Texts) with a
  clearing node at the TAIL of its chain - `clickable`, head-ward of it, still writes its own click on top - and the
  IconButton stays its own focus stop beside it. NEVER put the clearing node on anything that CONTAINS an interactive
  child: clearing drops the whole subtree, which is how builds 832 and 833 lost the three-dot menu. That is why the
  button is a sibling.
- THE ROW IS A LIST ITEM, not a button: `clickable(onClickLabel)` leaves `role` null on purpose, the LazyColumn
  publishes its own CollectionInfo, and Compose sets `collectionItemInfo` on no lazy item by itself, so the row's
  position is declared here. And the same material3 1.5.0 merge-order trap as the other lists: the new ListItem puts
  its mergeDescendants AFTER the caller's modifier, where the clearing node resets it, so the old ListItem shape -
  whose Surface carried the merge node ahead of the modifier - is the one kept.
- NO `listItem` ON THE MENU'S TWO ITEMS (owner, 2026-09-09). They used to carry CollectionItemInfo(0/1) with NOTHING
  publishing the matching CollectionInfo - this menu's content is a bare Column, unlike the language dropdown in
  VoiceScreen, which declares both - and the delegate writes an item index for a collection whose size it was never
  told, so a reader was given a position out of nowhere on a two-line action menu. Removing the half-declaration is the
  fix; do not "complete" it by adding a collectionInfo Column here - the owner asked for less position noise, not more.
- THE ENGINE'S OWN VOICE DATA SCREEN (owner, 2026-10-07: "download voice data ... jo TTS select kiya hai ... available
  hai vahan per") is offered only when the engine set up for this language answers ACTION_INSTALL_TTS_DATA, which
  <queries> declares - exactly what AOSP's TTS settings open for "Install voice data". It is asked inside the menu's
  content, so the package manager is asked only when the menu is opened, and the scan reads the engines again when the
  app comes back, because voice data lives inside the engine and no package event will say it changed.
- THE THREE-DOT BUTTON REPLACED A LONG PRESS: a hidden gesture is a poor way to reach anything destructive, and a named
  button is discoverable by everyone and gets its own focus stop. Naming the engine on each row says both whether the
  language is set up and which engine is speaking.

THIRTY-FOURTH SLICE (2026-12-26): the dropdown-item name block in `VoiceScreen.kt`, 25 comment lines out, 10 in, no
code line touched.
- Why the label is spelled out as a contentDescription here, and why the children are silenced, read from the androidx
  source rather than assumed: the a11y delegate walks semanticsOwner.unmergedRootSemanticsNode, so for a merging node
  replacedChildren is the real child list and is never empty. That matters twice: info.contentDescription is assigned
  only under `!isMergingSemanticsOfDescendants || replacedChildren.isEmpty()`, and info.text = getInfoText(node),
  which reads the node's OWN unmerged config - a merging container has no Text of its own. So a menu item, a Button or
  a clickable row carries NO name of its own; the label lives on the "fake" child nodes Compose emits. TalkBack walks
  those, which is why it reads fine there, while a reader that only inspects the focused node announces the bare role
  - the "button, button, button" that was reported with another screen reader.
- Setting contentDescription here makes Compose emit the "contentDescription clobbering" fake node carrying it, and
  Google's Accessibility Scanner reads that back verbatim on device, so it really is exposed. clearAndSetSemantics on
  the Text does NOT remove it from replacedChildren - any child with a semantics node counts - it is there to stop the
  label being announced twice. The visible text is untouched.

SERVICE SLICE AE (2026-12-28): EasyVoiceTtsService.kt, the guards around the constructor. 3 comment blocks, 10 comment
lines out, 3 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - what
restoreEngineMain does around the TextToSpeech constructor: the query that decides whether to ask at all, and what a
throw from it leaves behind.

- whenUnknown = TRUE, because a query that cannot answer is not evidence that the engine is gone: it must not throw a
  restore away.
- AN EVENT THAT ARRIVED WHILE THIS RESTORE WAS IN FLIGHT ALREADY SAYS THE ENGINE IS REACHABLE (restoreWanted), and that
  event is answered below - so it is not overruled by this query.
- THE CONSTRUCTOR CAN THROW, and it throws exactly when the engine is mid-update: it reads Settings.Secure, resolves the
  engine and calls bindService. The wrapper goes to -1, where an event finds it - the state, and why -1 rather than 0,
  is in "state = -1, NOT the 0 it was left at". The catch is Throwable, not Exception: an Error escaping here would
  leave `restoring` set, and this engine could never be restored again.

THIRTY-FIFTH SLICE (2026-12-26): the header of `InAppPlayer.kt`, 77 comment lines out, 17 in, no code line touched. The
whole of it is here.
- THE SOUND OF A VOICE EASY VOICE SPEAKS ITSELF (Piper's, since 2026-11-25): played here, on our own AudioTrack. Every
  other engine plays its own audio and tells us when it is done; an in-app voice is not another app, and the
  utterance's SynthesisCallback cannot carry it in order with other engines' chunks (one start() per utterance, one
  sample rate, and no "played" signal). So a chunk plays on our own AudioTrack (the request's attributes, as AOSP
  builds them), and its end is an EVENT: the track's marker at the chunk's last frame (onMarkerReached) - no clock.
  One player per engine (PiperEngine's), each with its own thread: written by the engine's synthesis thread through
  play/end/fail, so the next piece of a long chunk is made while this one plays.
- THE NEXT CHUNK WAITS HERE, MADE, FOR ITS TURN (owner, 2026-12-08: "paper voices ki bhi apni speak wali aur Hamara
  speakpipe wala ... speak wala Jo system Hai vah Ek Hi Jagah ka use Karen"). The speak pipeline hands an engine its
  next chunk while the current one plays (QUEUE_ADD), and from 2026-12-08 it hands Piper its next chunk the same way:
  HELD (Item.released false). Its sound is made at once on the synthesis thread and kept here, in memory, in the order
  it came; it starts when the service lets it (startHeld, at the chunk in front's end - an engine's or Piper's own)
  and nothing in front of it is still playing. So a Piper chunk after another chunk is heard the moment that one ends,
  instead of after its own synthesis. A chunk that is not held starts as soon as its first sound is here.
- STOP is by ORDER: every item carries its utterance's order (rising, also across service instances), and stop(order)
  ends every item up to it - the track is paused and flushed, and what waits is dropped - while a newer utterance's
  item is left alone. One item is ended by cancel (the service took back the chunk queued ahead): it is dropped and
  never heard. The engine stops its own running inference with the same order (stopped) or item (cancelled).
- THE BUFFER, from AOSP's own source (frameworks/av, read 2026-12-08 at main and at android-7.0.0_r1, 8.0.0_r1,
  11.0.0_r1, 12.0.0_r1): a stream track starts once its written frames reach its start threshold (Track::isReady) -
  the effective buffer size on Android 7 to 10 (getBufferSizeInFrames), min(start threshold, buffer size) from 11; the
  threshold defaults to the whole buffer (createTrack_l passes SIZE_MAX, clamped to frameCount). After a flush it is
  FS_FILLING again (reset()); after an underrun's BUFFER TIMEOUT (kMaxTrackRetries, 50 mixer cycles) the track is only
  disabled and plays at once when written again. A Piper chunk's first sound is one decoder chunk, 32 latent frames x
  256 = 8,192 samples (371 ms at 22,050 Hz, 512 ms at 16,000 Hz), written at once: it fills any buffer below that, so
  the buffer size does not delay the first word. The buffer is now exactly what the platform's own getMinBufferSize
  answers for this rate, mono 16-bit - the smallest buffer the platform will play without underrunning (owner,
  2026-12-22: "buffer bahut problem hota hai" ... "jitna chhota ho sake"). AOSP's 100 ms floor stands only where the
  platform refuses to answer (a negative minimum), so a device that cannot answer still speaks.
  PERFORMANCE_MODE_LOW_LATENCY is asked for on API 26+, which lets the framework pick the mixer's low-latency path; it
  changes no sample and no rate. A chunk SHORTER than the start threshold never starts by itself, so the threshold is
  set ONCE, when the track is made: the smaller of the buffer and 10 ms of the rate, through setStartThresholdInFrames
  (API 31+). begin() no longer raises it per chunk, and on Android 12+ nothing is padded: a short chunk starts as soon
  as its frames are written. Below API 31 there is no such setter, so a short chunk is still filled out with silence to
  the buffer (finish()), and that is the only place silence is added. AOSP's own BlockingAudioTrack stop()s a short
  utterance instead, which this track cannot do: stop() pauses AudioTrack's callback thread, and the chunk's end
  marker would never come. It can never be a FAST track (FastMixer): Threads.cpp createTrack_l requires the output's
  own sample rate, and a Piper voice is 16,000 or 22,050 Hz.
- A VOICE OF ANOTHER RATE GETS ITS OWN TRACK (owner, 2026-12-22: "jo shifting wala code hai jo 16 pe baj raha tha, wo
  sab kuch jo low-high kar raha tha, wo hata hi do"). The track used to be kept and setPlaybackRate()d to the next
  voice's rate, which converts one rate into another; that is the shifting, and it is gone. The track is made again at
  the rate of the voice about to speak, so no sample is ever converted. Mixed 16,000 and 22,050 Hz voices cost one
  createTrack at the change and nothing else.

SERVICE SLICE AD (2026-12-28): EasyVoiceTtsService.kt, what a failed restore leaves. 2 comment blocks, 17 comment lines
out, 4 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - the state a
failed restore leaves the episode in, and the three events that can answer it.

- A RESTORE THAT FAILED KEEPS THE EPISODE'S ONE RESTORE SPENT - that is the 2026-09-23 rule, and it is what stops a broken
  engine being torn down and rebuilt on every utterance. Two things decide what happens next, both events rather than
  clocks:
    * an event that gives the restore back arrived while this one was in flight (restoreWanted): it was not answered, so
      it is answered now, once - before 2026-09-24 it was lost, and with it the engine;
    * the engine's process is not up (its keep-alive IBinder is dead or missing): the failure is the process, not the
      engine, so it waits for the binding to report the process back (processGone), which restores.
  Otherwise the process is up and refused a client: the next event - the engine speaks, its package changes, a language
  asks for it, Easy Voice is chosen in the settings - gives the restore back. The flags themselves are in "One restore per
  episode".
- EVERY EVENT THAT SETS restoreWanted SAYS THE ENGINE IS WANTED NOW (its process back, its package installed, Easy Voice
  chosen), so the repeat goes through the system rather than waiting on our binding, which no longer exists.

THIRTY-SIXTH SLICE (2026-12-26): the download block in `PiperVoices.kt`, 34 comment lines out, 12 in, no code line
touched.
- ONE DOWNLOAD OF A VOICE AT A TIME, UNTIL IT HAS ENDED (2026-12-16, found by a download against a stalled local
  server). The test used to be "a job that is still active": a cancelled download is not active, yet it lives on until
  its read returns - and on a stalled network that read waited out its 30 s timeout, because Cancel did not touch the
  connection. Download pressed again meanwhile started a second download of the same voice into the same folder; the
  second finished and said "Downloaded", then the first woke, saw it was cancelled and deleted the folder: the voice
  was gone. Its finally also took the second one's progress and job off the maps. Now a voice's job is in the map from
  before it runs (LAZY, then start) until its own finally removes it - only itself - and no other download of that
  voice starts meanwhile; and Cancel closes the connection, so a cancelled download ends at once.
- THE DOWNLOAD GOES THROUGH THE SYSTEM'S OWN DOWNLOADER (2026-12-24, platform goal). DownloadManager resumes a dropped
  connection from the byte it stopped at, retries by itself, and finishes while our process is dead and across a
  reboot. Its own progress notification is NOT used (owner, 2026-12-24: its tap opened the phone's Downloads screen
  and it listed every voice there): both of a voice's requests are VISIBILITY_HIDDEN and Easy Voice posts the one
  notification itself (VoiceDownloadNotice, started below). It writes into the destination it is given as the bytes
  arrive, so that destination is VoiceStaging's staging directory and nothing else reads it; a file reaches
  files/piper/voices/<key>/ only after its size and hash are the published ones (VoiceStaging.promote), and voice.json
  is still written last.
- TWO THINGS DECIDE THE TRANSPORT, and both keep today's path alive: a phone with no external files directory, and a
  phone that cannot give TWICE the voice's size (the staged file plus the promoted one while a voice is promoted).
  Those use the in-place coroutine fetch below, which needs the space once - it is not dead code and must not be
  deleted as unused.
- MOBILE DATA IS ASKED, NOT REFUSED. setAllowedOverMetered(false) would fail the download rather than ask, so a
  request over METERED_ASK_BYTES on a metered connection puts the voice in meteredWaiting for the screen to ask about,
  and the request is made only after the answer (downloadAnyway).

SERVICE SLICE AC (2026-12-28): EasyVoiceTtsService.kt, the watchdog and what a silence means. 2 comment blocks, 17
comment lines out, 4 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
why restoreEngineMain still runs a clock at all, and what it does with the answer when the clock fires.

- THE WATCHDOG STAYS, AND IT IS NOT A CLOCK ON THE SPEAKING PATH. AOSP's initTts returns SUCCESS the moment bindService
  does and dispatches NOTHING; the init callback comes later, from the connection. A bind that succeeds against a process
  that never starts therefore never calls back, and TextToSpeech has no timeout of its own. EngineFinder's scan uses the
  same 30 s. shutdown() on the abandoned client is AOSP's own way to prevent the late callback (it disconnects the
  pending connection), and the one-shot flag is the belt to that brace for a callback already queued. The walk's own
  watchdogs are accounted for in "and every step has a 30 s watchdog now".
- TWO SILENCES, TWO ANSWERS (J-21, 2026-12-23). The clock is the only signal the platform gives for a bind that never
  connects, but it does not have to be the answer: when it fires, the engine's own package says which silence this was.
  An engine that is no longer installed cannot be restored by waiting for it, so that is not a timeout - the wrapper is
  marked (notInstalled) and no later restore tries it until an event says it is back. An engine that is installed and
  never connected is the engine's own failure, and stays a timeout.

THIRTY-SEVENTH SLICE (2026-12-26): the header of `PiperVoices.kt`, 33 comment lines out, 15 in, no code line touched.
- THE INBUILT PIPER VOICES: WHICH EXIST, AND WHICH ARE ON THE PHONE (owner, 2026-11-25: "inbuild hi Rakhna Hai ...
  more option ke andar Jo download Piper voices ... language ... voice ... quality ... preview button aur download
  button ... ek hi app Mein Sab Kuchh").
- THE CATALOGUE SHIPS WITH THE APP (2026-12-23). It is one asset, piper/voices.json, built by
  tools/verify/voicecatalogue/make.py from tools/verify/ttslatency/fp16-manifest.json: every voice we host as a
  weight-only float16 file in huggingface.co/sachinbaria/easyvoice, with the size and sha256 of both files a download
  fetches. Nothing about the list is read from the network, and the user downloads the voices they want from that one
  repository.
- A voice is two files there, named after its key: <key>.fp16.onnx (the model) and <key>.fp16.onnx.json (its config,
  the one Piper published it with, unchanged). Its recording - what Preview plays - is still the recording its
  publisher publishes, and the catalogue says where: no recording was converted or uploaded, and one file for a voice
  of many speakers would preview a speaker nobody chose.
- ON THE PHONE a voice is the folder files/piper/voices/<key>/ with the model, the config and voice.json (the
  catalog's entry for it, written LAST, so a folder without it is a download that did not finish and is never used).
- IN THE LANGUAGE LIST a downloaded voice is a voice row of the engine ENGINE (rows): one row per language and
  country, its voices as the row's variants, exactly as an engine's voices are. ENGINE is not a package (it is this
  app's own id plus ".piper", a name and nothing more), and that is the point: no TextToSpeech client may ever be
  built for it - AOSP's initTts binds the DEFAULT engine, Easy Voice itself, when the one asked for is not installed -
  so it never enters the engine list, the engine pool or a scan's engine list, only the voice rows. The service speaks
  it itself (PiperEngine). A REMOVED in-app engine's name is no package either - Supertonic went on 2026-11-26 and
  Meta MMS on 2026-12-02 - so a language still set up on one waits for the scan to move it
  (EngineFinder.repointUninstalled) rather than being dropped here.

SERVICE SLICE AB (2026-12-28): EasyVoiceTtsService.kt, the old client is closed before the new one exists. 1 comment
block, 8 comment lines out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One
behaviour - the order of stop(), shutdown() and the constructor in restoreEngineMain.

- THE OLD CONNECTION IS CLOSED BEFORE THE NEW ONE EXISTS (2026-12-24). shutdown() used to be queued on the wrapper's stop
  thread, so the constructor below could open a second connection to the same engine while the first was still closing -
  two connections to one engine, one dying, one starting. It is called inline here, on the main thread, exactly as
  TalkBack does it ("shutdown the old instance, then construct a NEW TextToSpeech"). stop() stays queued: it only
  silences audio. Both capture the client at call time (see EngineWrapper.stop), so dropping it from the wrapper right
  after is safe, and nothing can speak into it while the new one binds.

THIRTY-EIGHTH SLICE (2026-12-26): the SectionHeader block in `LanguagesActivity.kt`, 76 comment lines out, 17 in, no
code line touched.
- The documented way to mark a heading, and nothing more: developer.android.com/develop/ui/compose/accessibility/
  semantics shows exactly this shape - a Text with Modifier.semantics { heading() }. A previous version merged at the
  Surface and set contentDescription on it, to chase a report that headings were spoken but never took focus. That was
  the wrong fix and it broke a different rule: the API-defaults page says contentDescription "is mainly meant to be
  used for graphic elements, such as images. Material components, like Button or Text ... come with other predefined
  semantics", and a Text is a LEAF - the delegate sets info.text from it unconditionally, so it is already both named
  and focusable. Merging a leaf buys nothing, and contentDescription on it only overrides the text it already has.
  Contrast with a merged clickable row, where the extra contentDescription IS needed and is INVARIANTS #7: there the
  node merges descendants AND has children, so the delegate skips its contentDescription (it goes to a fake leaf
  child) and info.text comes from the unmerged config, which is empty. The two cases are opposite; do not apply one
  rule to the other.
- THE SCREEN'S NAME IS SPOKEN ONCE, and `focusOnOpen` is why it used to be spoken twice (owner, 2026-09-04: "settings
  wali activity open karun to Mode settings double double announce kyon ho raha hai"). It gave the first heading of a
  stand-alone screen Modifier.focusRequester().focusable() and requested Compose input focus in a LaunchedEffect. That
  works - the delegate sends TYPE_VIEW_FOCUSED when SemanticsProperties.Focused turns true, which is the event every
  reader follows - and that is exactly the problem: a screen reader has ALREADY placed its initial focus on the first
  element of a new window, which is this same heading, so it was read once by the reader's own initial focus and
  again by ours a frame later. It was added on 2026-09-03 for a symptom that turned out to be something else
  entirely: the heading was drawn UNDERNEATH the status bar, because the app was edge-to-edge from targetSdk 35 and
  consumed no insets - fixed in EasyVoiceTheme with windowInsetsPadding(WindowInsets.safeDrawing), so there is nothing
  left for a focus request to rescue, and removing it takes the heading back out of keyboard and Switch Access focus
  order where it never belonged. DO NOT put it back without a report that the heading is genuinely unreachable again,
  and check the insets first.
- THE LOOK IS A QUIET LABEL, NOT A BAR (owner, 2026-09-16): "smaller, regular-weight, and neutral-colored titles that
  maintain their semantic heading structure for screen readers without being visually prominent." The filled
  primaryContainer Surface is gone and what is left is one plain Text. UI carve-out; nothing about the semantics
  moved. was titleMedium 16sp Medium onPrimaryContainer on a full-width fill; is titleSmall 14sp Normal
  onSurfaceVariant on the page itself. `letterSpacing` is the ONLY thing separating this from body text, and that is
  deliberate: every other candidate - a heavier weight, a larger size, an accent colour, a rule above - is the visual
  prominence the owner asked to be rid of. It is Material3's own labelMedium/labelSmall value (0.5.sp), not a number
  of ours, and it is purely visual: it changes the glyph advance and not one character of the string. Without it a
  heading would be pixel-identical to the SettingDescription directly beneath it on the Advanced tab - same size,
  same weight, same colour - and the section structure would disappear for a sighted user while staying perfectly
  navigable for a blind one. The horizontal padding is 16.dp and was 8.dp: every other element in the app sits at 16,
  so the old 8 left the heading hanging half an indent to the left of the content it names. 16 above and 4 below is
  the compact part - the space belongs to the break BETWEEN sections, not between a heading and the content it
  introduces.
- Contrast is not argued: onSurfaceVariant on the page is the pair SettingDescription already draws on every screen,
  measured at 8.88:1 light and 10.91:1 dark against floors of 4.5, and AccessibilityChecksTest runs ATF's
  TextContrastCheck over 29 screen states in BOTH schemes on every CI run - so this is checked by the build, not by
  this comment.

SERVICE SLICE AA (2026-12-28): EasyVoiceTtsService.kt, what a restore does before it builds a client. 5 comment blocks,
30 comment lines out, 8 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
the checks and the two decisions restoreEngineMain makes before it constructs anything.

- A NEW CLIENT IS NOT THE RELEASED CLIENT (2026-12-24, his 1216 log). The release drops our client, the started service
  and our binding so the system can build the engine fresh - and then SOMETHING HAS TO ASK. AOSP builds an engine for a
  TextToSpeech constructor and for nothing else, so refusing the rebuild left his phone with a released engine, no
  replacement, and Hindi silent: "not ready" at startup, three refusals, zero constructions. His 1215 loop (sixteen
  restores, zero sounds) was a rebuild over a release that never happened - the release is performed now, so the rebuild
  that follows it is the other half of the cure, not the defeat of it. Nothing refuses it any more: the guard that could
  have went on 2026-12-27, and the bound on a cycle is the count at FAILED_BUILDS_MAX, not a refusal.
- EVERY CLIENT GOES THROUGH THE SYSTEM. The two waits that used to stand here were about our own keep-alive binding, and
  that binding is gone (2026-12-24); what is left is the constructor's bind, which is the system's, and it is the one
  that starts the engine even where a maker's auto-start control refuses ours. `via` is the event's half of that: it says
  in the log whether this restore came from an event, and it no longer has a released-instance half to add to it.
- NOTHING IS WAITED FOR ANY MORE (2026-12-24). These two branches waited for our keep-alive binding to say the engine's
  process was up, and that binding is gone. It was also the wrong thing to wait on: the constructor IS the ask - "This
  will also initialize the associated TextToSpeech engine if it isn't already running" (TextToSpeech.java, AOSP) - so a
  client built now is what starts the engine, and waiting for a process before asking for it was backwards.
- THE EARLY RETURNS, unchanged in behaviour: the name is NORMALISED like every other pool lookup in this file
  (2026-09-16), because the callers hand over the RAW name out of engineList; a wrapper whose first start is still
  pending is left alone, because a restore there built a second client beside the one being built (owner, 2026-10-01);
  and an engine whose package is NOT INSTALLED any more is not asked again (J-21, 2026-12-23) - rearmRestore clears that
  flag the moment an event says the engine is back.

THIRTY-NINTH SLICE (2026-12-26): the header of `PhoneSpeakerRoute.kt`, 71 comment lines out, 15 in, no code line
touched.
- THE SCREEN READER'S VOICE ON THE PHONE, MEDIA ON BLUETOOTH (owner, 2026-11-21: "phone per apna screen reader ki awaaz
  aana aur media volume jo hai vah bluetooth speaker per aana bus Yahi kam hai"). A separate feature: its own switch on
  the Advanced tab, tied to no other setting, and called by nothing that speaks (owner, 2026-11-24: "Kahin per bhi call
  mat karo ... simple Rakho"). Two places start it: the switch, and the service starting (Android drops the request
  with the process that made it).
- Read in AOSP (main, and the android-13/14/15/16 tags), not assumed: Engine.cpp's accessibility strategy picks its
  device in the same case as media, so with Bluetooth audio connected a screen reader's speech goes to Bluetooth with
  the music. AudioDeviceBroker.updateCommunicationRoute (Android 13 on) sets the device chosen for communication
  (AudioManager.setCommunicationDevice, what setSpeakerphoneOn does from Android 12) as the preferred device of the
  ACCESSIBILITY strategy too, and of nothing else - media keeps its own; setCommunicationDevice asks for no
  permission. topCommunicationRouteClient counts the request on Android 13 as it is, and from Android 14 only while
  the client is active (CommunicationRouteClient.isActive: this app's uid plays or records) and for 6 s after
  (CHECK_CLIENT_STATE_DELAY_MS). "Plays" is Android's own bookkeeping: a player counts while its state is STARTED and
  it is not muted by its own volume, a volume shaper or the PLAY_AUDIO op (AudioPlaybackConfiguration.isActive), from
  the app's play() (AudioTrack.startImpl -> PlayerBase.baseStart); no one checks that a sample ever flows. Nothing of
  ours has to be playing for a request to be taken: an idle app's request is honoured at once and re-checked six
  seconds later, and while the screen reader speaks this app's uid is playing (the speech is ours), so isActive() is
  true and the route holds for as long as it matters. Until 2026-12-23 the app started an empty player and never gave
  it a sample, only so that Android's bookkeeping stayed true while the app was silent; the owner had it removed
  (2026-11-24: "lagatar awaaz bahane na pade"; removed 2026-12-23), and what it bought was the route surviving a
  silence longer than six seconds - nothing needs that, because when the request lapses the device change it reports
  leads this file to ask again at the next playback change. AudioService.getActiveStreamType (android14-release) has
  no branch for the accessibility stream, so the volume keys stay on media while we speak. During a call the calling
  app's route is the one used.
- So: while the switch is on and a Bluetooth audio output is connected, the built-in speaker is asked for; otherwise
  nothing is asked and Android routes as it always does. Below Android 13 nothing can do this and the switch is not
  shown.
- ANOTHER APP'S REQUEST HID OURS, AND NOTHING ASKED AGAIN (owner, 2026-12-10: "kabhi phone mein a jata hai kabhi
  speaker mein ... jyadatar TalkBack ka ... speaker per chala jata hai"). Read in AOSP (AudioDeviceBroker, android13 to
  android16-release and main): topCommunicationRouteClient honours, when no app owns the audio mode, ONLY the newest
  request - mCommunicationRouteClients.get(0), and addCommunicationRouteClient always puts a request first - and from
  Android 15 only while that newest one is active. So any app that asked for a communication device after us (a voice
  note held to the ear, a VoIP call, an app that never clears its request) put ours behind it for as long as its
  process lives, and with an inactive request on top Android routes as if nobody had asked: TalkBack back on
  Bluetooth. Ours was asked once and never again. Now Android's own events decide it, with no clock: the
  communication device changing, the audio mode changing, an output coming or going
  (OnCommunicationDeviceChangedListener, OnModeChangedListener, AudioDeviceCallback, on our own thread). When the
  device is no longer the built-in speaker while our request stands, it is made again - which puts it first again -
  unless someone is in a call or a voice chat: the mode is not NORMAL, or a voice-communication player or recording
  is active; then the end of that session is waited for. And a change of the device alone is never answered at once -
  an app asks for its device just before it plays, and answering would put its voice note on the speaker - but at the
  next playback change: a voice session then is waited out, anything else (the screen reader's next sentence) makes
  the request again. Every step is in the log when logging is on.

VOICE ROWS SLICE (2026-12-28): VoiceRows.kt, 23 comment blocks, 125 comment lines out, 76 in, no code line touched.
Stripped of comments the file is identical to the tip. These blocks carried the bugs that shaped the rows, and they
were recorded nowhere else.

- THE CONFIGURED VOICE IS ALWAYS THE FIRST ROW (2026-09-23, owner: "Google ... uska voice sab ko chala jata hai ...
  aisa kuchh karo ki vah jaaye hi na"). The first row IS the selection: the screen shows it as the chosen voice and
  LangStore.persistVoiceSetup writes it back as "<iso3> = <pkg>#<locale>" on every save - its onPause and before EVERY
  Previous/Next. The rows were built only from what the last scan could read and ordered only by the stored weights,
  so whenever the configured engine was not read (Google failing a scan, a process restored straight onto this screen
  with no scan) or its weight was missing, some other row came first and was written over the configuration - walking
  the languages with Next did that to every one of them in a row. So the stored configuration decides the first row:
  the matching row is moved up, and a configured voice the scan did not return is shown anyway, marked as not found.
  Persisting then writes back exactly what was stored; only picking a different voice changes it.
- "*DISABLED" IS A CHOICE TOO (2026-11-21): the stored key becomes "Disable#<locale>" (voiceRowKey), but the entry in
  memory kept the voice it had, so the language went on speaking with it - and the Configuration tab showed it - until
  the process started again and read the file. Now memory says what the file says.
- A VARIANT IS ONE ENGINE'S VOICE NAME (2026-11-11): picking another voice left the variant of the one before it in
  place, so the new voice's list opened on a name that voice does not have, the engine was asked for a voice it does
  not know and fell back to its default. False when the first row is a voice that does not offer `variant`, so the
  caller goes back to *Default; a variant the new voice does offer stays.
- THE VARIANT ORDER (2026-11-21): the saved variant first, then every other in order. The sort used to stop one short
  (Arrays.sort(ordered, 1, slotCount - 1) - its end is exclusive, AutoTTS's b3() off-by-one), so the last name stayed
  unsorted at the bottom; and a saved variant the voice no longer offers took a slot of its own, so the voice's LAST
  variant was left out and could not be picked.
- THE SENTENCE IS THE ENGINE'S OWN, AND ONLY THE ENGINE'S (owner, 2026-11-20): the table of sentences of our own
  (AutoTTS's c3.f0, SampleTexts.kt) is gone. `sampleProvider` answers three ways and the middle one is what makes the
  window change happen at most once per language: a non-empty string is the engine's own sentence; "" means asked
  already and the engine gave none (or one in another language's script), so nothing is spoken and onNoSample says so;
  null means it has gone to ASK, nothing is spoken, and `retry` runs the same call when the answer lands. It cannot
  loop because the provider always writes the key before replaying, even when the engine answered nothing.
- THE WAIT FOR A STARTING ENGINE IS THE SCREEN'S (2026-12-11): `whenReady` answers true when it has kept the Test to say
  once that engine has answered (VoiceSetupActivity's testWhenReady), false to speak now, null to speak at once.
  `onSpoken` is called with the text immediately before the client is asked for it, which is where the voice screen
  takes the audio (AudioFocus); the retry carries it too, so a Test held for a starting engine asks at the moment it is
  really said.
- THE SAMPLE SENTENCE COMES FROM THE ENGINE (owner, 2026-09-16: "har TTS ke paas vah sample text rahata hi hai ...
  hamen alag se likhne ki jarurat nahin hai"). It is the PLATFORM'S OWN PATTERN: Settings'
  TextToSpeechSettings.getSampleText() fires ACTION_GET_SAMPLE_TEXT and reads EXTRA_SAMPLE_TEXT. It is an ACTIVITY
  intent (@SdkConstant ACTIVITY_INTENT_ACTION), so startActivityForResult is the only way to read it - no background
  API, no TextToSpeech method, checked in AOSP rather than assumed. The answer is OPTIONAL (the Javadoc says the result
  may carry it, and Settings catches ActivityNotFoundException) and nothing of ours stands in.
- WHY THE SAMPLE IS CACHED, an accessibility decision rather than a performance one: an activity round trip is a
  WINDOW CHANGE, and a reader speaks a window's title when it appears - this app has spent three sessions making each
  screen introduce itself once. Per engine+locale, the round trip happens on the FIRST Test for a language and never
  again in the process. An EMPTY string is cached deliberately ("asked, the engine had nothing"), so a declining engine
  is not re-asked on every press; only a failure to launch leaves the key absent. The three extras are
  ACTION_GET_SAMPLE_TEXT's own Javadoc - language, country, variant - and setPackage aims the intent at the engine that
  will actually speak rather than at whichever one the system would resolve. Both are copied from Settings.
- TWO-LETTER CODES, as Settings sends (2026-09-24, owner: "Vocalizer ... Hindi ke liye configure ... test button ...
  English ke liye bol raha hai"). Settings passes the voice's Locale.getLanguage()/getCountry(), which for the locales
  Android builds are "hi" / "IN". Some engines name their voices with three-letter locales ("hin" / "IND"), and passing
  those back unchanged asked the engine for a language it does not recognise under that spelling - and an engine that
  does not recognise the request answers with its default sentence, which is English. So the codes are turned into the
  two-letter form first; a code with no two-letter form is sent as it is. A country whose three-letter form could not
  be read, ahead of this one in the system's list, ended the old walk early; the map keeps that answer exactly. The
  whole country map is built once when Test first asks (owner, 2026-11-20: "Ram mein ..."), where the walk asked ICU
  about every country on every press.
- THE ENGINE'S SENTENCE IS USED ONLY WHEN IT IS WRITTEN IN THE LANGUAGE'S OWN SCRIPT. An engine that does not know the
  language it was asked for can still answer LANG_AVAILABLE with its default sentence, and the owner then heard the
  Hindi voice read English. Which script to expect comes from the SYSTEM (ICU's UScript.getCode for the language - the
  voice's own script when its locale names one, as sr-Latn does - turned into the app's own Unicode 18 script through
  the first letter the system lists for it, UnicodeTables.scriptOf). The engine's text must be mostly in one of them,
  counted with the same table, whose Han, kana and Hangul are one script. A language the system knows no script for
  gives nothing to compare against and the sentence is taken as it is. NOT CAUGHT: an English sentence for another
  Latin-script language - the script cannot tell those apart.
- THE ROWS' OTHER RULES, kept as one sentence each on their lines: the engine's WHOLE name, because Compose's Text wraps
  by itself and a reader should not hear "..."; an engine the phone will not connect to stays listed and choosable with
  the sentence on its row (owner via main, 2026-12-23), because dropping it is what made Google vanish before; an app's
  voice is the same rows with the same filter and order, where "*Disabled" means no voice of the app's own, and nothing
  there touches the weights, which describe the language's MAIN setup; the stored weight is read with toIntOrNull and a
  try because it comes from storage, where `.toInt()` threw on a non-number and a string read threw ClassCastException,
  both inside this screen's composition, and 1000 is what a missing key answers so a corrupt entry sorts last instead of
  taking the screen down; rows of one weight are sorted by the phone language's Collator over the name they SHOW, and
  each row's weight and tie-break key are computed once rather than per comparison, in a stable sort so the scan's
  order survives within a weight.

FORTIETH SLICE (2026-12-26): the header of `AudioFocus.kt`, 55 comment lines out, 23 in, no code line touched.
- THE AUDIO FOCUS THIS APP TAKES FOR THE SOUND IT MAKES ITSELF (owner, 2026-12-22: the Piper engine must behave
  like a proper Android engine - audio focus, interruption and ducking when a call or another app takes the audio,
  and resuming afterwards, are named in that request).
- WHAT THE SERVICE STILL DOES NOT DO, AND WHY THE 2026-10-15 DECISION STANDS. An utterance the SCREEN READER asks
  for is the reader's own speech, and the reader takes focus for it: TalkBack's
  SpeechControllerImpl.handleSpeechStarting requests AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK and handleSpeechCompleted
  abandons it. A request of ours would take the audio from the reader we are speaking for, and AutoTTS's permanent
  AUDIOFOCUS_GAIN at service creation silenced the user's music for good. So the TTS path asks for nothing, exactly
  as before - see EasyVoiceTtsService.onCreate, which says so where the request used to be.
- WHAT THIS FILE IS FOR. Two sounds are this APP's own and nobody else's: the voice sample on "Download Piper
  voices" (a MediaPlayer streaming the recording the voice's publisher publishes of it), and the Test sentence on
  the voice screen, which this app asks its OWN engine for through a TextToSpeech client it owns.
- Until 2026-12-22 neither took the audio, and the consequences are the ones Android's audio-focus contract exists
  to prevent: a ringing call, a navigation prompt or another app's speech played over the sample and over the Test
  sentence, whatever was playing went on under them at full volume, and a call that arrived mid-sentence was read
  over instead of stopping it. Nothing in the framework stops an app's own MediaPlayer or AudioTrack when someone
  else takes the audio: a focus LOSS is a MESSAGE, and an app that never asked for focus never gets one.
- THE GAIN TYPE IS AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK, deliberately. This app's sounds are short and its own speech
  has to stay audible: a transient request lets whatever is playing DUCK instead of stop (a podcast comes back at
  once instead of being lost), and it never asks the reader to give up the speech it is making. A refused request
  is not fatal - the sound still plays, because a screen reader user who pressed Test must hear something - and a
  request the framework delays is granted later, with a GAIN.
- WHAT EACH EVENT MEANS (AudioManager's own constants): GAIN -> full volume again, and a paused sound resumes;
  LOSS_TRANSIENT_CAN_DUCK -> lower our own volume (a voice sample does; a spoken sentence is left at full volume,
  because quiet speech is unusable speech); LOSS_TRANSIENT -> stop, a call or another app has the audio; LOSS ->
  end, the audio is gone for good and so is the request.
- THE THREAD. Every listener call arrives on the MAIN thread. The API 26+ callback is posted to the Handler this
  object gives it, and the legacy one (Android 7) arrives on a binder thread, so onFocusChange moves every event to
  the main looper itself - where both sounds live (a MediaPlayer, and a Compose screen's state).

SERVICE SLICE Z (2026-12-28): EasyVoiceTtsService.kt, why the current voice is read through voiceNow(). 1 comment block,
7 comment lines out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
the second reason loadVoiceImpl does not read `wrapper.tts!!.voice` at this point.

- `voiceNow()`, NOT `wrapper.tts!!.voice`. The marshal reason is recorded in the entry above, "Its replacement is not the
  same read": getVoice() marshals getVoices(), about 470 voices on Google TTS, on the load path right after setLanguage
  that the 2026-12-17 commit cleared of exactly that marshal. The second reason is a defect the `!!` carried: state == 2
  does NOT guarantee a non-null client, because restoreEngine shuts the old one down and constructs a replacement without
  clearing state, and both init listeners assign cell[0], which is null on AOSP's inline-ERROR dispatch. voiceNow() reads
  the field the way the rest of the file does and answers null instead of throwing.

FORTY-FIRST SLICE (2026-12-26): the header of `EvActivity.kt`, 51 comment lines out, 21 in, no code line touched.
- EVERY Compose screen extends this, so the window behaves the SAME on every Android the app installs on. targetSdk
  is 37, and from Android 15 (API 35) the system draws every app edge to edge whether it is asked to or not, and
  ignores android:statusBarColor and android:navigationBarColor; below API 35 it does not. Without this class the app
  therefore had two different window shapes - edge to edge on new phones, inset by the DecorView on older ones - and
  only one of them ever exercised the padding in EasyVoiceTheme. `enableEdgeToEdge()` is androidx's own API for
  declaring it, so there is one shape, one code path, and the same first frame everywhere.
- THE BARS FOLLOW THE SYSTEM AGAIN (owner, 2026-09-22). This has flipped THREE times, and the correct answer is
  decided entirely by whether the app follows the system, by nothing else: before 2026-09-08 the app was always dark,
  so dark(...) was correct and auto() a bug; from 2026-09-08 it followed the system, so auto() was correct and
  dark(...) a bug; from 2026-09-17 it was always BLACK, so dark(...) was correct again; from 2026-09-22 it follows the
  system, so auto() is correct again. Read that before flipping it a fourth time.
- The mechanism, read from EdgeToEdge.kt in the pinned activity 1.13.0 rather than recalled: the bare
  `enableEdgeToEdge()` defaults to statusBarStyle = SystemBarStyle.auto(TRANSPARENT, TRANSPARENT) and
  navigationBarStyle = SystemBarStyle.auto(DefaultLightScrim, DefaultDarkScrim), and `auto` decides the ICON colour
  with (resources.configuration.uiMode and UI_MODE_NIGHT_MASK) == UI_MODE_NIGHT_YES - the SAME predicate
  `isSystemInDarkTheme()` reads in EasyVoiceTheme. So the bar icons and the page behind them cannot disagree about
  which mode the phone is in, which is exactly the property that was lost while the app was black in both modes, and
  exactly why the explicit dark(...) had to go: it pinned LIGHT bar icons, and on a white page in light mode the
  clock, the battery and the signal meter would have been white on white.
- THE SCRIMS ARE androidx's OWN and that matters now that the page can be pale. DefaultLightScrim exists precisely
  for light content sitting behind a translucent navigation bar; stating TRANSPARENT by hand, as the always-black
  version did, would remove it on the one scheme that needs it. Both scrim arguments are used only on API 28 and
  below in any case.
- The bare call is therefore not a shortcut - it is the only form that states "this app follows the system", and
  every value in it is androidx's. The padding that keeps content out of those bars is NOT here: it is one line in
  EasyVoiceTheme, which every screen also goes through.
- ABSTRACT, because it is never a screen of its own (lint Registered, 2026-10-08): an open class extending an Activity
  looks to lint like an activity the manifest forgot, and abstract is the language's way of saying "only the
  subclasses are started".

SERVICE SLICE Y (2026-12-28): EasyVoiceTtsService.kt, which voice the client is left on. 3 comment blocks, 13 comment
lines out, 5 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - the three
small decisions between the marshal and the *Default branch. All three were already recorded elsewhere, so this entry is
a map: what stays on the line, and which entry owns the reasoning.

- THE CLIENT'S NAMED VOICE IS NOT THIS LOAD'S TO KEEP. `namedBy` says whose named voice the client is on - 0 the
  engine's own default for its language (or nothing loaded yet), 1 a language's MAIN setup asked for it, 2 an app's voice
  or its Test did - and an app's load puts back the engine's default over any named voice, while the main setup puts its
  own voice back. The field, the trap ("a *Default request whose locale matches the current voice does nothing at all",
  so the named one stayed for whoever came next) and the owner's per-app reason are in the entry above, "`namedBy` is
  whose named voice the client is on".
- A NAMED VOICE IN THE SAME LANGUAGE IS READ AFTER ALL, and in another language it stays unread: the comparison needs the
  name only when the language matches. That is the FIFTIETH SLICE's rule ("the name is fetched later, exactly as before,
  if the variant this engine stores for the locale turns out to be a named voice").
- A NAME FROM THE SCAN IS RE-CHECKED BEFORE IT IS USED, because a name from a previous process may be gone (engine
  updated, voice deleted), and a missing one falls through to setLanguage rather than being guessed at or ranked. That is
  recorded in SERVICE SLICE T.

FORTY-SECOND SLICE (2026-12-26): the header of `PiperText.kt`, 43 comment lines out, 25 in, no code line touched.
- THE TEXT A PIPER VOICE IS HANDED, BEFORE eSPEAK NG SEES IT (owner, 2026-12-22: "Hindi aur English theek se bole",
  then "wherever a library or component already does the job, use it instead of hand-written code"). A Piper voice
  reads eSpeak NG's phonemes (piper_bridge.c) and there is no engine after it to repair anything, so anything eSpeak
  gets wrong here is heard. Three defects were measured on the real path - tools/verify/speechtext prints the IPA of
  the app's own chunks through eSpeak NG at the commit the APK carries - and are fixed in the text:
- 1. AN ABBREVIATION'S FULL STOP ENDS THE SENTENCE. "डॉ. शर्मा आए।" was "ḍo" + a sentence end + "शर्मा आए"; "कि.मी."
  was "ki" and "mi"; "No. 5" was "no" + a full stop + "five"; "Rd." the letters R D. Each is expanded to the word it
  stands for and the mark goes with it. NO LIBRARY DOES THIS - an abbreviation expander for speech is not in ICU or
  anywhere on the device, so the table below is ours and stays ours.
- 2. A NUMERIC DATE IS READ AS THE WORD "SLASH". "22/12/2026" came out "bāis (en)slˈaʃ(hi) bārah ..." - English words
  inside a Hindi sentence. The month names are android.icu's now (DateFormatSymbols, in the voice's own locale, so a
  Marathi, Gujarati or Bengali voice gets ITS month names) and the date's validity is the platform Calendar's. The
  two sets of twelve strings this file used to carry are gone.
- 3. "₹" IS SILENT, AND eSPEAK'S HINDI DECIMAL IS WRONG. "₹500" was read "five hundred" with no currency; "12.5" was
  "dəsəmlo" instead of दशमलव. The amount is formatted by android.icu's NumberFormat (the locale's own grouping and
  digits); the two words a speaker actually says - रुपये and दशमलव - are not in any library, so they are here.
- WHY THIS IS KOTLIN AND NOT THE NATIVE CORE: ICU4C is not in the NDK's public API, so the platform's locale data is
  reachable only from Kotlin. The native side now takes plain text: piper_bridge.c no longer rewrites anything.
- WHAT IS DELIBERATELY NOT REWRITTEN, because eSpeak already reads it right and the harness keeps a case for each:
  "$500" ("five hundred dollars"), "12.5" in English, "10:30", "1,00,000" ("ek lakh"), "%", and the danda.
- PROVEN BY: app/src/androidTest/.../PiperTextTest.kt, which runs on an emulator in CI and holds what each case must
  produce, and tools/verify/speechtext, which phonemises both the raw and the prepared text with the real eSpeak NG
  and asserts the raw run gets the same cases wrong.

SERVICE SLICE X (2026-12-28): EasyVoiceTtsService.kt, a variant the engine does not have. 1 comment block, 9 comment
lines out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - what
loadVoiceImpl does when the stored variant names a voice the engine no longer has.

- f0 LEAVES THE VOICE LOOP WITH `break block32` ONLY WHEN A VOICE MATCHED THE VARIANT - success or failure. A list that
  holds no voice by that name falls straight through to the setLanguage below, and so does a null list. Making the
  fallback the `else` of `voices != null` cut off the first of those two: with a stored variant naming a voice the engine
  no longer has - renamed or dropped by an engine update - AutoTTS still moves the engine to the right LANGUAGE, and we
  left it wherever it happened to be.

FORTY-THIRD SLICE (2026-12-26): the PER-APP VOICE header in `LangStore.kt`, 40 comment lines out, 17 in, no code
line touched.
- PER-APP VOICE (owner, 2026-11-10, redesigned the same day: "per app voice iske liye Hamen Ek alag sa hi tab Rakhna
  chahie ... add application ka button ... chuni Hui app ke andar Jaenge to add language ... TTS select karo ...
  variant select karo ... slider"). Each chosen app keeps its OWN list of languages, and each of those languages its
  own voice - the same fields a language's main voice screen sets. While the app is in front, a language set up for
  it is read with the app's voice; every other language, and every other app, uses the main setup unchanged.
- The keys, and nowhere else (INVARIANTS #4b): per_app_voice (the switch), per_app_list (the chosen apps,
  comma-separated, in order), app_<pkg>_langs (the app's languages, iso3, comma-separated), app_<pkg>_<iso3>
  ("<engine>#<locale>", the app's voice for it), app_<pkg>_<iso3>_variant, _speed, _volume, _pitch, _backup. An app
  or a language taken off its list keeps its keys, so ticking it again brings its voices back - the way a language's
  own settings survive being unticked. Delete configuration is what removes them.
- SECOND PASS, SAME DAY (owner: "add language per click karta hun to vahi language Aati Hai Jo configuration mein add
  kar rakhi hai ... Puri list aani chahie ... voice setup wali Jo screen Hai vaise hi aani chahie"): an app's Add
  language is the main Add language screen (every language), its voice screen is the main voice screen, and a
  language ticked only for an app is recognised while that app is in front (the service adds it to the detector's
  sets then).
- THIRD PASS (owner, 2026-11-11: "voice wale screen open karta hun ... Pahle Se Hi sari chijen setup Ho Rakhi Hoti
  Hai vaise set Nahin honi chahie ... Kyunki Har app mein Ham alag-alag setting Karenge ... default setting honi
  chahie"): a language ticked for an app starts with NOTHING of the app's own - no voice, the *Default variant, every
  slider at 100 - exactly as a language that has never been set up does, and keeps its main voice in the app until a
  voice is picked for it there. The second pass had copied the main setup into it (its voice, variant and sliders),
  so its voice screen opened with the Configuration tab's values. That copy is gone from the writer, and the one-time
  undo of what it left on a phone went with it (owner, 2026-12-24: a guard for a build two days old is a pile).

SERVICE SLICE W (2026-12-28): EasyVoiceTtsService.kt, where the named voice comes from. 1 comment block, 13 comment
lines out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - how
loadVoiceImpl gets the Voice object for a variant, and why it does not ask the engine for the list.

- THE NAMED VOICE COMES FROM MEMORY (owner, 2026-11-19: "Ram mein le jaane layak ... purana wala kuchh nahin rakhna
  hai"). The engine was asked for its WHOLE voice list - TextToSpeech.getVoices(), a binder call marshalling every
  Voice, hundreds on Google TTS - to find one voice by name: at least once per client, and again for a variant that copy
  lacked. The scan is the one place engines' voices are read; it keeps them in memory (EngineFinder.knownVoices, saved
  with the scan, so a new process has them at once), and setVoice needs only what is kept - read in AOSP: it sends the
  NAME to the engine and puts the ISO3 parts of the LOCALE in the client's params. A voice the engine refuses (gone
  since the scan, or not loadable now) leaves the language to the setLanguage below; a dead client does not (its restore
  is asked for in setVoiceFailed).

FORTY-FOURTH SLICE (2026-12-26): the captured-listener header in `EngineFinder.kt`, 44 comment lines out, 20 in, no
code line touched.
- ONE ENGINE, ONE LISTENER, ONE TIMEOUT, ONE CLIENT - all captured together (owner, 2026-09-09, explicitly overriding
  rule 5 here: "properly sources ke through fix karo ... latency bilkul nahin aani chahie").
- WHAT WAS WRONG: there was ONE shared listener reading the mutable `index`, and the 30 s timeout advanced the walk
  WITHOUT shutting the abandoned client down. So a slow engine's onInit arrived after the walk had moved on and was
  attributed to the NEXT engine: it set the shared `initFired`, masking that engine's own timeout; it read `holder[0]`,
  which by then held a different engine's client; it could mark the wrong index failed; and it called scanNextEngine()
  a second time, so the walk skipped an engine. Every abandoned client also stayed bound for the life of the process.
- THE FIX IS AOSP'S OWN, read from TextToSpeech.java rather than invented. shutdown() "Special case, we are asked to
  shutdown connection that did finalize its connection" - while still connecting it does
  mConnectingServiceConnection.disconnect(), which is unbindService(); after that onServiceConnected never arrives, so
  dispatchOnInit never runs. Shutting the abandoned client down at timeout is what PREVENTS the late callback, and it
  releases the binding at the same time. dispatchOnInit calls the listener and then sets mInitListener = null, so a
  client fires onInit at most once. Every INLINE dispatchOnInit is ERROR; the only
  one that can carry SUCCESS is inside SetupConnectionAsyncTask.onPostExecute, which is always asynchronous - so on
  SUCCESS the constructor has long returned and `cell[0]` is set, while on the inline ERROR path `cell[0]` is still
  null and that path needs no client.
- `handled` is the belt to shutdown()'s braces: unbindService stops future callbacks, but one already queued on the
  main looper can still land. Both this flag and the callbacks run on the main thread, so the check is a plain read -
  no lock, no clock, nothing to tune.
- NO LATENCY IS ADDED. Nothing new waits. The 30 s per-engine and 180 s overall timeouts are AutoTTS's own numbers and
  are untouched; this only stops abandoned work from continuing, so it does strictly less than before.

SERVICE SLICE V (2026-12-28): EasyVoiceTtsService.kt, the recovery a failed load defers. 2 comment blocks, 9 comment
lines out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - a failure
found while its own engine is speaking, and where the fix waits.

- A FAILED LOAD DOES NOT GET TO STOP THE SENTENCE HE IS HEARING (owner via main, 2026-12-24). A load that fails while
  its own engine is speaking used to recover that engine on the spot - stop and shut - which cut the chunk in the
  listener's ear in order to fix a load for the NEXT chunk. tools/verify/prefetch seed 4227 is the case: the prefetch
  for chunk 4 failed while chunk 3 spoke, and chunk 3 was the one lost. The failure is recorded (recoverAfterSentence)
  and the recovery waits for the end of the sentence, so the switch happens where the next chunk is spoken
  (switchToAlternative) - one switch path, not a second one invented here. The record is NOT swallowed: endSynthesis
  performs the recovery it deferred.
- THE SAME RULE FOR AN ENGINE A FAILED LOAD DECIDED TO LET GO OF: the teardown waits for the end of the sentence that is
  speaking on it (stuckAfterSentence), and endSynthesis performs it.

FORTY-FIFTH SLICE (2026-12-26): the `EngineSample` header in `VoiceRows.kt`, 37 comment lines out, 14 in, no code
line touched.
- THE SAMPLE SENTENCE COMES FROM THE ENGINE NOW (owner, 2026-09-16): "har TTS ke paas vah sample text rahata hi hai ...
  hamen alag se likhne ki jarurat nahin hai." It is the PLATFORM'S OWN PATTERN: Android Settings does exactly this in
  TextToSpeechSettings.getSampleText() - fire ACTION_GET_SAMPLE_TEXT at the engine, read EXTRA_SAMPLE_TEXT off the
  result.
- THREE THINGS FROM THE AOSP SOURCE DECIDE THE SHAPE, and each is why this file is bigger than "ask the engine":
  1. IT IS AN ACTIVITY, NOT A BINDER CALL. ACTION_GET_SAMPLE_TEXT carries
     @SdkConstant(SdkConstantType.ACTIVITY_INTENT_ACTION), so the only way to read it is startActivityForResult and a
     result callback. There is no background API and no method on TextToSpeech - checked, not assumed.
  2. THE ANSWER IS OPTIONAL. The Javadoc says the result *may* contain EXTRA_SAMPLE_TEXT, and Settings catches
     ActivityNotFoundException, because an engine need not declare the activity at all. Since 2026-11-20 nothing of
     ours stands in: an engine that gives no sentence gets none read for it (speakTest's onNoSample says so), on the
     owner's word.
  3. AOSP hedges on the request side: "This is currently a hidden private API. The intent extras and the intent action
     should be made public if we intend to make this a public API. We fall back to using a canned set of strings if
     this doesn't work." The extras below are the ones its own Javadoc documents and the ones Settings sends.
- WHY IT IS CACHED, and this is the accessibility decision rather than a performance one. An activity round trip is a
  WINDOW CHANGE, and a screen reader speaks a window's title when a window appears - this app has spent three sessions
  making each screen introduce itself exactly once. Caching per engine+locale means the round trip happens on the FIRST
  Test for a language and never again for the life of the process: every later press is byte for byte the instant,
  silent path it is today.
- An empty string is cached deliberately and means "asked, the engine had nothing" - so a language whose engine
  declines is not re-asked on every press. Only a genuine failure to launch leaves the key absent.

SERVICE SLICE U (2026-12-28): EasyVoiceTtsService.kt, asking for a configured engine that is not ready. 1 comment block,
28 comment lines out, 5 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
what happens when a language asks for an engine that is not ready, and what the ask itself is.

- THE CONFIGURED ENGINE IS NOT READY: ASK FOR IT BACK (2026-09-23, owner: "Google ... uska voice sab ko chala jata hai
  ... aisa kuchh karo ki vah jaaye hi na"). "TTS is not ready" used to be the end of it: the utterance was released
  unspoken and nothing tried again. A wrapper that reached -1 could only come back through onEngineProcessBack, which
  needed the keep-alive binding to connect - and when that bindService itself failed (engine mid-update, the one case the
  owner keeps hitting) no callback is ever delivered. An engine the scan found AFTER this service started was never in
  the pool at all. Either way every language configured on it stayed silent until the process died.
- A LANGUAGE ASKING FOR ITS ENGINE IS THE EVENT. So:
      state -1      -> restoreEngine is ASKED, and the constructor it builds is itself the ask: the platform starts an
                       engine for a TextToSpeech and for nothing else. It runs only if this episode's one restore is
                       unused and the engine is not known to be gone;
      not in pool   -> added (only once the init walk has finished, so the walk's indices cannot move) and handled the
                       same way;
      state 0, 1, 2 -> nothing: not reached yet, restoring, or fine.
- SINCE 2026-09-23 THIS NO LONGER RESTORES ON EVERY UTTERANCE (owner: "restore wala baar-baar try mat karaya karo, is
  vajah se hi problem ho rahi hai"). A language on a dead engine asks here once per chunk; the first ask spends the
  restore and every later one is a log line. The flags that decide it are listed in "One restore per episode" above.
- THIS UTTERANCE IS STILL RELEASED UNSPOKEN, as before; the next one finds the engine back. No clock, and nothing on the
  healthy path runs. It runs on the main looper, which is where the pool is grown and the walk runs; the callers are the
  synthesis and binder threads.

FORTY-SIXTH SLICE (2026-12-26): the header of `ScanYield.kt`, 36 comment lines out, 19 in, no code line touched.
- A BACKGROUND SCAN READS AN ENGINE ONLY WHILE NOTHING IS BEING SPOKEN (owner, 2026-10-07: "logically ... performance
  bahut hi fast"). The scan the service runs on its own - once per process start, on a TTS package change, when the
  app's screens close - asks every engine for its whole voice set. That is the most expensive call an engine answers,
  and right after a cold start it landed while the screen reader's first utterances were being synthesised by the same
  engines.
- The order is decided by what each piece of work is FOR: speech is what the user is waiting for, the scan is
  bookkeeping nobody is waiting for. So a background scan's walk takes its next engine only when no utterance is in
  flight; otherwise that step is parked and is run by the event that frees the engines - an utterance ending
  (EasyVoiceTtsService, the end of onSynthesizeText). No clock decides anything here.
- The scan's own 180 s watchdog bounds a walk that is STUCK, and a walk that is waiting for speech to end is not stuck,
  so the watchdog counts walking time only: it is taken down while a step is parked and put back with what was left
  when the step runs.
- Since 2026-11-19 there is ONE scan (EngineFinder.runScan) and no "user's scan", and whether it yields is asked at
  every step (yieldToSpeech is a question, not a fixed answer): it yields only while memory already holds a scan
  result. With nothing in memory - a first run - the scanning page and the voices the speaking path sets from memory
  are both waiting for exactly this scan, so it does not yield; once a result is in memory (applied, or the saved one
  restored) it does. The answer only ever goes from "no" to "yes", so a parked step never has to be called back. The
  overlap left is at most ONE engine read - one that started in a gap between two utterances; a read in flight cannot
  be taken back.
- Pure Kotlin on purpose: tools/verify/scanyield/run.sh compiles this very file against a virtual clock.

SERVICE SLICE T (2026-12-28): EasyVoiceTtsService.kt, the *Default branch always asks the engine. 1 comment block, 26
comment lines out, 3 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
what loadVoiceImpl does when the variant is *Default, and why it asks instead of assuming.

- ALWAYS ASKED, EVEN WHEN THE CLIENT ALREADY HOLDS THE LANGUAGE (owner, 2026-12-23). This branch used to skip the ask
  whenever the client's locale matched - and a client that already "has" the language is exactly what a stale client
  looks like: it answers nothing, because nothing is asked. His phone had Hindi chosen, the client held Hindi, and no
  call was ever made again, so no refusal was ever seen and no refresh could follow however the budget was arranged. The
  ask is the documented way to find out (setLanguage, AOSP TextToSpeech 1579-1650), and it costs one binder call per
  load - the same order as the speak that follows it - so the stale client is caught the moment it goes stale.
- NOT "vs zxx" ANY MORE (2026-12-23): zxx was this file's placeholder printing itself as if it were a locale the engine
  had reported, and it sent three readers after a sentinel that does not exist in any voice list. Say what it means:
  this client has no voice name recorded.
- WHY THIS IS setLanguage AND NOT setVoice (owner, 2026-12-23, build 1188): this call chose the voice itself from the
  scan's ranking - not network-required, highest quality, lowest latency - and handed it to setVoice. He heard the
  consequence immediately: "why has reloq's voice become thin?" The engine's own default for that language WAS the
  voice he had, and the ranking replaced it. A ranking must never override a voice a person already had, and for a
  language with no recorded voice the engine's default is that voice. It is also the documented way to ask:
  getDefaultVoiceNameFor is on ITextToSpeechService and TextToSpeechService, not on TextToSpeech (docs/jugaad.md
  J-19), so the official path and his ear agree here. A language whose voice IS recorded by name still goes through
  setVoice above, unchanged.
- THE ENGINE'S OWN DEFAULT NAME FOR THIS LANGUAGE, IF ONE IS RECORDED (owner, 2026-12-23): setVoice with the engine's
  own default name, no ranking of ours. setLanguage is the call that ASKS an engine for that answer, and on his phone it
  started answering -2 for a language whose voices are there (his 1185 log: -2 nine times in 22 s). The name the first
  success produced is kept with the scan (EngineFinder.knownDefaultVoice), so from then on the voice is set by NAME and
  setLanguage is not needed for that language again. The name is re-checked against the voices the scan recorded before
  it is used - a name from a previous process may be gone (engine updated, voice deleted) - and a name that is not
  there is not guessed at and nothing is ranked: it falls through to setLanguage, which is the documented way to ask.

FORTY-SEVENTH SLICE (2026-12-26): the header of `SharedSentences.kt`, 35 comment lines out, 20 in, no code line
touched.
- NAMING A SCRIPT TWO OR MORE LANGUAGES SHARE (tts_engine_core.cpp). nameRunAlone names a run of a script one
  enabled language writes. When two or more write the same script - English and French, Hindi and Marathi, Arabic and
  Urdu - a run is not the unit: a sentence is. This walks every run of the script over every text of the utterance,
  cuts the words into sentences, and names each sentence once, so an English word inside an Urdu sentence does not
  leave the Urdu on either side of it to be guessed alone.
- The order of the answers, and why each comes where it does:
  1. THE LETTERS. A language's letters rule it out; when one is left, it is that language. `open` languages (no CLDR
     locale, so nothing says which letters they never write) are never ruled out.
  2. CLD2, told the script's hint, on the whole sentence. Its answer counts only if the letters allow it, it is the
     first answer, CLD2 calls itself reliable, and the sentence has enough lettered words (kSureWords: three on
     Devanagari, one everywhere else).
  3. THE OTHER KEYBOARD (Arabic script). Letters the sentence's own spelling rules out, but another keyboard types, are
     counted as their counterparts - only for CLD2's own first answer, and only with kKeyboardWords words.
  4. HINDI BESIDE MARATHI OR NEPALI. CLD2 reads most short Marathi as Hindi. A sentence CLD2 calls Hindi is Marathi
     when CLD2's score for the text read as Marathi beats its score read as Hindi by more than kCloseScoreLog in the
     log. It does not become sure: it does not set the context.
  5. THE CONTEXT. A sentence nothing names is read in the language the script was last read in - unless it is a guest
     (see below), where the context is exactly what must not apply.
  6. GUESTS. Where another script has more lettered words in the sentence than this one, this script's words are
     guests: each run of them is its own text, named by its letters and CLD2, never by the context.
- NOT PORTED HERE: the core's CLD2 answer cache (cld2Unit/cld2HintedScore cache by bytes and hint). It is a cache, not
  a decision: same bytes and hint, same answer, only slower. It comes back with the call site.

SERVICE SLICE S (2026-12-28): EasyVoiceTtsService.kt, the language-list walks on the speaking path. 1 comment block, 24
comment lines out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
the two readers of LangStore.languages the 2026-09-10 pass missed, what replaced their element accessor, and what the
lookup costs now.

- THE LAST TWO UNSYNCHRONIZED WALKS OF LangStore.languages WERE HERE AND IN loadVoiceDedicated (2026-09-11), and they
  were the two on the SPEAKING path - the one place this hole costs a blind user speech rather than a settings screen.
  The 2026-09-10 pass closed every other reader and made LangStore.replaceAll the only writer, precisely so a rebuild
  on the main thread cannot tear a walk on another one; it missed these two. A bare `size` read followed by `get(index)`
  against a clear()+addAll is not a stale element, it is IndexOutOfBoundsException - thrown out of loadVoice, which is
  reached from onLoadLanguage on binder threads, from the main looper inside onDone's post, and from speakChunk's
  bypass branch on the synthesis thread itself. The lock itself, and why AutoTTS does not have the hole, is recorded in
  the THIRD SLICE entry under LangStore ("the lock on the language list").
- `entryAt` WAS THE ELEMENT ACCESSOR that pass introduced, and it is gone (2026-12-25): nothing called it. The lookup
  here needs no element accessor - variantForEngineLocale takes the list monitor ONCE and answers from the engine index,
  so no lock is held across the body, and the logging inside the sibling loop cannot nest the logger's monitor inside
  this one (INVARIANTS #3).
- ONE LOOKUP UNDER ONE LOCK, THE LOCALE WRITTEN ONCE (owner, 2026-10-01; the language index since 2026-11-19): this was
  a lock per entry and a toString() per entry on every switch.

FORTY-EIGHTH SLICE (2026-12-26): the INVERT TTS header in `EasyVoiceTtsService.kt`, 38 comment lines out, 24 in,
no code line touched.
- INVERT TTS: SPEAK ELSEWHERE AT ONCE, MOVE THE SETTING ONLY WHEN IT WILL NOT COME BACK (owner, 2026-11-12: "backup TTS
  ki jagah per invert TTS ... uska koi error Ho Kuchh bag ho to usko fix kar dena"; the switch's name). It switches the
  language to another engine while its own is not working, and back when it works again.
- The switch did the first half and not the second: every failure moved the language's setting to the engine that took
  over (setUpAlternative), so an engine that was only AWAY lost its languages for good. That is what an update does -
  AOSP's PackageFreezer kills the engine's process and the install runs before the package broadcasts are sent - and a
  cold start after a reboot or a kill: the engine is up and lists NO voices until it has loaded them (setLanguage -2,
  the 2026-09-23 log), and the startup walk or a restore holds its client at state 0/1/-1. With the switch on, one
  Google TTS update from the Play Store while Hindi was being read left Hindi on another engine from then on.
- Now the chunk is still spoken elsewhere at once, and the setting moves only when the language's OWN engine (the one
  the setting names: a stand-in that fails must not cost the language its engine) failed in a way waiting will not
  mend: gone for good (the package manager no longer resolves it as a TTS service: uninstalled, turned off) -> move;
  FAIL_AWAY (no client, not ready, re-bound, its process died, no engine could take the language, or "voice data not
  installed yet" ERROR_NOT_INSTALLED_YET) -> stay; FAIL_LOAD (it answered and refused the language: move only for a
  lasting refusal - voiceLoadLasting: no data, or voices listed and none installed for it); FAIL_SPEAK (it took the
  chunk and failed it: onError, a refused or throwing speak - move while it is up and answering; one found dead on the
  way, clientIsDead, is away) -> stay.
- Staying costs nothing audible: the next load finds the engine still away and the same search speaks with the engine
  that took over, until the engine is back (its restore, the scan, its package broadcasts) and the language is read
  with its own voice again. The startup walk's own exemption (walkPending) is unchanged; Google mode never moves a
  setting. An in-app voice is gone for good when nothing of it is left on the phone (Piper: no voice).

SERVICE SLICE R (2026-12-28): EasyVoiceTtsService.kt, the variant an engine is asked for. 1 comment block, 8 comment
lines out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - which
variant loadVoiceImpl loads when the caller did not ask for an exact one.

- THE MAIN SETUP'S VARIANT REPLACED THE ONE ASKED FOR (per-app voice, owner 2026-11-11). AutoTTS's f0 looks the variant
  up again at this point - the first language entry on this engine and locale - and loads THAT, whatever the caller
  asked. For a language's own load it is the same entry, so nothing changes; for an app's voice it was the main setup's
  variant, so WhatsApp's Samantha and Telegram's Lekha both spoke whatever the Configuration tab had for that language
  (and the app's Test button too). An exact load keeps what it asked for, which is why the lookup runs only when
  `exact` is false.

FORTY-NINTH SLICE (2026-12-26): the startup-walk header in `EasyVoiceTtsService.kt`, 38 comment lines out, 28 in,
no code line touched.
- One step of the walk: construct the client for walkList[initializingIndex], skipping (at state -1) any engine whose
  constructor throws.
- state = -1, NOT the 0 it was left at (2026-09-16). A state-0 wrapper is inert, but it is also INVISIBLE TO EVERY
  RECOVERY PATH - onEngineProcessBack acts only on -1, and initAllEngines runs once from onCreate. So a constructor
  that threw because the engine was mid-update left that engine dead for the life of the process even after it came
  back. -1 is what "this wrapper has no usable client" already means, and it is what the listener's own failure path
  writes; 0 now means only "the walk has not reached it yet", which is what keeps onEngineProcessBack's -1 test
  correct.
- AND EVERY STEP HAS A 30 s WATCHDOG NOW (2026-09-23, owner: "aur bhi TTS honge, aise to nahin jaane chahie"). Engine
  N+1 is constructed ONLY inside engine N's onInit, and AOSP's initTts dispatches nothing when the bind succeeds but
  the engine process never comes up - the case already written up in restoreEngine. So one engine that never answered
  left EVERY engine after it at state 0 for the life of the process: all their languages silent, and nothing able to
  recover them, because onEngineProcessBack acts only on -1. The watchdog is restoreEngine's own, same number, same
  mechanism: shutdown() on the abandoned client prevents the late callback, and the one-shot flag discards one already
  queued. That engine goes to -1, where the reconnect and the speak-time recovery can still bring it back, and the
  walk moves on. Nothing new waits on the healthy path.
- EVERY ENGINE STARTS AT ONCE NOW (2026-09-23, owner: "phone restart ke bad ... jaldi bolata nahin hai ... aur bhi TTS
  ko default rakhta hun to lock kholte hi turant bolane lag jata hai"). The walk used to construct engine N+1 only
  inside engine N's onInit, so the engine a language needs waited for every engine ahead of it in engine_N order to
  finish its own cold start - Google TTS alone can take seconds after a reboot. Each client already owns its cell, its
  index, its one-shot flag and its 30 s watchdog (see EngineInitListener), so nothing they share needs the order; the
  pool is filled up front, so no index moves while inits land. initializingIndex now COUNTS finished inits, which
  keeps its one meaning for its readers (walkPending, recoverEngineNotReady): "the startup walk is still running"
  while it is below walkList.size. All of it runs on the main looper.

LOGGER SLICE (2026-12-28): EasyVoiceLogger.kt, 18 comment blocks, 127 comment lines out, 63 in, no code line
touched. Stripped of comments the file is identical to the tip. Every block here carried a measurement or a bug, so the
default was MOVE: one to four sentences stay on the line with the numbers, and the argument is here.

- THE TIMESTAMP IS THE PLATFORM'S OWN ICU (owner, 2026-11-06: "APK ki size aur kam"). It was java.time (2026-10-07),
  which is API 26, so minSdk 24 carried core-library desugaring for it: a 175 KB dex of j$.time, 72 KB of the APK, for
  one line. R8's L8 keep rules prove it was the only use in the app and every library - LocalDateTime.now and
  DateTimeFormatter ofPattern/format, nothing else. android.icu.text.SimpleDateFormat is ICU4J inside the framework
  since API 24, which is minSdk: the same pattern letters, ASCII digits under Locale.US. writeLine is @Synchronized, so
  one instance is safe. The zone is set per line because LocalDateTime.now() read ZoneId.systemDefault() per call, and
  Android's ICU default follows java.util.TimeZone's (AOSP libcore's TimeZone.setDefault notifies ICU4J and ICU's
  getDefault() rebuilds from the JVM default), so a time-zone change still shows in the next line. Same text:
  tools/verify/logger compares the files with ICU4J against the java.time logger.
- THE WRITER IS HELD OPEN, a deliberate departure (owner request 2026-09-02: "latency bilkul aani hi nahin chahie").
  AutoTTS's c3.p.h opens the file, writes one line and closes it again for EVERY line, with exists() + length() before
  each: five syscalls per line, on a path that is not idle - one language switch writes 32 lines between onDone and the
  next speak(), on the main thread, so it costs about 160 syscalls exactly when the next word is waiting. The owner's
  own logs measured that whole step at 15-44 ms. Measured on this container's NVMe, 32 lines: 1.177 ms for
  open/write/close per line against 0.170 ms for one held writer plus flush (7x), and a phone's flash is slower and
  busier, so the real saving is larger, not smaller. THE FILE IS BYTE-IDENTICAL: same lines, same order, flush() after
  every one, nothing buffered across calls, so a crash or a kill loses no line a caller had already logged. What goes is
  the open and the close, not the durability. The size is tracked in memory instead of asking the filesystem twice per
  line, seeded from the real length when the writer opens.
- THE HELD HANDLE IS CLOSED on every path that makes it wrong: logging switched off, the file cleared, or the file
  rotated out from under it. Writing to an unlinked inode after clear() is exactly the bug that guards.
- THE COMMON LOCK, AND WHY A THROW HERE WAS FATAL. open() is @Synchronized and it is the same monitor writeLine takes:
  `logFile` is a plain field written on the MAIN thread and read by writeLine on the synthesis and binder threads, so
  without a common lock there is no happens-before edge and a reader could see null for ever - the log silently never
  written, on exactly the device whose owner is trying to report a bug. It costs one uncontended lock, once per process.
  (`appContext` was assigned beside logFile and read by nothing; gone.) GUARDED 2026-09-11: this is the FIRST line of
  the TTS service's onCreate, before super.onCreate(), so a throw out of it leaves the service dead and the phone with
  no voice at all - and it does real filesystem work: getFilesDir() can fail on a device whose storage is not ready
  (direct boot, an encrypted profile, a full or read-only data partition) and mkdirs() can throw SecurityException.
  Logging is a diagnostic; it must never be the reason the app cannot speak. ONCE PER PROCESS (2026-12-11): the process
  start sets it (SettingsPreload) and the service's onCreate asks again; a file already set is kept, and a start that
  could not set it is tried again by the next caller.
- EVERY LINE USED TO ASK THE FILESYSTEM TWICE (owner, 2026-10-01: "extra process"). rotate() ran before each line and
  called exists() + length(), two stat calls, although the size is already counted here - and the count was in
  CHARACTERS, so for Hindi or Gujarati it was too small and only the stat could see the file pass the cap. It counts
  BYTES now, exactly as UTF-8 writes them, so rotate() is asked only when the writer is opened or the count says the cap
  is reached: the same moments the old stat answered yes. The line is joined with + instead of String.format, which
  built a Formatter per line for the same four %s. The file is byte-identical (tools/verify/logger: old against new,
  random lines with Hindi, emoji and lone surrogates, rotation and clear()).
- INFO REACHES LOGCAT TOO (2026-12-23). The recall that runs on the update path is the one event a field report of
  "engines stop binding after an update" turns on, and it was written at debug - which this logger never sends to
  logcat - so a person reading a phone's log could not see whether it happened. One line at INFO is the whole addition;
  nothing per-engine, no state dump.
- THE FILE EXPLAINS ITSELF (2026-12-24, kept 2026-12-25): written when the file is created and again after every
  rotation, so no part of a log can be read without knowing what it is. It is a log the owner reads himself, on a
  phone, and then sends to someone else; two lines of orientation stop the file being misread. NO TIME IN THE HEADER
  (2026-12-25): it is written as the first line is appended, and that line's own time was taken a moment earlier, so a
  header carrying a time reads as a clock that went backwards on the file's first two lines. The first data line is the
  time the log started, and it is the honest one.
- THE SHAPE OF A PIECE OF TEXT, NEVER THE TEXT ITSELF (owner, 2026-12-25). He is blind: the text this app is handed is
  his messages, his mail, his screen read aloud, and the log is a file he sends to someone else. So a line that used to
  print the words prints what a reader needs to tell one bug from another instead - how many characters, how many
  words, and which script the first letter is in. The words stay on his phone.
- THE BYTE COUNT IS OKIO'S, not a counter of ours (owner, 2026-11-19: "manual code likhane ki jarurat nahin hai").
  String.utf8Size() is the count Okio itself encodes by, and DataStore already ships Okio in this APK. Read in Okio
  3.18.2's Utf8.kt: a surrogate pair is four bytes, and a surrogate with no partner is one ("A malformed surrogate,
  which yields '?'"), the '?' the writer puts in its place - what the hand-written utf8Length counted.
  tools/verify/logger: the files are byte-identical.
- THE MESSAGE IS BUILT ONLY WHEN IT WILL BE WRITTEN (owner, 2026-10-01). debug(tag, "x " + y) built its string at every
  call site - about 150 of them on the speaking path - and only then found logging switched off. Inline with a lambda,
  the text is not joined when logging is off and no lambda object is allocated either. Every message expression was
  checked when the call sites moved: none has a side effect (the one call inside, LangStore.engineFor in the "engine: "
  line, only logs).
- COPY TAKES THE NEWEST PART, AND SAYS SO (owner, 2026-12-25: "share it, or copy it, or clear it"). Share sends a file;
  Copy puts the same words on the clipboard so he can paste them into a message. The joined log can reach about 8 MB,
  and a clip that size is slow to paste and can fail outright, so Copy takes the last 512 KB - the newest lines, which
  is what a report needs - and its first line says that is what it is, rather than passing a piece off as the whole
  file. Share sends everything. THE FILES ARE SENT OLDEST FIRST - the rotated ones, then the current one - under the
  writer's own monitor so no rotation moves a file in the middle of the read.
- THE WHOLE LOG, OLDEST FIRST (2026-11-21). The file rotates at 2 MB into .1, .2 and .3, and Share sent only the current
  one: once it had rotated, the part that held the problem stayed behind. Now the rotated files and the current one are
  joined, oldest first, into one file beside them (the folder FileProvider serves). With nothing rotated it is the
  current file itself, as before. The screen calls this off the main thread.
- CLEARING TRUNCATES THE FILE THE WRITER HOLDS, so the writer is closed first: it has its own offset, and writing
  through it after the file is emptied would leave a hole of NUL bytes where the old content was. The rotated files and
  the joined copy go too (2026-11-21): Share sends them, and "Clear logs" used to leave them behind.

SERVICE SLICE C (2026-12-28): EasyVoiceTtsService.kt, the start of an utterance. 10 comment blocks, 75 comment lines
out, 46 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - everything that
is decided before the first chunk is written - and every block in it was a decision rather than narration.

- NOTHING IS FLUSHED ON THE EMPTY INTERRUPT (owner, 2026-10-14: "jo screen reader kar sakta hai vah bhi ham likh rahe hain
  ... is vajah se thoda delay ho raha hai"). A screen reader interrupts with an empty utterance at QUEUE_FLUSH, and
  AOSP's stopForApp has already run our onStop(), which stopped the engine that was speaking. This branch then flushed
  engines AGAIN with speak("", QUEUE_FLUSH) - and EVERY engine in the pool, because speakingPkg is cleared when the
  previous utterance ends, so the 2026-09-17 "only the engine that was speaking" narrowing never applied here. That was
  one binder call per engine on this thread, before the reader's next utterance could start, plus an empty request
  queued in every engine. AutoTTS's q0(FALSE) flushes: a DELIBERATE DEPARTURE. The CLD2 tables are re-warmed only for
  text that will be detected, so the empty interrupt does not touch them (it used to signal the worker too).
- WHOSE WAS THE STOP THAT CAME BETWEEN UTTERANCES (owner, 2026-11-04). An onStop() after the last utterance ended is one
  of two things, and only this utterance's callback can tell them apart: the reader's interrupt of THIS utterance, in
  the window before our first line (AOSP has called its callback's stop(), which set STOPPED and told the reader
  onStop), or a late stop of the utterance BEFORE, which AOSP still held for a moment after our onSynthesizeText
  returned (its callback was finished, so stop() did nothing, and this one is fresh). THE COUNTER CANNOT ANSWER IT, AND
  IT USED TO PRETEND TO (2026-12-25): stopsSeen against stopsAtLastEnd is a bare count with no utterance identity, and
  even the generation onStop() records (stoppingGeneration) is this one's minus one either way - it says only "a stop
  landed in the gap", which is the ambiguity itself. Measured, run 51793930889: stops 2/1, the stop a client's shutdown
  left behind, charged to the utterance that came 14 ms later. AND start() CANNOT BE ASKED HERE, because it takes a
  rate and at that line no sound of this utterance exists: callbackRate is 0 until the first piece is written, and since
  2026-12-23 no bare number is a rate. The guard that used to stand there read that unknown as "stopped", so every late
  stop of the utterance before dropped this one with no done(), no start() and no error - at a debug level, so the log
  said nothing either. The question is answered in speakChunk, where a track can be opened at a rate that is real
  (probeTrackRate), and the answer is start()'s own return there. This line only records that it must be asked.
- THE FORCE SWITCH AND THE READER'S OWN ATTRIBUTES (owner, 2026-10-15: what the reader does, we do not do again). "Force
  to use audio accessibility stream" forces OUR attributes only when the screen reader has not asked for that stream
  itself. TalkBack sets USAGE_ASSISTANCE_ACCESSIBILITY + FLAG_LOW_LATENCY on its own client (FailoverTextToSpeech,
  setAudioAttributes after its engine is up), so every request of its carries them; forcing replaced them with ours,
  which have no FLAG_LOW_LATENCY, and the engine lost its fast output track. The switch still forces ours for a reader
  that sends none or another usage, and with strip on the reader's are removed first.
- THE PER-APP VOICE IS RESOLVED ONCE PER UTTERANCE (owner, 2026-11-10). The app in front and the languages set up for it
  there; the switch off (the default), no Usage Access, the Test button's own text, or an app with nothing set up leave
  it null, and then nothing below differs from the path without the feature - no query runs either. ONE decision per
  language for the whole utterance, so a first-chunk load and the forcing after the split cannot disagree: the app's
  voice when one is chosen and its engine is one we hold (ready or still starting), else null, the language's main
  voice. A dead or uninstalled engine therefore costs the app its own voice, never the speech.
- INVERT TTS (the app's own backup voice): the engine an app's language is read with for THIS utterance while its own
  engine is away, as (engine, locale). The app's voice keeps naming its own engine, so it is back the moment that engine
  is. The stand-in key is built only where a stand-in can be involved - every utterance of an app used to build it for
  every language just to remove nothing from an empty cache (owner, 2026-11-20). And the stand-in is taken only when
  the app's engine is not one we can speak with now (not one we hold, or dead); the app's voice is MOVED to it only when
  its engine is gone for good (failureIsLasting), not while the startup walk has simply not reached the engine.
- The callback at the start of an utterance is this utterance's own: no sound of ours is in it yet, and the format it is
  started with is the keep-alive's until a piece says otherwise. No utterance has ended yet either, so no tail may be
  silenced - the last utterance's mark is not this one's. FINISHED WITHOUT BEING STARTED (owner, 2026-10-14) keeps its
  pointer: the trap and the AOSP internals are recorded under "start()/finishCallback".

FIFTIETH SLICE (2026-12-26): the voice-locale header in `EasyVoiceTtsService.kt`, 36 comment lines out, 16 in, no
code line touched.
- THE CURRENT VOICE'S LOCALE WITHOUT A VOICE-SET MARSHAL (owner, 2026-10-06: "performance top notch ... koi jugaad
  nahin"). After a successful setLanguage the voice name in the client's params is one we were never told, so voiceNow()
  asks getVoice() - AOSP's getVoices() marshal of the engine's whole voice set - and on a *Default language the only
  thing used from that answer is its LOCALE. AOSP's setLanguage writes that locale into the same params
  (KEY_PARAM_LANGUAGE/COUNTRY/VARIANT = the chosen voice's getISO3Language / getISO3Country / getVariant), and
  getLanguage() reads them back with "No service call". So when the name cannot matter - the request is *Default, which
  no engine voice is called, so the "Do nothing!" test below cannot fire - the locale comes from there. The name is
  fetched later, exactly as before, if the variant this engine stores for the locale turns out to be a named voice.
- AND A NAMED VOICE IN ANOTHER LANGUAGE (owner, 2026-10-15: "jo lambi process ... jo directly ho jata hoga"). The name
  cannot matter there either: the voice in the params is of the params' language, the one asked for is of the
  request's, so "Do nothing!" cannot fire and a named request goes to setVoice whatever the current name is. Switching
  from a *Default language to a named one on the same engine (Hindi on *Default, Gujarati on a named voice, both on
  Google) no longer marshals Google's whole voice set first. Same language: the name can matter, the old read stays.
- LOGGING ON TAKES THE SAME PATH (owner, 2026-12-17: "language switching ... voice switching ... usmein bhi thodi deri
  hai"). It used to keep the old read so the log could print the voice's name: with logging on - the state the owner's
  delay reports are taken in - every switch of a *Default language on a shared engine read the engine's WHOLE voice set
  (getVoice is AOSP's getVoices marshal, ~470 voices on Google TTS) before its setLanguage, only to write a log line.
  The log now prints the locale the client's params hold; what is loaded is decided exactly as with logging off
  (tools/verify/voicenow compares both modes with the commit before).

THE STOP-BEFORE-THE-UTTERANCE WORK CLOSED, 2026-12-26, AND BOTH SHAPES ARE ABANDONED - WITH THE MEASUREMENT THAT
CLOSED THEM.
- probe/shape-b (074671b9) and probe/shape-c (fa4573fd) are dead. Neither lands. The reason is not that they were
  wrong in the abstract; it is that the question they answer cannot be answered where a rate exists.
- WHAT THE HARNESS SHOWED, with 289's refusedStarts in place, 200000 scenarios, on shape (c): "starts the platform
  refused (a stopped callback asked at the first piece): old 0, new 0" and "rates the new arm asked start() at:
  (none)". OUR CODE CALLED callback.start() ZERO TIMES in the whole sweep - not refused, never asked.
- WHY, AND IT IS A CLOSED LOOP. writeToCallback has exactly one caller: the direct sink at the Piper branch
  (`if (direct) sink = { pcm, rate -> writeToCallback(callback, pcm, rate, voiceGain) }`), and `direct` needs a
  Piper voice and an unstarted callback. So on the ENGINE path our callback receives no audio at all and its done()
  has nothing behind it - the 44-byte lie there was never a probe artefact, it is the shape of the thing. And asking
  at the first CHUNK needs a Hz rate that does not exist at that point: sysRate is the client's speech-rate
  percentage (requestRate), and the voice's real Hz arrives with the first piece. The question can only be asked
  where no rate exists; the place where a rate exists is unreachable on the path that fails.
- A FIGURE TO CARRY FORWARD: the same tree gives heldNew=0 at 20000 scenarios and heldNew=4064 at 200000. The held
  cases live in the later seeds, so a 20k run read as "clean" is a subset, not a result. This belongs in the
  harness's own note (tools/verify/speakpipe, CI health's file) as well as here.
- WHAT REMAINS IS NOT A SHAPE. The client columns on all twelve levels, the port-wiring premise on API 34 and this
  harness's own scenarios are all blocked by the same app-side cause: a fresh install has no engine mapped for a
  language, so every utterance ends on "engine index out of range" or "Language is not supported" before anything
  can be measured. That is the parked fresh-install default-language item, and it comes before any further work on
  the stop path.

SERVICE SLICE Q (2026-12-28): EasyVoiceTtsService.kt, the current voice's locale without a voice-set marshal. 2 comment
blocks, 19 comment lines out, 3 in, no code line touched: stripped of comments the file is identical to the tip. One
behaviour - how loadVoiceImpl learns what voice the client already holds without marshalling the engine's voice set.

- THE PLACEHOLDER IS NOT A LOCALE (2026-12-23): `zxx` is a value nothing ever reports. It stands for "no voice was read
  from this client", and getVoice() answers null exactly when setLanguage returned before it wrote the voice name into
  the client's params (AOSP TextToSpeech.java 1630, 1774-1783). A real Locale there would be a claim about the engine;
  this one cannot be mistaken for one.
- THE REASONING FOR READING THE LOCALE FROM THE CLIENT'S PARAMS INSTEAD OF getVoice() IS ALREADY RECORDED IN FULL in
  the FIFTIETH SLICE entry above ("the current voice's locale without a voice-set marshal"): the *Default case, the
  named-voice-in-another-language case, and logging on taking the same path. The code comment used to cite it as
  "CODE_NOTES, 'no voice-set marshal'", a label no entry in this file carries; the pointer kept at the line now names
  the entry that exists.

FIFTY-FIRST SLICE (2026-12-26): the top of `PiperVoices.kt` - the header, the catalogue's shape and the voice model,
97 comment lines out, 36 in, no code line touched.
- THE INBUILT PIPER VOICES (owner, 2026-11-25: "inbuild hi Rakhna Hai ... ek hi app Mein Sab Kuchh"). THE CATALOGUE
  SHIPS WITH THE APP (2026-12-23): one asset, piper/voices.json, built from the fp16 manifest - every voice we host as
  a weight-only float16 file, with the size and sha256 of both files a download fetches. Nothing about the list is read
  from the network. A voice is two files named after its key (the model and its config, unchanged as Piper published
  it); its recording is the publisher's own, and the catalogue says where. ON THE PHONE it is files/piper/voices/<key>/,
  with voice.json written LAST so an unfinished download is never used.
- ENGINE IS NOT A PACKAGE - this app's id plus ".piper", a name and nothing more - and that is the point: no
  TextToSpeech client may ever be built for it, because AOSP's initTts falls back to the DEFAULT engine, which is Easy
  Voice itself. It appears only in the voice rows, and the service speaks it itself. It is derived from
  BuildConfig.APPLICATION_ID (2026-12-23) rather than typed out: typed by hand it would survive an applicationId change
  and leave every language set up on Piper pointing at a name the code no longer writes. The exact string must not
  change - it is stored in users' settings as a language's engine - and PiperVoicesTest pins it.
- THE CATALOGUE IS OURS (owner, 2026-12-23: "the catalogue should not keep the old one, why would we; we keep ours").
  tools/verify/voicecatalogue/make.py builds it from tools/verify/ttslatency/fp16-manifest.json: every voice we host as
  a weight-only float16 file in huggingface.co/sachinbaria/easyvoice, with the size and sha256 of both files a download
  fetches. The old rhasspy catalogue, the third party's collection and the four voices that were pinned here in the
  source are all gone with it. A voice's key (language_COUNTRY-name-quality) is still the name it is known by
  everywhere else - its folder, its row, its variant.
- WHAT AN ENTRY OF OURS ADDS to rhasspy's own shape: the folder its files are in (easyvoice_base), and its recording
  (easyvoice_preview), kept in the entry so a downloaded voice's marker still knows them. A voice's files' base when
  its entry carries none is LEGACY_SOURCE - rhasspy's - which is what a marker written before 2026-11-25 carries.
- THE PHONEME TYPES (read in each voice's .onnx.json, 2026-11-25, and re-read 2026-12-23 against Piper's own
  phonemizers). Piper has eSpeak NG ("espeak") and codepoints ("text"), and, since piper1-gpl 1.7, one frontend per
  language for the languages eSpeak cannot read: "japanese" (OpenJTalk, phonemize_japanese.py), "thai" (TLTK,
  phonemize_thai.py), "pinyin" (g2pW, phonemize_chinese.py) and "hebrew" (Nakdimon then Hebrew to IPA,
  phonemize_hebrew.py). This app has eSpeak NG, Lithuanian's one substitution (PiperEngine.phonemize), since
  2026-12-23 pinyin (Pinyin.kt, pinyin4j for the readings) and, since 2026-12-26, HEBREW (HebrewRules.kt and
  HebrewFrontend.kt, the latter running Nakdimon - a 21.3 MB ONNX model whose address, size and sha256 are pinned in
  Nakdimon.kt and which is downloaded with the voice). A voice whose config names one of the remaining two - Japanese
  or Thai - is not offered; a download also reads the config itself, before the model is fetched, for a voice added to
  the catalogue later.
- JAPANESE IS HALF PORTED (2026-12-27): JapaneseFrontend.kt is Piper's phonemize_japanese.py after OpenJTalk - the
  label parser, the prosody rules and the phone -> IPA table - held against Piper's own output on the labels
  pyopenjtalk produces (tools/verify/japanese, sentences=8 fails=0). OpenJTalk itself, MeCab and the dictionary are
  still a native build.
- THAI AND JAPANESE ARE NOT PORTABLE THE WAY HEBREW WAS, MEASURED 2026-12-27. TLTK, which Piper's
  phonemize_thai.py wraps, is a 45.0 MB pure-Python wheel whose data is a trigram segmentation model (sylseg.3g,
  15.8 MB), a dictionary (thdict, 2.4 MB) and pickled scikit-learn forests (chklevel_rf.npz 5.5 MB, chkgenre_rf.npz
  17.9 MB) - a program with models, not a rule table to translate - so Thai waits for a neural G2P on the ORT the app
  already has. Japanese's pyopenjtalk-plus wheel is 25-32 MB per platform: OpenJTalk, MeCab and the dictionary
  together, which is an NDK build plus a dictionary download, not the 0.7 MB library alone the earlier note named.
- HEBREW IS THE ONE THAT COST NO NEW NATIVE CODE. Its phonemiser was already in the tree (667 lines, unit-tested
  against Piper's hebrew_ipa.py) and only the model and the wiring were missing: Piper's repository ships the ONNX
  export beside the frontend that uses it, so the phone fetches those exact bytes and checks them. The pointing is
  Piper's own algorithm, one sequence of the text's own length - NOT upstream Nakdimon's 80-character padded rows,
  which pointed the same sentence differently (tools/verify/hebrew caught "בישראל" as bejisʁaˈel against
  bejisʁeelˈe). A DIGIT is spelled as the Hebrew word before the model sees it (HebrewNumbers.kt), because Piper's
  frontend drops it; a Latin word is still dropped by the THREE-ARGUMENT frontend, as Piper drops it. There used to
  be a HebrewLatin.kt that spelled one a letter at a time by its name; it was never wired, and it was DELETED on
  2026-12-27 (the paragraph below says what replaced it and why deleting was the answer rather than fixing it).
- A LATIN WORD IN A HEBREW UTTERANCE IS SPOKEN BY eSPEAK, NOT DROPPED (2026-12-27). Piper's frontend answers
  "שָׁלוֹם iPhone" with "ʃˈalom ", which is not a mispronunciation but an absence, and an absence is silence - the
  one thing this app may not do, and for a text with no Hebrew in it at all (an English app label under the Hebrew
  voice) it was silence for the whole utterance. HebrewFrontend.runs cuts the text where the script changes, a run
  leaves the Hebrew side only if it holds a letter of its own (spaces, punctuation and digits stay where they sit, so
  a number is still spelled as the Hebrew word), and the four-argument sentences() hands each Latin run to its caller:
  PiperEngine.espeakRun, which says it with eSpeak's ENGLISH voice. English rather than this voice's own "he" because
  the phonemes are identical for a Latin word (measured: "iPhone" is ˈ a ɪ f ˈ ə ʊ n under both) and because
  English's data is the set every voice's setup already brings, while a Hebrew voice deliberately never fetched
  Hebrew's - which is why PiperVoices.finishInstall now asks for "en" for a hebrew voice instead of asking for
  nothing. tools/verify/hebrewlatin measures the SOUND: the app's four files unmodified, the real voice model through
  ONNX Runtime at noise 0, and every Latin run must have at least 50 ms of audio above an RMS floor after the Hebrew
  side ends, while every Hebrew-only case must be unchanged sample for sample.
- THE PINYIN VOICES STILL GO SILENT ON A LATIN WORD, AND THE HEBREW ROUTE DOES NOT TRANSFER (2026-12-27, measured
  on the app's own frontend, not read off it). Pinyin.tokens counts Latin letters in droppedLatin and speaks nothing:
  "iPhone" returns 0 tokens with droppedLatin=6, "hello world" returns a single space with droppedLatin=10, and
  "你好 iPhone" returns the Chinese and a space. The Hebrew fix cannot be copied, because the symbol sets are
  different: zh_CN-chaowen-medium's phoneme_id_map holds 85 tokens and NONE of the English IPA marks - of
  ˈ ɪ ə ʊ θ ɹ ɛ ŋ ː ˌ it has no symbol at all, only bare letters - so eSpeak's IPA merged into that map would leave a
  rump like "f n t" for "iPhone", which is a plausible-but-wrong sound rather than a silent one. What that voice
  needs is the run ROUTED to a voice that can say it, which is the span walk's job (EasyVoiceTtsService's mix and
  multilingual branches already do it); a frontend that invented pinyin tokens for English would be faking.
- LITHUANIAN IS NOT ONE OF THEM. Piper's Lithuanian phonemizer keeps eSpeak NG as its phoneme source - "espeak-ng's
  Lithuanian voice produces good phonemes", it says, and it moves the stress mark and swaps eSpeak's ʂ for s. With that
  one swap (PiperEngine.phonemize, where the phonemes are made) the two Lithuanian voices speak: measured on the host
  2026-12-23, eSpeak NG at the pinned commit phonemising "Sveiki, kaip šiandien sekasi?" into lt_LT-ingute-medium's own
  ids and the model reading those ids gives back "Sveiki, kaip šiandien sekasi?" word for word. What is still eSpeak's
  own is the pitch accent of about half the words; Piper's dictionary for that is a later step.
- A FILE'S HASH is whatever its source publishes: MD5 (the two catalogs), SHA-256 (a single voice's model) or git's
  blob SHA-1 (a single voice's small config, which covers a header and then the content).
- A VOICE OF SEVERAL SPEAKERS carries each speaker's name and id in its speaker_id_map, by id. Empty for a voice of one
  speaker.
- THE RECORDING'S SCHEME TEST IS THE PLATFORM'S (2026-12-24). startsWith("http") accepted "httpfoo" and "http://" as
  addresses alike; toUri().scheme asks what the string actually is, and only https is an address here. Anything else is
  a path beside the model, which is what a marker written before 2026-12-23 carries.
- A FILE'S ADDRESS (url). A path can hold letters outside ASCII (Portuguese's "tugão"), and URL sends a path as it is
  given: each part is percent-encoded. Uri.Builder DOES THE JOINING AND THE ENCODING (2026-12-23): appendPath encodes a
  segment exactly as Uri.encode did, and it puts the "/" between segments itself - the hand-written split +
  joinToString + encode was rebuilding what the platform's own builder builds. It also keeps the base's scheme, host
  and path apart instead of adding two strings, so a base with a trailing slash or a query cannot run a path together
  with it. toUri(), NOT Uri.parse (2026-12-23): it is the same conversion - androidx's KTX extension calls Uri.parse and
  returns what it returns - and it is the documented call for a String, which is what lint asks for when
  app/build.gradle.kts sets warningsAsErrors.
- LOCALES. "hi_IN" -> hi_IN. Norwegian's voices are Bokmål (their eSpeak voice is "nb"), so they join Bokmål's row, as
  Norwegian text does (IsoCodes: no -> nob); Filipino's ("tl_PH") join Filipino's row, "fil", as Android's voices and
  detected Filipino text do (IsoCodes: tl -> fil).
- THE CATALOGUE AS READ (parseCatalog): one entry per voice, each saying where its files are and which recording is its
  own. There is no second source to fall back to and no base to impose: an entry of ours carries both.
- A KEY IS A PLAIN NAME (plainName). A voice's key is its folder on the phone, and Delete removes a voice's folder
  whole: a key with a path separator, NUL, "." or ".." - or "#", which splits a variant (keyOf) - makes the entry
  unusable. Every real key passes ("pt_PT-tugão-medium" included).

SERVICE SLICE P (2026-12-28): EasyVoiceTtsService.kt, the in-app voice a language is loaded with. 2 comment blocks, 8
comment lines out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
how loadInApp picks Piper's voice for a language and what it does with it.

- A LANGUAGE SET UP ON AN IN-APP VOICE IS LOADED THROUGH `InAppVoices.resolve`: the voice it names if that voice is on
  the phone, else the first one of its language. None at all is a failure waiting will not mend - the voice was deleted
  - so it is marked lasting (voiceLoadFailed + voiceLoadLasting), which is what moves the language elsewhere instead of
  retrying it here.
- THE VOICE IS LOADED NOW AND HELD (`PiperEngine.hold`), on PiperEngine's own thread, so its first chunk does not wait
  for the model. The hold is the same load preload() does, and a held voice is not evicted or closed under memory
  pressure (see the ELEVENTH SLICE entry under PiperEngine). What it buys here: a language switch loads the new voice
  once and keeps it, the voice being spoken with is never the one memory pressure takes away, and the next utterance in
  that language loads nothing.

FIFTY-SECOND SLICE (2026-12-26): the phone side of `PiperVoices.kt` - the catalogue read, the voice's files on disk
and the test sentence, 63 comment lines out, 35 in, no code line touched.
- THE CATALOGUE IS READ ONCE, FROM THE APK. There is nothing to fetch and nothing to save, so the list answers on a
  phone that has never been online; the only way it fails is an asset this build did not ship, which catalogFailed
  says rather than showing an empty list as if the app had no voices. Downloads and the catalogue read run on a
  process-wide scope, not a screen's: a voice keeps downloading when the screen is turned or left.
- A SPLIT VOICE (PiperSplit): its two halves and split.json, written last, saying the halves were checked
  (PiperEngine.splitVoice). SplitInfo carries the loudest raw sample of the check - where the voice's streamed level
  starts - and whether the latent is float16. A split made by another version is not used, and a voice whose split
  failed this version's check is not tried again (SPLIT_VERSION).
- OPENED ONCE PER BUILD: a whole model this build's ONNX Runtime has opened is not asked again until the build
  changes (PiperEngine.checkOpens).
- THE TEXT A SPLIT IS CHECKED WITH: Piper's own test sentence for the voice's language, else the language's own name.
- THE TWO TIMEOUTS, NAMED AND EXPLAINED (J-42, 2026-12-23). They are this app's own numbers, not a platform default,
  and nothing in the sources publishes a recommendation for them - so they are stated as what they are: a bound that
  turns a dead connection into a reported failure instead of a download that never finishes. A voice model is tens of
  megabytes over a mobile link, so the read bound has to survive a long silence on a slow network (30 s) while still
  being short enough that a stalled socket is retried by the user in the same minute; the connect bound (20 s) is a
  handshake, which either answers quickly or not at all. Every read is checked for cancellation per 64 KiB, so a long
  download is never cut by these - only a connection that has stopped.
- WHAT MAKES A VOICE READABLE (finished): its entry (voice.json, written LAST by a download or a take-back), its
  config, and the whole model or the two halves it was split into. The list and the clean-up ask the same question.
- FOLDERS NO VOICE WILL EVER BE READ FROM (2026-12-11), deleted as the service starts
  (InAppVoices.deleteRemovedFiles): a download the process died in (its config and up to 60 MB of model left behind,
  with no voice.json), or a folder a split was still writing into while the voice was deleted. Such a folder was
  listed nowhere - not on the Downloaded voices list, so no Delete could reach it - and was never removed. A voice
  being downloaded right now is never touched: the decision and the deletion are one step under filesLock, which a
  download takes to register itself before its first file.
- THE VOICE A LANGUAGE SPEAKS WITH (resolve): the variant it names when that voice is on the phone; else ("*Default",
  or a voice deleted since) the first voice of its language and country, then of its language. The scan's voice rows
  (rows) are one per language and country, "*Default" first and then each voice, as an engine's are.
- A VOICE OF SEVERAL SPEAKERS (owner, 2026-11-25: "sare voices") is one variant per speaker in the language's list:
  "<key>#<speaker id>" (a key has no "#"), and the speaker is what the model's sid input is given. speakerOf is the
  id a variant names, or -1 for the voice's own default.
- THE RECORDING OF ONE SPEAKER: rhasspy publishes one per speaker (samples/speaker_<id>.mp3), and the catalogue's
  recording of a voice of several speakers is its first speaker's; the others are that file's name with the speaker's
  id, which is how the publisher names them. A voice with one recording, or one speaker, plays it as it is.
- A VOICE'S NAME IN THE VOICE SETUP LIST: "rohan, Medium" instead of "hi_IN-rohan-medium", with the speaker's name
  after it when the variant names one; any other engine's variant is shown as it is.
- THE TEST BUTTON'S SENTENCE: Piper's own test sentences (its repository's etc/test_sentences/<language>.txt, the
  first sentence of each), shipped as the asset piper/test_sentences.tsv - the engine's own sample, as every other
  engine's Test reads its own (EngineSample). "" when there is none. Looked up by family, then by language, with
  Bokmål ("nb") answered by Norwegian's "no".

SERVICE SLICE O (2026-12-28): EasyVoiceTtsService.kt, which signal says the engine's client is gone. 1 comment block, 15
comment lines out, 2 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
the witness that replaced the deleted service-connection handler, and what of that handler was kept.

- A CLIENT THAT ANSWERS "NO CONNECTION" IS THE WITNESS, NOT OUR SERVICE CONNECTION (2026-12-24). The keep-alive binding
  was deleted that day because a SERVICE CONNECTION is the wrong witness: it is a fact about our own plumbing, and
  holding it kept a foreign process alive so the fact never changed (his 1217 log: the same binder before and after a
  release, because our startService kept the engine's service from ever being destroyed). The client's own answers are
  the right witness - getVoices and getLanguage answer null when its session is gone, and a speak that returns ERROR
  says so - and they are what TalkBack uses ("Bad TextToSpeech instance detected. Re-creating."). They cost nothing in
  lifecycle: nothing of ours is bound and nothing is started.
- WHAT IS KEPT FROM THE DELETED HANDLER IS ITS BODY, because the behaviour was right and only its witness was wrong: the
  cached voice describes a connection that is gone, so it is cleared; the wrapper stops being selectable; and the
  utterance it was holding is unblocked, with the chunk handed to another engine when one can take it. Never called
  from a ServiceConnection, and never a licence to retry in place: three failed clients for one engine is a wedged
  engine (FAILED_BUILDS_MAX, which is what bounds the release cycle now). The name is the one the deleted handler had,
  so the harness that proved its body still proves it; the witness in front of it is what changed.

FIFTY-THIRD SLICE (2026-12-26): the download's start in `PiperVoices.kt` - the state it records, the transport it
chooses, and what a failure says, 144 comment lines out, 72 in, no code line touched.
- WHAT THE MAPS CARRY. Progress is bytes received of the total, and whether every byte is here and the voice is being
  made ready to speak (its open check and, on a phone that never had it, eSpeak NG's data), which the screen says.
  `system` means the system downloader has it, so this map carries no percentage of its own: the app's notification
  reads the downloader's row while it runs, and the screen's row says "Downloading" rather than a second number that
  could disagree with it. failures is the last failure of a voice, as a string resource, until it is tried again.
- WHICH HALF OF THE SETUP FAILED (2026-12-24). piper_failed_setup is one sentence for six different things - a file that
  never arrived, one that arrived as the wrong bytes, a compiler that refused, a dictionary that compiled into something
  else, the build's own manifest, eSpeak NG itself - and the screen is right to say the same thing to a person about
  all of them. setupFailures is the record for everything that is not a person: a test says which half failed instead
  of "could not be set up", and nothing is written to a log to get it (PiperEngine.SetupFailure names each code).
- WHY A DOWNLOAD ENDED, AS A VALUE (2026-12-24, run 51619355590). On API 24 the voice download ended with NEITHER
  outcome: no failure recorded, never installed, and the test waited out its own twenty minutes with nothing to read -
  the same silence as build 1238, in a place the failures map does not cover. So the state the download path is
  actually in is written down as it goes, and the three ways it can end without a voice are told apart:
  DOWNLOAD_NO_CALLBACK (the downloader never called us at all - what API 24 looked like from the outside),
  DOWNLOAD_TERMINAL_STATUS (a row ended in a status that was not success) and DOWNLOAD_QUERY_EMPTY (a query that
  answered no row for our ids). The last two are different defects - the downloader gave up on the download, or it
  forgot it - and this is the only place that can say which one happened. Nothing here is logged; the test reads it.
- WHICH TRANSPORT A DOWNLOAD WENT TO (2026-12-24). "No state recorded" says the path never got as far as listening, and
  that is two different defects: the downloader never took the voice (so the in-place fetch ran, and stalled), or the
  download was never begun at all. DOWNLOAD_STARTING, DOWNLOAD_CLAIMED, DOWNLOAD_INPLACE and DOWNLOAD_WATCHING say
  which, and they are written at the points the transport is chosen rather than inside a branch that was reached - a
  value written inside a branch can only describe branches that were reached, which is the blindness being removed.
- ONE DOWNLOAD OF A VOICE AT A TIME, UNTIL IT HAS ENDED (2026-12-16). "A job that is still active" was the wrong test,
  because a cancelled download lives on until its read returns - and on a stalled network a second download of the same
  voice could then finish and be deleted by the first one's finally. A voice's job is now in the map from before it runs
  until its own finally removes it, and Cancel closes the connection.
- THE DOWNLOAD GOES THROUGH THE SYSTEM'S OWN DOWNLOADER (2026-12-24): it resumes, retries and finishes with our process
  dead. Its notification is NOT used - the owner's tap opened the phone's Downloads screen listing every voice - so both
  requests are VISIBILITY_HIDDEN and Easy Voice posts its own. Files land in staging and reach voices/<key>/ only once
  size and hash are the published ones. THE IN-PLACE FETCH IS NOT DEAD CODE: it serves a phone with no external files
  directory and a phone that cannot give twice the voice's size. MOBILE DATA IS ASKED, NOT REFUSED.
- THE CLAIM. A second tap while a download is in flight does nothing, and there is no window between the check and the
  take because taps arrive on the main thread. A claim left over from an earlier attempt in this process returns here
  and records DOWNLOAD_CLAIMED rather than nothing at all - one of the two silent returns this field exists to name,
  the other being the system route's DOWNLOAD_WATCHING. The claim is released wherever the download ends, whichever way
  it ends, and given back when nothing was enqueued and nothing was started, or the voice could never be tried again in
  this process.
- NO NETWORK, SAID AT ONCE (2026-12-24). Without it the first thing the app learns about being offline is the connect
  timeout, and it then says "Check the internet connection" - after making a blind user wait for an answer the platform
  could have given before the first byte. It is asked BEFORE the folder exists, so a download that never started leaves
  nothing behind for the clean-up to find.
- THE CONFIG FIRST: it is small, and it says whether the voice can be spoken here at all, before 60 MB are fetched for
  nothing.
- CANCEL, AND WHY THE SOCKET IS CLOSED. The job is cancelled first, then the connection: a fetch that registers its
  connection after the cancel read finds the job cancelled when it checks, right after registering; one that registered
  before is closed. The read's IOException is then the Cancel, not a failed download (if (!isActive) return). Android's
  HttpURLConnection is OkHttp's, whose disconnect() closes the raw socket (HttpEngine.cancel -> StreamAllocation.cancel
  -> RealConnection.cancel: "Close the raw socket so we don't end up doing synchronous I/O", read in AOSP
  external/okhttp), so a read blocked on it fails at once. It is done off the caller's thread - Cancel is a tap on the
  main thread, and an implementation may wait in disconnect (the desktop JDK's waits for the read) - and the connection
  closed is the one read here, never a later download's.
- ROOM FOR THE VOICE, ASKED BEFORE IT IS FETCHED (2026-12-16). A phone without the space downloaded for minutes and
  failed at the end with "The download failed. Check the internet connection" - the wrong advice, so a blind user tried
  again and again. Android's own pre-flight check is StorageManager's getAllocatableBytes (API 26: "best used as a
  pre-flight check, such as deciding if there is enough space to store an entire music album before you allocate
  space", read in AOSP), which counts the cache the system may clear, and allocateBytes, which clears it ("will cause
  the system to delete any cached files necessary to satisfy your request"). Below API 26, and when the volume cannot
  answer, the file system's usable space; no answer at all is no verdict, and the download goes on to meet the disk
  itself (noSpace).
- WHAT WENT WRONG, AS THREE DIFFERENT THINGS (2026-12-24). Every failure that was not damage or a full disk said "Check
  the internet connection" - a 404 from the host, a body the network cut in half, and a phone with no network at all
  included - so a blind user was told to check a connection that was fine, or to try again on one that was not there.
  Each carries its own line now (failureKey: damaged, status, partway, storage, network), and the offline one is decided
  before anything is fetched (online).
- WHETHER THE PHONE CAN REACH THE INTERNET (2026-12-24). ConnectivityManager answers with the network Android would use,
  and its capabilities say whether that network is validated: a Wi-Fi with no route, or a captive portal's sign-in page,
  is not online, and NET_CAPABILITY_VALIDATED is the platform's own answer to "does traffic actually leave this phone".
  No service and no network object is no verdict, so the download goes on to meet the network itself - the same rule
  roomFor follows for storage. The answer is pure, so the harness holds every case.
- A WRITE THAT FAILED FOR WANT OF SPACE: ENOSPC, wherever it is in the causes (Android's FileOutputStream throws an
  IOException caused by ErrnoException).
- DELETE ANSWERS THE CALLER (2026-12-24). The voice is unloaded first and its folder is deleted after any split of it in
  flight (PiperEngine.forget) - a split still writing its halves into the folder being deleted left tens of megabytes
  behind it - and the delete can fail, because the folder may not come off the phone. It used to answer nothing, so the
  screen said "Deleted" before either was known.
- THE METERED ASK. A request over 5 MB is asked about on a metered connection before it is made: setAllowedOverMetered
  (false) alone holds a request until Wi-Fi, which is not the same as asking, and a yes turns the flag back on for that
  request. The flag ("metered-asked", beside the other state this class keeps in root()) is set only after the ask, so a
  yes is not asked about twice and a no sets nothing - the next tap asks again, and nothing was used.
- BEST-EFFORT WORK. An Exception is swallowed, because the caller re-reads the state this tried to write (a marker, one
  voice's completion) and a failure costs a retry later, nothing else. A CancellationException is NOT swallowed: it is
  how a coroutine is told to stop, and swallowing it is a coroutine that keeps working after it was told to stop.
  runCatching was wrong here for exactly that reason - it catches Throwable - so the net is written out.

SERVICE SLICE N (2026-12-28): EasyVoiceTtsService.kt, the release. 5 comment blocks, 20 comment lines out, 8 in, no code
line touched: stripped of comments the file is identical to the tip. One behaviour - what releaseHeldEngine lets go of,
in what order, and what it tells the person when the engine stays dead.

- THE HOLD IS GONE, SO THE RELEASE IS THE CLIENT (2026-12-24, the research on the documented path). It used to drop
  three things: its client, the engine service we started, and our binding. The last two existed only because of the
  keep-alive, and the keep-alive is what made this release permanent - it started the engine's service again two
  seconds later and the system handed back the same binder, so the engine was never rebuilt (his 1217 log). Now there
  is nothing of ours to stop and nothing of ours to unbind, and the only thing that asks the system for an engine is a
  new client's constructor.
- THE ENGINE THAT IS SPEAKING IS RELEASED WHEN THE SENTENCE ENDS (2026-12-24, his "mTTSIndex refers null tts").
  Shutting a client while the utterance using it is still running left the utterance holding a null client a moment
  later. The release is remembered instead (releaseWanted), and endSynthesis performs it.
- AND THE WRAPPER NO LONGER HOLDS A CLIENT (2026-12-24). A shut client left at state 2 is a wrapper that claims to be
  ready and cannot speak: the language's next ask has to be the one that BUILDS the replacement, not a speak into a
  client we shut a moment ago.
- THE PERSON HEARS WHY (2026-12-24). The wedged mark used to be a log line and nothing else; the voice rows read it and
  say the engine has stopped answering, so its voices cannot be used right now, and the log line says the same thing to
  whoever reads the log he sends.
- THE TRUTH, IN THE LOG HE WILL READ (owner via main, 2026-12-24): a client cannot force another app's process to die,
  so when the engine keeps answering with nothing, something outside Easy Voice is keeping it alive. That is a fact
  about the engine, not a reason to stop asking for it: nothing refuses a rebuild any more (the guard went on
  2026-12-27), and this language is moved to another engine where one can take it.

FIFTY-FOURTH SLICE (2026-12-26): the downloader half of `PiperVoices.kt` - the rows it reads, the one finishing pass
and the app's own notification, 119 comment lines out, 63 in, no code line touched.
- A VOICE'S IDENTITY IN THE DOWNLOADER IS ITS TWO URLS, NOT AN ID. enqueue() returns an id, but a process death between
  the call and writing the id down loses it for good, and the catalogue in the APK already carries both URLs. So no
  request state is persisted at all: a finished download is found by asking the downloader for the row whose
  COLUMN_URI is this voice's own URL, and the file is read through ContentResolver.openInputStream on COLUMN_LOCAL_URI.
  DO NOT "SIMPLIFY" THAT BACK TO COLUMN_LOCAL_FILENAME: that column is deprecated at API 24, and it is the wrong
  question - a row's file can be a content:// the downloader owns rather than a path, so a filename is either empty or
  a path that stops being readable.
- downloaderRows, NOT rows. This class already has rows(ctx), the scan's voice rows (EngineFinder.ScanVoice), which
  callers outside this file use, and Kotlin does not disambiguate two functions on their return type, so the
  downloader's own row scan gets its own name. A downloader this process cannot read has no rows to offer, which the
  caller reads as "nothing finished", and the staged folder is left alone. A row that is still going, or waiting for a
  network, owns whatever is on disk and is left alone.
- THE ONE PLACE A DOWNLOAD IS FINISHED, and it runs on every process start: the androidx.startup initializer calls it
  (LangStore.SettingsPreload), so a phone where Easy Voice is not the default engine - no service, no screen - still
  installs a voice whose download finished while nothing of ours was running. The voices screen calls it too, which is
  only a shortcut for the open app. A staged folder is resolved from the downloader's own rows, never from a record of
  ours: both files must have a finished row behind them (promote, then the same finishInstall the coroutine fetch ends
  in); a folder with a live row is left alone; a folder with no finished row behind it is deleted, because it cannot be
  checked against anything.
- ONE AT A TIME, AND NOTHING DROPPED. A completion, a resume and a process start can arrive together, and two passes
  over the same staged files would promote the same voice twice. A call that finds a pass running is NOT dropped: its
  snapshot of the downloader's rows may predate whatever just happened, so the running pass is asked to go once more
  when it ends (reconcileAgain). That is why this is a repeat, not a longer lock - the second pass reads the rows again,
  and the event is never lost. An event that arrives as the last pass is ending is run at once, not lost in the gap.
- NOTHING OBSERVED COMPLETION (2026-12-24, build 1238). The downloader finished both files in three seconds and the app
  said nothing for twenty minutes: reconcile ran only at process start and on the voices screen's create, so a download
  that finished while the screen was open was found by nothing, and no failure was recorded either. The app now listens
  while it has something to listen for: a receiver registered when a voice is enqueued (or when a pass finds one still
  running), filtered to this app's own download ids, and removed as soon as the downloader has nothing of ours in
  flight - a receiver that outlives what it waits for is a leak with a battery cost. Registered at RUNTIME, not in the
  manifest, and that is the point: a manifest receiver for this broadcast would be created for the system's every
  download, in every process, whether or not this app is waiting for anything. A process killed mid-download is still
  covered without any receiver: the next process start's reconcile reads the rows by URL and finishes the voice with no
  broadcast at all, and a pass that finds a download still running registers for it.
- ONE PAIR OF REQUESTS PER VOICE AT A TIME (owner, 2026-12-24). download() had no in-flight guard, so a second tap while
  the first was still going called start() again and enqueued a SECOND pair - two notifications, and the model's tens of
  megabytes fetched twice, on mobile data. A screen reader user tapping twice is ordinary, not an edge case. The claim
  is taken once per voice and released wherever the download ends, whichever way it ends, which is the same shape as
  reconcile's guard: a claim held for exactly as long as the work.
- THE APP'S OWN NOTIFICATION (2026-12-24). The owner's complaint: while a voice downloaded, the only progress outside
  the voices screen was the system downloader's notification, whose tap opened the phone's Downloads screen and listed
  the voice there as if Easy Voice had saved a file into the user's Downloads folder. Nothing of ours was ever in that
  folder - the destination is app-specific staging (VoiceStaging) - but the notification is what a person sees. Both
  requests are hidden now and this is the notification: Easy Voice's own, on Easy Voice's own channel, one per voice,
  whose tap opens Easy Voice (VoiceDownloadNotice draws it; this file decides it).
- IT IS DRAWN FROM downloadsFlow AND NOWHERE ELSE. That map is already the one answer to "is this voice downloading, and
  how far", which the screen draws from, so the notification cannot disagree with the screen. A voice leaves that map
  on the last line of every way a download can end - installed, failed, cancelled, refused before it began - so a
  notification is cancelled by exactly one rule: its voice is no longer in the map. That is why the cancel cannot be
  forgotten on a path: there is no path here that cancels anything.
- THE LABEL AND THE START. The voice in words, the same words the list and the screen use ("Hindi, India, rohan,
  Medium"), recorded wherever a Voice is in hand, because a pass that resumes a download this process never started can
  run before the catalogue is on catalogFlow. The notice machinery starts from the two ways a download can begin
  (start) and from reconcile, once per process on this class's own scope; the first call clears what a killed process
  left in the shade, because a notification outlives the process that posted it and the next process cannot know which
  keys those were.
- A REAL NUMBER, NOT A SPINNER. DownloadManager keeps the count on its own row and broadcasts nothing while bytes
  arrive, so it is asked - once a second, only while a system download is in the map, and the ticker stops with the last
  one. Two requests are two rows, so the bytes are the sum of both. A downloader that will not answer is a number not
  shown, never a download that stopped. The percentage is rounded the way the screen rounds it, so the notification and
  the row say the same number rather than two numbers a few points apart.
- THE COMPLETION RECEIVER. It is registered EXPORTED because DownloadManager - a different process - sends the
  broadcast, and it is a protected broadcast, so only the system can send it. Only this app's own ids count: a download
  the user started elsewhere is not ours to reconcile. One file of a voice is not the voice - reconcile reads both rows
  and finishes it only when both are there. A process that started mid-download has no record of the ids, so a pass
  that finds rows still running registers for them. If no receiver can be registered, the download still finishes: the
  screen's resume and the next process start both reconcile, so the voice still installs.
- THE CATALOGUE FOR A PROCESS NO SCREEN HAS RUN IN (the initializer): the asset itself, read where its answer is needed
  rather than put on a flow and waited for.

SERVICE SLICE M (2026-12-28): EasyVoiceTtsService.kt, a negative setLanguage and the release that follows it. 1 comment
block, 69 comment lines out, 4 in, no code line touched: stripped of comments the file is identical to the tip. One
behaviour - what the number from setLanguage means, which failures are worth a release, and what the release lets go of.

- A NEGATIVE setLanguage IS NOT ALWAYS A DEAD CLIENT (2026-09-23, read from AOSP's TextToSpeech.setLanguage).
  AutoTTS's f0 answers every failure with a restore (m0 -> k0.h), and we copied that. But the number says which failure
  it was, and exactly one of them is something a restore can fix:
      -2  LANG_NOT_SUPPORTED  runAction's errorResult for setLanguage, i.e. the client is not connected -- or the
                              engine refused
      -1  LANG_MISSING_DATA   ONLY ever the engine's own isLanguageAvailable answer: setLanguage returns `result`
                              unchanged when it is below LANG_AVAILABLE, and every other exit in the method is
                              LANG_NOT_SUPPORTED
  So -1 means a LIVE engine, answering on a healthy connection, that has not downloaded that language's voice.
  Restoring it cannot bring the data back; what it does do is shut down the one client that engine has and bind a new
  one - cutting off whatever else that engine is saying (Hindi, while this was Gujarati on the same Google TTS) and
  paying a bind plus an init, for every attempt at that language, for as long as the process lived.
- DELIBERATE DEPARTURE: since 2026-09-23 a -2 from a client that is still connected to its own engine is kept too
  (see inside loadVoiceImpl); only a dead or re-bound client is restored.
- WHAT A SUCCESSFUL setLanguage DOES TO THE WRAPPER, IN ONE PLACE (seam 1, 2026-12-23). This was five copies of the
  same four statements, each with its own small difference; the five are one function now, and that part is proven and
  stays.
- THE EMPTY-VOICE-LIST TEST THAT WAS HERE IS GONE, AND WHY IT LEFT IS WRITTEN DOWN: it needed the client's whole voice
  list on the speaking path, which INVARIANT #32 forbids for a measured reason, and no window in the rig can reach the
  shape it was for. docs/jugaad.md J-56 carries the defect, the reason, and what a window would have to do to prove a
  fix. Code that cannot be proved does not ship on a guess.
- THE ONE READ OF AN ENGINE'S VOICE LIST ON THE SPEAKING PATH (G2, 2026-12-23). INVARIANT #32 forbids it there, and
  the rule is right for the per-utterance path: hundreds of Voice objects across a binder, on the path the first word
  waits on. This is the exception, and it is as small as the question it answers - a client that answered setLanguage
  SUCCESS and lists NOTHING is the owner's stale client, and at load time the list is the only evidence of it. It is
  allowlisted by name in tools/check/invariants.sh, and INVARIANTS.md says beside #32 why this one call is allowed.
  IT CAN FIRE ONCE PER CLIENT: voicesSeen is false only until a read sees voices, and a client that lists nothing is
  asked once per rebind, never once per utterance.
- LET GO OF WHAT WE HOLD (owner, 2026-12-24: "If I force-stop Easy Voice ... then it starts working ... it looks like
  Easy Voice is getting Google shut down"). Force-stopping us releases every handle we hold, and the engine comes back;
  that is the whole diagnosis. So when an engine answers with an EMPTY voice list - the engine saying "I have none",
  not a read that failed - we stop holding it: the client is shut down, the service we started is stopped, and our
  binding is released. The system then creates the engine fresh the next time anything needs it, which is what
  force-stop was doing for him by hand.
- THE INSTANCE THE RELEASE LET GO OF IS NOT REMEMBERED ANY MORE (2026-12-24), AND THE GUARD IS GONE (2026-12-27).
  `releasedInstance` was declared and read in exactly one place, restoreEngineMain, and nothing in the tree ever wrote
  it: the "is this the same service instance we let go of" question was never actually asked, because there was never
  anything to compare against. `releasedEngineRefusesRebuild` was meant to cover one hazard - a second
  release-and-rebuild cycle on an engine that has already ANSWERED, tearing down a connection that works - and could
  never cover it, because its only marker had no writer, so newClientAfterRelease was never set and the function
  returned false on every call; its `answered` clause, the correction written on 2026-12-24 to stop it refusing a cold
  engine, has therefore never run in a build. DELETED RATHER THAN RE-ARMED, deliberately: giving the marker a writer
  would re-arm a refusal path that produced the 21 refusals in his 1227 log, and whose replacement logic has never been
  exercised - trading a known bound for an unknown one. The reasoning the guard was added for still holds: a
  timing-based guard is not a guard, the engine is, not the clock.
- WHAT BOUNDS THE HAZARD NOW, and it is a bound, not a prevention: every release increments failedBuilds, at
  FAILED_BUILDS_MAX (3) the wrapper is marked `wedged` and EngineFinder.markUnavailable(WHY_WEDGED) makes its voices
  unusable, and the language moves to another engine. failedBuilds is cleared only by a sound. So a person can hear up
  to three torn sentences and then the move to another voice before it stops. That is the protection that actually
  exists, and it is what the guard's comment used to claim for itself.

FIFTY-FIFTH SLICE (2026-12-26): the rest of `PiperVoices.kt` - the system route's finish, the retry, the request, the
install and the sherpa take-back, 101 comment lines out, 67 in, no code line touched.
- THE ROW MUST SAY IT IS DOWNLOADING, NOT OFFER DOWNLOAD (owner, 2026-12-24). A download that was running before this
  process started is still in the downloader, but our map knew nothing about it, so the voices screen offered Download
  for a voice that was already arriving - and a tap there enqueued a second pair. The entry in downloadsFlow is what the
  screen reads for "downloading", so it is set when a pass finds a live row, and the claim is taken with it, so the
  guard covers the same window.
- NOTHING FINISHED IS SAID, NOT SILENT. A folder with no finished row behind it is deleted and the failure is recorded;
  silence here is what a person read as "still downloading" for twenty minutes on build 1238. WHY, BEFORE IT IS CLEANED
  UP (2026-12-24): a query that answered no row for our ids is a different fault from a row that ended in a terminal
  status which was not success - the downloader forgot the download, or it gave up on it.
- THE ROW ENDS HERE TOO (2026-12-24). A failed install returned without clearing the map entry, so a voice sat at
  "preparing" until the process restarted, and with a claim taken it would never be retryable at all. The failure
  itself is already on failuresFlow.
- A DOWNLOADED FILE THAT DOES NOT MATCH IS DOWNLOADED ONCE MORE. The downloader retries a dropped connection by itself,
  but it cannot verify bytes: a file whose size or hash is not the published one is deleted here, its row removed, and
  the request made again - once, so a source that serves a bad file is not hammered. The second failure is reported as
  a damaged download, and the retry is the same download carrying on, so the claim stays taken.
- THE REQUEST AND ITS VISIBILITY. The title and the description are what a row of the downloader's own bookkeeping says
  and what the notification WOULD say: the voice in words ("Hindi, India, rohan, Medium") and its size, no words of our
  own. BOTH OF A VOICE'S REQUESTS ARE HIDDEN, AND THAT IS THE OWNER'S RULING (2026-12-24): visibility is the
  downloader's notification and its entry in the phone's Downloads list, and nothing else - the bytes arrive, the row is
  finished and the local URI resolves exactly as before, which the API 34 engine run proves, where the config's request
  is hidden and both of the voice's rows finished SUCCESSFUL (build 1240's accessibility job). What it takes away is the
  announcement that opened Downloads instead of Easy Voice, and the list that made every voice look like a file in the
  user's Downloads folder, where none of them are, because the destination is app-specific storage.
- THE FALLBACK IS NOT DEAD CODE. enqueue() answers false when there is no external files directory or not twice the
  voice's size free (the download is promoted by a copy across volumes, so the staged file and the promoted one exist
  together), and the caller then fetches in place, which needs the space once. That fallback must not be deleted later.
- FROM "EVERY BYTE IS HERE" TO "INSTALLED": the same steps whichever transport brought the bytes, so a voice installed
  either way ends in the same state, and the marker is written last - only after the language's eSpeak data is on the
  phone. Whether ONNX Runtime can open the model at all is asked first, because a voice it refuses is not installed to
  fail at every word; opening it takes up to a second and asks nothing of the job, so a Cancel pressed meanwhile is
  honoured before the voice is marked installed.
- ESPEAK NG'S DATA for the voice's language, without which a voice of eSpeak phonemes cannot speak. Its language file
  and dictionary come from eSpeak NG's own repository and are checked here, so "Downloaded" is never said of a voice
  that cannot speak yet (PiperEngine.ensureLanguage). English comes with every language, because eSpeak speaks an
  English word inside another language only while English's dictionary is there. When it fails, the screen gets the
  same one sentence and the record gets the half that failed, with the number where there is one ("COMPILE:8";
  PiperEngine.Setup.label()).
- FETCH. One file, into "<name>.part", its size and hash checked against its source's, then renamed into place. The
  platform's DigestInputStream feeds the digest as the bytes pass (2026-12-11; a digest.update of our own did it in this
  loop), and the loop itself stays because it honours Cancel and reports the progress. FEWER BYTES THAN PUBLISHED IS
  THE CONNECTION (2026-12-16): the body ended early - the network dropped it - and "The downloaded file was damaged"
  sent the user looking at the file instead of the connection; more bytes than published, or the right size with the
  wrong hash, is a damaged file.
- HASHES. A file's hash is whatever its source publishes: MD5 (the two catalogs), SHA-256 (a single voice's model) or
  git's blob SHA-1 (a single voice's small config), which covers a header and then the content. hexDigest: the
  platform's DigestInputStream feeds the digest, Kotlin's copyTo reads the file through it into Okio's blackhole, and
  Okio's ByteString writes the hex (2026-12-11: a read loop and "%02x".format of our own did both).
- THE SHERPA-ONNX TAKE-BACK (2026-12-02). That build kept a Piper voice in files/sherpa/voices/<key>/: the model, its
  config and voice.json as here, and two things of its own - tokens.txt, and sherpa-onnx's metadata APPENDED to the
  model file (protobuf entries after the model's own bytes). So the first size_bytes of its model are the published
  model unchanged: each such voice is taken back - the model cut to its published size, it and the config checked by
  their published hashes exactly as a download is, then moved here with its entry - and is split for streaming at the
  service's start like any voice not yet split. A sherpa-onnx model of its own (its entry has a "sherpa" plan), a voice
  already here, or a file that does not check is left to be deleted with that folder (InAppVoices.deleteRemovedFiles).
  A DATED MIGRATION (J-42, 2026-12-23): it is not a feature and it has an end - retire it in the first build cut after
  2027-03-23 (three months from the decision), by which time every installation that could hold those folders has
  updated twice. The evidence for retiring it is the debug line below: if nothing has been adopted for months, the code
  is dead and the folders it reads are gone; if something is still adopted, the date moves with the reason written here
  rather than silently.
- changed(): the voices on the phone changed - read them again, and put them in the language list
  (EngineFinder.inAppVoicesChanged).

SERVICE SLICE L (2026-12-28): EasyVoiceTtsService.kt, the finisher tail. 1 comment block, 5 comment lines out, 2 in, no
code line touched: stripped of comments the file is identical to the tip. One behaviour - who answers the end of an
utterance the engine did not end.

- ONE FINISHER PER UTTERANCE, AND IT IS endSynthesis WHEN THE ENGINE ENDED THE SENTENCE (2026-12-27). The tail still
  answers every utterance that never reaches endSynthesis - stopped, engine gone, nothing spoken - because a
  deterministic silence would be worse than the race. What it must not do is overwrite the answer of a sentence that
  played. The mark is read AND CLEARED in the same block, so it cannot outlive its utterance, and a stale one cannot
  silence a later tail even if a callback instance were ever reused.

FIFTY-SIXTH SLICE (2026-12-26): the settings load and the write queue in LangStore.kt, 153 comment lines out, 60 in,
no code line touched.
- A VOICE WHOSE DOWNLOAD FINISHED IS INSTALLED HERE, not by a screen or the service (2026-12-24): this runs on every
  process start, whichever component started it, so a phone where Easy Voice is not the engine -- no bind, no service,
  no screen -- still installs it. Cheap when there is nothing staged: one directory listing. PiperVoices.reconcile
  does the rest on its own thread.
- The three fields the detector's language sets are built from. Writing any of them moves LangStore.listVersion, so
  the per-utterance push can tell "nothing changed" without walking the list (owner, 2026-10-01). A setter rather than
  a bump at each call site: the list is edited from the UI, the scan and the loaders, and a site that forgot would
  leave the detector on old sets. Only while the entry IS in LangStore.languages (`attached`). A rebuild fills a fresh
  list -- disabled from prefs, the engine from the stored voice -- before replaceAll swaps it in, and those writes
  bumped the version on every screen resume although replaceAll then found the content identical; replaceAll alone
  decides for an entry it brings in.
- THE SETTINGS AS THEY ARE NOW: DataStore's own snapshot (data.first()). The first call in a process reads the file;
  after that DataStore answers from memory. The app reads its settings once into the statics and the screens read on
  open, so this is never per utterance. A READ THAT FAILS IS HANDLED EXACTLY THE WAY THE LIBRARY SAYS, and nothing
  more. The DataStore guide: "DataStore reads data from a file, IOExceptions are thrown when an error occurs while
  reading data. You can handle these by using the catch() Flow operator ... and emitting emptyPreferences()" -- any
  other exception is rethrown. Without it the exception came out of this call, and the service's onCreate reads here
  first, so one failed read was a TTS service that could not start. (The read is not repeated: the guide does not, and
  the next process reads the file afresh.) AND WHILE IT RUNS ON DEFAULTS IT WRITES NOTHING (`readFailed`). The statics
  were loaded from those defaults; persisting them -- every onPause does -- would put defaults over the user's real
  settings the moment the file can be read again. So a process that once could not read keeps its hands off the file;
  the next process reads it afresh.
- READ AHEAD, OFF THE MAIN THREAD (2026-10-08): the guide's own advice for code that reads DataStore synchronously --
  start the read early and asynchronously, so the blocking read later is answered from memory. SettingsPreload (an
  androidx.startup Initializer) calls this as the process starts, before the TTS service's onCreate or the first
  screen, so opening the file and loading DataStore's and protobuf's classes overlap with the rest of the start
  instead of waiting on the main thread. A failure here is ignored: the synchronous read that follows meets it again
  and handles it as above. THE SAVED SCAN COMES BACK WITH IT (owner, 2026-11-19: "Ram mein le jaane layak"): the last
  scan's result -- engines, voice rows and every engine's voices -- is read from the same file here, off the main
  thread (EngineFinder.readMemory), and applied on the main thread (EngineFinder.applyMemory), so the screens and the
  speaking path have it before anything reads an engine. See ScanMemory, and ensureLoaded for the screen that opens
  before the apply has run.
- THE ANNOUNCEMENTS CHANNEL, BEFORE THE FIRST ANNOUNCEMENT (2026-12-24): on this same background thread, so a process
  start pays nothing for it, and so the channel is in system Settings from the first run rather than from the
  developer's first message. See Announcements.ensureChannel.
- THE DOWNLOAD CHANNEL, FOR THE SAME REASON (2026-12-24): a voice's progress is announced on Easy Voice's own channel
  now, not the downloader's (see VoiceDownloadNotice), and a channel first created by a notification keeps whatever
  importance it was first created with. Made here, on the same background thread, so it is in the phone's Settings
  before the first download.
- THE ONE MOVE, IN THE ORDER IT HAS TO HAPPEN (2026-12-25). A phone that ran an earlier build has the scan inside the
  settings file. Read it there, write it to the scan's own file, and only THEN remove it from the settings file: the
  removal is the one write that still pays the whole ~49 KB, and doing it before the copy lands would lose the scan
  outright. It is a plain suspend function over two DataStores so tools/verify/scanblob can drive this exact body
  against two real files. A DOWNGRADE FINDS NOTHING and rescans on first start: a slower first open, and the engine's
  default voice until the scan lands. Accepted, and written here so it is not rediscovered.
- The scan's result as ScanMemory writes it; queued like every write, and WRITTEN ON THE QUEUE (owner, 2026-11-20: "jo
  bhi item mili hai sabhi fix kar do"): the whole scan as JSON -- every voice of every engine, ~49 KB for 550 voices
  -- and its comparison with the last text saved were built on the main thread at every scan. `build` runs on the
  queue's own thread and answers the text to save, or null for "nothing changed".
- EVERY WRITE GOES THROUGH ONE QUEUE, so the file sees them in the order the app made them (DataStore's edit {} is
  atomic per call; the queue orders the calls). write() waits for its edit to reach the disk -- the screens' onPause
  and the scan, where the next thing may be the process going away; writeLater() does not -- the speaking path and a
  switch tap. A failed write is logged, never thrown into the caller.
- A WRITE THAT WILL NOT HAPPEN IS SAID OUT LOUD, ONCE (2026-12-24). The refusal is right - a process that could not
  read the settings file must not overwrite it - but it was silent to the person: the screen had already moved the
  switch and the write was dropped, so the change was heard to take and was gone after a restart. Once per process,
  because every later tap is refused for the same reason.
- E0() reads language_0 upward and stops at the FIRST empty key. There is no cap and no tolerance for a gap, and three
  things that were here instead are gone, because none of them is AutoTTS's and two were doing real damage: while
  (index < 64)   -- a device with more than 64 scanned languages lost every one past the 64th. The service reads this
  list, so engineFor, n.n() and the detect sets all missed them, and the next persistLanguages wrote the truncated
  list back. emptyRun < 8         -- reading past the terminator to tolerate a gap that persistLanguages never leaves.
  When the list SHRANK the stale keys of the longer one were still there, and this read them back in. two "keep the
  previous state" early returns -- e0 always clears and replaces, even with nothing parsed.
- THE ONE WAY THE LIST IS EVER REPLACED (2026-09-10): the list is BUILT outside the monitor and only the swap is
  inside it, so `languages` stays the leaf lock every order recorded in this project depends on; a bare
  clear()+addAll() tore the readers' walk with IndexOutOfBoundsException inside a binder call. Why, and AutoTTS's
  shape: docs/CODE_NOTES.md, "the lock on the language list".
- ONLY WHEN WHAT THE VERSION GUARDS ACTUALLY CHANGED (owner, 2026-10-01). Every screen resume rebuilds the list from
  the same scan, and bumping anyway threw away the service's detect sets and its onGetVoices list for nothing.
  Everything keyed on the version is derived from iso3, the engine package(s) and disabled, in list order -- exactly
  what sameDerivedContent compares.
- THE LANGUAGE LIST IS BUILT WHEN WHAT IT IS BUILT FROM CHANGES, NOT PER SCREEN (owner, 2026-11-20). ONE list in
  memory, filtered by the screens that show fewer; rebuilt only when an input changes (the scan object, the mode, the
  mode's languages, Google mode's engine, the phone's language), after a WAITING save. The inputs and what the
  per-screen rebuild cost: CODE_NOTES, "the list is built from its inputs".
- Nothing to build from yet: no scan has been applied or restored in this process (a screen brought back straight
  after the process was ended, before the saved scan is read). The list loaded from the stored copy stays, and nothing
  is written -- a rebuild here would be an empty list saved over the stored one.
- Told every time, as every rebuild told it: a language selected or disabled since (Languages screen, the
  configuration menu) changes the detector's hints, and they reach the native core only here (s0(), see
  pushLanguageSets). An unchanged set of hints costs no call. The scan's own rebuild is told here too, which is
  AutoTTS's shape (it pushes in the same block as its post-scan rebuild, NewSettingsActivity:483); the scan therefore
  no longer pushes a second time after calling this.
- What the System voice configuration tab and Voice setup show, in list order: the selected languages (Google mode:
  those the built-in engine speaks); in Dual languages mode the two it reads, English and the dual language. The index
  a row has here is the `lang_index` Voice setup is opened with. One definition for the labels, the engines and the
  entries, where three walks used to repeat it. Mode 0 ("none") is not reachable from the screens; it keeps what its
  enabled-only list gave.
- THE LANGUAGE LIST, INDEXED IN MEMORY (owner, 2026-11-19: "Ram mein le jaane layak ... application ko aur fast").
  Every lookup -- a language's engine, locale, variant and sliders, whether a language is available, the voice a load
  wants -- walked the whole list under its monitor, several times per utterance and two or three times per
  screen-reader language change. Now each is a map read: the entries of every language code in list order, the first
  position of every code, and the entries set up on every engine. Built under the same monitor the first time a lookup
  needs it after the list was replaced (replaceAll drops it) or a code, engine or disabled flag was written
  (listVersion moves; the version is read BEFORE building, so a write during the build only costs one more build).
  Every other field -- sliders, locale, variant -- is read from the entry itself, as the walks read it, so an edit is
  seen at once. Each lookup keeps its own rule (the first entry of the code, or the first with a usable engine);
  tools/verify/langstore checks every one against the walks it replaced.

SERVICE SLICE K (2026-12-28): EasyVoiceTtsService.kt, the keep-alive. 3 comment blocks, 23 comment lines out, 4 in, no
code line touched: stripped of comments the file is identical to the tip. One behaviour - the tail that holds the
client's utterance open, and the silence it no longer feeds.

- NO TIMING IN THE KEEP-ALIVE (owner, 2026-12-23: "timing wala jo hai wo nahi rehna chahiye, timing se delay aata hai,
  mujhe delay nahi chahiye aur kaam sahi chahiye"). It used to feed 32 bytes of silence every 100 ms to keep the
  client's utterance open, and it is gone: nothing in the framework needs it. Read at android-14.0.0_r1 and at main
  (frameworks/base, core/java/android/speech/tts), PlaybackSynthesisCallback.audioAvailable answers non-SUCCESS only
  when the queue item is gone (`mItem == null`) or the utterance was stopped (`mStatusCode != SUCCESS`) -
  there is no "you have not fed me recently" condition and no timer - and SynthesisPlaybackQueueItem's playback thread
  waits on mReadReady while its list is empty and `!mStopped && !mDone` with no timeout. mDone is set by done()
  alone, so an utterance ends when the service says so or the client stops it: an event, never a silence.
- SO THE KEEP-ALIVE HOLDS THE UTTERANCE THE WAY THE PATH BESIDE IT ALREADY DOES - woken by the utterance listener, by
  onStop and by onEngineProcessGone - and nothing is polled, paced or delayed: one fewer thread waking ten times a
  second for the length of every utterance, no queue of silence in front of the first word, and the buffer and the
  write path untouched. The conditions on its start() are in "Only the keep-alive starts the callback" above.
- THE LOG LINE IS AUTOTTS'S OWN, SPELLED "Keep-live" AND NOT "Keep-alive": it is emitted immediately before
  k0(callback), at the same point AutoTTS emits it. The wait itself is byte for byte AutoTtsService:2165.

FIFTY-SEVENTH SLICE (2026-12-26): the list, the names and the settings loaders in LangStore.kt, 144 comment lines out,
72 in, no code line touched.
- THE DISK WRITE HAPPENS OUTSIDE THE LIST MONITOR (owner, 2026-10-01). `languages` is the leaf lock the service's
  binder and synthesis threads take on every utterance (engineFor, voiceParamsFor, onGetVoices), and edit(commit =
  true) is a SYNCHRONOUS write to flash. Holding the monitor across it made the next utterance wait for the settings
  screen's onPause write. The values are copied under the monitor and written after it, in the same order, so the file
  is byte for byte what it was (tools/verify/persist/run.sh).
- `later`: a tap or a screen opening, where nothing reads these keys back before the next waiting write -- and every
  write goes through the one queue, so that write (the screen's onPause, a rebuild's own persist) runs after this one
  has (owner, 2026-11-11: "language setting mein bhi thodi si speed nahin hai"). A waiting write is a whole-file
  rewrite and an fsync on the main thread: 2.7 ms median, 8.4 ms p90 for one changed flag on a desktop with the real
  DataStore 1.3.0 (a phone's flash is slower), on every tick of the Languages list. NO LIST IN THIS PROCESS, NOTHING
  TO WRITE (2026-12-16). Only the service loads the stored list (loadLanguages) and only a screen with a scan known
  builds one (ensureList); a process a SCREEN started holds an empty list until then. Writing it made language_0 the
  terminator: the main screen left while no scan was known yet (no saved scan, the scanning page showing), or a screen
  brought back straight after the process ended, emptied the stored list, and the next service start had no language
  at all -- every utterance silent until a scan rebuilt it. Measured by a round-trip test: 20 of 20 such restarts lost
  all 12 languages; 0 with this guard. The engine and voice lists have had the same guard since 2026-09-23
  (enginesToWrite).
- Everything "set up" means for one language, undone: the chosen voice, the variant and the three sliders, in memory
  AND in prefs. The stored keys have to be removed rather than just blanked, because rebuildFromScan reads them
  straight back in.
- SORTED BY THE COLLATOR'S OWN KEYS (owner, 2026-11-19: "manual code likhane ki jarurat nahin hai ... library ke hisab
  se"). Each name used to be folded by hand first -- NFD, then every combining mark (\p{M}) removed -- and the folds
  compared with the Collator. A Collator already compares accents and case only where the base letters tie, so for
  English, French, Spanish, German, Arabic, Japanese and Chinese names the fold changed nothing (measured with ICU4J
  79.1, the library behind Android's own Collator: 0 of 184 language names moved). Everywhere else it was wrong: \p{M}
  includes the Indic vowel signs and the virama, so Hindi, Gujarati, Marathi, Bengali, Tamil and Telugu names were
  sorted as if their matras were not there (117 to 126 of 184 names out of place), and it turned Russian й into и and
  Swedish ä/ö, Polish ó and Turkish İ into the letters those languages sort them apart from (4 to 26 names each, Urdu
  too). A CollationKey is the library's own way to compare each name once, which is what the 2026-10-01 fold-once
  change did by hand; the sort is stable, as before (tools/verify/sortkeys/run.sh).
- Three-letter code -> the platform's own two-letter code for it (Locale.getISOLanguages), so a language's row has one
  name whichever engine spelled it: zho -> zh, deu -> de, nob -> nb. A code with no two-letter form (fil, yue, haw
  ...) is not in it.
- A LANGUAGE'S AND A COUNTRY'S NAME IN THE PHONE'S LANGUAGE, AS A LIST OR A MENU SHOWS IT (owner, 2026-11-20): ICU's
  LocaleDisplayNames with CAPITALIZATION_FOR_UI_LIST_OR_MENU over getDisplayLanguage, one per phone language, and
  libcore's answers for what is not a name. Measured over 305 codes in 906 languages: docs/CODE_NOTES.md, "names as a
  list shows them".
- A LANGUAGE'S NAMES, KEPT IN MEMORY PER PHONE LANGUAGE (owner, 2026-11-19: "Ram mein le jaane layak ... application
  ko aur fast"). What a list needs of a voice's language -- the voice's own display name, its three-letter code, and
  the name the language's row shows -- depends only on the locale's language subtag and on the phone's language. Every
  rebuild (each open of the Configuration tab, the Languages screen and Voice setup) and every scan asked the locale
  data for them again: two display names and a code per language, some 150 languages. Now each subtag is worked out
  once for the phone's language and kept for the process; when the phone's language changes (it changes every name),
  the table starts afresh. getDisplayLanguage() names in the DISPLAY category's default locale, so that is the key
  (tools/verify/rebuild runs under four default locales).
- ONE ROW PER LANGUAGE (owner, 2026-11-04), keyed by the three-letter code and not by the display name: seenNames,
  builtIso3 and firstByIso3 below are that decision, and the names come from languageNames once per language. Why one
  code used to split into several rows, and the per-voice work this removed: docs/CODE_NOTES.md, "one row per
  language".
- Default TRUE = start cleared. AutoTTS defaults this to false, so every scanned language arrived ticked and the
  Languages screen opened with all ~137 boxes checked; the user asked for the opposite. The line below already
  re-enables whatever the mode actually requires -- autoLang for auto/google, dualLang + "eng" for dual, mixLatin +
  mixNonLatin for mix/multilingual -- so the default language stays ticked and nothing else does. Only applies where
  the key has never been written: an install that already has choices saved keeps them. "Clear all" produces
- WHAT STARTS ON, IN ONE PLACE: what the reading mode requires, and - on a phone that has never been set up - the
  device's own languages, which are the only choice such a phone has made and the only way a client that binds before
  any screen opens gets served. The second half runs ONCE per phone (the mark below is written with the flags), so a
  person who later turns every language off keeps them off and nothing is resurrected.
- 5.7.7.26 wraps every c3.n accessor that walks the language list in synchronized (c) -- eleven methods, all reads and
  persists. The writes live outside c3.n and stay unguarded there, so they stay unguarded here too. Kotlin monitors
  are reentrant, so nesting these costs nothing.
- The three-letter codes of every language whose row is not disabled, in list order: what this engine offers Android
  (onGetVoices, CheckVoiceData). It took an engine filter and could build "Name (code)" labels; every caller passed
  neither (owner, 2026-11-20: nothing unused kept).
- ANSWERED FROM THE FILE WHEN NOTHING IS LOADED YET (2026-11-21, for CheckVoiceData). Android's TTS settings, or any
  app, may ask which languages Easy Voice speaks in a process where neither the service nor a screen has loaded the
  list -- and it was told "none". The file is read, not loaded: the list in memory is the service's and the screens'
  to fill.
- A QUESTION THAT COULD NOT BE ANSWERED IS NOT AN ANSWER (J-51, 2026-12-23). This used to fall back to mode 0 whenever
  the engine field was empty, and modeInt is what putMode/persistAll write back to the file -- so one refused
  package-manager query moved the user off the mode he chose, for good, with nothing said. The field is empty for two
  reasons and only one of them is an answer: * the query WAS answered and this phone has no other engine
  (builtInEngineKnown) -- mode 3 has nothing to speak with, and 0 is the mode it has always fallen to; * the query
  could not be asked at all -- the mode stays 3, because nothing has been learned. attach() asks again on the next
  screen, on the service's own start and on every package change, and until one answers, an empty built-in engine
  means "no forced engine": the utterance is spoken with the engine its language loaded, the path Auto takes, rather
  than not at all.
- Load the statics ONLY if this process has never loaded them: the guard is autoLang, "" only before anything loaded,
  so a screen restored into a new process cannot write its defaults over the user's settings, and a live edit is never
  reloaded over. THE ONE LOAD, FOR EVERYONE (owner, 2026-11-19): every screen and the service come through here, and
  only the first one reads. Why that field, and the silent wipe it prevents: CODE_NOTES, "the one settings load".
- A SCREEN BROUGHT BACK STRAIGHT INTO A NEW PROCESS SHOWS WHAT WAS SAVED (2026-12-16, INVARIANTS #53): it waits for
  this process's scan read and applies it before it builds a list (1), and with no scan at all it names the codes the
  file holds (2). What each screen showed without this: CODE_NOTES, "a screen in a new process".
- "Disable advanced language detection" arrives OFF (owner, 2026-09-02: "already by default off hona chahie, hamare
  mein on rahata hai") -- the `?: false` loadFlags reads it with. This is a DELIBERATE DEPARTURE: AutoTTS's own
  default is ON (c3/n.java: getBoolean( "disable_advanced_detection", true)). Do not "restore" it to true. What the
  flag actually gates, read from the native window detector: with it ON, detectWindowOrSpans (detectWindowed) takes
  the detector's first reliable answer and stops -- no check that the language is one the user enabled, and no
  script-family fallback. With it OFF, the answer must be in the enabled set, and if it is not, a.e(cp, n.f) resolves
  the window by its script instead. So ON is the CRUDER path, and it can route a span to a language the user never
  ticked. BACKUP TTS IS A PER-LANGUAGE SETTING (owner, 2026-10-06: "backup TTS ka option ... voice wali activity ...
  jahan per ham voice select karte hain ... us language ke liye"). The set of iso3 codes it is on for, kept as one
  comma-separated key and read into EasyVoiceTtsService.backupLangs, the static every reader uses (the
  settings-live-in-statics rule). Nothing stored means off for every language.

SERVICE SLICE J (2026-12-28): EasyVoiceTtsService.kt, the bounded first wait. 3 comment blocks, 23 comment lines out, 6
in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - the hold the first
utterance of a fresh install does before it is spoken, and what it does not hold for.

- THE FIRST UTTERANCE WAITS FOR THE ENGINE IT IS MEANT FOR, BOUNDED (2026-12-26, piper run#67). On a fresh install the
  first client can arrive before any engine has been attached, and both existing waits are blind to exactly that shape:
  awaitEngineSettled waits only while a wrapper for the package is in the pool (no wrapper, no wait) and
  awaitEngineStarting returns when nothing is starting. So the utterance went on with an empty pool and ended with the
  tail's -3, which says "the synthesis produced nothing" when the truth is "nothing was attached yet". Held here, where
  the engine for this utterance is known, and bounded by the same RESTORE_INIT_BOUND_MS every engine start already
  gets. It waits for NOTHING when the language has no engine at all: that is the -9 family, and it must answer at once
  rather than wait for an engine that will not come.
- THE WAIT ITSELF IS INLINE, AND THE NUMBER IS WRITTEN OUT (30000L) because this function is lifted into a JVM harness
  that carries none of this file's constants: 30000L is RESTORE_INIT_BOUND_MS. It polls under syncLock.wait(50), which
  engineSettled() notifies, so a client that arrives wakes it immediately instead of at the next tick.
- THE CONDITION IS "NOTHING ATTACHED AT ALL", NOT "NOT THIS PACKAGE" (2026-12-26; the first version was the second one).
  A named package that is missing is an ordinary -4 through the engine lookup below, and holding every such utterance
  for the full bound would put 30 s in front of a fault the next line already reports. What has no other path is the
  fresh install, where the pool is empty and the utterance ended with -3 instead.
- AN ENGINE THAT ARRIVED INSIDE THE BOUND HAS TO BE PICKED UP, NOT JUST WAITED FOR (2026-12-26, patch 301 case B). The
  language was loaded BEFORE this hold, with the pool empty, so that load left engineIndex at -1 and voiceLoadFailed
  set - and the engine lookup answers null for every chunk while engineIndex is negative, so waiting alone only delays
  the same -4 by the length of the scan. The load is redone here, once, only when it failed and an engine is now
  attached. No log line here on purpose: the exit line already names the branch it took, and a note the harness has to
  tolerate is a note nobody asked for.
- A TIMEOUT IS AN ENGINE FAULT, NEVER SILENCE AND NEVER -3: the client is told -4 and the utterance ends here. (That
  line was already one line and stays untouched.)

FIFTY-EIGHTH SLICE (2026-12-26): the rest of LangStore.kt: the per-app keys, the list writers and the one ON path, 170
comment lines out, 95 in, no code line touched.
- ANNOUNCEMENTS FROM THE DEVELOPER (owner, 2026-12-16; Announcements.kt). The switch (on by default) is a static like
  every other setting and is also written at once, because an arriving announcement may start a process that loaded no
  settings; "applied" is what the topic was last brought to ("on", "off", or "" when nothing was applied yet), "asked"
  that the notification permission was asked once, "installation" the Firebase installation id.
- THE NEW DEFAULT HAS TO REACH A PHONE THAT ALREADY HAS A false (2026-12-25, bug 3). putFlags writes show_notification
  on every persist, so any phone that has ever left a screen holds an explicit false written by the OLD default - and
  `?: notificationDefaultOn()` never applies to it. On Android 17 that phone runs no foreground service and the
  inbuilt voices stay silenced until someone finds the switch. The switch now records that the USER chose
  (NOTIFICATION_CHOSEN_KEY), so a stored false without that marker is the old default rather than a decision, and the
  new default applies once. A phone whose owner actually turned it off carries the marker and keeps their choice.
- "Use dedicated engines" is loaded HERE, with every other setting, once per process (2026-12-16). It was read only by
  the service's voice-list loader, and only when that list was still empty -- so a process a screen started (Easy
  Voice not the phone's TTS, or the service not started yet) showed the switch OFF on Voice setup, and the first save
  -- leaving any screen, the scan's publish -- wrote false over the stored true (putVoiceList writes it). A round-trip
  test lost it in 10 of 20 such restarts; 0 now. AutoTTS reads it in its service only too (AutoTtsService:1421) and
  carries the same hole.
- Loaded ONCE per process. Every change goes to the static and the file together (the functions below), so the static
  is never older than the file; reading the file again -- MainActivity and the service both call here -- could only
  put an older copy over a newer one, or replace the objects a voice screen is editing.
- PER-APP VOICE (owner, 2026-11-10): each chosen app keeps its OWN list of languages and each of those its own voice,
  the same fields the main voice screen sets. While the app is in front, a language set up for it is read with the
  app's voice; everything else uses the main setup unchanged. THE KEYS, AND NOWHERE ELSE (INVARIANTS #4b):
  per_app_voice, per_app_list, app_<pkg>_langs, app_<pkg>_<iso3> = "<engine>#<locale>", and its _variant, _speed,
  _volume, _pitch, _backup. An app or language taken off a list keeps its keys, so ticking it again brings its voices
  back; only Delete configuration removes them. A LANGUAGE TICKED FOR AN APP STARTS WITH NOTHING OF ITS OWN (owner,
  2026-11-11): no voice, *Default variant, every slider at 100 - the copy of the main setup is gone from the writer.
  Its Add language and voice screens are the MAIN ones (owner, 2026-11-10), and a language ticked only for an app is
  recognised while that app is in front. The three passes and their owners' words: CODE_NOTES, "per-app voice".
  ========================================================================== One language's voice inside one app.
  Mutable like LangEntry, because the voice screen moves the sliders live and Test must hear them; @Volatile because
  the speaking path reads it with no lock.
- The app's languages, exactly as listed (its own Add language screen). A language new to the app starts with nothing
  of the app's own (no voice, *Default, sliders at 100); one ticked again gets back what was set for it in this app
  before -- its keys survive unticking -- never the main setup.
- What the voice screen set, to the file. Read from the object the static holds NOW, so it is always the one the
  speaking path reads. `later`: queued, not waited for -- the speaking path's Backup TTS writes this way, as
  setUpAlternative writes the main setup.
- An app and everything set up for it, gone: off the list, and every key it has -- its language list and the voice of
  every language it ever had, ticked now or not. Matched by those exact shapes, so another app whose package merely
  starts the same way ("com.x" and "com.x_y") is untouched. THE SHAPES ARE A LIST, ONE LINE EACH (2026-12-23). The
  first one-voice-per-app design's six keys (app_<pkg>_engine, _locale, _variant, _speed, _volume, _pitch) were
  retired on 2026-11-10 and are no longer matched: nothing has written them since, and an install that still holds
  them keeps three unused strings rather than losing a setting it can reach. A new shape is one line here. "[a-z]{3}"
  is the language code as the settings key it: three letters, which is what every stored row and every engine uses
  (IsoCodes.toIso3). A key whose code is any other length is not one this app wrote.
- NO SCAN IN THIS PROCESS, NOTHING TO WRITE (2026-09-23). lastScanEngines is filled only by a finished scan, and four
  screens persist in onPause without scanning -- Voice setup, Mode settings and Languages when Android restores the
  process straight onto them, and the main screen when it is left before its scan ends. Writing then put "end" at
  engine_0 and handed the running service an EMPTY engine list, so the next service start bound only the device
  language's engine and every other engine -- Google on the owner's phone -- was never bound again. persistVoiceList
  has always had this guard; this is the same one.
- ONE READER FOR A LIST STORED AS NUMBERED KEYS (2026-12-23). The engine list and the voice list are stored the way
  AutoTTS stored them - engine_0..n-1 with engine_n = "end", voice_0..n-1 with voice_n = "" - and four places parsed
  that shape by hand: two for the engines (the service's startup list and EngineFinder's "everything we know"), two
  for the voices (the service's list and the scan's keep-the-failed-engine's-voices step). Each had its own stop rule,
  none had a bound, and one wrapped the loop in a catch that could only ever hide a mistake. This is the one parser.
  It stops on a missing key or on the terminator (an empty value stops it too, so the voice list needs no separate
  rule), and it never reads past `limit` entries, so a corrupt or hand-edited file cannot make a startup path loop.
  The stored shape itself does not change: the keys are shared with every saved installation.
- ONE COMMIT FOR ALL ROWS (owner, 2026-10-01). This was one synchronous disk write PER ROW -- dozens on a language
  with many voices, on the main thread, on every Previous/Next. The only read below (the language's own key) happens
  at index 0, before any write, so collecting the puts and committing once leaves the same file. THE STORED COPY IS
  READ ONLY FOR THAT QUESTION, AND ONLY WHEN NO VOICE WAS PICKED (owner, 2026-11-20): a pick writes the key whatever
  is stored, so the read is skipped then.
- THE LANGUAGE'S OWN KEY IS WRITTEN ONLY ON A CHOICE (2026-09-23). This ran on every persist -- every onPause, every
  Previous/Next -- so merely opening Voice setup wrote whatever row happened to be first over the configuration: in
  Google mode the rows are Google's alone, so a language set up on any other engine was rewritten to Google; with
  Google unread, the other way round. Now it is written when the user picked a voice here, or when nothing was stored
  yet (the first-use default AutoTTS relies on). The order weight (the row's key -> its index) is still written every
  time; it only sorts the list.
- What the screens hold, to the file, in one write -- WITHOUT Voice setup's rows, and so with no read of the stored
  copy. VOICE SETUP'S ROWS ARE WRITTEN BY VOICE SETUP ALONE (owner, 2026-11-20: "prasist all yah Baki Kyon Rakha").
  currentVoiceRows describes the language last open on that screen and stays in memory after the screen is gone, and
  this function used to write them on every call -- leaving the main screen, Languages and Mode settings, and the
  scan's publish. So that language's voice was written again over any change made since: a "Delete configuration" made
  after visiting the language came back at the next start (nothing stored -> the first-use default wrote row 0 again),
  and, after a pick, a move by Invert TTS or by the scan (an uninstalled engine) was put back. The stored copy was
  read on every call only for that rows' question. tools/verify/persist/run.sh, "after a visit".
- ONE COMMIT, NOT SEVEN (owner, 2026-10-01). Every onPause, and every Previous/Next on Voice setup, made seven
  synchronous disk writes on the main thread, one per part. The parts write disjoint keys in the same order into one
  editor, and the one read among them (putVoiceRows's own key) is of a key none of the parts before it writes -- so
  the file is the one the seven commits left (tools/verify/persist/run.sh).
- QUEUED, NOT WAITED FOR (owner, 2026-11-20). Memory is the truth since the settings are read once per process; this
  is its copy on disk. Every leave of four screens and every Previous/Next on Voice setup used to stand the main
  thread still until the file was written (measured with DataStore 1.3.0: 1.0-1.5 ms with nothing changed, ~2.4 ms
  with one value). The queue is one write at a time and in order, so nothing that reads the stored copy afterwards
  (ensureList's rebuild, the scan's) reads it before this has landed. Stated: a process killed within milliseconds of
  leaving a screen can lose that last change; the file itself is never torn (DataStore writes a temporary file and
  renames it).
- A content-equal list keeps the OBJECT the service already holds (owner, 2026-10-01). The service caches its parsed
  voice list by identity (voiceEntries), so handing it a fresh but equal ArrayList on every onPause made the next
  language switch re-split hundreds of entries.
- ONE PLACE THAT TURNS A LANGUAGE BACK ON (2026-12-24). "A language is off" had TWO carriers: `disabled`, which the
  Languages screen and the Home screen write, and the "Disable" sentinel in `enginePkg`, which the voice setup
  screen's Disable row writes (VoiceRows). Every path that turned a language ON cleared `disabled` and nothing else -
  so a language switched off from that row and then switched on anywhere else kept enginePkg = "Disable", and every
  consumer returns early on that string (EasyVoiceTtsService 132, 1908, 4015, 4831), so it never spoke again. One
  fact, one place: every ON path calls this, so a fourth ON path added later cannot forget the sentinel, which is the
  failure mode that produced the bug.
- The engine of a language: the FIRST entry with that code -- "Disable" when it is disabled -- or "" when there is
  none; the built-in engine in Google mode. The header and the answer are logged; the walk that also logged every
  language before the match is gone with the walk.
- The three one-at-a-time slider accessors that stood here (speedFor, volumeFor, pitchFor) are gone (2026-12-25):
  nothing called them, and voiceParamsFor below is the only reader of the sliders -- one lock for all three.
  onIsLanguageAvailable / onIsValidVoiceName's question: an entry with that code that is not disabled.
- What one language load needs, under ONE lock (owner, 2026-10-06: "double double ... ek hi bar mein"): available  =
  isAvailable(raw) rawEngine  = engineFor(raw, modeInt) locale / engine / variant = voiceTargetFor(lang, modeInt)
  `raw` is the code as the caller passed it, `lang` its iso3; they are usually the same string.
- The voice a language loads with. Each part keeps its own rule: the engine is the FIRST entry with that iso3
  ("Disable" if it is disabled), while locale and variant come from the first entry that also has a usable engine.
  Order: locale, engine, variant.

SERVICE SLICE I (2026-12-28): EasyVoiceTtsService.kt, what is logged and what is kept for measurement on the speaking
path. 2 comment blocks, 14 comment lines out, 4 in, no code line touched: stripped of comments the file is identical to
the tip. One behaviour - the log line this path emits and the one stamp no line reads.

- "Current engine: " LOGS THE WRAPPER THAT IS ABOUT TO SPEAK - the engine actually selected, which is what AutoTTS
  reads here (f.get(d).e()), not the one the language asked for. Resolving a "preferred" package instead meant a whole
  getEngine4Language block in the log (its header, one line per enabled language, and the result) for every chunk,
  which AutoTTS never emits at this point.
- THE MOMENT THE ENGINE'S FIRST BUFFER ARRIVES. Nothing reads it since the log went, and it stays for one named owner:
  the latency workstream - the producer gap between text and sound, todo-01MAGHCW7P8SD78GTCAZMDC10N - which measures
  the gap this stamp is the sound end of. The owner's instruction (2026-12-24) keeps timing-based systems out of the
  app until that work measures them properly, so the stamp waits for its consumer rather than being rebuilt from
  nothing. If that work is dropped, this goes with it.

FIFTY-NINTH SLICE (2026-12-26): AudioFocus.kt: the focus this app takes for its own sounds, 86 comment lines out, 48
in, no code line touched.
- THE AUDIO FOCUS THIS APP TAKES FOR THE SOUND IT MAKES ITSELF (owner, 2026-12-22: a proper engine takes focus, ducks,
  stops when a call or another app takes the audio, and resumes afterwards.) THE TTS PATH ASKS FOR NOTHING and the
  2026-10-15 decision stands: the reader takes focus for the speech it asks for (TalkBack: GAIN_TRANSIENT_MAY_DUCK),
  so a request of ours would take the audio from the reader we speak for - and AutoTTS's permanent GAIN silenced the
  user's music. THIS FILE IS FOR the two sounds that are this APP's own: the voice sample on "Download Piper voices"
  (a MediaPlayer of the publisher's recording) and the Test sentence, asked of our own engine. A focus LOSS is a
  MESSAGE, and an app that never asked never gets one. GAIN_TRANSIENT_MAY_DUCK, deliberately: short sounds, and our
  own speech has to stay audible - whatever is playing ducks and comes back, and the reader is never asked to give up
  its speech. A refused request is not fatal. GAIN -> full volume, a paused sound resumes; CAN_DUCK -> lower our
  volume (a sample does, a sentence does not: quiet speech is unusable speech); LOSS_TRANSIENT -> stop; LOSS -> end.
  Every event moves to the main looper in onFocusChange, where both sounds live. The whole account: CODE_NOTES, "the
  focus this app takes".
- A sound the app plays itself, as the two listeners below see it. The activities implement it over a MediaPlayer and
  over their Test client; the harness implements it over a recorder.
- THE OUTPUT LEFT (headphones out, a Bluetooth speaker gone): the platform's ACTION_AUDIO_BECOMING_NOISY. A sample is
  an audition, not something to keep playing into a room that can now hear it, so it ENDS rather than pausing -- there
  is nothing to resume into -- and end() is the ending that also puts the screen's button back.
- A SENTENCE THIS APP SAYS ITSELF (the Test on the voice screen). Speech is left at full volume when another app
  ducks; a transient loss stops it and it is said again FROM ITS START when the audio comes back, because a TTS client
  cannot resume mid-utterance and a half sentence is worse than none. `inFront` is the screen's own answer to "is this
  still the screen the user is on" -- a sentence is never said into another screen.
- Handed to the client (from the Test button, just before speak()). A new press also drops a sentence an interruption
  cut: the user asked for this one now. It counts as being said FROM HERE, not from the client's onStart: this app's
  own engine deliberately never starts the utterance's callback (see EasyVoiceTtsService.finishCallback), so onStart
  is not a signal that can be relied on -- onDone is, and it arrives when the sound has actually played.
- The API 26+ request lives in its own class, so that no AudioFocusRequest type is touched on Android 7:
  AudioFocusRequest is API 26, and the crash of 2026-09-10 was exactly this class, built bare in the service's
  onCreate. The request is a DESCRIPTION, not a grant: it is made once and asked for again as it is.
- Asks for the audio and answers whether it was granted. False -- refused, delayed, or no AudioManager -- still means
  the request stands: a delayed one is granted later, and the answer is delivered to the listener.
  AUDIOFOCUS_REQUEST_DELAYED LEAVES NOTHING WAITING TO BE STARTED, on purpose. The sound is not held back for the
  answer (a refused or delayed request still plays: see the note above), so when the GAIN that follows arrives there
  is nothing paused or cut to resume -- the listener's onUnduck finds nothing to do, which is the correct answer
  rather than a gap.
- CAN_DUCK is answered by the listener itself (a sample lowers its own volume, speech does not), so it is asked for
  rather than replaced by a pause the framework would have to undo for us.
- Android 7 and older (minSdk 24): the legacy request, whose listener arrives on a binder thread -- onFocusChange
  moves it to the main one. ITS STREAM IS STREAM_MUSIC, AND THAT IS NOT A SLIP. The legacy API takes a stream type and
  nothing else, and the stream an accessibility sound belongs to (STREAM_ACCESSIBILITY) is API 26 -- the same level as
  the request above. So on 24/25 the request is CLASSIFIED as media while the sound itself still plays with the
  accessibility attributes, which is what decides its route and its volume; the stream here only says how the request
  is treated in the focus stack, and there is no other value that could say it better.
- Gives the audio back. Called when the sound ends, and never left to the process: a request that outlives its sound
  keeps the next app's music ducked for as long as we live -- the AutoTTS defect in miniature.
- THE ATTRIBUTES OF THE SPEECH THIS APP MAKES ITSELF. The same pair the service builds for its own playback
  (EasyVoiceTtsService.accessibilitySpeech), so the Test sentence and a voice sample are routed exactly like the
  screen reader's own speech: the phone speaker while Bluetooth carries media (PhoneSpeakerRoute), the wired headset
  when one is plugged in, and Bluetooth only when nothing else asks for a device. Media attributes put both on the
  MEDIA route instead, which is a different device from the reader's voice on exactly the phone the owner described --
  Bluetooth speakers carrying the music while the screen reader talks on the phone. It also keeps the volume keys
  where the user left them: accessibility speech follows STREAM_ACCESSIBILITY, the level they set for their screen
  reader, rather than STREAM_MUSIC.

PER-APP SCREENS SLICE (2026-12-28): PerAppScreens.kt, 28 comment blocks, 92 comment lines out, 59 in, no code line
touched. Stripped of comments the file is identical to the tip. The SEVENTIETH SLICE of 2026-12-26 already recorded the
per-app tab, the app list and the usage-access page, so those keep their sentences; the rest was only in the code.

- THE SHAPE OF THE WHOLE FEATURE (owner, 2026-11-10: "per app voice iske liye Hamen Ek alag sa hi tab Rakhna chahie aur
  alag Sahi setup ... add application ka button ... jaise ki language ki list khulati Hai vaise ki vaise Hi Ek
  application ki list ... chuni Hui app ke andar Jaenge to add language iska Ek button ... more action button ke sath
  ... TTS select karo ... variant select karo ... slider"). One level down from the main setup, and since the second
  pass the same SCREENS: the per-app voice tab; Add app (AppsActivity) with every launchable app ticked like Languages;
  an app's own languages with their voices, the same More actions and Add language; LanguagesActivity with the app;
  VoiceSetupActivity with the app. The speaking side is EasyVoiceTtsService.onSynthesizeTextImpl (appSetup,
  appChunkVoices), the storage is LangStore's per-app block, and which app is in front is read on the phone only
  (UsageStatsManager, the user's own grant) and only while the switch is on.
- THE APP LIST IS EXPENSIVE AND IS KEPT. Visibility comes from the manifest's MAIN/LAUNCHER <queries>, the documented
  alternative to QUERY_ALL_PACKAGES, and Easy Voice itself is left out. Reading every app's label reads every app's
  resources, which takes seconds on a slow phone, so AppsScreen runs it OFF the main thread (2026-11-11: it ran in
  composition and the screen stood still). It is KEPT IN MEMORY per phone language (owner, 2026-11-19) and forgotten
  when any app is installed, updated or removed (AppNames.forget, from EngineFinder's package receiver), and a list
  memory already holds is shown at once with no reading line.
- ONE CALL, THE ONE THAT EXISTS ON EVERY LEVEL THIS APP INSTALLS ON (2026-12-23). This used to branch at API 33 for the
  ResolveInfoFlags form, on the belief that the int form was deprecated there. It is not: read in AOSP's
  PackageManager.java, neither queryIntentActivities(Intent, int) nor getApplicationInfo(String, int) carries
  @Deprecated, and the flags form's javadoc says it is for long flags - which 0 is not. The same int call already
  compiled in this module (EngineFinder.isInstalled), so the branch and its two helpers are gone.
- THE ORDER IS THE PHONE LANGUAGE'S, through java.text.Collator as the language list is sorted (LangStore.sortedByName),
  not lowercased text compared character by character, which put every accented or non-Latin name after "z" (owner,
  2026-11-19: the library's way, not a hand-made one).
- NAMES AS A LIST IN THE PHONE LANGUAGE'S OWN WAY (owner, 2026-11-20): "Hindi, Marathi and Nepali", in Hindi "हिन्दी,
  मराठी और नेपाली" - android.icu's ListFormatter, which is what a screen reader then says. It is Android 8's (API 26);
  below it the names are joined with commas, as before.
- THE SWITCH ASKS FOR USAGE ACCESS ITSELF (owner, 2026-11-19: "switch chalu karne ke time per hi a Jana chahie ...
  alag se button aur alag se yah thoda time kharab karta hai"). Android has no dialog for this permission -
  PACKAGE_USAGE_STATS is signature|privileged|development|appop|retailDemo - so its page IS the request, and turning the
  switch on without access opens Easy Voice's own page at once. When the screen comes back (ON_RESUME) with the switch
  on and no access, the switch is turned off and a short message says why: a switch that says On while nothing can work
  would tell a screen reader the wrong thing. ON_RESUME, not modeRefresh, because a scan can finish while the page is in
  front and that must not turn the switch off under the user.
- THE EFFECT IS THE LIBRARY'S (owner, 2026-11-19: "manual code likhane ki jarurat nahin hai"): lifecycle-runtime-compose's
  ON_RESUME effect replaced a hand-written walk to the activity plus DisposableEffect and a LifecycleEventObserver. Read
  in the library: an observer added to a resumed lifecycle is handed ON_RESUME at once, so the check also runs when the
  tab first shows, and the block is held with rememberUpdatedState so the newest one runs without registering again.
- THE TICK LISTS ARE THE LANGUAGES SCREEN'S OWN SHAPE - heading, a line of help, Select all / Clear all / the filter
  chip, the search field, then one checkbox row per item (LanguageCheckRow, the capped header, the same empty
  messages) - for a list that is not the main language list. A row is its LANGUAGE, not its position (2026-12-26), with
  the same key the configuration list uses (rowKeysOf), so a tick does not move when the filter or the search changes
  what is above it. The search is NameSearch's, the chip is "My languages" with its check in the label slot so the chip
  stays one node, the field carries the same IME action (the search key is the field's own way out), and an empty list,
  a filter with nothing ticked and a search that matches nothing each say so: never a screen with nothing to perceive.
- AN APP'S OWN SCREEN: Delete configuration wipes the language's voice here AND drops it from the app's list, while
  Disable language drops it and keeps its voice, so ticking it again brings that back. A language whose voice is not
  set up reads "Not set up" and keeps its main voice. The chosen apps are saved in the order they were chosen, and one
  that is not on the list any more (uninstalled) stays until it is removed on the tab.

SIXTIETH SLICE (2026-12-26): PiperText.kt: the text a Piper voice is handed before eSpeak, 73 comment lines out, 39
in, no code line touched.
- THE TEXT A PIPER VOICE IS HANDED, BEFORE eSPEAK NG SEES IT (owner, 2026-12-22: "Hindi aur English theek se bole";
  "wherever a library already does the job, use it instead of hand-written code"). A Piper voice reads eSpeak NG's
  phonemes and no engine comes after it to repair anything, so what eSpeak gets wrong here is heard. Three defects
  measured on the real path (tools/verify/speechtext prints the IPA): 1. an ABBREVIATION's full stop ended the
  sentence ("No. 5" -> "no" + stop + "five"). NO library expands abbreviations for speech, so the table below is ours
  and stays ours. 2. a numeric date was read as the word "slash", English words inside a Hindi sentence -
  android.icu's DateFormatSymbols in the VOICE's locale gives its own month names, the platform Calendar checks the
  date. 3. "₹" was silent and eSpeak's Hindi decimal wrong: the amount is android.icu's NumberFormat; रुपये and दशमलव
  are in no library, so here. KOTLIN, NOT THE NATIVE CORE: ICU4C is not in the NDK's public API, so the platform's
  locale data is reachable only from Kotlin. NOT REWRITTEN, because eSpeak reads it right and the harness keeps a
  case: "$500", "12.5" in English, "10:30", "1,00,000", "%", the danda. PROVEN BY PiperTextTest.kt on an emulator in
  CI, and by tools/verify/speechtext, which asserts the RAW text gets those cases wrong. The measurements and the
  removed tables: CODE_NOTES, "the text before eSpeak".
  ==========================================================================
- One abbreviation and what it is read as. `needs` is how the next word has to look for the entry to apply, so "no."
  at the end of a sentence stays a word and "No. 5" becomes a number.
- Devanagari first: the owner's language, and the one where a stem is not a word of its own, so an abbreviation read
  as a stem is never a near miss. "कि." alone is the common word "that", which is why the multi-part forms are matched
  whole ("कि.मी.") rather than stem by stem.
- Dd/mm/yyyy, dd-mm-yyyy, dd.mm.yyyy: the same separator twice, a four-digit year, and no digit or letter glued to
  either end ("3/4" is a fraction, "10-12" a range, "1.2.3" a version, and none of them is a date). A full stop AFTER
  the year is the sentence's, not the number's: it ends a date ("Meeting on 22/12/2026.") unless another digit follows
  it, which is what makes "1.2.3.4" one number. The same on both sides. yyyy-mm-dd is the other order. (Run #1150
  caught the first version of this: it refused the sentence-ending full stop, so an English date was never rewritten.)
- The Devanagari BLOCK, by the platform's own name for it (2026-12-25): 0x0900..0x097F IS
  Character.UnicodeBlock.DEVANAGARI, so this is the same predicate over every code point -- checked exhaustively, 0 of
  1,114,112 differ -- and the range no longer has to be written out here. NOT Character.UnicodeScript.DEVANAGARI:
  danda and double danda (U+0964, U+0965) are script COMMON and sit inside this block, so a script test would stop
  every Hindi sentence counting as Devanagari, and Vedic Extensions and Devanagari Extended sit outside the block and
  would start counting. The script enum also gains constants per platform release. The digits and danda are inside
  this block, so they still answer yes. A letter or digit of any script is java.util.regex's \p{L} and \p{N} where a
  word boundary is tested, not a hand-rolled byte walk.
- The voice's own locale, pinned to two things a written numeric date needs: Latin digits (every eSpeak voice reads
  those, whatever the locale's default numbering system is) and the Gregorian calendar. "22/12/2026" is a Gregorian
  date; a voice whose locale defaults to another calendar (Thai Buddhist, Japanese imperial, Hijri) must not have it
  read or named by that one, so the chronology is asked for explicitly and only the month's WORD comes from the
  locale.
- Is it a real date? A non-lenient GregorianCalendar is the platform's own answer: it throws for 31 February and for
  29 February in a common year, which is exactly the check this needs. clear() first, so no field of today's date
  survives into the comparison. (Not SimpleDateFormat: lint's SimpleDateFormat rule wants a java.util.Locale and
  cannot see a ULocale, and the repo's lint gate is fatal -- run #1140's accessibility job died on it.)
- The amount in the locale's own grouping and digits; a fraction is spoken with the same word the decimal rule uses,
  never with eSpeak's own Hindi word for the point.
- Word starts, from the platform's own word iterator: a letter or digit of any script means "inside a word", so an
  abbreviation after a danda, an em dash or a quote is still at the start of one.

SIXTY-FIRST SLICE (2026-12-26): EvActivity.kt: one window shape, the bars and the detector's leave, 39 comment lines
out, 22 in, no code line touched.
- EVERY Compose screen extends this, so the window behaves the SAME on every Android the app installs on. targetSdk is
  37: from Android 15 (API 35) the system draws every app edge to edge whether it is asked to or not and ignores
  android:statusBarColor and android:navigationBarColor, and below API 35 it does not - so without this the app had
  two window shapes and only one of them exercised EasyVoiceTheme's padding. enableEdgeToEdge() is androidx's own API
  for declaring it: one shape, one code path, the same first frame. THE BARS FOLLOW THE SYSTEM AGAIN (owner,
  2026-09-22). This has flipped THREE times, and the answer is decided entirely by whether the app follows the system:
  always dark (before 09-08) -> dark() correct; follows system (09-08) -> auto() correct; always BLACK (09-17) ->
  dark() correct; follows system (09-22) -> auto() correct. READ THAT BEFORE FLIPPING IT A FOURTH TIME. The bare call
  is the only form that says "this app follows the system", and every value in it is androidx's: auto() decides the
  icon colour with the same predicate isSystemInDarkTheme() reads, so the bar icons and the page behind them cannot
  disagree - the explicit dark() pinned LIGHT icons, which on a white page in light mode would have been white on
  white. DefaultLightScrim is kept for the same reason: it exists for light content behind a translucent bar, and it
  is used only on API 28 and below. The padding that keeps content out of those bars is NOT here - one line in
  EasyVoiceTheme, which every screen also goes through. The full history and the scrim account: CODE_NOTES, "one
  window shape". ABSTRACT, because it is never a screen of its own (lint Registered, 2026-10-08): an open class
  extending an Activity looks to lint like an activity the manifest forgot.
- EVERY SCREEN BRINGS THE FOREGROUND SERVICE BACK (owner, 2026-11-06: "background or foreground service abhi bhi sahi
  karni hai"). With "Show persistent notification" ON, Android 15+ refuses the foreground start when TalkBack is what
  starts Easy Voice -- after a reboot, an update, a kill -- unless battery optimization is off; a screen in front is
  allowed to start it. Before, only switching the setting started it again. One field read when it is already running.
  This is also the visible-moment start, so it is one call per resume, not two: see EasyVoiceTtsService.screenInFront.
- THE DETECTOR IS TOLD ON THE WAY OUT (2026-11-21). A language ticked or unticked, a voice set to *Disabled, a
  language picked for the mode: each changes which languages the detector is hinted with, and those hints reach the
  native core only from ensureList -- the next screen that builds the list. Until then Marathi just ticked beside
  Hindi was still read as Hindi, and with the Home button pressed it stayed so. An unchanged set of hints costs no
  call. ONCE, HERE, FOR EVERY SCREEN (2026-12-23): three screens carried this line each, after their own save, and it
  is the same work for the same leave. One place, after the screen has saved (a screen saves before it calls super),
  and the function decides for itself whether anything changed.

PLAYER SLICE (2026-12-27): InAppPlayer.kt, 55 comment blocks, 129 comment lines out, 75 in, no code line touched.
Stripped of comments the file is identical to the tip. This file's reasoning was already recorded twice over - the
THIRTY-FIFTH SLICE (the header: why the sound is played here, the marker as the event, one player per engine) and the
SIXTY-SECOND SLICE (the buffer floor, the stress bound, the starvation record) - so the default here was MOVE, not
delete: every block that carried a measurement or a trap keeps one to three sentences and the argument lives in those
entries. What the file adds to the record, in the same place, is below.

- THE BOUND ON WHAT A CHUNK IS AHEAD BY, with its numbers: every piece not yet written is a ShortArray in `waiting`,
  one chunk is one language's run of text, and 3,000 pieces (18.5 minutes of speech, 47 MB of PCM) were all held in
  RAM before the bound (tools/verify/playerstress). A producer past the bound waits for the player to drain, at most
  MAX_WAIT_MILLIS, so a chunk that never plays cannot wedge the synthesis thread. 1,048,576 samples is 47 s at
  22,050 Hz.
- THE FLOOR'S ARITHMETIC, stated on the line: 44 ms is the smallest any supported platform accepts (API 24-29 -> 48,
  30-33 -> 44, 34-36 -> 91.5 ms, tools/ci/platform-min.sh over twelve levels), and bufferFrames takes
  maxOf(min / 2, floor) - so 44 stops being ours on the images that accept it and is the platform's everywhere else.
  It buys 4 ms on API 30-33, nothing on 24-29, nothing on 34 and up.
- THE STARVATION RECORD'S THREE PARTS, and why only together: two buffer sizes were measured on the same boot and both
  ran dry identically, so the size is not the variable. The producer's gaps, the writer's own blocking (how long
  AudioTrack.write took) and the track's underrun count sampled at every write answer who is late; a STARVATION WINDOW
  is a write that begins after the track has already played everything written to it. Nothing there changes what is
  played or when: one log line per chunk.
- THE LOOKUP BY ITEM: a piece finds its own entry in one step, where a search made a burst of n chunks cost n^2 -
  0.4 us a piece at 250 entries, 3.1 us at 2,000 (tools/verify/playerstress).
- THE RATE IS THE VOICE'S AND NOTHING ELSE: a voice of another rate gets its own track, no setPlaybackRate and no
  conversion. A PlaybackParams write does NOT touch the sample rate - AudioTrack resamples by
  adjustSampleRate(mSampleRate, pitch) - which is why pitch and speed travel together and the rate never moves
  (owner, 2026-12-22). A device that refuses the combination keeps the rate it was given and no pitch change.
- THE TRACK STARTS ON ITS FIRST BURST, NOT ON A FULL BUFFER (owner, 2026-12-22: a one-word label took 840 ms). Below
  Android 12 the threshold is the whole buffer and cannot be set, so a short chunk is filled out with silence to the
  platform's minimum - the smallest that wait can be; from 12 it is set once, at creation, to the smaller of 10 ms and
  the buffer, and begin() no longer puts it back to the whole buffer for the next chunk.
- THE BUFFER IS THE PLATFORM'S OWN MINIMUM, NOT OURS (owner, 2026-12-22: "buffer bahut problem hota hai" ...
  "jitna chhota ho sake"), and a rate getMinBufferSize refuses (an answer below 0) is the only case where the old
  100 ms stands. THE LOW-LATENCY REQUEST: PERFORMANCE_MODE_LOW_LATENCY is API 26, the buffer asked for is what it may
  not exceed, and 16-bit PCM mono is the one encoding a TTS callback can carry.
- THE TRACE'S CLOCK IS A FIELD SO A HARNESS CAN DRIVE IT: tools/verify/inappplayer replaces that line with its own
  virtual clock, which is how the trace is proven to count what it says it counts.
- THE OLDER BEHAVIOURAL NOTES stay as one sentence each on their lines because they say what breaks if the line
  changes: the piece is never dropped, only its making is slowed; a failed chunk's remaining sound is not played
  because it would start the chunk again from the middle under its retry on another engine; what was heard of a chunk
  that is handed over stops; stop(order) ends every item up to it and a newer utterance's sound is not touched.

SIXTY-SECOND SLICE (2026-12-26): InAppPlayer.kt: the buffer floor, the stress bound and the starvation record, 148
comment lines out, 76 in, no code line touched.
- THE SOUND OF A VOICE EASY VOICE SPEAKS ITSELF (Piper's, since 2026-11-25): played here, on our own AudioTrack,
  because the utterance's SynthesisCallback cannot carry it in order with other engines' chunks - one start() per
  utterance, one rate, and no "played" signal. Its end is an EVENT: the track's marker at the chunk's last frame,
  never a clock. THE NEXT CHUNK WAITS HERE, MADE, FOR ITS TURN (owner, 2026-12-08): made at once on the synthesis
  thread and held until the chunk in front ends, as an engine's next chunk is held. STOP IS BY ORDER: stop(order) ends
  every item up to it, and a chunk the service takes back is dropped and never heard. THREE RULES THE BUFFER DEPENDS
  ON, all read from AOSP: the buffer is exactly the platform's getMinBufferSize for the rate; the start threshold is
  set ONCE when the track is made (API 31+), so a short chunk starts as soon as its frames are written; and A VOICE OF
  ANOTHER RATE GETS ITS OWN TRACK - the setPlaybackRate() path was the shifting, and it is gone (owner, 2026-12-22:
  "wo sab kuch jo low-high kar raha tha, wo hata hi do"). The AOSP version list, the 8,192-sample first chunk, the
  below-API-31 silence and why this track can never be a FAST track: CODE_NOTES, "the sound of an in-app voice".
  ==========================================================================
- THE SOUND A CHUNK IS AHEAD BY IS KEPT HERE, AND IT HAS TO BE BOUNDED (2026-12-22). The synthesis thread makes a
  chunk's pieces far faster than they are heard -- a phone makes a second of speech in a fraction of a second -- and
  every piece not yet written to the track is a ShortArray in `waiting`. One chunk is one language's run of text, so a
  long article is ONE chunk: measured in tools/verify/playerstress, 3,000 pieces (18.5 minutes of speech, 47 MB of
  PCM) were all held in RAM before this bound, in the process a screen reader depends on. A chunk queued ahead (held)
  is the same: all of its sound is made at once. So a producer that runs past the bound waits for the player to drain
  (play), and at most MAX_WAIT_MILLIS for it: a chunk that never plays (never let play, never cancelled) cannot wedge
  the synthesis thread, it only lets the queue past the bound one piece every MAX_WAIT_MILLIS. 1,048,576 samples is 47
  s of speech at 22,050 Hz, 2 MB.
- THE BUFFER FLOOR IS ONE NUMBER, AND IT IS BEING STEPPED DOWN (owner, 2026-12-23: "buffer ke saath kuch tareeka hoga,
  dhang se dekho", and on the measurement: "try it, then we'll see"). It was the literal `rate / 10`; it is named here
  so a step is one number and a review of a step is one line. WHAT IS MEASURED SO FAR (emulator, API 30 and API 34,
  the 32-line sweep, run 51241511550): at 100 ms every line reported underruns +0 and starved 0 windows, 0 ms - the
  track never ran dry at this size, so this floor is not what starves it. That is emulator evidence, not a phone's:
  the value that lands is the one the owner tests on his own device, and the rule stands that no glitch is bought with
  a smaller buffer. 44 IS THE LANDED VALUE, AND IT IS THE SMALLEST NUMBER ANY SUPPORTED PLATFORM ACCEPTS (owner,
  2026-12-23). Measured, not picked: every Android level the app supports was asked its own getMinBufferSize at 16
  kHz, one utterance each (tools/ci/platform-min.sh, twelve levels): API 24, 25, 26, 28, 29 -> 48 ms (776 frames; 29
  gives 774) API 30, 31, 32, 33     -> 44 ms (716 frames; 33 gives 712) API 34, 35, 36         -> 91.5 ms (1464
  frames) At 44 the floor stops being ours on the images that accept it and becomes the platform's everywhere else,
  because bufferFrames takes maxOf(platform, floor). 48 would only be a smaller arbitrary number; 44 is the one with a
  reason. WHAT IT BUYS, STATED PLAINLY SO NOBODY OVERREADS IT LATER: 4 ms on API 30 to 33. Nothing on 24 to 29,
  nothing on 34 and up - and on Android 14 and 15 the platform's own 91.5 ms stands whatever this constant says, so
  the buffer cannot be the reason for lag on those phones. The descent was clean at every step on API 30 (91.5, 80,
  64, 48, 44: all 32 lines, underruns +0, starved 0 windows, 0 ms), which is what makes 44 safe rather than merely
  small.
- A piece of the item's sound, 16-bit mono at `rate`. Called by the synthesis thread, which waits here while the
  player holds its bound (STRESS, at the top): the piece is never dropped, only its making is slowed to the speed it
  is heard.
- Counted from HERE, not when the play thread gets to it: until then the piece is a message holding its ShortArray in
  the play thread's queue, which grows exactly as `waiting` does -- a chunk's whole sound, while the play thread is
  busy in a blocking write.
- The same entries by item (STRESS, at the top): a piece finds its own entry in one step and a take-back drops it in
  one. A search for each made a burst of n chunks cost n^2 (measured, tools/verify/playerstress: 0.4 us a piece at 250
  entries, 3.1 us at 2,000 before this).
- Items whose playback failed (their error already told): the rest of their sound, still coming from the synthesis
  thread, is not played -- it would start the chunk again from the middle, under its retry on another engine. Each
  leaves at its end() or fail(), the synthesis thread's last word on it.
- WHO IS LATE, IN ONE PLACE (2026-12-23; owner: "buffer ke saath kuch tareeka hoga, dhang se dekho"). Two buffer sizes
  were measured on the same boot and both ran dry identically, so the size is not the variable: the question is who
  does not write in time. Three things answer it and they only answer together, so one record per chunk holds all
  three: - the producer's gaps: when each piece of sound arrived from the synthesis thread, and how many gaps were
  longer than the track's own buffer; - the writer's own blocking: how long AudioTrack.write took, because a writer
  stuck inside a write is a writer not feeding the track; - the track's own underrun count, sampled at every write,
  with the moment it rose. A STARVATION WINDOW is where they meet: a write that begins after the track has already
  played everything written to it. The track was empty, and the two numbers that say why are the producer gap before
  that write (the producer was late) and the time spent inside the previous write (the writer was). Nothing here
  changes what is played or when; it is one log line per chunk.
- THE RATE IS THE VOICE'S, AND A VOICE OF ANOTHER RATE GETS ITS OWN TRACK (see the header). No setPlaybackRate, no
  conversion, nothing to get wrong: the track the samples are written to was created at the rate they were made at.
- ANDROID'S OWN LOW-LATENCY REQUEST (owner, 2026-12-22: "Android ka buffer size aur encoding ... taki latency bahut
  kam aaye"). PERFORMANCE_MODE_ LOW_LATENCY is API 26: the framework then picks the mixer's low-latency path when the
  rate allows one and sizes the track's own buffer small, and the buffer asked for above is what it may not exceed.
  The encoding is the one Android plays natively and the only one a TTS callback can carry: 16-bit PCM, mono. It
  changes no sample and no rate.
- WHAT THE PLATFORM'S OWN MINIMUM IS ON THIS DEVICE (owner, 2026-12-23: he tests the buffer on his own phone). This is
  the one number an emulator cannot answer for him: bufferFrames takes maxOf(min / 2, floor), so a phone whose minimum
  is below the floor plays the floor and a phone whose minimum is above it plays its own, and only this line says
  which happened. Once per track, at INFO, in the log he can send.
- THE BUFFER IS THE PLATFORM'S OWN MINIMUM, NOT OURS (owner, 2026-12-22: "buffer bahut problem hota hai" ... "jitna
  chhota ho sake"). It was AOSP's minimum raised to 100 ms "so one late write does not underrun"; on a phone that 100
  ms is what the owner hears as lag, and it is also the floor a short chunk was padded up to. The track now takes
  exactly what getMinBufferSize asks for at this rate, mono 16-bit -- the smallest buffer the platform itself will
  play without underrunning. A rate it refuses answers < 0, and only then does the old 100 ms stand, so a device that
  cannot answer still speaks.
- THE FLOOR IS BUFFER_FLOOR_MS, AND A DEVICE WITH A BIGGER MINIMUM KEEPS ITS OWN. The track takes the larger of the
  platform's own minimum and the floor: a phone whose minimum is already bigger than the floor is unaffected by it,
  and the emulator's 91.5 ms minimum becomes the floor. The floor was 100 ms because an earlier measurement showed
  both sizes running dry on the same boot; the run of 2026-12-23 showed neither running dry at 100 ms, so the number
  is being stepped down against the same criterion - underruns +0 and starved 0 windows on both API levels - and the
  owner tests the value that lands on his own phone.
- THE TRACK STARTS ON ITS FIRST BURST, NOT ON A FULL BUFFER (owner, 2026-12-22: a one-word label took 840 ms to be
  heard). Below Android 12 the start threshold is the whole buffer and cannot be set; from 12 it can, so it is set
  once, at creation, to the smaller of 10 ms and the buffer -- the lowest that still leaves the mixer a burst to work
  with. Nothing raises it again: begin() used to put it back to the whole buffer for the next chunk, which is the wait
  this removes.
- THE PITCH AND THE SPEED GO TO THE TRACK TOGETHER, AND THE RATE NEVER MOVES (owner, 2026-12-22). WHAT AOSP ACTUALLY
  DOES, read at main and measured on this class by tools/verify/audioemit (2026-12-22): the rate a track plays at is
  its own sample rate, which setPlaybackRate sets and which a PlaybackParams write does NOT touch -- AudioTrack never
  reads PlaybackParams' sample rate, it resamples by adjustSampleRate(mSampleRate, pitch). Since the track is created
  at the voice's rate and a voice of another rate gets its own track (see the header), no rate is converted anywhere;
  this call carries only the item's own pitch and speed.
- A WRITE THAT BEGINS ON AN EMPTY TRACK IS THE STARVATION ITSELF: the head has already played everything written to
  this item, so the track had nothing while the app was not writing to it. How long it was empty, and who was late, is
  the gap since the previous write returned.
- Below Android 12 a stream track starts only when its buffer is full and that threshold cannot be set, so a short
  chunk is filled out with silence to the buffer. The buffer is the platform's minimum now (bufferFrames), so this is
  the smallest that wait can be; from 12 the track starts on its first burst and nothing is added.

SIXTY-THIRD SLICE (2026-12-26): VoiceScreen.kt: the language dropdown's menu, its opening position and its semantics,
99 comment lines out, 50 in, no code line touched.
- Material's own exposed dropdown menu, with an OutlinedButton as the anchor (owner, 2026-09-03: "properly library ke
  through hi karvaiye ... apne haath se kuchh bhi nahin"); it used to be a hand-wired button plus a menu with the
  role, the state and the click all written here. NO LazyColumn IN HERE, AND IT MUST NOT COME BACK: a DropdownMenu
  asks its content for an INTRINSIC width and a lazy list is a SubcomposeLayout that cannot answer it
  (IllegalStateException, naming lazy lists). The suggested size modifier was tried and it still crashed, so a crash
  is worse than a verbose announcement - and the long-list announcement problem stays open elsewhere. OptIn is
  REQUIRED and its absence is what broke build 827: androidx-main has dropped @ExperimentalMaterial3Api from these
  three, the pinned material3 1.4.0 still carries it, and it is Level.ERROR. Check the api/*.txt of the version the
  BOM pins, NEVER androidx-main. The exception text and the trap CLAUDE.md records for TabRow: CODE_NOTES, "no lazy
  list in a menu".
- The label is announced as part of the button below, not on its own. It used to be a separate leaf node with the
  button named by its VALUE alone. That is what a user hears three times on the mode settings screen, because "Select
  language for reading numbers / punctuations / emojis" all default to "Auto language", and twice more when the Latin
  and non-Latin preferred languages are both English. Google's DuplicateSpeakableTextCheck reports exactly that as a
  WARNING: two clickable views with the same speakable text. Silencing it with clearAndSetSemantics -- rather than
  hideFromAccessibility(), whose own KDoc says to use clearAndSetSemantics for content that is redundant with its
  parent -- leaves the text on screen and lets the button own the whole name. The visible label of an option: light
  purple, and already the small regular-weight bodyMedium role (owner, 2026-09-17). Only the colour moves. `primary`
  is PaletteTokens.Primary80 #D0BCFF, 12.32:1 on the black page.
- THE MENU IS MATERIAL'S OWN NOW, not a Button plus a DropdownMenu wired here: the box owns the DropdownList role and
  click, opening on touch, the key handling, back, focus, exposedDropdownSize and the menu's scrollState. The two
  expand/collapse ACTIONS added on 2026-09-03 are GONE with it - TalkBack announced the state twice, from the state
  and from the action. onClick is deliberately EMPTY: menuAnchor consumes the gesture in the Initial pass, so a real
  onClick would toggle again and the menu would open and shut in one tap. Two things ARE added, because the
  accessibility guideline requires them of a dropdown (owner, 2026-09-30: "accessibility ki guideline padhakar hi
  karna chahie tha"): the NAME (INVARIANTS #7), and the EXPANDED/COLLAPSED state - material3 states it only on its
  SecondaryEditable anchor, so the library's own line is written here with its own words. Removing that state on
  2026-09-29 was wrong: a component that does not supply a required state is not a reason to leave it out. The W3C
  quote, the aar's private strings and the rest: CODE_NOTES, "the dropdown".
- THE LIST OPENS AT THE LANGUAGE THAT IS ALREADY CHOSEN, which is what AutoTTS does and what ours did not (owner,
  2026-09-04: "jab dropdown list open karte hain to jo language select kari hui hai vahan se hi shuru hota hai ...
  hamare mein pahli language se aata hai"). A 137-language menu that always starts at the top means scrolling past
  everything to find out what is set, every single time. The offset is MEASURED, not computed from an assumed row
  height: a language label can wrap to two lines, so counting 48dp per item would drift further wrong the further down
  the list the answer is. `onGloballyPositioned` on the selected row reports where it really is, and
  `positionInParent()` is taken inside the content Column, so it does not move when the menu scrolls and there is no
  feedback loop. The effect is keyed on the measurement as well as on `expanded` precisely because layout has not
  happened yet when the menu first composes: the position arrives a frame later, the key changes, and the scroll runs
  then. No delay, no timing constant, no guess about frames.
- Declared by hand on a plain Column, which is not a SubcomposeLayout and answers intrinsic measurement fine. Without
  them TalkBack has no structure for the list and cannot say where you are in it, which is what made a fast swipe
  through 130 languages unintelligible. BOTH halves are needed, and neither comes free from a lazy list either:
  LazyLayoutSemantics sets `collectionInfo` on the layout node and nothing else -- there is no collectionItemInfo
  anywhere in that file -- so per-item positions are always the caller's job. That is also why the section headings
  inside the Languages screen's LazyColumn do not claim a row of their own. collectionInfo is what makes this a
  TalkBack CONTAINER as well: its Role.java resolves a node carrying collection info to ROLE_LIST, which is in both
  FILTER_CONTAINER and the auto-scroll set. Without it a 137-language menu would be a list you can only leave by
  swiping to the end of.
- The click is DropdownMenuItem's own. Added: the name, the position in the list, and SELECTED on the one item that is
  chosen. The chosen item carries a check icon, so the choice is shown on screen; W3C's combobox and listbox patterns
  require that an option "visually indicated as the currently selected value" has aria-selected set to true. Without
  it the check mark told a blind user nothing. material3 1.4.0's DropdownMenuItem has no selected parameter, so it is
  declared here. ONLY on the chosen item, and never `false` on the others: `selected = false` makes the delegate say
  "Not selected" on all 136 other languages (the 2026-09-29 complaint). An item with no Selected property says nothing
  about selection at all.

SIXTY-THIRD SLICE (2026-12-26): VoiceScreen.kt: the language dropdown's menu, its opening position and its semantics,
99 comment lines out, 50 in, no code line touched.
- Material's own exposed dropdown menu, with an OutlinedButton as the anchor (owner, 2026-09-03: "properly library ke
  through hi karvaiye ... apne haath se kuchh bhi nahin"); it used to be a hand-wired button plus a menu with the
  role, the state and the click all written here. NO LazyColumn IN HERE, AND IT MUST NOT COME BACK: a DropdownMenu
  asks its content for an INTRINSIC width and a lazy list is a SubcomposeLayout that cannot answer it
  (IllegalStateException, naming lazy lists). The suggested size modifier was tried and it still crashed, so a crash
  is worse than a verbose announcement - and the long-list announcement problem stays open elsewhere. OptIn is
  REQUIRED and its absence is what broke build 827: androidx-main has dropped @ExperimentalMaterial3Api from these
  three, the pinned material3 1.4.0 still carries it, and it is Level.ERROR. Check the api/*.txt of the version the
  BOM pins, NEVER androidx-main. The exception text and the trap CLAUDE.md records for TabRow: CODE_NOTES, "no lazy
  list in a menu".
- The label is announced as part of the button below, not on its own. It used to be a separate leaf node with the
  button named by its VALUE alone. That is what a user hears three times on the mode settings screen, because "Select
  language for reading numbers / punctuations / emojis" all default to "Auto language", and twice more when the Latin
  and non-Latin preferred languages are both English. Google's DuplicateSpeakableTextCheck reports exactly that as a
  WARNING: two clickable views with the same speakable text. Silencing it with clearAndSetSemantics -- rather than
  hideFromAccessibility(), whose own KDoc says to use clearAndSetSemantics for content that is redundant with its
  parent -- leaves the text on screen and lets the button own the whole name. The visible label of an option: light
  purple, and already the small regular-weight bodyMedium role (owner, 2026-09-17). Only the colour moves. `primary`
  is PaletteTokens.Primary80 #D0BCFF, 12.32:1 on the black page.
- THE MENU IS MATERIAL'S OWN NOW, not a Button plus a DropdownMenu wired here: the box owns the DropdownList role and
  click, opening on touch, the key handling, back, focus, exposedDropdownSize and the menu's scrollState. The two
  expand/collapse ACTIONS added on 2026-09-03 are GONE with it - TalkBack announced the state twice, from the state
  and from the action. onClick is deliberately EMPTY: menuAnchor consumes the gesture in the Initial pass, so a real
  onClick would toggle again and the menu would open and shut in one tap. Two things ARE added, because the
  accessibility guideline requires them of a dropdown (owner, 2026-09-30: "accessibility ki guideline padhakar hi
  karna chahie tha"): the NAME (INVARIANTS #7), and the EXPANDED/COLLAPSED state - material3 states it only on its
  SecondaryEditable anchor, so the library's own line is written here with its own words. Removing that state on
  2026-09-29 was wrong: a component that does not supply a required state is not a reason to leave it out. The W3C
  quote, the aar's private strings and the rest: CODE_NOTES, "the dropdown".
- THE LIST OPENS AT THE LANGUAGE THAT IS ALREADY CHOSEN, which is what AutoTTS does and what ours did not (owner,
  2026-09-04: "jab dropdown list open karte hain to jo language select kari hui hai vahan se hi shuru hota hai ...
  hamare mein pahli language se aata hai"). A 137-language menu that always starts at the top means scrolling past
  everything to find out what is set, every single time. The offset is MEASURED, not computed from an assumed row
  height: a language label can wrap to two lines, so counting 48dp per item would drift further wrong the further down
  the list the answer is. `onGloballyPositioned` on the selected row reports where it really is, and
  `positionInParent()` is taken inside the content Column, so it does not move when the menu scrolls and there is no
  feedback loop. The effect is keyed on the measurement as well as on `expanded` precisely because layout has not
  happened yet when the menu first composes: the position arrives a frame later, the key changes, and the scroll runs
  then. No delay, no timing constant, no guess about frames.
- Declared by hand on a plain Column, which is not a SubcomposeLayout and answers intrinsic measurement fine. Without
  them TalkBack has no structure for the list and cannot say where you are in it, which is what made a fast swipe
  through 130 languages unintelligible. BOTH halves are needed, and neither comes free from a lazy list either:
  LazyLayoutSemantics sets `collectionInfo` on the layout node and nothing else -- there is no collectionItemInfo
  anywhere in that file -- so per-item positions are always the caller's job. That is also why the section headings
  inside the Languages screen's LazyColumn do not claim a row of their own. collectionInfo is what makes this a
  TalkBack CONTAINER as well: its Role.java resolves a node carrying collection info to ROLE_LIST, which is in both
  FILTER_CONTAINER and the auto-scroll set. Without it a 137-language menu would be a list you can only leave by
  swiping to the end of.
- The click is DropdownMenuItem's own. Added: the name, the position in the list, and SELECTED on the one item that is
  chosen. The chosen item carries a check icon, so the choice is shown on screen; W3C's combobox and listbox patterns
  require that an option "visually indicated as the currently selected value" has aria-selected set to true. Without
  it the check mark told a blind user nothing. material3 1.4.0's DropdownMenuItem has no selected parameter, so it is
  declared here. ONLY on the chosen item, and never `false` on the others: `selected = false` makes the delegate say
  "Not selected" on all 136 other languages (the 2026-09-29 complaint). An item with no Selected property says nothing
  about selection at all.

LANGUAGES SCREEN SLICE (2026-12-27): LanguagesActivity.kt, 31 comment blocks, 145 comment lines out, 68 in, no code
line touched. Stripped of comments the file is identical to the tip. "A heading and nothing more" already carries the
heading argument here; everything else in this file was recorded nowhere else.

- A HEADING IS A LEAF, A ROW IS MERGED, AND THE TWO ARE OPPOSITE: a Text with Modifier.semantics { heading() } is
  already named and focusable, so a contentDescription on it only overrides the text it has - where a merged clickable
  row NEEDS the extra name (INVARIANTS #7) because it merges descendants and has children. One rule does not apply to
  the other. AND DO NOT PUT focusOnOpen BACK: a reader has already put its initial focus on the first element of a new
  window, so the screen's name was read twice (owner, 2026-09-04); it was added for a heading drawn under the status
  bar, which the insets fix in EasyVoiceTheme solved. If the heading is ever reported unreachable, check the insets
  first.
- PER-APP VOICE (owner, 2026-11-10: "add language per click karta hun ... Puri list aani chahie Jaise add language per
  click karte hain configuration Mein"): opened from an app's screen, this is that app's Add language - the same
  screen and the same list, with the ticks being the app's own languages and the main list's flags untouched.
- THE ROW'S POSITION IS ACROSS THE WHOLE LIST, not within its group, so the announced position stays continuous; and
  it is declared by hand because the section headings are item {} entries, a LazyColumn counts everything it holds,
  and no component sets a position on a lazy item.
- THE SAME MERGE-ORDER TRAP AS AdvancedScreen.kt: material3 1.5.0's new ListItem puts its own mergeDescendants AFTER
  the caller's modifier, where the clearing node at the tail resets it, so the old ListItem shape - whose Surface
  carried the merge node ahead of the modifier - is the one kept.
- AN ON TICK GOES THROUGH setLanguageOn (2026-12-25). This row used to write `entry.disabled = !isChecked` inline, and
  that is not the same thing: a language the Voice setup screen disabled carries the DISABLED_ENGINE sentinel, and
  only setLanguageOn replaces it with an engine that can speak it. Untick-then-tick here brought the row back ticked
  and left the language unable to speak - the Disable row could not be undone from this screen, which is the bug the
  owner reported. Select all has always called setLanguageOn; this was the path that did not.
- ONLY THE ROWS ON SCREEN, for Select all and for Clear all (2026-11-21). With a search or "My languages" in force,
  Select all ticked the rows shown and enabled EVERY language in the store, the hidden ones too: the list said one
  thing and the reading did another, which showed only once the filter was taken off. Without a filter every row is
  shown, so it is all of them, as before. Clear all leaves the languages the mode needs ticked wherever they are.
- THE FILTER IS A FilterChip, NOT A BUTTON WHOSE LABEL FLIPPED (2026-09-30). Material's guidance is that filter chips
  filter content and are a good alternative to toggle buttons; as a Button whose label flipped between "Show selected"
  and "Show all", nothing announced whether the filter was ON, where a chip carries a real selected state and a reader
  says "selected". The label is "My languages", NOT "Show selected", because the chip already publishes `selected` and
  a label containing the state word announces it twice - what Google's RedundantDescriptionCheck reports - and WCAG
  2.5.3 forbids fixing that by changing only the contentDescription, so the visible text changed with it. "My
  languages" also says what the filter leaves on screen.
- THE CHIP'S CHECK SITS IN THE LABEL SLOT, not in leadingIcon (2026-09-30). Material animates leadingIcon in and out
  with AnimatedVisibility, whose fade is a graphicsLayer, and graphicsLayer is a semantics node: a SELECTED chip had a
  semantics child, its role and name went to fake child nodes, and a reader that looks only at the focused node lost
  both. The label slot is a plain Row - icon with no description, label drawn - so the chip stays ONE node. Same icon,
  same size, Material's 8dp label spacing.
- THE KEYBOARD'S OWN SEARCH KEY DOES WHAT THE FIELD IS FOR (2026-12-27): with no IME action, the action key on a soft
  keyboard and enter on a hardware one both did nothing, so the only way out of the field was to reach for the list.
  The magnifier is the one icon in this app that is load-bearing rather than decoration - Material's own search
  pattern - and its contentDescription is null on purpose, because the field is already named by its label. The clear
  button is offered only once there is something to clear, and its name goes on the IconButton while the FIELD stays
  without a contentDescription (EditableContentDescCheck).
- THE EMPTY RESULT IS A STATE, NOT SILENCE: a blind user who mistyped heard nothing at all and could not tell the
  filter from a frozen screen. Nothing to list at all is its own state (2026-12-16), which used to read "No languages
  match your search." with nothing typed.
- THE HEADING, THE NOTE, THE THREE ACTIONS AND THE SEARCH FIELD ARE NOT MEMBERS OF THE LANGUAGE COLLECTION: a
  LazyColumn publishes collectionInfo covering everything it holds, so as item {} entries they were counted as rows
  and shifted every language's reported position. Keeping them fixed also keeps search and select-all reachable
  without scrolling back through 130 languages.
- THE HEADER IS CAPPED AND INDEPENDENTLY SCROLLABLE, so a large font scale cannot squeeze the list to nothing. Its
  natural height is about 235dp, so the cap is never reached at the default scale; past roughly 1.5x the header
  scrolls within itself. The cap adapts because 280dp is most of a LANDSCAPE phone - compact height is anything under
  480dp - where a fixed 280 left the list a sliver on exactly the window where it is hardest to use; on a short
  window the header keeps 140dp.
- THE REGION COMES FROM THE DEVICE, NOT THE SCAN: Locale.getDefault() is what the user set, and which languages belong
  to it has to come from the voices, because LangEntry has no country and rebuildFromScan de-duplicates on
  getDisplayLanguage(), so en_US and en_IN are one row. The device region's languages are listed first and everything
  else below, splitting AFTER the search and filter so both groups follow them, and grouping happens only when there
  is something on both sides.
- A ROW IS ITS LANGUAGE, NOT ITS POSITION (2026-12-26). Without keys the row at position N is position N, so a tick, a
  reader's focus and the scroll anchor all stay at the position when the search or a filter adds or drops a language
  above them - and a tick that lands on another language turns one off while turning another on. rowKeysOf() is the
  same key the configuration list uses.
- THE LIST'S ANNOUNCED COUNT IS OVERRIDDEN, because the count LazyColumn publishes for itself would include the two
  group headings.
- AN APP IN DUAL LANGUAGES MODE is offered the two languages that mode reads, the Dual view of the same list kept in
  memory rather than a second list put in its place; an app's ticks are its own, and an app has no required languages,
  so its languages are those it had in their order followed by the new ones in list order.

SIXTY-FOURTH SLICE (2026-12-26): VoiceScreen.kt: the slider, its buttons and the app's own screen, 83 comment lines
out, 48 in, no code line touched.
- Why the label is spelled out as a contentDescription here, and why the children are silenced, read from the androidx
  source: a merging node's replacedChildren is never empty, and the delegate assigns contentDescription only when it
  is - and getInfoText reads the node's OWN config, which a merging container has none of. So a menu item carries NO
  name of its own; the label lives on the fake child nodes Compose emits, which TalkBack walks and a reader looking
  only at the focused node does not - the "button, button, button" of another screen reader. contentDescription here
  makes Compose emit the clobbering fake node, and the Scanner reads it back on device; clearAndSetSemantics stops the
  double announcement but does NOT remove the child. The delegate's lines: CODE_NOTES, "the menu item's name".
- THE SLIDER IS AUTOTTS'S OWN MECHANISM, AND AOSP'S (owner, 2026-09-10: "han bilkul kar dijiye AutoTTS slider"), read
  out of c3/k.java and AbsSeekBar: the range runs 0..max (AutoTTS never calls setMin), the floor of 10 is a SNAP-BACK
  enforced inside the change callback and not part of the range, +/- move by five, and one swipe is AOSP's own
  (getMax() - getMin()) / 20 - a whole 25 on 0..500. The value is written straight into the live LangStore entry. THAT
  ZERO IS LOAD-BEARING, and the reason is worth keeping: with the range starting at the floor (10..500) the increment
  was 24.5 and an Int cannot keep the half, which is the "aage piche ho jata hai" the owner heard on 2026-09-02.
  Starting at 0 makes every increment whole, so the hand-written setProgress override that worked around it is gone.
  Do not reintroduce a step size of ours here without the owner saying so. The AutoTTS and AOSP line numbers, and
  every figure: CODE_NOTES, "the slider". Said by the switch AND drawn under it, so there is one string rather than
  two copies that can drift apart.
- THE MINUS AND PLUS BUTTONS' NAMES ARE WHOLE STRINGS (owner, 2026-11-20): they were "Decrease " + the slider's name
  lowered in the phone's language. A translation then had to take a lowered word into its sentence -- German writes
  its nouns with a capital ("Geschwindigkeit"), and other languages change the word's form or order -- so each button
  has its own string in strings.xml.
- The Slider below is already named `label`, so this heading was a second node speaking "Speed" right before "Speed,
  100 of 500" -- the same duplicate-speakable-text problem as the dropdown label. Same option-label treatment as every
  other control (owner, 2026-09-17): already bodyMedium, so only the colour moves to `primary`.
- MATERIAL'S ICON BUTTON, not a text button holding a "-" (owner, 2026-09-29: components, not hand-made ones). The
  glyph is Material's own "remove" icon, taken verbatim from google/material-design-icons. The name goes on the BUTTON
  and the icon stays without one, which is the pattern every icon button in this app uses and why: an Icon with no
  description adds no semantics node, so the button has no children, and the delegate puts both the Button role and
  the name on the node a screen reader focuses -- for TalkBack and for a reader that looks only at that node. (A text
  child is what used to keep the role off it.)
- MATERIAL3 1.5.0's SLIDER TAKES A SliderState (BOM 2026.11.01, 2026-11-20): the value-and-callback overload is
  deprecated, and allWarningsAsErrors stops the build on it. Read in 1.5.0's Slider.kt: with an onValueChange the
  state is NOT written by a drag or a screen reader's setProgress (dispatchRawDeltaInternal and sliderSemantics call
  onValueChange instead), so the value stays the caller's -- the -/+ buttons, Default and the next language all move
  it -- and the state is told it on every composition. That is the deprecated overload's own body, word for word:
  `remember(steps, valueRange) { SliderState(value, steps, valueRange) }` then `state.value = value`. sliderSemantics,
  the swipe increment and our state description are unchanged (read in the same file). 0, not SLIDER_MIN -- AutoTTS
  never calls setMin, and starting at zero is what makes AOSP's range/20 increment a whole 25 / 5 / 10.
- `total` and `onNavigate` let the screen walk the same language list the Configuration tab shows, so several
  languages can be set up one after another without going back each time. testTtsProvider stays last so the existing
  trailing-lambda call site still reads naturally. THE SAME SCREEN FOR AN APP (owner, 2026-11-10: "voice setup wali Jo
  screen Hai vaise hi aani chahie Jaise configuration Mein Aati Hai ... Sabhi TTS drop down list mein ... sare option
  Sab Kuchh"). With `appPkg`, langIndex walks the app's own languages and every control writes that app's voice for
  the language (LangStore.appVoice, looked up afresh each time, the object the service reads) instead of the
  language's main one: the same rows -- "*Disabled" and every voice -- the variant, Test, the three sliders, Default,
  Backup TTS (the app's own), Dedicated engines (one switch for the whole app, as here) and Previous/Next. "*Disabled"
  in an app means no voice of the app's own: the language keeps its main voice there. Without `appPkg` nothing
  differs.
- Once per row list (a pick makes a new one), not on every redraw: a slider step redraws this screen, and each name
  asks ICU for a country's name. Keyed on the engine-unavailable mark as well as the rows: a mark can arrive from a
  scan without the row list changing, and a mark that does not appear when the condition does is the silent failure
  this sentence exists to fix. The counter moves whenever a mark is set or cleared (EngineFinder).
- Name the heading after the language you opened. It used to read the generic "Voices", so the only thing saying which
  language these voices belong to was the window title -- announced once on entry and easy to miss while setting up
  several languages in a row. Same fix, same reason, as the Mode settings heading. In an app it names the app too, so
  the screen says whose voice is being set.

MODES SCREEN SLICE (2026-12-27): ModesScreen.kt, 23 comment blocks, 109 comment lines out, 58 in, no code line
touched. Stripped of comments the file is identical to the tip. The blocks here carried the mode list's rules, and
they were recorded nowhere else.

- THE FOUR ROWS AND THE TWO HIDDEN MODES. The list offers Dual, Auto, Mixed and Multilingual; "none" is never a row and
  a stored "none" resolves to "auto", which the caller writes back, so the stored mode and the visible one never
  disagree. "Google TTS" is NOT mapped (owner, 2026-08-27): LangStore.loadMode reads `auto_mode` with a default of 3 -
  AutoTTS's own c3.n.o - so a fresh install on a device with Google TTS starts in Google mode, and AutoTTS starts there
  too with its Google radio gone from the layout ("vahi Google wala selected rahana chahie, bus visible nahin hona
  chahie"). An earlier version mapped google to auto here and wrote it back; that stopped the app ever sitting in
  Google mode, which is a real behaviour change and not ours to make. The mode is hidden, not converted. The same two
  are HIDDEN_MODES, one list read by the row loop and by MainScreen's settings FAB, so the button cannot outlive the
  row it belongs to. Both still exist in the store and in the service; only the UI refuses to show them. And because
  google IS the default on a fresh install, the list then shows no checked radio at all - AutoTTS's own radio is
  android:visibility="gone" in fragment_modes.xml and setVisibility is never called on it.
- WHY THE MODE'S SETTINGS ARE A FAB (owner, 2026-09-09: "har ek mode ka jo settings button aata hai ... thoda upar ki
  taraf hai ... jahan per FAB button aata hai, bottom right corner per, vahan per hona chahie ... jo bhi mode mein
  change karunga uske hisab se vah button vahan per change hoga"). It used to sit right-aligned on the SELECTED
  radio's own row, so its position moved every time the mode changed - beside Dual on one visit, beside Multilingual on
  the next. A control that moves is the hardest kind to find again. Material's own definition is what makes the FAB the
  right component: a FAB "lets the user perform a primary action" and is "typically found anchored to the bottom
  right". `onModeChanged` is what keeps it honest, because the radio writes the mode straight to the store and this
  screen cannot learn about it by re-reading the store on a refresh key.
- A LANGUAGE PICKED HERE IS TICKED AT ONCE (2026-11-21). Every picker on this screen chooses a language the mode needs
  (LangStore.requiredLangs) and the list ticks those - but only when it is built again, on the next screen; until then
  an unticked language stayed off and its text went to another voice. It is ticked now and saved like a tap on the
  Languages screen.
- THE READING GROUPS: a radio group rather than a dropdown (owner, 2026-08-27), because four options are small enough
  that a list is faster than opening a menu. `title` is a real heading - a plain Text with heading(), not a
  SectionHeader - so a reader can jump between the three groups instead of swiping through twelve rows, and it is the
  only thing naming the group. A row is named by its OPTION ALONE: the first version carried the group name on every
  row for Google's DuplicateSpeakableTextCheck, and the owner used it and rejected it (2026-08-27) - hearing "Numbers,
  Numbers, Numbers" down the list is noise. Answer a duplicate-name warning with the headings, never with the prefix.
  The four options and their order are AutoTTS's number_mode_* strings and the index written to each static is what
  d0.t re-types a segment with: 0 auto, 1 primary, 2 secondary, 3 specific. Neither may be reordered.
- NO SectionHeader ON THIS SCREEN, in two places, for the same reason and by the owner's word (2026-09-03: "yah dono
  heading ko hata do"). "Numbers, punctuation and emojis" was a second level over three groups that already carry
  headings, and heading navigation stopped on it before every group; "Preferred languages" only repeated two dropdowns
  that are named in full. The 2026-09-16 change to how a SectionHeader is drawn does not reopen either: the objection
  is about NAVIGATION, not the look.
- NO setTitle ANY MORE. The window already has a title from the manifest and a reader speaks a window's title when the
  window appears; changing it during onCreate produced a SECOND window-state-changed event and therefore a second
  announcement, which is the doubling the owner reported on 2026-09-04. The mode's own name is not lost - it is the
  screen's first heading, "<Mode> settings", which is where the reader lands.
- THE ROW IS `selectable`'s, with the name added last as a clearing node (INVARIANTS #7), the same shape as
  SettingSwitch in AdvancedScreen.kt; the group's position announcement comes from the selectableGroup above it. The
  option label is bodyMedium in `primary` (Primary80 #D0BCFF, 12.32:1) while the group's title keeps titleSmall in
  onSurfaceVariant, because that one is a heading and not an option.
- The 88dp bottom padding is the FAB's clearance, the same measure the Configuration list gives its own floating
  button, so the last mode's description can be scrolled out from under it. onRadioButtonClicked assigns
  CommonSettings for every mode except google, which leaves it at the layout's gone, and ReadingSettings the same.

SIXTY-FIFTH SLICE (2026-12-26): MainActivity.kt: the swipe distance, the tabs, the mode button and the bar, 104
comment lines out, 53 in, no code line touched.
- How far a horizontal drag must travel before it counts as a tab swipe. RESTORED 2026-09-17 at the owner's request --
  "ye swiping wala aapne hataya hai, vah fir se laga do yaar, tab jo hai vah swipe nahi ho rahi hai". It was removed
  earlier the same day on their instruction that navigation is TalkBack's job; they have tried it without and want the
  gesture back. Stated in DP and converted with LocalDensity at the point of use, because a draggable reports RAW
  PIXELS and a raw-pixel constant is a different physical distance on every phone. The old 150f was about 50dp on an
  xhdpi screen, 100dp on hdpi and 37dp on xxhdpi, so the same flick changed the tab on one device and not on another.
  48dp is Material's own minimum touch target, comfortably past the ~8dp touch slop `draggable` has already absorbed
  before it reports anything, so a wobble while scrolling vertically cannot reach it. Voice setup's swipe between
  languages uses the same distance (owner, 2026-10-29), so one flick means the same on both screens.
- THIS SCREEN SCANS NOTHING (owner, 2026-11-19: "jitni bhi double double scanning Jagah Jagah per ho rahi na vah Sab
  Hata Dena sirf ek hi Jagah per scanning honi chahie vah bhi Ram Ke Andar"). It started a scan of its own in every
  onCreate -- a rotation and every return to the app included -- although the process already held one; there is one
  scan now, in the background, in EngineFinder, and this screen shows what it left in memory (EngineFinder.scanState).
  Only a process with no finished scan at all shows the scanning page, and that page waits for the same scan. The
  screen's lifecycle (EngineFinder.mainScreen) tells the scan when its result may be applied and when the user came
  back from installing voices.
- Core-ktx's Drawable.toBitmap, not a hand-rolled Bitmap + Canvas. It does two things the hand-rolled version did not:
  it RESTORES the drawable's original bounds afterwards instead of leaving it resized, and it returns a
  BitmapDrawable's own bitmap directly when the size already matches -- which is the API 24-25 launcher icon, where
  our version allocated and redrew for nothing. The explicit width and height keep our own fallback for a drawable
  that reports no intrinsic size; they are also toBitmap's own defaults, so passing them changes nothing when the icon
  is well behaved.
- NotificationManagerCompat answers the question for every Android version with one call: from 33 it is false until
  POST_NOTIFICATIONS is granted, and below 33 there is no permission to ask for, so it is true unless the user blocked
  notifications themselves -- no version branch needed. InlinedApi is suppressed because the library already does the
  version check lint asks for: below 33 the launcher's ContextCompat.checkSelfPermission answers POST_NOTIFICATIONS
  from areNotificationsEnabled(), and ActivityCompat.requestPermissions REMOVES it from the request ("notification
  permission doesn't exist before T", androidx.core's own source), so an older phone is never shown a dialog for a
  permission it does not have.
- FOUR TABS (owner, 2026-12-09: "Pura Ek tab Hona chahie configuration tab usmein yah Sare tab hone chahie ... Upar ki
  taraf ... pahla system wala Hoga Uske Bagal Mein app voice wala", and "download voiceis wala uska alag se tab
  rakhiye"): Modes (named Main Settings until 2026-12-10, owner: "Modes rakhna hai"); Configuration, which holds
  System voice configuration and App voice configuration as its own two tabs at its top; Download voices (it was an
  item of the three-dot menu); and Advanced. About and help is in the three-dot menu (2026-12-08), and the donation is
  part of its page (2026-12-09).
- Reading the mode is cheap; the language list is NOT (it rebuilds LangStore and commits), so it is built inside the
  Configuration page instead, which the pager composes only while that tab is showing -- the same moment
  ConfigurationActivity used to do it in onResume. A `var`, because the Modes tab changes the mode without bumping
  modeRefresh -- it writes the store directly -- and BOTH floating buttons depend on the answer: the Main Settings one
  names the mode whose settings it opens, and the Configuration one is hidden for dual. Re-reading the mode on the
  refresh key alone left each of them one mode behind.
- The selected mode's settings, in the corner rather than on the selected radio's own row, where the control moved
  down the list every time the mode changed. The VISIBLE label is the short "Settings" while the ACCESSIBLE name is
  the whole "<Mode> settings" - the screen it opens uses that same string as its first heading. WCAG 2.5.3 asks the
  name to CONTAIN the visible label, which it does; the visible label stays short because an extended FAB is one line.
  A MODE THAT IS NOT A ROW GETS NO BUTTON EITHER (owner, 2026-09-09: "Agar Google hidan hai Google mod to uska button
  bhi hidan Hona chahie"), and the test is derived from the same list ModesScreen walks, so a mode unhidden there
  cannot leave this button behind. What it costs: Google mode's "Select preferred language" is unreachable while
  google is in force - the owner's standing decision for this mode. The WCAG history, the Add-language FAB mismatch
  and the 29-character figure: CODE_NOTES, "the mode button".
- BOTH FABs MOVED BACK TO THE CONTAINER PAIR (owner, 2026-09-17), which is also Material's own default for a FAB. They
  were pinned to `primary`/`onPrimary` because the BASELINE `primaryContainer` (#4F378B) measured 1.28:1 against the
  page and the FAB shipped effectively invisible -- the bug the first device test of the Compose migration found. The
  theme now sets `primaryContainer` to #6750A4, which is 3.26:1 against the black page with a 6.44:1 white label, so
  the reason for the override is gone and this is the same dark-purple-and-white every other button in the app draws.
  Stated rather than left to the default, so a future scheme change cannot make it invisible again without this line
  being read.
- THE BAR IS ALWAYS COMPOSED NOW, AND DROPPING IT ON A SHORT WINDOW BECAME A REAL REGRESSION THE MOMENT IT GAINED
  ACTIONS (found in review, 2026-09-17, before it shipped): `if (!compactHeight)` was right while the bar held only a
  title, and wrong once the overflow menu became the app's ONLY route to About and the system TTS settings - on a
  landscape phone the bar vanished and took both with it. The guidance still holds for a bar that is only a title, not
  for one that is a destination; 64dp is what a short window pays to keep two screens reachable. Google's worked
  example, evIsCompactHeight's 480dp and why the emulator test could not catch it: CODE_NOTES, "the bar is always
  composed".

SERVICE SLICE E (2026-12-28): EasyVoiceTtsService.kt, the sound's route and the hand-over. 6 comment blocks, 49
comment lines out, 10 in, no code line touched: stripped of comments the file is identical to the tip. One
behaviour - which sink carries a Piper chunk, and which engine is named when a chunk cannot be spoken at all.

- A VOICE EASY VOICE SPEAKS ITSELF - PIPER'S (owner, 2026-11-25): the chunk is spoken inside the service by
  PiperEngine, with the same utterance id, listener, commit and rate, pitch and volume an engine's chunk gets; its
  end comes from its own track (onDone at the last frame), and a failure is handed over exactly as an engine's is
  (onError -> handOver -> another engine for this chunk). Nothing here is a second speaking path: what differs is
  only who makes the sound.
- THE SAME COMMIT AS AN ENGINE'S SPEAK, WRITTEN AS `live` AND NOT AS THE ENGINE COMMIT'S LINE. An interrupt before
  it and nothing is spoken; after it, onStop finds speakingPkg = this engine and stops it up to this utterance. It
  is written as `val live = ...` on purpose: the engine commit's `!= ... false` line is the line
  tools/check/selftest.sh breaks to wake invariant #30, so a second copy of that exact expression here would take
  the hit instead of the engine's line and the check would name the wrong site (as it did on 2026-11-19). A twin of
  a line a check breaks is not that line.
- THE SOUND GOES STRAIGHT OUT OF THE SERVICE (owner, 2026-12-22: "jo Piper direct player mein baj raha hai ... wo
  direct service ke through hona chahiye ... player mein latency aati hai"). The callback is ONE stream at ONE rate
  for the whole utterance and has no "played" event, so it can carry Piper only when nothing else will be spoken in
  this utterance: the queue is empty after this chunk (a screen reader's label is exactly that), no chunk is queued
  ahead, and nobody has started the callback yet - a started one has its rate fixed, by the late-stop probe or by an
  engine's keep-alive. A pitch other than the request's own stays on the player, the only one of the two that can
  bend it. The per-voice volume only: the request's own volume is applied by AOSP to the client's track
  (KEY_PARAM_VOLUME), and applying it here as well would square it. Everything else about the Piper path is
  unchanged.
- AT 100% THERE IS NOTHING TO MULTIPLY (owner, 2026-12-23: "stop processing the same audio twice"). The sink exists
  to apply the per-voice share to every sample; at 100% that share is 1, so writeToCallback takes a branch with no
  multiply at all. Below 100% the multiply stays, because on this path it is the ONLY place the per-voice share is
  applied, so it is not duplication and removing it would change the sound. The direct path is therefore NOT gated
  on the volume: a voice with its own volume keeps the fast path rather than being sent back to the player.
- AFTER A PIPER CHUNK IS TAKEN, THE NEXT CHUNK'S LANGUAGE LOADS WHILE THIS ONE IS MADE AND PLAYED - the same
  prefetch an engine's chunk gets once speak() has returned (see the language prefetch entry).
- THE ENGINE THAT FAILED IS THE CHUNK'S OWN (2026-11-11). For a chunk spoken with an app's voice that is the APP's
  engine, the one the forced load could not use. Naming the main setup's engine for the language instead kept the
  app's dead engine in the search, took the main engine - often the best backup - out of it, and for a language
  with no main engine (an app may have any language) named "" and retried nothing at all.

SIXTY-SIXTH SLICE (2026-12-26): MainActivity.kt: the tab row, the page and the tab label, 84 comment lines out, 47 in,
no code line touched.
- NOT DRAWN DURING THE SCAN (owner, 2026-09-17: "jab language aur voice scan hota hai ... tab to koi tab vagaira kuchh
  nahin aata to fir More option ka button kyon aata hai"). They are right, and it is the rule the rest of this screen
  already follows: the tab row is `if (!scanning)` and so are both FABs. The scan screen is deliberately ONE thing --
  a headline and a polite live region naming the engine being read -- and a control that leads somewhere else does not
  belong on it. The bar was the only thing left ungated, because it held nothing but a title until the menu was added.
- EVERY TAB ON SCREEN, every one where it is (owner, 2026-12-03: "screen per 5 tab completely dikhni chahie Kyunki
  Yahan per screen reader user hai ... Jaise four tab dekh rahi thi vaise 5 tab bhi"): explore by touch finds a tab
  only where it is drawn, so a scrollable row (the last tab off the screen until scrolled to) was rejected. Four tabs
  again since 2026-12-08 (About and help is back in the three-dot menu); the row stays fixed. A PRIMARY row, not
  TabRow (deprecated since material3 1.4.0): these are the app's top-level destinations, the PRIMARY tab row in the M3
  spec. FIXED: PrimaryTabRow gives every tab an equal share of the window's width on any screen -- a phone, a tablet,
  a TV -- and each label takes the size that fits its share by Compose's own text auto-size (MainTab below; owner:
  "compose ka ... Jo automatically size Tay ho sakti hai screen ke hisab se").
- A plain Box, NOT a HorizontalPager, and this is a hard rule: a pager is a scroll container, and the Compose delegate
  makes every scroll container auto-scrollable for TalkBack - so reading past the last row jumped to the next tab and
  reading back past the first jumped to the previous one. Setting userScrollEnabled = false removes that action and
  also pageLeft/pageRight and the two-finger swipe with it: one switch, both jobs. A Box publishes no scroll semantics
  at all, so the page is a boundary; draggable adds none either (unlike scrollable) and still sees the swipe, which
  TalkBack forwards as ordinary touch. One flick moves exactly one tab. THE SWIPE IS BACK (owner, 2026-09-17: "vah fir
  se laga do yaar"): it was removed the same day as "navigation is TalkBack's job", tried without, and wanted back.
  The tabs remain real role-Tab controls, so this is an ADDITIONAL way to move. The delegate's own lines and the
  auto-scroll role set: CODE_NOTES, "a Box, not a pager".
- THE FAB'S ICON AND LABEL, through Material's CONTENT overload of ExtendedFloatingActionButton (owner, 2026-09-30:
  every reader, fast swipes read in full). The icon + text overload wraps its label in its own
  `Row(Modifier.clearAndSetSemantics {})` (material3 1.4.0, FloatingActionButton.kt), which is a semantics CHILD of
  the button -- so the button's role and name went to fake child nodes, not to the node a reader focuses. Here the
  icon has no description and the label is only drawn, so the FAB has no children and is ONE node. 12dp between them
  is Material's ExtendedFabEndIconPadding, private in that file. Also the per-app screens' floating buttons
  (PerAppScreens.kt).
- ONE TAB OF THE MAIN SCREEN (owner, 2026-12-03; four tabs since 2026-12-08): material3's Tab as material3 builds it,
  with two things from the library changed, both read at the source. The label is a Text with Compose's own auto-size,
  because material3's text slot pads the label 16dp each side and leaves 40-50dp of a phone's fifth - and a Text
  inside material3's Tab is a semantics CHILD, so the role lands on a fake node TalkBack walks and other readers do
  not (INVARIANTS #7). The NAME goes LAST, as a clearing node, the pattern every list row here uses: semantics merge
  tail to head, so the clear drops the icon and the label and the selectable still writes the role, the state and the
  click on top. One node, named by the title alone and no ", N of M" - the delegate derives that itself (owner,
  2026-09-09). The Configuration tab's own two tabs are this tab too, in a SecondaryTabRow with no icon. The owner's
  words, the library line numbers and the colours: CODE_NOTES, "one tab".
  ==========================================================================
- THE TAB LABEL'S SIZE: Compose's own text auto-size, whole words only. TextAutoSize.StepBased (foundation 1.13.1,
  TextAutoSize.kt) finds the biggest size at which the text stays inside its box and its maxLines. A word wider than
  the line does not count against it: the line breaker splits the word over two lines (a desperate break) and the text
  still "fits" -- with a larger font setting a phone's fifth showed "Advanced" as "Advance" / "d". So this is
  StepBased's own search (halving the range down to one step, then one step up if that still fits), with one more
  test, from the library's own measurement of the longest word at the size tried:
  MultiParagraphIntrinsics.minIntrinsicWidth ("the width for text if all soft wrap opportunities were taken") must fit
  the line. TextAutoSize is the library's interface for exactly this (its KDoc: lay out "text with different font
  sizes and do certain logic depending on whether or not the text overflows"); StepBased's own test is private and the
  layout scope is sealed, so its search cannot be handed this test. No width of ours: the tab's width comes from
  PrimaryTabRow, the sizes from Material's type scale. The floor (6sp) is reached only where the text cannot fit at a
  larger size -- a large font setting on a narrow phone -- and the label is then ellipsized; the size picked is
  otherwise always the biggest that fits. ==========================================================================

SERVICE SLICE F (2026-12-28): EasyVoiceTtsService.kt, the engine's commit and whoever comes second. 4 comment blocks,
35 comment lines out, 9 in, no code line touched: stripped of comments the file is identical to the tip. One
behaviour - the order between this chunk's speak and an interrupt of it, and what is done once the speak returns.

- THE COMMIT (owner, 2026-11-04: "stop wala sahi tarike se nahin hai"). The speak is issued under syncLock, the
  monitor onStop releases in, so the two are ordered: an interrupt first and this chunk is not spoken; this first and
  onStop reads speakingPkg = this engine and stops it. The checks above it (and the two at the top of speakChunk) left
  a window where onStop could read speakingPkg before it was set, stop nothing, and the chunk played on. speakingPkg
  also names whose death would strand this utterance, so it is set BEFORE the call: a process that dies during
  speak() is still matched by onEngineProcessGone.
- THE SPEAK ITSELF IS UNDER THE WRAPPER'S SPEAK LOCK, stamped with the generation that flushed it
  (EngineWrapper.flushedGeneration): a late stop for an older utterance sees the stamp and leaves this one alone.
- WHOEVER COMES SECOND STOPS IT. An interrupt after the commit queued a stop of this engine, and the stop thread can
  take speakLock before this speak does - that stop then found nothing and the chunk would play on. isFlushed is set
  by an interrupt (onStop, or the reader's empty utterance after it); seen after the speak, the engine is stopped
  again. The stamp is onStop's own, so it cannot cut a newer utterance.
- THE POST AFTER A TAKEN CHUNK IS MADE ONLY WHEN A CHUNK IS WAITING (owner, 2026-10-14: "aur bhi aisi chijen ...
  faltu mein time badhati hogi ... usi jagah per"). The engine has the chunk, and everything until its last word is
  free time to load the next chunk's language and, on this same engine, to hand it over with QUEUE_ADD - so it starts
  now, not at onStart. Posted, because the speak thread is the one thread that owns the prefetch slot and the ahead
  chunk. prefetchNextLanguage and queueNextAhead both return at once on an empty queue, so for the last (or only)
  chunk - every swipe over a one-language label - the post woke the speak thread to do nothing at the moment the
  engine starts speaking. Nothing can refill the queue behind this check without posting itself: retryChunkElsewhere
  speaks (and so posts) the chunk it puts back, and a chunk queued ahead exists only when one was waiting. A chunk that
  was TAKEN BACK is not one of these: it started only because the chunk in front of it failed, and it is spoken again
  later, so nothing is loaded ahead of it.

SIXTY-SEVENTH SLICE (2026-12-26): VoiceRows.kt: the rows, the configured voice first and the sample, 91 comment lines
out, 47 in, no code line touched.
- THE ENGINE'S WHOLE NAME (owner, 2026-09-29: the component's way, not a hand-made one). This used to be
  abbreviateEngineName's "Speech ... Google" -- AutoTTS cut the name by hand because its Spinner row was one line
  wide. Compose's Text wraps a long label by itself, so the name is shown and read whole, with no "..." for a screen
  reader to speak. Rows of one weight are in the alphabetical order of that whole name (sortedRows). The null row is
  "*Disabled" on every voice screen, an app's included (owner, 2026-11-10: "voice setup wali Jo screen Hai vaise hi
  aani chahie Jaise configuration Mein"). In an app it means no voice of the app's own: the language keeps its main
  voice there.
- AN ENGINE THE PHONE WILL NOT CONNECT TO SAYS SO, HERE, WHERE IT IS CHOSEN (owner via main, 2026-12-23). The engine
  stays listed and stays choosable -- dropping it is what made Google vanish before -- but its row carries the
  sentence, and because this is the row's own text a screen reader speaks it when the row is reached and again when it
  is chosen. The mark is cleared by the next scan that reads the engine (EngineFinder.unavailableEngine). THE REASON
  PICKS THE SENTENCE (owner via main, 2026-12-23). They are two different situations with different advice: one is
  only the engine's own developer's to fix, the other can change on its own.
- AN APP'S VOICE FOR A LANGUAGE (per-app voice, owner 2026-11-10): the same rows as the language's own screen -- the
  same voices, the same Google-mode filter, the same order -- and the "*Disabled" row, which here means no voice of
  the app's own (the language keeps its main voice in the app). An app has no required languages, so that row is
  always offered. The app's chosen voice is pinned first exactly as a language's is (pinConfigured); with none chosen
  the "*Disabled" row is. Nothing here touches currentVoiceRows, currentVoiceChosen or the weights: those describe the
  language's MAIN setup, and persistVoiceSetup writes them back as such.
- ToIntOrNull, and a try, because this reads STORAGE rather than a literal: `.toInt()` threw NumberFormatException on
  anything that is not a number, and reading the key as a string throws ClassCastException if it was ever stored as a
  number. Both land inside the Voice setup screen's composition, so they are a crash on a screen the owner opens once
  per language. 1000 is what a MISSING key already answers -- "unranked" -- so a corrupt entry now sorts last instead
  of taking the screen down, and valid data behaves exactly as before.
- ROWS OF ONE WEIGHT IN THE PHONE LANGUAGE'S ALPHABETICAL ORDER OF THE ENGINE NAME THEY SHOW (owner, 2026-11-20: "jo
  Collator jaisi aur bhi classes ... sab kar do"): java.text.Collator's own keys, as the language list
  (LangStore.sortedByName) and the Add app list are sorted. It compared AutoTTS's abbreviation of the name -- cut for
  a one-line Spinner, "Speech ... Google" -- letter by letter, ignoring only case.
- THE CONFIGURED VOICE IS ALWAYS THE FIRST ROW (2026-09-23, owner: "Google ... uska voice sab ko chala jata hai ...
  aisa kuchh karo ki vah jaaye hi na"). The first row IS the selection: the screen shows it as the chosen voice, and
  LangStore.persistVoiceSetup writes it back as "<iso3> = <pkg>#<locale>" on every save of Voice setup -- its onPause,
  and before EVERY Previous/Next. The rows were built only from what the last scan could read and ordered only by the
  stored weights, so whenever the configured engine was not read (Google failing a scan, a process restored straight
  onto this screen with no scan in it) or its weight was missing, some other row came first and was written over the
  configuration. Walking the languages with Next did that to every one of them in a row -- all of Google's languages
  reassigned or disabled without the owner touching anything. So the stored configuration decides the first row: the
  matching row is moved up, and a configured voice the scan did not return is shown anyway, marked as not found.
  Persisting then writes back exactly what was stored. Only picking a different voice (moveToFront) changes the
  configuration. With nothing configured the weight order stands, as before.
- A VARIANT IS ONE ENGINE'S VOICE NAME (2026-11-11). Picking another voice used to leave the variant of the one before
  it in place: the new voice's variant list then opened on a name that voice does not have (variantsFor puts the saved
  variant first, whatever it is), and the engine was asked for a voice it does not know and fell back to its default.
  False when the first row is a voice that does not offer `variant`, so the caller goes back to *Default; a variant
  the new voice does offer stays.
- THE SENTENCE IS THE ENGINE'S OWN, AND ONLY THE ENGINE'S (owner, 2026-11-20: "auto TTS wala ... test ke liye alag se
  ... text ... uski koi jarurat hi nahin hai ... jo engine hai vahan se hi directly ... direct uthao"). The table of
  sentences of our own (AutoTTS's c3.f0, SampleTexts.kt) is gone. See EngineSample for why asking is an activity round
  trip. `sampleProvider` answers three ways, and the middle one is what makes the window change happen at most once
  per language: a non-empty string -> the engine's own sentence, speak it ""                 -> asked already, the
  engine gave none (or one in another language's script): nothing is spoken, and onNoSample says so null
  -> it has gone to ASK; do not speak, it will call `retry` when the answer lands With no provider there is nothing to
  ask, so nothing is spoken either. `retry` is this same call with this same arguments, so the second pass finds the
  cache populated and speaks. It cannot loop: the provider always writes the key before replaying, even when the
  engine answered nothing. `variant` is the voice's variant (the language's own, or an app's); `appPkg`, on an app's
  screen, rides in the prefix as a fifth field so the service reads the rate, volume and pitch from that app's voice.

SERVICE SLICE G (2026-12-28): EasyVoiceTtsService.kt, a client re-bound behind our back. 2 comment blocks, 35 comment
lines out, 3 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - the
check made on the client that is about to speak, and why that is the only place a re-bind can be seen.

- A CLIENT CAN BE RE-BOUND BEHIND OUR BACK, AND THIS IS THE ONLY PLACE THAT CAN SEE IT (2026-09-23, from AOSP's
  TextToSpeech.Connection). Every ordinary client call - speak, stop, setLanguage, setVoice, getVoices - goes through
  runAction with reconnect = true:
      } catch (RemoteException ex) {
          Log.e(TAG, method + " failed", ex);
          if (reconnect) { disconnect(); initTts(); }
          return errorResult;
      }
  So a call that lands on an engine as its process dies (DeadObjectException, a RemoteException) makes the framework
  run initTts() AGAIN, with the same useFallback = true the init listeners guard against - and this time
  mInitListener is already null (dispatchOnInit clears it after the first init), so NO listener of ours hears about
  it. If the engine is not installed at that instant, which is what an update looks like, the client comes back bound
  to the default engine: Easy Voice. The wrapper still says state 2 and still names the engine.
- SPEAKING THROUGH THAT CLIENT IS NOT A WRONG VOICE, IT IS A HANG: our own Stub enqueues the chunk on OUR
  SynthHandler, behind the very onSynthesizeText that is parked waiting for it. loadVoice's inline detector cannot
  help when the voice cache says "Do nothing!" and no setLanguage is made, so the check is here, on the client that is
  about to speak. One Field.get per chunk; the Field is cached in EngineFinder.
- THE CURE IS THE ONE EVERY OTHER FAILURE ON THIS PATH ALREADY USES: clientIsDead takes the wrapper out of use and
  asks for the engine's one restore, and this chunk ends through releaseWaitWithoutSpeaking (or goes to another
  engine) so nothing is left parked.
- A CLIENT THIS UTTERANCE'S OWN LOAD JUST FOUND DEAD (clientIsDead sets -1 at once), or one being restored (1), is not
  spoken into: speak() on it can only fail, one binder call later.

SIXTY-EIGHTH SLICE (2026-12-26): AdvancedScreen.kt: the switch rows, the standard button and the capability guard, 82
comment lines out, 44 in, no code line touched.
- Material's list row owns the heights, padding and colours. THE SWITCH ROLE, ON/OFF AND THE CLICK ARE `toggleable`'s
  OWN (owner, 2026-09-29: "jis chij ke liye components available hai vah components use karo"). They used to be
  declared a second time by hand in `evControl`; that is gone. See the note in ComposeTheme.kt. THE DESCRIPTION IS ITS
  OWN FOCUS STOP AGAIN (owner, 2026-09-30: "vah alag-alag chahie jo pahle tha"). On 2026-09-17 it was folded into the
  switch's name so one swipe said both; the owner has asked for the earlier shape back: the switch says its label, the
  paragraph under it is read on the next swipe. Do not fold them together again without the owner asking.
- WHY THE STATE IS NAMED HERE (owner, 2026-10-07: "switch on/off karta hun to TalkBack announce nahin karta ...
  Samsung"). Read in the libraries, not guessed: - Compose UI 1.11+ (1.12.1 here, 1.13 alphas too) announces a toggle
  by sending CONTENT_CHANGE_TYPE_CHECKED -- an Android 16 (API 36) constant -- where 1.8..1.10 sent
  CONTENT_CHANGE_TYPE_STATE_DESCRIPTION. Android 15 and older, and every TalkBack build that does not know the new
  flag (Samsung's), drop it. - TalkBack (google/talkback EventTypeViewClickedFeedbackRule) says nothing on the click
  for a node that HAS a state description, because it expects the STATE_DESCRIPTION change to say it -- and Compose
  gives every Switch one ("On"). So on those phones the click says nothing and the state change says nothing. Setting
  the state description ourselves makes Compose send STATE_DESCRIPTION when it changes (the delegate's
  StateDescription branch), which every TalkBack speaks. The words are androidx's OWN strings -- exactly what Compose
  would have said, in the phone's language -- so nothing is written by hand; only the event changes. lint calls them
  PrivateResource (the aar publishes no public.txt), and its advice is to copy them; that would mean hand-typing
  "On"/"Off" in every language, the thing this avoids. If a future Compose drops them, the build fails to compile here
  -- it cannot fail quietly on a phone -- so the suppression is the safe side.
- `toggleable` is the whole control: the touch anywhere on the row, Material's minimum target, the Switch role, the
  on/off state, the disabled state and the click a screen reader sends. The one thing added is the NAME (INVARIANTS
  #7). THE NAME GOES LAST in the chain, as `clearAndSetSemantics` (owner, 2026-09-30: every reader, and fast swipes
  read in full). Semantics are collected tail to head, so a clearing node at the TAIL resets only what is tail-ward of
  it -- nothing of ours -- and `toggleable`, head-ward, still writes its own role, state and click on top. What the
  clear removes is the row's CHILDREN (label, switch), and with no children Compose emits no fake role/name nodes and
  puts the role and the name on the one node a reader focuses. The system's own toggle tick, from the same
  onValueChange a finger and a double tap both reach -- see HapticFeedback.toggled.
- "INTEGRATE DESCRIPTIONS DIRECTLY WITH EACH OPTION" (owner, 2026-09-17), as one composable rather than as spacing
  repeated at thirteen call sites. The option and the sentence that explains it are now a single call, so they cannot
  drift apart, and the space that binds them -- 4dp to its own description, 16dp to the next option -- is stated once
  here instead of being a number every future row has to remember. With the section headers gone this grouping is the
  only structure the screen has left. The description is drawn as a sibling under the row and read on its own swipe.
- STANDARD SIZE, NOT FULL WIDTH (owner, 2026-09-17: "jo bhi bade-bade buttons hain ... vah buttons bilkul standard kar
  do ... standard size rakh do"). It was `fillMaxWidth()`, so every action on the Advanced tab stretched edge to edge
  and read as a slab rather than a button. Material sizes a Button from its own content plus its own padding, which is
  what "standard" means here, and a wrap-content button is also the shape the touch-target minimum is specified
  against. The 16dp horizontal padding stays -- it is the app's own measure and what aligns this with every row above
  it. NOTHING ACCESSIBLE CHANGED. The name, the role, the click action and the 48dp minimum all come from EvButton and
  are untouched; only the width is. Still its own name rather than a bare EvButton, because the Advanced tab's actions
  share one padding and stating it in one place is what stops the next one drifting.
- THE SWITCH CANNOT READ ON WHILE THE CAPABILITY IS MISSING (J-45, 2026-12-23). On Android 13+ announcements are
  posted as notifications, so with POST_NOTIFICATIONS refused the switch used to show ON while nothing was ever heard
  -- worse than a switch that does not work, because it says it does. The stored choice is kept (the user may grant
  the permission later, and then their choice is honoured); what it is DRAWN as is the choice AND the capability, the
  same question the ask in MainActivity uses (NotificationManagerCompat.areNotificationsEnabled, which answers for
  every version with one call). Re-read on every resume, because the permission is granted or refused in a system
  dialog this screen does not see.

SERVICE SLICE H (2026-12-28): EasyVoiceTtsService.kt, a chunk's own sliders and its utterance id. 2 comment blocks, 30
comment lines out, 4 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
the values a chunk is spoken with, read for the chunk's own language, and the id it is spoken under.

- EVERY CHUNK READS WITH ITS OWN LANGUAGE'S SLIDERS (2026-11-21). The first chunk used to take another language's: in
  Dual mode the request's language (the screen reader's, English), so a Hindi label was read at English's speed, pitch
  and volume and Hindi's sliders did nothing for it; in Auto mode with locale spans, the LAST chunk's - AutoTTS's
  behaviour, and wrong. The Test button's chunk (bypassed) is its own language whatever the mode: in Dual mode
  effectiveLang would read its type, which a Test chunk does not have, as English. The three values come from one walk
  (owner, 2026-10-01: speed, pitch, volume).
- THE UTTERANCE ID IS UNIQUE, AND IT WAS NOT (owner, 2026-09-09: "speech interruption ka problem"). It used to be
  "${utteranceId}_${chunkCounter}", and neither half separates one utterance from the next: `utteranceId` is a static
  read from the caller's params and is literally the string "null" whenever the caller sets none, and `chunkCounter`
  is reset to 1 for every utterance - so two consecutive screen-reader utterances, one chunk each, both spoke under
  the id "null_1". That is why the 2026-09-03 attempt to drop stale callbacks with `id != expectedId` broke
  explore-by-touch instead of fixing it: the check was right and the id was not (the full history is in the onStop
  wait entry above). The generation makes the id genuinely unique, and the guards below then mean what they say.
- THE FRAMEWORK HANDS THIS STRING BACK VERBATIM AND CANNOT ALTER IT: TextToSpeech.speak() passes it as its own AIDL
  argument, not inside params; TextToSpeechService stores it in UtteranceSpeechItemWithParams.mUtteranceId, which is
  protected final on a PRIVATE class of the framework; and every dispatchOn* sends getUtteranceId(). An engine
  implementation overrides onSynthesizeText, never those.

SIXTY-NINTH SLICE (2026-12-26): LanguagesActivity.kt: the heading, the row and the filter chip, 76 comment lines out,
44 in, no code line touched.
- The documented way to mark a heading, and nothing more: a Text with Modifier.semantics { heading() }. A Text is a
  LEAF - the delegate sets info.text from it - so it is already named and focusable, and a contentDescription on it
  only overrides the text it has. Contrast a merged clickable row, where the extra contentDescription IS needed
  (INVARIANTS #7) because the node merges descendants AND has children. The two cases are opposite; do not apply one
  rule to the other. THE SCREEN'S NAME IS SPOKEN ONCE: focusOnOpen gave the heading focus, and a reader has ALREADY
  put its initial focus on the first element of a new window - so it was read twice (owner, 2026-09-04: "Mode settings
  double double announce kyon ho raha hai"). It was added for a heading drawn UNDER the status bar, which the insets
  fix in EasyVoiceTheme solved. DO NOT put it back without a report that the heading is unreachable, and check the
  insets first. THE LOOK IS A QUIET LABEL, NOT A BAR (owner, 2026-09-16): one plain Text, titleSmall 14sp Normal
  onSurfaceVariant, with Material3's own 0.5.sp letterSpacing as the only thing separating it from body text - every
  other candidate is the visual prominence the owner asked to be rid of. Padding is 16.dp to match every other
  element; 16 above and 4 below belongs to the break between sections. Contrast is not argued: it is the pair
  SettingDescription draws everywhere, and AccessibilityChecksTest measures it in both schemes on every CI run. The
  owner's words and the full table: CODE_NOTES, "a heading and nothing more".
- MATERIAL3 1.5.0 (BOM 2026.11.01, 2026-11-20): the headlineContent ListItem is deprecated, and the new one puts its
  own semantics(mergeDescendants = true) AFTER the caller's modifier -- read in 1.5.0's InteractiveListItem -- where
  the clearing node below resets it (Compose UI 1.13.0's LayoutNode.calculateSemanticsConfiguration walks tail to head
  and a clearing node starts the config afresh). The old ListItem's Surface carried the same merge node AHEAD of the
  caller's modifier, so it stays here, first: the row is the one merging, cleared node it always was.
- `toggleable` is the control: the touch, the Checkbox role, the checked state and the click (owner, 2026-09-29:
  components, not states written by hand). Added: the NAME (INVARIANTS #7) and the row's position -- declared here
  because the section headings are `item {}` entries and a LazyColumn counts everything it holds, and because no
  component sets a position on a lazy item. Both go LAST, as a clearing node, so the row has no children and the
  Checkbox role, state and name all land on the one focused node -- see SettingSwitch in AdvancedScreen.kt.
- The heading, the note, the three list actions and the search field are NOT members of the language collection, so
  they sit above the list instead of inside it. A LazyColumn publishes collectionInfo covering everything it holds, so
  as `item {}` entries they were counted as rows and shifted every language's reported position. Keeping them fixed
  also means search and select-all stay reachable without scrolling back up through 130 languages.
- Capped and independently scrollable, so a large font scale can never squeeze the list to nothing. Its natural height
  is about 235dp, so at the default scale the cap is never reached and this behaves exactly like a plain column; past
  roughly 1.5x the header scrolls within itself and the list keeps the rest of the screen. The cap itself has to
  adapt. 280dp is most of a LANDSCAPE PHONE -- compact height is anything under 480dp -- so a fixed 280 left the
  language list a sliver on exactly the window where the list is already hardest to use. On a short window the header
  keeps 140dp and scrolls inside that instead.
- This one FILTERS the list, it does not perform an action. Material: "Filter chips use tags or descriptive words to
  filter content... a good alternative to toggle buttons or checkboxes." As a Button whose label flipped between "Show
  selected" and "Show all", nothing announced whether the filter was ON; a chip carries a real selected state, so
  TalkBack says "selected" and the label can stay fixed. The label is "My languages", NOT "Show selected", and the
  reason is the state word. A FilterChip already publishes `selected`, so TalkBack says the state itself; a label that
  also contains "selected" makes it announce twice, and that is precisely what Google's RedundantDescriptionCheck
  reports -- it matches checked/unchecked/selected/unselected inside a content description, case-insensitively, on
  word boundaries. It was the last such warning left in the app and was carried as accepted for a while, because WCAG
  2.5.3 Label in Name forbids fixing it by changing only the contentDescription: the VISIBLE text has to change with
  it. Both change here, so the two stay identical. "My languages" also says what the filter actually leaves on screen,
  which "Show selected" never did. (Owner asked for the accessibility attributes to be put right everywhere,
  2026-09-02.)

ADVANCED SCREEN SLICE (2026-12-27): AdvancedScreen.kt, 42 comment blocks, 257 comment lines out, 77 in, no code
line touched. Stripped of comments the file is identical to the tip. Most of this screen's reasoning was already
here - the SIXTY-EIGHTH SLICE (the switch rows, the standard button, the capability guard), "THE ADVANCED SCREEN,
AUDITED FOR 'USE THE PLATFORM'" (the eleven switches, the segmented button, the battery, share and copy buttons) and
"THE STATE DESCRIPTION ON EVERY SWITCH IS A WORKAROUND" - so those blocks keep one to three short lines naming the
trap and pointing here. What follows is the reasoning that lived only in the code.

- ONE LINE PER PRESS, AND ONLY IN `onValueChange` (owner, 2026-12-24: "which switch was pressed, what it did, where
  it went"): at the top of the composable the same line would fire on every recomposition instead of once per press.
  The store line that follows carries what the press wrote.
- THE ROW'S MERGE ORDER, which is why the old ListItem shape stays: material3 1.5.0 deprecates the headlineContent
  ListItem, and the new one puts its own semantics(mergeDescendants = true) AFTER the caller's modifier - read in
  1.5.0's InteractiveListItem - where the clearing node at the tail would reset it (Compose UI's
  calculateSemanticsConfiguration walks tail to head and a clearing node starts the config afresh). The old
  ListItem's Surface carried the same merge node AHEAD of the caller's modifier, so that is the one kept.
- THE OPTION LABEL'S TYPE (owner, 2026-09-17: "a small, regular-weight light purple font for option labels"): bodyMedium,
  Material's 14sp Normal role, where the label was bodyLarge at 16sp, in the scheme's own `primary` - Primary80
  #D0BCFF at 12.32:1 on the black page - set through ListItemDefaults.colors rather than on the Text, because that is
  the slot's own hook and it keeps the disabled colour Material's.
- THE GAP BETWEEN OPTIONS IS NAMED, not repeated: with all eight section headers gone it is the ONLY thing separating
  one setting from the next, so it has to be the same everywhere or the grouping it creates is a lie. 12dp on top of
  SettingDescription's own 4 makes 16, the measure the section header used to reserve above itself. It covers the
  Group size dropdown as well, which is why it is not passed through SettingOption.
- THE PUNCTUATION CHECKBOX MIRRORS AutoTTS (c3.k.D0), which re-runs setEnabled(K != 3) when the punctuation mode
  changes: deciding once at composition left the switch stale after a trip to Mode settings.
- THE DETECTOR CHECKS (2026-12-25) exist because the two native bindings and the family order cannot be proven by any
  harness on a build machine, so the app asks them itself and shows the answer. They are handed THE SAME MAP THE CORE
  IS HANDED (initIsoMaps pushes IsoCodes.iso2Pairs through setIsoMap), because a check that read a different map could
  pass while the detector used another.
- WHAT THE FOREGROUND SWITCH SHOWS IS THE SERVICE, NOT THE NOTIFICATION (2026-12-27). Its subject used to include
  notificationsAllowed, so a person who had turned notifications off for Easy Voice saw it OFF while the service was
  running and speech was protected - the reverse of the promise, and a control that cannot fix what it displays,
  because turning it cannot change a permission. The permission decides whether a notification is DRAWN, not whether
  the service runs. And the service can be REFUSED: a refused start used to be a log line, so the switch drew ON from
  the stored setting while no foreground service existed at all. The service publishes the refusal as a flow
  (foregroundRefusedState) and this reads it, so the switch is honest the moment it latches. Same shape as the
  announcements switch: the stored CHOICE is kept, and what is DRAWN is the choice and the capability together.
- THE CONTENT IS THE TRAILING LAMBDA, NOT headlineContent (2026-12-25): this material3 version deprecates the overload
  that takes headlineContent and supportingContent, and warningsAsErrors turns a deprecation into a compile error -
  which is what the first build of this screen found. The label and its description are two Texts in the one content
  slot, and the row's NAME is the whole sentence set once by clearAndSetSemantics at the tail of the chain, so a swipe
  reads it once and in full rather than as two fragments. THE WORDS ARE IN strings.xml (2026-12-26): they were English
  literals in this file, and a Text() literal is not translatable. The spoken form of the detector checks is its own
  string for the same reason: a reader hears the two lines as one sentence.
- EVERY SECTION HEADER ON THIS SCREEN IS GONE (owner, 2026-09-17: "In the Advanced screen, remove all section
  headers"). There were eight - About, Text-to-Speech Settings, Advanced Synthesis Options, Keep-alive Mode,
  Persistence Options, Language Detection Options, Import/Export Configuration, Logging. WHAT IT COSTS, stated rather
  than buried: this was the app's only screen with eight heading stops, and heading navigation is how a TalkBack user
  jumps a long list instead of swiping through every control. That is a real loss and it is the owner's call; ATF has
  no check for a screen without headings, so the CI gate will not notice it either way, and reverting is putting the
  eight calls back. The other screens keep theirs - only this one was asked for. THE TWO BUTTONS THAT USED TO OPEN
  THIS SCREEN'S ONLY OTHER SCREENS went with them (owner, 2026-09-17): About Easy Voice and TTS Settings are in the
  app bar's More options menu now, because both NAVIGATE rather than change a setting. THE FIRST PARAGRAPH INTRODUCES
  RATHER THAN DESCRIBES, which is why it is a bare SettingDescription and not a SettingOption: it belongs to the TWO
  switches below it, not to one of them, and with "Advanced Synthesis Options" gone it is the only thing that says why
  they exist.
- THE PHONE SPEAKER SWITCH IS ITS OWN FEATURE (PhoneSpeakerRoute) and appears only where Android can do it: from
  Android 13 the accessibility audio follows the device asked for communication; below that nothing can move it.
- THE GROUP SIZE DROPDOWN BELONGS TO ITS SWITCH, so the switch, its description and the dropdown are one group and
  the gap goes after the last of them. ONE DESCRIPTION FOR BOTH CONTROLS (owner, 2026-09-17: "provide a unified
  description for 'Smart Number Reading'"): there were two paragraphs, and with the dropdown drawn only while the
  switch is ON the second would appear and disappear with it, so what the sizes mean would only be readable AFTER
  turning the feature on.
- DRAWN ONLY WHILE THE SWITCH IS ON (owner, 2026-09-17: "conditionally display the 'Group Size' combo box only when
  toggled ON"). It used to be drawn always and merely greyed out, which is AutoTTS's own shape (c3.k sets
  D0.setEnabled(e0) at build time and again from the switch's listener), so this is a UI departure under the carve-out,
  not a parity break; the int it writes and when it is persisted are untouched. WHAT IT COSTS A SCREEN READER: a
  control that is not drawn cannot be reached to be told it is unavailable, where `disabled` at least announced
  itself. That is the trade the owner asked for, and the switch that brings it back is the row immediately above it.
  `smartNumber` is ordinary state, so flipping it recomposes and the row simply appears - nothing is announced by
  hand, and nothing may be: INVARIANTS #5 bans the deprecated announcement API outright and the check greps for its
  name, so it cannot even be written in a comment.
- A SEGMENTED BUTTON, NOT A MENU (2026-12-27): three fixed choices, all visible, so the value can be read without
  opening anything and changed in one tap; the dropdown of three was the only control on this screen that hid its own
  options. SegmentedButton is material3 1.5.0's STABLE api - zero @ExperimentalMaterial3Api in SegmentedButtonKt,
  checked in its own classes.jar - which is the trap VoiceScreen.kt's comment warns about: check the pinned version,
  never androidx-main. THE GROUP IS NAMED ONCE by the heading above it and each button is named by its own number;
  naming every button "Group size 1" would put the group's name on all three, the duplicate-speakable-text warning the
  dropdown answers the same way in VoiceScreen.kt.
- THE SEGMENTED BUTTONS' NAMES AND THEIR MISSING ICON (2026-12-27): the ATF check named all three controls 'null',
  each carrying a Text child, so SilentText takes the label out of the semantics tree and contentDescription puts the
  number on the button - the number is what the button chooses. NO ICON SLOT, deliberately: SegmentedButtonDefaults.Icon
  draws the tick inside an AnimatedVisibility, and in the SELECTED button that container is a second semantics node
  with no name at all - the "2 semantics children" the check reported on exactly one of the three. The chosen state is
  already carried by the button's own `selected` semantics and the container colour, so the tick is a redundant cue and
  the thing making the control two nodes. Not silenced: not drawn.
- ANNOUNCEMENTS ARE DRAWN ONLY WHEN THE APP WAS BUILT WITH THE OWNER'S FIREBASE FILE (owner, 2026-12-16): without it
  there is nothing for the switch to do.
- THE LAST THREE SWITCHES ARE IN THE OWNER'S ORDER (2026-09-23): persistent notification, then battery optimization,
  then logging - "sabse last mein log wala, log ke upar battery wala, uske upar persistent notification".
- THE CHOSEN MARKER (2026-12-25, bug 3): markNotificationChosen is what stops LangStore.loadFlags' migration from ever
  overriding a decision made here. Written on every move of the switch, on or off, because either one is a decision,
  and written at once - while this screen shows, not at the next utterance.
- THE BATTERY BUTTON'S TYPED SERVICE CALL: ContextCompat.getSystemService, not getSystemService(String) plus an
  unchecked cast, so a device that answers null for POWER_SERVICE is a null here rather than a ClassCastException on
  the next line. WITHOUT ITS MESSAGE THE BUTTON WAS COMPLETELY SILENT whenever the exemption was already granted -
  nothing opened, nothing was said - which is indistinguishable from a broken button.
- IMPORT AND EXPORT ARE GONE (owner, 2026-09-17), and on 2026-09-24 the unreachable code behind them went too.
- THE LOG STARTS WITH THE BUILD AND EVERY ENGINE'S STATE, so a log switched on after a problem began still says what it
  was. Sharing and copying join up to four 2 MB files, which is disk work, so both run off the main thread.
- SHARE USES ShareCompat.IntentBuilder, which sets the ClipData and the URI grant, and startChooser() is the library's
  own launch. THE LONGER FORM WENT WITH THE FLAG THAT JUSTIFIED IT (2026-12-27): it built the chooser by hand so a
  FLAG_ACTIVITY_NEW_TASK could be attached, the flag bought nothing from an Activity - it is for starting an activity
  from outside a task - and on a chooser it only risked the share landing in a different task from the screen that
  asked for it.
- COPY IS SHARE'S TWIN FOR A MESSAGE, NOT A FILE (owner, 2026-12-25: "share it, or copy it, or clear it"): the same
  words on the clipboard so he can paste them into a chat, the last 512 KB of them, with a first line that says so
  (EasyVoiceLogger.textForCopy). It takes the TYPED overload of getSystemService, which this file argues for eighty
  lines above - the standard had been stated and not followed here (2026-12-27), which is worse than never stating it.
- ON 13 AND LATER THE SYSTEM ALREADY SAYS THE COPY WAS MADE, TO A SCREEN READER TOO (2026-12-27): SystemUI's
  ClipboardOverlayController.setClipData announces the clip to accessibility services after the minimized/expanded
  branch, so it runs whichever way the overlay presents itself, and our own message would be the second time he hears
  it in one action. Below 13 there is no overlay and no announcement, so there our message is the only confirmation and
  it stays. WHAT THIS TRUSTS, stated rather than hidden: AOSP's SystemUI - an OEM that replaced the clipboard overlay
  with something silent would leave no confirmation at all on 13+, and that trade was made deliberately, because a
  duplicate is a nuisance and silence after an action is the thing this app may not do. If it is ever reported on a
  named device, the answer is to restore the message for that vendor rather than make every phone hear it twice.
- THE CLEAR BUTTON IS AN ACTION WITH A MESSAGE (2026-11-21): it changes nothing on screen, so without one a screen
  reader user heard nothing.

SERVICE SLICE D (2026-12-28): EasyVoiceTtsService.kt, the chunk is answered before it is spoken. 7 comment blocks, 52
comment lines out, 42 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
everything speakChunk decides between taking the head of the queue and handing the text to an engine - and almost every
line of it is a trap, so this is the smallest net cut of the night (-10) and that is the honest size of it.

- THE STOP THAT LANDED BETWEEN UTTERANCES IS ANSWERED HERE, ONCE (2026-12-25), and this is the first moment it can be:
  the utterance has a callback, and a track can be opened for the probe at a rate that is real (probeTrackRate).
  start() is the one call that answers it - PlaybackSynthesisCallback has no getter for STOPPED, and once stop() has set
  it, start() returns errorCodeOnStop() before it makes an AudioTrack or queues an item (AOSP main and
  android-7.0.0_r1). Asked BEFORE any engine is handed this text, not at the first piece of sound: on an utterance whose
  sound plays on the engine's or the player's own track our callback never receives a piece, so a probe deferred to the
  first piece would never run on exactly the paths where speaking a stopped utterance is the 2026-11-04 report. Asked
  outside syncLock, because opening a track can take a moment and onStop() must never wait on it; a stop arriving during
  the probe is caught by the commit. hasStarted() means the callback was started while fresh - start() after stop() is
  refused - so an utterance whose callback has already started is this one, and is spoken.
- A CALLBACK THAT IS ALREADY FINISHED CANNOT CARRY THIS UTTERANCE: ended, not spoken, for the same reason the stopped one
  is, because the reader asked for silence and the utterance is not this one's to speak. Said at INFO, like every ending
  of this kind - the reason this class of bug took an evening to find is that the drop left no line a person could see.
- CAN WE SERVE THIS CLIENT? (2026-12-27, the question the guard was always trying to ask). It used to ask what KIND of
  callback it had - `callback.javaClass.simpleName == "FileSynthesisCallback"` - and answer -5 on that alone, before
  anything asked whether the app could serve the client at all. The callback's class is AOSP's plumbing; whether we can
  deliver is the app's own fact: a file client asked for bytes in its file, and only a voice we synthesize ourselves puts
  bytes there - a wrapped engine plays on its own AudioTrack in its own process and its audio never reaches this callback
  - while a playback client asked to hear the sentence, which either kind of engine does. Without it, a file client
  arriving on this path for a language an in-app voice could serve was told -5, "the sound went to a device this client
  did not ask for", for a service the app can provide - silently, and only on this path. Unchanged: a file client we
  cannot serve is still answered -5, which is t0b's honest answer on a fresh install.
- A PROBE START IS FOR A PLAYBACK CLIENT ONLY, AND THAT IS PLUMBING RATHER THAN AN ANSWER (2026-12-27, run#78's t0b).
  The probe opens a track that carries none of our sound so the client is told the stream began and the sentence is
  spoken on the engine's own track. On a file client the same call writes a 44-byte WAV header into the client's file,
  and a started file callback that later ends in done() is a VALID EMPTY WAV - run#78 measured exactly that:
  onStart=true, done=true, error null, 44 bytes. It would also keep the direct sink off, because `direct` below requires
  hasStarted() == false: a file client we CAN serve has to reach writeToCallback unstarted, which is what starts it at
  the right rate and puts the sound in the file.
- THE ANSWER GOES OUT BEFORE THE FLAGS RELEASE THE TAIL: the tail then finds a finished callback and no-ops, which is why
  ERROR_OUTPUT for a client we cannot serve is dispatched first and not raced.
- THE ONE PLACE THAT POPS THE QUEUE is reached from two threads - the synthesis thread for the first chunk, the speak
  thread for every chunk after it and for the end - and once this utterance has ended the queue belongs to the next one,
  so a late caller must not pop it.

SEVENTIETH SLICE (2026-12-26): PerAppScreens.kt: the per-app tab, the app list and the usage-access page, 83 comment
lines out, 42 in, no code line touched.
- PER-APP VOICE: ITS OWN TAB AND ITS OWN SCREENS (owner, 2026-11-10: "per app voice iske liye Hamen Ek alag sa hi tab
  Rakhna chahie aur alag Sahi setup ... add application ka button ... jaise ki language ki list khulati Hai vaise ki
  vaise Hi Ek application ki list ... chuni Hui app ke andar Jaenge to add language iska Ek button ... more action
  button ke sath ... TTS select karo ... variant select karo ... slider"). The same shape as the main setup, one level
  down -- and since the second pass the same SCREENS (owner, same day: "extra screen banane ki jarurat Kyon Padi ...
  add language per click karta hun to ... Puri list aani chahie ... voice setup wali Jo screen Hai vaise hi aani
  chahie ... sare option Sab Kuchh"): Per-app voice tab      the switch, usage access, the chosen apps
  (ConfigurationScreen's list), Add app Add app (AppsActivity) every launchable app, ticked like Languages an app
  (AppConfig...)  its languages with their voices and the same More actions as a language, Add language its Add
  language       LanguagesActivity with the app: the main Add language screen, every language, the app's ticks a
  language             VoiceSetupActivity with the app: the main voice screen, every option, the app's voice The
  speaking side is EasyVoiceTtsService.onSynthesizeTextImpl (appSetup, appChunkVoices); the storage is LangStore's
  per-app block. Which app is in front is read on the phone only (UsageStatsManager, the user's own Usage Access
  grant), and only while the switch is on. ==========================================================================
- The user's launchable apps for the Add app list, as (package, label), sorted by label. Made visible by the
  manifest's MAIN/LAUNCHER <queries>, the documented alternative to QUERY_ALL_PACKAGES. Easy Voice itself is left out.
  It reads every app's label, i.e. every app's resources: on a slow phone that takes seconds, so AppsScreen runs it
  OFF the main thread (2026-11-11; it ran in composition, and the screen stood still until it was done). KEPT IN
  MEMORY (owner, 2026-11-19: "Ram mein le jaane layak"): the list and every app's name are read once per process, for
  the phone language they were read in, and forgotten when any app is installed, updated or removed (AppNames.forget,
  from EngineFinder's package receiver, which lives as long as the process). Add app showed "Reading the apps on this
  phone" on every open, and the App configuration tab read each configured app's name again on every refresh.
- ONE CALL, THE ONE THAT EXISTS ON EVERY LEVEL THIS APP INSTALLS ON (2026-12-23). This used to branch at API 33 for
  the ResolveInfoFlags form, on the belief that the int form was deprecated there. It is not: read in AOSP's
  PackageManager.java (refs/heads/main), neither queryIntentActivities(Intent, int) nor getApplicationInfo(String,
  int) carries @Deprecated, and the flags form's own javadoc says what it is for - "use queryIntentActivities(Intent,
  ResolveInfoFlags) when long flags are needed". Flags 0 is not a long flag, and the same int call with no suppression
  already compiled in this module (EngineFinder.isInstalled, ConfigurationScreen's resolveActivity), which is what
  settled it. So the branch and its two helpers are gone rather than kept beside a call that never needed them.
- The switch, usage access while it is missing, and the chosen apps -- the Configuration tab's own list, one row per
  app, its languages under its name. Tapping an app opens its setup; More actions deletes it or takes it off. USAGE
  ACCESS OPENS EASY VOICE'S OWN PAGE, NOT THE LIST (owner, 2026-11-12: "Puri app ki list khulati hai ... mujhe aisa
  Nahin chahie Direct Access"). Read in AOSP's Settings, not assumed: its manifest has TWO activities for
  android.settings.USAGE_ACCESS_SETTINGS -- Settings$UsageAccessSettingsActivity (no <data>: the list of every app
  that asks for usage access) and, since Android 10 (in android-10.0.0_r1, still in main),
  Settings$AppUsageAccessSettings- Activity with <data android:scheme="package"/>, whose fragment is
  UsageAccessDetails: that one app's switch. AppInfoBase.retrieveAppEntry takes the package from
  intent.getData().getSchemeSpecificPart(). An intent with data cannot match a filter that has no <data>
  (IntentFilter.matchData), so on Android 7-9, or a maker's Settings without that page, the first start throws
  ActivityNotFoundException and the list opens as before. Starting an activity is not limited by package visibility,
  so no <queries> entry is needed. False when neither page could be opened.
- THE SWITCH ASKS FOR USAGE ACCESS ITSELF (owner, 2026-11-19: "switch chalu karne ke time per hi a Jana chahie ...
  alag se button aur alag se yah thoda time kharab karta hai"). Android has no dialog for this permission:
  PACKAGE_USAGE_STATS is signature|privileged|development|appop|retailDemo (frameworks/base
  core/res/AndroidManifest.xml, main: "device can grant permission through the Settings application"), so its page IS
  the request. Turning the switch on without access opens Easy Voice's own page at once. When the screen comes back
  (ON_RESUME: back from that page, or the app opened again) with the switch on and no access, the switch is turned off
  and a short message says why: a switch that says On while nothing can work would tell a screen reader the wrong
  thing. ON_RESUME, not modeRefresh: a scan can finish while the page is in front, and that must not turn the switch
  off under the user.

SEVENTY-FIRST SLICE (2026-12-26): ModesScreen.kt: the four modes, the FAB and the radio groups, 91 comment lines out,
43 in, no code line touched.
- The mode list offers exactly four: Dual, Auto, Mixed, Multilingual. "None" is never a row and a stored "none"
  resolves to "auto", which the caller writes back, so the stored mode and the visible one never disagree. "Google
  TTS" is NOT mapped, and that is deliberate (owner, 2026-08-27). LangStore.loadMode reads `auto_mode` with a default
  of 3 -- AutoTTS's own c3.n.o -- so a fresh install on a device with Google TTS starts in Google mode. AutoTTS starts
  there too, and its Google radio is gone from the layout, so nothing is checked in its list either. The owner wants
  exactly that: "vahi Google wala selected rahana chahie, bus visible nahin hona chahie". An earlier version mapped
  google to auto here and wrote it back. It stopped the app ever sitting in Google mode, which is a real behaviour
  change and not ours to make. Do not reintroduce it: the mode is hidden, not converted.
- THE MODE'S SETTINGS ARE REACHED FROM THE FAB, NOT FROM A BUTTON IN THE ROW (owner, 2026-09-09): *"har ek mode ka jo
  settings button aata hai ... thoda upar ki taraf hai ... jahan per FAB button aata hai, bottom right corner per,
  vahan per hona chahie ... jo bhi mode mein change karunga uske hisab se vah button vahan per change hoga."* It used
  to sit right-aligned on the SELECTED radio's own row, so its position moved every time the mode changed -- it was
  beside Dual on one visit and beside Multilingual on the next, three rows further down. A control that moves is the
  hardest kind to find again, by touch or by eye. The FAB is always in the same corner, and Material's own definition
  is what makes it the right component here: a FAB "lets the user perform a primary action" and is "typically found
  anchored to the bottom right". `onModeChanged` is what keeps the FAB honest. The radio writes the mode straight to
  the store, so MainScreen cannot learn about it by re-reading the store on a refresh key -- it has to be told, or the
  FAB would go on offering the settings of the mode you just left.
- Google TTS is NEVER a row, exactly like None. AutoTTS does the same: its Google radio is android:visibility="gone"
  in fragment_modes.xml and setVisibility is never called on it anywhere, so that mode is not offered there either. It
  was briefly drawn here while google was the mode in force, to keep its preferred-language setting reachable. The
  owner rejected that -- the list must show four modes and only four. So when Google IS the mode, which is the default
  on a fresh install, the list shows no checked radio at all. AutoTTS does the same, for the same reason, and that is
  the intent.
- ONE Row, not two. There used to be an outer Row holding this one at weight(1f) beside the selected mode's Settings
  button; with that button gone to the FAB there is nothing to share the line with, and a wrapper with a single child
  would only add a layout node. `selectable` is the control: the touch, the RadioButton role, the selected state and
  the click, inside the selectableGroup above that gives the position (owner, 2026-09-29: components, not states
  written by hand). Only the NAME is added (INVARIANTS #7), with a block that adds without clearing.
- A LANGUAGE PICKED HERE IS ONE THE MODE READS, SO IT IS TICKED AT ONCE (2026-11-21). Every picker on this screen
  chooses a language the mode needs (LangStore.requiredLangs: the preferred, Dual, Latin / non-Latin and specific
  languages), and the list ticks those -- but only when it is built again, on the next screen. Until then a language
  that was unticked stayed off: its text went to another voice, and with the Home button pressed here it stayed that
  way. Ticked now, saved like a tap on the Languages screen.
- One of the three choices under "Numbers, punctuation and emojis", as a radio group rather than a dropdown (owner
  request, 2026-08-27). Four options is small enough that a list is faster than opening a menu, and every option is
  then reachable by one swipe instead of a menu round trip. `title` is a real heading, so a screen reader can jump
  between the three groups instead of swiping through twelve rows to find out which is which -- that was the other
  half of the request. It is a plain Text with heading() rather than a SectionHeader, and it stays one: this is the
  accessible NAME of a radio group, not a section header, and it is the only thing naming the group at all. The
  original reason given here was that SectionHeader drew a filled bar; that bar is gone as of 2026-09-16, so the
  reason is now the job rather than the look. It sits one level BELOW SectionHeader in weight, which is the hierarchy
  these two ranks should read in. A row is named by its OPTION ALONE -- "Auto language", not "Numbers, Auto language".
  The first version carried the group name on every row, for Google's DuplicateSpeakableTextCheck: all three groups
  offer the identical four options, so twelve rows share four names between them. The owner used it and rejected it
  (2026-08-27) -- with a heading already above each group, hearing "Numbers, Numbers, Numbers" down the list is noise,
  and they are right. The heading plus the selectableGroup's own position announcement carry the context, which is the
  conventional Android radio-group pattern and is how the mode radios on the previous screen already read. Do not put
  the prefix back; if the duplicate-name warning ever has to be answered, answer it with the headings, not by
  lengthening twelve names. The name still has to be set explicitly rather than left to the child Text: a merged node
  with children carries neither text nor contentDescription for a screen reader that only inspects the focused node.
  See INVARIANTS #7.

THE TRACE PAIRS AND LINT'S UnclosedTrace, 2026-12-26 - WHAT WAS TRIED AND WHAT STANDS.
- The check does NOT model try/finally for a return: a `return` between beginSection and endSection reads as "may
  return early" however the pair is arranged. Tried and rejected by the checker, in order: begin before the try with a
  CONDITIONAL close (`if (began) endSection()`) - "may throw"; begin inside the try - both messages; begin before the
  try with an UNCONDITIONAL close - the throw family went to zero and the return family stayed.
- WHAT STANDS: `traced(name, block: () -> Unit)` - no generic, no value, so nothing is returned from between the two
  calls - with one begin and one unconditional end in the finally. Both call sites were already Unit.
- OPEN WORK, NOT DONE: the EV.segment section inside onSynthesizeTextImpl still has a dozen returns between its begin
  and its end, so it carries `@SuppressLint("UnclosedTrace")` with the reason on the function. The real fix is to
  extract that body so the section wraps a single call with no return between the pair; if the finally ever stops
  being unconditional, the suppression is a lie and goes with it.

MAIN ACTIVITY SLICE (2026-12-26): MainActivity.kt: the swipe distance, the mode button, the title, the overflow menu
and the page, 70 comment lines out, 37 in, no code line touched.
- How far a horizontal drag must travel before it counts as a tab swipe. RESTORED 2026-09-17 at the owner's request --
  "ye swiping wala aapne hataya hai, vah fir se laga do yaar, tab jo hai vah swipe nahi ho rahi hai". It was removed
  earlier the same day on their instruction that navigation is TalkBack's job; they have tried it without and want the
  gesture back. Stated in DP and converted with LocalDensity at the point of use, because a draggable reports RAW
  PIXELS and a raw-pixel constant is a different physical distance on every phone (the old 150f was about 50dp on an
  xhdpi screen and 37dp on xxhdpi). 48dp is Material's own minimum touch target, comfortably past the ~8dp touch slop
  `draggable` has already absorbed. Voice setup's swipe uses the same distance (owner, 2026-10-29), so one flick means
  the same.
- The selected mode's settings, in the corner rather than on the selected radio's own row, where the control moved
  down the list every time the mode changed. The VISIBLE label is the short "Settings" while the ACCESSIBLE name is
  the whole "<Mode> settings" - WCAG 2.5.3 asks the name to CONTAIN the visible label, which it does, and the visible
  label stays short because an extended FAB is one line. A MODE THAT IS NOT A ROW GETS NO BUTTON EITHER (owner,
  2026-09-09), and the test is derived from the same list ModesScreen walks, so a mode unhidden there cannot leave
  this button behind. What it costs: Google mode's "Select preferred language" is unreachable while google is in force
  - the owner's standing decision. The WCAG history and the 29-character figure: CODE_NOTES, "the mode button".
- THE APP'S NAME IS THE ACCENT ON THE PAGE NOW, NOT A FILLED BAR (owner, 2026-09-17: "Style the 'Easy Voice' title
  with large font, bold weight, and the light purple accent color with no background bar"). headlineSmall is
  Material's 24sp role -- the bar's own default is titleLarge at 22sp -- with Bold on top of it, and the colour is the
  scheme's `primary`, PaletteTokens.Primary80 #D0BCFF. Against the pitch-black page that measures 12.32:1, where the
  filled bar's white-on-#6750A4 was 6.44:1, so this is the more legible of the two as well as the quieter one.
  `fontWeight` is passed as its own argument rather than through `style.copy(...)`: Text takes it directly and it is
  one fewer TextStyle allocation per composition.
- MORE OPTIONS: the two buttons that NAVIGATE (owner, 2026-09-17). "About Easy Voice" and "TTS Settings" used to sit
  at the top of the Advanced tab, where they were the only two controls that opened another screen instead of changing
  a setting -- and a blind user had to swipe to the third tab and past its whole column to reach either. In the bar
  they are two stops from anywhere in the app, on every tab. THE SHAPE IS THE ONE THE CONFIGURATION ROW ALREADY USES,
  and it is copied rather than reinvented so the two menus behave identically: a Box so the menu anchors to the
  button, an IconButton named with a plain `semantics {}` block, and each item named the same way (INVARIANTS #7). The
  click is the item's own. The IconButton's `Icon(contentDescription = null)` adds no semantics modifier at all, so
  the button has no semantics children, the delegate's `replacedChildren.isEmpty()` gate passes by itself and
  `android.widget.Button` lands on the focused node on its own. NO `listItem` ON THE TWO ITEMS, for the reason written
  out at the Configuration menu: nothing here publishes a CollectionInfo, and the delegate writes an item index with
  no cross-check, so half a declaration hands a reader a position out of a collection whose size it was never told.
- A plain Box, NOT a HorizontalPager, and this is a hard rule: a pager is a scroll container, and the Compose delegate
  makes every scroll container auto-scrollable for TalkBack - so reading past the last row jumped to the next tab and
  reading back past the first jumped to the previous one. Setting userScrollEnabled = false removes that action and
  also pageLeft/pageRight and the two-finger swipe. A Box publishes no scroll semantics at all, so the page is a
  boundary; draggable adds none either (unlike scrollable) and still sees the swipe. THE SWIPE IS BACK (owner,
  2026-09-17): it was removed the same day as "navigation is TalkBack's job", tried without, and wanted back. The tabs
  remain real role-Tab controls, so this is an ADDITIONAL way to move. CODE_NOTES, "a Box, not a pager".
- ==========================================================================
  ==========================================================================
- ==========================================================================
  ==========================================================================

VOICE SETUP SLICE (2026-12-26): VoiceSetupActivity.kt: the saved position, the Test's own sound, the swipe and the
client, 87 comment lines out, 40 in, no code line touched.
- WHERE THE SCREEN IS, CARRIED BY THE FRAMEWORK'S OWN SAVED STATE (2026-12-24). langIndex moves with Previous/Next and
  with the swipe, and it was a plain field re-read from the intent in onCreate, so every recreation -- a rotate, a
  fold, a freeform resize, a font-size or theme change, and a process death -- put the screen back on the language it
  was OPENED on, not the one on it. Nothing declares android:configChanges, so recreation is the ordinary case here.
  Activity.onSaveInstanceState is the mechanism: the value is an Int and the framework already carries it across both
  recreations.
- THE TEST SENTENCE IS THIS APP'S OWN SOUND (2026-12-22, AudioFocus). The client below is ours and nobody else asks it
  to speak, so nothing else took the audio for it: before this a ringing call, a navigation prompt or another app's
  speech played over the Test, and a call that arrived while it spoke was read over. Now the sentence takes the audio
  while it is said, stops when a call or another app takes it, and is said again from its start when the audio comes
  back. `inFront` is the answer to "is this still the screen the user is on": a sentence is said again only here,
  never into whatever the user moved on to.
- THE TEST WAITS HERE, ON ITS OWN SCREEN (2026-12-11), not on the service's synthesis thread: that thread is the
  screen reader's too, and AOSP stops only the CALLER's own current item on a flush (stopForApp), so a Test waiting
  there for a starting engine held the screen reader's speech behind it -- up to the engine's 30 s init watchdog.
  testClientReady is set by the test client's own init (any status: an ERROR then fails the speak exactly as before);
  pendingTest is the one Test kept, dropped by a new press, by Previous/Next and by leaving the screen.
- THE TEST SPEAKS WITH THE READER'S OWN ATTRIBUTES (2026-12-22). A client that asks for none speaks on the MEDIA
  route, so the Test was heard on Bluetooth while the screen reader's own voice was on the phone (the exact setup the
  phone-speaker switch exists for), and the volume keys it followed were the music's. Asking for accessibility speech
  puts the Test where the reader's voice goes, at the level set for it -- and the service reads the same request:
  readerAsksAccessibility sees these, so the "force" switch no longer has to stand in for them.
- A SWIPE MOVES TO THE NEXT OR PREVIOUS LANGUAGE (owner, 2026-10-29: "jaise tab swipe karne se change hota hai vaise
  vah bhi change honi chahie"), the main screen's tab swipe exactly: Modifier.draggable adds no semantics, so
  TalkBack's two-finger swipe reaches it as ordinary touch; the drag is added up and acted on once when it ends, so
  one flick moves one language, at SWIPE_THRESHOLD (48dp, MainActivity). Leftwards is Next, as a swipe to the left
  shows the next tab. The sliders and the dropdowns take their own drags first, so moving a slider does not change the
  language. Previous and Next stay.
- The resolver VoiceRows.speakTest asks. Three answers, and the middle one is why the owner hears the round trip at
  most once per language: ""    -> already asked, the engine had none: use the table text  -> the engine's own
  sentence null  -> gone to ask; speakTest returns without speaking and `retry` runs it again the moment the result
  lands ActivityNotFoundException is caught because an engine need not declare the activity at all -- AOSP's own
  Settings catches exactly this -- and the empty string it then caches means that engine is never asked again.
- SetTitle fires a window-state-changed event, which is what announces the language you just moved to. See the
  CLAUDE.md note on why this is used rather than setAccessibilityPaneTitle. ONLY FROM Previous/Next, never on entry.
  There the window is not changing, so nothing else would say which language you have moved to and this is the whole
  announcement. On entry the window's own title is already spoken, and adding one during onCreate is what made every
  screen introduce itself twice.
- THE TEST CLIENT IS RELEASED HERE, AND THIS SCREEN IS OURS TO GET RIGHT. TextToSpeech binds to an engine and holds
  that binding until shutdown() is called; the framework's own documentation is that it "releases the resources used
  by the TextToSpeech engine", and an Activity destroyed with a live client leaks the connection and the Context it
  was built with. Nothing declares android:configChanges, so every rotate, fold, resize and theme change destroys and
  recreates this screen -- and the owner opens it once per language, so the leaks accumulate within a single sitting
  rather than needing an unusual gesture to reproduce. WHY THIS IS NOT A RULE 5 VIOLATION, which is the only reason it
  may be written at all. AutoTTS's NewSettingsActivity leaks its two clients the same way -- its onDestroy is
  `K.removeCallbacksAndMessages(null); super.onDestroy();` and nothing else -- and MainActivity mirrors that exactly
  and is deliberately LEFT alone. But this Activity has no AutoTTS counterpart at all: AutoTTS has one settings
  Activity whose single client is created once, while VoiceSetupActivity exists only because the Voices tab became its
  own screen in the 2026-08-13 Configuration departure. The client is ours, created by our own screen, so releasing it
  is not a decision about AutoTTS's behaviour. shutdown() on an already-dead client is harmless, and the field is
  cleared so a late speakTest cannot reach a shut-down engine.
THE SELFTEST COMMITTED TO THE BRANCH IT WAS TESTING, 2026-12-26 - AND WHAT STOPS IT.
- Commit **0257b7c2 on landing/fixedSlots is patch 296 under the message "selftest base"**: that message is the
  harness's own base commit, not a mistake in the patch. The patch content in it is correct and complete (one file,
  tools/check/selftest.sh, 43 in and 24 out); only the label is the harness's.
- HOW. `/tmp/next` is a git WORKTREE, so its `.git` is a 38-byte `gitdir: /tmp/omni/.git/worktrees/next` pointer
  rather than a directory. selftest.sh copies the tree with tar, tar copied that pointer, and the copy's
  `git commit -m "selftest base"` therefore wrote into the SAME repository on the SAME branch - moving the tip it was
  testing. The script's own guard (`pwd != ROOT`) cannot see it, because the copy's directory really is different.
  It happened twice in one night before the cause was found.
- WHAT STOPS IT. The copy now excludes `.git`, gets its own repository (`git init`), and before any case runs asserts
  that the copy's `git rev-parse --git-dir` is not the root's, failing loudly if a future change brings the pointer
  back. A harness that can move the branch under test is the worst shape in this repo; the assertion is the part that
  matters, because the exclusion alone is a fact about tar rather than a check.
- THE HISTORY IS NOT REWRITTEN. A pushed tip is never rewritten here, and the content was right, so the log keeps one
  commit with a message that says nothing and this note says what it is.

MAIN SCREEN SLICE (2026-12-27): MainActivity.kt, 51 comment blocks, 253 comment lines out, 32 in, no code line
touched. Stripped of comments the file is identical to the tip: every removed line was a comment, and every kept
one replaces comments in place. This is the file the 2026-12-26 slices already trimmed; the merge that carried the
branch to 57526f63 brought the long versions back, so most of what came out here is reasoning that is recorded
below already - the line keeps at most a pointer to it.

ALREADY HERE, NOW ONLY HERE (the code keeps one short line where a reader needs the way in):
- The swipe distance: 48dp, stated in dp because a draggable reports raw pixels, restored 2026-09-17 at the owner's
  request, Voice setup's swipe the same distance. The long version, with the owner's words, is the MAIN ACTIVITY
  SLICE bullet below.
- The mode button: in the corner rather than on the selected radio's row, the WCAG 2.5.3 name, and the modes that
  get no button (owner, 2026-09-09). "The mode button" below.
- The app's name as the accent: headlineSmall + Bold in `primary`, 12.32:1 against the page, `fontWeight` passed as
  its own argument rather than through style.copy. The MAIN ACTIVITY SLICE bullet below.
- The overflow menu: the two items that navigate, the Configuration row's shape copied (INVARIANTS #7), and no
  `listItem` because nothing there publishes a CollectionInfo. The same slice.
- A Box, not a pager: "a Box, not a pager" below.
- One tab: the auto-size, the name as a clearing node, PrimaryTabRow rather than the deprecated TabRow. "One tab"
  below.
- The bar always composed: dropping it on a short window took About and TTS settings with it. "The bar is always
  composed" below.
- ensureLoaded reads the file once per process: THE ONE SETTINGS LOAD in the LangStore slices below.

WHAT ONLY LIVED IN THE CODE UNTIL NOW, AND LIVES HERE NOW:
- THIS SCREEN SCANS NOTHING (owner, 2026-11-19: "jitni bhi double double scanning Jagah Jagah per ho rahi na vah Sab
  Hata Dena sirf ek hi Jagah per scanning honi chahie vah bhi Ram Ke Andar"). Every onCreate started a scan of its
  own - a rotation and every return to the app included - although the process already held one. There is one scan,
  in the background, in EngineFinder, and this screen shows what it left in memory (EngineFinder.scanState); only a
  process with no finished scan shows the scanning page, and that page waits too.
- THE NOTIFICATION PERMISSION IS ASKED ONCE PER INSTALLATION, the first time the main screen opens, only when
  Firebase is configured and the announcements switch is on, and never again after an answer (Advanced's switch
  asks again when it is turned on). Below Android 13 the launcher shows nothing: androidx removes the permission
  from the request.
- A REFUSAL IS NOT THE SAME AS A PERMANENT NO (2026-12-27, audit item 13). The refusal branch wrote a debug line and
  nothing else, so the announcements switch read OFF with nothing on screen saying where to fix it, and nothing told
  the person whether they had declined once or turned it off for good. shouldShowRequestPermissionRationale is the
  framework's own answer to which one it was, and it is LOGGED rather than branched on: the message shown is true in
  both cases, and a second string for the other one is the owner's decision rather than a convenience at the
  keyboard.
- THE REFRESH KEY IS A SUM (modeRefresh + scan.applied): both only ever grow, so their sum changes exactly when
  either does, and that is what re-reads everything the screen lists - on a return to the screen and on a scan
  result landing while it shows.
- THE MODE IS RE-READ ON THAT KEY, not only on the tab's own state: the Modes tab changes the mode by writing the
  store directly, without bumping modeRefresh, and both floating buttons depend on the answer, so a mode captured
  once left each of them one mode behind.
- CONFIGURATION'S OWN TAB IS 0 = System voice, 1 = App voice, saved with rememberSaveable like the page itself, so
  coming back to Configuration shows the tab that was left.
- THE LAUNCHER ICON IS DRAWN ONCE PER PROCESS, keyed by density (owner, 2026-11-19: "Ram mein le jaane layak"): the
  adaptive icon was loaded and drawn into a bitmap on every open of this screen, a rotation included, and it depends
  only on the density.
- core-ktx's Drawable.toBitmap, NOT a hand-rolled Bitmap + Canvas: it restores the drawable's own bounds afterwards
  instead of leaving it resized, and it returns a BitmapDrawable's bitmap directly when the size already matches
  (which is the API 24-25 launcher icon, where ours allocated and redrew for nothing). Its explicit width and height
  keep our fallback for a drawable with no intrinsic size, and are toBitmap's own defaults.
- DELETE VERSUS DISABLE. "Delete configuration" wipes what was configured AND drops the language, but a language the
  current mode requires cannot leave the list - the same guard onRowToggled has - so its settings go and the message
  says why it stays. "Disable" drops the language and keeps everything configured for it, so adding it back later
  restores the voice and the sliders.
- THAT CLEAR IS NOT WAITED FOR (clearConfiguration, later = true): the list this tab rebuilds next is read after its
  own waiting write, and the one write queue runs these first.
- THE TOP BAR IS TRANSPARENT, not the background colour, so it cannot disagree with whatever is painted behind it if
  the scheme moves. The title states its own colour, so titleContentColor is not set here as well: one place decides
  it.
- THE TABS ARE ALL ON SCREEN AND FIXED (owner, 2026-12-03): explore by touch finds a tab only where it is drawn, so a
  scrollable row (the last tab off the screen until scrolled to) was rejected. PrimaryTabRow, not TabRow (deprecated
  since material3 1.4.0), and FIXED: every tab gets an equal share of the window's width on any screen, and each
  label takes the size that fits its share by Compose's auto-size.
- THE SCANNING PAGE SCROLLS so its headline is still reachable at the largest font scales, and Arrangement.Center
  survives it because verticalScroll passes minHeight through, so the column still fills the viewport. Its headline
  is marked heading(): it was the only title in the app styled as a headline and never marked as one.
- ONE PANE TITLE FOR FOUR PAGES (2026-12-27, audit item 15): every page announced "Easy Voice settings", so a reader
  swiping between Modes, Configuration, Download voices and Advanced heard the same boundary each time and nothing
  named the page it had arrived on. The page's own tab label is that name and is already a resource, so no string was
  added; settingsPane stays in the title because it is what says these are settings.
- THE SWIPE MOVES BETWEEN THE FOUR MAIN TABS ONLY (owner, 2026-12-10: "configuration Mein Jaate Hain FIR Jo donon
  system voice Mein bich mein jo swiping Hoti Hai vah swiping nahin rakhni hai"). Configuration's own two tabs are
  chosen on its own tab row, and the one last chosen is kept, so a swipe into Configuration shows it again.
- CONFIGURATION'S OWN TABS ARE A SECONDARY ROW at its top (owner, 2026-12-09): Material's tab row for the parts of
  one destination, under the primary row's destinations, fixed as the main row is - both tabs on screen, each half
  the width - and the row applies selectableGroup(), so a reader says "1 of 2".
- ONE remember FOR THE LIST AND THE ENGINES: voiceLanguageLabels rebuilds LangStore.languages as a side effect and
  the engines are read from it, so splitting the pair apart would read the engines of a list that had just been
  replaced.
- THE FAB USES THE CONTENT OVERLOAD (owner, 2026-09-30): the icon + text overload wraps its label in its own
  clearAndSetSemantics Row, which is a semantics CHILD of the button, so the button's role and name went to fake
  child nodes instead of the node a reader focuses. Here the icon has no description and the label is only drawn, so
  the FAB is ONE node. The 12dp between them is Material's ExtendedFabEndIconPadding, private in material3.
- THE TAB LABEL'S SIZE IS CAPPED BY FIT (2026-12-27, build 1300): StepBased's own search, plus one test taken from
  the library's measurement of the longest word - minIntrinsicWidth must fit the line - because StepBased alone
  splits a word over two lines and calls that a fit ("Advance" / "d"). The 10sp floor is a guarantee rather than a
  fix: at 320dp and at every wider shape the size the auto-size picks sits at or above it, so it changes nothing on
  a real device and only cuts where a label would have shrunk to 6sp. It does NOT help the label whose word is
  already as wide as its tab: a floor gives no width.
- THE LOG LINE THAT SAYS WHICH SIZE WAS PICKED (EVTABS): three attempts to read the choice out of Compose failed
  (layoutInput.style.fontSize is the CEILING handed in, TextLayoutResult does not expose the choice, and a
  test-side derivation off the line box measured the line height), so it prints the number and whether it landed ON
  the floor. Its tag is EasyVoiceLogger.TAG with the prefix in the message because INVARIANTS #14 allows one tag - a
  tag of its own failed the build in ten seconds - and it is behind BuildConfig.DEBUG, so it is quiet in release.
- A label cut short at its last line counts as not fitting, the way StepBased counts TextOverflow.Ellipsize.

WHAT STAYS ON THE LINE, AND WHY EACH ONE IS A WARNING RATHER THAN NARRATION: the 48dp-not-px rule, the splash's
ordering, the permission's version behaviour, the icon cache's key, the two vars a reader would otherwise simplify
away (the re-read mode, and plain state instead of a PagerState), the meaning of 0 and 1, the container-colour
measurement, the transparent bar, the tab row's two rules, the pane title, the Box-not-pager rule, the four-tab
swipe, the secondary row, the one-remember trap, the FAB's single node, the clearing node, the 10sp floor, the
auto-size test, and the log line's tag and release behaviour. Each is at most three lines and names the thing that
breaks if it is undone.

## THE DECIDED CHARACTER SETS: A RANGE THAT LOOKS LIKE A CATEGORY (2026-12-27)

The owner's instruction is that every character is identified by the table and every range test in the code is
replaced by it. The UCD cannot do that on its own, and that was measured rather than assumed. Four sets were
still written as ranges in the Kotlin, and each one is a DECISION the UCD's categories do not contain:

- **firstValidCodePoint's skip set**, 32 code points: printable ASCII that is neither a letter nor a digit. It
  looks like the UCD's P* category and is not: 9 of the 32 are SYMBOLS - `$` (Sc), `+ < = > |` (Sm), `` ^ ` ~ ``
  (Sk). Swapping it for the category would have moved 9 characters.
- **isCurrencySymbol's block**, U+20A0-20CF. The UCD's currency table does not cover it: 11 of its code points
  are unassigned and carry no Sc, so the block is not the table and the table is not the block.
- **isLatinBufferCp's buffer**, six ranges. It differs from Script=Latin at 1,264 code points - every C0/C1
  control, plus the punctuation and currency blocks it deliberately sweeps in. FAMILY_DECISIONS #4 already
  called this a chunker rule rather than a table swap; the count agrees.
- **isPunctRun's U+2000-206F**, kept in a punctuation run although it also holds format characters and
  unassigned code points.

**What was done, and what it is not.** This is NOT "replacing a range with the UCD". It is promoting each
decided set to a generated table, `DecisionSets.kt`, produced by `tools/unicode/gen_decisions.py` from a list
that carries the reason beside every set. The code asks the table and the table says why; the reasons are data
rather than a paragraph in a document, and `gen_decisions.py --check` (a step in `check-all.sh`) refuses to let
any of them drift. No answer moves, and that is proved rather than argued: the old expression and the generated
ranges were evaluated against each other over all 1,112,064 code points, 0 differ on each of the four, and
`tools/verify/unicode`, `portreplay` and `segmenter` are unchanged on the same commit.

**The trap for the next reader.** These sets are the reason a range test in this app is not automatically a
defect. A range that restates a UCD category is; a range that encodes a decision is a decision that belongs in
the generator with its reason. Before deleting one as redundant, check which it is - the four above are all the
second kind, and three of them would change behaviour if replaced by the category that looks equivalent.

THE TAB LABEL'S SIZE IS CAPPED BY FIT, AND ONE LABEL IS ALREADY AT THE CAP (2026-12-27, corrected from measurement).
The label is the largest size that fits its tab, whole words only, two lines (MainTab's WholeWordsAutoSize). The box
it has to fit is PrimaryTabRow's equal share - a quarter of the width - minus the 8dp of padding MainTab puts
around the text (4dp each side, NOT material3's 16dp; the comment above MainTab says why that slot was avoided).

Three consequences, and they are arithmetic rather than opinion:

- EACH TAB IS SIZED ON ITS OWN, AND ITS OWN LONGEST WORD IS THE CONSTRAINT. A line may only break at whitespace, so a
  single long word has to fit on ONE line inside that tab: "Configuration" is thirteen characters and cannot break,
  which is why that tab and not the row is the one at the wall.
- THE FONT SCALE DOES REACH THESE LABELS - FIVE OF THE SIX GROW WITH IT (measured, build 1300, at 360dp where each tab
  leaves 214px for text, 1.0x against 1.3x, the width of each label's longest word):
  Modes 110 -> 148px (x1.35), Configuration 208 -> 209px (x1.00), Download voices 170 -> 213px (x1.25),
  Advanced 160 -> 209px (x1.31), System voice configuration 215 -> 289px (x1.34),
  App voice configuration 215 -> 289px (x1.34).
  What is true is narrower than "the setting is inert", and it is a wall rather than a property: each label grows until
  its longest word reaches the tab's width, and then the auto-size gives back in sp roughly what the scale adds in px.
  CONFIGURATION IS THE ONE THAT BARELY MOVES - 208 -> 209px, one pixel, against x1.25 to x1.35 for the rest - because
  its word was already at the wall at 1.0x, 208 of 214px, and Download voices is within a pixel of the same wall at 1.3x
  (213 of 214). The gap for Configuration at 1.3x is about 56px, roughly a quarter of a tab's width, which no padding or
  letter-spacing buys.
- RAISING THE FLOOR IS NOT THE LEVER. A floor does not give the label width, so above the point where the fit is below
  the new floor the label is CUT rather than shrunk: bigger and truncated, which is worse for the low-vision reader it
  is meant for than small and whole.

THE LEVERS CONSIDERED ON 2026-12-27, AND WHY EACH WAS REJECTED. Recorded so the next person does not re-derive them,
and so that none of them is quietly reintroduced as a fix:
- padding 4dp -> 2dp: about a third of a point of size (4-8dp of 72), and it puts four labels nearly touching on the
  screen used most. Not worth a visible cost for a third of a point.
- letter spacing 0.1sp -> 0: buys less than one step of the auto-size's search, which the log shows as about 0.2sp at
  1.3x, so it buys nothing at all.
- unequal tab widths, weighted by each label's longest word: the only lever here that gives "Configuration" width
  WITHOUT making the row scroll, about 2-3sp of it. Rejected because it breaks invariant #40's equal-share PrimaryTabRow
  and makes the row harder to find your way around by touch - which is the property the owner chose the fixed row for.
- removing the icons: vertical room only; the constraint is a word's width, so it buys nothing here.
- a scrollable row: it does give the width, and the owner declined it twice - 2026-12-03 and again 2026-12-27 19:20,
  "saare tabs dikhne chahiye, scroll wala nahi bhai" - because explore by touch finds a tab only where it is drawn.

WHAT WAS TAKEN: `minFontSize` 6sp -> 10sp, and it is a GUARANTEE RATHER THAN A FIX - with the guarantee now measured
rather than hoped for. Below 320dp it turns an unreadable 6sp fallback into an honest cut; at 320dp and every wider
shape it changes nothing, because the lowest of the 83 picks is 10.250001sp, a quarter of a point above the floor. It
does not address the wall above, and nobody should read it as having done so.

HOW TO READ THE MEASUREMENT, because these numbers are easy to misread: the accessibility run prints, per shape, each
label's laid-out size and its longest word's width, on the app's ONE log tag with an "EVTABS" prefix in the message
(AccessibilityChecksTest.mainScreenTabsFitEveryWidth) - invariant #14 allows a single tag, and a grep for the prefix is
easier to keep true than a second tag. Compare the WORD WIDTH against the tab's available width, which is the wall, and
remember the auto-size works in PIXELS, so a smaller sp at 1.3x can be the same physical label.

A MEASUREMENT THAT NEVER MOVES IS MEASURING THE INPUT (2026-12-27 20:07, build 1298, and it is the reason this entry was
corrected). The first instrument printed `layout.layoutInput.style.fontSize` - the style the test passed IN, not the size
the auto-size CHOSE - and reported 14.0sp for every label at every one of six shapes, including 320dp at 1.0x where a
14sp "Configuration" cannot fit. The figures above are from the corrected instrument (build 1300) and they move, which
is how they earned their place here: an instrument whose numbers do not change with its input is not measuring what it
claims, and this entry said the opposite of the truth for an hour because of one.

AND THE FLOOR IS A NO-OP ON EVERY SUPPORTED SHAPE TODAY, WHICH IS NOW MEASURED RATHER THAN ASSUMED (build #1302). The
auto-size logs the size it actually picks: 83 picks across six configured shapes over eight tab widths (188, 214, 236,
248, 398, 450, 494 and 518px), and not one of them carries the instrument's "AT THE FLOOR" marker. The decisive shape is
Configuration at 360dp under fontScale 1.3, which picks 10.250001sp against the 10sp floor with its first line filling
211 of the 214px that tab leaves for text: on none of the 83 picks does the floor bind, and none is cut.

WHAT THE PICKS ACTUALLY ARE, because a range is not the shape of it. At 1.0x every label but Configuration picks
14.0sp, and Configuration picks 14.0sp from 236px and wider, 13.25sp at 214px and 11.75sp at 188px. At 1.3x the picks
run from 13.015625sp (Download voices at 360dp) to 13.828125sp, with Configuration at 12.0sp at the device's own width
and 10.250001sp at 360dp. Configuration is the only label whose size moves with the tab's width at 1.0x, where every
other label is pinned at 14.0sp; at 1.3x it moves furthest, 10.250001sp at 360dp against 12.0sp at the device's own
width, with Download voices and Advanced moving too.

AND THE MARGIN IS ONE AUTO-SIZE STEP, WHICH AT THE FLOOR IS A QUARTER OF A POINT. `stepSize` is 0.25sp (MainActivity's
WholeWordsAutoSize), and the search returns a point on a grid of that step anchored at `minFontSize`: at 360dp/1.3x the
grid is 34.125px - the 10sp floor - plus 0.853125px a step, and the decisive pick, 34.978127px, is the first point on
it. So the next step down is the floor itself, 10.0sp, and it still fits, because smaller text in the same box does;
the label is CUT only when the floor itself stops fitting, one step beyond that. What a step is worth in sp is not
constant across the range - 10.250001 -> 12.0 is exactly 0.25sp a step over SEVEN steps (40.95 - 34.978127 = 5.971873px,
seven of 0.853125px), while 13.625001 -> 13.828125 is 0.203125sp - because the platform's font scaling is not linear in
sp, the same effect the paragraph below describes. So Configuration is one step from the floor and TWO from being CUT
instead of shrunk, which is the trade the bullet above calls worse. A wider word, a narrower tab, or a scale past 1.3
takes it there. The floor is safe as measured today and not as a promise about tomorrow: if that step ever goes, the
floor comes down with it or comes out.

AND THE INSTRUMENT'S TWO COLUMNS ARE NOT A STRAIGHT DIVISION AT 1.3x, WHICH IS THE SAME LESSON ONE LAYER DOWN (seen
2026-12-27 in build #1302's own log). On four of the six 1.3x lines the sp and the px printed on the same line disagree:
13.828125sp is printed with 48.628124px, which at density 2.625 x fontScale 1.3 is 14.25sp - above the 14.0sp ceiling
that the same log reports. The pairs that decide the floor are exact (10.250001sp with 34.978127px, 12.0sp with
40.95px), so nothing above changes, and the floor check itself runs in px, where nothing was flagged. The fix for the
next pass is the same one that killed the derived sp column: print ONE number and derive the other, instead of printing
two and letting them disagree.

THE ADVANCED SCREEN, AUDITED FOR "USE THE PLATFORM" (2026-12-27). Sixteen interactive controls, and FIFTEEN were already
on the platform before the audit touched anything - which is the answer, not a formality: it is what stops the next
person re-litigating the screen or churning it to look worked on.
- ELEVEN SWITCHES (strip audio attributes, force accessibility stream, keep-alive, phone speaker on 33+, disable advanced
  detection, quick character read, punctuation in flow, smart number reading, announcements, persistent notification,
  enable logging): material3's ListItem with a passive Switch, and `Modifier.toggleable` carrying the role, the state,
  the disabled state, the click and Material's minimum target. The only thing added is the NAME, as a clearing node at
  the tail. The haptic is LocalHapticFeedback.
- THE GROUP-SIZE ROW: SingleChoiceSegmentedButtonRow with material3 1.5.0's stable SegmentedButton.
- THE BATTERY BUTTON: Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS and ContextCompat.getSystemService(...,
  PowerManager::class.java). The per-app prompt (ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS) needs a
  Play-policy-sensitive permission and was declined as a keep.
- THE SHARE BUTTON: FileProvider + ShareCompat.IntentBuilder.startChooser().
- THE COPY BUTTON: ContextCompat.getSystemService(context, ClipboardManager::class.java), and on 13+ it does not show a
  message of its own, because SystemUI's ClipboardOverlayController announces the copy to accessibility services after
  the minimized/expanded branch - the platform's announcement call, with a message chosen from the clip's type. Below 13
  there is no overlay, so the app's own message is the only confirmation and it stays.
- THE CLEAR BUTTON: an action with a message, nothing to swap.

THE STATE DESCRIPTION ON EVERY SWITCH IS A WORKAROUND, AND A COMPOSE UPGRADE IS WHEN IT GETS DELETED BY MISTAKE
(2026-10-07, recorded here 2026-12-27). SettingSwitch sets `stateDescription` from androidx's own `state_on`/`state_off`
strings (with a PrivateResource suppression) instead of letting the library announce the toggle. WHY, and the version
boundary: Compose UI 1.11+ announces a toggle by sending CONTENT_CHANGE_TYPE_CHECKED - an Android 16 (API 36) constant -
where 1.8 through 1.10 sent CONTENT_CHANGE_TYPE_STATE_DESCRIPTION. Android 15 and older, and every TalkBack that does not
know the new constant (Samsung's among them), drop the new one; and TalkBack says nothing on the click for a node that
HAS a state description, because it expects the state-description change to say it. So on those phones the click said
nothing and the state change said nothing, which was the owner's report on a Samsung. Setting the state description
ourselves makes Compose send the change every TalkBack speaks.

THE RULE FOR THE NEXT READER: do not delete those two lines because they look redundant against the library's own
announcement. They are the reason a Samsung says "On" at all. Delete them only when the app's minimum Compose UI version
is one whose toggle announcement every supported TalkBack speaks - and prove it on a Samsung, not in a changelog. The
suppression is safe in the other direction too: if a future Compose drops those string resources, the build fails to
compile here rather than at runtime.

## Android 17, the foreground service, and the notification: what was decided, what is built, what is not fixed (2026-12-27)

Owner, 2026-12-27 20:04: *"kuchh platform par nahin hai, vo platform par karna hai aur haan Android 17 wala sahi kar do"*,
and then, when a first answer described the app as using "the visible moments it already has": *"app screen par dikh raha
ho, aisa kaise? matlab foreground service chalu hi rahni chahiye... jaise switch chalu karo to foreground service on ho
jaani chahiye. bas vaisa hona chahiye."*

**THE PROMISE, AND IT IS THE ONE TO READ FIRST: THE SWITCH IS THE CONTROL. Turn it on and the foreground service is on,
and it stays on.** Not "while a screen is visible" - the visible moment is only where the START is legal, which is the
mechanism underneath the promise and not the promise itself. A first version of this note led with the mechanism and
made the app sound like it did less than it does; that is what made him push back, so the mechanism is second here.

**AND THE APPROVAL CHANGED NOTHING IN THE CODE, which is worth knowing before the detail below.** The visible-moment
raise was already in the tree, landed 2026-12-24/25, before he said yes: the default, the migration, the raise from
every screen's resume, the honest switch and the string were all there. Anyone arriving at this file from that
conversation expecting a patch from 2026-12-27 will find documentation and one small switch change instead; that is
correct, and it is not work that was lost.

**What the platform rule is, in one paragraph.** From Android 17, an app's own audio playback in the background needs
either a visible activity or a running foreground service of type `mediaPlayback`, and for targetSdk 37 that service
needs while-in-use capability, which comes from being STARTED while the app was visible
(developer.android.com/about/versions/17/changes/bg-audio). It is not a permission and it does not throw: the playback
is silenced, `AudioTrack.write` still returns success and `onDone` still reaches the client, so nothing in our log can
see it - only an `AudioHardening` line in logcat says so, `level: full` for a foreground service without WIU and
`level: partial` for no foreground service at all. Easy Voice's inbuilt voices are our own `AudioTrack` in
`InAppPlayer`, in our own background process, so they are exactly what that rule silences when TalkBack reads another
app and no foreground service is up.

**What is already in the tree:**
- the default. `EasyVoiceTtsService.notificationDefaultOn()` answers it in one place (EasyVoiceTtsService.kt) and
  the field's own initial value is it; `LangStore` reads the stored setting with it. It is `SDK_INT >= 37`:
  ON from Android 17, unchanged below it.
- the migration. A phone that has ever left a screen holds an explicit `false` written by the OLD default, which
  `?: notificationDefaultOn()` can never reach. `LangStore` treats a stored false with no
  `NOTIFICATION_CHOSEN_KEY` as the old default and applies the new one once; a real choice keeps the marker
  and is kept.
- how the start becomes legal, which is all "visible moments" ever meant. Every app screen extends `EvActivity`
  (`MainActivity` and eight others), whose `onResume` calls `EasyVoiceTtsService.screenInFront` (EvActivity.kt);
  that starts the service at the visible moment and raises the foreground service on the instance already there
  (in `screenInFront`), clearing a latched refusal first. A screen's start is the documented
  exemption (`REASON_PROC_STATE_TOP`) and `onStartCommand` raises it for that start. The switch
  itself raises it too, from the settings screen, through `applyForegroundSetting`.
  `EngineFinder.mainScreen` makes the same start from the main screen when the switch is OFF.
- the words he reads. `strings.xml` says the notification keeps the built-in voices audible on Android 17, because
  the system silences them without a foreground service.

**AND IT STAYS ON, WHICH IS CHECKABLE RATHER THAN A CLAIM.** Once raised, nothing takes it down when the app leaves the
screen. `stopForegroundNow()` has four callers and not one is a lifecycle callback: `onStartCommand` when the switch is
OFF, the per-utterance branch when the switch is OFF, `onDestroy`, and `applyForegroundSetting`
when the switch is turned OFF. There is no `onPause`, no `onStop` and no `onTaskRemoved` path that touches
it; the service declares no `stopWithTask`, so swiping the task from Recents does not stop it; and `onStartCommand`
returns `START_STICKY`. Raised once at a legal moment, it stays up through leaving the app, the screen going off,
TalkBack reading other apps, and the task being swiped away - until the switch is turned off, the service is destroyed,
or the OS kills the process.

**THE SWITCH SHOWS THE SERVICE, NOT THE NOTIFICATION PERMISSION (landed 2026-12-27, commit 2a70f8c3).** The drawn value
is `showNotification && !foregroundRefused`. It used to be `showNotification && notificationsAllowed &&
!foregroundRefused` - the shape the announcements switch uses for its own capability - and that made it lie the other
way: on Android 13+ with `POST_NOTIFICATIONS` denied, `startForeground` still runs and only the notification is hidden,
so the service was up and speech was protected while the switch read OFF. That is a control that cannot fix what it
displays, because turning it cannot change a permission. The permission decides whether a notification is DRAWN; it
does not decide whether the service runs. The description carries the other half in one sentence: "If notifications are
turned off for Easy Voice, this switch still keeps that protection, and the notification itself will not appear."
`invariants.sh` #64 now FAILS if `notificationsAllowed` comes back into the drawn value, so a future "fix" that puts it
back is caught rather than merged.

**DECIDED, NOT OVERLOOKED: an owner who turns the switch OFF keeps silence, and the app does not override him.** With
the switch off, `screenInFront` returns early and `onStartCommand`'s foreground branch is skipped, so no
foreground service runs and the inbuilt voices are silenced in the background on 17. A default may protect everyone who
has not chosen otherwise; it may not put a persistent notification back on the phone of the person who switched it off.
The cost of the choice is in front of him at the switch, in the description. DO NOT change this without the owner
saying so, and here is the change if he ever does: in `screenInFront` `if (!showNotificationFlag && !notificationDefaultOn())
return`; the same `|| notificationDefaultOn()` in `onStartCommand` and `onCreate`; and the drawn value in
`AdvancedScreen.kt` (the line has moved since this entry was first drafted: 0035's Advanced-screen audit added seven
lines above it) made `(showNotification || notificationDefaultOn()) && !foregroundRefused`. That would make the
switch unable to turn it off at all, which is why it needs a string saying so.

**THE NOTIFICATION ITSELF, AND WHAT HE DECIDED ABOUT IT.** He asked for no notification at all: *"notification nahin
dikhni chahiye, bilkul bhi nahin"*. He was told, from the documentation rather than from memory, that a foreground
service cannot run without one on any version - `startForeground(int, Notification)` takes a non-null Notification, and
the permission page says apps "must include a notification when they start a foreground service". He then decided to
leave it as it is: *"theek hai, jaisa hai vaisa hi rehne do. jab on karna hoga to on kar lenge, nahin karna hoga to nahin
karenge."* So: the notification stays as it is - IMPORTANCE_LOW, no badge, no sound, tap opens the app - the default
stays `SDK_INT >= 37`, and the switch stays the control. Nothing about the notification changed on 2026-12-27.

**THE DEFAULT-ON-EVERYWHERE CHANGE IS PARKED, NOT REJECTED.** He said *"service sabhi mein chalu kar do na bhai, sabhi
mein, sabhi version mein. koi dikkat nahi hai"*, and a patch making `notificationDefaultOn()` answer `true` everywhere
was written and is held (commit 95266645, not landed). It is the right answer if he ever asks for the notification to be
on by default; it is not what he asked for when the notification itself became the objection. Do not reopen it without
him asking.

**THE PLATFORM FACTS, so the next person does not re-derive them.** All read on 2026-12-27:
- An FGS cannot run with no notification, 24-37. There is no notification-less API and a null notification crashes.
- IMPORTANCE_MIN is the quietest legitimate form: "Makes no sound and doesn't appear in the status bar", still in the
  shade. The channels page says all notifications "regardless of importance, appear in non-interruptive system UI
  locations, such as in the notification drawer". It cannot be reached by editing our channel: "Once you submit the
  channel to the NotificationManager, you can't change the importance level", so MIN needs a NEW channel id and the old
  one deleted. Not done, because he decided to leave the notification as it is.
- On 13+ with POST_NOTIFICATIONS denied, the notification is not drawn in the shade at all: "they still see notices
  related to foreground services in the Task Manager but don't see them in the notification drawer". The service keeps
  running and keeps the audio privilege.
- Never requesting POST_NOTIFICATIONS would put every modern phone in that state permanently - and it would cost him his
  own announcements, because `Announcements.kt` checks the permission before posting, plus the voice-download
  progress. That trade was offered to him in those terms and he did not take it.
- No documented route to the audio privilege without an FGS on 17. The page's two waivers are the exact-alarm one
  (USAGE_ALARM streams, not accessibility speech) and "System started FGS ... started by system-server delegation ...
  or by system bindings representing an elevated foreground state to perform dedicated functionality (such as for a
  VoiceInteractionService)". A TTS engine bound by the system's TTS manager is not named there, and for targetSdk 35+ an
  `[in-bind-service]` start is not an allowed FGS start at all . We cannot trigger that classification.

**What is still NOT fixed, in the words he will test: THE FIRST UTTERANCE AFTER A REBOOT IS SILENT UNTIL A SCREEN OF THE
APP IS SHOWN ONCE.** With the switch ON, the phone just rebooted, and no Easy Voice screen shown, a TalkBack utterance
is silenced - and after a kill the same, because a process Android restarts is in the background too. On Android 12+ an
app cannot start a foreground service from the background at all (it throws
`ForegroundServiceStartNotAllowedException`), and from Android 15, for an app targeting 35+ (ours is 37), the exemption
that used to cover us is gone (the FGS allow-start reasons in AOSP's `ActiveServices`, and the install-freeze case). The start is refused outright, not
delayed. And a BOOT_COMPLETED receiver does not help, which is the obvious fix somebody will propose next: from Android
15 a boot-completed broadcast may not start a `mediaPlayback` foreground service either. Nobody should read this note as
Android 17 having been solved - only as the legal cases having been taken.

**WHAT A DEVICE PASS WOULD SHOW, which is the only thing that proves any of it.** Before, on Android 17, with the app
not opened since boot: `adb shell dumpsys activity services com.sachinbaria.easyvoice` lists no service for the package;
TalkBack reading another app produces no sound; logcat carries an `AudioHardening` line naming our uid with
`level: partial`. After, with the app opened once and then left: the same `dumpsys` shows the service with
`isForeground=true` and a `foregroundServiceType` of `mediaPlayback`, the notification "Easy Voice active" is up (unless
notifications are off for the app), the same TalkBack reading is audible, and there is no `AudioHardening` line for our
uid. Still silent, and expected to be: after a reboot or a kill with no screen shown, and with the switch explicitly
OFF. An emulator can show the `dumpsys` state, the notification, and the presence or absence of the `AudioHardening`
line; it cannot show that a person hears the speech, and the TalkBack-in-another-app case needs a screen reader
installed on the image, so the audible half is a phone pass.

SERVICE SLICE A (2026-12-28): EasyVoiceTtsService.kt, the foreground service and the notification. 26 comment blocks,
152 comment lines out, 87 in, no code line touched: stripped of comments the file is identical to the tip, and every
removed line was a comment. One behaviour, as the owner's rule for this file asks, and the decisions it was holding are
below. Where the reasoning already had a home it stays there and the line carries a pointer: the four
`stopForegroundNow()` callers, `START_STICKY`, IMPORTANCE_LOW with no badge and no sound, and the denial path are all in
"Android 17, the foreground service, and the notification" above; the four callers are enumerated there.

- AUDIT ITEM 9, THE CHANNEL'S NAME. The foreground channel carried a name and nothing else, where the downloads
  channel next door has carried a description since it was written - so the one channel every user sees said only
  "Easy Voice" in the system's own notification settings and left the person guessing what it was for. AUDIT ITEM 8,
  THE ONE WORD OUTSIDE A SCREEN: the notification's title was a literal, the only string in the app that no
  resource held, so nothing could reach it; it is strings.xml now, the same words. The icon half of that item is NOT in
  that patch - a monochrome drawable and how it reads in the shade are a device check, not a string.
- NO BADGE, AND NOT YET A DESCRIPTION. A badge is the platform's "something new here" mark and a service that is
  running is not news: it would put a dot on the launcher for as long as Easy Voice is in the foreground. The
  description is the half of the channel that needs a sentence nobody has written, and it is not written in code
  because the strings are the owner's (2026-12-27: "kuchh bhi strings ko kuchh bhi chhedna nahi hai"). It stays in the
  audit ledger rather than being dropped or done quietly.
- THE FLAG, NEVER `activeNotifications()`. That binder call ran on EVERY utterance while the switch was
  on and the start had been refused, which is the owner's "bulane mein der" (2026-09-30). `foregroundStarted` is exact
  because only this service ever sets it and a new instance starts without it, and a refused start is not retried from
  an utterance at all: from the background Android 12+ refuses it every time. The stop is
  `ServiceCompat.stopForeground` with STOP_FOREGROUND_REMOVE, the value 1 this once passed by hand.
- THE THREE KINDS OF START, which is behaviour rather than narration. Three arrive at `onStartCommand`: a
  screen's, ours (ACTION_KEEP_STARTED), and Android's restart after a kill (intent == null). ONLY a screen's clears an
  earlier foreground refusal. And switching the notification off drops the FOREGROUND only, never the start: the start
  is what Android restarts us on. `applyForegroundSetting` follows the same rule from the other side - ON sends a start
  while the screen shows so the foreground begins now rather than at the next utterance in the background, OFF tells
  only a running service, so switching it off never creates one just to stop it again. OFF ended the STARTED state too
  from 2026-11-06 to 2026-11-11 (stopSelf) and no longer does.
- onCreate'S STEPS ARE GUARDED SEPARATELY ON PURPOSE, because a device where one fails must still run the others
  and a throw anywhere there leaves the phone with no voice. NO AUDIO FOCUS IS REQUESTED AT START any more: the reader
  takes it for its own speech, and taking it at service start stopped the music. The foreground raise comes AFTER
  loadAllSettings, because showNotificationFlag is a static that loadAllSettings fills and in a fresh process it
  was still false at that point, and it is asked again in every process because Android drops the request with the
  process that made it. The catch keeps the message and never `message!!`: many exceptions carry a null message, and
  this is the reporting path.
- THE DETECTOR'S LIBRARY LOADS AT START, not on first use: dlopen and the table warm used to land on the first
  utterance while the core loaded at start, and the answer is logged because it is the one line that says, in a real
  build's log, whether the phone's CLD2 is there at all. THE THREE CHECKS GO IN THE LOG, not only behind the
  dialog: they are the only thing that measures the DEVICE's CLD2 against recorded numbers, so one line puts that
  measurement in the log of the build he runs, before he opens anything, and a check that could not run says so.
- onDestroy: EACH STEP ON ITS OWN, for the same reason onCreate's are - shutting the clients down and releasing
  the bindings is what stops this process leaking a connection into every TTS engine on the phone, and until 2026-09-11
  a throw from stopForeground skipped the pool walk that follows. Every client the pool still holds is shut down, not
  only the ready ones (a wrapper at -1 can still hold the client that failed), a client still connecting is in no
  wrapper yet and its init callback is dropped with the main handler's messages, and the parked background scan step
  goes on now rather than waiting for an utterance end.
- HOW A FOREGROUND START BECOMES LEGAL (the 50-line AOSP block, now a pointer plus the facts that are not in the
  entry): the service is started again whenever one of the app's screens shows, from EvActivity.onResume; from Android
  15 for targetSdk 35+ `startForeground()` from the background is allowed only by the reasons
  `getFgsAllowStart_new()` combines - [no-binding] and [by-bindings], NOT [in-bind-service] - and TalkBack's
  TextToSpeech binds us THROUGH the system, so the binder is system_server and its REASON_SYSTEM_UID lands only in
  [in-bind-service]. Every cold start by TalkBack had its foreground start refused unless battery optimization is off,
  which is the owner's 2026-09-17 report, and Android 12-14 counted [in-bind-service] so it worked there. A screen in
  front is the documented exemption (REASON_PROC_STATE_TOP), and it also makes the service STARTED, which is what
  START_STICKY restarts. THE PLATFORM LIMIT ITSELF - Android 12+ refusing a foreground start from the background, and
  the in-bind-service exemption gone from 15 for targetSdk 35+, so the first utterance after a reboot is silent until a
  screen has been shown once - lives in the Android 17 entry above, where the platform facts belong, not in this file.
- THE START AT THE VISIBLE MOMENT (owner 2026-12-23 via main: "for foreground services there are already APIs
  ... use them") is the same start made at a moment the platform counts, and it is ADDITIVE: nothing is removed,
  because the started state is what makes the system restart us after a kill. Whether it can be the only start is a
  measurement (open the app, leave it, kill it, see whether the service comes back), not an opinion.
- THE ONE PLACE A SCREEN'S RESUME IS HANDLED. A cold open made three onStartCommands for one moment -
  MainActivity's recallWhenBound, EngineFinder.mainScreen's visible-moment start, and restoreForegroundFromScreen - and
  every later return made two. Now one function: with the switch ON, one visible-moment start per resume and the
  foreground put up on the instance already there instead of a second start; with it OFF, no start from here, because
  that stays with the main screen's own visible moment. A screen in front is allowed to start it, so an earlier refusal
  is cleared here as onStartCommand clears it for a screen's start.

SERVICE SLICE B (2026-12-28): EasyVoiceTtsService.kt, the callback and endSynthesis area. 19 comment blocks, 109
comment lines out, 74 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
what the client is told when an utterance ends, and how - and the ordering argument it was carrying already has a home
above ("The callback is answered before the synthesis thread is released", piper #82), as does the endSynthesis /
unlockSynthesis split ("The two ways an utterance ends"). What was only in the code is here.

- WHAT THE CLIENT WAS TOLD, AND WHAT WAS DONE ABOUT IT (2026-12-26, t0). t0 cost a night because its row said "-9" and
  three different things answer -9; the first version of the line then reported the ARGUMENT - "exit finish error -3"
  for an utterance whose client was handed done() - the same defect one level up: a line reporting an error nobody
  received. So the outcome is decided first, in one variable, and logged once at the end. THE CALLBACK'S CLASS NAME IS
  THE FACT THAT MATTERS MOST: AOSP creates FileSynthesisCallback for synthesizeToFile and PlaybackSynthesisCallback for
  speak, and nothing in the platform API says which one an engine was handed. The file's SIZE is deliberately absent -
  the file belongs to the client and we never see it, so a size would be a guess dressed as a measurement.
- A FILE CLIENT'S ANSWER IS WHETHER AUDIO WENT IN, NOT WHETHER THE CALLBACK WAS OPENED (2026-12-26, and this one was
  reachable): a file callback STARTED by the late-stop probe or by the keep-alive, but into which no audio was ever
  written, used to skip both branches and fall through to a bare done() - the client got onDone and a 44-byte WAV header
  with error null. That is the original lie back through a side door. `callbackCarriesAudio` is the input that closes
  it: it is set in writeToCallback when our PCM actually goes into the callback, and nothing else sets it.
- THE MATRIX, and every branch ends in exactly one of these: no callback / already finished / the client stopped us ->
  no-op, nothing dispatched; file client, audio written -> done(); file client, no audio written -> error(-5) then
  done(), started or not; playback client, audio written -> done(), done-audio-carried; playback client, spoken (a
  wrapped engine plays its own track) -> done(), success; nothing spoken -> error(<family code>) then done().
- NOT WHEN THE CLIENT ALREADY STOPPED US. AOSP's stop() sets the callback's status to STOPPED and has already told the
  client onStop; error() would overwrite that status (FileSynthesisCallback.error and PlaybackSynthesisCallback.error
  both assign it) and the client would get onError for an interrupt it asked for. stopsSeen counts onStop calls and
  stopsAtUtteranceStart is its value when this utterance began, so a stop arriving during it is stopsSeen above that;
  both are read under syncLock.
- THE BOUNDARY BETWEEN UTTERANCES IS RECORDED WHERE THE CLIENT IS TOLD (2026-12-27, port wiring #118). Recorded only in
  the finally at the end of onSynthesizeText, a stop arriving between the client's onDone and that finally was absorbed
  by the refresh, so the next utterance read stoppedBeforeStart false and the late-stop guard was skipped - which made
  PortWiringTest:299 a race against the emulator's speed: it passed on 722f359d (#116) and failed on the tree whose
  guard path was byte-identical (#118), because nothing in that window was decided by the app at all. This is the choke
  point every answering path passes, so a stop counted from here on is unambiguously the gap's. NOT when the client
  stopped us: that branch is a no-op, not an answer, and recording there would move the boundary for a stop that IS
  this utterance's.
- ERROR_OUTPUT (-5) IS FOR THE DEVICE, NOT FOR A SYNTHESIS FAILURE: the sound went to a device this client did not ask
  for, so its file has no audio in it, and -5 is the platform's own "a failure related to the output" - more exact than
  a synthesis failure.
- SPOKEN, AND THE CLIENT IS A PLAYBACK CLIENT: a wrapped engine never receives its own sound. Our service calls Google
  TTS's speak() as an ordinary client; Google plays through its own AudioTrack in its own process and hands its client
  progress callbacks only - so hasStarted() false is the NORMAL shape here, not a failure. done() alone is success: the
  person heard the sentence, and telling the client error() after that is the worst thing this method can do.
- NOTHING WAS SPOKEN, and the code is the family's own: -9 the language or voice cannot be spoken here, -4 the engine is
  the failure (threw, not ready, re-bound, could not take the chunk), -3 the synthesis produced nothing for this client
  and no engine fault explains it. SynthesisCallback.error(int) permits exactly ERROR_SYNTHESIS, ERROR_SERVICE,
  ERROR_OUTPUT, ERROR_NETWORK, ERROR_NETWORK_TIMEOUT, ERROR_INVALID_REQUEST and ERROR_NOT_INSTALLED_YET; the generic
  TextToSpeech.ERROR (-1) is none of them, which lint rejects and a client cannot act on.
- NO BARE NUMBER IS A RATE (owner, 2026-12-23: "remove the 16 kHz line itself"). 0 means NOT KNOWN YET and nothing
  starts a callback at an unknown rate: the rate comes from the voice that produced the sound - the Piper voice's own
  sample_rate, or the rate a piece arrives with. 22,050 played as 16,000 is three quarters of the pitch, which is why
  the rate is never a constant, and a callback somebody else started keeps its own.
- THE RATE THE LATE-STOP PROBE OPENS THE UTTERANCE'S OWN TRACK AT, AND WHY IT IS NOT A RATE OF OURS (2026-12-25). The
  probe has to call start(), which takes a rate, before any sound of this utterance exists, and the track carries NONE
  of our sound - it plays on the engine's own track or on the player's - so the only honest rate is the device's own
  output rate, read from the platform. requestRate IS NOT THIS: it is `(request?.speechRate ?: 100) / 100.0f`, the
  client's speech-rate PERCENTAGE, a speed multiplier, 1.0 at normal, which names no Hz at all - SynthesisRequest has no
  sample-rate field, and 1.0f passed here is one frame per second. It cannot become a playback rate later either: once
  the callback has been started the direct sink is excluded by its own condition (it requires hasStarted() false), so
  every piece of this utterance's sound still goes to the track that carries it, at the voice's own rate.
- TWO NOTIONS OF "THE UTTERANCE ENDED" LIVE IN THIS PAIR OF FUNCTIONS, ON PURPOSE (2026-12-27): the mark decides WHO
  ANSWERS the client, by callback identity, and stopsAtLastEnd decides what the NEXT utterance believes about a stop, by
  a counter gated on hasFinished(). They are not two spellings of one idea and must not be unified - that is precisely
  the change that made port wiring #117 red twice in one night, because a boundary that moves when a client is answered
  is not a boundary any more (13813426 for this one, 2d92ca0f for the boundary). WHICH UTTERANCE THE ENGINE ITSELF ENDED
  is held as that utterance's own callback (2026-12-27, t0's race): the tail of onSynthesizeText answers -3 when nothing
  spoke and is woken by endSynthesis's notify, so without this mark it can answer a sentence that played (run#72: 2 of 5
  clients told -3 after 60,960 frames were delivered). THE IDENTITY IS THE CALLBACK INSTANCE AND THE COMPARISON IS
  `!==`; nothing here may become equals() or a hash, because a platform override would make two utterances look like one.
- THE SAMPLES ARE WRITTEN AS SHORTS, NOT AS TWO BYTES BY HAND (2026-12-24): the callback's stream is 16-bit little-endian
  mono, exactly what a LITTLE_ENDIAN ShortBuffer writes; the ByteArray stays because SynthesisCallback has only the
  byte[] overload. At 1.0 the per-voice multiply is exact, and below 1.0 it is the only place that share is applied.
- THE DEFERRED WORK AT THE END OF AN UTTERANCE: a release that waited for this sentence (releaseHeldEngine), the
  recovery a failed load deferred, and the engine a failed load decided to let go of. All three happen here, once, and
  not before the sentence they would have cut - a failure set aside for the sentence and then forgotten is worse than
  the tear-down it replaced - and on the same main thread the immediate path used.
- A TRACK THAT WILL NOT START IS NOT A SILENCE (2026-12-25): the chunk's listener ends the utterance with an error, and
  the log line says why it was not heard.

HEBREWFRONTEND SLICE PM (2026-12-28): HebrewFrontend.kt, the record over the file's opening banner. 1 comment block, 20
comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - what the
Hebrew frontend is and what it must not lose.

- THE HEBREW FRONTEND (2026-12-23): Nakdimon, then Piper's Hebrew rules. he_IL-saspeech-medium was trained on this pair and
  on nothing else. Nakdimon restores the niqqud a Hebrew text is written without (a 21.3 MB ONNX model, MIT,
  elazarg/nakdimon v2, downloaded on demand like a voice, never in the APK), and HebrewRules turns the pointed text into IPA.
- THE INPUT ALPHABET IS THE MODEL'S OWN (nakdimon-onnx config.json, embedded in the file so nothing is parsed at run time):
  Hebrew letters, a handful of punctuation marks, and two placeholder tokens - "5" for a digit, "O" for anything else it does
  not know. So a digit is not dropped here, it is marked; what it sounds like is decided by HebrewNumbers BEFORE the model
  sees it, and anything that lands on "O" (Arabic, Cyrillic, a stray symbol) is counted in droppedOther so the loss is visible
  rather than silent.
- THE OUTPUT IS THREE CLASSIFICATIONS per input character (niqqud, dagesh, sin), put back on the letter dagesh first, then
  the sin dot, then the point, exactly as the Python does.

HEBREWFRONTEND SLICE PN (2026-12-28): HebrewFrontend.kt, the record over ids(). 1 comment block, 8 comment lines out, 1 in, no
code line touched: stripped of comments the file is identical to the tip. One behaviour - the whole text goes in as one
sequence.

- THE WHOLE TEXT AS ONE SEQUENCE, of its own length (2026-12-26). This ONNX export takes a variable-length batch - Piper's own
  diacritizer hands it `[[id for c in letters]]` and nothing else - while upstream Nakdimon pads every 80-character row,
  because that is what ITS graph was trained to see.
- PADDING HERE WAS NOT HARMLESS: the harness caught the same sentence pointed differently from Piper's ("בישראל" ->
  bejisʁaˈel against bejisʁeelˈe), because a padded attention window is a different context for every letter in it. The ids
  are the model's alphabet, in its own order.

HEBREWFRONTEND SLICE PO (2026-12-28): HebrewFrontend.kt, the record over the three casts. 1 comment block, 7 comment lines
out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - why the unchecked cast
is the honest way to say what ORT returns.

- The pointed text, for one row at a time.
- THE THREE CASTS BELOW CANNOT BE CHECKED AT COMPILE TIME, because ORT's Java API hands back Object and the shape is the
  model's, not the type system's: each of the three outputs is a float tensor [1, length, 3] and getValue() returns
  float[][][], which Kotlin spells Array<Array<FloatArray>>.
- The suppression is the honest way to say that - the alternative is a build that fails on -Werror for a cast the library
  makes unavoidable, or a run-time wrapper that adds nothing.

HEBREWFRONTEND SLICE PP (2026-12-28): HebrewFrontend.kt, the record over the three-argument sentences(). 1 comment block, 5
comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - one chunk
in, the voice's phonemes out.

- ONE CHUNK IN, THE VOICE'S PHONEMES OUT, in Piper's own order (phonemize_hebrew.py): the numbers are spoken first, then
  Nakdimon points the text, then HebrewRules makes the IPA, and that IPA is the phoneme stream - one list, because Piper's
  Hebrew frontend returns one sentence and the app's chunker has already cut the text.

HEBREWFRONTEND SLICE PQ (2026-12-28): HebrewFrontend.kt, the record over the number spelling. 1 comment block, 6 comment lines
out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - numbers are spelled
before the model sees them.

- THE NUMBER SPELLING IS NOT PIPER'S (HebrewNumbers.kt), and it is here because Piper's frontend drops a digit: it reaches the
  model as the token "5" and comes back as nothing.
- A screen reader that reads "יש לי 3 תפוחים" as "יש לי תפוחים" has lost the number, so the number is spelled as the Hebrew
  word a speaker says, and it then goes through Nakdimon like any other word, so the phonemes stay the voice's own.

HEBREWFRONTEND SLICE PR (2026-12-28): HebrewFrontend.kt, the record over Latin letters in a Hebrew text. 1 comment block, 11
comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - a Latin
word is not transliterated and no longer goes silent.

- LATIN LETTERS ARE STILL DROPPED HERE, AS PIPER DROPS THEM. There used to be a HebrewLatin.kt beside this file that spelled a
  Latin word a letter at a time by its name ("iPhone" -> איי-פי-איי-או-אן-איי), which is how an acronym is read and not how a
  word is; it was never wired, and it was deleted on 2026-12-27 rather than fixed, because the answer to a Latin word is not a
  transliteration this tree does not have - it is the caller's own eSpeak voice, which is what the four-argument overload
  does.
- WHAT CHANGED ON 2026-12-27: dropping them is still what THIS call does, and it is no longer the end of the story, because a
  dropped word is a silent word. The four-argument overload cuts the text at the script change and hands each Latin run to the
  caller (eSpeak, in PiperEngine), which is the app's own English voice saying the word instead of nobody saying it.

HEBREWFRONTEND SLICE PS (2026-12-28): HebrewFrontend.kt, the record over the script cut. 1 comment block, 10 comment lines
out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - where the text is cut
at a script change, and what leaves the Hebrew side.

- WHERE THE SCRIPT CHANGES, AND WHAT LEAVES THE HEBREW SIDE (2026-12-27). The Hebrew voice's frontend says Hebrew and nothing
  else - Piper's own hebrew_to_ipa turns "שָׁלוֹם iPhone" into "ʃˈalom " - so a Latin word inside a Hebrew utterance was not
  mispronounced, it was absent, and the sentence was read with a hole in it. This cuts the text where the script changes, so
  a run of Latin words can be handed to the caller's own eSpeak and its phonemes merged back in order (PiperEngine's Hebrew
  branch).
- WHAT LEAVES THE HEBREW SIDE IS A WORD AND ONLY A WORD: a run is the caller's business only if it holds a letter of its own.
  Spaces, commas, digits and a lone dash belong to the side they sit in, so "שלום, iPhone!" keeps its comma with the Hebrew
  and its exclamation with the Latin, and a text that is only digits stays on the Hebrew side, where HebrewNumbers spells it
  as the Hebrew word this voice was trained to say.

HEBREWFRONTEND SLICE PT (2026-12-28): HebrewFrontend.kt, the record over the already-pointed test. 1 comment block, 5 comment
lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - when a text is
pointed again.

- PIPER'S OWN TEST for "already pointed" (its _NIQQUD_PATTERN), with one addition: a spelled number or letter is a NEW word
  with no points, so a pointed sentence that gained one is pointed again whole rather than left with a vowelless word in it.
- Nakdimon strips what is there first, so re-pointing costs the original points nothing.

HEBREWFRONTEND SLICE PU (2026-12-28): HebrewFrontend.kt, the record over the four-argument overload. 1 comment block, 6
comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - the same
frontend with every non-Hebrew run spoken by the caller's voice.

- THE SAME FRONTEND, WITH EVERYTHING THAT IS NOT HEBREW SPOKEN BY [latin] (2026-12-27). Piper's frontend has no phonemes for
  a Latin word and drops it; this app's rule is that nothing goes silent, so each Latin run is handed to [latin] (eSpeak, in
  PiperEngine) and its phonemes are put back in the order the text was read.
- A run whose phonemes come back empty is left out rather than kept as a gap, and a frontend that throws for one run does not
  take the Hebrew down with it. A text with no Latin word in it is exactly the three-argument call, so a Hebrew sentence is
  pointed and read whole, as before.

ANNOUNCEMENTS SLICE PW (2026-12-28): Announcements.kt, the record over the pipeline. 1 comment block, 9 comment lines out, 1
in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - how a developer's message
reaches a phone.

- ANNOUNCEMENTS FROM THE DEVELOPER (owner, 2026-12-16: "notification user ko bhej sakun ... notification ko aani chahie ...
  notification bhejne ke liye ek alag sa app"). The owner writes a message in the sender app (the :sender module); it goes to
  Firebase Cloud Messaging, Android's push service, as a data message to the topic "announcements"; every phone with Easy
  Voice joined that topic once, and Google Play services - which keeps one connection open for every app - hands the message
  to AnnouncementService, which shows it as a notification on the "Announcements" channel. A screen reader reads it as it
  arrives.

ANNOUNCEMENTS SLICE PX (2026-12-28): Announcements.kt, the record over what Firebase starts and when. 1 comment block, 12
comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - nothing
of Firebase runs at the process start.

- WHAT RUNS, AND WHEN, read in the Firebase SDK's own source (firebase-android-sdk, firebase-messaging 26.0.3).
- NOTHING AT THE PROCESS START. Firebase's FirebaseInitProvider would start FirebaseApp on the main thread at every process
  start, and FirebaseMessaging is an alwaysEager component (FirebaseMessagingRegistrar), so its executors, lifecycle callbacks
  and token checks would come with it - in front of the first word a screen reader asks for after Easy Voice's process was
  started for it. The manifest removes that provider; Firebase starts here, on its own background-priority thread, when the
  service is ready (its startup walk has ended), when the main screen opens, and when the switch changes - and not at all
  once the user has switched announcements off and the topic was left. Started, the SDK keeps its registration fresh itself
  (Store.Token: once a week).

ANNOUNCEMENTS SLICE PY (2026-12-28): Announcements.kt, the record over an arriving message. 1 comment block, 5 comment lines
out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - an arriving message
needs no Firebase start.

- AN ARRIVING MESSAGE NEEDS NO FIREBASE START: the receiver, the broadcast processor and FirebaseMessagingService's dispatch
  use no FirebaseApp, and its analytics are guarded and off unless the message asks for them (MessagingAnalytics: "google.c.a.e"
  = "1", and BigQuery export, default off).
- The sender sends neither, so nothing about a message is logged anywhere.

ANNOUNCEMENTS SLICE PZ (2026-12-28): Announcements.kt, the record over the topic subscription. 1 comment block, 7 comment lines
out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - joining the topic once
per installation.

- THE TOPIC FOLLOWS THE INSTALLATION: TopicSubscriptionClient joins it at
  fcmregistrations.googleapis.com/.../registrations/{installation id}/topicSubscriptions/announcements, so joining once per
  installation is enough.
- What was applied is kept (announcements_applied), and a new installation id clears it (AnnouncementService.onRegistered;
  Firebase: a new id's "topic subscriptions aren't carried over").

ANNOUNCEMENTS SLICE QA (2026-12-28): Announcements.kt, the record over the build without google-services.json. 1 comment
block, 2 comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
the app without Firebase configured.

- WITHOUT app/google-services.json at build time nothing of this exists in the app's behaviour: configured() is false, the
  switch is not drawn, nothing starts.

ANNOUNCEMENTS SLICE QB (2026-12-28): Announcements.kt, the record over when the channel is created. 1 comment block, 11 comment
lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - the channel
exists before the first announcement.

- THE CHANNEL EXISTS BEFORE THE FIRST ANNOUNCEMENT (2026-12-24). It used to be created inside show(), so until the
  developer's first message arrived the channel was not in system Settings at all: a user who wanted to allow it, or to
  silence it, had nothing to look at. And a channel first created by an older build keeps that build's importance for good,
  because Android does not let an app raise a channel's importance after the user has seen it. LangStore.preload calls this on
  its own background thread as the process starts, so the channel is there the moment the app first runs; show() calls the
  same function, so there is exactly one definition of the level.

ANNOUNCEMENTS SLICE QC (2026-12-28): Announcements.kt, the record over the channel's importance. 1 comment block, 5 comment
lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - the announcement
is a heads-up one.

- HIGH, not DEFAULT (owner, 2026-12-22: the announcement is the kind that comes to the top of the screen). IMPORTANCE_HIGH is
  what makes a notification a heads-up one: it drops over whatever is on screen and rings, instead of waiting silently in the
  shade for the next pull-down.
- The sound is the device's own notification sound, so it is the one the user already knows; nothing here picks a sound of its
  own.

ANNOUNCEMENTS SLICE QD (2026-12-28): Announcements.kt, the record over the second ensureChannel call. 1 comment block, 4
comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - show()
re-uses the definition instead of making a second one.

- THE CHANNEL IS DEFINED ONCE, AND IT IS DEFINED EARLIER (2026-12-24): ensureChannel runs as the process starts, so the
  channel is in system Settings before the first announcement rather than after it.
- This call is the same definition, not a second one.

ANNOUNCEMENTS SLICE QE (2026-12-28): Announcements.kt, the record over the tap's intent flags. 1 comment block, 10 comment
lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - a tap keeps the
task the user was in.

- THE TASK SURVIVES THE TAP (2026-12-24). CLEAR_TOP alone does not mean "reuse the running screen": the platform's own note
  on the flag says that when the designated activity's launch mode is "standard" - and MainActivity declares no launchMode -
  "it too is removed from the stack and a new instance is launched in its place to handle the incoming intent". So tapping an
  announcement while the user was in Voice setup, Languages or an app's configuration destroyed that stack and restarted Easy
  Voice at its root, losing the screen and the tab they were on.
- SINGLE_TOP is what makes CLEAR_TOP read as intended: everything above MainActivity is closed and the running instance is
  reused.

ABOUTACTIVITY SLICE QF (2026-12-28): AboutActivity.kt, the record over why the screen exists. 1 comment block, 5 comment
lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - About is a screen
of its own.

- About - an Easy Voice screen with no AutoTTS counterpart, asked for on 2026-09-03: "hamara alag hi proper, hamara
  standalone hai".
- It is the one place that says whose app this is and what it is built on, and it took over the two facts the Advanced tab's
  "Information" section used to show at the bottom, so a screen reader meets them once rather than twice.

ABOUTACTIVITY SLICE QG (2026-12-28): AboutActivity.kt, the record over where the screen is reached from. 1 comment block, 4
comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - About and
help lives in More options.

- ITS OWN SCREEN, OPENED FROM THE THREE-DOT MENU (owner, 2026-12-08: "about and help wala Jo aapane tab banaya tha vah fir se
  Mor option Mein Hi Dal Do ... Vahi sahi hai").
- From 2026-12-03 to 2026-12-08 it was the main screen's fifth tab; it is "About and help" in More options again.

ABOUTACTIVITY SLICE QH (2026-12-28): AboutActivity.kt, the record over the donation's place. 1 comment block, 5 comment lines
out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - the donation is part of
the About page.

- THE DONATION IS PART OF THIS PAGE (owner, 2026-12-09: "donate wali screen alag se nahin about wali screen Mein Hi donate
  wala a Jana chahie").
- From 2026-12-03 to 2026-12-09 it was its own screen (Donate, in More options); its heading, its three paragraphs and its
  button are here now, after the two buttons and before the copyright, which stays the page's last line.

ABOUTACTIVITY SLICE QI (2026-12-28): AboutActivity.kt, the record over the licence section that is gone. 1 comment block, 6
comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - no
licence section, and only the owner brings it back.

- NO LICENCE SECTION (owner, 2026-09-23: "licence wala jo dialog hai vah hata do, licence wala jo button hai vah bhi hata do ...
  licence ke related kuchh bhi chijen nahin rakhni hai ... jab rakhni hogi to main bata dunga").
- The "View Licenses" button, its dialog, res/raw/apache_license_2_0.txt and the info icon only that button used are all gone.
  Put them back only when the owner asks.

ABOUTACTIVITY SLICE QJ (2026-12-28): AboutActivity.kt, the record over the page's layout. 1 comment block, 11 comment lines
out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - what the page holds and
how it looks.

- THE VISION HACKS PAGE (owner, 2026-10-14/15): the developer and maintainer in the centre, highlighted; the people thanked,
  all in ONE line ("ek hi jagah per": a stop and a row per name took too much screen); what the app is; and two buttons side
  by side: the Telegram channel, then the user guide (the help bot, the group and a first donation button went on the owner's
  word on 2026-10-15; the donation is back since 2026-12-09, as its own section below them).
- Colours are the app's own theme and nothing new ("color aapko standard hi rakhna hai"): the highlight is the scheme's
  `primary`, the buttons are EvButton's, and both follow the system's light or dark mode as every screen does.
- The user guide's text is the owner's exactly (res/raw/user_guide.txt, byte for byte their file).

ABOUTACTIVITY SLICE QK (2026-12-28): AboutActivity.kt, the record over why the developer's words are not translated. 1 comment
block, 7 comment lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour -
the owner's own lines stay in code.

- THE DEVELOPER'S OWN WORDS STAY IN CODE, NOT IN strings.xml (owner, 2026-11-04: "copyright or developer name ... x m l Mein
  vah chijen Nahin aani chahie ... translate nahin karna chahie"). Play Console translates every string in strings.xml; these
  lines are the owner's own - who made the app, whose team it belongs to, the thanks, the channel, the copyright - and read
  the same in every language.
- The page's own labels (About, Version, About this app, Read user guide) stay in strings.xml and are translated.

ABOUTACTIVITY SLICE QL (2026-12-28): AboutActivity.kt, the record over the version line. 1 comment block, 4 comment lines out,
1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - the version comes from the
build.

- Version comes from the build itself - BuildConfig.VERSION_NAME is the versionName in app/build.gradle.kts, written by AGP at
  compile time - so it is this build's real value with no PackageManager call and no API-33 branch.
- It used to read its own PackageInfo, which needs PackageInfoFlags on 33+.

ABOUTACTIVITY SLICE QM (2026-12-28): AboutActivity.kt, the record over the donation section. 1 comment block, 10 comment lines
out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - the donation is a
hand-off to the phone's UPI apps and nothing else.

- SUPPORT EASY VOICE (the donation, owner 2026-12-03; on this page since 2026-12-09). Its own heading, so heading navigation
  reaches it, then what the money does and how the button works, then the button.
- THE BUTTON HANDS THE PAYMENT TO THE PHONE'S UPI APPS through the platform's own pieces, nothing of ours in between: an
  ACTION_VIEW intent with the UPI "pay" link (the scheme every UPI app registers for), shown through Intent.createChooser so
  EVERY such app is listed and none is picked for the user.
- Nothing is paid from here; the amount is chosen and the payment confirmed in the app the user picks.

ABOUTACTIVITY SLICE QN (2026-12-28): AboutActivity.kt, the record over where the buttons sit. 1 comment block, 6 comment lines
out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - every button is at the
page's foot.

- EVERY BUTTON OF THE PAGE IS AT ITS FOOT, just above the copyright (owner, 2026-12-10: "user guide aur Telegram ... sabse
  niche ... donation ke niche ... copyright ke just upar"): Donate, then the Telegram / user guide pair.
- The facts above read first; the actions follow in one place.

ABOUTACTIVITY SLICE QO (2026-12-28): AboutActivity.kt, the record over the button pair's shape. 1 comment block, 6 comment
lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - the pair is side
by side and even.

- The pair is SIDE BY SIDE (owner, 2026-10-15: "upar niche nahin, agal-bagal"): the app's own pair shape (Share logs / Clear
  logs), each half the row.
- The Telegram label wraps to more lines than "Read user guide", so the row takes its tallest button's height
  (IntrinsicSize.Min) and both fill it: one even pair, not two buttons of different heights.

ABOUTACTIVITY SLICE QP (2026-12-28): AboutActivity.kt, the record over the UPI package query. 1 comment block, 4 comment
lines out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - how the app knows
whether any UPI app can take the link.

- The manifest's <queries> names the upi scheme, so the package manager can say whether any app takes it (Android 11's package
  visibility): Intent.resolveActivity answers null when none does, and a message says so instead of an empty chooser.

ABOUTACTIVITY SLICE QQ (2026-12-28): AboutActivity.kt, the record over the user guide dialog. 1 comment block, 8 comment lines
out, 1 in, no code line touched: stripped of comments the file is identical to the tip. One behaviour - the guide is the
owner's own file, line by line.

- THE USER GUIDE, built into the app (owner, 2026-10-14): the owner's own file, res/raw/user_guide.txt, kept byte for byte, so
  its text is exactly theirs and a new guide is a new file with no code change.
- Every line of it is its own Text - one paragraph, one stop for a screen reader - and its blank line only separates.
- A short line ending in ':' or '?' ("What is Easy Voice?", "Dual Languages Mode:" ...) is a title, so it is a heading:
  heading navigation then jumps from one section to the next. The dialog's text slot does not scroll by itself (material3's
  AlertDialog gives it only a weight), so the Column does.

SPANNAMER SLICE QR (2026-12-28): SpanNamer.kt, the record over the port's order. 1 comment block, 23 comment lines out, 1 in,
no code line touched: stripped of comments the file is identical to the tip. One behaviour - the order the answers come in when
naming one script run.

- NAMING ONE SCRIPT RUN: the language a run of one script is read in. Ported from nameRunAlone (tts_engine_core.cpp:2595).
- THREE ANSWERS COME BEFORE THE DETECTOR IS ASKED AT ALL: script 0, nothing classified (digits, ASCII punctuation, spaces,
  emoji) - "un", or the first enabled LATIN language when there is one, which is why a bare number is read in the Latin voice;
  slots 7..25, SCRIPT_FIXED_LANG, the scripts CLD2 has no model for; slots 34..63, kUniFixedSlotLang, where CLD2's own answer
  is "un" or a private tag, so the language is the script's.
- EVERYTHING ELSE IS CLD2'S: the run's bytes, cleaned of anything that is not UTF-8, at most 1024 of them, with the per-script
  hint the language list derived. The answer is kept only if the user has that language enabled; otherwise the first rank of
  the three-answer summary that is enabled, and otherwise the script's fallback. Getting that order wrong changes the voice of
  a span, which is what the whole port is for.
- NOT PORTED HERE: the core's thread-local answer cache (cld2Cache). It is a cache, not a decision: with it the same bytes and
  hint answer the same language, and without it they answer the same language more slowly. It comes back with the call site,
  where the cost is measurable.

SPANNAMER SLICE QS (2026-12-28): SpanNamer.kt, the record over clean(). 1 comment block, 4 comment lines out, 1 in, no code
line touched: stripped of comments the file is identical to the tip. One behaviour - invalid UTF-8 becomes a space.

- cld2Bytes (tts_engine_core.cpp:2170): every byte that does not begin or continue a valid UTF-8 sequence becomes a space.
- The core does this in place and only when it finds something to replace; this returns the original array when there is
  nothing to replace.

SPANNAMER SLICE QT (2026-12-28): SpanNamer.kt, the record over canonicalLanguage. 1 comment block, 6 comment lines out, 1 in,
no code line touched: stripped of comments the file is identical to the tip. One behaviour - the codes CLD2 and Android
disagree about.

- THE LANGUAGES OF A SHARED SCRIPT (tts_engine_core.cpp:2787-2810).
- canonicalLanguage folds the codes CLD2 and Android disagree about, so that "he" and "iw" are one language when a slot is
  asked which languages write it. languageSlot is which slot a code writes: 1..6 for a script several languages share, 7..25
  for a script one language is read in.

SPANNAMER SLICE QU (2026-12-28): SpanNamer.kt, the record over nameSpanTexts. 1 comment block, 6 comment lines out, 1 in, no
code line touched: stripped of comments the file is identical to the tip. One behaviour - which naming a script gets.

- EVERY RUN NAMED (tts_engine_core.cpp:3381). A script one enabled language writes is named run by run; a script two or more
  write is named sentence by sentence over the whole utterance, which is nameSharedSentences.
- The shared branch is SharedSentences.name: over every text of the utterance together, sentence by sentence.

SPANNAMER SLICE QV (2026-12-28): SpanNamer.kt, the record over foldAndSpansFlat. 1 comment block, 5 comment lines out, 1 in, no
code line touched: stripped of comments the file is identical to the tip. One behaviour - the two shapes the app asks the fold
and walk for.

- The fold, then the walk, in the two shapes the app asks for (tts_engine_core.cpp:3477).
- With `singleStops` and a fold of exactly one UTF-16 unit the caller answers that case without spans, so they are not computed.
  `forRecord` is processDirect's shape: the fold slot is empty because the record already carries the text, which IS the fold
  there.

SPANNAMER SLICE QW (2026-12-28): SpanNamer.kt, the record over chunksSpansFlat. 1 comment block, 11 comment lines out, 1 in, no
code line touched: stripped of comments the file is identical to the tip. One behaviour - the chunks of one utterance are named
together.

- processDirect's records (mix and multilingual), for each chunk of type 0, 1 or 2 that is not empty: what
  foldAndSpansFlat(chunk, singleStops, true, true) answers for it - the fold slot as "" (the record carries the chunk's text,
  which IS the fold: buildMixChunks folded it), then the triples, a span covering the whole chunk as "" - and nothing for any
  other chunk (tts_engine_core.cpp:3510).
- Unlike foldAndSpansFlat one chunk at a time, the chunks' runs are named TOGETHER: the chunks are one utterance, so a sentence
  of a shared script that an English word or a number cuts into chunks is still one sentence, named once, and the chunks in
  between are read for their sentence ends.

SPANNAMER SLICE QX (2026-12-28): SpanNamer.kt, the record over the record array. 1 comment block, 11 comment lines out, 1 in,
no code line touched: stripped of comments the file is identical to the tip. One behaviour - the shape the service reads, and
why nothing is escaped.

- THE RECORD ARRAY THE SERVICE READS (tts_engine_core.cpp:1694-1723). processDirect answers a flat String array: for each
  chunk, the number of fields that follow it, then type, "0" (the retired kind field), the chunk's language and its text, and
  then - for a chunk of type 0, 1 or 2 that is not empty, when detection is on - the fold and the span triples that
  chunksSpansFlat answers for that same chunk.
- One element per field, which is why nothing here is escaped or joined: the old packed string needed U+001D/U+001E/U+001F
  escaped inside the text, and an unescaped U+001E once cost the rest of the utterance.

SPANNAMER SLICE QY (2026-12-28): SpanNamer.kt, the record over processDirectRecords. 1 comment block, 8 comment lines out,
1 in, no code line touched: stripped of comments the file is identical to e62fc67. One behaviour - why `detect` is handed in
rather than read.

- `detect` IS A PARAMETER BECAUSE THE C++ READS IT FROM ITS OWN STATE. The core takes it from the reading settings
  processDirect snapshots; this function has no process state to read, so the caller hands it over.
- It is required rather than defaulted: with the flag wrong the array is the other shape - a record with no fold and no spans -
  and a default would let a caller that forgot it produce that shape silently.
- The dual path is this function with detect = false: buildMixChunks(isDual = true) makes the chunks, and the core writes no
  extras for them either.

VOICESETUP SLICE QZ (2026-12-28): VoiceSetupActivity.kt, the record over SAVED_LANG_INDEX. 1 comment block, 4 comment lines
out, 1 in, no code line touched: stripped of comments the file is identical to e62fc67. One behaviour - where the screen is is
carried by the framework's own saved state.

- WHERE THE SCREEN IS IS CARRIED BY THE FRAMEWORK'S OWN SAVED STATE (2026-12-24): a plain field re-read from the intent in
  onCreate put the screen back on the language it was OPENED on after every recreation - a rotate, a fold, a resize, a
  font-size or theme change, a process death. Nothing declares android:configChanges, so recreation is the ordinary case here.

VOICESETUP SLICE RA (2026-12-28): VoiceSetupActivity.kt, the record over sampleLauncher. 1 comment block, 4 comment lines out,
1 in, no code line touched: stripped of comments the file is identical to e62fc67. One behaviour - asking the engine for its own
sample, and where the launcher is assigned.

- ASKING THE ENGINE FOR ITS OWN SAMPLE (owner, 2026-09-16): the whole reasoning is on EngineSample; what lives here is the one
  thing only an Activity can do, because ACTION_GET_SAMPLE_TEXT is an ACTIVITY action.
- `registerForActivityResult` has to run before the Activity is STARTED, so it is assigned in onCreate above setContent - the
  documented place.

VOICESETUP SLICE RB (2026-12-28): VoiceSetupActivity.kt, the record over testClientReady/pendingTest. 1 comment block, 4
comment lines out, 1 in, no code line touched: stripped of comments the file is identical to e62fc67. One behaviour - the test
waits on its own screen.

- THE TEST WAITS HERE, ON ITS OWN SCREEN (2026-12-11), not on the service's synthesis thread: that thread is the reader's too,
  and AOSP stops only the CALLER's own current item on a flush (stopForApp), so a Test waiting there held the reader's speech
  behind it - up to the engine's 30 s init watchdog.
- testClientReady is set by the test client's own init; pendingTest is the one Test kept, dropped by a new press.

VOICESETUP SLICE RC (2026-12-28): VoiceSetupActivity.kt, the record over the sample result. 1 comment block, 4 comment lines
out, 1 in, no code line touched: stripped of comments the file is identical to e62fc67. One behaviour - which sample answers
count.

- getStringExtra unparcels the whole Bundle, and this one comes from ANOTHER app: a class this process cannot load is a
  BadParcelableException, and here it would land on the Test button.
- Only a LANG_AVAILABLE answer counts, as in Android's own Settings, and only a sentence in the language's own script
  (EngineSample.fitsLanguage) - an engine that did not recognise the language answered with its English one.

VOICESETUP SLICE RD (2026-12-28): VoiceSetupActivity.kt, the record over persistCurrent() before a language switch. 1 comment
block, 4 comment lines out, 1 in, no code line touched: stripped of comments the file is identical to e62fc67. One behaviour -
persist before switching.

- MUST persist before switching. persistVoiceSetup writes this screen's rows - the language's own key with row 0 - and reads
  LangStore.currentVoiceRows, which holds one language at a time: VoiceRows.load replaces it for the language we are about to
  move to. Skip this and everything configured before the last Next is silently thrown away.

VOICESETUP SLICE RE (2026-12-28): VoiceSetupActivity.kt, the record over the swipe threshold. 1 comment block, 4 comment lines
out, 1 in, no code line touched: stripped of comments the file is identical to e62fc67. One behaviour - a swipe moves to the
next or previous language.

- A SWIPE MOVES TO THE NEXT OR PREVIOUS LANGUAGE (owner, 2026-10-29), the main screen's tab swipe exactly: Modifier.draggable
  adds no semantics, so TalkBack's two-finger swipe reaches it as ordinary touch, the drag is added up and acted on once when it
  ends, so one flick moves one language, at SWIPE_THRESHOLD (48dp, MainActivity). Leftwards is Next. The sliders and dropdowns
  take their own drags first.

VOICESETUP SLICE RF (2026-12-28): VoiceSetupActivity.kt, the record over engineSample. 1 comment block, 4 comment lines out,
1 in, no code line touched: stripped of comments the file is identical to e62fc67. One behaviour - the three answers the sample
resolver gives.

- The resolver VoiceRows.speakTest asks: "" -> asked already, the engine had none; text -> the engine's own sentence; null ->
  gone to ask, and `retry` runs it again when the result lands.
- ActivityNotFoundException is caught because an engine need not declare the activity at all - AOSP's own Settings catches
  exactly this - and the empty string it caches means that engine is never asked again.

VOICESETUP SLICE RG (2026-12-28): VoiceSetupActivity.kt, the record over onDestroy. 1 comment block, 9 comment lines out, 1 in,
no code line touched: stripped of comments the file is identical to e62fc67. One behaviour - the test client is released here,
and why that is not a rule 5 violation.

- THE TEST CLIENT IS RELEASED HERE, AND THIS SCREEN IS OURS TO GET RIGHT. TextToSpeech binds to an engine and holds that
  binding until shutdown() is called; an Activity destroyed with a live client leaks the connection and the Context it was
  built with. Nothing declares android:configChanges, so every rotate, fold, resize and theme change destroys and recreates this
  screen - and the owner opens it once per language, so the leaks accumulate.
- WHY THIS IS NOT A RULE 5 VIOLATION: AutoTTS's NewSettingsActivity leaks its two clients the same way and MainActivity mirrors
  that and is deliberately LEFT alone, but this Activity has no AutoTTS counterpart - it exists only because the Voices tab
  became its own screen in the 2026-08-13 departure, and the client is ours.
- shutdown() on an already-dead client is harmless, and the field is cleared so a late speakTest cannot reach a shut-down
  engine.

VOICESETUP SLICE RH (2026-12-28): VoiceSetupActivity.kt, the record over the test sentence. 1 comment block, 3 comment lines
out, 1 in, no code line touched: stripped of comments the file is identical to e62fc67. One behaviour - the test sentence is this
app's own sound.

- THE TEST SENTENCE IS THIS APP'S OWN SOUND (2026-12-22, AudioFocus): it takes the audio while it is said, stops when a call or
  another app takes it, and is said again from its start when the audio comes back.
- `inFront` is the answer to "is this still the screen the user is on": a sentence is said again only here.

VOICESETUP SLICE RI (2026-12-28): VoiceSetupActivity.kt, the record over the per-app voice. 1 comment block, 3 comment lines
out, 1 in, no code line touched: stripped of comments the file is identical to e62fc67. One behaviour - the same screen, walking
one app's languages.

- PER-APP VOICE (owner, 2026-11-10: "voice setup wali Jo screen Hai vaise hi aani chahie"): opened from an app's screen this is
  that app's voice for its languages - the same screen with every option, walking the app's own list and saving into the app's
  setup.
- Null: the language's own (main) voice, exactly as before.

VOICESETUP SLICE RJ (2026-12-28): VoiceSetupActivity.kt, the record over the rows this screen writes. 1 comment block, 3
comment lines out, 1 in, no code line touched: stripped of comments the file is identical to e62fc67. One behaviour - only rows
it loaded itself are written.

- This screen writes only rows it loaded itself (owner, 2026-11-20): rows an earlier visit left in memory are dropped before the
  first frame, so a pause before it - when VoiceRows.load has not run yet - writes none of them over a configuration changed
  since.

VOICESETUP SLICE RK (2026-12-28): VoiceSetupActivity.kt, the record over the test's attributes. 1 comment block, 3 comment
lines out, 1 in, no code line touched: stripped of comments the file is identical to e62fc67. One behaviour - the Test speaks
with the reader's own attributes.

- THE TEST SPEAKS WITH THE READER'S OWN ATTRIBUTES (2026-12-22): a client that asks for none speaks on the MEDIA route, so the
  Test was heard on Bluetooth while the reader's voice was on the phone.
- readerAsksAccessibility sees these, so the "force" switch no longer has to stand in for them.

VOICESETUP SLICE RL (2026-12-28): VoiceSetupActivity.kt, the record over restoring the language on screen. 1 comment block, 3
comment lines out, 1 in, no code line touched: stripped of comments the file is identical to e62fc67. One behaviour - the
language on screen survives the recreation, clamped to the list.

- THE LANGUAGE ON SCREEN SURVIVES THE RECREATION, and only when there is a saved state to restore from: on entry the intent's
  own index is the answer, and the restore must not fight it.
- Clamped to the list, because the list is rebuilt here and could have shrunk.

VOICESETUP SLICE RM (2026-12-28): VoiceSetupActivity.kt, the record over key(). 1 comment block, 3 comment lines out, 1 in, no
code line touched: stripped of comments the file is identical to e62fc67. One behaviour - a language change rebuilds the
subtree.

- key() throws away the whole subtree when the language changes: VoiceScreen holds the voice rows, the variant and the three
  slider values in plain remember blocks, which would otherwise survive the switch and show the previous language's settings.
- One screen for both: with an app it sets that app's voice (VoiceScreen's appPkg).

VOICESETUP SLICE RN (2026-12-28): VoiceSetupActivity.kt, the record over an in-app voice's sample. 1 comment block, 3 comment
lines out, 1 in, no code line touched: stripped of comments the file is identical to e62fc67. One behaviour - which sentence an
in-app voice's Test asks for.

- An in-app voice (Piper's): Piper's own test sentence for the language, shipped with the app (InAppVoices.sample); there is no
  engine app to ask.
- For a language Piper has none for (Marathi, Urdu ...), the phone's built-in engine's sentence for it, asked the usual way.

VOICESETUP SLICE RO (2026-12-28): VoiceSetupActivity.kt, the record over a press that lands while a launch is in flight. 1
comment block, 3 comment lines out, 1 in, no code line touched: stripped of comments the file is identical to e62fc67. One
behaviour - a press during a launch waits for it.

- A LAUNCH ALREADY IN FLIGHT (2026-11-21): this press waits for it, because it answered "" - "the engine has none" - and a
  second press of Test while the sentence was on its way said "This voice engine has no sample sentence".
- Its replay takes the place of the first one's, so the latest press is the one spoken.

VOICESETUP SLICE RP (2026-12-28): VoiceSetupActivity.kt, the record over the kept Test. 1 comment block, 3 comment lines out,
1 in, no code line touched: stripped of comments the file is identical to e62fc67. One behaviour - when the Test is kept and
asked again.

- Answers false to speak now; true when the Test is kept, to be said (retry) once the test client is up and the voice's engine
  is no longer starting.
- Asked again at every engine event, so an engine that goes from its start into a restore is waited for again.

VOICESETUP SLICE RQ (2026-12-28): VoiceSetupActivity.kt, the record over setTitle. 1 comment block, 3 comment lines out, 1 in,
no code line touched: stripped of comments the file is identical to e62fc67. One behaviour - how the language just moved to is
announced.

- setTitle fires a window-state-changed event, which is what announces the language you just moved to.
- ONLY FROM Previous/Next, never on entry: there the window is not changing, so this is the whole announcement, and on entry the
  window's own title is already spoken.

VOICESETUP SLICE RR (2026-12-28): VoiceSetupActivity.kt, the record over persisting in onPause. 1 comment block, 2 comment
lines out, 1 in, no code line touched: stripped of comments the file is identical to e62fc67. One behaviour - this screen does
not run with unloaded statics.

- This screen persists in onPause, so it must not run with unloaded statics: Android can restore it alone into a fresh process
  (LangStore.ensureLoaded).

VOICESETUP SLICE RS (2026-12-28): VoiceSetupActivity.kt, the record over giving the audio back. 1 comment block, 2 comment
lines out, 1 in, no code line touched: stripped of comments the file is identical to e62fc67. One behaviour - the audio goes back
on every ending.

- WHEN THE SENTENCE IS OVER THE AUDIO GOES BACK, on every ending - done, error, or this screen leaving - because a request that
  outlives its sound keeps the next app's music ducked.

VOICESETUP SLICE RT (2026-12-28): VoiceSetupActivity.kt, the record over the cached empty sample. 1 comment block, 2 comment
lines out, 1 in, no code line touched: stripped of comments the file is identical to e62fc67. One behaviour - "" is written on
every answered launch.

- "" is written on EVERY answered launch, including a null one, so a declining engine is asked once and never again.
- Only a launch that never happened leaves the key absent.

VOICESETUP SLICE RU (2026-12-28): VoiceSetupActivity.kt, the record over rebuilding the language list. 1 comment block, 2
comment lines out, 1 in, no code line touched: stripped of comments the file is identical to e62fc67. One behaviour - the list
rebuilt here is the one both this screen and Configuration walk.

- Rebuilds LangStore.languages, which is what lang_index indexes, and its size is the list Configuration shows - the same list
  to walk.

VOICESETUP SLICE RV (2026-12-28): VoiceSetupActivity.kt, the record over not calling applyTitle on entry. 1 comment block, 2
comment lines out, 1 in, no code line touched: stripped of comments the file is identical to e62fc67. One behaviour - the title
is not set twice at startup.

- applyTitle() is deliberately NOT called here: on entry the window already announces the manifest title, and setting a second
  one during startup meant the screen introduced itself twice.

VOICESETUP SLICE RW (2026-12-28): VoiceSetupActivity.kt, the record over what this screen saves. 1 comment block, 2 comment
lines out, 1 in, no code line touched: stripped of comments the file is identical to e62fc67. One behaviour - which setup the
file gets.

- What this screen changed, to the file: the main setup, or the app's voice for the language on screen (its sliders are saved
  here).

VOICESETUP SLICE RX (2026-12-28): VoiceSetupActivity.kt, the record over asking for the audio first. 1 comment block, 2 comment
lines out, 1 in, no code line touched: stripped of comments the file is identical to e62fc67. One behaviour - the audio is asked
for before the Test is said.

- THE TEST IS ABOUT TO BE SAID: the audio is asked for FIRST, so the sentence is the newest request and whatever is playing
  ducks for it instead of being talked over.

VOICESETUP SLICE RY (2026-12-28): VoiceSetupActivity.kt, the record over leaving the screen. 1 comment block, 2 comment lines
out, 1 in, no code line touched: stripped of comments the file is identical to e62fc67. One behaviour - leaving ends the Test and
gives the audio back.

- Leaving the screen ends the Test and gives the audio back: a sentence of this screen's is never said into another screen, and
  a request that outlives its sound keeps the next app's music ducked.

VOICEROWS SLICE RZ (2026-12-28): VoiceRows.kt, the record over an engine the phone will not connect to. 1 comment block, 4
comment lines out, 1 in, no code line touched: stripped of comments the file is identical to e62fc67. One behaviour - an engine
that will not connect stays listed, and says so.

- AN ENGINE THE PHONE WILL NOT CONNECT TO SAYS SO, HERE, WHERE IT IS CHOSEN (owner via main, 2026-12-23): the engine stays
  listed and choosable - dropping it is what made Google vanish before - and the row carries the sentence, which a reader speaks
  when the row is reached and again when it is chosen.
- THE REASON PICKS THE SENTENCE, and the next scan that reads the engine clears the mark.

VOICEROWS SLICE SA (2026-12-28): VoiceRows.kt, the record over the per-app rows. 1 comment block, 3 comment lines out, 1 in, no
code line touched: stripped of comments the file is identical to e62fc67. One behaviour - an app's voice for a language walks the
same rows and touches nothing of the main setup.

- AN APP'S VOICE FOR A LANGUAGE (owner, 2026-11-10): the same rows, the same Google-mode filter and the same order, and
  "*Disabled" here means no voice of the app's own.
- Nothing here touches currentVoiceRows or the weights: those describe the language's MAIN setup, and persistVoiceSetup writes
  them back as such.

VOICEROWS SLICE SB (2026-12-28): VoiceRows.kt, the record over the weight cache. 1 comment block, 4 comment lines out, 1 in, no
code line touched: stripped of comments the file is identical to e62fc67. One behaviour - reading a stored weight cannot take the
screen down.

- toIntOrNull and a try, because this reads STORAGE rather than a literal: `.toInt()` threw on anything that is not a number, and
  reading the key as a string throws ClassCastException if it was ever stored as one - both inside this screen's composition.
- 1000 is what a MISSING key answers ("unranked"), so a corrupt entry sorts last instead of taking the screen down.

VOICEROWS SLICE SC (2026-12-28): VoiceRows.kt, the record over working each row's key once. 1 comment block, 3 comment lines
out, 1 in, no code line touched: stripped of comments the file is identical to e62fc67. One behaviour - one key and one weight
lookup per row.

- Each row's weight and tie-break key are worked out ONCE (owner, 2026-10-01); the comparator used to rebuild both keys and look
  both weights up on every comparison.
- A stable sort, so rows of one weight and one name keep the scan's order (tools/verify/uilists).

VOICEROWS SLICE SD (2026-12-28): VoiceRows.kt, the record over the configured voice being the first row. 1 comment block, 6
comment lines out, 1 in, no code line touched: stripped of comments the file is identical to e62fc67. One behaviour - the stored
configuration decides the first row.

- THE CONFIGURED VOICE IS ALWAYS THE FIRST ROW (2026-09-23, owner: "Google ... uska voice sab ko chala jata hai ... aisa kuchh
  karo ki vah jaaye hi na").
- The first row IS the selection: persistVoiceSetup writes it back on every save, so when the configured engine was not read by
  the last scan or its weight was missing, some other row came first and was written over the configuration - walking the
  languages with Next did that to every one of them.
- So the stored configuration decides the first row, and a configured voice the scan did not return is shown anyway, marked as
  not found. With nothing configured the weight order stands.

VOICEROWS SLICE SE (2026-12-28): VoiceRows.kt, the record over *Disabled being a choice. 1 comment block, 3 comment lines out,
1 in, no code line touched: stripped of comments the file is identical to e62fc67. One behaviour - memory agrees with the file.

- "*DISABLED" IS A CHOICE TOO (2026-11-21): the stored key gets "Disable#<locale>" (voiceRowKey), but the entry in memory kept
  the voice it had, so the language went on speaking with it until the process started again and read the file.
- Now memory says what the file says.

VOICEROWS SLICE SF (2026-12-28): VoiceRows.kt, the record over the variant. 1 comment block, 3 comment lines out, 1 in, no code
line touched: stripped of comments the file is identical to e62fc67. One behaviour - a variant belongs to one engine's voice.

- A VARIANT IS ONE ENGINE'S VOICE NAME (2026-11-11): picking another voice left the variant of the one before it in place, so the
  engine was asked for a voice it does not know and fell back to its default.
- False when the first row is a voice that does not offer `variant`, so the caller goes back to *Default.

VOICEROWS SLICE SG (2026-12-28): VoiceRows.kt, the record over speakTest's sample. 1 comment block, 6 comment lines out, 1 in,
no code line touched: stripped of comments the file is identical to e62fc67. One behaviour - the sentence is the engine's own,
and the provider's three answers.

- THE SENTENCE IS THE ENGINE'S OWN, AND ONLY THE ENGINE'S (owner, 2026-11-20); our own table of sentences is gone.
- `sampleProvider` answers three ways: a non-empty string (the engine's sentence, speak it); "" (asked already, the engine gave
  none, nothing is spoken and onNoSample says so); null (it has gone to ASK - do not speak, it will call `retry` when the answer
  lands).
- `retry` is this same call, so the second pass finds the cache populated, and it cannot loop because the provider writes the key
  before replaying, even when the engine answered nothing. `appPkg` rides in the prefix as a fifth field so the service reads
  that app's voice.

VOICEROWS SLICE SH (2026-12-28): VoiceRows.kt, the record over the sample intent's codes. 1 comment block, 7 comment lines out,
1 in, no code line touched: stripped of comments the file is identical to e62fc67. One behaviour - two-letter codes are sent.

- The three extras are what ACTION_GET_SAMPLE_TEXT's own Javadoc lists - language, country, variant - and `setPackage` aims it at
  the engine that will actually speak, rather than at whichever the system would resolve.
- TWO-LETTER CODES, as Settings sends (2026-09-24, owner: "Vocalizer ... Hindi ke liye configure ... test button ... English ke
  liye bol raha hai"). Settings passes Locale.getLanguage()/getCountry(), which are "hi" / "IN"; engines that name their voices
  with three-letter locales ("hin" / "IND") do not recognise the request under that spelling and answer with their default
  sentence, which is English.
- So the codes are turned into the two-letter form first; a code with no two-letter form is sent as it is.

VOICEROWS SLICE SI (2026-12-28): VoiceRows.kt, the record over fitsLanguage. 1 comment block, 8 comment lines out, 1 in, no code
line touched: stripped of comments the file is identical to e62fc67. One behaviour - the engine's sentence is used only in the
language's own script.

- THE ENGINE'S SENTENCE IS USED ONLY WHEN IT IS WRITTEN IN THE LANGUAGE'S OWN SCRIPT. An engine that does not know the language
  it was asked for can still answer LANG_AVAILABLE with its default sentence, and the owner then heard the Hindi voice read
  English.
- Which script to expect comes from the SYSTEM (ICU's UScript.getCode for the language, the voice's own script when its locale
  names one, as sr-Latn does), turned into the app's own Unicode 18 script through the first letter the system lists for it
  (UnicodeTables.scriptOf).
- The engine's text must be mostly in one of them, counted with the same table, whose Han, kana and Hangul are one script. A
  language the system knows no script for takes the sentence as it is. Not caught: an English sentence for another Latin-script
  language.
