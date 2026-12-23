# The deletion plan: restore and keep-alive, and what replaces them

Written 2026-12-24 at 6b1e5b46, before anything is deleted, because the owner asked for
the restore and keep-alive machinery to come out and this is not a subtraction - it is a
rewrite of the load path's recovery. Every line number below is as of that commit.

The owner's instruction, in his words: *"remove the restore and scanning extra code we
piled on - there is probably no need for any of it then."* His diagnosis, in his words:
*"If I force-stop Easy Voice ... then it starts working ... it looks like Easy Voice is
getting Google shut down."*

The release (`releaseHeldEngine`, landed at 6b1e5b46) is the thing that stops us holding
an engine we cannot use. This document is what comes out afterwards.

## What stays, and is not up for discussion

- The unconditional ask at `EasyVoiceTtsService.kt:1547-1552` - the setLanguage fix the
  owner protected by name.
- The per-app variant replacement at `:1498` (owner, 2026-11-11).
- The 16 kHz constant removal and the pitch fix.
- The budget's removal (23c8e6ef) - ordered separately, in his own words.
- The engine scan. It is what fills the engine and voice lists the screens show. One pass
  at start and on a package change; not repeated. Waiting on his answer to "the scan too".
- `releaseHeldEngine` and its 30 s window (6b1e5b46).
- Patch 51/53/56/57/58, 0001, 0002, the CI work, the port branch, the de-duplication patches.

## What goes, with its line range

| Function / state | Lines | Lines of code | Notes |
| --- | --- | --- | --- |
| `restoreEngineMain` | 2515-2660 | 145 | builds the client, the init listener, the watchdog, the coalescing, the quiet/system variants |
| `restoreEngine` | 2504-2506 | 2 | the main-thread hop |
| `rearmRestore` | 2700-2708 | 8 | "ask for a restore if the wrapper is at -1" |
| `buyRestore` | 1181-1185 | 4 | the evidence-shaped call into the budget's remains |
| `clientIsDead` | 1400-1406 | 6 | "this client is finished, restore it" |
| `awaitVoices` / `pollVoices` | 2827-2869 | 42 | the readiness wait (aa13f508, ee6cebf5, 64c1f158) |
| `recoverEngineNotReady` + `recoverEngineNotReadyMain` | - | - | the "TTS is not ready" recovery |
| `engineProcessState` / `ProcessState` / `engineProcessUp` | 104-117 | 14 | the three-state check (db7f28e4) |
| `onEngineProcessGone` | 282-333 | 51 | the death handler the keep-alive exists to feed |
| `onEngineProcessBack` | 2718-2722 | 4 | the return handler |
| `bindEngineKeepAlive` | 2982-3046 | 64 | the binding, its four callbacks, the failed-bind cleanup |
| `unbindEngineKeepAlive` / `unbindAllEngineKeepAlive` | 3066-3073 | 7 | |
| `keepEngineStarted` | 3109-3132 | 23 | `startService` on the engine - the handle the release now stops |
| `reconcileKeepAlive` | 2976-2981 | 5 | |
| `onKeepAliveConnected` / `onKeepAliveLost` | 3052-3061 | 9 | |
| state: `engineBinders`, `engineServiceBinders`, `engineServicesStarted`, `engineStartRefused`, `engineComponents`, `nullBindingRearmed`, `keepAliveLockFor` | 100-125 | ~25 | |
| state: `restoring`, `restoreWanted`, `processGone`, `restoreArmedAt`, `coldWaits`, `voicesSeen` | 660-700 | ~40 | what the machinery remembers |

About 300 lines of behaviour across a 7,346-line file, and roughly 200 references.

## Every call site, and what happens there afterwards

The line numbers are the call, not the definition.

