# Things that look like workarounds and must not be tidied

**What this file is now (2026-12-27).** It used to be a 62-entry inventory of
workarounds, written against `instinct/integration` at **d2c87423**. Two thirds
of those entries were resolved or deliberately settled by the platform port, and
a document that mixes a decision record with resolved archaeology stops being
read as either. So it has been cut down to the part that carries a decision: the
entries that record why something that LOOKS like a workaround is the right
route, so nobody tidies it later. Each one is kept verbatim from the audit that
produced it, with its address corrected where the tree has moved.

**Anchored to `landing/fixedSlots` at fc3516b7.** The symbol each entry names is
the address; a line number is only a hint, because the audit's own numbers had
already drifted when it was written and the tree has moved a long way since.

**What is not here any more, and where it went:** the entries that were fixed,
gone or superseded are one line each in the historical section at the end, and
the commit that fixed each one is the record of what it was. The entries that are
still live work are listed under "Still open" rather than described at length,
because they are tracked as todos and a stale description of live work is worse
than a pointer.

---

## The entries that are decisions, not defects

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

### J-32 — The license and signature carve-out
**Where** `AUTOTTS_MAP.md`, "not ported — licence and signature checks"
**The question** AutoTTS's `c3.l0` license gate and its signature checks are
deliberately not ported. The one thing here that existed only for that gate -
AutoTTS's `h` feeding it - had a vestige in this tree, `googleEngineIndex`, which
was removed as J-03 on 2026-12-23; the carve-out itself is untouched and stays.
**State** NOT A JUGAAD (a legal carve-out); J-03 is the part that can go

---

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

These were found by scanning and are not yet entries; each needs reading before
it can be classified.
**State** FIXED on this branch, 2026-12-23, with J-31: the list is now in both modules from one reason, and the entry above J-31 records what the gate must show.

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

### J-66 — The Hebrew voice calls eSpeak from a second place
**Where** `PiperEngine.kt` — `espeakRun`, called from the Hebrew branch of `phonemize`, and the eSpeak path
below it in the same function.
**The workaround** a Latin run inside a Hebrew text gets its phonemes from its own short call — `ensureEspeak`,
the voice set to `en`, `PiperText.prepare`, `espeakPhonemes`, the fields split on 0x1F — rather than going
through `phonemize`'s eSpeak path.
**Why it is there** that path splits a text into sentences (0x1E), applies the voice's `vowel_clusters` and
Lithuanian's substitution, and merges pieces against `MAX_IDS`. A Latin run is a few words inside one sentence
of a voice that declares no clusters, and sending it through the sentence machinery would put a sentence
boundary inside the utterance's own and could merge clusters the Hebrew voice does not have. The two calls
share what is shared: the same bridge, the same language flag, the same field split, the same NFD.
**If it stays** there are two call sites to keep in step: a change to the eSpeak field format or to the language
flag has to be made in both, and only the one below is covered by `tools/verify/piper`. The Hebrew side is
covered by `tools/verify/hebrewlatin`, which measures the sound.

