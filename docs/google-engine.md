# Google's engine: what the app does now, what is fat, and what to do

Owner, 2026-12-23: the Google engine is the big problem area, use the current API
everywhere it can be used, and remove what is fat or useless.

This is the reading he asked for before any code: what the app does today in each
state Google's engine can be in, which parts are load-bearing, which parts are fat,
and what each change would cost and need. **Nothing in this file has been
implemented.** Every claim below was read in the tree on `instinct/jugaad-inventory`
at `d0f8c854`; nothing here is remembered or inferred from another branch.

The inventory entries this covers: J-08 (the package prefix), J-12 (the union of
three engine lists), J-25 (which engine a client is really bound to), and J-51 (the
mode that changes itself, added by this reading).

---

## 1. What "Google TTS mode" is, in the code

One field, computed one way, read everywhere.

- `EngineFinder.builtInEngine` (`EngineFinder.kt:517`) is a single `@Volatile`
  string. Everything the app means by "Google's engine" is that string.
- It is computed by `refreshBuiltInEngine()` (`EngineFinder.kt:519-535`): ask the
  package manager for every installed TTS service, drop our own, sort system
  engines first and then by the service's declared priority, and take

      ranked.firstOrNull { it.pkg.startsWith("com.google.") }
          ?: ranked.firstOrNull { it.system }
          ?: ""

  (`:527`). So the field is Google's engine **or, when there is none, the best
  system engine**, and the two are the same string.
- It is asked once per process (`builtInKnown`, `:45-51`) and again on every
  package add/replace/change/remove (`:330`, in the package receiver).
- Mode 3 ("Google TTS") is defined entirely as that field: `LangStore.engineFor`
  (`LangStore.kt:1617-1620`), `loadPlan` (`:1657-1660`), `voiceTargetFor`
  (`:1672-1674`), the service's forced engine for the mode (`EasyVoiceTtsService.kt:4955`),
  the set of engines a start keeps alive (`:2291`), and the engine list
  (`:3940-3962`).
- The screens filter by it: `LanguagesActivity.kt:257`, `ModesScreen.kt:341`,
  `VoiceRows.kt:32`, `:63`, `:154`, `VoiceSetupActivity.kt:236-237`.
- What the app promises the user, in `strings.xml` (`mode_google_description`):
  *"The same as Auto, except it only uses Google's voices."*

That promise is the yardstick for everything below.

## 2. The states Google's engine can be in, and what the app does

| state | what the system does | what the app does today | the gap |
|---|---|---|---|
| **installed, enabled** | `queryIntentServices` returns it | `builtInEngine` is Google's package; mode 3 uses it for every language | none |
| **disabled** (Settings > Apps > Disable) | the service is not returned without `MATCH_DISABLED_COMPONENTS` (`EngineFinder.kt:147` asks with `MATCH_ALL` only); `ACTION_PACKAGE_CHANGED` fires | the receiver refreshes (`:330`), the prefix no longer matches, and `:527`'s second branch picks the best **system** engine - so mode 3 keeps speaking, in a vendor voice, while the screen still says it only uses Google's | silent: no message, and the mode's meaning changed under the user |
| **killed / force-stopped** | still installed, still returned by the query | `builtInEngine` is unchanged, and the wrapper's own machinery takes it: `engineProcessUp` (`EasyVoiceTtsService.kt:105`), `processGone` (`:1052`), the keep-alive binding and the restore (`:1992`, `:2356-2365`) | none - this is the state the restore work (J-21, J-22) exists for |
| **uninstalled or updated** | `ACTION_PACKAGE_REMOVED` / `_REPLACED` | same refresh; the scan drops it and `repointUninstalled` moves its languages to a real engine | mode 3 falls back to a vendor engine silently, exactly as in *disabled* |
| **never there** (a phone with no Google TTS) | nothing to find | `builtInEngine` is the best system engine, or `""` | see the next row |
| **query failed** (package manager refuses) | `queryEngines` answers `null` and `refreshBuiltInEngine` returns early (`:521`) | `builtInEngine` stays `""` and `builtInKnown` stays false | `LangStore.loadMode` (`:888-894`) then **changes the stored mode from 3 to 0**, and `putMode` (`:1495-1497`) writes `modeInt` back to the file - so the user's choice can be replaced by 0 and stay replaced |