| Call site | Today | After |
| --- | --- | --- |
| `:1184` `clientIsDead` in `setVoiceFailed` | restores the engine | log only. A failed `setVoice` is not evidence about the list |
| `:1196` `buyRestore` - success, client lists no voices | restores | `releaseHeldEngine` (an empty list is the evidence) |
| `:1303` `buyRestore` - engine says available, client refuses | restores | release if the list is empty, otherwise nothing; the next load asks |
| `:1345` `clientIsDead` - stale, listed voices before | restores | release if the list is empty, otherwise nothing |
| `:1359`, `:1386` `clientIsDead` - engine does not answer | restores | log only; the next load asks |
| `:1405` `restoreEngine` inside `clientIsDead` | restores | goes with `clientIsDead` |
| `:1435` `buyRestore` - "spoke nothing" | restores | release if the list is empty, otherwise nothing |
| `:1457` `clientIsDead` - the scan found it not answering | restores | the scan's own report; no restore |
| `:1716`, `:1828`, `:1837` `recoverEngineNotReady` | recovers, then loads again | fail this load (`voiceLoadFailed`); the next utterance asks again |
| `:1801`, `:1806` `restoreEngine` - "not ready when a language asked for it" | restores, quietly or not | ask once; empty list -> release; otherwise fail this load |
| `:2115`, `:2168-2169` the pool walk's bind and restore | binds, waits for the process, restores | the walk builds the client it needs; no binding, no process check |
| `:2246` `reconcileKeepAlive` | binds every pool engine | gone |
| `:2313` `rearmRestore` - the setting changed | restores every wrapper | gone; the next load asks |
| `:2552`, `:2575`, `:2580`, `:2688`, `:2933-2934` `bindEngineKeepAlive` | re-binds | gone |
| `:2683` `restoreEngine` - an event during a restore | restores | gone |
| `:2707` `rearmRestore` | restores | gone |
| `:2721` `onEngineProcessBack` | restores on the process's return | gone with the keep-alive |
| `:2784` `rearmRestore` - voice data installed | re-arms every wrapper | keep `EngineFinder.voiceDataChanged` (the scan); drop the re-arm |
| `:2803-2806` package changed | unbind, reconcile, re-arm | keep the scan; drop the binding work |
| `onBindingDied` / `onNullBinding` | unbind, re-bind, report | gone |

## What replaces the recovery

One path, and it has no memory:

1. A load asks the engine for the language it needs (`setLanguage`, the documented ask).
2. It answers -> speak.
3. It answers with an **empty voice list** -> `releaseHeldEngine`: shut the client down, stop
   the service we started, release the binding. The next load gets an engine the system
   created fresh.
4. It answers with a list that **could not be read**, or does not answer -> nothing. A failed
   utterance, and the next load asks again.

No counters, no waits, no watching for a death the platform does not report. The ask is the
detector, and the release is the recovery.

The cost, stated once so it is a choice and not a casualty: a killed engine is noticed at the
next ask instead of at the death (the keep-alive's own comment, `:2963-2966`, says the binding
exists because the platform sends no death signal), and an utterance that meets a dead client
fails instead of being recovered mid-flight.

## What can be done in one sitting, and what cannot

**One sitting (mechanical, self-contained):** the readiness wait, the three-state check,
`buyRestore` / `clientIsDead` / `rearmRestore`, and the whole keep-alive block - binding,
unbinding, reconcile, `keepEngineStarted`, the two death/return handlers and the seven pieces
of state. Every site in the table above has a decided replacement, and none of them changes
what the load path does with an answer.

**Not one sitting:** the load path itself - `:1690-1850` (the "not ready" branches and
`recoverEngineNotReady`) and the pool walk at `:2109-2170`. That is where "ask, then speak"
has to be made to work with no recovery behind it, and it is the code that decides whether a
screen reader speaks. It needs its own pass, its own harness scenarios, and a build of its own.

**Order:** readiness wait and the three-state check -> `buyRestore`/`clientIsDead`/`rearmRestore`
-> keep-alive -> the load path. Each pushed on its own, each with the gate run.

## Proof for each step

- `tools/check/invariants.sh` - ALL MECHANICAL INVARIANTS HOLD.
- `tools/ci/harness-compile.sh` - every harness that lifts the changed functions still builds.
- The harnesses that run: `tools/verify/restore` keeps the harness and loses the scenarios that
  assert the removed mechanism (S14, S14b, S14c and the restore scenarios), with the commit
  saying which went and why; `invert`, `prefervoice`, `pref`, `voicenow`, `prefetch` follow
  their own lifts.
- A build, with the numbers in the commit message.
- The two device checks still owed to the owner: the phone-speaker route with and without a
  headset, and the refusal-path proof window.
