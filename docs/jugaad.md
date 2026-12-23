# Jugaad inventory

The owner's instruction (2026-12-23): the whole application has too many jugaad
patterns, they must be integrated properly, and the list is to be kept.

This file is that list. It is written against `instinct/integration` at
**d2c87423** and every entry names the file and line where the workaround is, so
an entry can be checked without trusting this document.

Written by the jugaad-inventory agent (its own branch never reached origin; the
file was relayed through main and committed here unchanged except for the one
redaction noted in the commit that added it), against `instinct/integration`
**d2c87423**.

## How an entry is judged

A **jugaad** here is a place where the code gets the right answer by a route it
should not need: a fixed wait standing in for an event, a guess where a fact is
available, a value copied by hand where one source could own it, a retry that
hides a failure, a vestige kept because removing it felt like a change, or a
piece of code that works around another app's or a device's behaviour with
nothing recording why.

Three rules decide where an entry lands:

1. **A workaround is only a jugaad if a proper route exists or is reachable.**
   Where the platform leaves no alternative (a deprecated constructor with no
   replacement below Android 16, a hidden API with no public form), the entry
   goes to *Not a jugaad* with the reason, so nobody "tidies" it later.
2. **The comments and the docs are the specification.** `CLAUDE.md`,
   `docs/INVARIANTS.md` and `docs/AUTOTTS_MAP.md` say what the code must do and
   why. A fix that changes behaviour moves the comment and the doc in the same
   commit; an entry here never overrides them silently.
3. **One item, one commit.** Items are independent unless an entry says
   otherwise; unrelated fixes are not batched.

## Classes

| class | meaning | needs |
|---|---|---|
| **A** | a real workaround with a proper route, no behaviour change expected | unit tests / the file's own harness |
| **B** | a real workaround on the speaking path or the scan, where the fix changes timing | a device or emulator run, and the named harness |
| **C** | a copied AutoTTS quirk: the code is deliberate, and the new instruction conflicts with the old rule | the owner's decision |
| **D** | not a jugaad: deliberate and correct, with the reason | nothing; do not "fix" |
| **E** | a lead not yet verified | reading before it becomes an entry |

State per entry: **OPEN**, **IN FLIGHT** (another branch is already changing
it), **FIXED**, **NOT A JUGAAD**, **NEEDS OWNER**.

## The list at a glance

| class | count | entries |
|---|---|---|
| A | 20 | J-01 … J-18, J-49 (the update-path harness), J-50 (the harness-compile job) |
| B | 10 | J-19 … J-27 and J-48 (J-26, J-27 and J-48 are the platform tricks and the native cache; all of B needs a device or a harness run) |
| C | 5 | J-28 … J-32 |
| D | 9 | J-33 … J-41 |
| E | 6 | J-42 … J-47, each now read to a verdict; J-43 is the only one still a lead |

## Where every entry stands, 2026-12-23

| state | entries |
|---|---|
| **FIXED** (patch on the branch, CI to prove) | J-06, J-07, J-09, J-10, J-11, J-13, J-14, J-17, J-18, J-20, J-21, J-22, J-23, J-24, J-48, J-49 |
| **IN FLIGHT** (another branch already changes it) | J-02, J-05, J-19 |
| **PROPOSAL** (design in this file, not code) | J-50 |
| **NEEDS OWNER** | J-01 (the signing key), J-03, J-04, J-28, J-29, J-31 (blocked with J-01: all build files) |
| **OPEN, class B** (needs a device or a harness run) | J-08, J-16 |
| **LEFT ALONE** (deliberate, with the reason) | J-15 |
| **NOT A JUGAAD** (recorded so it is not "tidied") | J-12 (the union is the mechanism), J-25, J-26, J-27, J-30, J-32, J-33 … J-41, J-44, J-45, J-47 |
| **OPEN, small** | J-42 (name two timeouts, date one migration) |
| **LEAD** | J-43 (per-app routing) |

---

# A. Real workarounds, fix without a device run

### J-01 — The release signing key is committed, and the repository is public
**Where** `.github/workflows/build.yml:232-235` and `:962-965` (the whole
keystore as a base64 literal, decoded into `easyvoice-release.keystore`),
`:283/285`, `:300/302`, `:355/357`, `:986/988` (`KEYSTORE_PASSWORD` and
`KEY_PASSWORD` as literals), `app/build.gradle.kts:231-233`,
`sender/build.gradle.kts:30-32` (the same passwords as the env fallback),
`CLAUDE.md:3245` (the alias and both passwords in prose),
`tools/ci/zopfli-apks.sh:32` (the same two defaults).
**What it is** not an untidy default: the keystore itself is in the repository.
`easyvoice-release.keystore` is gitignored (`.gitignore:17`) and was never
tracked as a file, but the workflow carries its bytes as a base64 literal that
decodes to the JKS magic `FE ED FE ED` — a keystore with the private key in it,
not a certificate — and the passwords sit beside it. The GitHub repository
answers `private: false` to the API and clones anonymously, so the key and its
password are readable by anyone.
**What that buys** the app is sideloaded from GitHub APKs, not Play. An APK
signed with this key, same package, higher `versionCode`, is an ordinary update
to Easy Voice on every phone that runs it — a device whose user is blind and
where Easy Voice is the TTS engine. The same store signs the sender app
(`sender/build.gradle.kts:29`), so that identity goes with it.
**If it is fixed** the key is burned and only rotation is a real fix; moving it
into an Actions secret leaves the blob in the history, in clones and in forks.
Rotation costs the users' installs: a new key is a new app identity for a
sideloaded APK, so every phone must uninstall and reinstall and loses its
settings. That is the owner's decision, not this document's.
**Whichever he chooses, in the same pass** read the keystore from an Actions
secret and delete the literal; delete the password fallbacks from both build
files and the zopfli script; delete the passwords from `CLAUDE.md`; rewrite the
branch's history if the blob is to leave the repository.
**Risk** high either way. The exposure is proven; whether anyone has used it is
not knowable from here.
**State** NEEDS OWNER (urgent, raised 2026-12-23)

### J-02 — Five persist functions nothing calls
**Where** `LangStore.kt:1396` (`persistEngines`), `:1426` (`persistVoiceList`),
`:1445` (`persistModeLangs`), `:1465` (`persistMode`), `:1477` (`persistFlags`)
**The workaround** the parts of `persistAll` left behind when `persistAll` became
one commit (`persistEverything`, `:1526`). Their private helpers (`putEngines`,
`putVoiceList`, `putModeLangs`, `putMode`, `putFlags`) are all still used by
`persistAll`, so deleting the five orphans nothing and breaks no build.
**Why it is there** they were the API before 2026-10-01, and a reader cannot tell
which of the two routes a screen is supposed to use.
**If it stays** two ways to write the settings, one of them unreachable, and the
next screen written against the wrong one compiles.
**If it is fixed** five deletions; the comment at `:390` that mentions
`persistEngines` moves to `persistAll`.
**Risk** none: no reader, and `allWarningsAsErrors` is satisfied because the
helpers stay referenced.
**State** IN FLIGHT — the independent review's patch `945278a1` on
`instinct/deprecations` already deletes these five, so this branch does not
duplicate it.

### J-03 — `googleEngineIndex` is written and never read
**Where** `EasyVoiceTtsService.kt:382`, written at `:2480`
**The workaround** a companion field holding an index into the engine list that
nothing reads. Its own comment (`:370-381`) already argues for removal: it is the
vestige of AutoTTS's instance field `h`, moved into the companion during the
port, where it is a static that would pin the `Service` object for the life of
the process if it held one.
**If it stays** a reader assumes something reads it, and the next person to touch
the walk keeps it in step by hand.
**If it is fixed** delete the field and the one assignment; the walk already has
`initializingIndex` and `walkList`.
**Risk** none. The assignment is inside the walk, so removing it cannot change
which engine is constructed.
**State** OPEN

