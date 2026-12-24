# Jugaad inventory

The owner's instruction (2026-12-23): the whole application has too many jugaad
patterns, they must be integrated properly, and the list is to be kept.

This file is that list. It is written against `instinct/integration` at
**d2c87423** and every entry names the file and line where the workaround is, so
an entry can be checked without trusting this document.

**HOW TO READ A `Where` LINE (audit, 2026-12-23).** The line numbers were taken at
`d2c87423`, and about forty commits of fixes have landed since: they have DRIFTED,
and the audit found that most of them no longer land on the code the entry names.
So the symbol is the address and the number is only a hint. The entries whose
pointers were re-checked and moved are J-06, J-09, J-11, J-12, J-14, J-15, J-20,
J-21, J-22, J-23, J-24, J-25 and J-27; the rest keep their `d2c87423` numbers and
should be re-pointed the next time anyone opens them. An entry whose claim is
checked should be checked by the symbol it names, not by trusting the number.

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
| A | 21 | J-01 … J-18 (J-04 removed), J-49 (the update-path harness), J-50 (the harness-compile job), J-52 (Google's engine or none), J-58 (the copied lift) |
| B | 10 | J-19 … J-27, J-48 and J-51 (J-26 removed 2026-12-23: the empty player; J-27 and J-48 are the platform trick and the native cache; all of B needs a device or a harness run) |
| C | 5 | J-28 … J-32 |
| D | 11 | J-33 … J-41, J-53, J-54 (both read to a verdict: deliberate, with the reason) |
| E | 5 | J-42 … J-47 (J-46 removed), each now read to a verdict; J-43 is the only one still a lead |
| (unassigned) | 9 | J-55, J-56, J-57 - added on integration without a class; each entry says what it needs (J-56 needs a device); J-59 - the dead-code remainder, no class yet; J-60 - the foreground start, needs a device measurement; J-61 - recorded voice features, gated; J-63 - per-language speed and pitch; J-64 - the 16 kHz callback start; J-65 - the JDK floor and the lifted line (DONE) |

## Where every entry stands, 2026-12-23

| state | count | entries |
|---|---|---|
| **FIXED** (patch on the branch, CI to prove) | 26 | J-02, J-03, J-05, J-06, J-07, J-09, J-10, J-11, J-13, J-14, J-17, J-18, J-21, J-22, J-23, J-24, J-28, J-31, J-42, J-48, J-49, J-51, J-52, J-62, J-65 (DONE), and the empty player (J-26, removed) |
| **PARTLY FIXED** (the duplication is gone, the branches stay) | 1 | J-29 |
| **PROPOSAL** (design in this file, not code) | 2 | J-50, J-58 |
| **NEEDS OWNER** | 1 | J-01 (the signing key) |
| **OPEN, class B** (needs a device or a harness run) | 2 | J-08, J-16 |
| **LEFT ALONE** (deliberate, with the reason) | 1 | J-15 |
| **NOT A JUGAAD** (recorded so it is not "tidied") | 21 | J-12 (the union is the mechanism), J-19 (the deprecated read is the cheap one), J-25, J-26, J-27, J-30, J-32, J-33 … J-41, J-44, J-45, J-47, J-53 (the unavailable mark), J-54 (two sources of truth) |
| **GONE** (the code it described was removed on integration) | 1 | J-20 (the keep-alive trickle) |
| **LEAD** | 1 | J-43 (per-app routing) |
| **OPEN** (found, recorded, deliberately not worked yet) | 8 | J-55 (a derived name shown as the engine's), J-56 (G2), J-57 (the stub's silent mode), J-59 (reachable-but-pointless code, a reading job), J-60 (the foreground start, half done), J-61 (recorded voice features, gated on a staleness proof), J-63 (per-language speed and pitch), J-64 (the 16 kHz callback start) |
| **total** | **62** | every entry in this file is in exactly one row above |

**The whole list was audited on 2026-12-23**, entry by entry, against the code:
every claim (file and line, mechanism, consequence, class, verdict) re-read rather
than trusted. An entry that was wrong says so, in its own entry, with what was
wrong and why; an entry that was right was left alone, so the absence of a note is
the record that it was checked and held. About thirty `Where` lines had drifted
onto code that had moved - some onto a comment, some onto a neighbouring function,
two onto a loop that no longer exists - and were re-pointed in three passes. The
audit also turned up three defects that were not in the entries at all: one in the
app (J-45), one in a code comment (J-10), one in `CLAUDE.md` contradicting a fix
already made (J-03). J-43 is still a lead, and the device items are still device
items.

**Two entries were removed at the owner's instruction on 2026-12-23**, and their
numbers are retired rather than reused: **J-04** (`lastLoadedVoiceName` dead on
purpose) - the code is already gone from the tree, so there was nothing left to
delete; and **J-46** (a reading of the native core) - its one real defect was J-48,
which is fixed, so no work was outstanding. Nothing was renumbered, and the 48
above are the whole list.

---

# A. Real workarounds, fix without a device run

### J-01 — The release signing key is committed, and the repository is public
**Where** `.github/workflows/build.yml:254` and `:989` (the whole keystore as a
base64 literal, decoded into `easyvoice-release.keystore`), `:303/305`,
`:320/322`, `:375/377`, `:1011/1013` (`KEYSTORE_PASSWORD` and `KEY_PASSWORD` as
literals), `app/build.gradle.kts:231-233`, `sender/build.gradle.kts:30-32` (the
same passwords as the env fallback), `CLAUDE.md:3262` (the alias and both
passwords in prose), `tools/ci/zopfli-apks.sh:32` (the same two defaults).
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
**AUDIT CORRECTION (2026-12-23)** the entry's state was wrong, not its claim. The
five functions are GONE from this branch: `persistEngines`, `persistVoiceList`,
`persistModeLangs`, `persistMode` and `persistFlags` have no definition and no
caller left (`grep` over `LangStore.kt` finds neither). Patch `945278a1` has landed
on the integration branch since this entry was written, so "IN FLIGHT" described a
state that no longer existed.
**State** FIXED (landed with `945278a1` on this branch; the audit found the state
stale, not the claim).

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
**How it is fixed (2026-12-23)** the field and its one assignment in
`initFinished` are gone. The comment where it stood now records what it was —
AutoTTS's instance field `h`, moved into the companion by the port, written once
and read by nobody — so the place still says why it is empty. The restore harness,
which lifts `initFinished` verbatim, still compiles and passes every scenario
(`tools/verify/restore/run.sh`), which is the proof that nothing read it: the
lifted code is the walk itself. Its own stub no longer declares the field either,
so the harness cannot keep a vestige the app has dropped.
**And the document that said to keep it was corrected with it (audit, 2026-12-23).**
`CLAUDE.md` carried a section headed "`googleEngineIndex` STAYS ... **Do NOT remove
it**" from the owner's 2026-11-25 answer, so after this fix the specification and
the code disagreed: one said the field must stay, the other had deleted it. The
section now says it was removed on 2026-12-23 and why the newer instruction
outranks the older one, and it keeps what that section was actually evidence for -
that the field was never the after-update cause, that AutoTTS never read its own,
and that the after-update fix is the recall order. Its evidence was kept and its
verdict was moved; a reader who opens it now gets both.
**State** FIXED on this branch, 2026-12-23.

*J-04 was removed at the owner's instruction on 2026-12-23; see the note under
the state table at the top of this file.*

### J-05 — A no-op `onTaskRemoved` override
**Where** `EasyVoiceTtsService.kt:925`
**The workaround** `override fun onTaskRemoved(rootIntent: Intent?) { super.onTaskRemoved(rootIntent) }`
— an override whose whole body is the call it overrides.
**Why it is there** AutoTTS has the same override, and `AUTOTTS_MAP.md` records
"both just call super".
**If it is fixed** delete the line and the documents that describe it
(`CLAUDE.md:7245` and `:9790`, `docs/AUTOTTS_MAP.md:263`), in the same commit.
**Risk** none: the framework's default is the same call.
**AUDIT CORRECTION (2026-12-23)** the state was stale. `onTaskRemoved` has no
override left in the service (`grep` finds none), and `docs/AUTOTTS_MAP.md` now
records it as "ours did the same and is gone (2026-12-23, it did nothing)". So the
deletion landed on this branch rather than waiting on another one.
**State** FIXED (landed with `945278a1` on this branch).

### J-06 — The engine list is stored as numbered keys with an `"end"` sentinel
**Where** `LangStore.kt:1441` (`putEngines`), read back by `LangStore.storedList`
at `EngineFinder.kt:839` and `EasyVoiceTtsService.kt:3942`
**The workaround** `engine_0`, `engine_1`, … and `engine_<n> = "end"`, parsed by a
loop that stops on a missing key or on the literal `"end"`. The voice list does
the same with an empty string (`putVoiceList`, `:1478-1481`).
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
**Where** `LangStore.kt:1409` (`deleteAppSetup`), with `APP_KEY_SHAPES` at
`:1397` and `appSetupKeys` at `:1406`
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
**Where** `EngineFinder.kt:627` (`GOOGLE_NAMESPACE = "com.google."`), used by
`pickBuiltIn` at `:651-655` - and the identity question is now one of THREE the
engine area asks (see below)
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
**THE ENTRY IS NOW THREE AXES, NOT ONE (2026-12-23, after the engine area moved).**
"What engine is Google's" turned out to be three separate questions, each with its
own mechanism, and only the first is what this entry was written about:
1. **IDENTITY** - which installed engine is Google's: the package prefix here, with
   A1's signer check still parked on his phone. **Modelled, not measured**: the
   signer question is what the phone settles; the prefix itself is harness-measured
   (`tools/verify/googlepick`).
2. **VISIBILITY** - whether the framework itself can see and bind that engine at
   all: AOSP's `TtsEngines` asks with `MATCH_DEFAULT_ONLY`, so an engine whose TTS
   filter has no `CATEGORY_DEFAULT` is found by this app and by nothing in
   `TextToSpeech`. The app now asks the framework's own question
   (`frameworkVisible`, `EngineFinder.kt:236-249`) and marks such an engine
   unavailable with its own sentence (J-53). **Modelled, not measured**: whether a
   real phone drops a disabled engine from our `MATCH_ALL` query is the device case
   named in J-52.
3. **BINDING** - which engine the platform actually connects a client to:
   `boundEngineOf`'s reflection (J-25), whose answer now also produces the second
   unavailable reason (J-53). **Harness-measured in isolation**
   (`tools/verify/voicenow`, `restore`); the phone run is still owed.
So this entry's prefix is the identity answer and nothing more; the other two axes
have their own entries and their own evidence, and the three together are what the
proposal in `docs/google-engine.md` is about.
**The area as a whole** is read and proposed in `docs/google-engine.md`
(2026-12-23): what mode 3 means today, the five states Google's engine can be in,
what is load-bearing, and this entry's change as acquisition item A1 of that
proposal. **The owner then decided the area's direction (11:05)**: every phone has
Google's TTS, so nothing special should be built for its absence - fetch it properly
and run with it - which rejects the fallback design the proposal had sketched and
leaves acquisition (A1, A2, A3 in that file) as the work.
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
**State** FIXED in this branch (`EngineFinder.kt:529-534` - the catch that now
logs, `AppUpdatedReceiver.kt:24`).
What was checked by reading: the `try` bodies, the answers they keep and the
early `return`s are untouched, so the only difference is a log line on a path
that previously produced none. CI's compile and lint are the gate; there is no
harness for "a failure is logged".

### J-10 — A corrupt service-account key reads as "no key"
**Where** `SenderActivity.kt:87-107` (`KeyFile.load`)
**The workaround** `catch (_: Exception) { null }` around both the imported file
and the bundled asset, so a key that exists but cannot be parsed shows the same
screen as a phone with no key at all.
**Why it is there** the screen must render whatever happens.
**If it is fixed** return a result that says *why* (absent / unreadable /
not a service account) and show it, as the import path already does
(`:154-164`, the import path).
**Related** the bundled fallback (`bundled`, `:109`) has no producer in this tree:
no step in `.github/workflows/build.yml` writes `sender/src/main/assets/service-account.json`,
and the release notes say the key "is not in it". So the fallback is dead code
that reads as a feature — left in place for now, because the workflows are the
owner's to change while the key question is open (J-01).
**AUDIT FINDING (2026-12-23) — the code comment said the opposite, and was wrong.**
The comment above `bundled` said the asset was "written there by CI from the
repository's secret", which no build in this tree does: checked across
`.github/workflows/` (all five files), every `*.kts`, and `tools/`, and
`sender/src/main/assets/` does not exist at all. Because a comment here is the
specification, it now says what is true: no build writes the file, so the branch
answers absent today, and it stays because the reader is right either way and an
imported key still wins over it. Comment only; no behaviour changed.
**Risk** low.
**State** FIXED in this branch: `KeyFile.load` now answers one of `Loaded.Key`,
`Loaded.Absent` or `Loaded.Unreadable(why)`, the screen shows the third with the
reason and keeps the Import button beside it, and `key_unreadable` is a new
string. Behaviour for a good key and for no key is unchanged; the only new
sentence is the one a corrupt key never had. Checked by reading the three
callers (`:144`, `:158`, `:193`); CI's compile and lint are the gate.

### J-11 — `hasEngineForLang` re-implements `LangStore.engineFor`
**Where** `EasyVoiceTtsService.kt:3932` (`hasEngineForLang`)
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
**Where** `EngineFinder.kt:836` (`previousEngines`)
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
**The union did not grow when the engine area did (2026-12-23).** `previousEngines`
(`EngineFinder.kt:1009-1014`) still reads exactly these three sources, while the
file now holds two more ways of asking about engines - the framework's
`MATCH_DEFAULT_ONLY` visibility answer and its `getEngines()` list (J-54). Neither is
in this union, and neither should be: they answer "can the framework see it" and
"what does the framework list", not "which engines has this app seen", which is the
only question a scan's memory can answer. Written down because a reader who finds
four engine sources in one file will otherwise assume the union is one of them.
**The area as a whole** is read and proposed in `docs/google-engine.md`
(2026-12-23); this union is one of the things it says must not be merged.
**State** NOT A JUGAAD (2026-12-23; the union is the mechanism, now stated at the
function and pinned by a harness).

### J-13 — `PiperVoices.ENGINE` is a hand-typed package name
**Where** `PiperVoices.kt:66` (`ENGINE`), the literal it replaced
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
**Where** `EasyVoiceTtsService.kt:6602` (`HINT_TARGET_NANOS`), used at `:4455`
(`createHintSession`)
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
**Where** `EasyVoiceTtsService.kt:3913` (`initIsoMaps`)
**The workaround** if `setIsoMap` throws, the flag stays false and the map is
pushed again on the next `onSynthesizeText`; the log line says "will retry".
**Why it is there** it is strictly better than the defect it replaced (the flag
used to be set before the work, so one failure left the native side empty for the
life of the process — the comment at `:3886-3912` records that).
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
**Where** `AdvancedScreen.kt:70-92`
**The workaround** `@SuppressLint("PrivateResource")` plus
`androidx.compose.ui.R.string.state_on/state_off`, so Compose emits
`STATE_DESCRIPTION` (which Samsung's TalkBack speaks) instead of
`CONTENT_CHANGE_TYPE_CHECKED` (which it drops).
**Why it is there** the alternative is hand-typing "On"/"Off" in every language,
which the comment above it rejects on principle. If a future Compose drops the
resource the build fails to compile, so the suppression cannot fail quietly on a
phone.
**If it is fixed** the proper route is a state description of the app's own
(`Modifier.semantics { stateDescription = ... }`) with the app's own translated
strings — the same event, no private resource. It costs two strings per language.
**Risk** low-medium: it is the announcement every switch in the app makes.
**State** OPEN, and it needs a device: whether the announcement changed is not
something a harness can hear, so it goes with J-08 on the list of items that wait
for a phone in hand.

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
release steps (`build.yml:302`, `:319`), so nothing that ships today changes.
**The instruction the build publishes** (review, 2026-12-23): BUILD-INFO.txt in
the source archive tells a reader to run `./gradlew assembleRelease -PevAbiSplit`,
which now fails on the missing variable - so it carries the number itself
(`EV_BUILD_NUMBER=<run number> ./gradlew assembleRelease -PevAbiSplit`, with the
reason), and `tools/ci/gradle-retry.sh`'s own usage line says the same. Those are
the only two places that give that command; the older `assembleRelease
-PevAbiSplit` lines in CLAUDE.md are records of builds that already happened, not
instructions.

### J-18 — A `while (true)` walk over preference keys
**Where** was `EngineFinder.kt:800-810`; the reader is now `:836-841`
(`previousEngines` calling `LangStore.storedList`)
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
**Where** `.github/workflows/update-bind.yml` on `instinct/update-bind` - NOT in
this branch's tree, which carries only `build.yml` and the four measurement
workflows - the `old_ref` input and the ref fallback beside it.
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
**If it is fixed** the default is `34da4eba` - `bb8bda9f`'s own parent, where
`bb8bda9f` is the recall fix this harness exists to demonstrate - and a descendant of
the package rename `15452308`, so it is the same `applicationId`; it also carries the
tooling, and its build predates `tools/ci/espeak.sh`, so that step is skipped for the
old tree rather than failing on a script that did not exist. Anything older than the
package rename can never serve. The job also refuses to continue unless both APKs report the same
`applicationId`, read out of the APKs with `aapt2` rather than from the gradle files -
the same-commit guard added with the push trigger would not have caught this, because
these were different commits.
**AUDIT CORRECTION (2026-12-23) - the default this entry named was superseded, and
the file is not on this branch.** It said the default was `e807f04d` (the build from
run #1145). Review found that `e807f04d` already contains the fix - `bb8bda9f` is an
ancestor of it - so an update from that build could only have shown that two
already-fixed builds leave the engines bound; the default moved to `bb8bda9f^`. The
workflow itself lives on `instinct/update-bind`, so the Where line now says so: this
branch has `build.yml` and the four measurement workflows, and a reader looking for
`update-bind.yml` here would not find it.
**Risk** low: the workflow publishes nothing, holds `contents: read`, and both builds
are debug-signed.
**State** FIXED on `instinct/update-bind`, 2026-12-23.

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
**AUDIT CORRECTION (2026-12-23) — the verdict in the code is the opposite of this
entry's plan, and the code's reasoning is the better one.** The branch did not
thread the locale: it kept the deprecated read and wrote down why
(`EasyVoiceTtsService.kt:1205`, "IT STAYS DEPRECATED ON PURPOSE"). The replacement,
`getVoice().getLocale()`, is not the same read — it marshals `getVoices` (about 470
voices on Google TTS) on the load path right after `setLanguage`, which is exactly
the marshal the 2026-12-17 commit cleared so that logging would stop slowing
language switching; and it answers null when the params name no voice, which sends
the caller into `voiceNow()` and two more marshals. `getLanguage()`'s body is "No
service call", so it costs nothing. So the entry's "thread the locale from the call
site" would have re-introduced a marshal on the path it was meant to speed up.
**THE OWNER REJECTED THAT RESTING PLACE (2026-12-23), and the measurement he asked
for was taken.** His words: the old thing must have some solution; the new thing
arrives because the old one does not work properly, and it comes with a further
improvement. So "the new call is slower" is not an answer; the way to use the new
API *and* remove the cost is. Two ways were built and measured on the real load path
(`tools/verify/voicenow/run.sh`, which now counts the deprecated read as well):
1. **The app keeps the value it set** (the entry's original plan, done properly):
   `loadSucceeded` records the params' locale, `paramsLocaleNow()` and its
   `@Suppress` are deleted, nothing is asked. Measured: **getLanguage reads 1.0 ->
   0.0 per switch, binder calls 4.0 -> 4.0, marshals 1.0 -> 1.0** on the two
   headline switches - free - **but 18,498 of 400,000 engine scenarios differ**, the
   new code asking MORE in each (28 calls against 32 in the first one), and the
   harness fails on that. The reason is a fact of the framework, read in AOSP: after
   `setLanguage(loc)` the params hold the locale of the **default voice the engine
   chose** (TextToSpeech.java:1626-1655), not the requested locale - the language is
   exact, the country and variant are the voice's - and the comparison that decides
   whether a `setLanguage` is needed reads all three. The record is exact for
   `setVoice` (the app passes the voice) and language-only for `setLanguage`, so in
   the corner where the engine's default voice for a locale carries a different
   country or variant, the record answers "same" where the params say "different" -
   and skipping that `setLanguage` can leave a different voice speaking. That is a
   behaviour change on the speaking path with no device to prove it, so it is not
   shipped.
2. **`getVoice().getLocale()`** (the new API, as written): one more `getVoices`
   marshal per switch - the number the entry above already records.
**So the deprecated call stays, and this is what is left that would genuinely remove
it** - a real design change, not a substitute call: `setLanguage` is itself the
expensive step (AOSP's own body does `isLanguageAvailable`, `getDefaultVoiceNameFor`,
`loadVoice` **and a `getVoices` marshal** to read the chosen voice's locale -
TextToSpeech.java:1626). Ask for the default voice's NAME instead
(`getDefaultVoiceNameFor`, one binder call, no marshal), take the voice object from
the scan's own memory (`EngineFinder.knownVoice`, free), and call `setVoice(v)`,
whose params the app then knows exactly. That is two binder calls and no marshal
where today's path is four and one - cheaper than the deprecated read's path, not
merely equal - and it removes `getLanguage()` completely. It rewrites the
language-selection step of the speaking path, so it needs the device run J-19's
neighbours need before it can be trusted.
**AUDIT CORRECTION (2026-12-23, evening) - THE PROPOSAL ABOVE CANNOT BE BUILT, and it is
withdrawn.** `getDefaultVoiceNameFor` is not a client API: it exists on `ITextToSpeechService`
(what `TextToSpeech` calls at 1609, 1838 and 2303) and on `TextToSpeechService` (the engine's
side, AOSP `TextToSpeechService.java:1478`), and it is on neither `TextToSpeech` nor any other
public client class. `getDefaultVoice()` answers only for the engine's default language, and
`getVoices()` returns a set with no marker saying which voice is the default for a locale. So
"the engine's default voice for this locale" is expressible from a client **only** as
`setLanguage`, and the two-binder-call version above would need reflection into a private
binder to exist at all - which is the opposite of the rule this file is audited against. The
five `setLanguage` calls in the speaking path are therefore not a roundabout; they are the
documented API for that exact request. What remains open is a product decision, not a
workaround: keep asking the engine for its default, or stop asking and let the app choose from
the scan's own data (installed, not network-required, highest quality, then lowest latency) and
call `setVoice` - which deletes code, and changes which voice speaks for every language left on
default, which for a blind user is audible. That choice is the owner's.
**State** NOT A JUGAAD TODAY, and the reason is now measured rather than asserted:
the deprecated read is the only zero-cost exact read of a client's params the
platform offers, `tools/verify/voicenow/run.sh` counts it (1.0 per switch, and the
run fails on any increase in marshals), and the design change that would remove it
is written above with its numbers. **OPEN for that design**, on a device.

### J-20 — The keep-alive loop polls every 100 ms
**Where** was `EasyVoiceTtsService.kt:6420-6436` (the loop), with the policy at
`:6403-6419` - **and the loop is gone from integration (2026-12-23)**
**The workaround** with "Keep alive" on, a loop fed 32 bytes of silence and then
`synchronized(syncLock) { syncLock.wait(100) }`, waking ten times a second for as
long as the utterance lasted. The comment beside it was AutoTTS's behaviour, byte
for byte.
**Why it was there** the callback needed a steady trickle to stay open, and AutoTTS
polls.
**The design was written, then checked against the code and the docs, and it is
rejected (2026-12-23).** All four of its items assumed the wait is a "how long is
safe to go unfed" question. It is not: it is what stops a spin.
1. **The 100 ms was not the trickle's pace.** `audioAvailable` hands the block to
   AOSP's `SynthesisPlaybackQueueItem.put`, which **blocks** on `mNotFull` once
   500 ms of audio is unconsumed, so backpressure arrives as a blocking call and
   never as an error code. 32 bytes is 1 ms of 16 kHz 16-bit mono audio; without
   the wait the loop would poke about a thousand times a second to keep half a
   second of silence queued. CLAUDE.md records this under "The keep-alive
   `wait(100)`".
2. **It added no latency.** The loop was inside `synchronized(syncLock)` and every
   stop path sets `isStopped` and `notifyAll()`s on that lock, so a stop woke it at
   once instead of after the rest of the 100 ms.
3. **Item 4 rested on a wrong reading of the API.** `audioAvailable` answers
   non-`SUCCESS` only when the utterance is detached or finished; a full queue
   blocks inside `put`. So non-`SUCCESS` is "gone", and ending the loop there was
   correct.
**THE LOOP ITSELF HAS SINCE GONE, and that is a better answer than any of the
above** (integration, 2026-12-23, the buffer work: "nothing is polled, paced or
delayed. One fewer thread waking ten times a second for the length of every
utterance, no queue of silence in front of the first word"). The keep-alive now
starts the callback and lets the engine's own audio keep it open, with the buffer
at the smallest size a supported platform accepts. So this entry's subject no
longer exists in the tree: there is no trickle to pace, no wait to justify, and no
thread to wake. **A reader of this entry should not restore the loop** - the
reasoning above explains why the old shape was defensible, not why it should come
back.
**State** GONE (integration, 2026-12-23, by the buffer work). This branch's earlier
"NOT A JUGAAD" verdict described the loop's own comment, and the audit re-pointed
its Where line; both are superseded by the removal, which is recorded here rather
than left as a design for a loop that no longer exists.

### J-21 — A 30 s watchdog gives up on an engine's init
**Where** `EasyVoiceTtsService.kt:2792` (the restore watchdog)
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
**Where** `EngineFinder.kt:1167` (`applyRead`), `:1157` (`retryOrFail`)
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
**Where** `EngineFinder.kt:870` (`ScanYield(...)`), `ScanYield.kt:107` (`budgetFor`)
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
**Where** `EasyVoiceTtsService.kt:7249` (`foregroundAppPackage`)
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
   (`EasyVoiceTtsService.kt:4605`, the per-app voice of an utterance) and the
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
**Where** `EngineFinder.kt:591` (`boundEngineOf`), `:581` (`currentEngineField`)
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
   All nine ask the same thing — "is this client bound to the engine I asked
   for?" (nine sites in the service: `:1611`, `:1654`, `:1699`, `:2346`, `:2593`,
   `:3005`, `:3573`, `:5966`, `:6242`). A fallback to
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
**The reflection now has a user-facing consumer, and that changes what it is for
(2026-12-23).** One of its nine call sites (`EasyVoiceTtsService.kt:1563`) turns a
wrong answer into the second unavailable reason - "the platform will not connect to
it, it bound us to X instead" - which the voice list shows as a sentence (J-53). So
the reflection is no longer only an internal guard: if it degrades to "the engine we
asked for", the user is told nothing and the engine looks fine. That raises the
stakes of the phone run rather than changing the reasoning, and it is why the entry
keeps the reflection rather than trading it for a cheaper guess.
**The area as a whole** is read and proposed in `docs/google-engine.md`
(2026-12-23); the reflection is one of the things it says must not be removed.
**State** NOT A JUGAAD (2026-12-23; both cheaper routes are rejected with the call
sites that rule them out, and the reflection keeps its comment).

### J-26 — "Screen reader on the phone" keeps an empty AudioTrack playing
**Where** `PhoneSpeakerRoute.kt:40-75` and `:120-190`, and the empty player
itself at `:331-355` (`startKeeper`)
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
**Removed 2026-12-23** on the owner's word (*"the empty one -- remove that as well. There is no
need for it"*), after reading AudioDeviceBroker's own source: an idle client's request is honoured
at once and re-checked after 6 s, and `isActive()` is `privileged || recording || playing`, so the
track never bought more than the 6 s grace. The route now holds while we speak. **Device check
owed**: speaker with no headset, and headset when one is connected; if the route misbehaves there,
the entry reopens with that reason at the line. invariants.sh #36 now fails if an AudioTrack comes
back into the file.
**State** REMOVED (2026-12-23); the reason is written at the line in `PhoneSpeakerRoute.kt`.

### J-27 — The Test sentence is read through a hidden activity intent
**Where** `VoiceRows.kt:274-300` (the reasoning) and `:327-334` (`intentFor`),
`VoiceSetupActivity.kt:62-69`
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
the native core, in the read that was J-46 before it was removed).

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
**Where** `EasyVoiceTtsService.kt:382` (J-03), `:925` (J-05), and
the discarded `LangStore.engineFor` call on the dead `onDone` path
(`AUTOTTS_MAP.md`, "AutoTTS code that must NEVER be ported")
**The question** these cost nothing at runtime and removing them makes the code
say what it does. Removing them is a divergence from AutoTTS in form only, never
in behaviour, so the parity rule does not really apply — but the rule as written
does not distinguish form from behaviour.
**Recommendation** treat "dead in AutoTTS, dead here" as removable, and amend
INVARIANTS #13 to say so: parity governs behaviour, not vestiges. That single
amendment unlocks J-03, J-05 and the rest of the dead layer.
**How it is fixed (2026-12-23)** `docs/INVARIANTS.md` #13 now says it in those
words: **parity governs BEHAVIOUR, not vestiges**, with the test that decides it
(no reader, no answer changed, no ordering, no log line) and what it does not
license (anything on #13's own list, anything that changes a timing or an order,
and anything whose death is itself the documented decision). J-03 was the first
item removed under it, in the patch before this one. The amendment's first draft
carved out one exception, `lastLoadedVoiceName` (then J-04), as dead ON PURPOSE;
the audit of 2026-12-23 found the field had already gone with the dead-code
removals, so that carve-out was withdrawn rather than left naming something that
no longer exists, and the entry itself has since been removed at the owner's
instruction.
**The amendment also had to correct a contradiction it found** two of the spec
documents still described the smart-number keyword cache as deliberately cached for
the life of the process (#13's own list, and `CLAUDE.md`'s paragraph on it), which
stopped being true when J-48 keyed it on the hint list. Both now say it is a
deliberate departure, why AutoTTS's behaviour was a defect, and where the rule is
recorded. That is the same rule as every other entry here: when behaviour moves,
the document that describes it moves with it.
**State** FIXED on this branch, 2026-12-23 (the rule amended; J-03 and J-05
applied under it).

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
**What is fixed, and what is not (2026-12-23)** the owner authorised it and the
harness now exists (`tools/verify/modegold`), so the part that is a *duplication*
is done: two rules that were written out at six call sites are one function each.
1. **`dualLoadLang(typeCode)`** — the dual-mode language a chunk loads by its type
   code — was copied at three places (the prefetch, the queue-ahead, and onDone's
   own advance), two of them with a comment saying "the same three branches".
2. **`effectiveLangOf(chunk)`** — the language a chunk is spoken in — was copied at
   four places (the app-voice pass, the queue-ahead handover and the two speakChunk
   paths), one of them with the comment "The language is the one speakChunk speaks
   it as".
Six copies of two rules is exactly the "five places to change for one behaviour
change" this entry names, and a drift in either loads the wrong language before the
chunk that needs it.
**What is deliberately NOT done** the five mode *branches* themselves are not
merged. They differ in ways that are behaviour, not shape: dual never runs the
detector, mixed and multilingual treat a locale span differently, and Google mode
forces the built-in engine. `modeInt` is read at nineteen places in
`onSynthesizeText` and the functions it calls, each asking a different question of
the same mode; merging them is a rewrite of the speaking path, and the harness
proves the *decisions* around it, not the speak path itself. Doing it in the same
patch as the extractions would have made one unreviewable change out of a provable
one and an unprovable one.
**Evidence, run rather than argued** `tools/verify/modegold` grew the two functions
and two columns (`dualLoad=`, `spoken=`), and the corpus grew the cases that make
them bite: two texts with the "specific language" mode ints, which is what produces
type 3 and 4 chunks (36 each in the golden, 576 lines over 20 texts). Then:
  `run.sh a838c1e8` — the tree BEFORE the extraction — against the new golden:
      **PASS, 576 lines unchanged**. That is the proof the six copies and the two
      functions answer identically, chunk for chunk and mode for mode.
  `run.sh` (the working tree): PASS, 576 lines unchanged.
  `EV_NEG=dualmap` (the number branch of the dual mapping drifts to the language's
      own): FAIL, naming `19 dual mode=0 type=3 … text=204`.
**State** PARTLY FIXED on this branch, 2026-12-23: the duplicated rules are one
function each and the golden guards them; the five branches stay, for the reason
above, and merging them is its own change with its own harness work.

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
**State at the time** NEEDS OWNER, blocked on the keystore question, because the
change is all build files. (Superseded by the section below; the state at the end
of the entry is the one that holds.)
**What the owner's answer changes, and what it does not (2026-12-23)** he has
unblocked the item ("if it can be done properly, fine") but explicitly set the
signing aside, so the scope is now the two duplications that are NOT signing:
1. **lint**: `sender/build.gradle.kts` carries `warningsAsErrors`, `abortOnError`
   and a `disable` list for the three version-currency checks
   (`GradleDependency`, `NewerVersionAvailable`, `AndroidGradlePluginVersion`);
   `app/build.gradle.kts` carries only the first two. So the module that will nag
   on an upstream release is the one that does NOT have the list — the fix belongs
   in both, from one place.
2. **theme**: `sender/src/main/res/values/themes.xml` and the app's `styles.xml`
   define the same theme twice.
Both are Gradle/resource changes that cannot be run here: this box has no Gradle
and no Android SDK, so an edit would be unverified by construction, and the
integrator's CI is the only thing that could tell a working convention-plugin or
`subprojects { }` block from one that silently stops linting a module. Shipping
that unverified is exactly the class of change this inventory exists to stop.
**What is fixed (2026-12-23)** the two non-signing duplications are dealt with, and
the signing one stays frozen with J-01.
1. **lint parity**: `app/build.gradle.kts` now carries the same `disable` list
   `sender/build.gradle.kts` had (`GradleDependency`, `NewerVersionAvailable`,
   `AndroidGradlePluginVersion`), with the reason stated once and the sentence that
   the two copies must stay identical until there is a convention plugin or a root
   `subprojects { }` block. Before this, the module WITHOUT the list was the app,
   which is the module linted most.
2. **the theme is not a duplicate**: `Theme.Sender` and the app's `AppTheme` share
   the one job and the framework parent, and differ in the background colour and in
   the app's status/navigation bar attributes. Resources do not cross modules, so
   "sharing" five lines would mean a resources-only library module; the sender's
   theme now says what is shared (the reasoning), what deliberately is not (the
   attributes), and that a change to the parent belongs in both.
**What the gate must show for this to count** the CI job runs `lintDebug` for both
modules in one task (`.github/workflows/build.yml`, the `gradle-retry.sh lintDebug`
step) and prints both reports on failure. So: the step must still run, both modules
must be in its output, and the run must be GREEN with the app's lint still
`warningsAsErrors`. If the app module stops being linted, that shows as the task no
longer covering it; if the added list is wrong, the run is red with the app's
report. Either way the gate decides, which is why this could be written without a
Gradle here.
**State** FIXED on this branch, 2026-12-23, subject to that CI run: the lint list is
in both modules, the theme says why it is two files, and the signing duplication is
untouched and still frozen with J-01.

### J-32 — The license and signature carve-out
**Where** `AUTOTTS_MAP.md`, "not ported — licence and signature checks"
**The question** AutoTTS's `c3.l0` license gate and its signature checks are
deliberately not ported. The one thing here that existed only for that gate -
AutoTTS's `h` feeding it - had a vestige in this tree, `googleEngineIndex`, which
was removed as J-03 on 2026-12-23; the carve-out itself is untouched and stays.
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
**State** NOT A JUGAAD (2026-12-23): `Locale.of` exists only on Android 16+, and `Locale.Builder` rejects the three-letter country codes engines actually send, so the deprecated constructor is the only call that works below API 36. Verified by `tools/verify/toiso3`.

### J-34 — The `PackageManager` int-flags overloads (they are not deprecated)
**Where** `PerAppScreens.kt:139` (`queryIntentActivities(intent, 0)`), `:156`
(`getApplicationInfo(pkg, 0)`), `EngineFinder.kt:1016` (`isInstalled`),
`ConfigurationScreen.kt:241` (`resolveActivity(intent, 0)`),
`EasyVoiceTtsService.kt:3060` (`resolveService(intent, 0)`)
**What it was** the entry read the int-flags calls as deprecated-at-33 and kept a
guarded branch to the `ResolveInfoFlags`/`ApplicationInfoFlags` forms above Android
13, with two `@Suppress("DEPRECATION")` on the int calls below it.
**THE ENTRY WAS WRONG, AND SO WAS THE CODE IT DESCRIBED (2026-12-23).** Read in
AOSP's `PackageManager.java` (`refs/heads/main`), none of these overloads carries
`@Deprecated` - not `queryIntentActivities(Intent, int)`, not
`getApplicationInfo(String, int)`, not `resolveActivity`, not `resolveService` - and
the flags form's own javadoc says what it is for: "use
`queryIntentActivities(Intent, ResolveInfoFlags)` **when long flags are needed**".
Flags 0 is not a long flag. The two suppressions suppressed nothing, and the same
int call with no suppression already compiled in this module (`EngineFinder.isInstalled`
is `getApplicationInfo(pkg, 0)`), which is what settled it beyond the source reading.
**How it is fixed (2026-12-23)** the guarded branch and its two helpers
(`queryActivities33`, `applicationInfo33`) are gone: one call, the one that exists on
every level this app installs on. Two suppressions leave the tree with them, so the
deprecated-API gate now covers 14 rather than 16, and the allowlist entry that
justified them is deleted rather than left describing a rule that was never true.
Behaviour is unchanged - flags 0 in both forms - and the three other int-form calls
in the module were already made this way.
**State** NOT A JUGAAD (2026-12-23): the call was never deprecated; the duplication
that stood beside it is deleted.

### J-35 — The deprecated `onError(String)` overrides
**Where** `EasyVoiceTtsService.kt:5541`, `:5849-5850`, `VoiceSetupActivity.kt:110`
`UtteranceProgressListener.onError(String)` is deprecated and abstract: not
overriding it means the framework's default runs, so the override is required,
not chosen.
**State** NOT A JUGAAD (2026-12-23): `onError(String)` is deprecated **and abstract**, so not overriding it means the framework's default runs; the override is required rather than chosen, and the newer override is added beside it where the platform has one.

### J-36 — The legacy audio-focus and stream-type calls
**Where** `AudioFocus.kt:241`, `:266`
`AudioFocusRequest` (API 26) and `STREAM_MUSIC` are the only forms an API 24
phone has. `tools/check/minsdk-api.sh` records the guard.
**State** NOT A JUGAAD (2026-12-23): `AudioFocusRequest` is API 26 and `STREAM_MUSIC` is the only stream form an API 24 phone has; the guard is recorded in `tools/check/minsdk-api.sh`.

### J-37 — The player's sample bound and buffer
**Where** `InAppPlayer.kt:106` (`MAX_QUEUED_SAMPLES = 1048576L`), the 100 ms
buffer
Measured, not guessed: `tools/verify/playerstress` held 47 MB of PCM before the
bound existed, in the process a screen reader depends on. The number is 47 s of
speech at 22,050 Hz and is stated that way in the comment.
**State** NOT A JUGAAD (2026-12-23): the bound is measured, not guessed -- `tools/verify/playerstress` held 47 MB of PCM before it existed, in the process a screen reader depends on, and the number is 47 s of speech at 22,050 Hz, stated that way in the comment.

### J-38 — Piper's stream tuning constants
**Where** `PiperEngine.kt` (`STREAM_*`, `KEEP_LOADED = 6`, `MAX_IDS = 300`)
Tuning values with the reasoning beside them; none of them is a substitute for an
event or a fact the code could ask for.
**State** NOT A JUGAAD (2026-12-23): tuning values with their reasoning beside them, none of them a substitute for an event or a fact the code could ask for.

### J-39 — The removed engines' tombstones
**Where** `InAppVoices.kt:27-46`
Supertonic, MMS and Ninada are named so a language still set up on one is moved
to a real voice instead of going silent. The names must stay until no installation
can hold them.
**State** NOT A JUGAAD (2026-12-23): the tombstones are what moves a language still set up on a removed engine to a real voice instead of letting it go silent, and the names have to stay until no installation can hold them.

### J-40 — Commented code that is a quotation
**Where** `ComposeTheme.kt:368`, `:500`, `MainActivity.kt:678`,
`EasyVoiceTtsService.kt:2505`, `:4140`, `:5915`, `:6056-6057`
Every one is AOSP's or AutoTTS's source quoted to explain why the code below it
is shaped that way — not code that was disabled. Deleting them deletes the
evidence.
**State** NOT A JUGAAD (2026-12-23): every one is AOSP's or AutoTTS's own source quoted to explain why the code below it is shaped that way -- evidence, not disabled code. Deleting them deletes the evidence.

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
**State** FIXED on this branch, 2026-12-23, with J-31: the list is now in both modules from one reason, and the entry above J-31 records what the gate must show.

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
**How it is fixed (2026-12-23)** the two timeouts are named
(`CONNECT_TIMEOUT_MS = 20_000`, `READ_TIMEOUT_MS = 30_000`) and the comment says
what each is for and what it is not: the connect bound is a handshake, the read
bound has to survive a long silence on a mobile link, and neither can cut a
download in progress because cancellation is checked per 64 KiB. The migration is
dated: `adoptSherpaVoices` is to be retired in the first build cut after
**2027-03-23**, and the debug line it already logs when it adopts a folder is the
evidence that decides it -- nothing adopted for months means the code is dead;
something still adopted means the date moves, with the reason written there.
**State** FIXED on this branch, 2026-12-23 (named timeouts, dated migration).

**The class D pass against the owner's rule (2026-12-23).** He asked for the new API
everywhere it can be used, and every deprecated or legacy call re-tested rather than
trusted. Each entry above was re-read for that question, and the answer is one of
three, never "the new one is slower":
- **J-33, J-34, J-36 already use the new API wherever it exists.** The guard in each
  was read rather than assumed: `Locale.of` on Android 16+ with the constructor
  below it, `ResolveInfoFlags`/`ApplicationInfoFlags` on 13+ with the int overload
  below, `AudioFocusRequest` on 26+ with the legacy call below. On the phones this
  app installs on (minSdk 24) the old call is the only one that exists, and the code
  takes the new one the moment the phone has it.
- **J-35 is not an API choice at all.** `onError(String)` is abstract and deprecated
  at once, so the override is the implementation, not a preference.
- **J-37, J-38, J-39, J-40, J-41 are not API questions.** A measured sample bound, tuning
  constants, tombstones for removed engines, AOSP quotations, and version-currency
  lint disables. Replacing any of them with "the new API" has no meaning; what the
  rule does forbid - loosening a check to make something pass - none of them does.
- **J-19 is the one real cost case**, and it is the only entry where a deprecated call
  survives for a reason; the reason is now a measurement (getLanguage reads 1.0 per
  switch, and the change that removes it moves 18,498 of 400,000 harness scenarios),
  and the design change that would remove it is written in that entry.
So the class D block needed no code change, and the one place the rule bites is
already measured. `tools/check/deprecated.sh` is what keeps it that way: every
`@Suppress("DEPRECATION")` in the tree is one of sixteen, each with a written reason
in the allowlist, and the check fails on a new one.

### J-43 — Per-app routing
`PerAppScreens.kt`, `LangStore.perAppSetups`, the `app_<pkg>_*` keys. The
one-voice-per-app design's keys are still read (J-07); whether the whole route is
still needed, and whether it duplicates the per-language list, is unread.
**State** LEAD, still unread (2026-12-23): whether the per-app route is still needed is a reading task, not a fix. One thing changed under it since the entry was written: J-24 replaced the foreground read it depends on (no cache, no window), so a reader of this entry should start from `foregroundAppPackage` as it is now, not as it was.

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
**AUDIT ANSWER (2026-12-23) — half of it is fine and half of it is a real defect.**
*Usage access:* fine. `PerAppScreens.kt` watches `ON_RESUME`; when the per-app
switch is on and the access is not granted it turns the switch OFF
(`persistPerAppFlag(context, false)`), shows a toast
(`per_app_usage_access_off`) and refreshes, so a refused access cannot leave a
switch that looks on and does nothing.
*Notifications:* not fine. The announcements switch (`AdvancedScreen.kt:245`) reads
`announcementsFlag` and nothing else, so with `POST_NOTIFICATIONS` refused on
Android 13+ the switch stays ON and the announcements are never heard — the exact
shape this entry said would be a defect. It is a defect, it is real, and it is
small: the switch's enabled/checked state has to consult
`NotificationManagerCompat.areNotificationsEnabled()` the same way the ask at
`MainActivity.kt:248` already does, and offer the request when it is off.
**How the defect is fixed (2026-12-23)** the announcements switch is drawn as the
stored choice **AND** the capability: `AdvancedScreen` now holds
`notificationsAllowed` from
`NotificationManagerCompat.areNotificationsEnabled()` — the same call the ask in
`MainActivity` uses, and one that answers on every version — re-read on every
`ON_RESUME` because the permission is granted in a system dialog this screen never
sees, and passes `announcements && notificationsAllowed` to the switch. The stored
choice is kept, so a user who grants the permission later gets what they chose
instead of having to set it again; what cannot happen any more is the switch
reading ON while the capability is missing. Turning it on still asks for the
permission, as it did.
**The fix does not depend on the device claim** — the switch must not read on
whatever the announcement does when it is refused. What still wants a phone is only
the audible half: that a refused permission really does leave the announcement
unheard, which is what made this a defect rather than an untidiness.
**State** FIXED on this branch, 2026-12-23 (the switch cannot read on without the
capability); the audible confirmation still wants a device.

*J-46 was removed at the owner's instruction on 2026-12-23; see the note under
the state table at the top of this file.*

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
**Where** `tools/verify/` - counted on this branch on 2026-12-23: 71 directories,
each with a `run.sh`; 65 Kotlin files in 52 of them, 22 C/C++ sources in 18 plus 1
header, 48 Python scripts, 16 Java files (the original reading, 64 / 58 / 19 / 42 /
16, was taken at `instinct/integration` b2e8614 before this branch added its own
harnesses) - and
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
per-harness switches, and the harness fixes the first run found), waiting on a green
run and on the deliberate-break run that proves it bites. The entry named
`harness-compile-v2` when it was written; that branch is gone and v4 is the newest,
carrying `.github/workflows/harness-compile.yml` and `tools/ci/harness-compile.sh`.

### J-51 — The reading mode changes itself when the engine query fails
**Where** `LangStore.kt:888-894` (`loadMode`), written back to the file by
`:1495-1497` (`putMode`) and `:1496` (`persistAll`)
**The workaround** a stored mode of 3 ("Google TTS") is replaced by 0 whenever
`EngineFinder.builtInEngine` is empty at load time, and `modeInt` is what the next
persist writes. So a *question the app could not answer* - the package manager
refusing `queryEngines` (`EngineFinder.kt:521` returns early and leaves the field
empty) - can replace the mode the user chose, and the replacement is durable.
**Why it is there** mode 3 with no engine would have nothing to speak with, and an
empty list is a crash waiting to happen; falling back to 0 was the safe answer at
the time.
**If it stays** a user on Google's mode can be moved to another mode by a failed
query, with no message and no way to tell it happened; the setting silently stops
meaning what it says.
**If it is fixed** keep the mode and decide at the speaking path what to do when the
engine is missing, where a message can be shown - step A of `docs/google-engine.md`.
**Risk** low in code, medium in what it decides: which mode a user is in.
**How it is fixed (2026-12-23)** the field is empty for two reasons and the code now
tells them apart: `EngineFinder.builtInEngineKnown()` (`:50`) answers whether the
package manager was asked at all, and `loadMode` falls back to 0 only when it was
**answered** and the phone has no other engine. A query that could not be asked
leaves the stored mode exactly as it was - so nothing the app failed to learn can
move a user off the mode he chose, and nothing writes that change to the file.
**What a failed query does instead** the mode stays 3 and the engine field stays
empty until a query succeeds; `attach()` asks again on the next screen, on the
service's own start and on every package change, so the answer heals itself. Until
one arrives, an empty built-in engine means "no forced engine" in the speaking path
(`EasyVoiceTtsService.kt:6060-6085`: the forced load is skipped), so the utterance
is spoken with the engine its language loaded - the path Auto takes - rather than not
at all. Nothing is invented and nothing is silent: the mode the user set is the mode
that runs.
**Evidence, run rather than argued** `tools/verify/modekeep/run.sh` lifts this
function verbatim and drives the three answers: mode 3 with the query unanswerable
stays 3 (and with no stored value the default 3 stays 3), mode 3 answered with an
engine stays 3, mode 3 answered with none still falls to 0, and the other modes never
ask. Six cases, all pass; `EV_NEG=old` - the old condition, with no question about
whether the query was ever answered - fails 2 of them, which are the two this entry
exists for.
**State** FIXED on this branch, 2026-12-23 (code + harness).


### J-52 — Google mode's engine field could name a non-Google engine
**Where** `EngineFinder.kt:527` (the selection in `refreshBuiltInEngine`), now
`EngineFinder.pickBuiltIn` (`:530-535`)
**The workaround** the field that mode 3 reads with was `firstOrNull { it.pkg.startsWith("com.google.") }
?: firstOrNull { it.system }` - Google's engine, or, when there was none, the best
system engine. One field, two meanings.
**Why it was there** a phone with no Google engine would otherwise have nothing to
speak with in that mode, and the fallback was the safe answer at the time.
**If it stayed** the mode's own screen says "it only uses Google's voices" while the
engine speaking is the maker's - a lie the field told, and the shape of the defect
the owner originally reported. The owner's decision (2026-12-23, 11:05) removes the
dilemma: every phone has Google's TTS, so fetch it properly and run with it, and
nothing special is built for its absence.
**How it is fixed (2026-12-23)** the selection is one named function,
`EngineFinder.pickBuiltIn(engines)`, and it answers Google's package or nothing. An
empty answer is not a new behaviour: the speaking path already treats an empty
built-in engine as "no forced engine" and speaks with the engine the language
loaded, which is exactly what the J-51 fix depends on - so on a phone with no Google
engine the mode now speaks with the language's own engine instead of silently with
the maker's, and nothing renders differently because every screen filters by the
field.
**Evidence, run rather than argued** `tools/verify/googlepick/run.sh` lifts
`pickBuiltIn` verbatim and drives it over six engine sets: Google beside a maker's
engine ranked above it, Google updated off the system image, the maker's engine
alone, nothing installed, only this app, and two Google engines. Six pass;
`EV_NEG=vendorfb` - the old tail - fails the one case this entry exists for: "maker
only" answers `com.samsung.tts` where the field must answer nothing.
**Initialisation and every mode, run rather than reasoned (2026-12-23)** - the
owner's own instruction ("check the initialisation properly, and check every mode
carefully, so there is no problem anywhere"). `tools/verify/googleinit/run.sh` lifts
`attach()`, `refreshBuiltInEngine()`, `pickBuiltIn()` and `LangStore.loadMode()` and
drives: the service's own start and a screen opening, each against the three answers
the package manager can give (Google's engine, none, not answerable); every stored
mode (3, 4, 2, 1, 0 and none); the utterance case in the unanswerable state; and the
transitions - enabled, disabled, killed, uninstalled, and a language switch between
them. Every case asserts what it observed: the engine field, whether the query was
answered, the mode, and the number of queries. It passes, and its two negatives fail
the cases they exist for: `vendorfb` (the old fallback) fails 6, `noask` (attach no
longer re-asking) fails the ask-again cases.
**One modegold run, before and after, is the "every mode" answer**:
`tools/verify/modegold/run.sh --update` on integration's code with this branch's
corpus and golden regenerated to 576 lines, compared with this branch's golden -
**0 differing lines**. So the speaking path's mapping for all five modes is
unchanged by this fix, and that is a diff rather than a reviewer's opinion.
**What is a reading, not a measurement, and stays on the phone list** the harness
models a disabled engine as absent from `queryIntentServices`, because that is what
the flag set implies (`MATCH_ALL`, not `MATCH_DISABLED_COMPONENTS`). Whether a real
phone drops a disabled TTS engine from that query is unmeasured here and goes with
A1's signer question to his phone.
**One consequence left to the owner** `LangStore.loadMode` still falls back to mode 0
when the query was answered and the field is empty (J-51 kept that case). With this
fix that case now also covers "a vendor engine and no Google one", so such a phone
would have its stored mode changed to 0. His premise is that no phone is in that
state; if he would rather the mode never change at all, it is the same one-line
change J-51 made for the failed query.
**State** FIXED on this branch, 2026-12-23 (code + harness).


### J-53 — An engine the framework cannot see is marked, with its own reason
**Where** `EngineFinder.kt:190-232` (`Unavailable`, `markUnavailable`, the two
reasons), `:236-249` (`frameworkVisible`), `:1084-1095` (the mark, once per scan),
`:1563` (the bound mark); shown by `VoiceRows.kt:32-38`; sentences at
`strings.xml:193` (`voice_engine_not_recognised`) and `voice_engine_unavailable`.
**What it is** two states a voice engine can be in where the app used to say
nothing: the framework does not recognise it as an engine at all (its TTS filter has
no `CATEGORY_DEFAULT`, so AOSP's `TtsEngines` cannot see it and asking for it falls
through to the default engine with no error), and the platform refuses to connect to
it and binds another engine instead. Each is marked on the engine, and the voice
list says which one it is, in its own sentence, in the phone's language.
**Why it is NOT a jugaad, and this is the point of the entry** it is a deliberate
answer to a real platform behaviour, with a documented reason, a user-facing
sentence, and no silent fallback anywhere in it:
- the engine is **not hidden**: hiding something the user can see in their own
  system settings would make this app disagree with the platform in silence;
- the two reasons are kept apart because they are different situations with
  different advice - one is only the engine's developer's to fix, the other can
  change on its own;
- the mark is compared by value, so a second scan that finds the same reason is not
  a change (no version bump, no second log line), and it is a Compose state rather
  than a counter because the voice list builds its rows once - a mark that does not
  appear when the condition does is the same silent failure the sentence exists to
  fix;
- both questions can be unanswerable, and then **nothing is marked**: a question the
  package manager refused is not evidence about the engine.
**What a reader should not do** "tidy" it into one "unavailable" flag with one
message, or drop the mark because the engine still appears in the list. Both undo
the reason it exists.
**What is modelled rather than measured** the disabled-engine case (whether a real
phone drops a disabled engine from our `MATCH_ALL` query) and the bound case on a
phone where the platform substitutes an engine - both on the phone list with A1.
**State** NOT A JUGAAD (2026-12-23; deliberate, with the reasons above at the code
and the sentences in the strings).

### J-54 — Two sources of truth about engines: our query and the framework's
**Where** `EngineFinder.kt:139-162` (`queryEngines`, `MATCH_ALL`), `:236-249`
(`frameworkVisible`, `MATCH_DEFAULT_ONLY`), `:258-272` (`frameworkEngines`,
`TextToSpeech.getEngines`/`getDefaultEngine`), `:1298` (the fallback when our own
query finds nothing)
**What it is** the app now asks the framework two questions it did not ask before,
and the answers do not always agree with its own query. This entry is the precedence
between them, because that is the thing a reader needs and the thing that produced
an afternoon of confusion.
**Which wins, and when**
- **Listing an engine**: OURS wins. `MATCH_ALL` is the discovery source; the
  framework's `getEngines()` runs under our uid and is filtered by package
  visibility, so it can only ever be a subset - it is consulted **only when our own
  query returns nothing** (`:1298`), as a last word rather than a second opinion.
- **Whether the framework can see and bind it**: THE FRAMEWORK wins. That is
  `MATCH_DEFAULT_ONLY`, the flag AOSP's own `TtsEngines.getEngineInfo` uses, and its
  answer is what marks an engine unavailable (J-53). Our query finding an engine the
  framework cannot see is exactly the case the mark exists for.
- **Which engine a client is really bound to**: NEITHER query answers it. The
  reflection does (J-25), and its answer is the second mark's reason.
- **When a question cannot be answered** (`null`, a throw): nothing is concluded
  from it - no mark, no removal, no fallback - and the next scan asks again.
**Why it is NOT a jugaad** each source answers a different question and none is a
substitute for another: our query is the widest, the framework's decides whether
asking will work, and the reflection is the only one that can see a substitution.
Reading any one of them as "the truth about engines" is the mistake this entry
exists to prevent.
**What is modelled rather than measured** the framework's answers are harness stubs
(`tools/verify/googleinit`, `googlepick`); the real `MATCH_DEFAULT_ONLY` and
`getEngines` behaviour on a phone with a stripped engine is the phone case.
**AND THE SETTINGS READ STAYS WITH THEM (2026-12-23).** A later audit proposed
deleting the `Settings.Secure` `tts_default_synth` read at `EngineFinder.kt:1151`,
since `getDefaultEngine()` answers the same question two lines above. It does not
answer the same question: the block logs BOTH - what is WRITTEN in settings and what
the framework would BIND - and the difference between those two is how a wrong
setting was caught before. Four lines saved is not worth the diagnostic, so the read
is kept, and this sentence is here so the next proposal has to argue against the
record rather than re-propose it.
**State** NOT A JUGAAD (2026-12-23; two sources of truth, deliberately kept apart,
with the precedence above).


---

### J-55 - A name derived from the package string is shown as the engine's own name
**Where** `EngineFinder.kt` (`engineLabel`), the last line: `friendlyName(pkg)`
**What it is** when the engine's label cannot be read from its APK - its package
changed under us, the query is refused, the label comes back blank - the app falls
back to a name it derives from the package string and shows it in the voice list as
though it were the engine's own name.
**Why it is there** a row with no name is worse than a row with an approximate one, and
every route that reads the real label is a query that can fail.
**If it stays** a user can be shown a name the engine never called itself, with nothing
saying it is approximate. Cosmetic: the row is still the right engine and choosing it
still does the right thing.
**If it is fixed** the row says the name is unknown rather than inventing one;
`friendlyName` stays for the paths that legitimately need a made-up name.
**Risk** cosmetic only.
**State** OPEN, deliberately. Found on 2026-12-23 and left in place because the owner's
instruction that day was that the app carries too much code, and this fix costs more
lines than the wrongness it removes. Do it with a change that already touches
`engineLabel`.


### J-56 - G2: a client that answers setLanguage SUCCESS with no voices is not replaced
**Where** `EasyVoiceTtsService.kt` (`languageLoaded`, the five success sites it collapsed), and
`setLanguageFailed` for the branch that does test this
**What it is** 463f5f3e put the empty-voice-list test inside the REFUSAL branch, so it only sees an
engine that refused the language. The owner's phone shows the other shape: setLanguage answers
SUCCESS and the client lists no voices, and nothing replaces that client. 1181 was built on the
narrower test and he installed it and reported the same result - the proof that this is his shape.
**Why it is not fixed yet** the test needs the client's whole voice list on the speaking path, which
INVARIANT #32 forbids for a measured reason (hundreds of Voice objects across a binder, on the path
the first word waits on), and no window in `tools/ci/engine-scenarios.sh` reaches the shape: the app
only loads a language on the engine its own configuration names, and the speak probe uses its own
clients, so the stub is scanned and never asked to load. A fix that cannot be proved is not shipped.
**If it stays** an engine that answers SUCCESS with an empty list keeps a client that never speaks,
and only a process restart clears it - "Clear all fixed it", recurring.
**If it is fixed** the read has to be one named function of its own (`clientListsNoVoices()`), guarded
so it can only fire once per client rebind, allowlisted by name in `tools/check/invariants.sh`, with
#32's own text updated beside it to say why that one call is the exception.
**What the proof needs, before the fix** a window with three beats: a healthy stub that loads a
language, then the client replaced (killed and rebound, or updated under it), then the new one
answering LANG_AVAILABLE and SUCCESS with an empty list. And the rig has to make the APP load a
language on the stub - which it cannot do today (see J-57).
**Risk** the fix touches the speaking path; the proof is the missing half, not the code.
**State** OPEN, deliberately, 2026-12-23. The five-site collapse it was written inside is kept - that
part is proven and it is seam 1's first step.


### J-57 - The stub's `silent` mode answers LANG_NOT_SUPPORTED while the job log says `silent`
**Where** `testttsengine/.../StubTtsService.java` (`onIsLanguageAvailable`), `tools/ci/engine-scenarios.sh`
**What it is** run 51333471229, window `stub-silent`: the harness logged `stub mode: silent` (written and
read back), and the speak probe's line for the same engine read `detail="setLanguage(en_US) answered -2"`
- LANG_NOT_SUPPORTED - while the mode returns LANG_AVAILABLE for `eng`. Either the client is not asking
the build the tree produced, or a path reaches the engine that does not pass through
`onIsLanguageAvailable`.
**Why it matters** every window built on that stub inherits the doubt. Until it is explained, a green
window there proves nothing - the same trap as the rest of today, one level further down.
**If it stays** G2's proof (J-56) cannot be trusted even once the window exists.
**If it is fixed** the answer names the path: which APK the run staged, and what the probe's
`setLanguage` actually calls.
**State** OPEN, 2026-12-23, and it goes ahead of the three-beat window.


### J-58 - The lift is copied into every harness, so a fix reaches one of them
**Where** `tools/verify/*/gen.py` - 36 generators, 21 of which carry their own copy of
the brace-matching lift (find the function, walk its braces, skip string literals);
`tools/verify/googlepick/gen.py:14-26` and `tools/verify/googleinit/gen.py:15-29` are
two of them, character for character the same walk.
**What it is** every harness that lifts app code re-implements the same extraction: a
regex for the signature, then `text.index("{", i)` and a hand-rolled walk counting
braces and skipping strings. Twenty to thirty lines, written when that harness was
written, copied from the one before it.
**Why it is there** there was never a shared place to put it. Each harness arrived with
a job to do, and the lift was the smallest thing that made that job possible.
**THE RISK IS NOT DUPLICATION, IT IS A SILENT WRONG TEST.** When a fix teaches one
harness's lift a shape it did not handle, that harness tests the code correctly and the
other twenty keep extracting the old way. They do not fail. A lift that cuts a function
short still compiles often enough, and a harness that tests the wrong code PASSES. It
is J-50's defect class - a check that has stopped checking without saying so - one
level up: J-50 catches a lift that no longer compiles, and nothing catches a lift that
compiles the wrong body.
**Evidence from one day (2026-12-23), and both shapes are still in the walk:**
1. `googlepick` lifts `pickBuiltIn`, which was an expression body that day
   (`fun pickBuiltIn(...): String = engines.filter { ... }`). `text.index("{", i)` took
   the first `{` inside the lambda for the body's opening brace and cut the function off
   at the lambda's close: the generated file failed to compile, "return type mismatch:
   expected String, actual List<EngineService>". The function has since become a block
   body (`EngineFinder.kt:651-655`), so the harness passes - **the lift did not change,
   the app's shape did**. The next expression-bodied function to be lifted breaks in
   exactly the same place.
2. `googleinit` lifts `loadMode`, which calls `EngineFinder.attach` and reads
   `EngineFinder`'s fields. The harness had to wrap the lifted functions in
   `object EngineFinder { ... }` and `object LangStore { ... }` by hand
   (`googleinit/gen.py:58-67`), because a member lifted to file level is "unresolved
   reference 'EngineFinder'". Every harness that lifts a method instead of a top-level
   function makes that choice again, separately.
**If it stays** the twentieth harness to be fixed for a new shape is where the cost
lands, and the failure it hides is a green run over code that is not the code.
**If it is fixed** one module, `tools/verify/lift.py`, with `lift(path, name)` handling
a block body, an expression body, a member of an object or class, and a signature split
over several lines, plus the choice of which wrapper object the result needs. Each
`gen.py` imports it and keeps only its own names and its own negative.
**Proof that every harness still drives what it drove before** `tools/ci/harness-compile.sh`
(J-50) green for all of them, every harness's own output byte-identical to its output
before the change (`modegold`'s golden file and the scenario lines of `enginewait`,
`restore` and `voicenow` are the ones that print everything they drove), and a
self-test in the module over the two shapes above that must fail on the old walk and
pass on the new one.
**What must not change** no harness gains a jar or a network dependency (the reason the
`modekeep` and `googleinit` DataStore stubs stay, written in their drivers), and no
scenario, corpus or golden moves with it: this changes how code is extracted, not what
is tested.
**State** PROPOSAL (2026-12-23). The count and the two failures are recorded and nothing
in `tools/verify` was touched. It needs J-50's gate to prove it, so it goes after that
gate is green rather than beside it, and it lands as one change with that proof attached.


# Order of work, and what is done

**Done on this branch** (one commit each, CI still to prove them): J-09, J-10,
J-13, J-06/J-18, J-07, J-14, J-17, then J-03 and J-05 under J-28's amendment. The
dead layer went to the deprecations patch instead of being duplicated here; the
question J-03 and J-05 were waiting on was answered by J-28.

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

### J-59 — The dead-code sweep found two functions; what is left is reachable-but-pointless code
**Where** the whole app: `app/src/main/java`, 666 functions.
**What was measured** (2026-12-23) every function name was counted across the whole
source, not just its own file. Exactly TWO have zero references anywhere -
`HebrewFrontend.diacritize` and `HebrewRules.toIpa` - and both are the Hebrew
frontend the owner ruled deliberately kept. So there is no unreferenced function
left to remove, in the three areas named as unexamined or anywhere else.
**What this entry is** the remainder is not dead code but code that is REACHABLE
AND POINTLESS: loops that always run exactly once, states that can never be
entered, branches whose condition cannot vary. The mix/multilingual chunk loops,
EngineFinder's scan states and Piper's download/split contain no unreferenced
function; what is in them has to be read, with each removal argued from a
reachability proof rather than from a reference count.
**Why it is not done now** a reference count answers "is it called". These need
"can this path ever be taken", which is a different standard and a different job,
and it belongs as its own pass rather than folded into a short-track evening.
Recorded so the next sweep does not report "no dead code" and stop - and so nobody
removes a branch because a grep could not see its caller, since reflection, JNI,
resources and the manifest can all keep code alive.
**State** OPEN, deliberately not worked, no class assigned.

### J-60 — Our foreground start happens in the background, and the visible moment is not where it is
**Where** `EasyVoiceTtsService.kt` `keepStarted` (:552, from `onCreate`), `applyForegroundSetting`
(:6344), `recallWhenBound` (:6505), and `ServiceCompat.startForeground` (:488) with
`FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK`; manifest `foregroundServiceType="mediaPlayback"`.
**What it is** while-in-use capability is conferred by STARTING the service while the app is
visible, and every start we have is a background one. `onCreate` runs because TalkBack bound us,
not because anyone opened anything; `recallWhenBound` is a background start by design; the only
reliably visible start is the settings toggle.
**What was done (2026-12-23)** an ADDITIVE start from `EngineFinder.mainScreen.onResume`
(`EasyVoiceTtsService.startFromVisibleMoment`), a moment that already runs and that the platform
counts. Nothing was removed: the started state is what makes the system restart us after a kill,
which is the recovery path the owner relies on ("Clear all" from Recents).
**What is NOT decided, and is the owner's** whether the visible-moment start can be the ONLY one.
That is a measurement, not an opinion: open the app, leave it, kill it, and see whether the service
comes back and speech still works after TalkBack re-binds. The measurement must be audible output
or frames presented, never `onDone` - `AudioTrack.write` returns success while the platform
silences the output. The `throw` adb test forces full enforcement, so it confirms the fault and is
never evidence of normal behaviour.
**State** OPEN - the additive start is in, the removal waits on that measurement.

### J-61 — The voice-list marshal could be avoided by recording a voice's features, if the record cannot go stale
**Where** `EasyVoiceTtsService.kt:1168` (counting the voices installed for a language, which reads the
client's whole voice list) and `ScanMemory.SavedVoice` (name, locale, quality, latency, network - and
NOT the features).
**What it is** the refusal path asks the client for its voice list to decide whether a voice exists
for a language and whether it is installed (`KEY_FEATURE_NOT_INSTALLED`). That read marshals every
Voice - about 470 on Google TTS - on the path that runs when an engine is already misbehaving. The
scan already records everything else about a voice; if it recorded the installed bit too, this
question could be answered from memory with no binder call at all.
**Why it is not done** the recorded bit can go STALE: install a voice after a scan and the record
still says "not installed" until something rescans. A stale answer here is exactly the fault class
of this whole day, and it is worse than the marshal it saves.
**THE GATE, before any of it is written** install a voice AFTER a scan and show that the recorded
bit changes without a manual rescan - which today means the ACTION_TTS_DATA_INSTALLED path (J-60's
neighbour, `voiceDataInstalled`) actually causing a rescan that re-records it. If that cannot be
shown cheaply, the change is not made.
**State** OPEN - the gate is the whole entry, and it needs a device or a stub scenario.

### J-62 — No ranking of ours in voice selection: the engine's answer, whatever it is
**Where** the voice-selection path: `EasyVoiceTtsService.kt` `loadLanguageByVoice`'s replacement (the
*Default branch at :1497 and its siblings), `EngineFinder.knownVoice`, and the scan's record.
**What happened** for part of 2026-12-23 the app CHOSE the voice for a language left on *Default:
`EngineFinder.bestVoiceFor` ranked the scan's record - not network-required, highest quality, lowest
latency, then name - and handed the winner to `setVoice`. The owner heard it immediately ("why has
reloq's voice become thin?"), and his ruling is the rule that replaces it: "do not put your own
ranking in. Why are you inserting your own ranking? Keep the default ranking, whatever it is."
**What replaced it** nothing of ours. A language left on *Default calls `setLanguage`, so the voice is
the ENGINE's own default for that language; a language whose voice is recorded by name goes through
`setVoice` with that name. Where the engine reports an order, that order stands - the app does not
re-sort it.
**What survives, and is not the same thing** (a) the scan RECORDS `quality`, `latency` and
`isNetworkConnectionRequired` per voice, and reconstructs a `Voice` from them (`EngineFinder:842`) so a
recorded name can be set without a marshal - that is data, not a ranking; (b) the voice LIST on the
screens is ordered by name for a reader (`LangStore.sortedByName`), which decides what a person sees,
never what speaks; (c) Piper's own `quality` label is shown in its voice list. None of the three
chooses a voice.
**And the API question, answered rather than worked around** there is NO client API that names the
engine's default voice for a language: `getDefaultVoiceNameFor` is on `ITextToSpeechService` and
`TextToSpeechService`, not on `TextToSpeech`, `getDefaultVoice()` answers only for the client's
current language, and `getVoices()` carries no marker for which voice is the default (J-19). So
`setLanguage` is the documented request for exactly that answer, and it is what we make.
**State** FIXED - the ranking is gone (it was reverted in f2d326cc), and this entry is the rule that
keeps it gone.

### J-63 — A per-language speed and pitch multiply every voice in that language
**Where** `EasyVoiceTtsService.kt:5670-5673` and `:5971-5974` (`finalRate = sysRate * speed/100`,
`finalPitch = sysPitch * pitch/100`, then `setSpeechRate`/`setPitch` on the engine's client), and
`LangStore.voiceParamsFor` (:1657), which returns the stored speed/pitch/volume for a language.
**What it is** the stored values belong to a LANGUAGE, and they are applied to whichever voice ends up
speaking it. A value tuned for one voice therefore carries to another voice the user never tuned -
and a pitch offset on a voice that was not tuned with it is exactly how a voice comes out thin.
Defaults are 100/100/100, so nothing is applied unless someone set something.
**Why it is not obviously wrong** the setting exists so a language can be made faster or slower for a
reader, and that intention is per language, not per voice.
**What should change, if anything** the multiplication should not silently apply to a voice the user
never tuned. The smallest honest shape is to apply it only to the voice it was set on, and to say so
on the screen. That is a product decision as much as a code one.
**State** OPEN - recorded, not changed.

### J-64 — The synthesis callback can be started at 16 kHz before any audio exists, and then the audio is dropped
**Where** `EasyVoiceTtsService.kt:382` (`callbackRate = 16000`), `:4194` (reset to 16000 at the start of
every utterance), `:386` (`startCallback` starts the callback at that rate), `:392-400`
(`writeToCallback` refuses to write when the callback has already been started by someone else).
**What it is** if the callback is started before real audio exists - the keep-alive's silence, or the
late-stop path - it is started at 16 kHz, and when the voice's own audio arrives at a different rate
`writeToCallback` returns false instead of playing it at the wrong rate. Audio that vanishes is worse
than audio that is thin, and it is silent: nothing says the utterance was dropped.
**Why it is there** starting the callback at a placeholder rate keeps the keep-alive alive without a
real utterance; refusing to write into an already-started callback is the correct half - the wrong
half is starting it at a rate that then has to be refused.
**What should change** the callback should not be started until the first piece of real audio knows
its rate, and the keep-alive should not need a started callback to stay alive.
**State** OPEN - recorded, not changed.

### J-65 — The gate promised JDK 17 and ran on 21, so two harnesses were green in CI and unbuildable at the floor
**Where** `tools/ci/harness-compile.sh` (its header: "a JDK (17 or newer)"), `.github/workflows/harness-compile.yml`
(`java-version: '21'`), `tools/verify/chunkiso3`, `toiso3` and `runlang` (each lifts `IsoCodes.kt`, whose Android
16 branch calls `Locale.of`), `app/src/main/java/com/sachinbaria/easyvoice/IsoCodes.kt:115`.
**What it is** `Locale.of` is Java 19+. The gate's own header promised 17 and its only machine was CI's 21, so
three harnesses compiled there and failed everywhere else with "unresolved reference 'of'". A requirement written
in a comment is not a requirement.
**Why the first sweep missed one of them** a grep for `Locale.of` across each harness's `run.sh`, `gen.py` and
`Driver.kt` found chunkiso3 and toiso3 and missed runlang, because runlang's `Locale.of` is in the LIFTED app
source it feeds to gen.py, not in any file the harness authors. A grep over a harness's own files cannot see a
lifted line; only the compile sees everything, which is why the compile is the gate.
**The two forms, and why they are one rule** a lifted app file cannot be edited, so there the call is routed
through a named shim (`jvmLocale`, chunkiso3 and toiso3); where the harness authors the code, it calls the
constructor directly with a comment (runlang, allscripts). Both are the same call - Java 19's javadoc for
`Locale.of` says it is equivalent to `new Locale(language, country, variant)` - and toiso3 measures that
equivalence itself, over 150,678 inputs. Rule: shim the lifted source, write the constructor where we author.
**What changed** the workflow runs the gate AT 17, and `harness-compile.sh` prints the java version it ran under
and refuses to start below 17. A harness that reaches for a newer API now fails on the commit that adds it.
**State** DONE - the three harnesses fixed, the floor enforced where it is claimed.

### J-66 — A patch cut against another tree compiles nowhere, and its checker's correction outlives it
**Where** `app/src/main/java/com/sachinbaria/easyvoice/PiperVoices.kt` (the reverted 1d6e040c), `tools/check/invariants.sh`
(#43, #49, #55), `tools/verify/voicepromote`.
**What it is** 99, the DownloadManager rewrite, was cut against a `PiperVoices.kt` that carried its own rhasspy and
collection catalogue, a three-argument `parseCatalog` and a second `rows(ctx)`. This tree has none of the three, so
its FIRST compile failed on four separate things at once (run 51592052164): conflicting overloads at :445 and :838,
unresolved `SAVED_RHASSPY`/`RHASSPY`/`SAVED_COLLECTION`/`COLLECTION`/`merged` at :904-905, `parseCatalog` called with
three arguments where this tree takes one, and the ambiguity that duplicate `rows` caused in its callers. It also
re-introduced seven `EasyVoiceLogger` calls, a class 6b07171b had deleted.
**What was reverted, and what comes back with it** 99 and the three invariant re-cuts that exist only to match the
shape it gave the download (0101, 0103, 0104), because a re-cut alone would leave three assertions slicing functions
that no longer exist. A branch that cannot build an APK is not a branch: with 99 in, every push produced a red App
compiles and a red engine-scenarios step 9, burying whatever else the gates had to say.
**The part that outlives its tree, and the reason this entry exists** 0104 carried a correction that has nothing to
do with 99's shape: its two `ensureActive` assertions were right and the REPORT of them was wrong - the first pass
printed the two results with the labels swapped, and only the printed before/after count found it. When 99 comes back
re-cut, 0104 comes back carrying that corrected evidence, not the first version. A patch that is right for a reason
that outlives its tree must not disappear with the tree.
**State** 99 reverted at 41282e88 and waiting to be re-cut against the current tree with these four objections in
front of it; the patch is still on disk as `0099-piper-system-downloader-5fc28219.patch`.

# The deletion list (owner, 2026-12-24)

The owner asked for the piles removed, not tidied ("बाकी सारे ढेर हटा दो यार। बहुत सारे ढेर लगा दिए
हमने।"), and this is the list that answers it: what can go, what it costs, and where each item stands.
It is ordered service first, because that is where tonight's damage was, then the rest of `app/` and
`sender/`. Each entry keeps a state, and the state is the only thing that changes here.

| # | pile | where | state |
|---|---|---|---|
| 1 | `undoMainCopies` - a one-time migration undoing a copy a two-day build wrote | `LangStore.kt` (removed) | DONE - `e8f56801` (his ruling: remove the piles that are not useful, default deletion, no item-by-item asking) |
| 2 | the first design's six per-app key shapes in the delete sweep, and the thirty lines explaining three generations | `LangStore.kt:1390-1422` | DONE - `fbb6bbd1` |
| 3 | (same change as 2) | `LangStore.kt` | DONE - `fbb6bbd1` |
| 4 | `legacyCritical` - the `onTrimMemory` branch for API < 34 | `EasyVoiceTtsService.kt:6422` | KEEP, and it is the same decision as 12 (the app installs back to API 24) |
| 5 | the deprecated `mParams` read | `EasyVoiceTtsService.kt:750` | DELIBERATE - not a pile; measured, allowlisted by name |
| 6 | the one-restore budget (`clientListsNoVoices`, `buyRestore`) | `EasyVoiceTtsService.kt:1105`, `:1134` | NOT DELETED HERE - it goes with the restore machinery, which the release path replaces; handed to the integrator (owner, 2026-12-24) |
| 7 | the per-app Invert stand-in machinery (one cache, two maps, a memo) | `EasyVoiceTtsService.kt:3385` and the stand-in block near `:4773` | KEEP - a feature, not a pile: an app whose own engine is dead still speaks through its backup |
| 8 | the one-line `launcherApps` wrapper beside the member that does the work | `PerAppScreens.kt:111`, `:131` | DONE - `61cc129b` |
| 9 | the 7,279-line service class itself | `EasyVoiceTtsService.kt` | STRUCTURAL - its own question, put to the owner as one, not a row in this list |
| 10 | the `isLatinCommonInherited` alias that only forwarded to `UnicodeTables` | `EasyVoiceTtsService.kt:3982` | DONE - `a9e942ca` |
| 11 | `loadedCodes`, the duplicate-row guard for a pre-2026-11-04 build | `LangStore.kt` (removed) | DONE - `b696ad59` (same ruling as 1; a duplicate row on a pre-2026-11-04 install is the cost he accepted) |
| 12 | 17 `Build.VERSION.SDK_INT` branches (7 in the service, 3 in `InAppPlayer`, 2 in `AudioFocus`, one each in six other files) | `app/` | KEEP until he says drop old Android; then 4 and 12 go together in one sweep |
| 13 | `sender/` | `sender/` | NOTHING - 578 lines, three files, no compatibility branches, no duplicated rules |

**Why the list is short, and why that is the answer rather than a failure.** The rest of `app/` is not piles.
I checked every Kotlin file for private functions and fields referenced nowhere (none in the service, none in
`app/`), for identical function bodies in two places (three, all in the test-only TTS test files), and for
duplicate function names across files (35, of which 34 are overrides or members of different types; the one
real duplicate was item 10). What is left is features with the owner's own words quoted at the code -
`ScanMemory` (the last scan kept across a process kill), `ScanYield` (a scan waits for speech), `SynthTrace`
(where the milliseconds go), `PhoneSpeakerRoute` (the screen reader on the phone speaker, media on Bluetooth),
`Announcements`. Deleting those would be deleting features, and the entry for each says so.

**Not in this list, and not to be touched** (owner, 2026-12-24): the `setLanguage` fix including the
unconditional ask at `EasyVoiceTtsService.kt:1547-1552`; the 16 kHz removal; the pitch fix; `testttsengine`;
the frozen Google Cloud admin key; **and the release path** - a held engine is released rather than restored,
its trigger is the engine answering `setLanguage` SUCCESS with an empty voice list (one trigger, not a
condition list), and the wait around it is the 30 s window the rest of the service uses. That machinery
replaces the one-restore budget in row 6, so a reader who finds both must not treat either as a pile.

**What this list is not** it is not a claim that the app is tidy. It is the answer to "what can be removed
without losing something that works", and for the rest of `app/` the answer is that the code is features with
the owner's words at them. The two things that would still make it feel heavy are 9 (one 7,279-line class) and
12 (the old-Android branches), and neither is a deletion until he decides the question behind it.

## What looked like garbage and is not (2026-12-24, the answer to the deletion list)

The owner asked for "the extra rubbish we piled up around those functions while chasing fixes" to be removed.
We went looking. Most of what looked like rubbish is holding behaviour a scenario asserts by name, and each of
these stays - one line each, so the next reader does not have to remove it again to find out.

| What | Where | Why it stays, in one line |
| --- | --- | --- |
| `restoring` (the in-flight flag) | `EasyVoiceTtsService.kt`, `EngineWrapper` | Without it one package broadcast builds several clients for one engine - the "double clients" he objected to on 2026-12-23. |
| the 30 s init watchdog | `restoreEngineMain`, `startEngineClient` | The only thing that turns a client which never answers into a state; without it a wrapper sits in `restoring` for ever and every later restore returns early. |
| `engineServicesStarted` | the keep-alive block | `releaseHeldEngine` reads it to decide whether there is a started service to stop. Part of the release, not around it. |
| `clientListsNoVoices` | `EasyVoiceTtsService.kt:1105` | The named, allowlisted reader of a client's voice list; the release's trigger and invariant #32's exception both hang off it. |
| `needRetryUsed` | `EngineWrapper` | `restoring` stops two restores at the same instant, not a second one on the next utterance - S3, "no restore per utterance after that". |
| `processGone` | `EngineWrapper` | Not a mirror of the binding: it carries the case where the binding is gone and the process is down, and it is what makes a restore wait instead of building into a dead engine - S3, S6, S10, S11. |
| `restoreWanted` | `EngineWrapper` | The coalescing's other half - an event that arrives mid-restore is answered when the restore ends - and it carries the not-installed case. |
| `engineStartRefused` | the keep-alive block | Without it the app retries a `startService` the platform has already refused, on every connect - S21, "a refusal for good is not asked again". |

**What actually came out, and it is shorter than the list above:** the readiness wait with `coldWaits`
(02251f58), `buyRestore` (07c8ceac), and the three-state process check (415678ad). The first two were ours from
the last two days; the third was ours too, and its scenarios - S14, S14b, S14c, written the night before - were
rewritten with it rather than deleted.

**The rule this morning produced, and it is the durable part:** no item is removed until the scenario that names
its behaviour has been run. Compiled is not run. A plan written by reading the code will call a behaviour
"bookkeeping"; the scenario is what knows someone once cared about it.

**One risk taken knowingly, not overlooked** (owner's instruction, 2026-12-24): with the boolean back, a bind
that failed mid-update or a service that answered a null binding leaves the wrapper waiting for a callback from a
binding that was never made - the wedge `db7f28e4` named, now accepted rather than fixed. It is written at the
code where `engineProcessState` used to be.