## 2b. The three axes, and the two marks (added 2026-12-23, after the area moved)

"What engine is Google's" is three questions, and the app now asks all three:

| axis | the question | who answers it | what happens when the answer is bad |
|---|---|---|---|
| **identity** | which installed engine is Google's | the package prefix (`EngineFinder.kt:627`, `pickBuiltIn`) - A1's signer check still parked | the field names the wrong engine, or none (J-52) |
| **visibility** | can the framework itself see and bind it | the framework's own `MATCH_DEFAULT_ONLY` question (`frameworkVisible`, `:236-249`) | the engine stays listed and is marked `WHY_SYSTEM`, with `voice_engine_not_recognised` (J-53) |
| **binding** | which engine does the platform actually connect | the reflection (`boundEngineOf`, J-25) | the engine is marked `WHY_BOUND` with `voice_engine_unavailable` (J-53) |

Two rules that follow, and both are in the inventory as their own entries:
- **the mark never hides an engine** - hiding something the user can see in their
  system settings makes this app disagree with the platform in silence, so the
  engine is listed and says why it cannot speak (J-53);
- **the two sources of truth have a precedence, and it is written down** - our
  `MATCH_ALL` query decides what is listed, the framework's `MATCH_DEFAULT_ONLY`
  answer decides whether the framework can use it, and the reflection decides what
  is bound; a question that cannot be answered marks nothing (J-54).

What is measured and what is modelled, said plainly: the identity rule and the
selection are harness-measured (`googlepick`, `googleinit`); the visibility and
binding answers are modelled in the harnesses and still want the phone, together
with A1's signer question.

## 3. What is load-bearing and must not be rewritten on a guess

1. **Mode 3 means one engine for every language.** That is the whole feature, and
   the reason it exists is the owner's report that Google's voice has to be found
   on phones whose maker's engine outranks it.
