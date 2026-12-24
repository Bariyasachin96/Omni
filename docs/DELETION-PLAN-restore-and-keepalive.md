# The deletion plan, revised: the functions stay, the accumulated garbage goes

Rewritten 2026-12-24 00:58 at 2f6ae43f, after the owner corrected the scope. The first
version of this document planned a rewrite of the load path (delete the restore, replace
client creation with `buildClientFor`). **That is off.** His words:

> "उसमें जो वो फंक्शन भले ही रहे ठीक है, पर वो फंक्शन के जो एक्स्ट्रा फालतू का कूड़ा हमने जमा कर
> रखा था, फिक्स करने के चक्कर में, वो हटाना है."

The functions stay. What goes is the extra rubbish we piled up around them while chasing
fixes. So this is stripping, not rewriting, and the load path's client creation is not
touched.

## What stays (named, with line ranges at 2f6ae43f)

| Function / class | Lines | Why it stays |
| --- | --- | --- |
| `restoreEngineMain` | 2493-2630 | the only code that builds a client after a failure; the load path depends on it |
| `restoreEngine` | 2482-2484 | its main-thread hop |
| `rearmRestore` | 2670-2678 | the re-arm the package/voice-data/process events use |
| `clientIsDead` | 1378-1384 | "this client is finished" - the shape every failure funnels through |
| `recoverEngineNotReady` / `Main` | 1724-1788 | the load path's entry into the above |
| `bindEngineKeepAlive` | 2898-2962 | the only signal the platform does not send: an engine's process dying |
| `unbindEngineKeepAlive` | 3049-3055 | its other half, and what the release uses |
| `keepEngineStarted` | 3025-3048 | keeps the engine's service alive between utterances |
| `reconcileKeepAlive` | 2892-2897 | binds the pool, unbinds what left it |
| `onKeepAliveConnected` / `Lost` | 2966-2977 | the callbacks that make the binding a signal |
| `onEngineProcessGone` / `Back` | 282-333, 2688-2692 | what those callbacks do |
| `RestoreInitListener` | 2793-2876 | the init listener a rebuilt client needs |
| `EngineInitListener` | 2343-2400 | the startup walk's own |
| `releaseHeldEngine` / `alreadyReleasedThisEngine` | 1120-1151, 1115-1119 | the fix the owner asked for |

## What goes, item by item

| # | Item | Where | What it does today | If it goes |
| --- | --- | --- | --- | --- |
| 1 | the readiness wait: `awaitVoices`, the poll, `coldWaits`, the cold/stale branches | gone at 02251f58 | polls a restored client's voice list up to 14 times | already out |
| 2 | `buyRestore` | 1181-1185 | logs a `refresh[...]` tag, then calls `clientIsDead` | the three call sites log their own tag and call `clientIsDead`; the tag stays in the log, one function less |
| 3 | the three-state process check: `ProcessState`, `engineProcessState`, the NOT_WATCHING branch, `nullBindingRearmed` | 113-116, the restore's `when`, 3015 | tells "we hold no binding" from "the process is down" | back to the boolean `engineProcessUp`; a missing binding means "bind and proceed", which is what NOT_WATCHING did, without the third state and the re-arm bookkeeping |
| 4 | `restoreWanted` (the queued second restore) | EngineWrapper, restoreEngineMain | a restore asked for while one is running is run again when it ends | one restore at a time, no queue: the next event asks again. `restoring` stays (see below) |
| 5 | `needRetryUsed` | EngineWrapper, rearmRestore | remembers that an episode already retried once | `rearmRestore` just re-arms; the retry count is what the budget used to ration |
| 6 | `notInstalled` | EngineWrapper, several | remembers "its package is gone" until an event unsays it | the package-manager answer is asked where it is needed (`EngineFinder.isTtsEngine`), not cached on the wrapper |
| 7 | `processGone` | EngineWrapper, restoreEngineMain, the load path | a flag mirroring the process state | the process state is read from the binding; a mirror of it is a second truth |
| 8 | `engineStartRefused` | 3040s | remembers a service that may never be started | asked again on the next connect; it is one `startService` call |
| 9 | the `refresh[...]` trigger taxonomy in the log | buyRestore's call sites | names which trigger fired | kept - it is a string in a log line and his next log needs it |

## The order (smallest and safest first)

1. **`buyRestore`** (#2). Three call sites, one function, no behaviour change. Proved by
   `invert` (its refusal scenarios cover all three tags) and the compile.
2. **`engineStartRefused`** (#8) and **`needRetryUsed`** (#5). Dead bookkeeping: two fields,
   their writes, and the branches that read them.
3. **`processGone`** (#7) and **`notInstalled`** (#6). These two are read by the restore's own
   decision, so each needs its reader replaced by the live answer. One at a time, with the
   restore harness green after each.
4. **The three-state check** (#3). The biggest of the small ones: the `when` in the restore,
   the enum, the NOT_WATCHING branch, the null-binding re-arm. The restore harness's S14,
   S14b and S14c are the scenarios that assert it - they are rewritten to assert the boolean
   behaviour, not deleted.
5. **`restoreWanted`** (#4). Last, because it is the one that touches how a restore ends.

## Argued keeps: things that look like garbage and are not

- **`restoring`** (the in-flight flag). Without it, one event that fires several restores -
  the package broadcast does - builds several clients for one engine, which is the "double
  clients" the owner objected to on 2026-12-23. It is one boolean, and it is what makes
  `restoreEngineMain` idempotent. Keep it even though `restoreWanted` goes.
- **The watchdog** (the 30 s "init never arrived" in `restoreEngineMain` and
  `startEngineClient`). It is the only thing that turns a client which never answers into a
  state. Without it a wrapper stays in `restoring` for ever and every later restore returns
  early - a silent, permanent wedge, which is the failure shape this whole day was about. If
  it is to go, it needs a replacement that notices the same thing, and that is a bigger
  change than this list.
- **`engineServicesStarted`**. It looks like bookkeeping, but `releaseHeldEngine` reads it to
  decide whether there is a started service to stop. It is part of the fix, not around it.
- **`clientListsNoVoices`**. The named, allowlisted reader of a client's voice list; the
  release's trigger and the invariant #32 exception both hang off it.

## Proof for each step

`tools/check/invariants.sh`, `tools/ci/harness-compile.sh`, the harnesses that run
(`restore`, `invert`, `prefetch`, `voicenow`), and a build at the end. Each step is its own
push with the numbers in the commit message. The two device checks still owed to the owner:
the phone-speaker route with and without a headset, and the refusal-path proof window.

## What this morning taught, in the words that matter

**The plan was written by reading the code. The scenarios are what know which behaviours someone once cared
about.** Four items on the list turned out to be load-bearing, each caught by a scenario that names the behaviour
by hand: `needRetryUsed` by S3 ("no restore per utterance after that"), `processGone` by S3, S6, S10 and S11,
`restoreWanted` by the coalescing's own comments and the not-installed branch, `engineStartRefused` by S21. They
stay, and the reason each stays is one line long.

The rule that follows: **no item is removed until the scenario that names its behaviour has been run.** Compiled
is not run. The two things that were genuinely rubbish came out before that rule was written - the readiness wait
with `coldWaits` (02251f58) and `buyRestore` (07c8ceac) - and the one item that was ours and could go was the
three-state process check, whose scenarios were written the night before and were rewritten with it.

A second lesson, from the same morning: a scripted edit that removes a region by searching for the next marker can
take code it was never meant to touch. The invariant caught it (engineSettled had vanished, and #45 said so), and
the fix was to restore the file and make three narrow replacements instead of one wide one. **Read the diff before
running the gate**, not after.