### J-04 — `lastLoadedVoiceName` is dead on purpose
**Where** `EasyVoiceTtsService.kt:6866`, written at `:3552`
**The workaround** a `@JvmField` that mirrors AutoTTS's dead static `m0`; its
comment says it "stays dead here rather than being deleted or given a reader we
invented".
**Why it is there** parity with AutoTTS, and the standing rule against improving
a copied quirk (INVARIANTS #13).
**If it is fixed** delete both lines; nothing reads them.
**Risk** none technically. This is the smallest instance of the C-class conflict
below, so it is the cheapest one to settle the rule with.
**Note** it is not in patch `945278a1`; the independent review found it, so it is
this list's to remove once the #13 question is answered.
**State** OPEN (owner decision recorded with J-28)

### J-05 — A no-op `onTaskRemoved` override
**Where** `EasyVoiceTtsService.kt:925`
**The workaround** `override fun onTaskRemoved(rootIntent: Intent?) { super.onTaskRemoved(rootIntent) }`
— an override whose whole body is the call it overrides.
**Why it is there** AutoTTS has the same override, and `AUTOTTS_MAP.md` records
"both just call super".
**If it is fixed** delete the line and the documents that describe it
(`CLAUDE.md:7245` and `:9790`, `docs/AUTOTTS_MAP.md:263`), in the same commit.
**Risk** none: the framework's default is the same call.
**State** IN FLIGHT — patch `945278a1` on `instinct/deprecations` already deletes
it, with the documents in the same commit.

### J-06 — The engine list is stored as numbered keys with an `"end"` sentinel
**Where** `LangStore.kt:1442` (`putEngines`), read back by a `while (true)` loop at
`EngineFinder.kt:800-810`
**The workaround** `engine_0`, `engine_1`, … and `engine_<n> = "end"`, parsed by a
loop that stops on a missing key or on the literal `"end"`. The voice list does
the same with an empty string (`putVoiceList`, `:1439-1451`).
**Why it is there** it is AutoTTS's storage shape, and the keys are shared with
saved installations, so the shape cannot simply change.
**If it stays** every reader of the list carries its own parser, and a malformed
or half-written list is indistinguishable from a short one.
**If it is fixed** keep the on-disk shape for compatibility but give it one owner:
a single `parseList(prefs, prefix, terminator)` used by the reader, with the
sentinel written only by the writer. A new shape would need a migration, which is
a separate entry if the owner wants it.
**Risk** medium-low: the parser is on the startup path, and
`tools/verify/persist/run.sh` already compares the stored file.
**State** FIXED in this branch, with J-18: `LangStore.storedList(prefs, prefix,
terminator)` is the one parser, used by both engine readers and both voice
readers. The stored shape is unchanged, so no migration and no file change; the
only new behaviour is a bound of 4096 entries, which no real list approaches
(the engine list is single digits, the voice list is hundreds).

### J-07 — The legacy per-app key sweep is a regular expression over every key
**Where** `LangStore.kt:1382-1394` (`deleteAppSetup`)
**The workaround** deleting an app's setup walks every stored key and matches a
regex built from the package name, including "the six keys of the first
one-voice-per-app design (`app_<pkg>_engine`, `_locale`, `_variant`, `_speed`,
`_volume`, `_pitch`)".
**Why it is there** the first design's keys have no other way to be found, since
nothing enumerates them.
**If it is fixed** one function that lists the key shapes the app has ever
written, so the next retired shape is added in one place instead of growing the
regex.
**Risk** low: it runs only when the user deletes an app's setup, and the regex is
anchored so `com.x` does not match `com.x_y`.
**State** FIXED in this branch: the alternation is `LangStore.APP_KEY_SHAPES`, one
entry per shape with the generation that wrote it in the comment beside it, and
`appSetupKeys(pkg)` builds the anchored pattern from the list. Evidence: the old
and new patterns were run side by side over 22 probe keys (every shape, a
four-letter code, a suffix that does not exist, a trailing underscore, a package
that is a prefix of another, and a key with the wrong case) and agreed on all 22 -
14 matched, 8 did not. CI: compile and lint; no harness covers the delete path.

### J-08 — Google's engine is found by a package prefix
**Where** `EngineFinder.kt:506` (`GOOGLE_NAMESPACE = "com.google."`), used at `:519`
**The workaround** the engine that "Google TTS mode" reads with is the first
installed engine whose package starts with `com.google.`, system image first,
then by the intent filter's priority.
**Why it is there** the owner's instruction that Google's TTS must be found on
every phone, including phones whose maker's engine outranks it. The comment says
the prefix is deliberate so a renamed Google engine is still found.
**If it stays** a vendor can publish `com.google.something` and win the mode; and
a Google engine that moves off the prefix is missed.
**The alternative, worked out 2026-12-23** an engine is Google's when its signer
matches the signer of a package Google cannot rename, and the package prefix
stays as the fallback:

    pm.checkSignatures(engine.pkg, "com.google.android.gms") == SIGNATURE_MATCH

`checkSignatures(String, String)` is already used in this file for the app's own
package (`:484-489`) and carries no deprecation suppression there, so the call is
available at compileSdk 37 and costs one package-manager query, cached like
`selfCache`. The pinned-certificate version of this idea is worse: a digest rots
when Google rotates a key, and its failure is silent. Play services is the right
anchor because it is on every phone that has Google's TTS from Play, and it
cannot be published under that name by anyone else.
**Why it is not done blind** it decides which engine Google mode reads with on
every phone, and the failure it would introduce is exactly the one the owner
reported - Google mode naming the maker's engine. Two facts cannot be established
from here: whether Google's TTS and Play services are signed with the same
certificate on the phones that matter, and what happens on a phone with Google's
TTS and no Play services (the fallback covers it, but that is reasoning, not a
measurement).
**The test that proves it** a phone with a maker's engine ranked above Google's
(the owner's Samsung), where Google mode must name Google's engine before and
after; and an emulator image with Google's TTS but no Play services, where the
prefix must still answer.
**Risk** medium-high for that reason.
**State** OPEN — moved to class B: it needs a device run, not a reading.

### J-09 — Two silent catches around the built-in engine
**Where** `EngineFinder.kt:519` (`catch (_: Exception) { }` in
`refreshBuiltInEngine`), `AppUpdatedReceiver.kt:17`
**The workaround** a failure leaves `builtInEngine` at its previous value with
nothing in the log, and a failed post-update restore leaves no trace at all.
**Why it is there** both run where a crash is worse than a stale answer.
**If it is fixed** log at error level with the exception, as the rest of the file
does, and keep the behaviour: the answer stays what it was.
**Risk** none: a log line changes no decision.
**State** FIXED in this branch (`EngineFinder.kt:524`, `AppUpdatedReceiver.kt:24`).
What was checked by reading: the `try` bodies, the answers they keep and the
early `return`s are untouched, so the only difference is a log line on a path
that previously produced none. CI's compile and lint are the gate; there is no
harness for "a failure is logged".

### J-10 — A corrupt service-account key reads as "no key"
**Where** `SenderActivity.kt:77-92` (`KeyFile.load`)
**The workaround** `catch (_: Exception) { null }` around both the imported file
and the bundled asset, so a key that exists but cannot be parsed shows the same
screen as a phone with no key at all.
**Why it is there** the screen must render whatever happens.
**If it is fixed** return a result that says *why* (absent / unreadable /
not a service account) and show it, as the import path already does
(`:97-110`).
**Related** the bundled fallback (`bundled`, `:89`) has no producer in this tree:
no step in `.github/workflows/build.yml` writes `sender/src/main/assets/service-account.json`,
and the release notes say the key "is not in it". So the fallback is dead code
that reads as a feature — left in place for now, because the workflows are the
owner's to change while the key question is open (J-01).
**Risk** low.
**State** FIXED in this branch: `KeyFile.load` now answers one of `Loaded.Key`,
`Loaded.Absent` or `Loaded.Unreadable(why)`, the screen shows the third with the
reason and keeps the Import button beside it, and `key_unreadable` is a new
string. Behaviour for a good key and for no key is unchanged; the only new
sentence is the one a corrupt key never had. Checked by reading the three
callers (`:143`, `:158`, `:193`); CI's compile and lint are the gate.

### J-11 — `hasEngineForLang` re-implements `LangStore.engineFor`
**Where** `EasyVoiceTtsService.kt:3766-3772`
**The workaround** the same question answered a second way: the app-routed
languages are checked first, then `LangStore.engineFor` is called and its answer
compared with `""` and `"Disable"`.
**Why it is there** the app-routed case was added later and did not fit
`engineFor`'s signature.
**How it is fixed (2026-12-23)** one predicate, `appRoutesLanguage(lang)`, beside
the field it reads (`appRoutedLangs.contains(iso3OfCode(lang))`), and the three
copies call it: `hasEngineForLang`, `languageForDetectedRun`, and the auto branch
of `buildMixChunks`. The `isNotEmpty()` all three carried is gone because an empty
set contains nothing, so the test is the same one. `hasEngineForLang` keeps
answering `engineFor` with `modeInt` — the routed test stays BESIDE `engineFor`,
never inside it, so Google mode (`modeInt == 3`) still answers a routed language
the way it did.
**Evidence, run rather than argued** `tools/verify/approute/run.sh` lifts
`hasEngineForLang`, `languageForDetectedRun` and the new predicate from the old
commit and the working tree and sweeps every combination of routed set (4), mode
int (2), `engineFor` answer (3), language (7) and the latin flag (2): **336
combinations, old and new agree on every one**, and the sweep reports that the
routed set changes the answer for 3 languages, so it is exercising the test rather
than passing on cases where it cannot matter. Two negatives fail as they should:
`noroute` (the routed check dropped from `hasEngineForLang`) fails 49 assertions
and reports that the sweep never exercised the routed test; `noiso3` (the
predicate stops converting to three letters, so "hi" no longer matches the "hin"
the list is keyed by) fails 36.
**The third call site** is inside `buildMixChunks`, which is too big to lift on its
own; it now calls the same predicate, and the harness covers the predicate's
answer for every language in the sweep. That is the honest limit of this harness:
it proves the two liftable sites answer as they did and the predicate is right, not
that `buildMixChunks` compiles the same decision — which the next device run of the
speaking path with per-app voices on is for.
**Risk** medium: speaking path.
**State** FIXED on this branch, 2026-12-23 (code + harness).

### J-12 — `knownEngines()` unions three sources
**Where** `EngineFinder.kt:798-812`
**The workaround** the engines the app knows are the union of the last scan, the
service's live list and the stored `engine_N` keys, with the stored read wrapped
in `catch (_: Exception) { }`.
**Why it is there** the three were added at different times, each to stop a
different loss (a scan that ran mid-update, a process restored onto a sub-screen,
a stored list that outlived its scan).
**If it stays** three sources can disagree, and only one of them is written by
`persistAll`; a reader cannot tell which is authoritative.
**The design was written, then checked, and its central item cannot be done
(2026-12-23).** It proposed "the scan result wins where the two disagree, stated
as precedence rather than as an append". On sets, "wins where they disagree" has
only one meaning — the engines the newer scan does not contain are DROPPED — and
that is exactly the loss the union exists to prevent: an engine that is
mid-update is absent from the scan result and present in the other two, and
dropping it is the defect the union was added for in the first place. The other
two items are consequences of that one, so the design does not survive it.
**What the three sources are, and why each is there** (now written at the
function, where a reader needs it):
1. `lastScanEngines` — this process's own scan result, or the scan saved by the
   last process. The newest, so it leads and the walk reads those engines first.
2. `EasyVoiceTtsService.engineList` — the live list the service binds from, built
   by `buildEngineList` from the stored list **with the device's default engine
   prepended**. That prepended entry is the one thing the stored list can lack:
   the engine chosen in the system's TTS settings, when the last scan could not
   read it.
3. The stored `engine_N` list — the durable one `persistAll` writes, and the only
   one that survives a process started on a sub-screen before the service has
   built its list.
So the union is the mechanism, not an accident, and the order IS the precedence:
the newest result first, then the live list, then the stored one.
**Evidence, run rather than argued** `tools/verify/knownengines/run.sh` lifts
`previousEngines` from the old commit and the working tree and drives 20,000
random three-way combinations of the sources, asserting four properties of every
one: nothing any source knows about is dropped, nothing appears twice, the scan
result leads in its own order, and the rest is the live list then the stored one.
Old and new answer the same on all 20,000. Three negatives, each putting back one
way to break it: `noorder` (the stored order leads instead) fails 27,788
assertions, `precedence` (the design's own rule: the newer result wins, the other
two dropped) fails 37,465, `nostored` (the stored list is not read) fails 24,799.
**Still owed** the restart test the design named: kill the process with an engine
mid-update and assert the engine is still bound after the restart. That needs a
device; the harness covers the list, not the binding.
**State** NOT A JUGAAD (2026-12-23; the union is the mechanism, now stated at the
function and pinned by a harness).

### J-13 — `PiperVoices.ENGINE` is a hand-typed package name
**Where** `PiperVoices.kt:59` (`"com.sachinbaria.easyvoice.piper"`)
**The workaround** the in-app engine's name is spelled out, while the app's own
package is `BuildConfig.APPLICATION_ID`.
**If it is fixed** `BuildConfig.APPLICATION_ID + ".piper"`, so an applicationId
change cannot leave the Piper rows pointing at a name that no longer matches.
**Risk** low, with one trap: the literal is stored in users' settings as the
engine of a language, so the derived value must produce the same string, and a
test should assert it.
**State** FIXED in this branch: `PiperVoices.ENGINE` is now
`BuildConfig.APPLICATION_ID + ".piper"`, the header comment says it is the app's
own id and still not a package, and `PiperVoicesTest` pins both the exact string
users have stored and the derivation. The constant became a `val`; every use is
an equality comparison (checked across `app/src`), so nothing needs it to be a
compile-time constant. CI's compile, unit tests and lint are the gate.

### J-14 — `HINT_TARGET_NANOS` is a bare 1 ms
**Where** `EasyVoiceTtsService.kt:6392`
**The workaround** the ADPF session's target work duration is `1_000_000L` with a
one-line comment.
**Why it is there** it is the target the session needs, and the comment says what
happens either side of it.
**If it is fixed** name the quantity (one utterance's synthesis work) and say
where the number comes from — measurement or a platform default — instead of
leaving a constant whose value cannot be argued with.
**Risk** none if only the name and the comment change.
**State** FIXED in this branch. The honest answer turned out to be "neither": the
comment now says the target is a chosen one, not a measurement and not a platform
constant, that nothing waits on it, and that the app already reports each
utterance's actual duration back (`reportWork31`) and never reads those reports
out — which is exactly the comparison that would settle the number. CLAUDE.md's
ADPF line says the same, so the doc and the code moved together.

### J-15 — A failed ISO map is repaired by the next utterance
**Where** `EasyVoiceTtsService.kt:3756-3764` (`initIsoMaps`)
**The workaround** if `setIsoMap` throws, the flag stays false and the map is
pushed again on the next `onSynthesizeText`; the log line says "will retry".
**Why it is there** it is strictly better than the defect it replaced (the flag
used to be set before the work, so one failure left the native side empty for the
life of the process — the comment at `:3727-3755` records that).
**If it stays** a failure that is not transient costs one JNI call and one log
line per utterance, and nothing tells the user their languages are not resolving.
**Why it is deliberately left alone (2026-12-23).** It repairs itself on the next
utterance, and the failure it is repairing is one the app cannot do anything
better about: a JNI push that threw is either transient (and the next utterance
fixes it) or permanent (and no retry will). The improvement a fix would buy is a
diagnostic on the About page for a case that has never been reported, and the
cost is editing a retry inside the speaking path with no device to prove the edit
- which is how a small defect becomes a large one. So this one is recorded, not
scheduled: it is the same category as the entries in class D, a deliberate choice
that a future tidy-up should not undo without the same reasoning.
**State** LEFT ALONE (deliberate, with the reason) - see the note above.

### J-16 — The switch announcement leans on androidx's private strings
**Where** `AdvancedScreen.kt:87-90`
**The workaround** `@SuppressLint("PrivateResource")` plus
`androidx.compose.ui.R.string.state_on/state_off`, so Compose emits
`STATE_DESCRIPTION` (which Samsung's TalkBack speaks) instead of
`CONTENT_CHANGE_TYPE_CHECKED` (which it drops).
**Why it is there** the alternative is hand-typing "On"/"Off" in every language,
which the comment at `:70-86` rejects on principle. If a future Compose drops the
resource the build fails to compile, so the suppression cannot fail quietly on a
phone.
**If it is fixed** the proper route is a state description of the app's own
(`Modifier.semantics { stateDescription = ... }`) with the app's own translated
strings — the same event, no private resource. It costs two strings per language.
**Risk** low-medium: it is the announcement every switch in the app makes.
**State** OPEN

### J-17 — `versionCode` falls back to 1
**Where** `app/build.gradle.kts:60`, `sender/build.gradle.kts:22`
**The workaround** `(System.getenv("EV_BUILD_NUMBER") ?: "1").toInt()`.
**Why it is there** CI supplies the run number; a local build needs a number.
**If it stays** a locally built release APK claims versionCode 1 and cannot be
installed over anything, and nothing says why.
**If it is fixed** the fallback has to stay for a debug build, so the fix is at
the release tasks: refuse to build a release without the variable. (The first
idea written here - default to the epoch - is wrong: a local release with a huge
versionCode would then block every later CI build on that phone, which is a worse
failure than the one being fixed.)
**Risk** low, and it touches the versionCode concern only: the signing config is
untouched.
**State** FIXED in this branch: both build files attach a task-time check to
`assembleRelease` and `bundleRelease` that fails with a sentence naming
EV_BUILD_NUMBER, the same shape as the eSpeak asset check already in the app's
file. A debug build, a unit test or lint never asks. CI sets the variable on both
release steps (`build.yml:282`, `:299`), so nothing that ships today changes.
**The instruction the build publishes** (review, 2026-12-23): BUILD-INFO.txt in
the source archive tells a reader to run `./gradlew assembleRelease -PevAbiSplit`,
which now fails on the missing variable - so it carries the number itself
(`EV_BUILD_NUMBER=<run number> ./gradlew assembleRelease -PevAbiSplit`, with the
reason), and `tools/ci/gradle-retry.sh`'s own usage line says the same. Those are
the only two places that give that command; the older `assembleRelease
-PevAbiSplit` lines in CLAUDE.md are records of builds that already happened, not
instructions.

### J-18 — A `while (true)` walk over preference keys
**Where** `EngineFinder.kt:800-810`
**The workaround** the loop that reads `engine_$idx` until a key is missing or
says `"end"`, inside a `try` whose `catch` returns whatever was collected.
**Why it is there** it is the reader for J-06's shape.
**If it is fixed** it goes with J-06, in the same commit: one parser, with a
bound on how many entries it will read, so a corrupt file cannot loop.
**Risk** low.
**State** FIXED in this branch, with J-06. The `while (true)` and its catch are
gone from `EngineFinder.previousEngines`; the loop could only ever throw on a
mistake, so the catch was hiding the compiler's opinion rather than a failure.

### J-49 — A harness named a default that could never test what it exists to test
**Where** `.github/workflows/update-bind.yml`, the `old_ref` input and the ref
fallback beside it.
**The workaround** the update-path harness shipped with a default old build of
`c746337d`, the build-1066 release commit, described as the last public release whose
source is rebuilt for the emulator because the release asset is arm-only.
**Why it is one** that commit is not this application, so the run it named could never
have been an update. Two facts make it real, and both were found on the first run the
workflow ever did:
- `c746337d`'s `build.gradle.kts` - written inline by that commit's own workflow - sets
  `applicationId = "com.easyvoice.tts"`, and the app has been
  `com.sachinbaria.easyvoice` since `15452308`. Installing one over the other is two
  applications side by side: no force-stop of our process, no
  `ACTION_MY_PACKAGE_REPLACED`, and none of the path the harness exists to measure.
- `c746337d` has no `tools/` directory at all, so the run died at "Old: install NDK,
  CMake and build-tools" with `bash: tools/ci/install-sdk.sh: No such file or
  directory` - before anyone could have seen the package difference.
**Why nobody noticed** the workflow could not be started at all until 2026-12-23: a
`workflow_dispatch` event only fires for a workflow that exists on the default branch,
and `main` carries nothing but `build.yml`, so every dispatch answered 404. It was
un-dispatchable from the day it was written, and an un-runnable check is not a check.
**If it is fixed** the default is `e807f04d`, the build delivered in run #1145: the
same `applicationId`, a build that was in the owner's hands, with the tooling, and no
ONNX Runtime source build because the x86_64 emulator build takes the official Maven
aar rather than the arm-only prebuilt. Anything older than the package rename can
never serve. The job also refuses to continue unless both APKs report the same
`applicationId`, read out of the APKs with `aapt2` rather than from the gradle files -
the same-commit guard added with the push trigger would not have caught this, because
these were different commits.
**Risk** low: the workflow publishes nothing, holds `contents: read`, and both builds
are debug-signed.
**State** FIXED in this branch.

---

# B. Real workarounds whose fix changes timing, on the speaking path or the scan

Every entry from J-19 to J-25 is a fixed wait, a retry or a cache standing where
an event exists or could exist. Each one needs the harness named in the entry
before and after the change, because the failure mode is "speech is late" or
"speech is lost", not a compile error. J-26 and J-27 are the two places where
the platform leaves no alternative at all; they sit here rather than in D because
they are the app's largest platform workarounds and a reader looking for "the
hacks" should meet them.

### J-19 — `getLanguage()` reads back a locale the app already knows
**Where** `EasyVoiceTtsService.kt:1119-1126` (`paramsLocaleNow`), used at `:1676`
**The workaround** the load path asks the engine for the locale in its params with
`TextToSpeech.getLanguage()` — a deprecated call — because the app does not keep
the value it set.
**Why it is there** the value arrives from the client and was never held.
**If it is fixed** thread the locale from the call site that knows it (the
`setLanguage` path and the request's own params) into `loadVoiceImpl`, and keep
the one case the value genuinely differs (a named voice in another language, where
the load's own `locale` argument is the request's language, not the params').
**Risk** medium: it is the voice-switching decision. Harness:
`tools/verify/voicenow/run.sh` — binder calls and voice-set marshals must stay at
or below the pre-change baseline, and the deprecated-API check must pass at its
count of 2.
**State** IN FLIGHT (the owner's answer of 2026-12-23 is already with the TTS
latency branch: thread the locale, do not cache it; nothing here duplicates it)

### J-20 — The keep-alive loop polls every 100 ms
**Where** `EasyVoiceTtsService.kt:6355-6367`
**The workaround** with "Keep alive" on, a loop feeds 32 bytes of silence and then
`synchronized(syncLock) { syncLock.wait(100) }`, waking ten times a second for as
long as the utterance lasts. The comment beside it is AutoTTS's behaviour, byte
for byte.
**Why it is there** the callback needs a steady trickle to stay open, and AutoTTS
polls.
**The design was written, then checked against the code and the docs, and it is
rejected (2026-12-23).** All four of its items assumed the wait is a "how long is
safe to go unfed" question. It is not: it is what stops a spin.
1. **The 100 ms is not the trickle's pace.** `audioAvailable` hands the block to
   AOSP's `SynthesisPlaybackQueueItem.put`, which **blocks** on `mNotFull` once
   500 ms of audio is unconsumed, so backpressure arrives as a blocking call and
   never as an error code. 32 bytes is 1 ms of 16 kHz 16-bit mono audio; without
   the wait the loop would poke about a thousand times a second to keep half a
   second of silence queued. CLAUDE.md already records this under "The keep-alive
   `wait(100)`: KEPT, and here is why it must be", and concludes that replacing
   AutoTTS's pacing here is the change that costs performance.
2. **It adds no latency.** The loop is inside `synchronized(syncLock)` and every
   stop path sets `isStopped` and `notifyAll()`s on that lock, so a stop wakes it
   at once instead of after the rest of the 100 ms.
3. **Item 4 rested on a wrong reading of the API.** `audioAvailable` answers
   non-`SUCCESS` only when the utterance is detached or finished
   (`PlaybackSynthesisCallback` checks `mDetached` and `mIsFinished`); a full
   queue blocks inside `put`. So non-`SUCCESS` is "gone", and ending the loop
   there is correct — there is no "full, wait" case to distinguish.
**What the entry did change** the loop now says all of that at the code instead of
only in CLAUDE.md: the policy (one 32-byte block per round, 320 B/s, no audible
sound under the utterance), the blocking `put`, why the wait is a spin guard
rather than a pace, and what a non-`SUCCESS` from `audioAvailable` actually means.
Comments only; no behaviour changed, and no device measurement is needed because
the constant does not move.
**FIXED (2026-12-23).** The loop is gone, not re-paced: the owner's rule is that no
timing mechanism remains, and the framework does not need one. Read at
android-14.0.0_r1 and main, `PlaybackSynthesisCallback.audioAvailable` answers
non-`SUCCESS` only when the item is gone or the utterance was stopped, and
`SynthesisPlaybackQueueItem`'s playback thread waits on `mReadReady` with no timeout
while `mDone` is set by `done()` alone -- so an utterance ends on an event, never on a
silence. The keep-alive path now holds the utterance the way the path beside it already
does (the utterance listener, `onStop`, `onEngineProcessGone`), with no silence queued
in front of the first word and the buffer and write path untouched. What the old
reasoning got right -- that deleting the wait alone would spin the loop, because `put`
only blocks at 500 ms unconsumed -- is kept in CLAUDE.md beside the AOSP lines, and so
is what is still untested: a CLIENT with its own watchdog. The phone test that settles
it: keep-alive on, a five-second silent gap, does it speak or does it end early.

### J-21 — A 30 s watchdog gives up on an engine's init
**Where** `EasyVoiceTtsService.kt:2655-2672`
**The workaround** after constructing the restore client, `postDelayed(watchdog, 30000L)`
declares the init lost, shuts the client down and reports `restoreFailed("no answer in 30 s")`.
**Why it is there** an engine can hang, and the alternative is a wrapper stuck in
`restoring` for the life of the process (INVARIANTS #31).
**Proposal (design only, 2026-12-23 — not code).** The 30 s is one number for
three different silences, and only one of them is the engine's fault:
1. **The constructor threw** — already handled separately (`catch (Throwable)`
   around it), so nothing changes.
2. **The bind never connected**: `onServiceConnected` never arrives. The platform
   gives no callback for this, so a clock is the only signal — but the clock does
   not have to be the answer. When it fires, ask the package manager whether the
   engine is installed at all, and report which of the two it was: "not installed
   any more" fails the restore immediately and marks the wrapper so no later
   restore retries it; "installed but never connected" is the engine's own
   failure and stays a timeout.
3. **Connected but `onInit` never answered**: an engine hung in its own
   `onCreate`. Nothing in the framework reports this, so a bound is honest — but
   it should be the bound the owner's own logs justify, not 30 s chosen once.
   The measurement: log the time from bind to `onInit` for every restore for a
   week (the data is already available at the same place the watchdog is armed),
   then set the bound above the slowest legitimate answer.
4. **`onInit` answers ERROR**: end the restore at once, with the error code in
   the message — today the watchdog is the only thing that can end it, so a
   refused engine costs 30 s of silence for a language that could be moved to
   another engine immediately.
**What could break** the restore path decides whether a language speaks at all,
and the wrapper must never be left in `restoring` (INVARIANTS #31) — so every new
exit has to go through the same `engineSettled()` + `restoreFailed()` pair the
watchdog uses today.
**Test that would settle it** `tools/verify/restore/run.sh`, which lifts this
state machine verbatim from the service and drives it through what an update
produces; plus a device run with an engine force-stopped between the restore's
bind and its init.
**Risk** medium-high.
**How it is fixed (2026-12-23)** the watchdog is now two answers instead of one.
When it fires it asks `EngineFinder.isTtsEngine(applicationContext, rawPkg,
whenUnknown = true)` — the app's own question, "is this still an installed TTS
engine", and not a deprecated `getPackageInfo`. Gone: `wrapper.notInstalled` is
set and the failure says *its package is not installed any more*, and
`restoreEngineMain` refuses every later restore until an event says the engine is
back (`rearmRestore` clears the flag — an install, a process that came back, Easy
Voice being chosen). Installed and never connected: unchanged, a timeout, because
that one is the engine's own failure. `whenUnknown = true` matters: a query that
cannot answer is not evidence that the engine is gone, and this must not throw a
restore away. One case is left to the existing machinery: an event that arrived
while the restore was in flight (`restoreWanted`) is answered by `restoreFailed`
rather than overruled by the query, so the flag is not set in that case.
**The bound is named and its measurement is now in place, not guessed.** The 30 s
is `RESTORE_INIT_BOUND_MS`, used for the `postDelayed` and for the message, and
`RestoreInitListener` logs the time every restore's init actually took
("answered after N ms"). Item 3 of the design says to set the bound above the
slowest legitimate answer after a week of the owner's use; that data does not
exist yet, so the number is still 30 s and the entry says so rather than pretending
it was measured.
**Item 4 was already true, and is recorded rather than changed.** The design said
a refused engine costs 30 s because "the watchdog is the only thing that can end
it". It was wrong: `RestoreInitListener.handleInit` ends the restore at once on any
`status != SUCCESS` with `init answered N`, and has since the listener was
written. Nothing was changed for it.
**Evidence, run rather than argued** `tools/verify/restore/run.sh` — the harness
that lifts this state machine verbatim — grew S24 and S25:
  S24 installed, never connected: a timeout, and the next event restores it (client 3 built)
  S24 package gone: `notInstalled` set, the log says "its package is not installed
      any more", the client is still given up, the wrapper is still -1, and three
      more restore attempts build nothing; an install event clears it and the
      restore then works
  S25 the restore logs "answered after 1200 ms" for an init the harness answered
      after 1200 ms of its clock
Every other scenario in that harness still passes. Three negatives were added to
`gen.py`, each putting one piece of the old behaviour back, and each fails the
scenario it exists for: `noinstall` (the package manager is never asked) fails 2,
`nonotinstalled` (the flag does not stop the next restore) fails 1, `notiming`
(the init's time is not logged) fails 1.
**Still owed** the device run: an engine force-stopped between the restore's bind
and its init, and one uninstalled during a restore, on a real update.
**State** FIXED on this branch, 2026-12-23 (code + harness); the device run still
owed.

### J-22 — The scan gives an engine 30 s and one blind retry
**Where** `EngineFinder.kt:1084` (`postDelayed(timeout, 30000L)`), `:1098-1109`
(`retryOrFail`)
**The workaround** a scan step waits 30 s for `getVoices`, then drops the engine;
any failure gets exactly one more attempt, with the same 30 s.
**Why it is there** the comment lists the real causes (an engine mid-update, a
frozen engine, `SUCCESS` before the voice list is loaded) and the earlier defect
(one failure removed the engine from the persisted list, so its languages went
silent).
**Proposal (design only, 2026-12-23 — not code).** A step has four outcomes today
and treats three of them the same way: `onInit` ERROR, `onInit` SUCCESS with an
empty voice list, and no answer at all. The design separates them, because the
platform already does:
1. **`onInit` ERROR ends the step at once.** The engine has spoken: it is not
   going to answer. No retry, one log line with the error, and the engine is
   marked `notFound` for this scan — which the persisted list already knows how
   to keep (that is what `notFound` is for).
2. **`onInit` SUCCESS with an empty list gets a short bounded wait, not a
   retry.** This is the "reports SUCCESS before its voices are loaded" case the
   comment names; it is not a failure, so re-binding is the wrong tool. Poll
   `getVoices()` at 250 ms up to 2 s, then treat it as failed for this scan.
   Two seconds, not thirty: the engine has already answered.
3. **No answer at all keeps the 30 s**, which is then an honest bound rather than
   a guess, and the step logs that it was the bound that fired.
4. **The retry becomes "the engine said ERROR"**, one attempt, with the reason
   carried into the log line instead of the current "failed (why), retrying once".
**What could break** the scan decides which engines are bound and which languages
are listed, and a step that ends too early drops an engine whose languages then
go silent until a later scan (the defect the retry was added for). The 250 ms/2 s
numbers in step 2 are the only new guesses and they are bounded by measurement:
log the delay each engine actually needed for a week of the owner's use, then set
them.
**Test that would settle it** `tools/verify/enginefinder/run.sh`, which already
lifts EngineFinder and drives it over random engine sets, screens opening, scans
and package changes — the four outcomes are exactly its inputs — plus the emulator
matrix with an engine that (a) is disabled, (b) is installed but frozen (`adb
shell am force-stop` on its package between scans), (c) answers SUCCESS with an
empty list, and the persist harness on the result, since a wrong outcome writes
the wrong list.
**Risk** medium.
**How it is fixed (2026-12-23)** the four outcomes are now four routes, and only
the one the engine actually reported is taken. `applyRead` gains an `attempt`
count and an early `handled` check instead of taking the step over, so the
per-engine bound stays armed while it waits; an answer with an **empty list** is
asked again on the client it already answered on — `mainHandler.postDelayed`,
`EMPTY_VOICES_WAIT_MS = 250` up to `EMPTY_VOICES_ATTEMPTS = 8`, two seconds — and
then failed for this scan only, with no re-bind. A **null** read (the call threw,
or the connection is not up) and a list whose voices are all unusable keep the
2026-09-23 single retry untouched, because a fresh bind does clear those. A
**silent** engine keeps the 30 s and the bound now says so in the log, with the
engine named. The client being read is held in `liveClient` as well as `cell[0]`,
because the service's ready client is lent rather than bound and the wait has to
read the same one back.
**The design's item 1 was rejected, and this is why** it proposed that `onInit`
ERROR end the step with no retry at all ("the engine has spoken"), which
contradicts item 4 of the same design ("the retry becomes *the engine said
ERROR*, one attempt"). Item 4 is the one that is right: ERROR is exactly the
transient the 2026-09-23 comment was written about — an engine mid-update, a
frozen engine, the system session refusing — and the fresh bind is what cleared
it for the owner. Removing that retry would have re-opened the defect the retry
was added for, so the ERROR path is untouched and only the empty-list case moved
off the retry, which is where re-binding was the wrong tool.
**Evidence, run rather than argued** `tools/verify/enginewait/run.sh` lifts
`retryOrFail` and `applyRead` verbatim from the old commit and from the working
tree, stubs only what they read, and drives the four outcomes with a virtual main
looper. The engine is modelled as a device: on a fresh bind its first read comes
back empty while the voices load. Old code: **the engine is left unread**
(`read=false binds=2`) — the owner's "Google fir ismein dikhta hi nahin hai".
New code: `read=true binds=1 reads=2 waited=250 ms`. Empty for ever: both leave it
unread, the new code on one bind after 8 waits and 2 s, the old on a second bind.
Voices on the first read: one bind, one read, no wait, both. A null read and an
unusable list: both re-bind once, unchanged, and the new code waits 0 ms on them.
The harness is run with the old file as the "new" one and then fails 6 assertions,
so it cannot pass by the fix being copied into it. `tools/verify/enginefinder/run.sh`
is unchanged by this commit: same 8234 differing cases before and after (it is red
for a pre-existing reason, J-50), and `docs/jugaad.md`'s own note that its pure
rules are untouched is that comparison.
**Still owed** the emulator matrix above: an engine that is disabled, one
force-stopped between scans, and one that answers SUCCESS with an empty list, with
`tools/verify/persist/run.sh` on the list each scan writes.
**Risk** medium.
**State** FIXED on this branch, 2026-12-23 (code + harness); the emulator matrix
still owed before it is trusted on a device.

### J-23 — The scan's 180 s watchdog
**Where** `EngineFinder.kt:835` (`ScanYield(..., 180000L, ...)`), `ScanYield.kt`
**The workaround** a wall-clock budget for the walk, paused while the walk yields
to speech.
**Why it is there** a stuck walk must end, and the watchdog is the only bound.
**Proposal (design only, 2026-12-23 — not code).** The 180 s is not derived from
anything: with seven engines at the per-step bound of 30 s (J-22), a legitimate
walk can take 210 s and the watchdog cuts it at 180 — the walk is finalised with
engines unread, and the list it persists is the one that loses them. **The
watchdog can produce the symptom the owner reported: an engine that is installed,
present and working, missing after an update** — the update makes the scan slow,
the watchdog finalises early, and the list written from that scan has no entry for
it, so the service stops binding it and every language set up on it goes quiet
until some later scan happens to succeed. That is the
failure the retry in J-22 was added for, arriving through the watchdog instead.
1. **Derive the budget**: `engines × per-step bound + slack`, computed when the
   walk starts (7 engines × 30 s + 30 s = 240 s), so it cannot fire before a
   legitimate walk could finish. It still pauses while the walk yields to speech
   (that part is right and stays).
2. **Report what was outstanding when it fires**: the engine and the reason, so a
   fired watchdog is evidence rather than a silent truncation.
3. **After J-22** most steps end on an event, so the budget is a backstop; the
   derivation above is what makes it a correct one.
**What could break** nothing if the derivation is right; if it is wrong the walk
runs longer than today, which costs a scan's tail rather than a lost engine.
**Test that would settle it** `tools/verify/scanyield/run.sh`, which compiles
`ScanYield.kt` itself against a virtual clock and is therefore the harness for
exactly this budget, driven with a deliberately stuck engine (`EngineFinder`'s own
timeout path) and the largest real engine list, asserting every engine is either
read or reported; `tools/verify/enginefinder/run.sh` covers the walk around it.
**How it is fixed (2026-12-23)** the budget is derived and asked for when the walk
starts, because the engine list is filled after the walk object is made:
`ScanYield.budgetFor(engines)` is `engines × PER_ENGINE_BUDGET_MS + WALK_SLACK_MS`
(7 engines → 240 s), the constructor takes a `() -> Long`, and the value is
resolved once per walk. `EngineFinder` passes `{ ScanYield.budgetFor(engines.size) }`
and uses `PER_ENGINE_BUDGET_MS` for its per-engine timeout instead of a second
literal 30000. A fired watchdog now logs what it cut short — the engine in hand,
the engine count and the budget — before it finalises, so a fire is evidence
rather than a silent truncation.
**The parity question, answered rather than ignored** the per-engine 30 s is
AutoTTS's own number and is untouched: the steps of the walk are the same steps.
What changed is the *aggregate*, which is ours (ScanYield is this app's, 2026-10-07)
and which could not hold once the engine list grew past six — seven engines at the
per-engine bound is 210 s, past the old 180 s. So this is not a divergence from
AutoTTS's behaviour; it is our own bound corrected to its own inputs.
**Evidence, run rather than argued** `tools/verify/scanyield/run.sh 2000`, with the
harness extended to make one walk in ten slow but legitimate (every engine takes
its whole per-engine bound and answers) and to count walks the watchdog cut
although every read was inside that bound. With the old 180 s: **81 of 2000 walks
cut** (and the harness's own "watchdog fired with walking time inside the budget"
line, which used to be impossible, read 81) — FAILED. With the derived budget:
0 cut — PASS. The harness fails if the old constant ever comes back.
**Risk** medium, and it goes with J-22.
**State** FIXED on this branch, 2026-12-23.

### J-24 — An 800 ms cache of the foreground package
**Where** `EasyVoiceTtsService.kt:6914` (`FG_CACHE_MS = 800L`), `:7037-7044`
**The workaround** the answer to "which app is in front" is kept for 800 ms and
otherwise asked of `UsageStatsManager` with a query window that starts at the last
answer.
**Why it is there** the query is on the synthesis path and the owner asked for it
to be fast; the 800 ms stops a burst of short utterances from repeating it.
**The design was written, then measured, and it is rejected (2026-12-23).** It
proposed a shared single-slot query (a latch), dropping the cache on the
usage-access event, and then removing the 800 ms. Two of its three premises do
not hold:
1. **There is nothing to share.** `foregroundAppPackage` has exactly one caller
   (`EasyVoiceTtsService.kt:4566`, the per-app voice of an utterance) and the
   lookup is resolved ONCE PER UTTERANCE, not once per chunk. A latch would never
   have a second waiter, so it bounds no burst.
2. **The 800 ms is not only a cost guard, it is also a correctness guard.**
   Measured by removing the cache skip and changing nothing else,
   `tools/verify/fgquery/run.sh HEAD 20000`: event queries **5,174,540 →
   6,255,256** (21% more binder calls before the first word), and the answers got
   slightly **worse**: in the fallback branch the new code was right 2,256,226
   times against the old 2,256,424, and 251 answers changed from one wrong app to
   another. The cause is `FG_REPORT_SLACK_MS`: UsageStatsService stores events
   late, and the 5 s slack is what recovers them; asking more often moves
   `fgQueriedTo` forward more often and walks the window past a late event before
   it lands, while skipping the query leaves the window where it was so the next
   query looks further back.
3. **The residual defect is real and bounded**: a switch within 800 ms of the last
   lookup is not seen, so the first utterance after it can be spoken in the
   previous app's voice. It corrects itself at 800 ms, and the alternative costs
   more binder calls and more lost events. Nothing better is available:
   `UsageStatsManager` publishes no callback for a foreground change, and the
   app's own AppOps watch is about the usage-access switch, not about which app
   is in front.
**Verdict at the time** deliberate: the 800 ms is what a query per utterance
would cost, and paying it makes the answers worse.
**THE OWNER OVERRULED THAT, AND HE WAS RIGHT (2026-12-23).** His words: removing
it makes it faster but wrong, so make it correct even if slower; timing only adds
delay, and he wants no delay and the work correct. A poll with a shorter or
better-calibrated window is the same shape he was rejecting, so the fix is not a
constant: it is a read that cannot be stale.
**What the platform offers, read rather than remembered** (all of it for a
non-system app on minSdk 24):
1. **An event callback.** `ActivityManager.addOnUidImportanceListener` would be
   exactly it - it registers a `UidObserver` for `UID_OBSERVER_PROCSTATE` and
   reports every uid's transitions across the cutpoint, so an app could hold "the
   uid at IMPORTANCE_FOREGROUND" and never poll. It is closed to us: in AOSP,
   `OnUidImportanceListener` is `@hide @SystemApi` (read in
   `frameworks/base/core/java/android/app/ActivityManager.java`, refs/heads/main),
   and an app cannot reference the type it would have to implement.
   `ActivityTaskManager` and `getPackageImportance` are `@SystemApi` too, and
   `getRunningAppProcesses` has returned only the caller's own processes since
   API 21.
2. **An accessibility callback.** An `AccessibilityService` does receive
   `TYPE_WINDOW_STATE_CHANGED` for the app in front, and it is the one route that
   is genuinely event-driven. It is a different kind of app: the user has to
   enable it as an accessibility service, it then sees every accessibility event
   of every app, and this app is the screen reader's *engine* - a second reader
   competing with TalkBack for the same events is a worse trade than a query.
3. **A library.** The maintained ones (`UsageStatsHelper`-style wrappers) all wrap
   this same `UsageStatsManager` query; none of them can see an event the store
   has not written yet. A dependency would add weight and answer nothing the
   platform does not.
4. **An ordered event read instead of a time window.** `queryEvents(begin, end)`
   is already ordered by event time; the defect was never the order, it was that
   a *moving* window walks past an event the store receives after the read.
**So the fix is the read, not the window** (2026-12-23): `foregroundAppPackage`
now asks for the whole history the store holds — `queryEvents(0, now)`, filtered
to resumes by the system on Android 15+ — and takes the last resume in it. There
is no cache, no expiry, no watermark and no slack constant left in the function:
`FG_CACHE_MS`, `FG_EVENT_WINDOW_MS`, `FG_REPORT_SLACK_MS`, `fgPkgCache`,
`fgPkgCacheAt` and `fgQueriedTo` are gone. A late-stored event is inside the next
read by construction, because the read always starts at the beginning.
**What it costs, said plainly** on API 24-34 the full query sends every event of
every app in the store's retained history — the harness measures about 675 events
per read across both levels, against a cached answer before. On Android 15+ the
system filters to resume events, so the same read is a handful. That is the trade
the owner chose; the only cheaper correct route would be an event callback, and
the platform does not offer one to a non-system app.
**Evidence, run rather than argued** `tools/verify/fgquery/run.sh HEAD 800`, whose
fake `UsageStatsManager` lands events seconds late exactly as AOSP's does, and
which now judges the new code against the best answer the store allows at that
moment (the latest resume that has both happened and been stored):
  the new answer: right 236,876, **wrong 0** — every level, every filter mode,
      every lookup, including the one immediately after a switch
  where it differs from the old cached answer: 27,100 lookups
  the old fallback branch, against the same truth: right 88,955 of 97,709;
      the new one right 97,624
The old code's 27,100 wrong answers are the defect the owner reported; they are
now zero. The cost lines (events sent, queries) are printed and are not a failure:
that is the deliberate trade.
**What it costs in TIME, which is the number that matters here** the harness counts
events, not milliseconds, and the milliseconds cannot be produced off a phone: the
call is a binder round trip whose cost is the events it returns plus
UsageStatsService's own walk over the store's retention. What can be said from the
counts: on API 24-34 a read returns ~675 events, i.e. roughly 40-70 KB across the
binder, against the same utterance's engine calls (setLanguage, speak, and the
rest) which are a handful of small parcels. So the read is plausibly the largest
single parcel of an utterance on those levels - which is exactly why the owner's
question deserves a number rather than an argument. **The number now comes from his
own phone**: `foregroundAppPackage` logs `foreground read: <n> ms, answer <pkg>`
(`EasyVoiceLogger.debug`, so it costs nothing when logging is off), and nothing in
the decision reads it.
**The cheaper read below 15, if that number is not negligible** it exists, and it is
not a timer. Ask `queryEvents` for a **bounded span** (ten minutes is enough to
cover every switch that could have just happened) and, when it holds no resume,
ask `queryUsageStats` for the most recently used app over the **whole retention**
instead of the four hours it uses today. That cannot lose a late event, and the
reason is not a guess about how late the store is: a late-stored event's own
timestamp is recent, so it is inside the span on the next read; and anything older
than the span means the user has not switched apps for that long, which is exactly
the question the summary answers - and the summary is updated when the store is
written, so it is never behind an event. The span is a cost bound, not a
correctness bound, which is the difference between this and the 800 ms it replaces.
It needs the persist-free check the harness already gives it, and it should not be
done until the millisecond number says it is worth doing.
**State** FIXED on this branch, 2026-12-23 (code + harness). Open: the millisecond
cost on API 24-34, measured from the log line above, and - if it is felt - the
bounded-span-plus-summary read described here, which is still not a timer.

### J-25 — Which engine a client is really bound to is read by reflection
**Where** `EngineFinder.kt:562-590` (`mCurrentEngine`, `boundEngineOf`)
**The workaround** `TextToSpeech::class.java.getDeclaredField("mCurrentEngine")`,
read once per process, because AOSP's 3-argument constructor falls back to the
default engine (which is Easy Voice itself) when the requested one is missing.
**Why it is there** AOSP says in its own source that the API cannot tell the
caller which engine it is connected to. The read is guarded and degrades to "the
engine we asked for".
**The two cheaper routes were written down, then checked against the call sites,
and both are rejected (2026-12-23).** The reflection stays.
1. **"Ask whether a fallback is even possible" does not work here.** The design
   said: the fallback lands on the *default* engine, so when
   `getDefaultEngine()` is not us the reflection is not needed. That is true only
   for the question "could this client be us?", and **no call site asks that**.
   All eleven ask the same thing — "is this client bound to the engine I asked
   for?" (`EngineFinder.kt:1247` and ten sites in the service, `:1601`, `:1644`,
   `:1689`, `:2336`, `:2583`, `:2996`, `:3564`, `:5953`, `:6237`). A fallback to
   Google's TTS when Google is the default is just as wrong as a fallback to us,
   and the cheap check would report "yes, the engine you asked for" for it — the
   scan would then attribute another engine's voice list to the engine it asked
   for, and the speak path would speak into a client that is not the one it
   believes it holds. The direction the design called "most phones most of the
   time" is the one where the field is *least* informative: when we are the
   default, a failed bind falls back to us and the field says so, which is exactly
   the case the field exists to catch.
2. **Identifying the client by its voices is worse, not cheaper.** `getVoices()`
   is the binder marshal this app spent two branches taking off the speaking path,
   and it cannot answer the question at all for an engine that answers SUCCESS
   before its voice list is loaded — the race J-22 exists for — so the fallback
   would go undetected exactly when it is most likely (mid-update).
3. **So the reflection is the last answer, and it is the only one.** AOSP's own
   comment says the API cannot tell the caller which engine it is connected to;
   the read is a READ, wrapped, degrades to "the engine we asked for" — every
   caller's answer before the function existed — and the Field is looked up once
   per process (2026-09-23), so a chunk costs one `Field.get`. It is on the
   platform's `@UnsupportedAppUsage` list with no `maxTargetSdk`, i.e. readable at
   any targetSdk with a logcat warning, which is why lint's
   `DiscouragedPrivateApi` is suppressed there with the reason written out.
**What could break** every decision that depends on knowing which engine a client
is bound to — the guard against driving our own service from inside a synthesis,
and the scan's "we read the engine we asked for". A wrong answer either loses an
engine or recurses into ourselves, and the second is a silent phone. That is why
none of the three routes was taken on reasoning alone.
**State** NOT A JUGAAD (2026-12-23; both cheaper routes are rejected with the call
sites that rule them out, and the reflection keeps its comment).

### J-26 — "Screen reader on the phone" keeps an empty AudioTrack playing
**Where** `PhoneSpeakerRoute.kt:40-75` and `:120-190`
**The workaround** from Android 14 the communication-device request only counts
while the app is playing, so the app starts an `AudioTrack` and never writes a
sample to it, to be counted as playing without making a sound.
**Why it is there** read out of AOSP, documented at the top of the file, and it
is the only way the platform offers to keep the accessibility strategy on the
speaker while media stays on Bluetooth.
**If it is fixed** there is no public API that asks for "accessibility on the
speaker". The entry stays open only as a watch: if a future Android exposes the
strategy route, this file goes.
**Risk** high to touch (it is the owner's feature), low to leave.
**State** NOT A JUGAAD TODAY — kept here so the trick is never "cleaned up"

### J-27 — The Test sentence is read through a hidden activity intent
**Where** `VoiceRows.kt:274-300`, `VoiceSetupActivity.kt:63`
**The workaround** `ACTION_GET_SAMPLE_TEXT` is an activity action AOSP itself
marks as a hidden private API, so the sentence is fetched with
`startActivityForResult` and cached per engine+locale.
**Why it is there** there is no binder call for an engine's own sample sentence.
**If it is fixed** nothing to fix; the caching already removes the window change
from every press after the first.
**Risk** n/a.
**State** NOT A JUGAAD (recorded so the cache is not removed as "unnecessary")

### J-48 — The smart-number keyword cache is never invalidated
**Where** `app/src/main/cpp/tts_engine_core.cpp:575-608`
(`smartNumberCacheValid`, `activeSmartNumberKeywords`), against
`setLanguageHints` at `:2311-2346`
**The workaround** the keyword list for the enabled languages is built once,
under a mutex, and kept for the life of the process. The comment says why: "the
answer never changes once built", and building it per number was measured as
wasteful.
**Why that premise is wrong** the answer is derived from
`currentLanguageHints()` - the enabled-language list - and that list changes
whenever the user enables or disables a language, which is exactly what
`setLanguageHints` exists to carry. That function rebuilds the script tables and
replaces `g_hintState`, and does not touch `smartNumberCacheValid`. So a language
enabled after the first number was read never contributes its keywords until the
process restarts: a phone number in that language is not recognised as
phone-shaped, and "smart number reading" groups it as ordinary digits.
**How it is fixed** not by clearing the flag from `setLanguageHints` - that fixes
today's path and leaves the next one to remember the same call - but by keying the
cache on the hint string it was built from. `app/src/main/cpp/smart_number_keywords.h`
holds `SmartNumberKeywordCache`: `get(hints, build)` answers the cached list when
it was built from exactly these hints and rebuilds otherwise, and it answers a
`shared_ptr` to an immutable list, so a rebuild on another thread can never pull
the list out from under a loop that is iterating it. The build itself still runs
outside the lock (it reads the hint state under its own), so no lock is taken
while holding another. `activeSmartNumberKeywords()` is now three lines and the
segmenter holds the snapshot for its loop.
**What breaks if it is fixed** nothing: rebuilding happens once per hint change,
not per number, so the cost is the first call today. The one behavioural change
is the intended one - a language enabled mid-process now contributes its keywords
immediately instead of after a restart.
**Evidence** `tools/verify/smartnumber/run.sh` (new, g++ only - no CLD2, no JNI,
no javac) runs one contract twice: against a copy of the old bool-and-vector
shape, which must fail, and against the keyed cache, which must pass. On
2026-12-23 the old shape failed four assertions (Gujarati's keywords never
appear, the build count never moves, a third language likewise, and turning a
language off does not remove its keywords) and the new shape passed all of them,
including a four-reader/one-writer run with no torn list. The two functions as
written were also compiled with `-Wall -Wextra -Werror` against stubs, since the
whole translation unit needs CLD2 and `jni.h`.
**Risk** low in code, medium in consequence: it is native and on the segmenter
path, so `tools/verify/segmenter/run.sh` must still be green on the change.
**State** FIXED on this branch, 2026-12-23 (found the same morning while reading
J-46).

---

# C. Copied AutoTTS quirks: the code is deliberate, and the new instruction disagrees

This is the one place where the new instruction and the project's own rule point
in opposite directions, so these are the owner's decision, not the author's.

The standing rule, `docs/INVARIANTS.md` #13 ("Do not 'improve' a copied AutoTTS
quirk"): Easy Voice matches AutoTTS 5.7.7.26 everywhere except the user
interface, and a divergence is a bug. `docs/AUTOTTS_MAP.md` repeats it: "the
project rule is that its behaviour matches AutoTTS exactly".

The new instruction: the whole application has too many jugaad patterns and they
must be integrated properly.

### J-28 — Dead code kept only because AutoTTS has it
**Where** `EasyVoiceTtsService.kt:6866` (J-04), `:382` (J-03), `:925` (J-05), and
the discarded `LangStore.engineFor` call on the dead `onDone` path
(`AUTOTTS_MAP.md`, "AutoTTS code that must NEVER be ported")
**The question** these cost nothing at runtime and removing them makes the code
say what it does. Removing them is a divergence from AutoTTS in form only, never
in behaviour, so the parity rule does not really apply — but the rule as written
does not distinguish form from behaviour.
**Recommendation** treat "dead in AutoTTS, dead here" as removable, and amend
INVARIANTS #13 to say so: parity governs behaviour, not vestiges. That single
amendment unlocks J-03, J-04, J-05 and the rest of the dead layer.
**State** NEEDS OWNER

### J-29 — Five mode branches, copied block for block
**Where** `EasyVoiceTtsService.kt`, `onSynthesizeText` (the five mode blocks)
**The question** the branches differ in real ways (mixed and multilingual treat a
locale span differently, dual never runs the detector), so they cannot be merged
without proving each difference; the duplication is AutoTTS's shape.
**If it is left** five places to change for one behaviour change, which is how
several of the bugs in `CLAUDE.md` happened.
**If it is merged** the segmenter's 163,296-case proof covers the chunking, but
nothing yet proves the mode dispatch, so a merge needs its own harness first.
**Why nothing was written for it (2026-12-23)** the dispatch cannot be lifted the
way the other entries' code can. It is not five functions; it is `modeInt` read at
nineteen places inside `onSynthesizeText` and the functions it calls (`:4547`,
`:4931`, `:5129`, `:5569`, `:5586`, `:5891`, `:5940`, `:5977`, `:6054`, `:6193`
and the rest), each asking a different question of the same mode. The honest
precondition is a harness over the *output* of `buildMixChunks` for every mode --
the chunk list for a given text, mode and language list -- run before and after
the merge, and that needs the segmenter's proof extended with a mode-level golden
list that does not exist yet. Writing the merge first and the harness second is
how the bugs CLAUDE.md records happened, on the speaking path, with no device
here to catch them. So it stays the owner's call, and the harness is the price of
saying yes.
**State** NEEDS OWNER (and a harness before any merge) — unchanged, with the
reason above.

### J-30 — Java's `HashSet` order is emulated in C++
**Where** `tts_engine_core.cpp` (`javaStringHash`, `javaHashSetOrder`),
`AUTOTTS_MAP.md` "Script families"
**The question** the native code reproduces Android's libcore iteration order
because that order decides which language a script family falls back to. It is a
workaround for a data structure, not for a device, and it is proven over all
1,114,112 code points for 45 language sets.
**If it is fixed** the fallback would have to be specified as an ordered list
rather than "whatever the set yields", which changes behaviour on phones where
the order differs — a real divergence, not a tidy-up.
**State** NOT A JUGAAD (proven, and the alternative changes behaviour)

### J-31 — A module boundary that exists for one screen
**Where** `sender/` — a second application with its own manifest, signing config,
theme and launcher icon, 769 lines including tests, to send one announcement.
**The question** the owner asked for "a separate app" for sending, so the
boundary is his. What is not his is the duplicated signing block, the duplicated
lint configuration and the duplicated theme that came with it (J-01, J-17, D-09).
**If it is fixed** nothing about the module moves; only the duplicated
configuration is shared through the version catalog and a root-level signing
block.
**Blocked as well as his (2026-12-23)** the fix is entirely in build files --
`app/build.gradle.kts`, `sender/build.gradle.kts`, `gradle/libs.versions.toml` and a
root-level signing block -- and build files are frozen until the owner answers the
keystore question (J-01): sharing the signing configuration is the same code the
burned key lives in, and rewriting it before that answer would either keep the
literal or invent a shape he has not chosen. Named here so it is not lost: when
the keystore is replaced, the sender's duplicated signing block, lint block and
theme are the first thing that should follow it.
**State** NEEDS OWNER (only the duplication is in scope, not the module) — and
BLOCKED on the keystore question, because the change is all build files.

### J-32 — The license and signature carve-out
**Where** `AUTOTTS_MAP.md`, "not ported — licence and signature checks"
**The question** AutoTTS's `c3.l0` license gate and its signature checks are
deliberately not ported, and `googleEngineIndex` exists only because AutoTTS's
`h` feeds that gate.
**State** NOT A JUGAAD (a legal carve-out); J-03 is the part that can go

---

# D. Not a jugaad, with the reason

Each of these looks like a workaround to a scan and is deliberate. They are here
so a future tidy-up does not undo them.

### J-33 — The 3-argument `Locale` constructor
**Where** `IsoCodes.kt:110-117`
`Locale.of` on Android 16+, the deprecated constructor below it, because
`Locale.Builder` rejects what engines actually send (three-letter countries).
Verified by `tools/verify/toiso3` over every code the app meets. No alternative
exists below API 36.

### J-34 — The deprecated `PackageManager` overloads
**Where** `PerAppScreens.kt:137`, `:158`
`queryIntentActivities(intent, 0)` and `getApplicationInfo(pkg, 0)` below API 33,
the flag forms above it. minSdk is 24 (`docs/android-floor.md`), so the old
overloads are the only ones that exist on the phones the app supports.

### J-35 — The deprecated `onError(String)` overrides
**Where** `EasyVoiceTtsService.kt:5541`, `:5849-5850`, `VoiceSetupActivity.kt:110`
`UtteranceProgressListener.onError(String)` is deprecated and abstract: not
overriding it means the framework's default runs, so the override is required,
not chosen.

### J-36 — The legacy audio-focus and stream-type calls
**Where** `AudioFocus.kt:241`, `:266`
`AudioFocusRequest` (API 26) and `STREAM_MUSIC` are the only forms an API 24
phone has. `tools/check/minsdk-api.sh` records the guard.

### J-37 — The player's sample bound and buffer
**Where** `InAppPlayer.kt:106` (`MAX_QUEUED_SAMPLES = 1048576L`), the 100 ms
buffer
Measured, not guessed: `tools/verify/playerstress` held 47 MB of PCM before the
bound existed, in the process a screen reader depends on. The number is 47 s of
speech at 22,050 Hz and is stated that way in the comment.

### J-38 — Piper's stream tuning constants
**Where** `PiperEngine.kt` (`STREAM_*`, `KEEP_LOADED = 6`, `MAX_IDS = 300`)
Tuning values with the reasoning beside them; none of them is a substitute for an
event or a fact the code could ask for.

### J-39 — The removed engines' tombstones
**Where** `InAppVoices.kt:27-46`
Supertonic, MMS and Ninada are named so a language still set up on one is moved
to a real voice instead of going silent. The names must stay until no installation
can hold them.

### J-40 — Commented code that is a quotation
**Where** `ComposeTheme.kt:368`, `:500`, `MainActivity.kt:678`,
`EasyVoiceTtsService.kt:2505`, `:4140`, `:5915`, `:6056-6057`
Every one is AOSP's or AutoTTS's source quoted to explain why the code below it
is shaped that way — not code that was disabled. Deleting them deletes the
evidence.

### J-41 — The version-currency lint disables in `sender`
**Where** `sender/build.gradle.kts:47-60`
`GradleDependency`, `NewerVersionAvailable` and `AndroidGradlePluginVersion` are
off, with the reason: under `warningsAsErrors` an upstream release turns the job
red without a line changing, and the owner's rule is that no dependency version
moves to make CI green. Every check that looks at code stays an error.

---

# E. Leads, not yet verified

These were found by scanning and are not yet entries; each needs reading before
it can be classified.

### J-42 — Piper's download path: verified, one untidy corner
`PiperVoices.kt:736-790` (`fetch`), `:379-393` (`open`, `answered`), `:443`
(`deleteUnfinished`), `:835` (`adoptSherpaVoices`).
**Verified 2026-12-23** the mechanism is proper, not a workaround: every file is
fetched into `<name>.part`, its byte count and hash (MD5, SHA-256 or git's blob
SHA-1, whichever the source publishes) checked against the source's own record,
and only then renamed into place; a short body is reported as the connection
rather than as a damaged file; cancellation is checked per 64 KiB read;
`deleteUnfinished` removes a folder that has no `voice.json`, so a killed
download is never read.
**The one untidy corner** the two timeouts at `:383-384` are bare numbers (20 s
connect, 30 s read) with nothing saying where they come from. They are not a
workaround, but they are the kind of constant the next person will change
blindly.
**Also** `adoptSherpaVoices` (`:835`) is a migration from a build that shipped
sherpa-onnx under Piper's name; it should be retired once no installation can
hold those folders, which is a dated decision rather than a fix.
**State** OPEN (small: name the two timeouts, and date the migration)

### J-43 — Per-app routing
`PerAppScreens.kt`, `LangStore.perAppSetups`, the `app_<pkg>_*` keys. The
one-voice-per-app design's keys are still read (J-07); whether the whole route is
still needed, and whether it duplicates the per-language list, is unread.

### J-44 — The engine result activities: not a jugaad
`EngineActivities.kt:1-45`.
`CheckVoiceData` answers `CHECK_VOICE_DATA_PASS` on every path deliberately: an
empty language list is a state its callers already handle, and answering FAIL
would be a new outcome that tells the caller to install voice data the app
declares no activity for. The body is guarded so a throw cannot put an "app has
stopped" dialog on somebody else's screen, which for a blind user is the worst
kind of noise. `GetSampleText` answers `LANG_NOT_SUPPORTED` with no sentence on
the owner's instruction, and the AOSP Settings path that reads it is quoted in
the file.
**State** NOT A JUGAAD

### J-45 — The permission asks: read, one question left
`MainActivity.kt:109-260` asks for `POST_NOTIFICATIONS` once per installation,
and only when announcements are configured and switched on; the comment records
why the framework's own `areNotificationsEnabled()` is not enough (a permission
request clears it). `PerAppScreens.kt:202-231` explains the usage-access route:
`PACKAGE_USAGE_STATS` is appop-gated, so the Settings screen is the only way to
grant it, and the file says so.
**The one question left** what the screens say when either is refused is not
read; if a refused permission leaves a switch that looks on and does nothing,
that is an entry.
**State** NOT A JUGAAD (open question recorded)

### J-46 — The native core: read, one real defect found
`tts_engine_core.cpp`, 3,643 lines. Read on 2026-12-23: the segmenter, the fold,
the smart-number tables, the script tables and every JNI entry point.
**What is sound** the JNI boundary checks `ExceptionCheck` after each call that
can raise, deletes its local refs, answers `nullptr` on OOM rather than guessing,
and the two limits it enforces (64 hint codes, a code of 1-7 bytes, skipped rather
than truncated) are decoded from AutoTTS's own `libcld2.so`, not invented. The
Unicode tables are generated rather than typed (`kUniLetter`, `kUniCurrency`,
`kUniJavaSpace`), and the one hand-written mapping is guarded by a
`static_assert` on `SpecialCasing`. `kMaxSpans = 128` is the binary's own
`mov w3, #0x80`.
**The one real defect** the smart-number keyword cache is built once and never
invalidated - see J-48.

### J-47 — The build's asset dependency: not a jugaad
`app/build.gradle.kts:692` (`espeakCoreZip`), `:715-725` (the merge-assets check),
`tools/ci/espeak.sh:104` (which hands the built data to `espeak-data.py`).
**Read 2026-12-23.** A clean clone cannot assemble an APK until the eSpeak data
exists, and the build says so at the merge-assets step with a message naming
`tools/ci/espeak.sh` - the script that exists, fetches eSpeak NG at one pinned
commit, builds it for the host (a cross build for Android cannot run eSpeak to
compile its own data) and hands the result to `espeak-data.py`. CI runs that chain
in all three jobs before Gradle. The check also refuses the retired whole-data
archives, which is the failure it was written for.
**The only untidy part** the failure arrives at merge-assets rather than at
configure time, so a clean clone discovers it late. That is a preference, not a
workaround, and moving it would put the message further from the files it names.
**State** NOT A JUGAAD

---

### J-50 — Harnesses that go stale without anything noticing
**Where** `tools/verify/` - 65 directories, each with a `run.sh`; 58 Kotlin files
in 47 of them, 19 C/C++ sources in 15 (20 in 16 counting headers), 42 Python
scripts, 16 Java files - and
every workflow in `.github/workflows/` at that ref (`build.yml`,
`piper-compat.yml`, `piper-emulators.yml`, `tts-latency.yml`, `tts-measure.yml`),
none of which compiles a harness - `piper-emulators.yml` is the one that installs
the NDK and builds the CLD2 and eSpeak inputs, and the only workflow that touches
`tools/verify` is `tts-latency.yml`, which installs APKs and runs
`am instrument` through `ttslatency/on-device.sh`. Paths read against
`instinct/integration` **b2e8614**.
**What it is** most of these harnesses do not test a copy of the code, they test
the code: `speakpipe/gen.py` lifts the speaking loop out of
`EasyVoiceTtsService.kt` and `Driver.kt` drives the lifted result;
`inappplayer/run.sh` lifts `InAppPlayer.kt` the same way. The lift is a pattern
match, so the day production code moves or changes shape the lift yields
something that no longer compiles - and nothing runs a harness until a person
wants its answer. The harness that was going to prove the change is then the
broken thing, and that person is already mid-change, which is the worst moment
to discover it.
**Three times, all found by hand**
- `tools/verify/inappplayer/run.sh:8-9` records the first itself: until
  2026-12-16 its default old ref was `HEAD`, "which stopped compiling the day
  HEAD had the held chunks too: a harness gone dark, found by the battery run".
- `tools/verify/speakpipe` on 2026-12-23: it stopped compiling when the
  speaking path moved; found only because the volume change needed it, and the
  repair was to `gen.py` (the lift no longer produced the function it drove).
- `tools/verify/inappplayer` again on 2026-12-23, in the tts-fast measurement
  run 51161529625: the driver assumed a non-null player that the production code
  had stopped promising.
Two of the three were found by the person who needed the harness, not by
anything watching the tree. That is the pattern, not the individual slips.
**The proposal** one job, `.github/workflows/harness-compile.yml`, running
`tools/ci/harness-compile.sh`. It answers one question - does the current tree
still build the harness that would test it - and nothing else:
1. For every `tools/verify/*/run.sh`, run it with `EV_COMPILE_ONLY=1` and stop
   after the compile step. Each `run.sh` gains three lines at that point
   (`[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0`), so the build recipe stays in
   the one place that already knows it - kotlinc for the 47 Kotlin harnesses,
   g++ for the 15 C/C++ ones, javac for the Java ones - and this job owns no
   second recipe that can drift on its own.
2. `python3 -m py_compile` over every `tools/verify/**/*.py`: the generators are
   half of each harness, and a syntax error there is the same rot.
3. No emulator, no scenario runs, no APK: the job never calls the slow thing it
   exists to protect. Finishing in minutes is the TARGET, not a measurement - the
   per-harness timeout is 900 s and the job's is 90 minutes, and several harnesses
   fetch jars and voices - so the first green run replaces that sentence with its
   own number. The trigger is every push that touches `app/`, `tools/verify/`,
   `tools/ci/`, `tools/bootstrap.sh` or `gradle/libs.versions.toml`, plus
   `workflow_dispatch`.
**Why on the push and not nightly** the rot is created by the commit that moves
the production code, so the red build has to land on that commit; a nightly run
would only say the tree has been broken for up to a day, and would still be
found by a person before it was read.
**Risk** low: nothing is executed, so a green job claims nothing about
behaviour - it says only that the harness compiles, which is exactly the claim
the three failures above would have caught. A harness whose default old ref no
longer exists (inappplayer's case) is caught too, because `run.sh` fails on the
`git show`.
**State** IN FLIGHT: the code is on `instinct/harness-compile-v4` (the gate, the
65 switches, and the harness fixes the first run found). Green on run 51199784522 and
51205148162, and the deliberate break proved it bites: one line of the app made the
job red with an annotation naming `tools/verify/speakpipe/run.sh`. The first harness
added after the gate existed, `smartnumber` (1972568f), arrived on integration without
the switch and the check caught it the day it merged - the gate's best possible first
day, and the reason it is structural rather than a rule people remember.

---

# Order of work, and what is done

**Done on this branch** (one commit each, CI still to prove them): J-09, J-10,
J-13, J-06/J-18, J-07, J-14, J-17. The dead layer (J-02, J-05) went to the
deprecations patch instead of being duplicated here, and J-03/J-04 wait on the
owner's answer to J-28.

**Next, in this order**

1. **J-48** (the smart-number cache) - a defect found while reading the native
   core, and the only one in this file that can make a language read wrongly
   after a settings change. Fix: invalidate the cache in `setLanguageHints`.
   Harness: `tools/verify/segmenter/run.sh`, which already drives the keyword
   table.
2. **The device queue, designs first**: J-22 and J-23 together (one harness run
   proves both), then J-20 (the keep-alive's ten wake-ups a second), then J-24,
   then J-21, and J-25 last - reflection is the one where leaving it is
   defensible.
3. **J-08** on the same queue, with the two-device test its entry names.
4. **J-11 and J-12** only after their proposals are agreed, with the persist
   harness and a restart test.
5. **The owner decisions** (J-01, J-28 to J-32) before anything in C is touched.

Nothing in this list is merged without the owner's go-ahead, and no item is
marked FIXED here until the harness or the device run named in it has been
recorded in the same commit.

## What can be verified from here

This workspace has no Android SDK, no Gradle wrapper and no network for Gradle
(Java 11 only), so a fix cannot be compiled here. Each fix commit therefore says
what was checked by reading and what the CI job has to prove: the compile step,
lint (with `warningsAsErrors`), `tools/check/minsdk-api.sh` and whichever harness
the entry names. Nothing is called verified until that job is green on the
commit.

One harness measures the path beside the one under test: `tools/verify/speakpipe`'s
fake engine plays every chunk through the player and its fake callback discards the
bytes, so it does not exercise `writeToCallback` at all.