2. **The reflection in `boundEngineOf` (J-25).** `currentEngineField`
   (`EngineFinder.kt:581`) and `boundEngineOf` (`:591`) answer "which engine is this
   client really bound to", which the public API cannot answer; the two cheaper
   routes were checked against all ten call sites and rejected, and the fallback it
   catches is precisely a Google-engine failure mode (a client for a missing engine
   binds the *default* engine, which on this app's own phone is us).
3. **The union in `previousEngines` (J-12).** Each of its three sources covers a
   window where it is the only survivor, and dropping the engines a fresh scan does
   not know about re-opens the defect the union was added for.
4. **The restore and keep-alive state machine** (J-21, J-22): it is what makes the
   *killed* row above work, and it must never leave a wrapper in `restoring`
   (INVARIANTS #31).
5. **The scan's per-engine 30 s bound and the derived walk budget** (J-22, J-23):
   AutoTTS's own number, with our own aggregate corrected to its inputs.

## 4. What is fat, with the evidence

**4.1 The silent non-Google fallback inside `builtInEngine` (`EngineFinder.kt:527`).**
One expression makes mode 3 mean two different things, and the second meaning
contradicts `mode_google_description` in as many words. It is also the mechanism
behind the reported symptom: on a phone where Google's TTS is missing or disabled,
mode 3 speaks with the maker's engine and nothing says so. This is not a constant to
tune; it is a field with two meanings.

**4.2 The mode that changes itself (`LangStore.loadMode`, `:888-894`).** A failed
query - not a missing engine, a *failed question* - downgrades the stored mode from
Google (3) to none (0), and `putMode`/`persistAll` (`:1495-1497`, `:1496`) then write
the downgrade to the file. The user's choice is replaced by an answer the app could
not get. Logged as J-51.

**4.3 No user-facing signal when Google's engine is missing.** Searched: no string
mentions a missing Google engine, and no screen shows one (`strings.xml` has
`mode_google` and `mode_google_description`, nothing about absence). A blind user
hears a different voice and has no way to learn why - and this app's whole reason for
existing is that its user cannot see a dialog.

**4.4 The empty-list special case in `buildEngineList`
(`EasyVoiceTtsService.kt:3957-3959`).** `if (rebuiltEngineList.isEmpty() &&
builtInEngine.isNotEmpty()) add(builtInEngine)` exists so a mode-3 start before the
scan has nothing to bind. It hides the empty case rather than explaining it: with
4.1 fixed, mode 3's list would be empty exactly when Google's engine is gone, and
that is a state the user should be told about, not a list to pad.

**4.5 The prefix itself (J-08).** `"com.google."` matches any package a vendor
chooses to name that way and misses a Google engine renamed off it. The app already
has the cheaper, harder-to-fake question in the same file: `isSelfEngine` (`:480-491`)
asks `checkSignatures` (`:486`). The same call against `com.google.android.gms` asks
"is this signed by Google" without a certificate pinned in our source, and it costs
one package-manager query, cached like `selfCache`.

**Not fat, checked so nobody "tidies" it:** the five screens reading the field
(they must); the `whenUnknown = true` in J-21's installed check (a question that
cannot be answered is not evidence the engine is gone); `builtInKnown`'s once-per-process
refresh (the package receiver covers every change the system broadcasts).

## 5. What the owner decided (2026-12-23, 11:05)

He answered the three questions in §7, and his answer removes most of the plan:
*"every phone has Google TTS, so it does not need anything special done to it - just
fetch Google's TTS properly and run with it. If it does not work, then look at it
properly."*

**The fallback design is rejected, on his word, and must not be resurrected.** No
"speak with another engine and say so", no "refuse and say so", no offer to open the
system's TTS settings, no change to the mode's name. His reason is the premise the
whole area should have started from: Google's TTS is on every phone this app runs on,
so the work is to acquire it correctly and use it - not to plan for its absence. A
later reader who finds §4.1, §4.3 and §4.4 below should read them as the case for
making acquisition right, never as a specification for a fallback.

**Step A stays and is done** (J-51, patch 52): a query the package manager could not
answer no longer moves the user off his mode or writes that change to the file. That
is a defect, not a design choice.

**What replaces B is acquisition**: make finding and holding Google's engine correct
and reliable. That is written below as a plan, not code, because it is the behaviour
he originally reported.

## 6. Acquisition: what to change, why, and what proves it

The premise: Google's TTS is present on every phone this app runs on, so the engine
field should name it, keep naming it, and never quietly name something else.

**A1. Identify Google's engine by its signer, not only by its package name.**
Today the test is `pkg.startsWith("com.google.")` (`EngineFinder.kt:506`, `:527`).
That answers "a package named like Google's" - it matches a vendor that names a
package that way, and it misses a Google engine renamed off the prefix. The app
already asks the harder question about itself in the same file:
`checkSignatures(BuildConfig.APPLICATION_ID, pkg)` (`:486`). The same call against
`com.google.android.gms` asks "is this signed by Google", with no certificate pinned
in our source to rot when Google rotates a key. The prefix stays as the answer when
the signer question cannot be answered (`SIGNATURE_UNKNOWN_PACKAGE` on a phone with
no Play services, or a package-manager failure), so no phone loses the engine it
finds today. **Why:** it is the difference between "a package called com.google.*"
and "Google's engine", which is the thing the mode is named after.
**Proves it:** a harness over the selection alone (the shape
`tools/verify/knownengines` uses for the list), with five engine sets - Google signed
and named as today, a vendor package under `com.google.`, a Google engine renamed off
the prefix but signed by Google, Google's TTS with no Play services, and a failed
query - asserting which package each set yields; plus the owner's Samsung and an
emulator image with Google's TTS but no Play services, which are the two phones the
answer actually differs on.

**A2. Stop letting the field name a non-Google engine. DONE (2026-12-23).** `:527` falls back to
`ranked.firstOrNull { it.system }`, so mode 3 can mean "the maker's engine" while the
screen says it only uses Google's voices. Under his premise that fallback has no job;
with it gone the field is Google's engine or empty, and an empty field already means
"no forced engine" in the speaking path (the behaviour the J-51 fix relies on: the
utterance is spoken with the engine its language loaded). No message, no new screen,
no new state. **Why:** one field, one meaning; and `mode_google_description` becomes
true again. **Proves it:** `tools/verify/googlepick/run.sh`, which lifts the new
`EngineFinder.pickBuiltIn` verbatim and drives it over six engine sets - Google
beside a maker's engine ranked above it, Google updated off the system image, the
maker's engine alone, nothing installed, only this app, and two Google engines -
asserting Google's package or nothing every time. Six cases pass; `EV_NEG=vendorfb`
(the old tail, `?: firstOrNull { it.system }`) fails the one case A2 exists for:
"maker only" answers `com.samsung.tts` where the field must answer nothing.
**What it changes, said plainly:** on a phone with no Google engine the field is now
empty where it used to name the maker's engine. Nothing else moves - the speaking
path already treats an empty field as "no forced engine" (the J-51 fix depends on
exactly that), and the screens render the same, since they filter by the field.
**One consequence to decide, not taken here:** `LangStore.loadMode` still falls back
to mode 0 when the query was answered and the field is empty (J-51 kept that case).
With A2 that case now also covers "a phone with a vendor engine and no Google one",
so such a phone would have its stored mode changed to 0. His premise is that no phone
is in that state; if he would rather the mode never change at all, that is the same
one-line change J-51 made for the failed query, and it is his call.

**A3. Ask again where the app can, not only where the system broadcasts. ALREADY
TRUE - verified, no code needed.** The field
is computed once per process and on package changes (`builtInKnown`, `:45-51`; the
receiver at `:330`). A query that failed is retried by the next `attach()` - which
J-51 now relies on - and the service's own start is one more place worth asking, so a
first failure heals at the next start rather than at the next screen. **Why:** a
failed query is the one state that can still leave the mode without its engine, and
the fix for it should not depend on the user opening a screen. **Checked rather than assumed:** `attach()` asks again while the query has never been
answered (`EngineFinder.kt:48-51`, `if (!builtInKnown) refreshBuiltInEngine()`), and
the service's own `onCreate` calls `attach()` (`EasyVoiceTtsService.kt:715`). So a
first failure already heals at the next service start or screen without any change -
the comment at the refresh now says so, so nobody "optimises" the retry away. The
harness covers the decision (`googlepick`); the retry is a two-line reading, not a
behaviour to test with a fake.

**A4. What must NOT change, and is not part of this.** The union in `previousEngines`
(J-12), the reflection in `boundEngineOf` (J-25), the restore machinery (J-21/J-22),
and the scan's bounds. The rejection of the fallback design says nothing about them.

**Order and cost.** A2 is done (patch 57); A3 needed no change; A1 is the one that
needs a phone for the signer question, and it stays parked until his phone answers
it - not guessed, and not replaced by "the prefix is probably fine", since the prefix
is what A1 exists to replace. Each is its own commit with
the harness or the device evidence named above, and none of them touches the signing
key, the workflows on `main`, or the keystore.

## 7. What is explicitly not proposed

- **The fallback design**, rejected on the owner's word (see §5).
- Rewriting the mode-3 path, the scan, or the walk.
- Removing the reflection (J-25) or the union (J-12).
- Replacing `TextToSpeech.getLanguage()` (J-19) with a faster call - the measurement
  in that entry says the deprecated read is the only zero-cost exact read, and the
  change that would remove it is a design change written up there, not a swap.
- Anything in the keystore, the signing config, or the signing lines of `build.yml`.