### J-67 — The service starts no scan of its own, and on some phones it never starts at all
**Where** `EasyVoiceTtsService.kt`, `startupScan`, whose body is one call to `EngineFinder.scanIfOwed`.
**The decision** the service runs no scan of its own (owner, 2026-11-19: "sirf ek hi jagah per scanning honi
chahie vah bhi Ram Ke Andar"). The background scan is `EngineFinder`'s, and it runs from 2026-09-24 ("jaise hi
RAM clear ho jaaye to automatically scanning shuru ho jaani chahie"). The service's start is still one of the
events that asks for one, and so is the end of its startup walk, because every engine then has a ready client of ours,
which the scan reads instead of binding every engine again. Easy Voice being chosen in the system's TTS settings
asks too (`easyVoiceChosen`), and an engine's package change is counted by `EngineFinder`'s own receiver, which
lives as long as the process. Whether a scan runs, when, and when its result is applied is `EngineFinder`'s
alone; the service only adds to its pool the engines a finished scan found (`onScanFinished`). The scan restores
nothing: restores come from events, and from Easy Voice being chosen.
**Why it is there** one place for scanning, so two of them cannot read the engines twice or throw one walk's work
away, and that place in RAM.
**What it cannot do, and this is the part not to tidy** if the phone's maker does not let Easy Voice start by
itself (Auto-start on Xiaomi, Oppo, Realme, Vivo, Huawei and others), the system never starts the service after a
restart or a RAM clear, and nothing inside the app can run until the app or a screen reader starts it. So a
service that looks as if it does too little at startup is not the gap: on those phones there is nothing of ours
running to do more. The reasoning and its date are in `docs/CODE_NOTES.md`, SERVICE SLICE CC.

---

## Still open

One line each; the work is tracked as todos, and the detail in the original
inventory is in git.

- **J-08** — Google's engine is found by a package prefix
- **J-16** — The switch announcement leans on androidx's private strings
- **J-43** — Per-app routing
- **J-55** — A name derived from the package string is shown as the engine's own name
- **J-56** — G2: a client that answers setLanguage SUCCESS with no voices is not replaced
- **J-57** — The stub's `silent` mode answers LANG_NOT_SUPPORTED while the job log says `silent`
- **J-59** — The dead-code sweep found two functions; what is left is reachable-but-pointless code
- **J-60** — Our foreground start happens in the background, and the visible moment is not where it is
- **J-61** — The voice-list marshal could be avoided by recording a voice's features, if the record cannot go stale
- **J-63** — A per-language speed and pitch multiply every voice in that language
- **J-64** — The synthesis callback can be started at 16 kHz before any audio exists, and then the audio is dropped

---

## Corrected in this cut

Two entries were wrong about the tree in a way that matters, and are corrected
rather than archived:

**J-01 — the release signing key.** The original entry said the key was
committed to the repository. It is not, and it has not been for some time: the
build references it by path and gitignores it (`storeFile =
rootProject.file("easyvoice-release.keystore")`, app/build.gradle.kts:237, with
the note at :234), and the signing key itself is closed by the owner. The entry
as written described a repository that no longer exists.

**J-64 — the 16 kHz callback start.** Listed open in the original inventory; the
path it described was removed. Nothing starts a synthesis callback at 16 kHz any
more, and the only remaining mention in EasyVoiceTtsService.kt is the comment at
:445 explaining why nothing starts a callback at an unknown rate.

**J-55 — an engine's name derived from its package.** Open in the inventory, and
a patch exists for it (an engine's name is not invented from its package); it is
in the queue, not forgotten.

---

## Historical: what this file used to carry

One line each. The detail, the reasoning and the fix are in git and in the commit
that closed each one - that is the record, not this list.

- **J-02** — Five persist functions nothing calls (fixed)
- **J-03** — `googleEngineIndex` is written and never read (fixed)
- **J-05** — A no-op `onTaskRemoved` override (fixed)
- **J-06** — The engine list is stored as numbered keys with an `"end"` sentinel (fixed)
- **J-07** — The legacy per-app key sweep is a regular expression over every key (fixed)
- **J-09** — Two silent catches around the built-in engine (fixed)
- **J-10** — A corrupt service-account key reads as "no key" (fixed)
- **J-11** — `hasEngineForLang` re-implements `LangStore.engineFor` (fixed)
- **J-13** — `PiperVoices.ENGINE` is a hand-typed package name (fixed)
- **J-14** — `HINT_TARGET_NANOS` is a bare 1 ms (fixed)
- **J-17** — `versionCode` falls back to 1 (fixed)
- **J-18** — A `while (true)` walk over preference keys (fixed)
- **J-21** — A 30 s watchdog gives up on an engine's init (fixed)
- **J-22** — The scan gives an engine 30 s and one blind retry (fixed)
- **J-23** — The scan's 180 s watchdog (fixed)
- **J-24** — An 800 ms cache of the foreground package (fixed)
- **J-28** — Dead code kept only because AutoTTS has it (fixed)
- **J-31** — A module boundary that exists for one screen (fixed)
- **J-42** — Piper's download path: verified, one untidy corner (fixed)
- **J-48** — The smart-number keyword cache is never invalidated (fixed)
- **J-49** — A harness named a default that could never test what it exists to test (fixed)
- **J-51** — The reading mode changes itself when the engine query fails (fixed)
- **J-52** — Google mode's engine field could name a non-Google engine (fixed)
- **J-62** — No ranking of ours in voice selection: the engine's answer, whatever it is (fixed)
- **J-65** — The gate promised JDK 17 and ran on 21, so two harnesses were green in CI and unbuildable at the floor (fixed)
- **J-29** — Five mode branches, copied block for block (PARTLY FIXED - the duplication is gone, the branches stay)
- **J-20** — The keep-alive loop polls every 100 ms (GONE - the keep-alive trickle was removed)
- **J-50** — Harnesses that go stale without anything noticing (PROPOSAL - design in this file, not code)
- **J-58** — The lift is copied into every harness, so a fix reaches one of them (PROPOSAL - design in this file, not code)
