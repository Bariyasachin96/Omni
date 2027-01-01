# Invariants

Rules that must hold across the whole app. Each one is here because **breaking
it produced a real bug that was hard to find** — the point of writing them down
is that the next change can be checked against the list in a minute instead of
being discovered by ear weeks later.

Each entry says what the rule is, why, how to check it, and what it looked like
when it was broken.

**Most of these are checked automatically now:**

    tools/check/invariants.sh     # the ones a grep can decide
    tools/check/selftest.sh       # proves that checker actually fires

`invariants.sh` also runs as part of `tools/check-all.sh`. The rules it cannot
decide — #7, #9, #10, #11, #13 and #85 — need judgement, and it says so rather
than pretending.

## Which number a citation means

`tools/check/invariants.sh` labels every check it runs with a number of its own, and **those are not the numbers in
this document**. The checker's numbering is the older one: it was written when this list was shorter, and when rules
were later inserted here the checker was not renumbered with them. Of the 56 checks it labels, 39 name a different
rule than the same number does below.

**A citation in code, in CODE_NOTES or in a run's annotation means the CHECKER's number.** `(2026-12-24, invariant
#27)` in `EasyVoiceTtsService.kt` is the checker's #27, "the framework entry points on the speaking path cannot let a
Throwable escape" - this document's #29. A reader who looks up #27 below lands on "Every engine init owns its client"
and concludes the comment is wrong; it is not, it is speaking the other dialect.

The table is the translation. Read a citation against the left column, then find the rule in the right one.

| checker | here | the rule |
|---|---|---|
| #1 | #1 | Every language-list rebuild must push the language sets |
| #2 | #2 | Hints move only on a rebuild; detect sets move every utterance |
| #3 | #3 | Never hold `LangStore.languages` while taking another lock |
| #4 | #4 | Settings live in statics, never re-read from prefs at runtime |
| #5 | #5 | `announceForAccessibility` is banned |
| #6 | #6 | A label must never contain its own role word |
| #8 | #8 | Never put a lazy list inside a `DropdownMenu` |
| #12 | #12 | The workflow file must stay far under 500 KB |
| #14 | #14 | A log tag is `EasyVoiceLogger.TAG`, or `"TTS"` at AutoTTS's own sites |
| #16 | #16 | CLD2 is the only detector — CLD3 must not come back |
| #17 | #17 | An activity that persists must load first |
| #18 | #18 | A heading is a plain `Text`; never give a `Text` a `contentDescription` |
| #26 | #28 | The user interface is PURE Jetpack Compose |
| #27 | #29 | Nothing may escape a framework entry point on the speaking path |
| #28 | #30 | A flag that describes the `TextToSpeech` CLIENT must not outlive it |
| #29 | #31 | An engine wrapper must never reach a state no recovery path can see |
| #30 | #32 | An interrupt must reach the utterance it was meant for |
| #31 | #36 | One scan, in the background; its result lives in memory and no screen reads the engines |
| #32 | #34 | A failure moves a language's setting only when its OWN engine failed for good |
| #33 | #40 | What is asked once is not asked again: the scan, a Locale's codes, the core's settings |
| #34 | #41 | Voice setup's rows are written by Voice setup alone, and persistAll reads nothing |
| #35 | #42 | What a platform class does, the app does through that class -- measured before it went in |
| #36 | #44 | "Screen reader voice on the phone" is its own feature, and asks Android only for the speaker |
| #37 | #45 | The screen reader is recalled only after Easy Voice holds its engines |
| #38 | #46 | A Piper voice is spoken in this process and is never an engine client |
| #39 | #49 | Nothing of ours holds another app's engine alive (REVERSED 2026-12-24) |
| #40 | #50 | Every tab of the main screen is on screen, each label sized to its tab, each tab one node |
| #41 | #51 | A Piper chunk is queued ahead like an engine's: held until its turn, taken back or stopped with it |
| #42 | #52 | Every engine is held by a client of ours; nothing of ours binds another app's engine; Piper binds at load |
| #43 | #53 | A Piper voice ONNX Runtime cannot open is never installed; the release ships the smaller ONNX Runtime, checked |
| #44 | #54 | Piper's voice folders: nothing unfinished stays, a voice being downloaded is never touched |
| #45 | #55 | The Test button waits for a starting engine on Voice setup, never on the synthesis thread |
| #46 | #56 | The log file is set as the process starts, whichever component starts it |
| #47 | #57 | No engine is added to the pool before the startup walk has built it |
| #48 | #58 | ONNX Runtime's telemetry classes are not kept; its provider stays out of the manifest |
| #49 | #59 | The eSpeak NG dictionaries ship as their sources and the phone compiles them into the build's files |
| #50 | #60 | A chunk on its way to an engine is always somewhere, and never goes back into the next utterance |
| #51 | #61 | The GitHub APKs are recompressed by the SDK's zipalign -z, compared entry by entry, and signed again |
| #52 | #62 | What a restart loads is what was saved: dedicated engines with every setting, the language list only once held |
| #53 | #63 | A screen brought back into a new process shows what was saved |
| #54 | #64 | A cancelled Piper download ends at once, and never meets another download of the voice |
| #55 | #65 | What a failure or an empty screen says is what is true |
| #56 | #66 | Announcements: Firebase never starts with the process; the topic follows the switch |
| #57 | #67 | Logging never changes which voice is loaded; the engine's first sound is timed only while logging is on |
| #58 | #68 | eSpeak NG is built smaller without being slower |
| #59 | #69 | eSpeak NG's data: the tables ship, a language comes with its voice |
| #60 | #71 | The scan's saved lists are data, never proof that an engine is alive |
| #61 | - | the advanced-detection flag starts OFF, where the store starts it and where the owner asked (this document has no entry for it) |
| #62 | - | a language is turned back on in one place, and that place clears both carriers (this document has no entry for it) |
| #63 | #62 | What a restart loads is what was saved: dedicated engines with every setting, the language list only once held |
| #64 | #72 | The notification switch never claims ON without a foreground service, and its default has one source |
| #65 | - | every baseline row is a figure, a direction, an owner, what it counts and a way to zero, for a harness the push list runs (this document has no entry for it) |
| #73 | #73 | The client is answered before the synthesis thread is released |
| #74 | #74 | A clearing node is the LAST semantics modifier in its chain |
| #75 | #75 | A request that is dropped is answered, never left silent |
| #76 | #76 | The per-stage marks are written, reported and printed |
| #77 | #77 | A notification's small icon is the app's own drawable |
| #78 | #78 | No language, ISO-map or notification work in the utterance |
| #79 | #79 | Whose stop it was is decided by generation, never by asking the client |
| #80 | #80 | The engine says what it can do offline, the platform's way |
| #81 | #81 | Whether we are in the foreground is asked, not remembered |
| #82 | #82 | Which app is in front is the usage history, and no caller read runs on the utterance path (REVERSED 2026-12-30) |
| #83 | #83 | The reading key is built from the caller's language, not the phone's |
| #84 | #84 | The route the one switch decides is the platform's (the reader record this rule held was REVERSED 2026-12-30) |
| #86 | #86 | The package manager's flags calls go through one place |
| #87 | #87 | A notification's level and sound are the channel's |
| #88 | #88 | A thread-safe collection is the platform's concurrent one |
| #89 | #89 | The download notice is drawn from the download map |
| #90 | #90 | An announcement is kept before it is announced, the answer is per message, and the sender chooses the way |

Three checker labels have no entry in this document at all - the advanced-detection default, the baseline rows, and a
language turned back on clearing both carriers. They are rules the gate enforces and this list does not describe, which
is the same defect from the other side: a rule nobody can read is a rule only the checker knows.

---

## 1. Every language-list rebuild must push the language sets

**Rule.** Any code that does `LangStore.languages.clear()` followed by
`addAll(...)` must call `EasyVoiceTtsService.pushLanguageSets()` immediately
afterwards.

**Why.** `pushLanguageSets` is AutoTTS's `s0()`. It recomputes the enabled-ISO
set from the *live* list and hands it to `NativeEngine.setLanguageHints`, which
rebuilds the two per-script tables the native detector steers CLD2 with. AutoTTS
does this at **all eleven** of its rebuild sites, inside the same
`synchronized` block, without exception. A rebuild that does not push leaves the
detector hinting at the previous list.

**Check.**

    grep -rn "languages.addAll\|languages.clear()" app/src/main/java

Every hit must have a `pushLanguageSets()` next to it. The six current sites are
`EngineFinder`'s scan completion, `LanguagesActivity`'s `loaded` block,
`ModesScreen.rebuildLanguagesFor`, `VoiceRows.kt voiceLanguageLabels`,
and the service's `loadAllSettings` and `reloadLanguagesIfMissing`.
`LangStore.loadLanguages` is exempt: it is not a rebuild site of its own, and
both of its callers push.

**When it was broken.** The startup scan rebuilt the whole list and never
pushed, so on a first run the detector had no hints at all.

**The other half of the rule.** A mere *toggle* does **not** push. AutoTTS's
select-all / clear-all / row tap change the disabled flag and call `n.y()`
(persist) only. Do not add a push there.

---

## 2. Hints move only on a rebuild; detect sets move every utterance

**Rule.** `pushLanguageSets()` (= `s0()`) sends **both** the detect sets and the
hints, and may only be called where the list was just loaded or rebuilt.
`pushDetectSetsOnly()` is the per-utterance call and must never send hints.

**Why.** The hints steer the detector — CLD2 takes them as its per-script
language hint is derived from that list — so it decides which
languages may be named at all. `LangStore.languages` is a shared static that the
settings screens rebuild, and **not always whole**: `dualLangList` is two
entries, and `voiceLanguageLabels` uses `onlyEnabled = true`. Re-deriving the
hints per utterance therefore lets one visit to a settings screen leave the
detector on a two-language hint set for the rest of the process.

There is no `s0()` anywhere in AutoTTS's `onSynthesizeText`.

**Check.** `pushLanguageSets` must not appear anywhere in `onSynthesizeText` or
anything it calls per utterance.

**When it was broken.** Reading changed in every mode after one visit to the
Configuration screen.

---

## 3. Never hold `LangStore.languages` while taking another lock

**Rule.** Inside `synchronized(LangStore.languages) { … }`, do not take the
service monitor or any other lock.

**Why.** `onSynthesizeText` runs on the synthesis thread and reaches
`reloadLanguagesIfMissing`; `onLoadLanguage` is a `TextToSpeechService` override
that Android also calls on **binder** threads and which takes the service
monitor and then `languages` (inside `localeFor` / `engineFor` / `variantFor`).
Two threads taking the same pair in opposite orders is a textbook ABBA deadlock,
and when it lands **speech simply stops with no error anywhere**.

AutoTTS cannot have this: its `P()` holds only the list monitor and `e0()`
re-enters the same one.

**Check.** `tools/check/nested_locks.py`, which is brace-aware. A flat
`grep -A 12` cannot do this one: the correct shape and the deadlocking shape are
three lines apart and look almost identical —

    val missing = synchronized(LangStore.languages) { … }   // correct: read the
    if (!missing) return                                    // guard inside,
    synchronized(this) { LangStore.loadLanguages(ctx) }     // reload OUTSIDE

    synchronized(LangStore.languages) {                     // deadlock
        synchronized(this) { LangStore.loadLanguages(ctx) }
    }

— so a window-based grep reports the working code as a violation. It did.

**When it was broken.** Speech stopped intermittently with nothing in the log.

---

## 4. Settings live in statics, never re-read from prefs at runtime

**Rule.** The synthesis path reads only the companion statics. No read of the
stored settings may happen per utterance, per chunk, or on any control the user
can press right after changing a setting.

**Why.** Prefs hold what was last *persisted*; the statics hold what the user
has just *chosen*. They converge only when `persistAll` runs. AutoTTS loads
every setting into a static once and the synthesis path re-reads nothing.

**Check.** Look only at the synthesis path — `onSynthesizeText` and the
`speakChunk` loop inside it, which is everything between the `SYNTHESIS` and
`SHUTDOWN` banners:

    awk '/\/\/  SYNTHESIS /,/\/\/  SHUTDOWN/' \
      app/src/main/java/com/sachinbaria/easyvoice/EasyVoiceTtsService.kt |
      grep -oE "LangStore\.prefs\(|LangStore\.loggingEnabled\(|settingsStore"

That must print **nothing**: the section may not read the DataStore snapshot
(since 2026-10-07 the settings are DataStore). Outside it the settings are read
once, by `loadAllSettings` calling LangStore's loaders (`loadModeLangs`,
`loadMode`, `loadFlags`), which fill the statics.

**When it was broken.** Four times: `onLoadLanguage` reading `auto_mode_language`,
the dual branch reading `dual_mode_language`, `onSynthesizeText` re-reading the
scanned languages per utterance, and the Test path reading a locale back with
`getLocaleForLangPkg`.

---

## 4b. The settings UI reads and writes the statics, never the preferences

**Rule.** No file but `LangStore.kt` may name a setting's key — the mode, the
mode languages, the number/punctuation/emoji modes, the Advanced flags, the
Backup TTS set, the logging switch and the service's last-logged exit. A screen
reads `EasyVoiceTtsService.<flag>` and writes it back; LangStore's loaders are
the only readers of those keys and its persist functions the only writers. The
logging switch is saved the moment it changes (`LangStore.persistLogging`, as
AutoTTS's `c3.p` does) and read first by `MainActivity` and the service
(`LangStore.loggingEnabled`) to seed the logger.

**Why.** This is #4 seen from the other end, and it is AutoTTS's own design:
`c3.k` assigns `AutoTtsService`'s fields directly and `c3.n.v()` persists them
later, at `onPause`. Preferences hold what was last **persisted**; the statics
hold what the user has just **chosen**; the two converge only when `persistAll`
runs. A screen that reads a flag back out of preferences therefore shows the
value from before the current edit while the service is already speaking with
the new one — the "the UI says X but it speaks Y" bug class recorded in #4.

The owner asked for it in these words on 2026-09-02: *"sab kuchh static rakho …
static wala bahut andar hi andar apply ho jata hai"*.

**Check.** `tools/check/invariants.sh` #4b, negative-tested in `selftest.sh` by
making `AdvancedScreen` read the `keep_alive_mode` key from the DataStore
snapshot.

## 4c. The settings are DataStore and nothing else

**Rule.** No old key-value store anywhere in the app or its tests — no store of
its own, no migration out of it — and the settings read is exactly the DataStore
guide's: catch the `IOException`, emit `emptyPreferences()`, no second read.

**Why.** The owner, 2026-10-08: *"shared preferences, retry ... kuchh bhi purana
nahin rakhna"*. Every build since 2026-10-07 had already moved the old file
into DataStore, so the migration code had nothing left to move.

**Check.** `tools/check/invariants.sh` #4c (comments stripped), negative-tested
in `selftest.sh` twice: a screen opening the old store, and a `.retry(1)` put
back into `LangStore.prefs`.

## 5. `announceForAccessibility` is banned

**Rule.** Never call `View.announceForAccessibility` or dispatch a
`TYPE_ANNOUNCEMENT` event.

**Why.** Android 16 deprecates both. The documented replacements are
`Activity.setTitle()` and `ViewCompat.setAccessibilityPaneTitle()` for a
significant UI change, `setAccessibilityLiveRegion()` for a critical one (used
sparingly), and `setError()` for errors.

**Check.** `grep -rn announceForAccessibility app/src/main/java` must be empty.

---

## 6. A label must never contain its own role word

**Rule.** No user-facing label or `contentDescription` may contain "button",
"tab", "switch", "checkbox", "slider", "dropdown", "menu" or "radio", and none
may contain state ("checked", "selected") either.

**Why.** The accessibility service appends the role itself, so "Main Settings
Tab" is announced as "Main Settings Tab, Tab 1 of 2". State belongs in real
semantics — `selected`, a `ToggleableState`, or `stateDescription` — which is
also what Google's `RedundantDescriptionCheck` enforces.

**Check.** `tools/check/invariants.sh`. It looks only at
`contentDescription =` and `stateDescription =` assignments, with comments
stripped — ordinary prose on screen may of course say "no voice is selected",
and several comments quote the very strings the rule forbids, because that is
where the rule is written down. A broader grep flags all of those.

**There is no exception left.** The Languages screen's filter chip used to be
carved out of this check: its visible label was "Show selected", and WCAG 2.5.3
Label in Name meant the state word could not be removed from the accessible name
without also changing the text on screen. On 2026-09-02 the owner asked for the
accessibility attributes to be put right everywhere, so both became
**"My languages"** together and the `grep -v` came out of `invariants.sh`.
A chip already publishes `selected`, so the state is announced once now instead
of twice. Do not add another carve-out: if a label genuinely has to carry a
state word, that is a wording decision and belongs to the owner.

---

## 7. A merged Compose node needs the name on the node itself

**Rule.** Any `clickable` / `toggleable` / `Button` / `DropdownMenuItem` that
merges children must carry
`Modifier.semantics { contentDescription = <label> }`, and the visible `Text`
inside it must carry `Modifier.clearAndSetSemantics { }`.

**Why.** Compose's accessibility delegate skips both the `text` and the
`contentDescription` of a node that merges its descendants *and* has children.
TalkBack walks the fake child nodes and copes; a screen reader that only
inspects the focused node announces the bare role. The owner hit exactly that:
a dropdown that read "button, button, button".

Use `clearAndSetSemantics`, **not** `hideFromAccessibility()` — that one is for
occluded content, and its own KDoc says so.

---

## 8. Never put a lazy list inside a `DropdownMenu`

**Rule.** A `DropdownMenu` may contain only a plain `Column` of
`DropdownMenuItem`s.

**Why.** `DropdownMenu` sizes itself to its widest item, i.e. it asks for an
intrinsic width, and a `LazyColumn` is a `SubcomposeLayout` that cannot answer —
it throws. The exception message suggests adding a size modifier; that was tried
and it crashed again. Because a plain `Column` supplies no collection info,
`collectionInfo` / `collectionItemInfo` are declared by hand so TalkBack can
still say "item 5 of 137".

---

## 9. A list's `collectionInfo` counts everything in it

**Rule.** A `LazyColumn` that represents a list must contain **only** the rows.
Headers, paragraphs, search fields and button rows go above it.

**Why.** `LazyLayoutSemanticState` reports `rowCount = totalItemsCount`, so a
header inside the list makes it announce the wrong count and puts every row's
index out by one. The Languages screen once reported 141 items for 137 languages.

---

## 10. Wrap, never replace, a Compose or View background

**Rule.** Do not assign a bare `GradientDrawable` to a button's background; wrap
it in a `RippleDrawable`.

**Why.** Replacing the background removes the ripple, and with it the visible
pressed and focused state that WCAG 2.4.7 asks for.

---

## 11. Do not delete an announcement because the framework "should" supply it

**Rule.** Do not remove an accessibility announcement on the theory that a
component publishes it — verify on the device first.

**Why.** The tab position was removed on the belief that Material's `TabLayout`
supplies collection info; on the owner's device nothing was announced at all.
It is back, as `"<title>, N of M"` without the word "tab".

---

## 12. The workflow file must stay far under 500 KB

**Rule.** `.github/workflows/build.yml` must remain small.

**Why.** GitHub's limit is **512,000 bytes per workflow file**, and over it a run
is **created and numbered but never parsed**: it sits `queued` forever with zero
jobs, never reports a `startup_failure`, and the cancel endpoint answers HTTP
500. There is no error message anywhere. This cost two separate debugging
sessions.

**Check.** `wc -c .github/workflows/build.yml` — currently about 11 KB, and now
that the sources are checked in as real files rather than embedded in a
generator there is nothing that can grow it.

---

## 17. An activity that persists must load first

**Rule.** Any activity whose `onPause` calls `LangStore.persistAll` must call
`LangStore.ensureLoaded(this)` in `onCreate`.

**Why.** AutoTTS has one settings screen, `NewSettingsActivity`, and it does
both: `onCreate` loads, `onPause` calls `c3.n.t`, which is `persistAll`
call-for-call and in the same order (`w`, `C`, `B`, `v`, `x`, `u`, `z`). We
split that screen into four activities, **all four persist and only
`MainActivity` loads**. That asymmetry is ours, not AutoTTS's.

Android restores the **top** activity of a task after the process is killed, not
the whole stack, so `ModeSettingsActivity`, `LanguagesActivity` or
`VoiceSetupActivity` can each come back in a process where nothing has loaded —
`modeInt` 0, every mode language `""`, every Advanced flag `false`, all at their
declared defaults. Their `onPause` would then write **all of that** over the
user's real settings. A silent wipe, on the owner's only TTS engine.

It has not bitten constantly only because the TTS service usually lives in the
same process and its `onCreate` has already run `loadAllSettings`. That is luck,
not design.

**The load must be guarded, not unconditional.** Reloading over a *live* edit is
its own bug — the one where the service kept routing to the previously stored
language while the UI showed the new one (see #4). `ensureLoaded` returns
immediately when `EasyVoiceTtsService.autoLang` is non-empty, which is exactly
the marker the service's `loadAllSettings` guards `loadModeLangs` with: it is `""` only before anything has
loaded, and both loaders end with `ifEmpty { deviceIso3 }`, so it can never be
empty afterwards.

**Check.** `tools/check/invariants.sh` #17.

**A checker asleep, caught by the selftest.** The first version of this check
grepped the file without stripping comments, and the line above each call reads
"see `LangStore.ensureLoaded`" — so deleting the call left the comment matching
and the check still said ok. It strips comments and counts matches now, like #6.
That is the second time this exact trap has been hit; `selftest.sh` found both.

---

## 16. CLD2 is the only detector — CLD3 must not come back

**Rule.** No `cld3*`, `useCld3*`, `NNetLanguageIdentifier` or `isRomanisedTag`
symbol in `tts_engine_core.cpp` or the service, and no `cld3` / `protobuf` /
`protoc` in `CMakeLists.txt` or `build.yml`. Both halves are checked by
`invariants.sh` and both are negative-tested in `selftest.sh`.

**Why.** CLD3 was removed on 2026-09-02 at the owner's instruction, after they had
tested it on their own device for days. This invariant used to say the opposite
thing — that an unreliable CLD3 answer must never reach a span — and it grew three
guards of its own (a reliability flag, a wrong-script rejection, a squeeze gate).
All three are gone with the arm they protected.

**The measurement that ended it**, twelve real Hindi and Marathi sentences cut to
rising byte prefixes through `FindLanguage`:

| bytes | Hindi right | Marathi right | combined |
|---|---|---|---|
| ≤20 | 33% | 67% | **50%** |
| ≤40 | 50% | 50% | **50%** |
| ≤60 | 50% | 83% | **67%** |
| ≤80 | 83% | 100% | **92%** |
| ≥100 | 100% | 100% | **100%** |

Below about 80 bytes CLD3 is a coin toss between the two, **in both directions** —
a real Marathi label is answered Nepali as readily as a Hindi one is answered
Marathi. UI labels and button names, which is most of what a screen reader speaks,
live entirely in that range. CLD2 scores 24 of 25 on the same corpus at every
length. Seven attempted fixes were measured and every one made some user worse;
they are written up in CLAUDE.md under the three CLD3 report sections.

**Do not reintroduce it to "give the user the choice".** The choice was measured
and it was a bad one, and the switch cost the APK the protobuf runtime, nineteen
translation units, a protoc download per CI run, and 12x on the detection path.

---


## 20. The span emitter has three parts nobody would guess from the Java

**Rule.** `emitScriptSpan` must keep all three of these. They are not visible in
any `.java` file — `clsCLD2.nativeGetLanguages` is a `native` declaration, and
everything below lives in `getLanguageSpans` at **0x65392c** in
`lib/arm64-v8a/libcld2.so`.

**1. Script 0 falls back to the LATIN language, not to `"un"`.** Case 0 of the
26-entry jump table starts at `"un"` with `latin = TRUE`, and then:

```
653f00: ldr  w8, [x8, #0x2b4]   ; how many hint codes are set
653f04: cmp  w8, #0x1
653f08: b.lt 0x6544c0           ; none -> keep "un"
653f10: ldr  w0, [x8, #0x564]   ; scriptLanguageFallback[1], the LATIN slot
653f14: cmp  w0, #0x1a          ; UNKNOWN_LANGUAGE
653f18: b.eq 0x6544c0           ; no Latin language enabled -> keep "un"
653f34: bl   CLD2::LanguageCode
653f50: mov  x19, x0            ; the span's language is that code
```

Script 0 is a run in which nothing was classified: digits, ASCII punctuation,
spaces, emoji. So a bare number, a bare punctuation run and a bare emoji are
**named after the first enabled Latin language**, and `latin` stays true either
way. Answering `"un"` there is not equivalent: an unnamed span is resolved by
the caller with the *preferred* Latin language, a named one goes through
`c3.e.c` and the engine check first.

**2. The CLD2 answer filter tests FOUR candidates, not three.** In order: the
value `ExtDetectLanguageSummary` returns, then `language3[0]`, `[1]` and `[2]`,
each of the last three only when it is a real language covering at least one
percent. The compiler unrolled the loop into three identical blocks at
`0x654190`, `0x6542ac` and `0x654380`, reading `language3[0..2]` from
`x29-0x14/-0x10/-0xc` and `percent3[0..2]` from `x29-0x20/-0x1c/-0x18`.

Rank 0 is **not** a repeat of the summary above it. `CalcSummaryLang` in
`compact_lang_det_impl.cc` returns `language3[active_slot[1]]` when it decides
the top answer is English or FIGS boilerplate, and `UNKNOWN_LANGUAGE` when the
top language covers less than `kGoodFirstMinPercent` (26) of the text. In both
cases the summary can be a language the user has not enabled while
`language3[0]` is one they have, and skipping rank 0 sent the span to the
per-script fallback instead.

**3. `setLanguageHints` skips a code it cannot store, and stops at 64.**
`0x6535f4`: `sub x8, x0, #0x8 / cmn x8, #0x7 / b.lo <skip>` keeps a code only
when `1 <= strlen <= 7` — it has to fit an 8-byte slot with its NUL — and a
longer one is **skipped, not truncated**. `0x65373c` stops the loop once 64 have
been kept. Our comma list, which the per-script hint tables are derived from, is built
from the same accepted codes so the two detectors are steered by one list.

**4. In the script ladder, an ASCII letter means Latin and anything else means
"no information".** `0x653ae8`: `and w8, w8, #0x5f / sub w8, w8, #0x5b /
cmn w8, #0x1a / b.lo 0x653b88`, where `b.lo` is taken when the folded byte is
**outside** `[0x41, 0x5A]` and `0x653b88` is `mov w27, w3` — keep the current
script. A letter falls through to `mov w27, #1`. Ours had the ternary the wrong
way round. The branch is reachable only through an **overlong** UTF-8 sequence,
which is not hypothetical: `GetStringUTFChars` hands out modified UTF-8, where
U+0000 is `C0 80`. `utf16to8` emits that form too, for the same reason.

**5. The enabled ISO-2 set is ONE `HashSet` for the life of the process.**
`c3.n.f` is created once and `clear()`ed and refilled by `s0()`, never replaced.
A `HashMap`'s table never shrinks on `clear()`, so the iteration order of a
later refill depends on how large the set has ever been — and that order is what
decides **which 64** codes survive the cap in part 3 when more than 64 languages
are enabled. A fresh `HashSet` per call would always iterate at the small table
size and keep a different 64. `EasyVoiceTtsService.enabledIso2` is that set.

**Check.** was `tools/verify/cld3span/run.sh`, which went with CLD3 on 2026-09-02.
It was negative-tested by building the
harness with each change reverted:

| reverted | what the harness reports |
|---|---|
| script 0 | 6 failures, e.g. `bare number, en enabled: span 0 is un/latin=1, expected en/latin=1` |
| rank 0 | `French text, es+fr enabled: span 0 is "es", expected "fr"`, and three more |

The four rank-0 cases were **found** by building both ways and diffing, not
invented: with `{es, fr}` enabled, a French paragraph with a Dutch tail was
spoken in **Spanish** before the fix and in French after it.

---

## 21. `e0` reads until the first empty key, and `f0` always reaches setLanguage

**Rule.** `LangStore.loadLanguages` stops at the first empty `language_N` and
always replaces the list. `loadVoice`'s `setLanguage` fallback runs whenever no
voice matched the variant, not only when the engine reports no voices at all.

**Why, for the loader.** `AutoTtsService.e0()` is nine lines: read
`language_0` upward, break on the first empty string, then
`synchronized (c) { c.clear(); c.addAll(list); s0(); }`. Three things had been
added to ours that it does not have, and two of them were doing damage:

| added | what it cost |
|---|---|
| `while (index < 64)` | a device with more than 64 scanned languages lost every one past the 64th. The **service** reads this list, so `engineFor`, `n.n()` and the detect sets all missed them — and the next `persistLanguages` wrote the truncated list back over the stored one. |
| `emptyRun < 8` | reading past the terminator to tolerate a gap `persistLanguages` never leaves. When the list SHRANK, the stale keys of the longer one were still in prefs, and this read them back in. |
| two "keep the previous state" returns | `e0` clears and replaces even when it parsed nothing. |

None had a comment or a note anywhere; all three came in with the original
import.

**Why, for `f0`.** Its voice loop leaves with `break block32` only when a voice
**matched** the variant — success or failure alike. A list that contains no
voice by that name falls straight through to

```java
if (!this.Z(locale, object4)) { ... setLanguage(locale) ... }
```

and so does a null list. Ours had made that fallback the `else` of
`voices != null`, which cut off the first of the two cases: with a stored
`_variant` naming a voice the engine no longer has — renamed or dropped by an
engine update — AutoTTS still moves the engine to the right **language**, and we
left it wherever it happened to be.

**And `g0`.** It compares the wrapper's locale unconditionally; the wrapper's
locale can be null, and `n.e(null)` is `"zxx"` while `n.d(null)` is `""`.
Skipping the comparison on null is not the same test.

**Check.** Not grep-able — read this entry. The loader is nine lines; keep it
that way.

---

## 22. A popup is not checked unless a test opens it

**Rule.** Every menu, dialog and conditional block of the UI needs its own
`AccessibilityChecksTest` case. Rendering a screen checks only what is on it.

**Why.** `enableAccessibilityChecks()` runs Google's Accessibility Test
Framework, but only over the view that is actually there. A `DropdownMenu` is a
separate window that does not exist until something opens it, so
`onRoot().tryPerformAccessibilityChecks()` cannot see it — and the language
dropdown is the control a blind user spends the longest in, because it can hold
every language the installed engines speak.

The way in is that the checks also run **before every action performed through
the test API**. So a click on the anchor checks the screen behind the menu, and
a click on something *inside* the open menu checks the menu's own view:

```kotlin
rule.onNodeWithContentDescription("Select secondary language, Hindi (hin)").performClick()
rule.onNodeWithContentDescription("Gujarati (guj)").performClick()   // checks the OPEN menu
```

Four cases cover what was invisible: the language dropdown, the specific-language
dropdown (a screen **state** — it only exists when the mode int is 3, and none of
the four mode-settings cases render it), the per-language overflow menu, and the
required-engines dialog.

**The seed must reset the mode ints.** They are companion statics and survive
from one test to the next in the same process, so without a reset the tests
depend on the order JUnit happens to pick.

### What was checked by hand in the same pass, and is correct

- **`collectionItemInfo` is always the caller's job.** `LazyLayoutSemantics`
  sets `collectionInfo` on the lazy layout node and nothing else — the file
  contains no `collectionItemInfo` at all. So the hand-written per-row info in
  both the Languages list and the dropdown is required, and the section headings
  inside that `LazyColumn` do **not** claim a row of their own.
- **`collectionInfo` is also what makes a list escapable.** TalkBack's
  `Role.java` resolves a node carrying collection info to `ROLE_LIST`, which is
  in `FILTER_CONTAINER` and in the auto-scroll set, so container navigation can
  jump out of 137 rows.
- **Touch targets**: the only explicit sizes under 48dp in the whole UI are
  decorative icons inside larger controls — the 18dp chip check mark and the
  32dp app-bar image, neither of which is clickable.
- **`isTraversalGroup`** is true by default on scroll containers and Material
  surfaces, so the single-column screens need nothing.

---

## 23. Window size classes come from ONE place, and never from the device

**Rule.** Ask `evWindowSizeClass()` in `ComposeTheme.kt` and pass the answer down
as ordinary state. Never branch on `screenWidthDp`, a device type, an
orientation, or a hard-coded dp number.

**Why.** The adaptive guidance is explicit: *"Avoid using physical hardware
values for making layout decisions… the physical screen size isn't relevant"* —
split-screen, desktop windowing and a folded inner display all give the app less
than the screen — and *"a layered approach confines display size logic to a
single location instead of scattering it across your app in many places that
need to be kept in sync."*

**Use `currentWindowAdaptiveInfoV2()`, not `currentWindowAdaptiveInfo(...)`.**
The developer.android.com page still shows the older one with a
`supportLargeAndXLargeWidth` flag; androidx's own `api/current.txt` marks that
overload `@Deprecated` and lists V2 as the replacement. It landed in adaptive
`1.3.0-alpha10` and is in `1.3.0` stable, which is what is declared. **Read the
API file, not the doc page** — that is how this one was caught.

The breakpoints are named constants, never literals:

| constant | dp |
|---|---|
| `WIDTH_DP_MEDIUM_LOWER_BOUND` | 600 |
| `WIDTH_DP_EXPANDED_LOWER_BOUND` | 840 |
| `WIDTH_DP_LARGE_LOWER_BOUND` | 1200 |
| `WIDTH_DP_EXTRA_LARGE_LOWER_BOUND` | 1600 |
| `HEIGHT_DP_MEDIUM_LOWER_BOUND` | 480 |
| `HEIGHT_DP_EXPANDED_LOWER_BOUND` | 900 |

**`Dp.Unspecified` cannot be compared with `==`.** It is `Dp(Float.NaN)` and
`Dp` is a value class whose `equals` compares the floats, so `x == Dp.Unspecified`
is **always false** — NaN never equals NaN. The idiomatic test is `isUnspecified`;
`evContentMaxWidth()` returns a nullable `Dp` instead, which needs no trap
knowledge at all. This was written the wrong way once and caught before it shipped.

**Why the content column does NOT grow past 840dp.** It is a single-column
reading measure. Material's answer to a wider window is a second **pane**, not a
longer line, and stretching one settings row across a 1600dp desktop window is
the thing the large-screen guidance warns about. If a two-pane layout is ever
wanted, that is a navigation change and needs the owner's decision first,
because it changes how the screen reader traverses the app.

---

## 24. `TabRow` is deprecated — the app's tab strip is `PrimaryTabRow`

**Rule.** Use `PrimaryTabRow` for the app's top-level destinations, and
`SecondaryTabRow` only for tabs nested inside one of them.

**Why.** In material3 **1.4.0** — the version Compose BOM `2026.08.00` pins —
`TabRow` has exactly **one** overload and it is `@Deprecated`, while
`PrimaryTabRow` and `SecondaryTabRow` are current. Checked against
`compose/material3/material3/api/1.4.0-beta01.txt`, not against androidx-main,
which is a later version and deprecates things ours has not reached yet.

**Everything else we call is current, and the rest of the "deprecated" counts in
that API file are a trap.** `Text`, `IconButton`, `TopAppBar`, `DropdownMenu` and
`CircularProgressIndicator` each list deprecated overloads, but those are
**binary-compatibility shims** — the previous parameter lists, kept so old
bytecode still links, hidden from Kotlin source. A call using named arguments
binds to the current overload on its own. Do not "migrate" them.

Checked and current in 1.4.0: `Button`, `OutlinedButton`, `TextButton`,
`IconButton`, `Icon`, `Text`, `Surface`, `Scaffold`, `TopAppBar`, `Tab`,
`ListItem`, `Checkbox`, `RadioButton`, `Switch`, `Slider`, `FilterChip`,
`AlertDialog`, `DropdownMenu`, `DropdownMenuItem`, `OutlinedTextField`,
`ExtendedFloatingActionButton`, `CircularProgressIndicator`.

---

## 15. Two things look dead to a text scan and are not

**Rule.** Never delete these on the strength of a grep.

**`import androidx.compose.runtime.getValue` / `setValue`.** Fourteen of these
across seven files, and no occurrence of either name anywhere in the bodies.
They are the **operator imports Kotlin needs for property delegation** — every
`var x by remember { mutableStateOf(…) }` compiles to `getValue`/`setValue`
calls the compiler resolves through the import, not through anything written in
the file. Removing them does not tidy the file; it fails the build. The seven
files use `by remember` between 1 and 12 times each.

**A parameter used only inside a string template.** `openPlayStoreFor(pkg)`
reads `pkg` only in `"market://details?id=$pkg"` and the https fallback, so any
scan that blanks string literals before counting identifiers reports the
parameter as unused. It is not.

**Why this is written down.** A dead-code sweep on 2026-08-26 produced exactly
these two as its only "findings" outside real dead code. Both were false
positives from the same cause — the scanner strips comments and strings so that
braces and prose cannot skew the counts, which is right for finding dead
functions and wrong for anything the compiler resolves implicitly or that lives
inside a `"…"`. The genuinely unused import that same sweep found,
`android.text.Spanned`, was removed only after `tools/check/kotlin-typecheck.sh`
showed 1135 errors before and 1135 after, with no new error text.

---

## 14. A log tag is `EasyVoiceLogger.TAG`, or `"TTS"` at AutoTTS's own sites

**Rule.** Every `EasyVoiceLogger` call passes `EasyVoiceLogger.TAG`, except the
two that pass the literal `"TTS"`.

**Why.** AutoTTS logs under exactly two tags, counted across the whole 5.7.7.26
decompile: `"AutoTTS"` at 133 call sites, and `"TTS"` at six — the three
audio-focus lines (three audio-focus sites in `AutoTtsService`), the focus request, and the two notification-permission lines in
`c3/k.java`.
Ours mirrored all six message-for-message until 2026-10-15, when the audio
focus request went (the screen reader takes focus for its own speech); the two
notification-permission lines remain. `EasyVoiceLogger.TAG` is `"EasyVoice"`,
our counterpart of `"AutoTTS"`, so any *other* literal is a mistake.

**Check.** `tools/check/invariants.sh` #14, comments stripped.

**When it was broken.** `LangStore.localeFor` and `variantFor` shipped
`debug("TAG", …)` — the name of the constant, written as a string. AutoTTS
passes `"AutoTTS"` at both (`AutoTtsService.T` and `.U`), so this was a plain
typo, and it wrote the word `TAG` into the log file the owner attaches when
reporting a problem.

---

## 13. Do not "improve" a copied AutoTTS quirk

Several oddities are deliberate. Removing them is a behaviour change:

- the variant list sorts `[1, n-1)`, leaving the **last** entry unsorted;
- Google mode's language spinner uses a filtered adapter with an unfiltered
  index, so the selection is off by the filter;
- "Select all" ticks the filtered view but clears `disabled` on the whole list;
- the smart-number keyword set **was** built once per process and never rebuilt,
  because AutoTTS's `d0.j` is assigned in exactly two places and nothing clears
  it. **This one is a deliberate DEPARTURE since J-48 (2026-12-23):** the list is
  now cached on the hint string it was built from, so a language enabled after the
  first number was read contributes its keywords. AutoTTS's behaviour here was the
  defect the owner reported -- a phone number in a newly enabled language grouped
  as ordinary digits until the process restarted -- and the keyed cache is correct
  by construction rather than by remembering to invalidate it. Every other quirk
  in this list stands;
- `detectLanguageAggregate` uses a plain `HashMap`, because a tie is settled by
  bucket order and AutoTTS gets `HashMap`'s, not insertion order;
- `commit()` rather than `apply()` in the storage code.

The deliberate **departures** from AutoTTS are the whole user interface (the
owner's decision), the `_disabled` default which starts languages cleared instead
of ticked, and -- since J-48 -- the smart-number keyword cache above.

**Parity governs BEHAVIOUR, not vestiges.** A piece of code that is dead in
AutoTTS and dead here -- no reader, no answer changed, no ordering, no log line --
is not a quirk to preserve; it is a vestige, and deleting it makes this code say
what it does instead of inviting the next reader to keep it in step by hand. The
test is the answer, not the shape: if removing it changes no answer, no order and
no output, it may go. J-03 was the first under this rule (2026-12-23, the walk's
unread `googleEngineIndex`). What this does NOT license: anything on the list
above, anything whose removal changes a timing or an order, and anything whose
death is itself the documented decision. (This rule first named
`lastLoadedVoiceName` as that example; the field was removed from the code on
2026-12-23, so the example is history rather than a live exception --
`docs/jugaad.md` J-04 records it.)

---

## 85. Ask the platform first

**Rule.** For anything we implement, the preference is the platform's answer, and the platform is the main priority.
The owner, 2026-12-29, in his words: "आगे भी कुछ भी implement करेंगे तो preference हमारा platform से पूछना रहेगा.
हमारी main priority platform है." In practice it takes three shapes:

- the platform has an answer: use it;
- the platform has an answer and we already answer differently: replace ours, and say in the change what moved and
  what it changed for the person using the app;
- the platform has no answer: keep the guess, and write next to it that it is a guess, and why it is the one we chose.

**Why.** He judges the app by how it behaves on his phone, and he has concluded that the parts brought onto the
platform are the parts that behave. This is not a style preference; it is his explanation of why the app works.

**Check.** By reading, not by a checker. There is deliberately no grep for this rule: a gate that looks for the word
"platform" in a comment would pass on a tree that guesses everywhere, and that green would mean nothing.

**The limit, which is part of the rule.** Asking the platform is not always free. A platform answer can cost more than
the cached one it replaces — 0065's rebuild is once per change of the caller's language, and 0066's record is a settings
read where there used to be an attribute comparison — and he said the same thing himself: do not add latency to a thing
that is working. So the rule is "ask, then measure", not "ask at any cost": ask first, and when the platform's answer
is slower than what it replaces, measure it and say so, rather than skipping the question or paying for it silently.

**The second shape, worked example - a decision, not a failure to ask.** `onGetDefaultVoiceNameFor` (2026-12-29): the
platform has an answer and we keep ours. Its default normalises the ISO-3 locale and returns
`properLocale.toLanguageTag()` - "en", not "eng" - but only after
`if (onIsValidVoiceName(voiceName) == TextToSpeech.SUCCESS)`, so the validity check runs on the tag and not on the
ISO-3 name; `TextToSpeech.setLanguage` then passes that name straight to `service.loadVoice(...)`, without looking it
up in `getVoices()`. Our voices are named by their ISO-3 code, so adopting the default would leave the client holding a
name we never advertised: speech keeps working while `getVoice()` resolves that name against the voice list and returns
null (AOSP logs "getDefaultVoiceNameFor returned X for locale Y but getVoice returns null"). Two coherent variants were
open, and both were rejected as client-visible: rename every voice to its BCP-47 tag, or advertise each language twice,
under both names, which doubles the voice list in every picker. So the override stays, with this reason beside it in
the code. Asking the platform and then deciding against it is the rule working, as long as the reason is written where
the next person looks.

**The third shape - the platform has no answer we can reach.** `onStop` and the stop that lands on silence (2026-12-29,
0070). The stop signal is the platform's and `onStop` is where it arrives. The platform's early answer for an utterance
that has not started yet is the `SynthesisCallback` the framework hands us: `SynthesisSpeechItem.stopImpl()` calls
`stop()` on that item's own callback, and `PlaybackSynthesisCallback.start()` then answers `errorCodeOnStop()`. The only
way to read that answer before speaking is `start()`, and `start()` requires a sample rate. We do not state a rate: the
rate belongs to the engine or the voice we route to and never to us, which is why this service routes instead of
synthesising, so a rate here would be a number invented to satisfy a signature. So the platform cannot be asked, the
bookkeeping is ours, and the comment beside the flag says what it is a guess at. A limitation written down where the
next person looks is the third shape working; the same limitation left implicit is how 0064 happened.

**What it looked like when it was broken.** 0064 answered "is the caller a screen reader" from the AudioAttributes the
caller happened to send. A reader that sent none was read as "not a reader", which silently switched per-app voice off
for that reader's utterances, with nothing visible and nothing logged; 0066 replaced the guess with the platform's own
record (#84). The same evening two claims in this tree turned out bigger than their evidence — 0065's sentence about
the reading cache, and 0062's "TalkBack reads this flag", which holds only for Google's own engine: TalkBack returns
false for every other engine before it looks at any feature. Both were one question to the platform away.

---

## 18. A heading is a plain `Text`; never give a `Text` a `contentDescription`

**Rule.** A heading is exactly
`Text(…, modifier = Modifier.semantics { heading() })` — the shape
developer.android.com's semantics page gives as its own example. Do not merge
it, and do not add a `contentDescription`.

**Why.** A `Text` is a **leaf**. Compose's delegate calls `setText(node, info)`
unconditionally, so the node already carries its name and is already focusable;
merging a leaf buys nothing. And on `contentDescription` the api-defaults page
is explicit: it *"is mainly meant to be used for graphic elements, such as
images. Material components, like `Button` or `Text`, and actionable behaviors,
like `clickable` or `toggleable`, come with other predefined semantics"*. In the
View API a `contentDescription` **overrides** the text, so on a `Text` it can
only replace a label that was already correct.

**The opposite case is #7, and it is not this one.** A node that merges
descendants *and* has children has its `contentDescription` moved into a fake
leaf child, and `info.text` read from an unmerged config that is empty — so
there the explicit name is required, and that one was verified on a real device
and by Google's Accessibility Scanner. Leaf and merged-parent are opposite
cases. Do not apply either rule to the other.

**When it was broken.** On 2026-08-27 the owner reported that headings were
spoken but never took focus. I diagnosed it as a merging problem, merged every
heading at the `Surface` and gave each a `contentDescription` — a fix aimed at
a cause I had not verified, which broke this rule everywhere at once. Reverted
the same day after reading the guidance, which prescribes the plain form the
code already had. **The focus report itself is still unexplained and still
open**: it must be reproduced on the device before anything is changed again,
which is #11's rule and was exactly what I skipped.

**Check.** `tools/check/invariants.sh` #18 parses each `semantics { … }` block
and reports any that sets both `heading()` and `contentDescription`.
Negative-tested in `selftest.sh`.

---

## 19. The two accessibility warnings that are accepted, and why

`enableAccessibilityChecks()` throws on **ERROR** results only — that is the
framework's own default, not a setting of ours. Two of the thirteen ATF checks
report **WARNING** on this app, deliberately, and both were audited rather than
waved through.

**`DuplicateSpeakableTextCheck` on the mode-int radios.** Three radio groups on
a mode's settings screen — numbers, punctuation, emojis — each offer the same
four options, so twelve clickable rows carry four speakable names between them.
The check's own source says it warns when "two Views with the same text, and at
least one of them is clickable"; it has no way to see that each group sits under
its own heading. Naming the rows "Numbers, Auto language" and so on **does**
silence it, and that is exactly what the owner used and rejected on 2026-08-27:
with a heading already above each group, repeating the group name on all four
rows is noise. A radio group whose options repeat is the canonical case this
check cannot judge. The heading stays, the prefix does not.

**`RedundantDescriptionCheck` on "Show selected" -- CLOSED 2026-09-02.** The
chip's visible label contained "selected" while the chip also published the
`selected` state, so TalkBack said it twice; WCAG 2.5.3 Label in Name meant it
could not be fixed by editing the accessible name alone. The owner asked for the
accessibility attributes to be put right everywhere, so the visible label and the
name changed together to **"My languages"** -- which also describes what the
filter leaves on screen, where "Show selected" never did. This was the last
outstanding accessibility warning in the app.

**Everything else was measured, not assumed** (2026-08-27):

| check | result |
|---|---|
| `SpeakableTextPresentCheck` (the only ERROR-level one that could plausibly fire) | **36 of 36** clickable / selectable / toggleable nodes carry a name |
| `TouchTargetSizeCheck` | passes. M3 `Button` is 40dp tall but every one is built on the clickable `Surface`, whose modifier chain **begins** with `minimumInteractiveComponentSize()`, so the a11y bounds are 48dp. Our own rows are larger still: the radio rows are a `RadioButton` plus 24dp of vertical padding, and the list rows are `ListItem` at 56dp |
| `TextContrastCheck` | every text-on-background pair computed: 18.73, 16.48, 14.63, 14.64, 7.21, 10.31, 5.45, 16.48 — all above 4.5 |
| non-text contrast (WCAG 1.4.11) | control outline 11.02, tab divider 3.70, selected chip fill 3.44, switch thumb 7.21 — all above 3.0 |
| `EditableContentDescCheck` | the Languages search field carries no `contentDescription`; never add one |
| `TraversalOrderCheck` | no `traversalIndex` or `traversalBefore/After` anywhere, so there is no order to contradict |
| `ClickableSpanCheck`, `LinkPurposeUnclearCheck` | no links or spans in the app |

**One measurement that is a design question, not a violation.** The
`SectionHeader` bar (`primaryContainer` `#1B2A38`) is **1.28:1** against the page
(`#121212`). ATF does not flag it — `TextContrastCheck` compares text against
its own background, and the heading text on that bar is 14.64:1. The bar is a
grouping fill whose meaning is carried by the text on it, so it is the same
exemption already recorded for `surface` against `background`. Raising it would
make the header bars visibly lighter across the whole app, which is the owner's
call, not a correctness fix.

## 26. The utterance id handed to an engine must be unique per utterance

`speakChunk` builds it as

    val expectedId = "${utteranceId}_${myGeneration}_${chunkCounter}"

and the middle field is the whole point. Without it the id was
`"${utteranceId}_${chunkCounter}"` and **could not tell two utterances apart**:
`utteranceId` is a static read from the caller's params and is literally the
string `"null"` when the caller sets none, and `chunkCounter` is reset to 1 for
every utterance by the `if (currentChunk == 1) chunkCounter = 1` line directly
above. Two consecutive screen-reader utterances, which are one chunk each, both
spoke under `"null_1"`.

**Why it matters.** `setOnUtteranceProgressListener` is ONE volatile field per
`TextToSpeech` and the framework reads it **at dispatch time**, so when a screen
reader interrupts, the OLD utterance's callback is delivered to the listener the
NEW utterance installed -- carrying the new utterance's `callback` and
`chunkQueue` in its closure. `onStart`, `onDone` and both `onError`s therefore
begin with `if (id != expectedId) return`, and that guard is only correct
because the id is unique.

This was shipped once WITHOUT the generation, on 2026-09-03, and it broke
explore-by-touch outright: the stale callback matched and killed the utterance
that had not spoken yet. The check was right; the id was not.

**The id survives the round trip and an engine cannot change it** --
`TextToSpeech.speak()` passes it as its own AIDL argument rather than inside
`params`, and `TextToSpeechService` keeps it in
`UtteranceSpeechItemWithParams.mUtteranceId`, `protected final` on a private
framework class that every `dispatchOn*` reads. So a live callback always
matches and the guard can never hang the wait.

**The id is not enough on its own.** `onDone` posts the next-chunk step to the
main looper, and an interrupt in between means that runnable runs after the
utterance ended -- the id was true when we posted. So `synthesisGeneration` is
also compared at the top of `speakChunk`, the one place that pops `chunkQueue`
and speaks, and inside the posted runnable. **Any new callback or posted step on
the speech path needs one of the two guards**: the id where the engine hands it
back, the generation where it does not.

## 27. Every engine init owns its client

`TextToSpeech(ctx, listener, pkg)` is constructed at three sites -- twice in the
pool walk, once in `restoreEngine` -- and each passes a fresh
`arrayOfNulls<TextToSpeech>(1)` that its listener captures. **Never put the
in-flight client back into a shared field.** It used to be one
`initializingTts`, written by the pool walk AND by `restoreEngine` with no
mutual exclusion between them (both methods take `this`; neither `onInit`
does), so an engine dying mid-walk made the next `onInit` store the wrong
client and route one engine's utterances to another's voice.

The holder is a one-element array rather than a `val` because `onInit` can fire
**inline on the constructing thread** -- but only ever with ERROR, since the only
dispatch that can carry SUCCESS is inside
`SetupConnectionAsyncTask.onPostExecute`, which is always asynchronous. On the
inline ERROR path `cell[0]` is still null, and that is correct: the wrapper is
being marked `state = -1` and must not be handed anybody's client.

`EngineFinder.startEngine` uses the identical shape for the identical reason.

## 28. The user interface is PURE Jetpack Compose

Owner, 2026-09-10: *"full Jetpack Compose user interface chahie, koi XML Android
view ya fir kuchh bhi nahin."* It already is, and this rule exists so it stays
that way: the way it would come back is **one `AndroidView()` in one screen**,
and nothing on the screen would look wrong.

`invariants.sh` #26 fails the build on any of:

    res/layout*/                 an inflatable View layout -- no such directory
    android.view.*               ANY of it -- there is currently not one
                                 reference in the app or the test sources
    android.widget.*             except Toast (see below)
    setContentView( findViewById LayoutInflater AndroidView( ComposeView
                                 the four ways a View gets into a Compose tree
                                 or a Compose tree into a View one

Comments are stripped first, and that is **not** optional: `ComposeTheme.kt` and
`MainActivity.kt` explain in prose what the accessibility delegate writes into
`info.className`, and the words `android.widget.Button` in a sentence are not a
widget. Both cases are negative-tested in `selftest.sh` -- an added
`AndroidView`, and an added `res/layout/leak.xml`.

**`Toast` is the one exception, and it is deliberate.** Since API 30 a custom
toast *view* is deprecated and the system renders text toasts in its own
process, so `Toast.makeText(...).show()` is a system call like posting a
notification rather than a View this app inflates. There are five, and every one
of them is AutoTTS-mirrored feedback (the slider's `"<n> of <max>"`, the battery
hint, the scan failure, the Play Store fallback, the import and export errors).
**Moving them to a Compose `Snackbar` is possible under the UI carve-out and is
NOT free**: a `Snackbar` needs a `SnackbarHost` in scope, so `EngineFinder`'s --
which fires from an object with no composition around it -- would have to be
re-routed, and it changes what a screen reader announces on the feedback path
this project has already broken twice. Owner's call, not a tidy-up.

### What is XML and CANNOT be Compose, each verified rather than assumed

| file | what it is | why it stays |
|---|---|---|
| `res/drawable/*.xml` (22 icons) | icon **resources**, drawn by `Icon(painterResource(...))` | **Google's own current guidance.** developer.android.com's Compose images page says `material-icons` is *"no longer maintained or recommended ... contains an older look and feel and can also increase the build time of your apps significantly"* and recommends downloading the XML from fonts.google.com instead. Ours already are Google's own paths. |
| `mipmap-anydpi-v26/ic_launcher*.xml`, `drawable/ic_launcher_monochrome.xml` | adaptive and themed launcher icons | the **launcher** reads them, in another process |
| `values/styles.xml`, `values-night/styles.xml` | the **window** theme and the splash | the framework reads it at `setTheme` time, **before any composition exists** |
| `values/colors.xml` | feeds those themes | same |
| `values/strings.xml` | one string, `app_name` | read by the manifest and the launcher |
| `res/xml/tts_engine.xml` | `<meta-data android:name="android.speech.tts">` | **required** by `TextToSpeechService` |
| `res/xml/provider_paths.xml` | | **required** by `FileProvider` |
| `res/xml/data_extraction_rules.xml` | | **required** by the backup manager |
| `AndroidManifest.xml` | | required by Android |

None of those is a **View**. Every one is read by a platform component outside
this app's composition, and there is no Compose API that can replace any of
them.

## 29. Nothing may escape a framework entry point on the speaking path

Checked by `tools/check/invariants.sh` **#27**, negative-tested three ways in
`selftest.sh`.

**Written after the owner reported it for the fourth time** (2026-09-11:
*"achanak se bolna band ho jata hai"*). The first three rounds each found a
specific hole and closed it — the three exits that ended an utterance without
waking the wait, the terminal `state = -1`, and the utterance id that was not
unique. This one is not a hole, it is the class: **on the speaking path an
escaped `Throwable` is fatal rather than annoying**, and the three places the
framework calls into us are where it escapes from.

| entry point | what an escape does |
|---|---|
| **`onSynthesizeText`** | AOSP calls it from `SynthesisSpeechItem.playImpl()`, which `SpeechItem.play()` calls from a `Runnable` on **`SynthHandler` — a plain `HandlerThread` with no catch anywhere above it**. An uncaught `Throwable` there goes to the default handler and **kills the engine process**. The screen reader's `TextToSpeech` then loses its binding and stays mute until it re-initialises. |
| **`onStop`** | its last two lines are what unpark the screen reader's **one** synthesis thread. An escape above them leaves that thread with nothing left that can wake it — the device silent until our process is killed. |
| **the four `ServiceConnection` callbacks** | Android delivers every one on the **main looper**, so an escape is an uncaught exception on the main thread and therefore a process death. `onServiceDisconnected` is the worst: it both unparks a waiting synthesis thread (`onEngineProcessGone`) and recovers the engine (`restoreEngine`). |

So the shapes are fixed and the check enforces each one:

    onSynthesizeText   the override is NOTHING but a wrapper --
                       onSynthesizeTextImpl(...) inside try/catch (ex: Throwable)
    onStop             the two release lines are in a `finally`
    the four callbacks each carries its own `{ try { ... } catch (ex: Throwable)`

**`Throwable`, not `Exception`, and that is not fussiness.** The failures that
actually reach these points are **Errors**: `NoClassDefFoundError` from an API
above `minSdk` (two of those were real crashes, found 2026-09-10),
`OutOfMemoryError` raised by the JNI guards added the same day, and
`ArrayIndexOutOfBoundsException`/NPE from the races closed on 2026-09-10 and
2026-09-11. `catch (Exception)` would have held **neither of the first two**.

**Why this cannot be the "defensive" justification rule 5 forbids.** The test the
owner set for `releaseWaitWithoutSpeaking` applies unchanged: a guard that can
only fire on a path where speech has *already* become impossible costs nothing on
the happy path and cannot cut a live utterance short. Every one of these catches
does exactly what the neighbouring "this utterance cannot speak" exits already
do — release the wait, finish the callback — and none of them can run while
speech is healthy.

**The same rule extends to `EasyVoiceLogger`, and that one is not grepped.**
`writeLine` is reached from every thread in the app **including from inside these
catches**, so a throw escaping the logger would defeat the very guard that called
it. Its catch is `Throwable`, `rotate()` is inside the guard rather than beside
it, and `init()` — the first line of the service's `onCreate`, before
`super.onCreate()` — is guarded too. A diagnostic that can break the thing it is
diagnosing is worse than no diagnostic.

---

## 30. A flag that describes the `TextToSpeech` CLIENT must not outlive it
*(`invariants.sh` #28, negative-tested three ways in `selftest.sh`)*

`EngineWrapper` has two kinds of field. Some describe the **engine package** —
`pkg`, `state`, and the restore flags — and survive anything. Five describe **the
`TextToSpeech` object currently in `tts`**:

    voicesCache        the voice set marshalled out of THAT connection
    currentVoice       what mParams[KEY_PARAM_VOICE_NAME] resolves to on it
    currentVoiceKnown  whether we know the above without asking
    audioAttrSet       our accessibility attributes are in ITS mParams
    localeSet          setLanguage or setVoice has succeeded ON IT

Replace `tts` and every one of those becomes a statement about an object that no
longer exists. **A new `TextToSpeech` is a new binder connection with empty
`mParams`**, so none of them can be carried over.

**The rule, and it is one grep:** `tts` is assigned nowhere without
`forgetClientState()` beside it, and `forgetClientState()` clears the four that
belong to it. There are four assignment sites — both init listeners, both
restore branches.

**`audioAttrSet` is the deliberate exception, and the ORDER is why.** Both
listeners set it to `true` — unconditionally since 2026-12-30, when the force
switch went and the accessibility attributes became the answer on every path —
on the new client, immediately *before* they assign `tts` and call
`forgetClientState()`. Clearing it in there would therefore undo the value just
written and make the attributes dead on that engine, which is the exact bug
that clearing it was added to fix. It is reset at both listeners instead, and
`RestoreInitListener` sets it `false` before the status branch so the failure
path is covered too.

### Each field that was missed cost a real bug, and they got worse
- **`voicesCache`** (2026-09-02) — a stale list meant scanning the *old*
  connection's `Voice` objects. Wrong voice.
- **`audioAttrSet`** (2026-09-03) — stale `true` made the speak path skip
  `setAudioAttributes` on a client that had none, so "Force accessibility
  stream" was **dead on that engine for the life of the process**. AutoTTS
  leaves its `k0.h` stale here as well; clearing it was a recorded DELIBERATE
  DEPARTURE.
- **`localeSet`** (2026-09-16) — the worst, and the reason this is a rule rather
  than three separate fixes.

### Why `localeSet` was permanent silence rather than a wrong voice
`loadVoiceDedicated` opens with

    if (dedicated && wrapper.localeSet) return

which is AutoTTS's `h0` inverted (`if (!bl || !((k0)f.get(d)).f)`, noexc:1023)
and **stays** — the guard is parity. What was wrong is that the restore listener
cleared `voiceName`, `locale` and `audioAttrSet` and **not** `localeSet`, so a
freshly restored client arrived claiming a language had already been loaded into
it.

The damage is not that the language is skipped. It is that the guard returns
**before any `setLanguage` or `setVoice`** — and those two calls are the only
things in the app that can notice a client is dead, because their failure branch
is the only caller of `restoreEngine`. So:

| path | after a bad restore |
|---|---|
| `loadVoice` (dedicated OFF) | calls `setLanguage`, it fails, `restoreEngine` runs again — **self-healing** |
| `loadVoiceDedicated` (ON) | returns at the guard, calls nothing, notices nothing — **wedged** |

The wrapper stays at `state == 2` holding a client that can never speak,
`loadVoice*` keeps selecting it (they all match `state == 2`), and
`onEngineProcessBack` cannot help because it only acts on `state == -1`. Only
force-stopping the process clears it — which is exactly what the owner reported,
symptom for symptom, on 2026-09-11 and again on 2026-09-15.

**It also explains "as soon as I turned it ON".** Before the switch, every
wrapper has `localeSet == true` from the ordinary `loadVoice` path. The moment
dedicated engines goes on, that guard fires for *every* engine, so the
self-healing check above is disabled app-wide from that instant.

### The related lifetime bug fixed with it
`EngineWrapper.stop()` and `shutdown()` used to read `tts` **inside** the queued
runnable, i.e. when the worker ran it. `stopExec` is
`ThreadPoolExecutor(1, 5, 60s, unbounded LinkedBlockingQueue)`, and an unbounded
queue's `offer()` never fails, so `execute()` never reaches `addWorker` and the
pool can never grow past one — `maximumPoolSize = 5` is dead config and every
task runs strictly FIFO on **one** thread.

`restoreEngine` is the only site that reuses a wrapper: it queues `stop()` and
`shutdown()`, then builds a replacement, and the listener assigns the new client
on the main looper. With one stop already ahead in that queue, the pending
shutdown reads the field and **shuts down the brand-new client**. Both methods
capture the client at call time now, so they act on the client they were asked
about.

---

## 31. An engine wrapper must never reach a state no recovery path can see
*(`invariants.sh` #29, negative-tested eight ways in `selftest.sh`)*

The app has **exactly one** recovery path for a broken engine: `onEngineProcessBack`,
which fires when our keep-alive binding reconnects and acts on `state == -1`. So
`-1` must be what *"this wrapper has no usable client"* MEANS, at every site where
that becomes true. Anywhere else, the wrapper is invisible to recovery and that
engine is silent until the process is force-stopped.

Three ways in were found on 2026-09-16, **all permanent**:

| state reached | why nothing recovered it |
|---|---|
| **0** — a `TextToSpeech` constructor threw | `onEngineProcessBack` tests `-1`; `initAllEngines` runs once, from `onCreate` |
| **2** with a dead client, the ten-try cap spent | the cap refuses; `onStart` cannot reset it because a dead client never speaks |
| any — the global restore slot stuck | `restoreEngine`'s first guard then refuses **every** engine, for ever |

### The third one is the worst, and a comment was hiding it
`restoreEngine`'s own note claimed no clock was needed because *"RestoreInitListener
ALWAYS runs — every failure path in AOSP's `initTts` ends in `dispatchOnInit(ERROR)`"*.
**That is false**, read from AOSP rather than recalled:

    private boolean connectToEngine(String engine) {
        boolean bound = connection.connect(engine);
        if (!bound) { ...; return false; }
        mConnectingServiceConnection = connection; return true;      // no dispatch
    }
    ... if (connectToEngine(defaultEngine)) { mCurrentEngine = ...; return SUCCESS; }

`initTts` returns SUCCESS the moment `bindService` returns true and **dispatches
nothing**; the dispatch happens later, from `Connection.onServiceConnected` →
`SetupConnectionAsyncTask.onPostExecute`. Its `dispatchOnInit(ERROR)` is only the
fall-through for *"no engine could be bound at all"*. So when the bind **succeeds**
and the engine process never comes up — a Play Store update, exactly — `onInit`
never fires, and `TextToSpeech` has no timeout of its own.

`restoringIndex` is written in one place and cleared in two, both needing that
callback. It therefore stayed set for ever, and every later restore of **every**
engine answered `" -Restoring in progress..."`.

### The fix is EngineFinder's own shape, in the second place it was needed
`EngineFinder.startEngine` was repaired away from this exact shape on 2026-09-09
(owner override). `restoreEngine` now uses the same three pieces and the same 30 s:
a captured index, a one-shot `AtomicBoolean`, and a main-looper timeout that
`shutdown()`s the abandoned client — **AOSP's own way to prevent the late callback**,
since `shutdown()` while still connecting calls
`mConnectingServiceConnection.disconnect()` — marks the wrapper `-1` and releases the
slot. A callback that lands after the timeout releases its own client and returns
**without** touching `restoringIndex`, which would otherwise belong to a newer restore.

**No latency is added.** Nothing new waits; the timeout only stops abandoned work,
and it can only fire on a path where speech is already impossible.

### Two smaller holes closed with it
- **`onBindingDied` left the wrapper at state 2** holding a client bound to a process
  that was gone — which is what an engine *update* produces. (Since 2026-09-23 no
  death callback restores; `onEngineProcessGone` takes the wrapper to `-1`, and the
  restore is made from `onEngineProcessBack` — see the next section.)
- **`restoreEngine` compared a NORMALISED `wrapper.pkg` against the RAW package**
  `onServiceDisconnected` hands it. That is the identical defect fixed in
  `onEngineProcessGone` on 2026-09-11, one line below it in the same callback.

### 2026-09-23: one restore per episode, per engine, and only on an event
Owner: *"restore wala baar-baar try mat karaya karo, is vajah se hi problem ho rahi
hai ... ek bar mein sab restore ho jaaye."* The global slot (`restoringIndex`) and the
ten-try cap (`restoreCount`) are gone. Each wrapper carries three flags:

| flag | meaning | cleared by |
|---|---|---|
| `restoring` | a restore of this engine is in flight (state 1) | the watchdog, the constructor's catch, the listener's `finally` |
| `restoreSpent` | this episode's one restore is used | `onStart` (it spoke), `onEngineProcessBack` (process back), `packageReceiver` (installed/updated), `easyVoiceChosen` (Easy Voice chosen in the system's TTS settings, since 2026-11-19; until then `engineAnswered`, the scan reaching it) |
| `processGone` | the keep-alive binding saw the process die | `onEngineProcessBack` |

Read from AOSP (`TextToSpeechManagerPerUserService`): on an engine death the system's
session calls `onDisconnected` and then sets `mCallback = null`, so a dead client never
reconnects. One restore per death is needed, and exactly one. The death callbacks
therefore never restore (the old code restored there AND again from
`onServiceConnected`); they mark `-1` and wait. Every engine restores in parallel.
`invariants.sh` #29 checks each of those rules and `selftest.sh` breaks each one.

### 2026-11-11: our keep-alive binding is an event source, never a gate
Owner: *"Google TTS ... update ... scan Karke restore bhi nahin kar raha hai ... ram ko
clear Karke ... fir Chalna shuru ho jata hai"*. A restore used to wait until OUR
keep-alive binding saw the engine's process up (`processGone`, `engineProcessUp`), and
refused otherwise -- also right after the package was replaced and right after the scan
had read the engine through a fresh client. Read in AOSP main (`ActiveServices`): a bind
made while the package is frozen for its install is parked in `mPendingBringups` and is
brought up only by a `PACKAGE_CHANGED` for that package; a maker's auto-start control may
refuse one app starting another. Every client we build goes through the system's TTS
manager, which starts the engine itself, so:

| rule | where |
|---|---|
| an event that shows the engine can be reached -- its package installed / replaced / changed, an event during a failed restore -- restores **through the system** (`viaSystem`), not waiting for our binding (the scan's own two were taken out on 2026-11-19, below) | `enginePackageChanged`, `restoreFailed` |
| a language needing a `-1` engine our binding has not seen back gets **one** restore per episode through the system, **quiet** (the wrapper stays `-1`, so no utterance waits on an engine that may be mid-install); shares `needRetryUsed` with the spent-restore retry | `recoverEngineNotReadyMain` |
| a ready (2) client that refuses `speak()` and does not answer `getVoices()` through its own engine is dead (`clientIsDead`) -- before, the wrapper stayed 2 for ever when the load made no call | `speakRefused` |
| the scan finding our ready client silent says the same | `onLiveClientFailed` (EngineFinder) |
| a successful restore clears `processGone` and makes a missing or parked binding again, into the running process | `RestoreInitListener` |

Proof `tools/verify/restore` S10-S14; `EV_NEG=gate|noquiet|norefusal|nolive|nowait` each
FAIL (`gate` = the old rule: package replaced, scan answered, binding never back -> no
restore, 10 FAILED).

### 2026-11-19: the scan restores nothing; Easy Voice being chosen makes every engine ready
Owner: *"system se jo play karne wala Rakha Hai scanning ke time per vah Nahin Rakhna hai
... system ka jo Text tu speech output Mein jakar Ham Jab yah iji voice ko chalu karte hain
use time per hi yah sari prakriya Ho Jaani chahie"* -- and, asked, *"han bilkul kar do"*.

| rule | where |
|---|---|
| a scan reading an engine restores nothing (`onEngineAnswered` and the companion's `engineAnswered` are gone); an engine the scan finds that the pool lacks is added at `-1` and its keep-alive bound, and the process coming back restores it like any other | `EngineFinder.applyRead`, `onScanFinished` |
| `Settings.Secure.TTS_DEFAULT_SYNTH` turning INTO our package is "Easy Voice chosen": every engine's restore is handed back (`rearmRestore`), a `-1` one is restored through the system at once, the change is counted and the one scan is asked for (`EngineFinder.scanIfOwed`, which waits for a startup walk that is still running -- see #36) | `watchDefaultEngine`, `onDefaultEngineChanged`, `easyVoiceChosen` |
| a notification that leaves the value as it was (`recallScreenReader`'s, Settings writing the same engine) and a change to another engine do nothing | `onDefaultEngineChanged` |
| the scan finding our ready client silent still takes it out of use and asks for its restore (`clientIsDead`) -- that is a dead client found, not a restore made by the scan | `onLiveClientFailed` |

Read in AOSP's Settings (main): `TtsEnginePreferenceFragment.updateDefaultEngine` binds the
chosen engine (`new TextToSpeech(mContext, mUpdateListener, engine)`, so this service is
running) and only `onUpdateEngine(SUCCESS)` writes `TTS_DEFAULT_SYNTH`;
`SettingsState.Setting.update` returns false, and nothing is notified, when the value does
not change. Kept, deliberately: the package-event, process-back and language-needs-it
restores -- an engine update or a kill happens without anyone opening Settings.
Proof `tools/verify/restore` S11 and S14-S16 (`EV_NEG=nochosen|anychange|noscanask` each
FAIL 3); `tools/verify/scansched` (#36) has the chosen event in its random histories.

## 32. An interrupt must reach the utterance it was meant for
*(`invariants.sh` #30, negative-tested five ways in `selftest.sh`; behaviour proven by
`tools/verify/speakpipe`, four `EV_NEG` negatives)*

Owner, 2026-11-04: *"jaldi-jaldi swipe karta hai to ... pahla wala text bolna jari rakhta
hai fir dusra wala text bolata hi nahin hai jab tak pahla wala text band nahin ho jata ...
kabhi kabhar."* Read in AOSP (`TextToSpeechService`, identical in android-7.0.0_r1,
android-10.0.0_r1 and main), before anything was changed:

* `SynthesisSpeechItem.playImpl` sets `mSynthesisCallback` under its lock and only THEN
  calls our `onSynthesizeText`;
* `stopImpl`, on the reader's binder thread, calls `synthesisCallback.stop()` and then our
  `onStop()` as soon as that callback is set;
* `PlaybackSynthesisCallback.start()` answers `errorCodeOnStop()` once `stop()` has set
  `STOPPED`, before it makes an AudioTrack or queues anything.

Four windows lost a stop, and each is closed by one rule:

| window | what happened | the rule |
|---|---|---|
| the reader's next swipe lands before our first line | that line reset the flags: the stopped utterance spoke to its end, and the next waited in AOSP's queue behind it | `onStop` counts (`stopsSeen`); the reset compares it with the count at the last utterance's end and, if it moved, the **first chunk** asks the callback with `start()` (the reset cannot: no rate of this utterance exists before a chunk, and a count cannot say whose stop it was) |
| a late stop of the utterance before | (the other reading of a moved count) its callback was finished, so this one is fresh | `start()` succeeds: spoken normally, one AudioTrack on this rare path |
| between a chunk's last check and `speakingPkg = pkg` | `onStop` read `null`, stopped nothing; the chunk played on | the **commit**: flags, generation and `speakingPkg` under `syncLock`, the same entry `onStop` releases and reads in |
| after the commit, the stop thread first on `speakLock` | the stop found nothing; the speak then played | **whoever comes second stops it**: `isFlushed` seen after the speak, the engine is stopped again (stamped, so never a newer utterance) |

And one more found by the same harness: a chunk the interrupt did not stop in time could
**fail** after the next utterance began, and its listener's `endSynthesis` set the flags
every utterance shares — the new utterance ended at once. `handOver` ends only its own
generation; an older one only finishes its own callback.

Measured (speakpipe, 200,000 scenarios, old vs new, 0 differ): the stopped utterance heard
after its interrupt 7,782 / 1,905 / 3,287 times in the three windows (old; 18,512 s,
1,431 s, 2,628 s of audio) → 0; the next utterance held behind a stopped one 8,141 times,
20,360 s in all (old) → 0; an utterance ended while its own audio played 356 (old) → 0;
the late stop of the utterance before (8,915 scenarios) changes nothing heard either way.
Silence between chunks identical (11,873,635 ms over 234,582 boundaries, both).

**Reviewed by the owner, 2026-12-23**, after the 16 kHz constant was removed from the callback:
*"the callback-stop one is ours and it is correct, nothing needs doing in it."* The stop path, the
STOPPED-versus-ERROR handling and this rule are settled: do not reopen them on a future audit. The
callback's rate now comes from the voice that produced the sound (`callbackRate` starts at 0 = not
known, and nothing starts a callback at an unknown rate), which is the only change to the shape here.

**Moved, not reopened (2026-12-25).** That rate rule made the probe dead where it stood: it was asked at the top of
the utterance, where `callbackRate` is 0 by construction, and the guard read "no rate" as "stopped", so every late
stop of the utterance before dropped the next one with no `done()`, no `start()` and no error - and at a debug
level, so the log said nothing (measured, run 51793930889: stops 2/1, a client's `shutdown()` charged to an
utterance that arrived 14 ms later). The counter is a trigger and never a verdict: it cannot say whose stop it was,
because both readings move it while `synthesisGeneration` still names the PREVIOUS utterance. The question is asked
at the first chunk, before any engine has the text, on a track opened for it at the device's own output rate
(`probeTrackRate`) - that track carries none of our sound and cannot become a playback rate, because the direct
sink requires `hasStarted() == false`. Proof: speakpipe kind 2 (the utterance is heard again; `differ` and
`anchorMissed` fall, `startsNew` and `endedEarlyNew` stay 0), `EV_NEG=counterdecides` puts `differ` back to its
88372 baseline, `EV_NEG=probespeaks` makes `raceNewHeard[1]` rise, and `invariants.sh` #30 with its two new
selftest negatives keeps the shape.

## 33. Under "Auto language" a clock time that ENDS a text is read with the Latin text, in every script
*(behaviour proven by `tools/verify/segmenter/run.sh` against an independent Java version of
the rule, seven `EV_NEG` negatives; full path by `tools/verify/corebytes/run.sh`)*

Owner, 2026-11-04: *"WhatsApp per ... 10:23 ... Hindi text chal raha hai to timing bhi Hindi
mein hi bol deta hai ... timing jo hai vah English mein hi hona chahie"*, then *"sirf Hindi ke
liye mat fix karna ... sabhi language ke sath fix ho jaaye"*, and after the first version (07a41ef) read EVERY
time in English: *"bich wala ... jaise tha pahle ... sirf aur jo last mein problem kar raha tha
... bus usi ko hi fix karna tha"*. Measured first, through the real core: "Auto language"
(number mode 0) gives a number the type of the nearest text before it (`surroundingType`,
`c3.d0.k`), so "नमस्ते कैसे हो, 10:23 am" was ONE Hindi chunk "नमस्ते कैसे हो, 10:23" and the
English voice read only "am". The same for every script.

The rule, in `buildMixChunks`, for every language because it never looks at one:

* a number segment that is nothing but clock times -- `[0-9]{1,2}:[0-9]{2}(:[0-9]{2})?`, or
  a pair/range of them with spaces and ASCII punctuation between (`isClockTimeText`) -- ENDS
  A TEXT when there is text (type 1 or 2) before it and, past numbers, punctuation and emoji
  (`c3.d0.k`'s own scans), nothing or text of the OTHER type after it ("10:23", "10:23 am",
  "10:23, Read"). Such a time is **type 1**, the Latin text, in `originalTypes` too, so
  punctuation after it follows it. Mix/multilingual: detected with the Latin text next to it,
  or alone (script 0) the Latin preferred language; dual: "en". All are decided before any is
  changed (`endingClocks`);
* a time with the same type of text on BOTH sides ("कल 10:30 बजे", "10:23 😀 दुनिया"), a time
  with no text before it ("10:23 नमस्ते", "10:23" alone), every other number, and the Primary,
  Secondary and Specific choices are exactly as before;
* a time in a script's OWN digits ("१०:२३", "১০:২৩", "۱۰:۲۳", "၁၀:၂၃") -- what CLDR 48.2's
  `defaultNumberingSystem` gives Marathi, Nepali, Bengali, Assamese, Urdu (India), Persian
  and Burmese phones -- is text of that script, never a number segment. It is cut out of the
  text around it, written in ASCII digits (`nativeClockLengthAt`: not after or before a
  letter, a digit or ':'), only when it then ends a text: the segments are worked out with
  every such time cut out, and again without the ones that do not end a text, until each one
  still cut out does. A native time in the middle ("काल सकाळी १०:३० वाजता") stays exactly as
  it was, digits and all.

Not times, and left as they were: "2:1", "123:45", "10:23.5", "1:23:45:67", "+05:30", a time
right after a letter ("कल१०:२३"), and Assamese "১০.২৩" ('.' cannot be told from a decimal). An
AM/PM word written in the text's own script AFTER the time ("ص"/"م", Kannada "ಪೂರ್ವಾಹ್ನ") is
text of that type, so such a time counts as the middle and is read as before; one written
before the time ("上午10:23", Tamil "முற்பகல் 10:23") leaves the time ending the text. A time
after a sentence of another LATIN-script language (Spanish beside English) joins that
sentence, as before.

Measured (second pass, 2026-11-04): segmenter 202,176 cases, ours == the Java reference with
the rule (7,272 by design, 270 the known '£'); negatives noclock 6,408 / anywhere (07a41ef's
every-time rule) 6,480 / nobefore 1,440 / noputback 3,024 / nonative 3,888 / widehour 432 /
norange 1,224 differ. corebytes vs 517315d (before any clock rule): 12,864 of 1,035,840 cases
differ, ALL mix or dual with number mode 0 on a text whose time ends it; auto mode and every
fold/window answer 0 differ; every mid-sentence text is identical to before.

## 34. A failure moves a language's setting only when its OWN engine failed for good

*Owner, 2026-11-12: "backup TTS ki jagah per invert TTS ... uska koi error Ho Kuchh bag ho to
usko fix kar dena".* The per-language switch (shown as "Invert TTS", stored as Backup TTS:
`backupLangs`, `app_<pkg>_<iso3>_backup`) speaks a language with another engine the moment its
own one fails, and it used to REWRITE the language's setting on every such failure
(`setUpAlternative`, `setUpAppAlternative`). So an engine that was only away lost its
languages for good:

* an update: AOSP's `PackageFreezer` kills the engine's process and the install runs before any
  package broadcast is sent, so the failure is seen while the package is still installed;
* a cold start after a reboot, an update or a kill: the engine is up and answers `setLanguage`
  -2 with NO voices listed until it has loaded them (the 2026-09-23 log, "SUCCESS with 0
  voices"); our client sits at state 0/1/-1 during the walk or a restore;
* a stand-in failing: the language moved to a third engine and off its own for good.

With the switch on, one Google TTS update from the Play Store while Hindi was being read left
Hindi on another engine from then on. **The rule now** (`failureIsLasting`, `mayMoveSetting`,
EasyVoiceTtsService.kt): the chunk is still spoken elsewhere at once, and the setting moves
only when (a) the failed engine is the one the setting names, (b) the startup walk is not
pending for it, (c) not Google mode, and (d) the failure will not end by waiting:

| failure | lasting when |
|---|---|
| any | the package manager no longer resolves the package as a TTS service (unknown = installed) |
| FAIL_LOAD (setLanguage refused) | -1 (no data), or a live engine lists voices and none INSTALLED for the language (`KEY_FEATURE_NOT_INSTALLED` counts as not) -- remembered per client for the repeat (`refusedLasting`) |
| FAIL_SPEAK (onError, refused or throwing speak) | the engine is up and answering (state 2, not restoring, not gone, client held) |
| FAIL_AWAY (no client, not ready, re-bound, died, nothing could take it, ERROR_NOT_INSTALLED_YET) | never by itself |

An app's language whose engine is away is read by a STAND-IN for the utterance (`appStandIns`),
kept across utterances (`appStandInCache`) until its own engine is usable again, so the search
and its proving load run once per outage. Proof: `tools/verify/invert/run.sh` -- the real
functions and call-site lines lifted: 29 named scenarios and every combination (13,968) against
the rule written out on its own, 0 wrong; the old rule (`EV_NEG=always`) moves the setting in
3,330 combinations instead of 783 (2,547 wrong); `noempty|nofeature|nogone|nostandin|noagain|
noappguard|nocache|nodrop` all FAIL.

## 35. A chunk read with an app's voice is prepared like any other: loaded ahead, queued ahead

*Owner, 2026-11-19: "kisi application ke liye vah language aur voice setup kar rakhe ... swiping
mein ... system mein ... turant bolane lag jata hai, to aisa nahin ho raha hai, thoda time
lagata hai".* A chunk spoken with an app's own voice (per-app voice, "App configuration") was
loaded only when its turn came -- speakChunk's forced, exact load, after the chunk before it had
ENDED -- and `queueNextAhead` refused it outright, so an app's text was read in pieces with a gap
at every chunk, where the same text with the main voices ran on (the language prefetch since
2026-09-16, the queue-ahead since 2026-10-01). Now:

* `prefetchAppVoice` makes that same forced load (engine, locale, variant, `exact = true`) while
  the chunk before is heard, under the service's monitor and not for an ended utterance, exactly
  as the language prefetch does. It shares the ONE prefetch slot: `prefetchedApp` (the chunk
  whose voice was loaded) or `prefetchedLang`, never both, only for the chunk at the head.
* speakChunk skips its forced load when the chunk popped IS the one loaded ahead and the engine
  was ready (`appLoadedAhead`), as `loadOrPrefetched` reuses a language's prefetch; whatever
  chunk is popped, the mark is spent. Both retry paths clear it; `cancelAhead` restores it.
* `queueNextAhead` takes an app's chunk only when `prefetchedApp === next`, reads it at the app
  voice's rate, pitch and volume, and gives it a listener that knows the app voice (its Invert
  TTS switch on an error).
* `promote` starts the next chunk's load and queueing the moment the chunk queued ahead becomes
  the current one (nothing can take it back after that); the onStart post stays for the other
  order and returns when a chunk is already queued ahead.
* Before the first word: `hasUsageAccess` was an AppOps binder call and ran only when the 800 ms
  foreground answer had aged (`foregroundAnswerFresh`) -- superseded by #37: the answer is in
  memory and that shortcut went with the cost it avoided; and on Android 15+ one query, not two,
  once the filtered query has found a resume on that phone (`resumedQueryAnswered`) -- read in
  AOSP main, `queryEvents` and `queryEventsWithFilter` reach the same
  `UserUsageStatsService.queryEvents` with the same flags; the filter only skips other types.

Proof: `tools/verify/speakpipe` runs half its scenarios with an app in front (REST forces its
chunks as onSynthesizeTextImpl does; its fake load labels a chunk with the voice it was loaded
with); `tools/verify/prefetch` loads app voices (exact) early and late; `tools/verify/fgquery`
models a build whose filtered query answers nothing and one where it throws. Numbers in
CLAUDE.md (2026-11-19).

## 36. One scan, in the background; its result lives in memory and no screen reads the engines
*(owner, 2026-11-19: "jitni bhi double double scanning Jagah Jagah per ho rahi na vah Sab Hata
Dena sirf ek hi Jagah per scanning honi chahie vah bhi Ram Ke Andar")*

The main screen used to start a scan of its own in EVERY onCreate -- a rotation and every return
to the app included -- although the process already held one and nothing had changed; when the
service's background scan was still walking, the screen's scan superseded it (the engines read
twice, the first walk thrown away); and the service put its own scans off while the app was open.

| rule | where |
|---|---|
| there is ONE scan function and ONE way into it; nothing else reads every engine's voices | `EngineFinder.runScan`, `scanIfOwed` |
| a scan starts only when a change no finished scan covered is owed (`changeSeq > coveredSeq`): the process starting, a TTS engine's package changing, Easy Voice chosen in the system's TTS settings, the app coming back from an engine's voice data screen or the system's TTS settings | `scanIfOwed`, `engineChanged`, `easyVoiceChosen`, `rescanWhenBack` |
| never over a running scan (or one whose result waits to be applied): it is asked again when that result is applied | `scanIfOwed`, `resultApplied` |
| never while the service's startup walk is still building every engine's client; the walk's end asks again | `EasyVoiceTtsService.startupWalkPending`, `startupScan` |
| the package receiver that numbers engine changes is EngineFinder's own, registered once per process with the application context -- it lives as long as the memory it guards; the service's receiver only makes the pool's engine ready again | `EngineFinder.watchPackages`, the service's `packageReceiver` |
| the result lives in memory (`lastScanVoices`, `lastScanEngines`, `scanState`); the main screen shows it and starts NO scan -- only a process with no applied result shows the scanning page, and that page waits for the same scan | `MainActivity` (`collectAsStateWithLifecycle`), `EngineFinder.mainScreen` |
| a result is applied only while the main screen is in front or none of the app's screens shows (a screen opened from the main screen holds entries of the old list); otherwise it is held until the main screen resumes or the app closes | `applyOrHold`, `applyHeld`, `mainScreen`, `appScreens` |
| the scan yields to speech only once memory holds a result (applied, or the saved scan restored -- #37); with nothing in memory the scanning page and the voices set from memory wait for exactly this scan. The answer only goes from "no" to "yes", so nothing has to call a parked step back (`ScanYield.wake` is gone, 2026-11-19 later) | `runScan`'s ScanYield question (`scanFlow.value.applied > 0`) |
| the voice-order cache is cleared when a result is applied, not when a scan starts -- a scan may start while Voice setup is open | `publishScan` |

Proof `tools/verify/scansched` (the real `scanIfOwed`, `engineChanged`, `applyOrHold`,
`resultApplied`, `applyHeld`, both observers, `startupScan`, `easyVoiceChosen`, over random
histories of engine changes, service starts, walks and stops, Easy Voice chosen, the main
screen opening and closing, screens opened from it, the app left and trips to install voices):
0 changes left unscanned, 0 needless scans, 0 overlapping, 0 started during the startup walk,
0 results applied under another screen, 0 scanning pages left waiting; `EV_NEG=nobump|noreask|
nowalkreask|nostopapply|noowedcheck|norunning|nowalkcheck|applyalways|openscans|noreturn` each
FAIL. `tools/verify/scanyield` covers the yield question: memory from the start, from midway, or
never (`EV_NEG=nogate|noresume|nopause|once` FAIL; `once` asks the question only when the walk
starts).

## 37. What the app already knows is answered from memory, and nothing old is kept beside it
*(owner, 2026-11-19: "Ram mein le jaane layak ... application ko aur fast", then "alternative
mein purana wala kuchh nahin rakhna hai, jo bhi hoga vah bilkul naya wala hi hoga ... yah sabhi
ki baat hai")*

Nine answers the app asked the system, the disk or an engine for again and again, although
nothing about them had changed, are kept in memory and answered from it. Each is filled once
(an empty memory is filled, which is not an old path) and forgotten exactly on the event that can
change it. Where a design kept the old way "for when memory does not know", it was not built:
there is one way to each answer.

| answer | kept as | filled | forgotten / refreshed |
|---|---|---|---|
| the last scan (engines, voice rows, every voice of every engine) | `EngineFinder.lastScanEngines`, `lastScanVoices`, `knownVoices`; saved whole as `scan_memory` (`ScanMemory`, org.json, which Android carries) | by every applied scan; at process start from the saved scan (`LangStore.preload` -> `restoreFromMemory`, parsed off the main thread, applied on it only if no scan was applied yet; uninstalled engines left out) | the next applied scan |
| a named voice for `setVoice` | `EngineFinder.knownVoice(pkg, name)` | from the scan's own read of the engine | with the scan. A voice the engine refuses (gone since the scan) falls to `setLanguage`; a dead client is found by `setVoiceFailed` |
| the phone's launcher apps and their names | `AppNames` (per phone language) | the first open of Add app; a label when first shown | any package broadcast (`EngineFinder`'s receiver) |
| the settings | the statics | once per process (`ensureSettings`, which every screen's `ensureLoaded` and the service's start go through; the language list only when empty) | never re-read over memory: a re-read put back the file's older copy of an edit still queued for the disk |
| usage access | `usageAccessKnown` | on the first question, after `startWatchingMode` is in place | the AppOps watcher (`OnOpChangedListener`); an answer read while a change arrived is not kept; nothing is kept if the watch is refused |
| a language's engine, locale, variant, sliders, availability, row position | the language index (`LangStore.indexed`) | built under the list monitor on the first lookup | `replaceAll` drops it; a written code, engine or disabled flag moves `listVersion`; every other field is read from the entry |
| a language's names (voice name, three-letter code, row name) | `LangStore.languageNames` | once per language subtag | a change of the phone's (DISPLAY) language starts the table afresh |
| Google mode's engine: Google's own TTS when installed, else the phone's built-in one (2026-12-02) | `EngineFinder.builtInEngine` | once per process | the package receiver; a scan no longer asks again |
| the launcher icon of the main screen's bar | `MainActivity`'s companion, per density | the first draw | a density change |

Rules that must hold:
* The engine's whole voice list (`TextToSpeech.getVoices()`) is never fetched to find a voice by
  name: the voice loads read `EngineFinder.knownVoice`, there is no per-client copy of the list
  (`voicesCache` is gone), and the only `getVoices()` left in the service are the liveness probes
  of `setLanguageFailed`, `setVoiceFailed`, `speakRefused`, and `clientListsNoVoices`.
  **invariants.sh #32** (two selftest negatives).
  * THE EXCEPTION, AND WHY IT IS ONE (G2, 2026-12-23). The rule exists because that list is hundreds of
    `Voice` objects across a binder and must never be on the per-utterance path. `clientListsNoVoices` is
    the one call allowed, because at load time the voice list is the only evidence that a client answered
    `setLanguage` SUCCESS and has nothing to speak with - the owner's stale client, which 1181 did not fix
    because the test then sat inside the refusal branch only. It is a named function whose whole job is
    that question, it carries its own guard (`voicesSeen`), and it can fire at most once per client rebind
    and never once per utterance. It is allowlisted by name, so any other read of `.voices` in the service
    still fails #32.
* There is one path for each answer whether logging is on or off: `loadLanguage` always takes
  `LangStore.loadPlan`, the prefetch always asks it for "no engine", and the lookup onDone made
  only for its log lines is gone. `engineFor` logs its question and its answer, no longer every
  language it walked past (there is no walk).
* The scan yields to speech only once memory holds a result (#36).

Proof: `tools/verify/scanmemory` (the real `ScanMemory` with AOSP's org.json: every JVM locale,
engine shapes such as hin_IND and hi_IN_x-hia-local, 20,000 random scans round-trip equal and
encode to the same text again; 2,148 texts it did not write decode to null, never a throw;
`EV_NEG=noscript|noctor|nocatch` FAIL). `tools/verify/usageaccess` (the real answer and watch
against a fake AppOps that changes at random, reports late and sometimes mid-read: 0 wrong once a
change was reported, nothing kept while the watch is refused, AppOps asked once per change;
`EV_NEG=nogen|noclear|refused|nowatch` FAIL). `tools/verify/langstore` (every lookup through the
index against the walk it replaced, after every kind of edit, incl. a list replaced by fresh
objects with the same content and then edited: 0 differ; `EV_NEG=noinvalidate|noversion` FAIL).
`tools/verify/rebuild` under four default locales (`EV_NEG=nolocale` FAILS).
`tools/verify/voicenow` (the voice loads vs the last commit: same voice on every chunk, never more
binder calls; `EV_NEG=nomemory` FAILS). `tools/verify/scanyield` (#36).

**The second bounded exception, same day** (ready means it lists a voice): `awaitVoices`/`pollVoices` reads a
just-restored client's voice list until it answers with one, because an `onInit` that answers in 8 ms with an
empty list is a COLD engine, not a restored one - the owner's log showed exactly that and then `setLanguage`
answering -2 nine times. It is bounded on both sides: it stops at the first voice, and it stops after fourteen
reads whatever happens - every 100 ms for the first second, then every 250 ms, about two seconds in all (the
wait is on the speaking path, so it is bounded by what a reader can feel; 2026-12-23). Its endings are logged as
themselves - "restored: READY, it lists N voices", "restored, but it lists NO voices after N ms - NOT READY"
when the engine answered with an empty list, and "the voice list could not be read" when there was no client or
the call threw, which is not evidence that an engine has no voices - so a log can never again show a restore
claiming success over a client that could not speak, and can never again name a state it did not observe.

**The one bounded exception, 2026-12-23** (setVoice with the engine's own default name): a `*Default` load
whose language has no recorded name yet reads the engine's chosen voice ONCE with `voiceNow()`, to learn
which voice its own `setLanguage` answer picked. That is a voice-list read in everything but spelling -
AOSP's `TextToSpeech.getVoice()` calls `service.getVoices()` to find the one Voice - so #32's grep on
`.voices` does not see it, and the rule is stated here instead of being left to the spelling. It is bounded
three ways, and `invariants.sh` #32 checks the third: it runs only when no name is recorded for that engine
and language (so once in the life of the install, not once per utterance), it runs inside a load that has
already made a binder call to `setLanguage`, and it is guarded by `if (recordedDefault == null)`. A load
that has the name never asks again. The name it learns is re-checked against the voices the scan recorded
before it is ever set, and a name that is gone falls back to `setLanguage` - nothing is ranked.

## 38. One language list per mode is kept in memory; every screen is a view of it, and no screen waits for the disk
*(owner, 2026-11-20: "Baki vah Charon chijon kar do" -- the RAM items of the audit -- with the
2026-11-19 rule "alternative mein purana wala kuchh nahin rakhna hai")*

Before, every screen rebuilt the language list from the scan when it opened: the System voice
configuration tab, Voice setup, the Languages screen, the Modes tab (its own
`rebuildLanguagesFor`), the scan's own publish -- each a `rebuildFromScan` over every scanned
voice, a `replaceAll` and two writes of the whole list. Voice setup's rebuild kept only the
selected languages (`onlyEnabled = true`), and dual mode built a two-entry list (`dualLangList`),
each written over the same static the other screens and the service read.

Now:
* **`LangStore.ensureList(ctx, modeInt)` is the one rebuild.** It rebuilds only when what the
  list is built from changed: the scan's voice list (by identity), the mode, the mode's required
  languages, the built-in engine (Google mode) and the phone's display and default locale
  (`ListInputs`). Before rebuilding it WAITS for its own `persistLanguages` -- the FIFO write
  queue lands every queued edit first, so the rebuild reads no stale flag -- and saves the result
  queued. With no scan applied or restored in this process it keeps the stored list and writes
  nothing (a rebuild there would be an empty list saved over the stored one). `replaceAll` forgets
  what the list was built from (`listBuiltFrom = null`), so a list loaded from the disk is built
  again on the next screen. **It pushes at its own end, always** (s0; an unchanged set of hints
  costs no call), and the scan no longer pushes a second time after calling it.
* **Screens read views of the one list** (`LangStore.voiceView(modeInt)`, `voiceEntryAt`): modes
  2, 4, 5 the selected languages; 3 those the built-in engine speaks; 1 English and the dual
  language; 0 those two when selected. `dualLangList`, `dualLanguageLabels` and
  `ModesScreen.rebuildLanguagesFor` are gone.
* **`persistAll` is queued** (`writeLater`), not waited for: leaving four screens and every
  Previous/Next on Voice setup no longer blocks the main thread on DataStore. The order is what
  keeps it safe: one write at a time, first in first out, so a waiting write made later returns
  only once every queued one has landed. Stated risk: an edit queued in the last moment before
  the process is killed can be lost, as with any queued write.
* A language's voice rows come from an index (`EngineFinder.rowsFor`, rebuilt only when the scan's
  voice list is a new object), its row labels are made once per row list, and the country-code
  map for Test is built once per process.

**invariants.sh #1** checks the push INSIDE the functions now (`ensureList`: `replaceAll` then the
push; `reloadLanguagesIfMissing`: `loadLanguages` then the push; `onCreate`: `loadAllSettings()`
then the push; `loadLanguages` called from nowhere else; any other rebuild pushes in its own
file). Its old loop skipped LangStore.kt, so once the rebuild moved there it checked nothing --
the selftest reported "#1 NOT CAUGHT". Four negatives now.

Proof: `tools/verify/langview` (the ref's per-screen rebuilds against the kept list, screen by
screen, over random histories of scans, mode changes, selections, Voice setup Previous/Next and
locale changes: e.g. 69,316 visits, rebuilds 69,316 -> 29,430, 0 screens shown a stale list, 0
visits that did not tell the native sets; `EV_NEG=norequired|nolocale|noscan|noflush|nopush|noview`
FAIL -- the counts move by a few hundred between runs because queued writes land on another
thread). `tools/verify/writequeue` (the real `write`/`writeLater` on DataStore 1.3.0: 2,301
queued writes checked after a waiting write, 0 not landed; a 1,000-key save costs the main thread
1.97 ms median waited, 0.001 ms queued; `EV_NEG=parallel` FAILS, 260 not landed).
`tools/verify/voicerows` (3,000 scans, 263,679 row lookups and 1,008 country codes against the
old walks: IDENTICAL; `EV_NEG=noinvalidate|nocase` FAIL).

## 39. Test speaks the engine's own sample sentence, or nothing; nothing of it is saved
*(owner, 2026-11-20: "Vakya sev karne ki jarurat kya hai ... directly system Sahi test jo hai na
Lo ... jo engine Hai vahan Se Hi directly")*

The Test button asks the voice's engine for its sample sentence (`ACTION_GET_SAMPLE_TEXT`, the
call Android Settings makes) and speaks it. If the engine has none for that language, or answers
in another script, nothing is spoken and a toast says the engine has no sample sentence for it.
**There is no table of our own** (`SampleTexts.kt`, AutoTTS's c3.f0, is deleted) and **nothing is
written to storage**: the engine's answer is kept for the process only (`EngineSample`), so a
second Test of the same voice does not open the engine's activity again.

The script check (`VoiceRows.fitsLanguage`) asks the system, not a table: the locale's script
subtag (`sr-Latn`), else ICU's `UScript.getCode` for the language, mapped to our script ids
through one letter of each script (`UnicodeSet.applyIntPropertyValue(UProperty.SCRIPT, ...)`). A
language the system knows no script for accepts the engine's sentence.

Our own engine's `GetSampleText` (what Android Settings asks Easy Voice) answers
`LANG_NOT_SUPPORTED`, so Settings speaks its own default sentence -- AOSP's
`onSampleTextReceived` uses the engine's text only for `LANG_AVAILABLE` with `EXTRA_SAMPLE_TEXT`.

Proof: `tools/verify/enginetest` (184 languages, 33,856 language-sentence pairs, the old
table-based check against the system's: the same decisions except the two the system explains --
AutoTTS's table keyed Pashto as `pas`, another language ICU knows no script for, and the system
gives Santali Ol Chiki; English for Hindi refused, Latin Serbian for an sr-Latn voice accepted;
`EV_NEG=noscript|nosubtag` FAIL).

## 40. What is asked once is not asked again: the scan, a Locale's codes, the core's settings
*(owner, 2026-11-20: "Puri application ke andar Har hisson Mein ... double triple ... directly
bahut fast ho sakti hai ... raim mein a sakti hai", then "Sabhi item kar do ... completely")*

**The scan merges a voice into its row through a map** (`EngineFinder.mergeVoice`, the key
`(pkg, caseKey(iso3), caseKey(country))`). It walked every row for every voice on the main
thread, rebuilding each row's Locale and asking ICU twice for it, and walked the whole list again
after adding a row. The rebuilt Locale's codes are the row's own (a code is three letters or empty,
and Locale answers a three-letter code itself), `String.equalsIgnoreCase` is an equivalence whose
key is lower-of-upper per char (libcore `regionMatches`), and a row is added only where none
matched -- so the map's row is the walk's first match. Same rows, same order, same names.

**A Locale's ISO3 language and country come from one cache** (`IsoCodes.cachedIso3Language` /
`cachedIso3Country`, androidx `LruCache` keyed by the Locale value; a throw is remembered and thrown
again). On Android both getters are native ICU calls for a two-letter code (libcore `Locale.java`:
`ICU.getISO3Language(lang)`, `ICU.getISO3Country("en-" + region)`; both `native` in
`libcore/icu/ICU.java`, read in AOSP main). Only the cache and the one-time code tables
(IsoCodes' maps and `iso3OfCodeUncached`, `LangStore.twoLetterOf`, VoiceRows' country map) call the
getters -- `invariants.sh` #33.

**The core keeps the segmenter's settings** (`setReadingSettings`, one immutable snapshot swapped
whole like `HintState`); `processDirect` takes the text alone. The service tells the core
(`tellCoreReading`) only when the settings it would send differ from the last ones (a data-class
key: the two fallbacks, the mode, the three specific languages as set, the neutral default, the
number/punctuation/emoji modes, flow, smart numbers and group, advanced detection, detect, single
stops and the phone's Locale), and works the fallbacks out only when the settings they come from
change (`fallbacksFor`). Every mix/multilingual/dual utterance normalized five codes, looked up two,
asked the phone's ISO3 and handed seven strings across JNI.
`invariants.sh` #33: `processDirect(text: String)`, `setReadingSettings` called only from
`tellCoreReading`, every `processDirect` call after a `tellCoreReading`.

**Lookups instead of walks**: the stored voice list keeps its first entry per engine+locale and per
engine (`ParsedVoices`), so a load no longer walks the list -- every utterance of a *Default
language did; `loadVoiceDedicated` reads one engine's languages from the language index
(`LangStore.entriesOnEngine`); a named voice comes from a per-engine name map built once per scan
result (`EngineFinder.knownVoice`, first voice of a `caseKey` wins), one `Voice` object per voice.

**Nothing changed, nothing redone**: `applyAppLanguages` returns at once for the same app-language
set (the caller keeps an equal set as the same object) over the same main sets with the core still
holding what it sent; each app language is still decided per utterance, because an engine can go
away at any moment and that decision is how it is noticed. The settings are read ONCE per load:
the service's start (eight blocking reads became one), `ensureLoaded` (four became one), Voice
setup's rows (two became one), the scan's publish (one plus two per unread engine became one).
The scan's saved memory (~49 KB of JSON for 550 voices) is built, compared and written on the
write queue, not the main thread.

**Engine discovery asks the package manager once** (MATCH_ALL). Read in AOSP android-7.0.0_r1,
android-10.0.0_r1 and main: a service query is filtered by `updateFlagsForResolve` and the
resolver's `isEnabledAndMatches` / `PackageUserState.isMatch`, which read the direct-boot,
system-only, disabled, uninstalled, any-user, known-packages and instant-app flags and never
MATCH_ALL or GET_META_DATA (MATCH_ALL is read only for activities' browser candidates;
GET_META_DATA only fills `ServiceInfo.metaData`) -- the three passes AutoTTS made answered the same
services.

Proof: `tools/verify/scanmerge` (the ref's walk vs the map with Android's ISO3 semantics emulated:
5,026 scans, 568,189 voices, 103,842 rows IDENTICAL; an engine shaped like Google's, 431 voices in
75 languages: ICU asked 33,039 -> 150 times, Locales built 15,798 -> 0;
`EV_NEG=nocountry|nofold|newrow|noname` FAIL). `tools/verify/isocache` (1,927 locales, 506 of
whose getter answers are throws, 400,000 cached answers from 4 threads IDENTICAL;
`EV_NEG=nothrow|langkey` FAIL). `tools/verify/knownvoice` (600,000 asks IDENTICAL, one Voice per
voice; `EV_NEG=exact|lastwins|stale` FAIL). `tools/verify/voicelist` (14,484,980 cases IDENTICAL
incl. the two lookups against the walks; `EV_NEG=lastwins` FAILS). `tools/verify/langstore`
(per-app: 200,000 utterances 0 wrong, 16,573 rebuilds skipped; `EV_NEG=appmemo` FAILS).
`tools/verify/corebytes` (HEAD's core, settings with every call, vs the tree's: 1,035,840 cases
0 differ; `EV_NEG=reading` FAILS). `tools/verify/enginefinder` (its fake package manager now
answers as AOSP does: 256,966 cases IDENTICAL).


## 41. Voice setup's rows are written by Voice setup alone, and persistAll reads nothing

*(owner, 2026-11-20: "prasist all yah Baki Kyon Rakha")* `LangStore.currentVoiceRows` holds the
rows of the language last open on Voice setup -- each row's order weight and, with row 0, the
language's own key `<iso3> = <pkg>#<locale>` -- and it stays in memory after that screen is gone.
`persistAll` wrote those rows on every call: leaving the main screen, Languages and Mode settings,
and the scan's publish. So that language's voice was written again over any change made after the
visit: a **Delete configuration** came back at the next start (nothing stored, so the first-use
default wrote row 0 again), and after a pick, a move by **Invert TTS** or by the **scan** (off an
uninstalled engine) was put back. And `persistAll` read the stored copy on every call, only for
that rows' question -- the read the owner asked about.

Now `persistAll` writes everything but those rows and reads nothing; `persistVoiceSetup` (Voice
setup's onPause and every Previous/Next) is the same write plus the rows, and reads the stored
copy only when no voice was picked (a pick writes the key whatever is stored). Voice setup drops
rows an earlier visit left before its first frame, so a pause before `VoiceRows.load` writes none
of them. The standalone `persistVoiceRows` (no caller in the app) is gone.

Enforced: invariants.sh **#34** (`persistAll` passes `withVoiceRows = false`, `putVoiceRows` has one
call behind that flag, `persistVoiceSetup` is called from VoiceSetupActivity alone; two selftest
negatives) and **#17** now covers Voice setup's save too (one more negative).

Proof: `tools/verify/persist/run.sh` -- `persistAll` against the old one with no rows on screen and
`persistVoiceSetup` against the old `persistAll`: 12,000 cases IDENTICAL against 7d8649e and
against eb83158; a new history -- leave Voice setup, change the language's key elsewhere (removed
or rewritten), leave another screen -- 2,000 histories, the change undone: **old 1,486, new 0**;
`persistAll`'s reads of the stored copy: 0. Negatives: `persistAll` writing the rows again (231 of
300 undone, 267 cases differ) and `persistAll` reading again (600 reads) both FAIL.

## 42. What a platform class does, the app does through that class -- measured before it went in

*(owner, 2026-11-20: "Collator se aapane kuchh fix kiya tha ... aur bhi aise classes honge ... Sabhi item kar do
completely")* Each of these replaced code of ours with an Android/ICU/Java class, and each was measured with the
library behind Android's own (ICU4J 79.1) against what it replaced:

- **Search** (Languages screen, Add app list): `NameSearch` -- every letter replaced by its primary collation
  weights from the phone language's `android.icu.text.RuleBasedCollator`, the query's weights looked for in the
  label's. ICU's `StringSearch` was the first choice and was measured out: it matches whole grapheme clusters only,
  so a Hindi/Tamil/Thai/Burmese name vanished while its first joined letter was typed ("फ़" did not find
  "फ़्रेंच"; 2,302 of 379,874 typed word starts not found). Letter by letter: 0 not found, 0 of 14,256,000 pairs
  the old `lowercase().contains()` found lost, 4,868 found that it missed. `tools/verify/namesearch`
  (`EV_NEG=tertiary|whole|stringsearch|old` FAIL).
- **Language and country names**: `LangStore.languageName` / `countryName` -- `android.icu.text.LocaleDisplayNames`
  with `DisplayContext.CAPITALIZATION_FOR_UI_LIST_OR_MENU`, one per phone language, after libcore's own answers for
  what is not a name (read in libcore: `Locale.getDisplayLanguage` -> `LocaleNative` -> ICU on the BCP 47 tags). 906
  phone languages x 305 codes: 239,084 identical, 37,246 capitals only (French "anglais" -> "Anglais"; cs da es fi
  fr hr it kgp pt ru sk sv uk yrl), 0 otherwise; countries 231,030 identical. The language subtag alone is named
  (`no_NO_NY` is "Norwegian" in the row "nor"). `tools/verify/langnames` (`EV_NEG=nocontext|nocheck` FAIL).
- **An app's languages as a list**: `android.icu.text.ListFormatter` ("Hindi, Marathi and Nepali"; Hindi
  "हिन्दी, मराठी और नेपाली"), Android 8+ in its own `@RequiresApi` method; commas below.
- **Case-insensitive keys**: `String.CASE_INSENSITIVE_ORDER` (a `TreeMap`) for the scan's rows and the named-voice
  lookup, replacing a hand-written case key; equal exactly where `equalsIgnoreCase` is (read in libcore: both compare
  char by char -- equal, equal upper case, equal lower case of the upper case). scanmerge and knownvoice IDENTICAL
  against the walks (6f96d7c), the harness using libcore's comparator as written.
- **Voice rows of one weight**: `java.text.Collator` keys on the whole engine name (AutoTTS's abbreviation, kept
  only for this tie-break, is gone). `tools/verify/uilists` checks the order against the rule written out alone.
- **Text joined in code**: the slider buttons' names are six whole strings (a lowered translated word cannot go
  into a sentence: German nouns keep their capital); "name, detail" (a voice's country, a row's engine, a
  dropdown's choice) is the string `name_and_detail`, so a translation uses its own comma.

Enforced: invariants.sh **#35** -- no app file asks `Locale` for a display name (`getDisplayLanguage`,
`getDisplayCountry`, `.displayLanguage`, `.displayCountry`), and both lists search through `rememberNameMatch`
(two selftest negatives).

Kept as they are, with the reason: ICU's `BreakIterator` (changes which voice reads, measured 2026-11-19), the
generated Unicode tables (Unicode 18, newer than Android's ICU), the ISO code tables (ICU answers differently on
Android 7 and new Androids), the speaking path's threads, the rotating log file, the stored `Locale.toString()`
form (Java has no parser for it; changing it means migrating stored settings).

## 43. The sure bugs of the 2026-11-21 hunt stay fixed; a failed chunk without Invert TTS still ends the utterance

Owner, 2026-11-21: *"Jo completely aapko pata hai ki yah bag hai usko hi fix karo"*, and of item 6: *"expected
behaviour hai"*.

- **After Easy Voice is updated the screen reader is called back.** The update force-stops the app (AOSP
  PackageFreezer -> killApplication -> forceStopPackageLocked) and TalkBack fails over to the next engine after
  three failed speaks. `AppUpdatedReceiver` (ACTION_MY_PACKAGE_REPLACED, not exported) runs
  `afterAppUpdated`: recall + start the service, only when Easy Voice is the default engine. The startup walk's end
  recalls as well.
- **A cached refusal lives only until that language loads** on the same client (`loadSucceeded`, ISO3-matched).
- **A chunk's rate, pitch and volume are its own language's**, the first chunk's too; the Test chunk's are its own.
- **A wrapper dropped from the pool releases its stop thread** (`release`), and nothing of a destroyed service
  starts again: pending clients are shut down in onDestroy, and a late init releases its client.
- **loadAllSettings loads what buildEngineList reads first** (languages, mode, built-in engine).
- **Screens:** "*Disabled" changes memory as it changes the file; Select all / Clear all touch only the rows shown;
  a language picked in Mode settings is ticked at once; the three settings screens push the detector's sets on
  leaving; Share logs sends every log file; Clear logs clears every one; a pending sample makes Test wait;
  every variant is listed and sorted; CheckVoiceData reads the file when nothing is loaded.
- **NOT a bug, do not change:** with Invert TTS off, an engine error or death on a chunk ends the utterance
  (handOver, retryOnDeath) -- the owner's expected behaviour.

Proof: tools/verify/speakpipe (`EV_NEG=firstparam`), restore S17-S18 (`lateinit`, `nopending`, `norecall`), invert
S27-S30 (`nosucceed`, `anysucceed`, `noiso3`), logger (`EV_NEG=onlycurrent|keeprotated`); every negative FAILS.

## 44. "Screen reader voice on the phone" is its own feature, and asks Android only for the speaker

Owner, 2026-11-21: *"yah ek alag feature hai ... aur kisi ke sath yah link Mat Karna"*.

**CHANGED AGAIN 2026-12-31: THE ROUTE IS SETTLED BEFORE THE SENTENCE'S FIRST BUFFER, AND THE OLD CALL IS BACK AS A
FALLBACK ONLY.** Owner, through main: *"the route is right before the first buffer of a sentence leaves"*. Every other
path in this file answers an event, and the event that mattered arrived too late - our playback callback runs after the
platform has already started the sentence's player - so the first buffer went out on whatever route was in place and the
ask repaired the route behind the sound. Measured, not argued: with the check armed per request and the route read at
the instant a sentence starts, this tree put 1462 sentences of 5084 on the wrong device (`tools/verify/phoneroute`).
So `PhoneSpeakerRoute.recheckAtSentence` runs on the synthesis thread immediately before `SynthesisCallback.start()`,
which is what enqueues the item whose `run()` creates the platform's `AudioTrack`: the last moment we own. It carries
the recheck's guards (switch on, `MODE_NORMAL`, a Bluetooth media output to move away from, no other app in a voice
session), reads the APPLIED route with `strategyDevice` (never `isSpeakerphoneOn` or `getCommunicationDevice`), returns
at once when that route is already the phone speaker, and otherwise asks once and waits up to 120 ms in 5 ms steps.
When `setCommunicationDevice` is refused it falls back to `setSpeakerphoneOn(true)`: the broker builds the
`AudioDeviceAttributes` from the device type itself (`AudioDeviceBroker` 310-318), so there is no port id to resolve
against a list that is still empty just after process start. Numbers, same harness (9c02602b's `Sim.kt`), 20000 x 60:
base 29e000a 3137 held / 1462 notheld; gate only 3219 / 1419; gate plus fallback 5084 / 0; reference 6625ddc 2780 / 1419
unchanged. With the full fix: fights, overrides, double, idle, unsettled and leaks all 0, SIXSEC 20000/0, the keeper
track untouched. `EV_NEG=nomode` gives fights 114, so the guard is load-bearing. The fallback shipped because it only
fires where the modern ask was already refused - a narrow path - though the owner reported builds using that API as
broken on 30 December, when it was the main ask rather than a fallback and those builds also carried the broken keeper
guard. Two things this cannot prove: the harness does not compile `EasyVoiceTtsService.kt`, so the four-line call site is
compile-checked only by the app build; and if another app asks for the earpiece without having started talking at the
instant our sentence starts, the gate takes the top of the stack and their voice would follow to our speaker - the old
design avoided that with `immediate = false`, and the sentence was chosen deliberately. `invariants.sh` #36 now allows
exactly one `setSpeakerphoneOn`, inside `askByType`, reached only on a refusal, and exactly one `Thread.sleep`, inside
the bounded gate.

**CHANGED 2026-12-30, ON THE OWNER'S WORD, AND THE REST OF THIS SECTION IS HISTORY UNTIL IT SAYS OTHERWISE.** Build
1407 asked at `onSynthesizeText` with `setCommunicationDevice` and he still heard the first seconds on Bluetooth. His
instruction, through main: *"if it is the old API then it will work ... do the old-API route"*, and *"whatever new
method we adopt, the old one is removed"*. So the file now asks with the DEPRECATED `setSpeakerphoneOn(true)`, reads
`isSpeakerphoneOn()`, and gives it back with `setSpeakerphoneOn(false)`; `setCommunicationDevice` and
`clearCommunicationDevice` are gone, and invariants.sh #36 fails if either returns. The AOSP reason this is not a
different mechanism: from Android 12 `AudioService.setSpeakerphoneOn` posts the same `CommunicationDeviceInfo` to the
same `AudioDeviceBroker` client stack, with the same preferred-device write to the communication AND accessibility
strategies, and from Android 15 the same `CHECK_CLIENT_STATE_DELAY_MS` six-second re-check that gives an idle
client's route back (android-13 and android-14 have the stack without the six seconds; android-8.1 was a global
`FORCE_SPEAKER` with nothing to re-check, which is why the old call is remembered as working). What holds the route
now is the TICK: while the switch is on, a Bluetooth media output is connected, the mode is NORMAL and the screen is
interactive, the ask is repeated every four seconds, because every ask removes the old client, cancels its pending
check (`removeMsgForCheckClientState`) and arms a fresh one (`SENDMSG_REPLACE`). Nothing runs with the screen off.
A call is never ours to move: every ask is guarded by `MODE_NORMAL` and the mode listener gives the route back the
moment the mode leaves it, so a call in either direction cannot land on the speaker because of us.
**AND THE ASK WAITS** (owner, 2026-12-30, through main: *"we own the sound, not the playback"*). The tick was built and
rejected ("he does not like the repeated small request"), so the route is held at the only moment we own: the ask runs
on the SYNTHESIS thread inside `onSynthesizeText`, and it does not return until the platform reports the speaker (or
1500 ms pass). That ordering is the fix, not the ask: `PlaybackSynthesisCallback.start()` is what creates and plays the
track (`SynthesisPlaybackQueueItem.run` -> `BlockingAudioTrack.init` -> `new AudioTrack`), and the service calls it with
the FIRST CHUNK, after this returns, so the first syllable cannot go out on Bluetooth because the audio does not exist
yet. The wait costs nothing when `isSpeakerphoneOn()` already reads true, and the settle after the report is 100 ms
because the report comes one broker message before the route is written and nothing public reports the applied route
afterwards. What this still cannot do: hold a sentence past the six seconds an ask buys, so a single utterance longer
than that can lose the route partway; each new sentence asks again.

- `PhoneSpeakerRoute` alone decides: switch on, Android 13+, and a Bluetooth media output connected -> the built-in
  speaker is the communication device (Android then routes accessibility audio there); anything else -> cleared.
  It reads and changes no other setting (not Keep alive, not the accessibility stream).
- **The EMPTY player is gone** (owner, 2026-12-23, twice: *"the empty one -- remove that as well. There is no need
  for it"*). It was there to hold the request open while we were silent. AOSP says that is not what it does:
  `AudioDeviceBroker.addCommunicationRouteClient` honours an inactive client's request at once and then
  `setForceCommunicationClientStateAndDelayedCheck(client, ...)` re-checks it after `CHECK_CLIENT_STATE_DELAY_MS`
  (6 s), and `CommunicationRouteClient.isActive()` is `mIsPrivileged || mRecordingActive || mPlaybackActive`
  (commit 43e951b21d7d, "ignore communication route requests by idle apps"). While we speak we ARE playing, so the
  route holds for the sentence; it is held no longer than that plus the 6 s grace. The two other ways to count are
  owning `MODE_IN_COMMUNICATION`, which as a screen reader would change how every other app on the phone routes its
  own audio, and `MODIFY_PHONE_STATE`, which we do not hold. invariants.sh #36 now keeps the track OUT.
  **Device check owed, not build-proven**: the speech comes out of the speaker with no headset, and out of the
  headset when one is connected; the route log line names the device Android uses and how long after our request,
  so a route lost about 6 s after every request on a phone means the app is not counted as playing there.
- Owner, 2026-11-24 (*"Kahin per bhi call mat karo"*): nothing on the speaking path calls
  the feature -- played only while a text was spoken, the request lapsed after 6 s of quiet and the next text
  began on Bluetooth. Only the switch and the service's onCreate call `PhoneSpeakerRoute.sync`.
- The key `speech_on_phone_speaker` is named in LangStore.kt only (#4b) and written with the other flags.
- **The request comes back after another app's hides it** (owner, 2026-12-10: *"kabhi phone mein a jata hai kabhi
  speaker mein ... jyadatar TalkBack ka ... speaker per chala jata hai"*). AOSP AudioDeviceBroker (android13 to
  android16-release): `topCommunicationRouteClient` honours, when no app owns the audio mode, ONLY the newest request
  (`addCommunicationRouteClient` always puts one first), and from Android 15 only while that one is active. So any app
  that asked for a communication device after us -- a voice note held to the ear, a VoIP call, an app that never
  clears its request -- hid ours for as long as its process lived, and an inactive request on top meant routing as if
  nobody had asked: TalkBack on Bluetooth. Ours was asked once and never again. Now Android's events decide, on the
  route's own thread, with no clock: `OnCommunicationDeviceChangedListener`, `OnModeChangedListener`, the device
  callback. When the communication device is not the built-in speaker while our request stands: during a call or
  voice chat (mode not NORMAL) nothing is done and the mode's return to NORMAL asks again; while another app is in a
  voice session (a voice-communication player, or a VOICE_COMMUNICATION recording) its end is waited for (playback and
  recording callbacks, registered only meanwhile, looked at once more after registering); and a change of the device
  ALONE is answered at the NEXT playback change, never at once -- an app asks for its device just before it talks, and
  answering at once would put its voice note on the speaker. The screen reader's next sentence is such a change, so
  the request is back for the sentence that needs it. Every step is in the log when logging is on.
- **What no request changes: media and the screen reader on ONE output** (2026-12-11, read in AOSP
  android14/15/16-release). `AudioPolicyManager::getNewOutputDevices` gives an output the device of the FIRST product
  strategy in the engine's ordered list that is active on it, and an app's preferred device counts only while no
  default-routing client is active there. Android 13 to 15 number the strategies in the config's order
  (`HandleGenerator`, a `std::map`): PHONE, SONIFICATION, ENFORCED_AUDIBLE, ACCESSIBILITY, ..., MEDIA -- so where media
  and the screen reader's voice share an output, media comes to the phone speaker while the screen reader talks.
  Android 16 keys them by the fixed ids (`AudioProductStrategyType`: MEDIA 0 ... ACCESSIBILITY 7) -- so the screen
  reader follows media to Bluetooth while media plays. They share one when media is not given the deep-buffer output
  (`useDeepBufferForMedia`) or a media app asks for low latency (the screen reader's TTS asks FAST, FLAG_LOW_LATENCY).
  Another app's player hides its device (`AudioPlaybackConfiguration.anonymizedCopy`), and no app chooses another
  app's output: this is stated, not "fixed". The route's log line names the device Android uses, how long after our
  request (about 6 s again and again, Android 15+, = the empty player is not counted on that phone) and whether media
  (USAGE_MEDIA/USAGE_GAME) was playing; a shared output leaves no such line, because our request still holds.
- The listeners' Executor is androidx's `ExecutorCompat.create(Handler)`. After `quitSafely()` it throws
  RejectedExecutionException for a callback in flight; `ICommunicationDeviceDispatcher` and `IAudioModeDispatcher` are
  `oneway` (android16-release), so Binder catches and logs it in our process and nothing reaches the system.

Proof: tools/verify/persist (the key, with its value, where the flags go; a wrong value is caught).
The model no longer gives the tree the empty player (patch 46, 2026-12-23, base 8d0c0e23/3b2891a4): whether a
phone "counts" a player that never plays a sample is not a dimension of our behaviour any more, and the histories
that dimension excused are ordinary checks again. CI health's run, their numbers, not mine: **5,084 of 5,084
sentences on the phone speaker with the keeper gone**, against 4,336 held and 748 not on the old model - the count
went UP because an excuse went away, not because coverage was lost. The old 4,590 figure was inflated by that
dimension.
What the model still cannot see, in the harness's own words: it grants the route synchronously inside the playback
callback, so the first syllable is assumed routed, while on a phone the ask is a binder round trip and the route may
land a few milliseconds later. That gap IS the device check, and the route log line (the device Android used, and how
long after our request) is the instrument for it. The green above is not evidence that the first syllable of a
sentence is on the speaker on a real phone.
`tools/verify/phoneroute/run.sh`: the REAL PhoneSpeakerRoute.kt of 6625ddc and the tree on a model of AudioDeviceBroker's
rules, 20,000 random histories x 60 events (other apps' requests, clears, deaths, voice playback and recording, media,
voice chats, calls, Bluetooth, the switch, 6 s passing, the screen reader's sentences), Android 13-16, one in five with
the empty player not counted: at every sentence that should be on the speaker (switch on, Bluetooth media, mode
NORMAL, nobody else talking, the player counted) the tree 4,590 of 4,590, 6625ddc 3,987 (603 on Bluetooth); 0 requests
while someone talked, 0 app voice routes taken (18,844 "ask the earpiece, then talk"), 0 events asking twice, 0
requests on an idle phone, every event settled, never two empty players; reported apart, a phone that does not count
the empty player: 494 of 494 sentences on the speaker (6625ddc 349). `EV_NEG=nolisten|nomode|nosession|atonce` FAIL
(109 not held; 555 and 2,324 requests during a call / a session; 614 voice routes taken).


**A RED THAT ACCUSES THE CODE OF SOMETHING IT DID NOT DO (2026-12-23).** Run 51388356065's build job said
"the unit tests FAILED in this build and did not block it" while the same job's notices said "12 run, every
test passed". Both were on the run given to the owner as proof. The cause: `unit-tests.sh` exited non-zero
when Gradle did, and the warning step printed a fixed sentence calling the tests red - what had happened was
that the retry loop spent its attempts on a repository failure and the step hit its timeout. So the verdict
is now `passed` / `failed` / `unfinished`, `unfinished` only when Gradle gave up on resolution and nothing in
the results says a test failed, and `gradle-retry.sh` carries a deadline (exit 75, EX_TEMPFAIL) so it stops
itself instead of being killed by the step. A red that names the wrong cause is the same class as a green
that measured nothing, and this one landed on the build the owner was told was proof.

## 45. The screen reader is recalled only after Easy Voice holds its engines

Owner's log, 2026-11-25 (*"jaise hi application ko update kiya ... us TTS se koi language read nahin kari"*):
after an update Google TTS answered `setLanguage(hi_IN) = -2` on every Hindi chunk, accepted every speak and never
called back -- not onStart, onDone, onError, nor onStop when it was stopped -- until its process was killed. The
same as 2026-09-23 (*"force stop karta hun to Google mar jata hai"*) and 2026-11-11 (*"ram ko clear karke ... fir
chalna shuru ho jata hai"*).

The order of our own steps made it, read in the three sources involved:
- **AOSP `ActiveServices`:** a service that is neither started nor bound is brought down. While Easy Voice's process
  is dead (the install force-stops it) nothing of ours is bound to any engine.
- **TalkBack `FailoverTextToSpeech`:** three failed speaks during the install move it to the next engine (Google),
  and it reads the installer's own screens with it. A change notice on TTS_DEFAULT_SYNTH (our recall) reaches
  `updateDefaultEngine -> setTtsEngine`, whose first act is `TextToSpeechUtils.attemptTtsShutdown(tts)`: its Google
  client is shut down at once, mid-sentence if it is speaking.
- **Ours:** `afterAppUpdated` recalled TalkBack BEFORE it started the service, and `MainActivity` recalled it on
  every open whether or not our service held anything. So Google's service lost its only client mid-sentence, was
  destroyed, and was re-created a moment later in the same process by our own bind. Google came out of that
  refusing the language and dropping every request (what is wrong inside Google is not visible to us; the sequence
  that triggers it is).

**The rule:** `recallScreenReader` is called only by the running service on itself -- onStartCommand (the
`EXTRA_RECALL` a start carries, or Android's restart after a kill) and the end of the startup walk -- because
onStartCommand always runs after onCreate, and onCreate's `initAllEngines` has made our keep-alive `bindService`
to every engine a language uses before it returns (a binding counts in AMS from that call). TalkBack leaving Google
then takes away one binding of two; the service stays and TalkBack's request is only stopped. Screens and the
update receiver call `recallWhenBound`, which starts the service with `EXTRA_RECALL`. invariants.sh #37 (three
selftest negatives: a screen recalling directly, the update recalling before the start, the extra ignored).

Logs (same day): when logging is switched on, the first lines are the build, the Android version and every
engine's state with any refusal and the engine's own answers at that refusal (`refusedWhy`, printed again with
every "again -- kept"); the prefetch line says when the engine refused the language.

### 2026-12-23: the recall waited for onCreate, and onCreate holds only the FIRST wave

Owner, 2026-12-23 (*"jaise hi main application ko update karta hun na, turant Google TTS mar jata hai, vo bind hi
nahin ho pata ... system ke jo installed TTS hote hain, vo acche se bind nahin ho pa rahe"*).

**The rule above was enforced against a condition that is not true when it runs.** `onCreate` binds only the FIRST
wave, the engines a language is set up on (`startNextInitEngine` -> `startEngineClient`); every other installed
engine is bound later, and only once EVERY first-wave init has landed (`initFinished` -> `startEngineClient`, when
`initializingIndex` reaches `firstWaveSize`). `onCreate` and `onStartCommand` are back-to-back messages on the main
looper (`handleCreateService`, then `handleServiceArgs`), and each first-wave init is a binder round trip through
the system's TTS manager, so the second wave is certainly not bound when the start's recall runs. So the start's
`EXTRA_RECALL` recalled the reader while every engine outside the first wave had neither a keep-alive binding nor a
started service, and #49's teardown did the rest: the engine TalkBack left was brought down mid-sentence, and it is
the one that comes back refusing every language and never answering. The walk's own end already recalled with every
engine held, so there were two recalls for one decision and the update path used the early one. This is also why
the 2026-12-10 undo ("every engine is held again") did not restore the behaviour: the engines are held
*eventually*, not at the instant the reader is called back.

**The rule now:** a start does not recall by itself. `onStartCommand` asks `recallWhenEveryEngineIsHeld`, which
recalls only when `initializingIndex >= walkList.size` and the pool is not empty -- so the walk's end is where it
happens, and a warm process (the walk long over) recalls at once, which is what a screen opening the app needs. The
empty-walk branch of `startNextInitEngine` (`count == 0`) no longer recalls either: it holds nothing, and a reader
told to come back with nothing of ours behind it is the same teardown. `startupScan()` there can fill the pool
later, and the walk's end recalls then. Nothing on the speaking path asks (#49 stands).

**The trade, stated:** the recall can now arrive later than it used to, by up to one 30 s watchdog per engine whose
init never lands (`startEngineClient`'s `postDelayed`). That is the price of never calling the reader back before we
hold anything, and it is the right way round: late speech is recoverable, an engine torn down under its own
sentence is not.

**Enforced:** `invariants.sh` #37 now has seven conditions: no other file recalls; no recall from outside the running
service; `onStartCommand` asks for it; `onStartCommand` does not recall; the gate waits for the walk; the walk's end
still recalls; the empty walk does not recall. The pre-change file fails four of the seven (the third, fourth, fifth
and seventh) and the fixed file passes all seven; `selftest.sh` gains two negatives (the gate removed, the empty-walk
recall put back) and its existing asked-for-recall negative moves to the new line.

## 46. A Piper voice is spoken in this process and is never an engine client

Owner, 2026-11-25 (*"inbuild hi Rakhna Hai ... more option ke andar Jo download Piper voices ... Koi compiler app
Kuchh Bhi Nahin ... ek hi app Mein Sab Kuchh"*). The inbuilt Piper voices (our own float16 copies of Piper's voices,
downloaded on the phone from huggingface.co/sachinbaria/easyvoice) are kept under the engine name `PiperVoices.ENGINE`, which is **no installed package**. They are voice
rows like any engine's (EngineFinder adds them to every scan result and to the saved scan's restore), a language is
set up on one in Voice setup, and the service speaks it itself (`loadVoice` -> `loadPiper` sets `piperChoice`;
`speakChunk` hands the chunk to `PiperEngine` with the same id, listener, commit, rate, pitch and volume an engine's
chunk gets; `onStop` stops `PiperEngine` by the utterance's order).

**The rule:** no `TextToSpeech` client is ever built for `PiperVoices.ENGINE`. AOSP's `TextToSpeech.initTts` binds
the DEFAULT engine -- Easy Voice itself -- when the one asked for is not installed, so a client for Piper would be
the self-binding CLAUDE.md records for 2026-09-22 (the engine pool holding a client bound to us: a loop through our
own SynthHandler, the phone mute until a force stop). The engine list is the one source of clients:
`buildEngineList` leaves Piper out of both the stored engines and the phone language's engine (the phone language set
up on Piper made it "the default engine" before this rule); `recoverEngineNotReadyMain` returns for it; the saved scan
(`ScanMemory`) does not carry its rows (they are read from the phone's files at every apply). invariants.sh #38, two
selftest negatives.

**Why it plays its own audio, and why it cannot be anything else.** Every other engine plays its own sound and tells
us when it is done. Piper is no other app, and the utterance's SynthesisCallback cannot carry a Piper chunk in order
between other engines' chunks (one `start()` per utterance, one sample rate, no "played" signal). So a Piper chunk
plays on `PiperEngine`'s own AudioTrack, and its end is an event: the track's marker at its last frame. A chunk
shorter than the track's buffer is filled out with silence, because a stream track does not start until its buffer is
full once (AudioFlinger's start threshold; AOSP's BlockingAudioTrack stops short utterances for the same reason).

**One chunk, one piece (owner, same day):** a chunk's sentences are joined into one reading in the form Piper's
training gives several sentences (each sentence's `^ _ ... $` ids chained), up to `MAX_IDS`; a sentence is cut only
when it alone passes `MAX_SENTENCE_IDS` (memory: one reading's grows with its length). See CLAUDE.md for the
measurements.

**Proof:** `tools/verify/piper/run.sh` -- the app's phonemize, ids, pieces and infer, lifted, on the app's own bridge
and eSpeak NG data, against piper-tts 1.8.0 itself: 20,747 pieces over all 176 voices the app offers IDENTICAL; the
sound of two voices (Hindi rohan medium, English kathleen low, noise 0) IDENTICAL to the sample (7,545,344 samples);
`EV_NEG=noflag|nonfd|nopad|nocluster|nojoin` all FAIL. speakpipe 200,000 vs HEAD 0 differ, 0 hangs, silences
identical.

**Streamed, as Piper's own libpiper streams (owner, same day, later: *"swiping ke time per ... latency a raha
hai"*).** A whole-model voice makes a chunk's entire sound before its first sample plays. Every downloaded voice is
now SPLIT once (`PiperSplit`: the cut piper1-gpl's `split_voice_for_streaming.py` makes -- the encoder up to the
tensor dec.conv_pre reads, renamed `z`, and the decoder from it -- done on the model file's own protobuf bytes, the
latent found by the weight `dec.conv_pre.weight`, which also finds older exports whose node has no "conv_pre" name)
and spoken chunk by chunk with libpiper's own rule (`streamPiece`: first chunk 32 frames, later chunks sized so
making one takes at most half the sound not yet played), except the context: 16 frames each side, not libpiper's 12,
because a "high" voice's decoder reaches further (en_US-lessac-high: 12 -> 1.6e-4 from decoding at once, 16 -> 4.0e-6). Rules that must hold:
- **a split is used only after its check on the phone** (`splitVoice`, noise 0: the whole model, the split decoded at
  once and the split decoded in chunks agree within 1e-3 of the peak); only then is the whole model deleted. A
  failed split is remembered (`split.failed`, by split version) and the voice reads whole;
- **the streamed level never clips**: Piper's per-sentence peak scaling cannot run ahead of a stream, so a streamed
  voice is scaled by the loudest raw sample it has made (starting from the check's) -- a louder chunk raises it
  before it is scaled (`level`);
- **no spinning**: both sessions of a split voice set `session.intra_op.allow_spinning` 0 (with spinning the
  decoder's first chunk waited for the encoder's threads: 43 ms against 15).

**Every voice, each once (same day):** the catalog is rhasspy's, then the voices only the fp16 collection has, then
four single voices pinned to a commit (Gujarati Nita and Arjun, Odia Ananya, Filipino); a key is taken from the
first source that has it. A voice with several speakers is one variant per speaker (`<key>#<id>`, the sid given).

**THE CATALOGUE IS OURS, AND IT SHIPS IN THE APK (2026-12-23, replacing the three sources above).** Owner, 2026-12-23,
asked whether the old source should stay as an option: *"the catalogue should not keep the old one, why would we; we
keep ours"*. The list is now ONE asset, `app/src/main/assets/piper/voices.json`, built by
`tools/verify/voicecatalogue/make.py` from `tools/verify/ttslatency/fp16-manifest.json` and read by
`PiperVoices.loadCatalog` -- nothing about it is fetched at run time, so a first launch cannot fail for want of a
catalogue. 228 voices, each two files in `huggingface.co/sachinbaria/easyvoice/piper-voices`: the weight-only float16
model and its config unchanged, named `<key>.fp16.onnx` and `<key>.fp16.onnx.json`, with the byte size and sha256 the
download is checked by. The old sources are gone from the code, not kept as a fallback, and with them the 35 voices
only the fp16 collection had (Dii and Miro in eight languages, Polish, Turkish, Persian, and six more Spanish,
Portuguese, French, Italian and Dutch voices) were gone for a few hours: 34 of them were brought back the same day by
copying the collection's own float16 files (already float16 as published, so nothing to convert), checking each
against the publisher's md5 and size, and running each through ONNX Runtime. The 35th, `fa_IR-haaniye-low`, was left
out for a day on that refusal; it is in the asset with its opset declaration corrected, and 53 ("The voice") records
why the refusal was the file's declaration and not the voice. The 4 voices the app cannot speak -- two Japanese
(OpenJTalk), one Thai (TLTK) and one Hebrew (Nakdimon), each a frontend Piper has and this app does not -- stay in the asset and are still
filtered out of the list, so a later conversion is one line of data and not a second catalogue. The two pinyin Chinese
voices speak through Pinyin.kt: pinyin4j for the readings (BSD, 324 KB), pypinyin's phrase dictionary for the
polyphones (MIT, 483 KB gzipped in the APK), and the digits spelled by the table in Pinyin.kt (the platform's
RuleBasedNumberFormat is @hide in AOSP and cannot be called from an app; ICU4J would be 14.5 MB for this one
function). Measured
on the host 2026-12-23 through zh_CN-chaowen-medium: "你好，今天天气很好。" and "我有3个苹果。" transcribe back word for
word, and "银行在哪里？" reads yin2-hang2, not yin2-xing2. The two Lithuanian voices are offered: Piper's Lithuanian frontend is eSpeak NG with a stress
dictionary, and eSpeak alone phonemises them (measured on the host 2026-12-23: `lt_LT-reginute1-medium` reading
eSpeak's phonemes for "Labas rytas, kaip sekasi?" gives that sentence back), with eSpeak's stress until Piper's
accent dictionary is carried. Preview still plays the recording its publisher publishes -- a recording was never
converted or uploaded, and one file for a voice of many speakers would preview a speaker nobody chose -- and the
catalogue carries that address per voice.

**AND THE RECORDINGS ARE OURS TOO (2026-12-23).** 3,004 of them -- one per speaker of every voice, which is 2,965 for
the rhasspy voices plus one each for the four singles and the 35 copied voices -- in `piper-voices/samples/<key>/`,
each copied from its publisher and checked against the publisher's own size and digest before upload and again after
it. `easyvoice_preview` points at ours for all 228 voices and at nothing else. One voice,
`en_GB-southern_english_male-medium`, has several speakers and only one published recording, so every speaker of it
plays that one file, as it did before.

**Proof:** `tools/verify/voicecatalogue/run.sh` checks every entry against the repository itself (Hugging Face's own
record of each file's size and sha256, each config downloaded and hashed) and fails on a missing file, a wrong size, a
wrong hash, a voice dropped, a voice invented, or a file in the repository that no entry names -- then puts nine
deliberate faults into a copy and requires all nine to be caught. `tools/verify/voicecatalogue/parse.sh` lifts
`parseEntry`, `parseCatalog`, `speakable` and the preview out of `PiperVoices.kt`, compiles them, and reads the asset
with the app's own parser: 228 entries parsed, 225 offered (224 until 2026-12-26, when Hebrew's frontend landed and
`he_IL-saspeech-medium` stopped being one of the three voices this app cannot speak), each with two files, a size, a
sha256, our base and an absolute preview, and each marker reading back as the same voice -- then breaks the catalogue
four ways and requires each to fail.

**Proof (streaming):** `tools/verify/piper/run.sh` section 3 -- `PiperSplit` on seven voices of every shape (medium
with If nodes and an old export's names, low, x_low and medium with sid, high, a float16 voice, a single Gujarati
voice) against Piper's own `split_model` at the same latent, and the app's `streamPiece` against the whole model,
noise 0; `level`'s four checks.

**EVERY SPLIT VOICE'S DECODER KEEPS ITS WORKING MEMORY WHILE IT SPEAKS** (owner, 2026-12-02: *"phone ki memory se
bilkul najdeek ... Karnal se bilkul najdi Ho Taki fast chale"*, then *"Jaise abhi yah fast Kiya Hai Vaisa Sab Kuchh fast
kar do ... Ram jyada hi hai"*). Without ONNX Runtime's arena every run asks the kernel for fresh pages for its working
memory and frees them after it. So a split voice's decoder session is made with the arena
(`sessionOptions(keepWorkingMemory)`; memory pattern still off), and the last decoder run of each request gives it
back (`runStoppable(giveBack)`: the run option `memory.enable_memory_arena_shrinkage` = `cpu:0`). Measured,
hi_IN-rohan-medium, x86 4 threads, 15.8 s of speech in six chunks: 268-275 ms without, 228-239 ms with (13% less;
13,792-17,248 page faults a 288-frame chunk without, 0 with); a request's first chunk 14-15 ms either way; RAM while
speaking +86-94 MB against +32-52, after it +40-49 against +32-35. ONNX Runtime REFUSES a give-back on a session
without an arena, so `giveBack` is passed only where `Loaded.decoderKeepsMemory`. The ENCODER keeps the old way: it
gains nothing (a stream of labels, 20.2-21.4 ms all three ways, 0 page faults). Where the file is makes no difference
(a model is read into memory once, when it loads).

**SIX VOICES STAY LOADED, AND A PRELOAD STEPS ASIDE FOR SPEECH** (owner, the same day). `PiperEngine.KEEP_LOADED` = 6
split voices (3 when one is whole; it was 3 and 2), and the service preloads that many of the voices its languages
are set up on: loading one costs 0.3 to 1.1 s (x86; a phone is slower), so moving between them -- and the voice or two
tried with Voice setup's Test -- loads nothing. Android's memory trim still unloads them all. A preload that finds a
speak request waiting on the synthesis thread (`speaksWaiting`) goes back to the end of the queue, so the screen
reader's first word after a restart is not queued behind six loads.

**A HEAVY DECODER'S CHUNKS KEEP UP** (owner, 2026-12-02: *"Jo run time per Kam Nahin kar raha hai ya FIR Jo fast
Nahin Hai ... sab Kuchh Sahi kar do"*). libpiper's chunk sizing makes a chunk smaller when the sound buffered runs low,
and a smaller chunk decodes 32 frames of context for fewer of its own (24 frames: 56 decoded), so a decoder near real
time -- a "high" voice on a slow phone -- falls further behind and stutters through a long text. `StreamClock.nextFrames(remaining)`: before each chunk the rest of the piece
is played through on paper at the decoder's last speed (`outcome`) -- with libpiper's chunks, and with chunks that
keep up (`keepUpFrames`: the smallest chunk made in at most 0.8 of its own playing time, (n + 32) r <= 0.8 n; when
that one is not ready before the sound runs out -- with 0.8 of the buffer as margin -- one chunk large enough that the
ones after it follow without a gap, r (keepUp + 32); a decoder slower than 0.8 of real time takes the largest chunk).
libpiper's chunk is taken when its way leaves no gap, or no worse a total of silence plus 0.1 s a gap
(`STREAM_GAP_SECONDS`: one pause is better than several short breaks). For r <= 0.34 the keep-up chunk is at most 24
and the two ways are the same, so every fast voice -- every Piper voice measured -- streams exactly as libpiper. The
first chunk is libpiper's 32 frames until the voice's own decoder has been measured, and then the smallest of 8, 16
and 24 whose piece plays through on paper with no more gaps and no more silence than 32's would at that speed
(`StreamClock.firstFrames`, 2026-12-26): 32 frames is 8,192 samples, 512 ms of sound at 16 kHz, and the first sound
waits for all of it, while a fast decoder makes 8 frames' worth in half the time. The speed it is sized from is the
slowest chunk of the request BEFORE it, not the slowest ever measured (`synthesize` replaces
`Loaded.secondsPerFrame` at each request's end): a running maximum is a ratchet, and one throttled paragraph would
keep the first chunk at 32 for the life of the process. A fixed smaller first chunk is NOT
free: with 8 frames the simulation leaves a gap in 38 of 40 requests at r = 0.2 and in every one at r = 0.3, so the
size is chosen from the measurement and never from a constant. `keepUpFrames` works its size out as a Double
and compares it before it becomes an Int: near r = 0.8 it grows without bound, and an Int of it overflowed (found by
the simulation: a decoder at 0.8 of real time was given the smallest chunks).

**Proof of the chunk sizes:** `tools/verify/streamsched/run.sh` lifts STREAM_* and StreamClock from the ref (libpiper's
rule) and the tree (gen.py checks streamPiece still does the bookkeeping the driver repeats) and simulates both on the
same requests -- labels, sentences, paragraphs of two to six pieces -- for decoders from 50x faster than real time to
slower than it (r 0.02 .. 1.2), steady and with +-15% noise a chunk: 34,000 requests, first sound IDENTICAL; fast
decoders (11,000 requests) chunk for chunk IDENTICAL; gaps 797,169 -> 34,096 and 205,137 -> 35,039 s of silence;
THE FIRST CHUNK'S SIZE IS SIMULATED TOO, in two passes of the same request: COLD, with no measured speed, must be
libpiper's chunk for chunk (0 of 3,400 requests differ when the ref is the tree before this change, every speed), and
WARM, with the speed the cold pass measured, must never move the first sound later and never leave more gaps (6,800
requests: 0 later, 1,271 earlier, mean 95 ms, most 518; gaps 163,463 -> 7,011 and 42,268 -> 7,272 s of silence);
wherever libpiper's rule leaves gaps, at most a tenth of them; with a steady decoder no request worse (more gaps, or
more silence + 0.1 s a gap); with noise 657 requests trade several short breaks for one pause up to 0.47 s longer
(counted, not failed). `EV_NEG=libpiper|nolook|noafter|always` all FAIL. With the real models the new chunks and
the kept decoder memory change nothing audible: `tools/verify/piper/run.sh` streamed vs whole model within 1.3e-5 (fp16
1.2e-4) over seven voices.

**PIPER IS THE ONLY IN-APP VOICE, SPOKEN AS PIPER SPEAKS (owner, 2026-12-03: *"Jo actual mein jo paper ka jo system
hai theek hai Vaisa hi Rakho ... Ham Khud modify karne ki Jaenge na to ulta Sidha ho jaega aur jo chij hai Hath se
likhi Hai ... jo bhi library Jo Kuchh available hai Usi Se Hi karvaiye"*).** sherpa-onnx spoke the in-app voices for
one build (2026-12-02, build 1037) and is gone with Ninada; the engine is this one again. Rules:
- **No self-made layer on Piper's steps.** A sound made ahead of its request, and sounds kept in memory and played
  again, were written on 2026-12-03 and removed before they shipped, at the owner's word: what is spoken is made from
  its request, at its turn, by Piper's own steps. Do not add them back without the owner asking.
- **A key from a network list is a plain name**, and such a list does not choose its own download base or preview:
  `PiperVoices.parseEntry` refuses a key with a path separator, NUL, "." or ".." or "#" (a key is a folder that Delete
  removes whole, and "#" splits a variant), and `parseCatalog` sets every entry's base and preview from its source.
- **`release(through)` stops only its own instance's orders** (the service's `orderOf(-1)`): the stop mark is the
  player's for the life of the process, and stopping through `Long.MAX_VALUE - 1` silenced every later service
  instance's Piper chunks in the same process.
- **sherpa-onnx's Piper voices are taken back, never downloaded again** (`PiperVoices.adoptSherpaVoices`, as the
  service starts, before `files/sherpa` is deleted): that build kept a Piper voice's model with sherpa-onnx's
  metadata appended, so the model is cut to its published `size_bytes` and checked by its published hash exactly as
  a download is; a voice that does not check, a sherpa-onnx model of its own, or a voice already here is left to go.

## 47. RETIRED 2026-11-26: Supertonic is removed, whole

The owner, 2026-11-26: *"super tonic chahie hi nahin ... latency bahut aati hai super tonic mein ... pura super
tonic ka jo humne banaya tha vah hata do"*. Everything #47 described is gone: `SupertonicEngine`, `SupertonicText`,
`SupertonicVoices`, `SupertonicVoicesActivity`, `assets/supertonic/`, its strings, its manifest entry, its tests,
`tools/verify/supertonic/`, and every routing branch (`supertonicChoice`, `loadSupertonic`, `supertonicWrapper`).
What it introduced for in-app engines in general stays: `InAppPlayer` (Piper's player, and since the same day
Ninada's and MMS's) and `InAppVoices` (#46's checks; `isInApp` names `PiperVoices.ENGINE` and the two
`VitsVoices` engines, invariants.sh #38 -- see #48). A phone that had the
model downloaded keeps `files/supertonic/` until the app's data is cleared or the app is reinstalled: nothing
reads it any more. A language set up on a Supertonic voice finds no engine of that name and falls back as any
missing engine does (Invert TTS, or silence until another voice is picked in Voice setup).

## 48. RETIRED 2026-12-03: Ninada is removed, whole

Owner, 2026-12-02 (*"Ninata pure pure Hata Do"*) and 2026-12-03 (*"onley paper voice hi acche kam kar de"*). Ninada's
voices (VitsVoices, VitsText, its screen, strings, tests and `tools/verify/vits`, `tools/vits`) are gone; Meta MMS went
the same day (2026-12-02). A phone that had them: `files/ninada` and `files/mms` are deleted as the service starts
(`InAppVoices.deleteRemovedFiles`), and a language set up on Ninada (`InAppVoices.REMOVED_NINADA`) or MMS is moved by
the next scan to the first voice it found for it, or goes back to not set up (`EngineFinder.repointUninstalled`); it
never becomes an engine client meanwhile (`buildEngineList`: `InAppVoices.isRemoved`). What #48 said about every
split voice's decoder memory, the six voices kept loaded and the heavy decoder's chunks is Piper's and is in #46.

## 49. Nothing of ours holds another app's engine alive (REVERSED 2026-12-24)

This rule used to require the opposite: every engine we bound was also STARTED, so this process dying could not
take its service down mid-sentence. The start is what made a wedged engine permanent - the owner's 1217 log has
the same binder (158767986) before and after a release, because a started service is never destroyed, and
onDestroy is where an engine tears its own synthesis and audio threads down. AOSP: "When the last client unbinds
from the service, the system destroys the service, unless the service was started using startService()". We now
neither start nor bind another app's engine service, so the platform destroys it when our last client unbinds,
and the next client's constructor is the ask ("This will also initialize the associated TextToSpeech engine if it
isn't already running", TextToSpeech.java). What carries the guarantee the old rule was protecting: the client's
own answers (onEngineProcessGone), the failed-build counter that marks an engine wedged after three clients that
cannot answer, and the log line that says so. `invariants.sh` #39 checks the absence of the start, the bind and
the ServiceConnection, and the presence of those three.

**A wedged engine is still asked for a client (2026-12-24), and the guard that refused it is gone (2026-12-27).**
`releasedEngineRefusesRebuild` was to refuse only an engine that had ANSWERED since the release - a voice list, or a
`setLanguage` SUCCESS, recorded on the wrapper as `answered` - because a cold engine is exactly the case where the
rebuild is the ask. The owner's 1227 log is why the rule was rewritten that way: after the cold-engine fix spoke
Hindi three times, Google went cold again, and the guard refused 21 restores over the next two minutes on a client
that had listed 0 voices and refused every `setLanguage`, each refusal claiming the engine was "still answering".
The rule never took effect: the guard's only marker, `releasedInstance`, was written nowhere in the tree, so it
returned false on every call and its `answered` clause never ran in a build. It was deleted rather than re-armed,
because a writer would re-arm the refusal path above and trade a known bound for an unknown one. What bounds the
hazard it described is the count: every release increments `failedBuilds`, at `FAILED_BUILDS_MAX` the engine is
marked `wedged` and `markUnavailable(WHY_WEDGED)` moves the language elsewhere, and a sound clears it. Bounded, not
prevented - up to three torn sentences and then the move. Three failed clients still mark the engine `wedged` and
still say so; they never stopped the ask, and now nothing else does either.

Owner, 2026-12-03: *"update ke bad Google TTS Nahin bola ... ek hi bar Mein vah zero Dikhai Hi Na ... working zero
Mein Aisa Hona Hi Nahin chahie"* -- and, the same day, Clear all on OnePlus leaving the phone silent.

**What the owner's logs show, every time.** After this process was killed while a screen reader spoke through it (a
force stop, 2026-09-23; an update of Easy Voice, 2026-11-25 and 2026-12-03), the engine came back answering, listing
NO voices (`setLanguage = -2, isLanguageAvailable = -2, voices = 0`), accepting every `speak()` and never calling back
-- not even `onStop` after our stop, which AOSP skips only for a queued item, i.e. the engine's synthesis thread never
reached our chunks. Until the engine's OWN process died: Clear all on the owner's phone fixed it every time.

**Why the engine's service was torn down, read in AOSP (main):**
- `ActiveServices.killServicesLocked`: a dying client's connections are all removed (`removeConnectionLocked`); a
  service left with no `BIND_AUTO_CREATE` connection that was never STARTED is brought down at once
  (`bringDownServiceIfNeededLocked` -> `isServiceNeededLocked`: `if (r.startRequested) return true`, else the
  connections) -- whatever it is in the middle of.
- The reader binds US, not the engine, so our keep-alive binding and our clients' sessions are usually the engine's
  only connections: its service was destroyed under the sentence it was saying, and made again in the same process a
  moment later by the reader's failover client or our restart. What breaks inside the engine then is its own closed
  code; that the teardown happens, and why, is AOSP's.

**The rule.** Every engine the keep-alive binding sees up is also STARTED (`keepEngineStarted`:
`startService(Intent(TTS_SERVICE).setComponent(component))`). `Service`'s class doc: *"A service can be both started
and have connections bound to it. In such a case, the system will keep the service running as long as either it is
started or there are one or more connections to it with the Context.BIND_AUTO_CREATE flag."* So our death removes only
our connections; the engine's service stays up, stops our speech the ordinary way (our caller identity's death:
`TextToSpeechService.CallbackMap.onCallbackDied` -> `stopForApp`), and the reader's failover client and our next
process find that same, working service.
- **When it is asked: at the keep-alive's connect (`onKeepAliveConnected`), and only there.**
  `ActiveServices.startServiceLocked` checks the ENGINE's uid (`getAppStartModeLOSP(appUid = r.appInfo.uid)`), which
  our own binding keeps active at that moment. Once per engine per process; a death of the engine's process
  (`onKeepAliveLost`) or its package changing forgets it, and the next connect asks again. A start refused while the
  engine's app is in the background is asked again at its next connect; one that can never work (no such service, a
  permission) is not asked again until the package changes. **A second ask after the engine's first accepted speech
  (`engineSpoke`, build 7153a96) was REMOVED the same day on the owner's word** (*"background mein mana hone par
  bolne ke baad dobara poochna ... sirf Hata Do baki sab Rahane do"*): nothing on the speaking path asks. Do not put
  it back.
- **Nothing is kept for ever.** When nothing uses the engine its uid goes idle and `ActiveServices.
  stopInBackgroundLocked` stops the started service ("Stopping service due to app idle") -- quietly, with nothing
  being spoken. We never `stopService` it ourselves: stopping it right after our own stop request is the same
  teardown-while-busy this rule exists to prevent.
- `Service.onStartCommand`'s default only returns `START_STICKY`; `TextToSpeechService` does not override it.

**What was designed and rejected first (owner: "lambi process ... Jugaad").** Releasing every hold on an engine that
listed zero voices twice and binding it again on the next utterance: a recovery after the fact, two lost utterances
per episode, and no help at all if the engine's whole process is broken. Do not bring it back; the cause is removed
here instead.

**OnePlus.** Clear all there kills Easy Voice itself (dontkillmyapp.com/oneplus: "No known solution on the developer
end"; locking the app in Recents, Auto-launch and battery settings are the user's). With this rule the engines it
leaves behind keep working, so TalkBack's failover speaks with them instead of going silent, and the recall brings it
back to Easy Voice when Easy Voice runs again.

**Enforced:** `invariants.sh` #39 (the connect starts it; `keepEngineStarted` calls `startService` with the
resolved component; it is called from the connect and from nowhere else -- no re-ask on the speaking path; the death
forgets it), five selftest negatives (two of them put an after-speak or a second ask back).
**Proof:** `tools/verify/restore/run.sh` S19-S22 (started once per process; refused in the background, then asked by
nothing until the next connect, which starts it; a refusal for good not asked again even at a new connect; an
update forgets it) with negatives `nostart|noforget|norefused|noupdate` all FAILING; speakpipe 40,000 vs 7153a96
(which still asked after a speak) 0 differ, 0 hangs, silences identical. On a phone only: that Google keeps speaking
through the next update of Easy Voice.

## 50. Every tab of the main screen is on screen, each label sized to its tab, each tab one node

Five tabs from 2026-12-03, four since 2026-12-08 (About and help back in the three-dot menu, `AboutActivity`), and
**since 2026-12-09 four of a new shape**: Main Settings, **Configuration**, **Download voices**, Advanced (owner: *"Pura
Ek tab Hona chahie configuration tab usmein yah Sare tab hone chahie ... Upar ki taraf ... pahla system wala Hoga Uske
Bagal Mein app voice wala"*, and *"download voiceis wala uska alag se tab rakhiye"*). The Configuration tab carries its
own row of two tabs at its top -- **System voice configuration** first, **App voice configuration** beside it --
material3's `SecondaryTabRow` (the library's row for tabs inside a page), each tab the same `MainTab` without an icon,
at least 48dp tall. **Since 2026-12-10 the first tab is "Modes"** (owner: *"Modes rakhna hai"*) **and a swipe walks the
FOUR main tabs only** (owner: *"configuration Mein Jaate Hain FIR Jo donon system voice Mein bich mein jo swiping Hoti Hai
vah swiping nahin rakhni hai"*): Configuration's own two tabs are chosen on its own row, and the one last chosen is kept
(`configTab`, rememberSaveable), so a swipe into Configuration shows it again. (From 2026-12-09 to 2026-12-10 a swipe
walked one flat order through the two inner tabs.) Download voices is the hub's two
buttons as a page (`DownloadVoicesScreen`, heading "Voices to download"); its Activity and the menu item are gone, and
so is the Donate screen: Donate is a section at the end of About (`DONATE_UPI_LINK`, `openUpiApps` in
AboutActivity.kt). Everything below holds for any number of tabs, at both levels.

Owner, 2026-12-03: *"screen per 5 tab completely dikhni chahie Kyunki Yahan per screen reader user hai ... Jaise four
tab dekh rahi thi vaise 5 tab bhi"*, and, on how: *"compose ka ... Jo automatically size Tay ho sakti hai screen ke
hisab se ... Koi Bada tablet ho ya FIR Bada Koi TV ho"*.

**The rule.** The tab row is FIXED, `PrimaryTabRow`: the library gives every tab an equal share of the window's width
on any screen, so all five are drawn, and explore by touch finds a tab only where it is drawn. A scrollable row
(`PrimaryScrollableTabRow`, each tab its own width, scrolled into view) put the fifth tab off a phone's screen; it
shipped once (build of 7153a96) and was rejected. Never scrollable again.

**The label takes the size that fits its tab, by Compose's own text auto-size** (`Text(autoSize = ...)`, foundation
1.13.1 `TextAutoSize`): Material's tab label size (`titleSmall`) wherever it fits -- a tablet, a TV, most labels on a
phone -- smaller only where a phone's fifth is too narrow. Two things the library does not do were read at its source
and are why the tab is `MainTab`, not material3's `Tab`:
- material3's `Tab` pads its text slot 16dp on each side (`Tab.kt` `HorizontalTextPadding`), which leaves 40-50dp of a
  phone's fifth; and `TextAutoSize` runs only inside a `Text` (its `TextAutoSizeLayoutScope` is a sealed interface),
  while a `Text` inside material3's `Tab` is a semantics CHILD: the delegate (ui 1.13.1,
  `AndroidComposeViewAccessibilityDelegateCompat`) then gives the Tab role to a fake child node, which TalkBack
  walks and other screen readers do not (#7). So `MainTab` is material3's Tab as material3 builds it -- a `Column`
  that is `selectable(role = Role.Tab)` with a bounded `ripple()`, the icon above the label -- with the NAME added
  LAST as a clearing node, the pattern every list row here uses: `LayoutNode.calculateSemanticsConfiguration` walks
  tail to head, so the clear drops the icon and label from the tree and the selectable, head-ward, still writes the
  Tab role, the selected state and the click on top. One node per tab, named by the title alone; `PrimaryTabRow`'s
  `selectableGroup()` makes the "1 of 4" (and `SecondaryTabRow`'s the "1 of 2" inside Configuration).
- `TextAutoSize.StepBased` counts text as fitting while it stays inside its box and maxLines, and a word wider than
  the line is split across two lines by the line breaker (a desperate break) without counting -- at a larger font
  setting "Advanced" came out "Advance" / "d". `WholeWordsAutoSize` is StepBased's own search with one more test from
  the library's own measurement: `MultiParagraphIntrinsics.minIntrinsicWidth` (the longest word at the size tried)
  must fit the line. It implements the library's public `TextAutoSize` interface and lays the text out only through
  the scope's `performLayout`; no width of ours anywhere (the tab's width is `PrimaryTabRow`'s, the sizes Material's
  type scale and a 10sp floor reached only where nothing larger fits, the label then ellipsized; the floor was 6sp until
  2026-12-27, when it was raised as a guarantee for widths below the smallest the app supports, NOT as a fix for the one
  label whose longest word is already as wide as its tab - docs/CODE_NOTES, "the tab label's size is capped by fit").

**Enforced:** `invariants.sh` #40 (a fixed `PrimaryTabRow`, no scrollable row; `MainTab` is `Role.Tab` with the name
as the clearing node after the selectable; the label auto-sized by `WholeWordsAutoSize`, whose test includes the
longest word), four selftest negatives. **Proof, on CI's emulator:** `AccessibilityChecksTest.
mainScreenTabsFitEveryWidth` lays the main screen out at 320dp, 360dp, 393dp and the device's own width, and at font
scale 1.3: every tab displayed, every label broken only between words and never ellipsized (its text layout read in
the unmerged tree); `mainScreenMoreOptionsMenuOpen` finds "About and help" in the menu, once, and no Donate or
Download voices item; `mainScreenDownloadVoicesTab` opens the third tab; `mainScreenSwipeFollowsTheTabs` swipes the
four tabs both ways, and a swipe out of and back into Configuration keeps App voice configuration chosen; invariants
#40 fails a swipe that reaches `configTab` (selftest negative); `aboutScreen` finds the Donate section;
`assertEveryControlIsOneNode` holds for every tab in every test.

## 51. A Piper chunk is queued ahead like an engine's: held until its turn, taken back or stopped with it

Owner, 2026-12-08: *"paper voices ki bhi apni speak wali aur Hamara speakpipe wala Agar donon mix hota hai ... processing
Thodi Jyada Ho Jaati Hai To time Jyada Lagta Hai ... speak wala Jo system Hai vah Ek Hi Jagah ka use Karen"*.

**What was slower.** An engine's next chunk on the same engine has been handed over while the one in front plays since
2026-10-01 (QUEUE_ADD), so it is heard the moment that one ends. A Piper chunk was handed to PiperEngine only when the
chunk in front had ENDED, and heard only after its own first synthesis (eSpeak, the encoder, the first decoder chunk):
a silence at every change into a Piper voice and between two Piper chunks.

**The rule.** The speak pipeline is one: `queueNextAhead` queues a Piper chunk too (`queuePiperAhead`), behind a chunk
of Piper's own or of ANY engine, with the id, listener, rate, pitch, volume and commit `speakChunk`'s Piper branch
gives it. The request is HELD (`Request(held = true)`): PiperEngine makes its sound at once and the player
(`InAppPlayer`) keeps it in memory, in order, and never starts a held item (`startNext`: `if (!next.item.released)
return`). `promote` -- the chunk in front has ended -- commits it (under `syncLock`, `speakingPkg` names Piper, so an
interrupt from then on stops it) and only then lets it play (`PiperEngine.startHeld`). A chunk in front that fails takes
it back alone (`cancelAhead` -> `PiperEngine.cancel`: its inference is terminated, its sound dropped, the utterance's
other chunks untouched). An interrupt while ANOTHER engine's chunk speaks stops Piper too: the commit of the queued
chunk records its utterance in `piperAheadGeneration`, and `onStop` reads it in the same monitor entry. The request is
the real next chunk, made from its own text by Piper's own steps -- not a guess made ahead (2026-12-03).

**The player, read in AOSP's own source first** (frameworks/av at main, android-7.0.0_r1, 8.0.0_r1, 11.0.0_r1,
12.0.0_r1): a stream track starts once its written frames reach its start threshold (Track::isReady); the threshold
defaults to the whole buffer; a flush makes it fill again. So:
- **the buffer** stays AOSP's minimum raised to 100 ms (`bufferFrames`): a Piper chunk's first sound is one decoder
  chunk (8,192 samples, 371 ms at 22,050 Hz) written at once, which fills any buffer below it -- the buffer size never
  delays the first word, and a deeper one would only hold more unplayed sound. It can never be a FAST track: FastMixer
  needs the output's own sample rate (Threads.cpp createTrack_l), and resampling Piper's sound was rejected
  (2026-10-14, quality);
- **a chunk shorter than the threshold** never starts by itself: up to Android 11 it is filled out with silence (up to
  100 ms before its onDone); from Android 12 the threshold is lowered to the chunk instead
  (`setStartThresholdInFrames`, API 31) and nothing is added;
- **one track serves both voice rates** (16,000 and 22,050 Hz): `setPlaybackRate` on the idle track -- AudioTrack's own
  javadoc: "may also be used to repurpose an existing AudioTrack for playback of content of differing sample rate" --
  where a new track (createTrack in audioserver) was made at every change between a 16 kHz and a 22 kHz voice;
- **a failed chunk** is flushed when its failure is handled, so its retry on another engine is never heard under it;
  the rest of its sound, still coming from the synthesis thread, is not played (`broken`).
The other two buffers in the app are not ours to size: an engine plays its own audio in its own process (AOSP's
BlockingAudioTrack), and the keep-alive's is the SynthesisCallback's own (`start()` takes no buffer). The phone-speaker
keeper's track is AOSP's minimum and never written (#44).

**Enforced:** `invariants.sh` #41 (the held request, startHeld only in promote and after its commit, the take-back,
the interrupt, the player's held and taken-back items), seven selftest negatives. **Proof:**
`tools/verify/speakpipe/run.sh` -- the service's real speak loop of HEAD and the tree with Piper chunks among engines'
(40,000 scenarios): 0 differ, 0 hangs, 0 wrong voices, no chunk heard later, silence between chunks 3,999,370 ->
2,383,278 ms (-40%); with no Piper chunk (`EV_PIPER=0`) identical to HEAD; five negatives
(`nopipercancel|noheld|nopiperstop|nopromotecommit|nostartheld`) FAIL. `tools/verify/inappplayer/run.sh` (new): the
REAL InAppPlayer.kt of the tree and of HEAD on an AOSP-shaped AudioTrack (start threshold, flush, marker, blocking
write interrupted by pause) and one virtual clock -- 20,000 seeds x Android 11 and 12, 0 failed checks; HEAD's player
against the tree's on plain scenarios 20,000 of 20,000 identical (callbacks with their times, every frame heard);
silence between chunks 1,562,547 -> 755,753 ms; tracks made 5,879 -> 3,773; silence added on Android 12: 0; seven
negatives (`noheld|nocancel|nofailflush|nobroken|pad31|norate|nopoke`) FAIL.

## 52. Every engine is held by a client of ours; nothing of ours binds another app's engine; Piper binds at load

The keep-alive half of this rule is deleted with the binding (#49): there is no bindService to be plain or
otherwise. What remains, and is still checked: the startup walk builds a client for every engine in use and then
the second wave for the rest, so no engine is left dormant for want of a client; and the Piper bridge binds its
three entry points in its own JNI_OnLoad.

Owner, 2026-12-09, on the binding list given the day before: *"han Sabhi kar dijiye ... second wala nahin karna hai to
mat kariye"* -- items 1, 3, 4 and 5 were done, item 2 not. Owner, 2026-12-10: *"binding wala jo hai vah sahi tarike se
nahin hua hai ... application update ke bad Google TTS kam kar raha tha but ab ... fir se gadbadi ho gai hai"* --
**items 1, 3 and 4 are UNDONE**; 2 stays not done, 5 stays done.

**Why the regression showed in the last two updates and not the one before.** What decides whether an engine's
service survives an update of Easy Voice is what the DYING process held: the install force-stops it, and AOSP
`ActiveServices.killServicesLocked` takes every connection of that process away at once (#49). Build 1042 was the
first whose process held only the engines a language used; it was the dying process for the first time in the update
1042 -> 1043, and again in 1043 -> 1044 -- exactly the two updates after which Google went silent again. The engines
it no longer held include other TTS apps that bind Google themselves (a router such as AutoTTS, installed on the
owner's phone): through build 1041 our process bound them AND started them (keepEngineStarted, #49), so their own
clients of Google outlived our death; with them unheld, Google's service lived only by its own started state. What
breaks inside Google, and whether its started state holds, is its own closed code: no harness can show it, and none
was written up as proof. The rule is the build that worked.

1. **Every engine is bound, built and started again** -- the engines in use first, the rest in the second wave once
   those have answered (`startNextInitEngine`, `initFinished`, 2026-10-01). No `dormant`, no wake on need.
2. **Never `BIND_ABOVE_CLIENT`.** AOSP `ProcessServiceRecord.modifyRawOomAdj` makes the BINDING app one level less
   important (VISIBLE to PERCEPTIBLE), so under memory pressure Easy Voice would be killed before its engines -- and
   a screen reader fails over when its own engine dies (#43).
3. **The keep-alive binding is `bindService(intent, conn, BIND_AUTO_CREATE | BIND_IMPORTANT)`** -- no
   `BIND_INCLUDE_CAPABILITIES`, no executor: its four callbacks arrive on the main looper as they did through 1041.
4. (The Test button still waits for an engine that is still starting, as an app voice does -- `awaitAppEngineStarting`
   with its own note; it no longer wakes anything.)
5. **The Piper bridge binds its entry points in its own `JNI_OnLoad`** (`RegisterNatives`, one method per call): ART no
   longer looks the three symbols up by name at their first call. A signature that ever drifted costs only that
   binding; the exported `Java_*` names stay as the fallback (`piper_exports.map` exports `JNI_OnLoad` beside them).

**Enforced:** `invariants.sh` #42 (the second wave is made and started; nothing named dormant or woken; the keep-alive
binding is the plain one, with neither capabilities nor its own thread; no BIND_ABOVE_CLIENT outside comments; the Piper
JNI_OnLoad registers and is exported), five selftest negatives. **Proof:** the service is build 1041's (c6fd349) but
for the Test wait; `tools/verify/restore/run.sh` and `coldstart/run.sh` are 1041's again and ALL PASS (restore 16
scenarios; coldstart 413 cases); `tools/verify/speakpipe/run.sh` 200,000 scenarios vs HEAD 0 differ, 0 hangs, silences
identical; invert ALL PASS; `tools/verify/registernatives/run.sh` keeps the Piper half. On a phone only: Google after
the next update -- and if it ever goes silent again, the owner's log (logging on before the update) says whether
Google's start was refused ("Keep-alive: ... not started yet") in the process that died.

## 53. A Piper voice ONNX Runtime cannot open is never installed; the release ships the smaller ONNX Runtime, checked

Owner, 2026-12-10: *"application ki jo size hai vah bahut jyada ho rahi hai ... native Optimisation ... koi bhi function
Aisa Na Ho ki work na Karen Sare work karne chahie aur Optimisation bhi Rahe aur file size bhi kam ho"*, and *"Puri
application ke andar ... Kuchh Bhi bag Mile ... usko fix karna hai"*.

**The voice.** The fp16 collection (IhorShevchuk/piper1-voices-fp16-quantized) offers `fa_IR-haaniye-low`, whose graph
runs CumSum on float16 while declaring opset 13 -- opset 13's CumSum takes no float16 -- so the graph is invalid per the
ONNX schema and ONNX Runtime refuses it at load: ORT_INVALID_GRAPH, "Type 'tensor(float16)' of input parameter (5063)
of operator (CumSum) in node (CumSum_3130) is invalid", the same on 1.22 and 1.23 here and the same message the app's
own 1.32 recorded, and onnx.checker refuses it too. THE DECLARATION WAS THE DEFECT, NOT THE WEIGHTS (2026-12-23, owner:
*"a voice should not be broken"*): at opset 14 -- the first opset whose CumSum admits float16, no node touched, the file
still 31,690,210 bytes -- the same model opens at ORT_ENABLE_ALL and speaks (1.38 s of audio; envelope correlation 0.80
with the publisher's own int8 copy of the voice on the same ids), and the publisher's five other Persian voices, which
run CumSum on float16 at opset 15, always loaded. It is in the catalogue as `fa_IR-haaniye-low`, with its manifest entry
and its recording. What was wrong here for a day was the reading, not the build: ONNX Runtime has no float16 CumSum
kernel at any opset (float, double, int32 and int64 at 11-13 and again at 14), so at opset 14 it runs the float kernel
behind a precision-free cast -- the kernel our reduced build keeps, as the 34 collection voices already shipped (fp16
CumSum at opsets 15 and 17) show. The rule to carry: an opset declaration is not evidence about the weights, and a
schema-level refusal is a statement about the file's declaration, not about whether a voice can speak. NOT VERIFIED,
and not to be written as if it were: the corrected file has not been run on the app's own reduced 1.32 library (arm64
only, and 1.32 is installable nowhere), so `cannotOpen` on a device in one build is what settles it.
The app listed it, downloaded it, and it never spoke: no step asked
whether the runtime can open a model. Now `PiperVoices.download` asks before the voice is marked installed
(`PiperEngine.cannotOpen`: the model opened with the speaking session options, ORT_ENABLE_ALL, and closed). A refusal is
exactly ORT_INVALID_GRAPH, ORT_NOT_IMPLEMENTED (no kernel), ORT_INVALID_PROTOBUF and ORT_NO_MODEL -- measured on ONNX
Runtime 1.32: haaniye INVALID_GRAPH, a uint8 Einsum NOT_IMPLEMENTED, random bytes INVALID_PROTOBUF, a catalog model
opens; an empty file (INVALID_ARGUMENT), a missing one, memory or a thread are no verdict and install nothing different
from before. A refused voice is not installed and the screen says so (`piper_failed_unusable`); `ensureActive()` after
the open honours a Cancel pressed meanwhile. A voice already on the phone that reads whole (its split failed, as every
unopenable model's does) is asked on the split thread (BACKGROUND priority), never on the thread speech waits on, and
once per build (`opens` marker: ONNX Runtime's version and the build number) -- a whole model is tens of megabytes and
up to a second to open, which must not return at every start of the process a screen reader depends on. A refused one
is removed (`PiperVoices.delete`: the rows change, a language on it moves at the next scan).

**The runtime.** The official ONNX Runtime 1.32.0 AAR is 36.3 MB on arm64 (NNAPI, XNNPACK and -- since 1.24 --
WebGPU/Dawn compiled in, every operator of every domain; 1.23 was 19.2 MB), two thirds of the APK's native code. The
app adds no execution provider and runs Piper's models on the CPU. CI's build job makes the same release with ONNX
Runtime's own build script and operator reduction (`tools/ci/ort/build.sh`: `tools/ci_build/build.py`, Release, LTO,
`--disable_ml_ops`, `--no_telemetry`, `--include_ops_by_config tools/ci/ort/ops.config`) and packs our two libraries
into the official AAR (`package_aar.py`); the operators are every catalog model's (`scan_catalog_ops.py`, 398 models: 59 operators at
ai.onnx opsets 13/15/16/17/18 and com.microsoft Gelu) plus what the optimizer can create, at those opsets, and every
other non-ML domain whole (`make_ops_config.py`). arm64 36,307,776 -> 19,658,016 bytes, armeabi-v7a 25,791,800 ->
13,354,652; the release APKs, built here end to end with it, arm64 54,995,131 -> 37,811,325 bytes and armeabi-v7a
44,314,510 -> 31,356,358 (with eSpeak NG's data recompressed by zopfli, 9,613,713 -> 9,168,606, every entry unpacked by
ZipInputStream identical). **No telemetry** (owner, 2026-12-10, asked first): ONNX Runtime's Android telemetry is the
1DS SDK with `ai.onnxruntime.telemetry.HttpClient`, whose natives a `--no_telemetry` library does not have; their one
caller is ONNX Runtime's `TelemetryInitializer` provider, which the manifest removes -- and must keep removing, or the
app would fail at its start. Our JNI library exports the official one's 179 `Java_*` entry points exactly and imports
only `OrtGetApiBase` and the CPU provider. Gradle takes it with `-PevOrtRepo=<dir>`, from that repository ONLY (`exclusiveContent` in
settings.gradle.kts: a build that asked for it cannot quietly take the official one), for the APKs and the bundle
alike; without the property (local builds, the emulator jobs) the official package comes from Maven Central. If it
cannot be built the release ships the official package and its notes say which (`EV_ORT`). Every APK is checked for
the kind it was given (`tools/check/ort-inside.sh`: the official library exports
`OrtSessionOptionsAppendExecutionProvider_Nnapi`).

**Proof, run as well as read:** `tools/verify/ortreduced/run.sh` builds the same operator set for the desktop (ONNX
Runtime's build.py, Linux x86_64, no LTO -- which changes no kernel) and runs `tools/verify/piper` on it
(`EV_ORT_NATIVE`, ONNX Runtime's `onnxruntime.native.path`): ALL PASS with the official run's numbers (sound IDENTICAL
to Piper's, split and streamed differences equal), the harness's eight voices open, and Det -- outside the set -- is
refused ORT_NOT_IMPLEMENTED, so the reduced library is the one in use. Statically: every node of seven models covering
every operator signature of the catalog that ONNX Runtime opens (the eighth is haaniye's), as loaded and as
ORT_ENABLE_ALL optimizes them, has a kernel among the reduced build's registrations (40,205 nodes, 0 missing; a config
without CumSum is caught at its 98 nodes); ort-inside.sh tells both kinds apart and fails the wrong one; both arm64
libraries are 16 KB aligned; our JNI library imports only OrtGetApiBase and the CPU provider. A model the reduced build
could not run would be refused at download by the check above (NOT_IMPLEMENTED), not fail at every word. **Enforced:**
`invariants.sh` #43 (the download's check before the marker and its ensureActive; the on-phone check on the split
thread; the four refusal codes; `$EV_ORT_ARG` on both release builds; ort-inside.sh run; the exclusive repository; the
ops config used; with no telemetry, the TelemetryInitializer still removed; the eSpeak data a stored zip in xz, stored
in the APK, read through XZInputStream, the old zip never beside it), eight selftest negatives. On a phone only: the
smaller library speaking every voice (CI's emulator jobs use the official package).

**The eSpeak NG data in xz (2026-12-11, superseding the zopfli zip of 12-10).** `tools/ci/espeak.sh` writes a zip of
STORED entries (sorted, one fixed timestamp) and compresses it whole with xz (`-T1 --check=crc64
--lzma2=preset=9e,dict=8MiB`): 9,168,606 bytes as the zopfli zip, **7,165,236** as this, the same 373 files; rebuilt,
the same SHA-256. Gradle stores it in the APK as it is (`noCompress += "xz"`) and refuses to package the old zip beside
it. `PiperEngine.ensureEspeak` reads it with the same `ZipInputStream` as before, through XZ for Java 1.12's
`XZInputStream` (0BSD; its Java 8 classes -- the Java 9 ones under META-INF/versions are not dexed), which checks the
CRC64 as it reads: a damaged copy is refused (`CorruptedInputException`), never unpacked short. Measured: every APK
1,955,482 bytes smaller (local release build; the decoder's own dex about 16 KB); unpacking 19 MB takes 650-750 ms on
this desktop against 135-145 for the deflate zip -- once, when the data's version (the eSpeak commit) changes, which
this change does not, so a phone that has unpacked it does not again. The decoder holds an 8 MiB dictionary while it
unpacks (a dictionary as large as the data saves 33 KB more). Proof: `tools/verify/espeakdata/run.sh` -- the app's REAL
unpack, lifted from ensureEspeak, gives the 373 files of the old zip byte for byte (and of an independent xz + zipfile
reading); `EV_NEG=noxz` FAILS; `tools/verify/piper` and `registernatives` read the new data: ALL PASS / IDENTICAL.

**Packed tighter the same day: 7,165,236 -> 7,067,456 bytes (-97,780 in every APK).** The zip holds the other files
first, then the dictionaries, each group by size and then name (dictionaries of a size sit together), and xz takes
`lc=4,pb=0` (the literal coder reads more of the byte before; no 4-byte alignment). Measured on the same data: `lc=4`
-27,696, `pb=0` -22,460, both -49,816, the order -97,780 in all; the dictionary stays 8 MiB, so the unpack holds no
more memory (24 MiB would save 33 KB more for 16 MiB more). Rebuilt twice, the same SHA-256; the app's real unpack
gives the 373 files of the old data byte for byte (`tools/verify/espeakdata` with `EV_REFERENCE` = the old data
unpacked) and of an independent reading; unpack time the same within noise (old 877/983/925 ms, new 858/933/952 on
this desktop). `espeak.sh` keeps how it packed (`app/espeak/espeak-ng-data.recipe`, outside the assets, so the APK
never carries it) and builds again when that changes; `espeak-ng-data.version` stays the eSpeak commit, so a phone
that unpacked the data does not again -- its files are the same.

**WHAT THE RETIREMENT TOOK, AND WHAT IT DID NOT (corrected 2026-12-23).** Two harnesses were
retired: `tools/verify/espeakdata` (which read the whole-data archive
`piper/espeak-ng-data.zip.xz` that the app replaced with a core archive plus per-language
downloads - that asset is gone, so its proof of the data UNPACK is gone with it) and
`tools/verify/espeakcompile` (which compiled every dictionary with the app's own
`piper_bridge.c` espeakCompile). The second proof did NOT die: the harness's driver survives
as `tools/verify/espeakdicts.c`, `tools/verify/piperhost.sh` builds it as `compile-dicts`, and
`tools/verify/espeaktree.sh` runs it over every dictionary of the catalogue, so `piper` and
`registernatives` - which call piperhost in their build - still exercise the app's own
dictionary compile, and the compile gate builds them. Do not rebuild a dictionary harness:
it exists under another name.

**VERIFIED AGAIN SINCE 2026-12-23, BY `tools/verify/espeaktree.sh`.** The unpack's harness
(`tools/verify/espeakdata`) is the one that went, but the proof was rebuilt under another name and
it runs in CI: `tools/verify/espeaktree.sh` reads the assets the app SHIPS
(`app/espeak/assets/piper`, the same directory `app/build.gradle.kts` adds as an assets source
set), unpacks the core archive the phone unpacks (`espeak-ng-core.zip.xz`), takes every language's
files from the catalogue (`espeak-languages.txt.xz` F lines) and checks each against the
catalogue's SHA-256 and size, builds the manifest from the L lines, and compiles all of the
catalogue's dictionaries with the app's own `espeakCompile`. Every compiled dictionary is then
checked byte for byte - SHA-256 and size - against the catalogue. It runs in the compile gate:
`tools/verify/piper/run.sh` calls it before its `EV_COMPILE_ONLY` exit, and
`tools/ci/harness-compile.sh` builds every harness on each push that touches `app/**` or
`tools/**`. The gate's own log at 7e4f4f6a shows the compile walking every dictionary to the last
one (`yue`) before `piper` moved on to its Kotlin half.

**THE GATE'S PRICE, COUNTED (2026-12-23).** Six app changes made tonight each broke a harness
that lifts app code, and the compile gate found every one of them (patches 41, 42, 44, 45, 46, 47 -
the last two also harness-only: `runlang`'s `Locale.of` inside the lifted `IsoCodes.kt`, and
`scansched`'s stand-in service needing a counting no-op for `startFromVisibleMoment`). Six is not
bad luck; it is the cost of changing an app that sixty-odd harnesses reach into, and it is cheaper
than the alternative, which is a lift that silently stops lifting and reports green against a
lookalike. When an app change touches a function a harness lifts, budget for the harness in the
same change.

**THE APP'S OWN INSTALL PATH IS COVERED TOO, SINCE LATER THE SAME DAY.**
`tools/verify/espeakunpack` lifts `PiperEngine`'s install code itself (`catalog`, `ensureEspeak`,
`unpackCore`, `ready`, `install`, `fetch`) and runs it, so the Kotlin path is not the gap it was:
it asserts that every entry of the core archive lands at the same path with the archive's SHA-256
and size, that the four tables are where eSpeak looks and the version stamp holds the asset's
version, that a language's file and dictionary sources land where eSpeak looks with the
catalogue's SHA-256 and size, that a second install fetches nothing, and that a stale stamp
unpacks the tables again. Its three negatives are run rather than claimed: a file written to the
wrong place, one source skipped, and a stamp ignored each make it fail. It is in the compile gate
like every other harness.

**WHAT IS STILL NOT COVERED: the network.** Both harnesses read the per-language files off the
disk - `espeaktree.sh` from the assets, `espeakunpack` from a copy the replaced `fetch` reads - so
nothing here proves a download from eSpeak NG's repository works, only that the bytes it must
produce are the catalogue's and that they land where the app looks for them.


## 54. Piper's voice folders: nothing unfinished stays, a voice being downloaded is never touched

2026-12-11, the owner's whole-app sweep (*"Kuchh Bhi bag Mile Kuchh Bhi gap Mile"*). A Piper voice lives in
`files/piper/voices/<key>/`, and a folder is a voice only when its `voice.json` (written LAST), its config, and the
whole model or a checked split are there (`PiperVoices.finished`, the one question the list and the clean-up ask).

- **What was wrong.** A download the process died in (the phone off, the app cleared, a crash) left its folder: the
  config and up to 60 MB of model or `.part`, no `voice.json`. It was listed nowhere -- not on the Downloaded voices
  list, so no Delete could reach it -- and nothing ever removed it. A voice deleted while its split was still writing
  its halves could leave a folder the same way (the split creates a file after the deletion has walked the folder).
- **Now.** As the service starts, after the sherpa-onnx take-back (which also writes its `voice.json` last),
  `PiperVoices.deleteUnfinished` deletes every folder that is not a voice -- never one being downloaded: a download
  registers itself (`downloadsFlow`) under `filesLock` before its first file, and the clean-up decides and deletes each
  folder under the same lock, so one never meets the other halfway. A deleted voice is unloaded on the synthesis
  thread and its folder deleted on the split thread after any split of it in flight (`PiperEngine.forget(key) {...}`).
- **Not done, on purpose:** a folder whose `voice.json` is there but unreadable is kept (it is not listed either), so a
  file of another build is never thrown away by this one.

Proof: `tools/verify/piperfiles/run.sh` -- the REAL code lifted from PiperVoices.kt (gen.py) on real folders: 4,000
random cases (13,992 folders: voice.json, config, model, halves, split.json right, of another version or broken, .part
files, a download registered either way), every folder kept or deleted exactly as the rule written out on its own says
(5,701 kept, 2,815 of them downloads; 8,291 deleted; files beside the folders untouched); and 400 rounds of downloads
registering while the clean-up runs: 4,800 downloads, none of their files deleted after registering.
`EV_NEG=nolock` (183 files lost), `noregcheck` (1,057 wrong), `nosplit` (115 voices taken), `keepall` (8,291 left) all
FAIL. `invariants.sh` #44 and five selftest negatives.

## 55. The Test button waits for a starting engine on Voice setup, never on the synthesis thread

2026-12-11, the owner's goal (*"Kuchh chhoti si jagah per Bhi Koi gap Mile ... usko fix karna hai"*), found by running
the real service on the JVM (Robolectric) and read in AOSP before the fix.

- **What was wrong.** Voice setup's Test speaks through Easy Voice's own `TextToSpeech` client, and its utterance waited
  inside `onSynthesizeText` for a voice whose engine was still starting (2026-12-09: heard instead of dropped). That
  thread is the screen reader's too, and AOSP stops only the CALLER's own current item on a flush
  (`TextToSpeechService.stopForApp` -> `maybeRemoveCurrentSpeechItem`, read in AOSP main), so the screen reader's speech
  queued behind the Test -- up to the engine's 30 s init watchdog when the engine never answered (28.8 s measured).
- **Now.** `VoiceRows.speakTest` asks `whenReady(enginePkg, retry)` before it speaks; Voice setup answers it
  (`testWhenReady`): speak now when its test client is up and the engine is not starting
  (`EasyVoiceTtsService.engineStarting`, the same state 0/1 the service's own wait reads), else keep the Test and wait
  with coroutines -- `testClientReady.first { it }` (the client's own init, any status), then
  `engineEvents.first { !engineStarting(pkg) }` -- and say it (`retry`). `engineEvents` is a StateFlow ticked by
  `engineSettled()`, the event the service's own waits wake on. One Test is kept at a time: a new press replaces it,
  Previous/Next and leaving the screen drop it. The service's bypass branch never waits for a Test.
- **Kept, by design:** a screen reader's OWN utterance still waits for its language's engine after a cold start
  (2026-10-01): its next swipe flushes it, because that item is the reader's own.

Proof, on the JVM through Robolectric 4.18.1 with the real service (set up for the run, not committed): kept while the
test client and Google were starting, a second press replacing the first, said exactly once when Google answered (at
its init watchdog, 29,870 Android ms), said at once when the engine was not starting; dropped by Next language and by
leaving the screen (3 of 3). The service's smoke run: the Test text no longer waits (it took 28,800 Android ms
before). `tools/verify/coldstart` 413 ALL PASS (its lift counts the new tick), `EV_NEG=nonotify` still FAILS;
`tools/verify/speakpipe` vs the commit before: 40,000 scenarios, 0 differ, 0 hangs, silences identical;
`tools/verify/restore` ALL PASS; device tests 58 of 58. `invariants.sh` #45 and four selftest negatives.

## 56. The log file is set as the process starts, whichever component starts it

`EasyVoiceLogger.logFile` was set only by the TTS service's `onCreate`. In a process a SCREEN started -- Easy Voice
opened before the screen reader binds it, or before it is the phone's engine -- every line the screens and the scan
logged was dropped (`writeLine`: `val file = logFile ?: return`), and **Share logs answered "No log file to share"
with logging on**. Found on the JVM (Robolectric), by running the Advanced tab with no service: on the old code the
test fails with exactly that Toast; on the new code the switch's "Logging on: Easy Voice ..." line and a screen's line
reach the shared file through the FileProvider, and Clear logs empties it.

AutoTTS's logger is a lazily made singleton seeded by whichever of the screens or the service touches it first
(`c3.p.f(context)`). The earliest such moment for every component is the process start, so App Startup's
`SettingsPreload.create` calls `EasyVoiceLogger.init(context)` before `LangStore.preload`, and `init` keeps a file
already set (`if (logFile != null) return`): the service's own call then costs a lock and a null test, and a start
that could not set the file (storage not ready) is tried again by the next caller.

**Proof:** the logging flow test fails on the commit before and passes on this one; `tools/verify/logger` 60/60
IDENTICAL (the harness calls `init` once per run, so the early return changes nothing there). `invariants.sh` #46 and
two selftest negatives (the process start without the call; `init` without the early return).

## 57. No engine is added to the pool before the startup walk has built it

AOSP's own `TextToSpeechService.onCreate` ends with `onLoadLanguage(defaultLocale[0], [1], [2])`, i.e. INSIDE our
`super.onCreate()`, before `loadAllSettings` and `initAllEngines` have run. In a process whose language list is already
loaded -- a screen of Easy Voice opened first, or this service made again in a process that lives on (the statics
survive the old service instance) -- that load found the phone language's engine missing from the still-empty pool,
and `recoverEngineNotReadyMain` added it with a restore (`restoreEngine`, a new `TextToSpeech` client). Its guard,
`initializingIndex < walkList.size`, meant "the walk is still running" and could not see "the walk has not started":
both are 0 then. `initAllEngines`, a moment later, releases and CLEARS the pool, and the restore's client landed in a
wrapper nothing held (`RestoreInitListener` keeps the wrapper object it was made for). That client was never shut
down, not even by `onDestroy` (which walks the pool and `pendingClients`): one more client, and with it one more system
TTS session and binding to the engine, for every service start in a living process.

Found by running the REAL service on the JVM (Robolectric) with fake engines: three clients built for two engines, and
after `onDestroy` one of them still open. `recoverEngineNotReadyMain` now returns while `initDone` is false (set in
`onCreate` just before `initAllEngines`); the walk starts that engine itself a moment later, so nothing is lost.

**Proof:** the JVM test (`serviceStartAndDestroyLeaveNoClient`: start, destroy, start again) fails on the old code
("clients still open after onDestroy ... pool held 2 of 3") and passes on the new: one client per engine at each start,
all shut down at each destroy. `tools/verify/restore` S23 (before the walk: nothing added, nothing built, nothing
bound; the walk then builds the engine once) ALL PASS, and `EV_NEG=noinitwait` (the old guard) fails all three of its
checks. `invariants.sh` #47 and two selftest negatives (the guard without `initDone`; the flag never set).

## 58. ONNX Runtime's telemetry classes are not kept; its provider stays out of the manifest

`proguard-rules.pro` keeps ONNX Runtime's Java API by name (`libonnxruntime4j_jni` looks its classes, constructors and
fields up with FindClass/GetMethodID), and until 2026-12-15 the rule was the whole package, `ai.onnxruntime.**`, which
also kept the 1DS telemetry: `TelemetryInitializer` and `ai.onnxruntime.telemetry.*` (an HttpClient, its requests,
connectivity and power receivers). The aar's own `proguard.txt` is nothing but five keep lines for those same classes.

They are dead in every build: the manifest removes `TelemetryInitializer` (`tools:node="remove"`), the one thing that
creates the HttpClient; `libonnxruntime4j_jni` names none of them (its strings, read in the 1.32.0 aar: 13 class
paths, none telemetry); the official `libonnxruntime.so` only EXPORTS their natives
(`Java_ai_onnxruntime_telemetry_HttpClient_*`, bound when Java calls them), with no FindClass or RegisterNatives of
them; and CI's ONNX Runtime is built without telemetry at all. So the rule now excludes them
(`-keep class !ai.onnxruntime.telemetry.**, !ai.onnxruntime.TelemetryInitializer, ai.onnxruntime.** { *; }`) and the
release build ignores the aar's five lines (`optimization { keepRules { ignoreFrom(...) } }`, AGP 9.5's KeepRules).

**Measured** (local release build, official ONNX Runtime): kept ONNX Runtime classes 86 -> 76, the ten removed all
telemetry, none added, every class the JNI library names still kept under its name; dex 2,975,868 -> 2,967,368 bytes
(-8,500); every APK -4.4 KB (arm64 27,859,152 -> 27,854,754). `HttpClient` itself and two classes in its native
methods' descriptors stay: ONNX Runtime marks it androidx's `@Keep`, whose app-wide rule keeps it (R8's
`-whyareyoukeeping`). The binary manifest of the APK holds two providers (FileProvider, InitializationProvider).

**The danger this guards:** a provider left in the manifest whose class R8 removed is a crash at every process start.
`invariants.sh` #48 checks the keep rule, the ignored aar rules, and the provider's removal (comments stripped first);
the selftest negative puts the provider back and #48 fails.

## 59. The eSpeak NG dictionaries ship as their sources and the phone compiles them into the build's files

Owner, 2026-12-10 goal: *"application ki jo size hai vah bahut jyada ... koi bhi function Aisa Na Ho ki work na
Karen ... file size bhi kam ho"*. The eSpeak NG data in every APK was 7,067,456 bytes, and 18.3 of its 19.1 MB
(unpacked) are the 118 compiled dictionaries. Their text SOURCES -- the very files eSpeak's own
`cmake/data.cmake` compiles them from -- pack smaller (sorted text compresses better than hash tables), so the
archive now carries the sources and the phone compiles them once, with eSpeak NG's own compiler. **5,023,984 bytes:
2,043,472 less in every APK** (release APKs: arm64 27,854,754 -> 25,819,935, armeabi-v7a 26,537,977 ->
24,501,921, universal 45,265,990 -> 43,237,793, the bridge +7.9 KB for the compiler; measured on the real archive; xz `lc=4,pb=0` still the smallest, measured again; the
order -- the largest dictionary first, each dictionary's files together -- the smallest that can be compiled as it
is read: all files by size alone packs 20 KB smaller but makes the phone hold every source first).

**The phone ends with the same 373 files, byte for byte.** `PiperEngine.unpackEspeak` writes the tables, voices and
language files as they are, starts eSpeak NG on them at the manifest, and compiles each dictionary the moment its
last source is written -- `PiperNative.espeakCompile`, which is what `espeak-ng --compile=<name>` does (eSpeak NG's
`src/espeak-ng.c`: the voice by name, by language when no voice has the name, then `espeak_ng_CompileDictionary`
with the voice's own dictionary) -- then checks the file's size AND SHA-256 against the manifest the build wrote,
deletes that dictionary's sources, and goes on. A dictionary not as built fails the whole setup: the version file is
written only after it, so the next try starts again, and eSpeak NG never runs on a dictionary unlike Piper's. A
phone that set up this data version before (the eSpeak commit, unchanged) keeps what it has. `PiperEngine.prepare`
sets the data up right after a download, so the compile (about 1.3 s for all 118 on a desktop; Russian's needs about
29 MB of memory meanwhile) is not waited for at a voice's first word.

**Proven where the phone's code runs.** The compiler was read for anything platform-dependent: both of its sorts are
total orders (`string_sorter` compares the whole rule, `rgroup_sorter` ends on the index), every number is written
with `Write4Bytes`. Then measured (`tools/verify/espeakcompile`): the REAL `piper_bridge.c` + eSpeak NG from the
app's own CMake source list, flags and bionic `config.h`, built by the NDK's clang as STATIC ANDROID executables --
x86_64, x86_64 with `-funsigned-char` (arm64's char is unsigned, x86's signed), i686 with `-funsigned-char`
(armeabi-v7a: 32-bit, unsigned char) -- each compiling all 118 in ONE process as the app does: every dictionary as
the manifest says, and the whole tree the builds before's 373 files, file for file. Under valgrind (glibc): 0 errors,
so no byte written was never set. `tools/verify/espeakdata` runs the app's REAL Kotlin (`unpackEspeak`, lifted, on
the real bridge): 373 of 373 files as the builds before, in 2.2 s on a desktop; a damaged copy refused, and a valid
archive with one changed source refused by the manifest's hash. Before the archive ships, `tools/ci/espeak.sh`
compiles every dictionary from the archive alone with that build's espeak-ng and stops on any difference.

**What the compiler never reads is left out (2026-12-16, later): 5,023,984 -> 4,703,012 bytes, 320,972 less in
every APK** (the archive is stored in the APK, so the APK shrinks by exactly that). Read in `compiledict.c` first:
a rules line comes through `fgets(buf1, 500)` and is cut at its first `//` (`strstr`), and `compile_rule` ends a
line at `'\n'`, `'\r'` or NUL alike, with `copy_rule_string` returning at once on an empty token -- so a comment,
the white space at a line's end, and a line of only white space give nothing. A list/listx/emoji line comes
through `fgets(buf, 200)`; `compile_line` treats `//` as the end of the line unless a `(multi words)` group is open,
and white space at the end leaves its parser where it is; a blank line returns 0 ("blank line"). `tools/ci/espeak.sh`
(`compiler_reads`) therefore drops comments, blank lines and trailing white space, and keeps AS THEY ARE: every
rules line starting with `.`, every list line with `(` or `$` before its `//` (a `$keyword` scan runs past a `//`),
and every line `fgets` would read in pieces. **The `.` rule was found by the hash check, not guessed:** the first
version changed Catalan's dictionary -- `.L11 b d g m v l n r z j// voiced` has no space before `//`, so
`compile_lettergroup` (`*p++ = 0`) steps past the cut into the rest of the line, and eSpeak's own Catalan letter
group L11 really contains `/` and `voiced`. With directive lines kept, all 118 dictionaries come out the build's,
byte for byte: the build's own check before the archive ships; `tools/verify/espeakcompile` on bionic x86_64,
x86_64 unsigned char, i686 unsigned char and valgrind (0 errors), 373 of 373 files the builds before's;
`tools/verify/espeakdata` (the app's real Kotlin): 373 of 373. Sources 38,689,868 -> 35,389,303 bytes, so the phone
also holds less while it compiles.

**A download says "Downloaded" only once its voice can speak (2026-12-16, later still).** The phone's first Piper
voice compiles all 118 dictionaries (seconds on a slow phone), and `prepare` ran that only AFTER the voice was marked
installed, so a voice the screen called downloaded stayed silent in its language until the compile ended. Now
`PiperVoices.download` awaits `PiperEngine.awaitEspeak` -- `ensureEspeak` posted to Piper's own synthesis thread,
where every use of eSpeak NG runs, and resumed with its answer -- BEFORE it writes `voice.json`; meanwhile the screen
says "Preparing the voice" (`Progress.preparing`, set once every byte is here, through the open check too), Cancel
still works (it ends the wait; the setup finishes and serves the next voice), and a setup that fails removes the
voice with its own message (`piper_failed_setup`: free storage, then try again) instead of installing a voice that
cannot speak. Proven on the JVM through Robolectric with the REAL code and the real bridge (built for this machine):
`awaitEspeak` on a "phone" with no data answered true after 2.6 s with the 373 files byte for byte the builds
before's (one SHA-256 over every path and byte, equal), and again in 3 ms; the new screen states
(`piperVoicesPreparing`, `piperVoicesSetupFailed`, also CI's device tests) pass, and fail when the "Preparing" line
is taken out.

`invariants.sh` #49 checks the manifest and the build's compile check, the phone's compile and its size + hash check
before the sources go, the version written only after the setup, the data set up after a download, the bridge's
CLI-shaped compile and its registration, the lines the cleaner keeps as they are, and a download awaiting the eSpeak
setup on Piper's thread before its marker; the selftest's negatives drop the hash check, the build's compile check,
the `.` exception, and the download's wait.

**WHAT THE RETIREMENT TOOK, AND WHAT IT DID NOT (corrected 2026-12-23).** Two harnesses were
retired: `tools/verify/espeakdata` (which read the whole-data archive
`piper/espeak-ng-data.zip.xz` that the app replaced with a core archive plus per-language
downloads - that asset is gone, so its proof of the data UNPACK is gone with it) and
`tools/verify/espeakcompile` (which compiled every dictionary with the app's own
`piper_bridge.c` espeakCompile). The second proof did NOT die: the harness's driver survives
as `tools/verify/espeakdicts.c`, `tools/verify/piperhost.sh` builds it as `compile-dicts`, and
`tools/verify/espeaktree.sh` runs it over every dictionary of the catalogue, so `piper` and
`registernatives` - which call piperhost in their build - still exercise the app's own
dictionary compile, and the compile gate builds them. Do not rebuild a dictionary harness:
it exists under another name.

**VERIFIED, BY THE MOVED DRIVER AND THE REBUILT TREE (2026-12-23).** Both halves are measured
again by one script: `tools/verify/espeaktree.sh` unpacks the shipped core, takes every language's
files from the catalogue and checks each against its SHA-256 and size, compiles every dictionary of
the catalogue with the app's own espeakCompile, and then checks every compiled dictionary byte for
byte against the catalogue. `piper` calls it in its build section (before the compile gate's
`EV_COMPILE_ONLY` exit) and `registernatives` calls it too, so `tools/ci/harness-compile.sh` runs
it on every push that touches `app/**` or `tools/**`. What it does not cover is `PiperEngine`'s own
Kotlin install path, which unpacks with different code, and the per-language download: see
invariant 53 for both limits.


## 60. A chunk on its way to an engine is always somewhere, and never goes back into the next utterance

`queueNextAhead` (and `queuePiperAhead`, its twin for Piper) takes the next chunk off `chunkQueue` and publishes it in
`ahead` only after building its listener and parameters. `onDone`'s ending on the engine's binder thread (2026-10-01,
"no hop") reads "queue empty, nothing ahead" as the end of the text. Those two met in the gap: the chunk was in
neither place, the utterance ended, the speak thread's commit then failed and the chunk was taken back into an
utterance that was over. The rest of the text was never spoken. Found by a JVM torture test (Gujarati then Hindi on
one engine, the Hindi lost) and measured with a focused race test that polls the main looper from a random point:
**the original code lost text in 31 of 1,000 utterances; the fixed code in 0 of 1,000; the fix without its mark, 23 of
1,000.**

So:
- **the hand-over is marked**: `handingAhead` is set with the pop and cleared with the publish, both under
  `chunkQueue`'s monitor, and `onDone` reads the mark, `ahead` and the queue under that same monitor. While a hand-over
  is in flight it leaves the step to the speak thread, which runs after the hand-over and handles every outcome
  (published: promote; refused or not committed: the chunk is back on the queue);
- **`cancelAhead` is one step**: it takes the chunk out of `ahead` and puts it back at the head of the queue (with the
  counter it used) inside one critical section, so the chunk is never in neither place;
- **a chunk goes back on the shared queue only while its utterance is the current one**. `chunkQueue` and
  `chunkCounter` are statics, shared by every utterance; `ahead` and the rest belong to one. A hand-over whose commit
  failed after an interrupt, and `retryChunkElsewhere` (whose engine search can take tens of milliseconds of binder
  calls), put the old chunk at the head of the NEXT utterance's queue -- the next element read with a piece of the
  last. The next utterance takes its generation (`++synthesisGeneration`) before it clears and fills the queue under
  the same monitor, so a chunk put back under `myGeneration == synthesisGeneration` is either cleared by it or not put
  back at all. Measured with the window widened as a busy phone widens it: the next utterance spoke the stopped one's
  text in 97 of 1,000 swipes (hand-over) and 45 of 600 (retry) before, 0 after, both ways.

Widened the same way, the old `cancelAhead` (clear, then put back later) made an utterance never end -- a parked
synthesis thread, the phone silent; the fixed one, widened identically, 0 of 1,000. The torture test (8 seeds x 200
steps: utterances, interrupts, engine deaths, returns, updates, refusals, silences, every mode and reading setting,
Invert TTS, keep-alive, quick character, dedicated engines, per-app voices, service restarts, slow starts) runs clean
on the fixed code: 988 utterances, 384 checked character for character, 422 interrupted, every one ended, every
client shut down after each of 53 service restarts. speakpipe (200,000 scenarios against the commit before): 0 differ,
0 hangs, silences identical -- it runs each step whole, so it cannot reach the window, and shows nothing else moved.

`invariants.sh` #50 checks the mark in `onDone`'s ending, both pops setting it, both publishes clearing it under the
monitor (and no other `ahead.set`), `cancelAhead`'s one-step take-back, and every put-back on the queue guarded by the
generation; the selftest's negatives drop the mark from the ending, from the pops, make `cancelAhead` two steps, and
unguard a retry's put-back.

## 61. The GitHub APKs are recompressed by the SDK's zipalign -z, compared entry by entry, and signed again

AGP writes the APK's deflated entries -- the native libraries (deflated in the GitHub APKs since 2026-12-11) and the
dex -- with ordinary zlib. `tools/ci/zopfli-apks.sh`, run by the release job right after the APKs are named and
before every APK check, rewrites exactly those entries with the SDK's own `zipalign -z` (Zopfli): the same deflate
format in fewer bytes, so the phone inflates the very same bytes. Read in AOSP's `tools/zipalign`: `copyAndAlign`
recompresses only an entry that `isCompressed()`, and `ZipFile::addRecompress` writes it back `kCompressDeflated` with
the source entry's CRC; a stored entry (`resources.arsc`, which Android requires stored for targetSdk 30+, the eSpeak
asset, the baseline profile) goes through the ordinary aligned copy. AdvanceCOMP's `advzip -z`, measured first, is NOT
usable: it turned `resources.arsc` from stored into deflated.

The rewrite drops the APK signing block, so each APK is signed again with the release key, v1 to v4 as AGP signs it,
and its `.idsig` is the new one. Before an APK is replaced the script checks every entry -- same names, same method,
same bytes once inflated -- and verifies the new signature; anything that fails keeps AGP's APK and `.idsig` and says
so, so a release is never lost to this step. The Play bundle is not touched (Play compresses its own downloads).

Measured on the release APKs (official ONNX Runtime, throwaway key): universal 42,918,537 -> 41,892,765 bytes
(-1,025,772), arm64-v8a 25,500,670 -> 24,840,704 (-659,966), armeabi-v7a 24,182,661 -> 23,747,082 (-435,579); all
three verified with v1, v2, v3 and v4, `zipalign -c -P 16`, the native-exports, 16 KB and ONNX Runtime checks, and
byte for byte the same entries as AGP's apart from the signature files. About 3.5 minutes on four cores.

`invariants.sh` #51 checks the step runs before the export and signature checks, the SDK's `zipalign -z`, the
entry-by-entry comparison, every signing scheme and the verification before the replacement; the selftest's
negatives drop the byte comparison and move the step after the signature check.

## 62. What a restart loads is what was saved: dedicated engines with every setting, the language list only once held

Found by a round-trip test (temporary, on the JVM): every setting set the ways the app sets it -- the statics the
screens write, Voice setup's pick, the Languages ticks, Backup TTS, the App voice functions, the logging switch --
saved by the app's own paths, then the process "restarted" (every static as a fresh process has it) and loaded again
by the app's own loaders, four ways: the service starts the process; a screen starts it (ensureLoaded + the list for
the mode); a screen starts it and is left at once, then the service starts the next one; the same with no scan known
yet. Everything came back -- the flags, the mode and its languages, the three reading groups, Backup TTS, every
language's sliders, variant, voice and tick, the App voice setups, logging -- but two things, both in a process a
SCREEN started:

- **"Use dedicated engines" was read only by the service's voice-list loader**, and only while that list was still
  empty. A process a screen started (Easy Voice not the phone's TTS, so opening it starts no service; or a save before
  the service came up) showed the switch OFF on Voice setup, and its first save -- leaving any screen, the scan's
  publish, both through `putVoiceList` -- wrote false over the stored true. 10 of 20 such restarts lost it. It is
  loaded by `LangStore.loadFlags` (ensureSettings, once per process, in every process) and nowhere else; the service's
  loader no longer reads it, which also stops it putting the stored copy over a change still on its way to the file.
  AutoTTS reads it in its service only (AutoTtsService:1421) and has the same hole.
- **The language list was written whether or not the process held one.** Only the service loads the stored list
  (`loadLanguages`) and only a screen with a scan known builds one (`ensureList`); a process a screen started holds
  an empty list until then. Leaving the main screen while no scan was known (no saved scan, the scanning page), or a
  screen brought back straight after the process ended, wrote the empty list -- `language_0` became the terminator --
  and the next service start had no language at all, every utterance silent until a scan rebuilt the list. 20 of 20
  such restarts lost all twelve languages. `replaceAll` -- the one way a list reaches memory -- marks the list held
  (`languagesKnown`), and `persistLanguages` / `persistAll` write it only then: the guard `enginesToWrite` has had for
  the engine list since 2026-09-23.

Proof: the round-trip test, fixed code, 400 restarts over three seeds: 0 lost; negatives FAIL -- the loader's read
removed (every kind loses the flag), the list's guard removed (the list lost 10 of 10), and one misspelled key (a flag
lost everywhere). `tools/verify/persist` gained "no list in this process": 2,000 saves, the stored list emptied by the
old functions 2,000 times, by the new 0; `EV_NEG=noguard` FAILS; its 12,000 comparisons with a list held stay
IDENTICAL. The JVM suite: 103 screen and flow tests together, SpeakTest 12, RaceTest 4, the torture test (4 seeds x
200 steps, 29 service restarts) all pass.

`invariants.sh` #52 checks the flag is loaded by loadFlags and that the service reads it nowhere, that replaceAll marks
the list held and both writers check it; the selftest's negatives remove the loader's read and each writer's guard.

## 63. A screen brought back into a new process shows what was saved

Found by recreating every screen the way Android does after ending the app in the background: a new process, every
static at its declaration, the screen opened with its own intent and nothing else -- with the saved scan read after the
screen's onCreate (the usual order on a phone: the screen's launch is already queued on the main thread behind the
process start, and reading and parsing the saved scan takes longer), before it, with the TTS service starting in the
same process, and with no saved scan. Voice setup (a language's and an app's), Languages (main and an app's), Mode
settings, App voice configuration and the main screen; each looked at, then left (its onPause save).

- **The screens built nothing and never looked again.** Screens build their lists from the scan (`ensureList`), and the
  saved scan reached memory only when the preload's post ran -- after the screen had built its state. Voice setup said
  "This mode has no voice settings.", the Languages list "No languages match your search." with nothing typed, Mode
  settings showed both preferred languages blank, an app's voice was "not found in the last scan" and none of the
  language's other voices were offered -- until the screen was left and opened again. Now every screen's first call,
  `LangStore.ensureLoaded`, waits for this process's read of the saved scan (`LangStore.preload`'s, started by App
  Startup at the process start; it starts one if none was) and applies it on the spot (`EngineFinder.applyMemory`).
  The read stays off the main thread (`EngineFinder.readMemory`); the screen waits at most for what remains of it,
  once per process, and a later call costs one field read. `applyMemory` changes nothing once a scan is applied, so
  the preload's own post after a screen took it is a no-op and a real scan's result always wins.
- **With no scan at all, the screens had no list, or a list without names.** The file keeps the codes, not the names
  (a rebuild names them from the scan); the service's stored list showed " (hin)" on every screen, and a process a
  screen started held no list. With no scan known, a screen now holds the stored list -- as the service does -- and
  names it as the App voice configuration names a code it has no entry for (`storedListName`,
  `languageNames(...).listName`), worked out outside the list's monitor.
- **The service never waits for the scan.** It loads with `LangStore.ensureSettings` (the settings statics, once per
  process; `ensureLoaded` is that plus the above): it needs the scan only for named voices, and its start is what a
  screen reader is waiting on.
- The Languages screen's empty message for a list with nothing in it at all is "No languages were found on this
  phone." (`no_languages_found`), not the search's.

Proof: the restore test (temporary, on the JVM), 7 screens x 4 orders: on the commit before, the screens built from
nothing in every "after" order and showed names like " (hin)" whenever the service's list was shown; now 28 of 28 show
the right language, names and voices at open, and no stored key changes by opening and leaving a screen. The main
screen with no saved scan shows its scanning page and runs the scan the process start owes, by design. Negatives
FAIL: the whole saved-scan step removed (18 problems: screens open without the scan, the configured voice "not found
in the last scan"), the stored list not named (" (hin)" on Voice setup, Languages, Mode settings), the stored list not
loaded (empty screens with no saved scan). The JVM suite: 103 screen and flow tests + this one together, SpeakTest 12,
RaceTest 4, the torture test, the UI monkey test (3 seeds, 3,490 actions, 0 bugs) all pass.

`invariants.sh` #53 checks the screen load waits for and applies the saved scan and holds the stored list, named,
when there is none; that the service loads with ensureSettings and never ensureLoaded; that applyMemory returns once a
scan is applied. The selftest's negatives remove the apply, make the service wait, and drop the names.

## 64. A cancelled Piper download ends at once, and never meets another download of the voice

Found by downloading a Piper voice from a local server that misbehaves the ways a phone's network or a host can
(temporary test on the JVM): a 404, a 500 with a page, a 200 with an HTML page, a body cut short, one wrong byte, a
redirect, two presses at once -- all handled (nothing left, the right message, a retry installs the voice) -- and a
stall in the middle of the model, then Cancel:

- **Cancel did not touch the connection.** The job was cancelled, but its thread sat in a read on the stalled socket
  until the 30 s read timeout; the screen kept showing the download meanwhile.
- **Download pressed again in that window started a second download of the same voice into the same folder.** The
  guard was "a job that is still active", and a cancelled job is not active although it lives on. The second download
  finished and said "Downloaded"; then the first woke, saw it was cancelled and deleted the folder -- the voice was gone.
  Its finally also removed the second one's progress and job from the maps (`jobs.remove(key)` took whichever job was
  there).

Now:
- a voice's job is in `jobs` from before it runs (`CoroutineStart.LAZY`, `putIfAbsent`, then `start`) until its own
  finally removes it -- only itself (`jobs.remove(key, coroutineContext[Job])`) -- and no other download of that voice
  starts meanwhile (the screen shows the download, with Cancel, until then);
- `fetch` registers the connection it reads (`connections`) before it connects, and checks for a Cancel right after;
  `cancel` cancels the job, then closes that connection, off the caller's thread. Android's HttpURLConnection is
  OkHttp's: `disconnect()` -> `HttpEngine.cancel` -> `StreamAllocation.cancel` -> `RealConnection.cancel` closes the raw
  socket ("so we don't end up doing synchronous I/O", read in AOSP external/okhttp), so the blocked read fails at once.
  The desktop JDK's `disconnect()` waits for the read instead -- the reason it is never done on the caller's thread,
  and the reason the test talks through a small client with OkHttp's disconnect;
- the read's IOException after a Cancel is the Cancel, not a failure (`if (!isActive) return@launch`): no "The download
  failed" for a Cancel;
- the clean-up of unfinished folders leaves alone any voice with a job, active or ending (`jobs.containsKey(key)`).

Proof: the download test, fixed code, 0 problems -- Cancel during a stall over in 16-17 ms, no failure said, nothing
left; Download again after Cancel installs and stays installed after the first one's socket would have woken; Cancel
then Download at once never leaves a download of the voice in flight while the app shows none. On the commit before:
Cancel took the stall's whole length and the second download's voice was deleted. Negatives FAIL: Cancel without the
disconnect (over in 4 s+, the second press refused for the whole stall), the read's error after a Cancel taken for a
failure (the message said), the old guard and removal (a download in flight with none shown, a failure). The piperfiles
harness (4,000 folder cases, 400 rounds of downloads during the clean-up) ALL PASS; the JVM suite 105 together.

`invariants.sh` #54 checks the lazy start and putIfAbsent, the removal of only itself, the Cancel's disconnect off the
caller's thread, the connection's registration and removal, and the Cancel not taken for a failure; #44 checks the
clean-up's `jobs.containsKey(key)`. The selftest's negatives remove the disconnect, the Cancel check and the guard.

## 65. What a failure or an empty screen says is what is true

The owner asked for every known gap fixed in one batch (2026-12-16: "jitne bhi bag ... ek sath sare fix kar dijiye").
Four, each shown by a test and its negative:

- **A Piper download on a phone without room** downloaded for minutes and failed at its end with "The download failed.
  Check the internet connection" -- wrong advice, so a blind user tries again and again. Now a pre-flight check before
  anything is fetched: `StorageManager.getAllocatableBytes` (API 26: "best used as a pre-flight check, such as deciding
  if there is enough space to store an entire music album before you allocate space") and `allocateBytes`, which makes
  the system delete cached files to satisfy it (both read in AOSP); below API 26, and when the volume cannot answer,
  `File.usableSpace`; no answer at all is no verdict. A write that still runs out (ENOSPC in the causes) says the same
  message: `piper_failed_storage`, "There is not enough free storage on the phone for this voice. Free some space, then
  try again."
- **A body the network cut short** (fewer bytes than published) said "The downloaded file was damaged". It is the
  connection's failure and says so now; more bytes than published, or the right size with the wrong hash, stays damage.
- **Voice setup at a place no language holds** said "This mode has no voice settings." -- true only of mode none. It now
  says "This language is no longer in the list. Go back and choose a language again." (`voices_language_gone`).
- **The stored list's names with no scan known** (#63) stayed in the phone language they were first given in; a change
  of the phone's language names them again (with a scan, ensureList's rebuild already does).

Proof: the download test -- no room said as storage before any request (requests 0, no folder), a cut-short body said
as the connection, a wrong byte as damage, a retry installs each time; the restore test -- the names go from "Hindi" to
"हिन्दी" with the phone language, Voice setup at index 99 says the language is gone, 28 restores unchanged. Negatives
FAIL: the room check removed (the network message after two requests), the early-end branch removed ("damaged"), the
renaming removed ("Hindi" twice), the old Voice setup message. `invariants.sh` #55 checks the room check comes before
the first file and is the platform's, ENOSPC and the early end mapped, Voice setup's message and the renaming; the
selftest removes the room check, the early end and the renaming.

## 66. Announcements: Firebase never starts with the process; the topic follows the switch

The owner sends announcements to every Easy Voice user from their own app (2026-12-16: "notification user ko bhej
sakun ... notification ko aani chahie ... notification bhejne ke liye ek alag sa app"). Firebase Cloud Messaging carries
them: the sender (the `:sender` module) posts a data message to the topic `announcements` through FCM HTTP v1; Google
Play services delivers it; `AnnouncementService` hands it to `Announcements.show`, which posts it on the
"Announcements" channel, where a screen reader reads it.

What holds, each read in the Firebase SDK's own source (firebase-android-sdk, firebase-messaging 26.0.3):
- **Nothing of Firebase runs at the process start.** `FirebaseInitProvider` would start FirebaseApp on the main thread
  at every process start, and `FirebaseMessaging` is an `alwaysEager` component -- in front of the first word a screen
  reader asks for after it started Easy Voice's process. The manifest removes the provider (Firebase's documented
  way: `FirebaseApp.initializeApp` then). Firebase starts only in `Announcements`, on its own background-priority
  thread, from the service's `startupScan` (the engines are ready; never `onCreate`), the main screen and the switch;
  switched off with the topic left it never starts.
- **An arriving message needs no FirebaseApp**: the receiver, `FcmBroadcastProcessor` and the service's dispatch use
  none, and its analytics are off unless the message asks (`google.c.a.e`, BigQuery export) -- the sender asks neither.
- **The topic follows the installation id** (`TopicSubscriptionClient`: fcmregistrations/.../registrations/{FID}/
  topicSubscriptions/...): joined once per installation and recorded (`announcements_applied`) only after the call,
  and only while the switch still agrees (a change of mind records its own result, whichever call ends last). A new
  installation id has no topics ("topic subscriptions aren't carried over", Firebase): `onRegistered` with a different
  id clears the record and joins again. Registration is by installation id
  (`firebase_messaging_installation_id_enabled`; `onNewToken` is deprecated in 26).
- **`show` arrives as a heads-up notification** (owner, 2026-12-22: "the notification that appears on screen as a
  heads-up, high priority"): the "Announcements" channel is IMPORTANCE_HIGH with the device's own notification
  sound, and the notification carries PRIORITY_HIGH and the default sound for Android 7 and older, where the
  channel does not exist. The tag still keeps it from replacing the persistent notification.
- **`show` obeys** the switch (the static once settings are loaded, else the file: a message can start a process), the
  notification permission (asked once at the first open of the main screen, and by the switch), opens only an `https`
  link, and tags its notifications so none replaces the persistent notification.
- **google-services is applied only when `app/google-services.json` exists**: without it the app builds with nothing of
  this active (`configured()` false, no switch). The file is not secret (Firebase ships it in every app).
- **The sender** signs a service-account JWT with the platform (RS256, `java.security`), exchanges it at the key's
  `token_uri`, and sends a HIGH-priority data message (NORMAL waits on a sleeping phone) to the SAME topic; its key
  stays in its private files and out of every backup.

Proof: Robolectric (temporary) 19 tests -- shown with title, text, big text, channel, tag, icon, tap to Easy Voice or an
https link; nothing when switched off, without text, without the permission; a fresh process reads the switch from the
file; two announcements and an untagged notification all stay; the service shows what arrives; a new installation id
joins again; the topic states (on, off, off and left = nothing, off before anything), a failure tried again, Firebase
not starting, two requests = one call, a change of mind wins whichever call ends last; the switch drawn only when
configured and saved at once; the setting round-trips. Ten negatives each fail their test. `tools/verify/sender`: the
REAL FcmSender against a local Google stand-in -- JWT header and claims, signature verified in Java and by openssl,
the form, the bearer, a data-only HIGH message to the topic, link only when given, Google's two error shapes, bad key
files refused; six negatives fail. `invariants.sh` #56 (five selftest negatives).


## 67. Logging never changes which voice is loaded; the engine's first sound is timed only while logging is on

**Owner, 2026-12-17:** *"next element ya FIR previous element ... Thode Se deri hoti hai ... language switching ya FIR
voice switching ... usmein bhi Thodi deri hai theek hai usko bhi Sahi karo"*, and the question how many pieces a swipe
becomes.

- **`loadVoiceImpl` decides the same way with logging on or off.** Its params path (the client's locale read from AOSP's
  `getLanguage`, no service call) was gated on logging OFF since 2026-10-06, so the log could print the voice's name.
  With logging on -- the state the owner's delay reports are taken in -- every switch of a `*Default` language on a
  shared engine read the engine's WHOLE voice set (`getVoice` is AOSP's `getVoices` marshal, ~470 voices on Google
  TTS) before its `setLanguage`, only to write a line. The line now prints the params' locale.
- **"first sound from <engine>: N ms after speak <id>"** is logged for every chunk spoken with QUEUE_FLUSH while logging
  is on: from our `speak()` to the first audio buffer AOSP hands back (`PlaybackSynthesisCallback.audioAvailable` ->
  `dispatchOnAudioAvailable`, a copy, for `speak()` as for `synthesizeToFile`). That is the engine's own time, which no
  log could show before (`onStart` only means the engine called `start()`). With logging off `firstSound` is null and
  the callback returns at once; a chunk queued ahead has none (its sound waits for the chunk in front). The routing
  listener of a chunk queued ahead forwards `onAudioAvailable`, or the chunk in front's line would be lost.

What a swipe costs on OUR side, measured on the real service, native core and settings (Robolectric, desktop JVM, fake
engines: English on one engine, Hindi and Gujarati on Google, mix mode), 15 TalkBack-shaped labels x 5 rounds:
- **Pieces are cut only where the language changes, never by a character count.** One-language labels ("Settings",
  "सेटिंग्स, बटन", "Battery 85 percent", "12:45", "નવો સંદેશ") are ONE piece; "Wi-Fi नेटवर्क" two; a chat row "Rahul
  Sharma, नमस्ते भाई कैसे हो, 10:23 am" three (name, message, time). There is no pause anywhere in the speaking path:
  no sleep, delay or timed wait (grep of the app and the native core; the only timed waits are the 30 s init
  watchdogs and the keep-alive's `wait(100)`, off the speaking path).
- **Request to our `speak()`: median 0.29-0.37 ms** (logging off), 0.47-0.70 ms (on).
- **One call per language switch** on a shared engine: `setVoice` for a named voice; `setLanguage` for `*Default` (on a
  phone four binder calls inside AOSP, one of them the engine's whole voice list). Different engines: none.

Proof: `tools/verify/voicenow` (now in both logging modes): engines alive 400,000 cases, 0 differ; logging on 4,350,459
-> 4,034,847 binder calls and 1,373,096 -> 1,057,484 voice-set marshals (equal to logging off); the owner's Hindi <->
Gujarati on `*Default` with logging on: 5 calls / 2 marshals -> 4 / 1 per switch. The reported categories (an engine
dead unnoticed, a voice uninstalled mid-run) differ only with logging on, and only in the two kinds accepted for
logging off when the params path came in (2026-10-06): an unnoticed engine death found at the load instead of at the
speak, and an uninstalled voice resolved to the engine's current default. speakpipe 40,000 scenarios 0 differ, 0 hangs, silences identical; SpeakTest 12/12; torture 4 seeds x 200 steps,
483 utterances, 0 bugs; the swipe test (temporary) confirms the first-sound line with logging on and none with it off.
`invariants.sh` #57 (three selftest negatives).

## 68. eSpeak NG is built smaller without being slower

`libeasyvoicepiper.so`: full LTO and identical-code folding over the whole library, `-O2` for the files a Piper voice's
speech runs through, `-Oz` for the rest (`ESPEAK_SIZE_FIRST` in CMakeLists.txt). The hot list came from callgrind over
Piper's test sentences in 40 languages; with it phonemizing and the one-time dictionary compile run as fast as before
(x86_64 and i686 static bionic builds, minimum of three interleaved runs), where `-Oz` on everything was 6-14% slower.
arm64 299,424 -> 279,904 bytes, armeabi-v7a 242,176 -> 228,800. The phonemes of every test sentence and all 118 compiled
dictionaries are byte for byte the same on x86_64, x86_64 unsigned-char and i686; `tools/verify/espeakcompile` builds
each file with exactly the app's options (target flags, then a size-first file's own) and links with LTO and ICF.
Measured and NOT taken: PPMd for the eSpeak archive (best 4,740,887 bytes against xz's 4,703,012, decoding 3-4 s against
0.7), bzip2 (5,917,158), zstd -22 --long (5,318,814).

**WHAT THE RETIREMENT TOOK, AND WHAT IT DID NOT (corrected 2026-12-23).** Two harnesses were
retired: `tools/verify/espeakdata` (which read the whole-data archive
`piper/espeak-ng-data.zip.xz` that the app replaced with a core archive plus per-language
downloads - that asset is gone, so its proof of the data UNPACK is gone with it) and
`tools/verify/espeakcompile` (which compiled every dictionary with the app's own
`piper_bridge.c` espeakCompile). The second proof did NOT die: the harness's driver survives
as `tools/verify/espeakdicts.c`, `tools/verify/piperhost.sh` builds it as `compile-dicts`, and
`tools/verify/espeaktree.sh` runs it over every dictionary of the catalogue, so `piper` and
`registernatives` - which call piperhost in their build - still exercise the app's own
dictionary compile, and the compile gate builds them. Do not rebuild a dictionary harness:
it exists under another name.

**VERIFIED, BY THE MOVED DRIVER AND THE REBUILT TREE (2026-12-23).** Both halves are measured
again by one script: `tools/verify/espeaktree.sh` unpacks the shipped core, takes every language's
files from the catalogue and checks each against its SHA-256 and size, compiles every dictionary of
the catalogue with the app's own espeakCompile, and then checks every compiled dictionary byte for
byte against the catalogue. `piper` calls it in its build section (before the compile gate's
`EV_COMPILE_ONLY` exit) and `registernatives` calls it too, so `tools/ci/harness-compile.sh` runs
it on every push that touches `app/**` or `tools/**`. What it does not cover is `PiperEngine`'s own
Kotlin install path, which unpacks with different code, and the per-language download: see
invariant 53 for both limits.


## 69. eSpeak NG's data: the tables ship, a language comes with its voice

Owner, 2026-12-22: *"नहीं नहीं नहीं, डेटा हमें ऐप में नहीं रखना है"* -- and, before it, the rule that no voice may regress.
The APK carried the whole of eSpeak NG's data in one archive, 4,703,012 bytes. It now carries only what every language
shares, and a language's own files arrive with the voice that needs them.

**What stays, and why it cannot leave.** `assets/piper/espeak-ng-core.zip.xz`, 298,380 bytes: `phondata`, `phontab`,
`phonindex`, `intonations` (709,332 bytes raw) and `voices/!v/*` (104 files, 51,289 raw). `phondata-manifest` is NOT in it:
only `CompilePhonemeData` reads it and the phone compiles dictionaries, never phonemes (measured: without it eSpeak NG
speaks every language exactly as with it; the same finding as `instinct/piper-assets-smaller`). The tables
are eSpeak NG's own BUILD PRODUCTS -- they exist in no directory of its repository, only in a build -- and
`espeak_Initialize` reads them before anything can speak. That is the whole of the fallback: no language data is bundled.

**What leaves: 4,379,524 bytes.** 143 `lang/<group>/<code>` files (15,778 raw) and 118 dictionaries as their sources
(35,400,821 raw) plus the manifest, which xz packed into the rest of the old archive.

**Where a language comes from.** `assets/piper/espeak-languages.txt.xz` (25,108 bytes) is the catalogue the build writes:
one `L` line per language -- its code, its language file, its dictionary, that dictionary's SHA-256 and size as the build
compiled it, its source files -- and one `F` line per downloadable file with its path in eSpeak NG's repository
(`espeak-ng-data/lang/<group>/<code>`, `dictsource/<name>`), its SHA-256 and size. A voice download calls `PiperEngine.ensureLanguage`, which fetches the voice's language file and its
dictionary's sources from `raw.githubusercontent.com/espeak-ng/espeak-ng/<commit>/<path>` (the commit the APK was built
against, `espeak-ng-data.version`), checks every byte against the `F` line, compiles the dictionary on the phone with
eSpeak NG's own compiler (`espeakCompile`, the call `espeak-ng --compile` makes), checks the result against the `L`
line's SHA-256 and size, deletes the sources, and only then writes `lang-<code>.ready`, whose content is that SHA-256.

**English comes with every language.** eSpeak switches language per clause when that language's dictionary is present, so
a Hindi voice reading "नमस्ते, Hello how are you?" says the English words in English -- and with only Hindi's data the
clause comes out EMPTY (measured with espeak-ng from the same commit; the same for Gujarati, Russian, German). With
English's dictionary beside the language's, every measured case is byte for byte what the full data made. The owner
accepted the one trade this leaves: a THIRD language inside a voice no longer takes its clause over.

**Nothing regresses on a phone that already speaks.** `ensureEspeak` never deletes a file it did not write: it unpacks
the core tables only when they are missing or the version changed, so a phone that already has the whole data directory
keeps it, and `ready` finds each installed language's dictionary already there (marker absent, hash equal) and downloads
nothing. A language set up once is never downloaded again. Offline, a voice whose language is on the phone speaks
exactly as before; a first-time download that cannot reach the network fails the voice's install (its folder is deleted,
no marker is written, the sources of that attempt are deleted), so nothing is left half-installed and the screen says
what happened.

**Proven by the build, on every build** (`tools/ci/espeak-data.py`, both fatal): 118 of 118 dictionaries compiled from
eSpeak NG's REPOSITORY sources -- the bytes the phone downloads -- are this build's dictionaries byte for byte; 146 of
146 languages speak with only the core, their own files and English's, and the 40 with a sentence in
`app/src/main/assets/piper/test_sentences.tsv` speak exactly what the full data speaks.

**The danger this guards:** a catalogue missing one file (a `lang` file, a dictionary, its `extra/listx`) installs a
voice that then says nothing or says it wrong, and a per-language download that skips English drops every English word
inside another language. `invariants.sh` #49 checks the build's two proofs by name, that English is always added, that
the repository is the source, that a downloaded file and a compiled dictionary are checked before use, that the marker
follows the check, that an upgrade never wipes the data, and that a voice is marked installed only after its language
is set up on Piper's thread; #43 checks the core is the same stored zip in xz.

## 70. A log line prints what was observed, never a value we supplied, and a sentinel is visibly a sentinel

Four times on 2026-12-23 a label described something other than what it measured, and each one cost hours of
investigation before anyone noticed: evidence files named for a scenario they did not come from; the stub engine's own
line saying "connection lost" when it had never been asked; #50's check counting a comment that contained
`ahead.set()` as a third publish; and `curLocale`, initialised as `localeOf("zxx")` in the service,
printed as `hi_IN vs zxx` -- our own placeholder reading like a locale the engine had reported. That last one sent
three readers after a zxx voice in a voice list where no such voice can exist, while the real meaning was "this client
has no voice name recorded", which AOSP says is what a `setLanguage` that returned early leaves behind.

**The rule, as a class rather than four fixes.** A line the app writes for a reader must say where each value came
from, and must never print a value the app supplied as though it had been observed. A placeholder is allowed, but it
says it is one: "no voice name recorded on this client", not a locale that means "undetermined". The reader's question
is always the same -- did the app do nothing, or did we never ask -- and a line that cannot answer it is a line that
will be read as evidence for the wrong explanation.

**No check of its own:** this one is read, not grepped. The greppable half of it is already enforced where it can be --
#32 keeps `.voices` inside three named functions, and #50 keeps a comment from being counted as a publish.

## 71. The scan's saved lists are data, never proof that an engine is alive

Owner, 2026-12-24, answering the question of when an engine's voices should be read: *"not every time. When the
application is installed or updated, at that time getVoices scanning should start. And all the voices, getLanguages and
getVoices, everything, engine everything, collect it and set it."* And, in the same breath, the rule that keeps it
safe: the result is something to work FROM, never evidence that an engine is alive.

**What reads the engines, and when.** One scan (`EngineFinder.runScan`), one way into it (`scanIfOwed`), and three
kinds of trigger, none of them a clock:

- **Easy Voice itself updated.** `AppUpdatedReceiver` (manifest, `ACTION_MY_PACKAGE_REPLACED`, not exported) ->
  `EasyVoiceTtsService.afterAppUpdated` -> `recallWhenBound` -> the process starts -> the startup walk ends ->
  `startupScan` asks for the scan. The update killed the process, so the process-start change is owed as well; it is
  the same one scan.
- **A TTS engine added or replaced.** `EngineFinder.packageReceiver`, registered at runtime on the APPLICATION context
  (so it lives as long as the process, not as long as a service is bound) in `watchPackages`, for
  `ACTION_PACKAGE_ADDED`, `ACTION_PACKAGE_REPLACED`, `ACTION_PACKAGE_CHANGED` and `ACTION_PACKAGE_REMOVED` with the
  `package` data scheme, `RECEIVER_NOT_EXPORTED` -- which still receives system broadcasts (AOSP
  `ActivityManager.checkComponentPermission`: "Root, system server get to do everything"). An engine package is
  `engineChanged` -> `changeSeq++` -> `scanIfOwed`.
- **A TTS engine removed.** The same receiver: a removal that is not a replace, of a package this process has in
  `lastScanEngines` or in the pool. The scan then drops it (`gone`), keeps no voices for it, and moves the languages
  configured on it to an engine that is there (`repointUninstalled`).

An engine's own voice data being installed (`ACTION_TTS_DATA_INSTALLED`) is a fourth event, but it is not a package
event: it is the platform saying the voices inside an engine changed, and the service's receiver numbers it the same
way.

**One scan, not two.** Every trigger only NUMBERS a change (`changeSeq`); a scan covers every change numbered before
it started (`coveredSeq`), one scan runs at a time (`scanRunning`), and a change that arrives during a scan is asked
for again when that scan's result is applied. So two events for one update collapse into one scan by construction, with
no debounce and no window. And our own package cannot enter the engine path at all: the receiver tests
`isSelfEngine(changed)` first, so an Easy Voice update is one trigger, not two.

**Where the saved lists may be read, and where they may not.** They are data: which voice NAME to try
(`loadVoiceImpl`, `loadVoiceDedicated` -> `EngineFinder.knownVoice`), which engine a language was set up on
(`LangStore.engineFor`), the language list, the voice rows and every screen. Each of those ends in a call the engine
itself answers, and the answer is what the app acts on -- `EngineWrapper.answered`: a voice list, or a
`setLanguage` SUCCESS. The decisions that KEEP, RELEASE or RESTORE a client are the ones that could get this wrong, and
they are a closed set: `restoreEngineMain`, `releaseHeldEngine`, `clientIsDead`,
`setLanguageFailed`, `setVoiceFailed`, `clientListsNoVoices`, `speakRefused`, `onEngineProcessGone`,
`recoverEngineNotReadyMain`, `afterStartupFailure`. Not one of them may mention any of the lists.
`invariants.sh` #60 enforces exactly that, and `tools/check/selftest.sh` breaks it on purpose to prove the check fires.

**The one place the pool did follow the saved list as if it were the truth (fixed 2026-12-24).**
`EasyVoiceTtsService.onScanFinished` only ever ADDED engines to the pool. An engine uninstalled while the process
lived kept its wrapper, client and all, for the rest of the process, so a language still configured on it asked a
package that was not there on every utterance. It now marks the wrappers the applied scan no longer lists as
`notInstalled` (the flag `restoreEngine` already refuses on), releases their clients, and clears the mark for an
engine the scan lists again -- marked rather than removed, because `engineIndex` and `walkList` are indexes into that
list.

**What cannot be received, stated.** A package broadcast only reaches a running process. If an engine is installed,
updated or removed while Easy Voice is not running, nothing hears it at that moment; the process-start change is owed
(`changeSeq` starts above `coveredSeq`), so the first scan after the next start covers it. Since API 26 these
broadcasts cannot be received by a manifest receiver at all, so a process that is not running cannot be woken by one.

## 72. The notification switch never claims ON without a foreground service, and its default has one source

Owner, 2027-01-01, through main: the persistent-notification switch is OFF until the user turns it on, on every
version - "it should be on only if the user wants it" - and the switch must not read ON while the foreground service was
refused. The second half is unchanged from 2026-12-24 and is the one this invariant is about: the switch is the only
place the owner can see whether his defence against the platform is up, so it may not say ON when it is not.

**The default.** There is no longer a version-dependent default: `notificationDefaultOn()` was deleted on the owner's
instruction, `EasyVoiceTtsService.showNotificationFlag` starts false, and `LangStore.loadFlags` reads the stored value
with `?: false`. A stored true written by the old default - no NOTIFICATION_CHOSEN_KEY marker - is cleared once, so a
phone that ran one of those builds comes up OFF too. It was ON from Android 17 for six days because that platform silences an app's
own playback in the background unless a foreground service is up (the page's words: "a foreground service that is not of
type `SHORT_SERVICE`", plus while-in-use capability when targeting 37 - the TYPE is not part of the rule, corrected
2027-01-01); the owner weighed that against a notification appearing without his say-so and chose the switch.

**The refusal, made visible.** `startForegroundIfPossible` records a refusal twice: `foregroundRefused` on the instance
(what an utterance checks before retrying) and `noteForegroundRefused(true)`, which publishes
`foregroundRefusedState` for a screen. A start that succeeds publishes `false`, and so does the clear that a screen's
own start performs first (`onStartCommand` for a `fromScreen` start, and `screenInFront`). The Advanced screen draws the
switch as the stored choice AND NOT the published refusal, and reads it with `collectAsStateWithLifecycle` rather than
on resume, because this refusal happens on this process's main thread while that screen is in front. The stored choice
is kept: the user's answer is not overwritten by a refusal, and turning the switch on again is what asks the platform
again.

**The notification permission is NOT part of that drawn value, and that is deliberate (2026-12-27).** It used to be,
the same shape the announcements switch uses for its own capability, and it made the switch lie the other way: on
Android 13+ with `POST_NOTIFICATIONS` denied, `startForeground` still runs - the platform hides the notification rather
than stopping the service - so the service was up and speech was protected while the switch read OFF. That is a control
that cannot fix what it displays, because turning it cannot change a permission. The switch's subject is the SERVICE;
the permission decides whether a notification is DRAWN, and the description says so in one sentence ("If notifications
are turned off for Easy Voice, this switch still keeps that protection, and the notification itself will not appear").

**What this does not do.** It does not make a refused start succeed, and it does not measure the sound. A refused start
on a version below 37 is still refused; what changes is that the screen says so instead of saying ON. The audible
question -- whether the foreground service is what silences the inbuilt voices on Android 17 -- is measured on a device
with frames presented (`AudioTrack.getTimestamp`) or a capture, never with `onDone`, `AudioTrack.write`'s return or
`playbackHeadPosition`.

**Gated by:** `tools/check/invariants.sh` #64 (the drawn value, the screen's read of the refusal, and the stored default
being the literal `false` the owner asked for with no platform-dependent default anywhere), and
`tools/verify/fgswitch/run.sh` (a refused start recording both facts, a successful start clearing both, and a screen's
start clearing before it asks - the version-by-version default cases went with the default on 2027-01-01).

---

## 73. The client is answered before the synthesis thread is released

**Rule.** In `endSynthesis` the `finishCallback(...)` call comes before the `synchronized(syncLock) { endedByEngine =
... }` that wakes the synthesis thread. Reversed, a file client's `done()` runs against a channel the framework has
already closed.

**Why.** A `synthesizeToFile` request is served by AOSP's `SynthesisToFileOutputStreamSpeechItem`, whose `playImpl`
closes its `FileOutputStream` as its last statement -- the moment `onSynthesizeText` returns -- and
`FileSynthesisCallback.closeFile()` only drops its own reference, so the channel belongs to the SpeechItem. `done()`
sets `mDone` under `mStateLock` and then, outside that lock, does `fileChannel.position(0)` and writes the WAV header.
Notified first, the synthesis thread returns while the listener thread is still inside `finishCallback`, the stream
closes underneath it, and the header write throws `ClosedChannelException`: the framework logs "Failed to write to
output file descriptor", calls `cleanUp()` and returns ERROR without `dispatchOnSuccess`, so the client waits for an
`onDone` that never comes while our own log says `done-audio-carried`. Answering first makes that close impossible
until the answer has finished, because the SpeechItem's thread cannot return while `finishCallback` is still running
on it.

**What this does not change.** The boundary (`stopsAtLastEnd`) is still written inside `finishCallback`, before the
release. The tail of `onSynthesizeText` still answers -3 for an utterance that never reached `endSynthesis`. Playback
clients are untouched: `PlaybackSynthesisCallback.done()` only enqueues.

**What it looked like when it was broken.** piper #82's t4c (`t4c_aFileClientIsServedByAnInAppVoice`,
`PiperSpeakTest`): one API-36 job, one failure, "the client got onDone but no audio was written: absent", and
intermittent -- the outcome depended on whether the listener thread reached `position(0)` before the SpeechItem's
thread reached `close()`. It passed on trees whose ordering code was byte-identical, which is why it read as a
framework or emulator fault for a week.

**Gated by:** `tools/check/invariants.sh` #73 (the order of the two statements inside `endSynthesis`, with comments
stripped so a comment cannot satisfy it), `tools/check/selftest.sh` (a release inserted before the answer must be
caught) and `tools/verify/endsynth/run.sh` (the lifted `endSynthesis`/`finishCallback`/tail over a real
`FileChannel`: the answer completes before the close on every run, and `EV_NEG=releasefirst` - the swap back - fails
every file-client case with the framework's own `ClosedChannelException`).

**What each of those three can and cannot see.** The harness protects the ORDER and its consequence in this tree. It
does not protect the ASSUMPTION underneath it - that AOSP's `SynthesisToFileOutputStreamSpeechItem` closes the stream
as the last statement of `playImpl` - because the harness *is* that assumption, written down in its `FakeSpeechItem`.
`PiperSpeakTest:t4c` on an emulator is the only check of it. So "endsynth green" means "this tree answers before it
releases"; it does not mean "the device path is covered", and a green harness is not a substitute for t4c.

---

## 74. A clearing node is the LAST semantics modifier in its chain

**Rule.** In a modifier chain, `clearAndSetSemantics { }` comes after every other modifier that contributes semantics to
the same node - `selectable`, `toggleable`, `clickable`, `combinedClickable`, `triStateToggleable`, `selectableGroup`,
`semantics`. Nothing semantics-carrying may follow it.

**Why.** `LayoutNode.calculateSemanticsConfiguration` (compose-ui 1.13.1) folds the chain **tail-to-head** and does
`if (it.shouldClearDescendantSemantics) { config = SemanticsConfiguration(); config.isClearingSemantics = true }` at the
moment it reaches the clearing node. So a clearing node at the END of the chain is reached FIRST: it resets an empty
config and everything applied after it in the walk - `selectable`'s role, its `selected` state, its click - lands on top
and survives. A clearing node at the START is reached LAST and resets all of it. The control then keeps its name and
loses its state: a row that reads correctly and says nothing about being chosen, which is worse than the defect the
clearing node was added to fix, because nothing red catches it.

**What it looked like when it was broken.** Not yet in this tree, and that is the point of writing it down: the pattern
was in use in `ModesScreen.kt` (LabeledRadioGroup) and in the voice picker's sheet, both correct, with no record of why
the order mattered. The question "does the row still announce selected after that clearing node?" was asked on
2026-12-27 and answered by reading the fold, not by a test - the answer was yes, and the reason was this order.

**Gated by:** `tools/check/invariants.sh` #74 (a `clearAndSetSemantics` followed by any semantics-carrying modifier in
the same chain, naming the file, the line and the modifier that came after), and `tools/check/selftest.sh` (a `.clickable`
inserted after a clearing node must be caught).

## 75. A request that is dropped is answered, never left silent

**Rule.** Nothing on a request's path may return leaving the client with no callback at all. Where the utterance is
stopped or flushed, the answer goes out before the return - `answerDropped` -> `finishCallback`, which decides from
what happened: if the client itself stopped us, AOSP has already called its `onStop` and the answer is `done()` with no
error; if the app dropped the utterance, nothing was spoken and the answer is `-3`, this app's existing code for "the
synthesis produced nothing for this client".

**Why.** Silence is the one answer this app may not give. A client told nothing cannot retry, fail over or fall back; it
waits for its timeout, and the user hears nothing with no explanation. A wrong answer can be handled, and no answer
cannot. The device log makes it worse: the dropped request logged nothing at all while its neighbours logged normally,
so the app looked healthy while a client sat waiting thirty seconds.

**What it looked like when it was broken.** Five places, found by t4e on seven of twelve API levels (run 52095998379):
the top of `speakChunk`, the in-app voice's branch, its commit check, the engine's branch, and the engine's commit
check - `if (isStopped || isFlushed) return` and `if (!committed) return` on the request's path. Each was correct about
the flags and wrong about the client.

**Gated by:** `tools/check/invariants.sh` #75 (a bare return on those conditions in `app/` or `sender/` Kotlin, naming
the file and the line, with `no-client` as the declared exception for a place where nothing is waiting - the language
prefetch is the only one), and `tools/check/selftest.sh` (both shapes must be caught).

## 76. The per-stage marks are written, reported and printed

**Rule.** `PiperEngine.Stages` is the record of where an utterance's time went: the voice's load, the phonemes, the
pieces, the encoder, the first chunk, the chunks' total decode, the hand-off to the player, how many chunks and frames
there were, how many of those frames were context re-decoded, and the voice's measured decoder speed. Every field of it
must be written on the speak path, carried into `TtsLatencyTest`'s report JSON for that row, and printed by
`report.py` as its own table.

**Why.** A measurement with no consumer is the shape that lost the last one. The engine's first-sound timing had a
writer, a reader and a discard; the log line that justified it went away, and the timing went with it (see #67). This
one is the answer to "was that utterance slow in the load, the first chunk or the rest of the decoder", which is the
question every latency decision in this workstream is made from, so it is not allowed to rot quietly. The device
reports it in JSON rather than a log line because the harnesses do not capture logcat and the file log is behind the
Advanced switch.

**Gated by:** `tools/check/invariants.sh` #76 (the field set of `Stages`, each field written as `stage.<field>` in
`PiperEngine.kt` and read as `stage.<field>` by `TtsLatencyTest.kt`, `lastStages()` still the reader, and `report.py`
still reading the row's `stages`), and `tools/check/selftest.sh` (a stage dropped from the record, a stage the engine
stops writing, and a stage the report stops carrying must each be caught).

## 77. A notification's small icon is the app's own drawable

**Rule.** No notification in this app passes a framework drawable (`android.R.drawable.*`) to `setSmallIcon`. Every
small icon is an app resource: `ic_announcement`, `ic_download`, `ic_launcher_monochrome`.

**Why.** Android draws a small icon as a silhouette - it masks the drawable to a single colour and scales it to its own
size - so a framework resource arrives as whatever shape, padding and colour it was drawn for, and it is the one part
of a notification the app cannot restyle. The persistent notification shipped `android.R.drawable.ic_media_play` (a
play triangle, from a set drawn for a different purpose) until 2026-12-29.

**Gated by:** `tools/check/invariants.sh` #77 (no `setSmallIcon(android.R.drawable.` in `app/src/main` or
`sender/src/main`), and `tools/check/selftest.sh` (the framework drawable put back must be caught). The other half of
the proof is the shade on a device: an icon cannot have a harness case, and the check says so rather than pretending a
grep is the whole standard.


## 78. No language, ISO-map or notification work in the utterance

**Rule.** `onSynthesizeTextImpl` does not load the language list, wait for a scan, build the ISO map, push the
detector's sets or check the foreground notification. It waits on one latch (`awaitLanguageState`), and the
notification's foreground retry is behind the one-shot `notificationSettled` latch, so it settles once and then does
nothing until the setting itself changes.

**Why.** The owner, twice: *"the notification list, ISO maps, all these things should not come in the utterance ...
the user has already added the languages, enabled the language, and set the TTS in the language list."* He is right on
the design whether or not a millisecond moves: the work belongs to the moment he set the language up, and the cold
start is a necessity rather than a home for it.

**Where it lives now.** `ensureLanguageState(why)` does the load, the ISO map and `pushLanguageSets`. It is called
from the change - `LangStore.ensureList`, which is what every screen that writes a language calls, and which reaches
the service as `languageStateChanged` - and from engine start, where a new process has to get the list from somewhere.
Its re-arm condition is `LangStore.listVersion`, which moves only when the list's derived content really differs.

**Gated by:** `tools/check/invariants.sh` #78 (the body of `onSynthesizeTextImpl` may not contain any of the six calls,
and `startForegroundIfPossible` may only appear behind `!notificationSettled`). The mutation that proves it: put
`reloadLanguagesIfMissing()` back into the utterance and #78 fails by name.

## 79. Whose stop it was is decided by generation, never by asking the client

**Rule.** A stop stops what is running. `onStop` records the generation it interrupted, and the next utterance
compares that with its own: an older generation is the previous utterance's stop and this one speaks, the same
generation is its own and it does not. The engine never asks the client whether it was stopped - the probe that did
(`callback.start()` with a silent format, its answer read as the verdict) is gone.

**Why.** The owner, hearing what the probe was for: *"if TalkBack does not make a queue, why do we make one? We should
use something like TalkBack does. Then we should hand this whole thing to TalkBack itself."* A question put to the
client that the client has already answered, and an answer read wrongly, drops a word the reader asked for. That is
the only drop this engine could construct for itself.

**Gated by:** `tools/check/invariants.sh` #79 (no `probeTrackRate` in the service, the generation comparison is
present, and `lastStoppedGeneration` is declared as a field rather than only read - the first cut of this change read
a name that existed only as a local inside `onStop`, and every grep in the checker was green on a tree that did not
compile). The mutation that proves it: put the probe back and #79 fails by name. The behavioural half is
`EngineSpeakTest.burstOfFlushesPerEngine` (invariant-adjacent, run by the rig with `evBurst=1`), which reports
`last_started` per engine per cadence.
## 80. The engine says what it can do offline, the platform's way

**Rule.** `onGetFeaturesForLanguage` answers `KEY_FEATURE_EMBEDDED_SYNTHESIS` for a language the language list holds a
voice for, and nothing for any other; every `Voice` in `onGetVoices` carries the same feature instead of an empty set.

**Why.** That set is how an engine tells the platform, and the screen reader, that a language can be spoken on the
device - TalkBack's own `needsFallbackLocale()` reads it. Until 2026-12-29 this engine answered nothing at all and
published every voice with an empty feature set, so it looked like an engine that could not answer. The failure that
costs the user is the reader applying its fallback or moving the language to another engine: the language he set is
not the voice he hears.

**Gated by:** `tools/check/invariants.sh` #80. The mutation that proves it: put `HashSet<String>()` back into
`onGetVoices` and it fails by name.

## 81. Whether we are in the foreground is asked, not remembered

**Rule.** On API 29+ `isForegroundActive()` asks `Service.getForegroundServiceType()`; below 29 it returns the
`foregroundStarted` flag, which stays for the versions that cannot be asked.

**Why.** The flag is a record of the last call we made, and it is wrong the moment Android refuses one - Android 15
refuses a foreground start when the screen reader is what started us. The user's cost of the wrong answer is a
notification that never appears and a service that is then killed, which he hears as silence until he opens a screen.

**Gated by:** `tools/check/invariants.sh` #81. The mutation that proves it: make `isForegroundActive()` return
`foregroundStarted` again and it fails by name.

## 82. Which app is in front is the usage history, and no caller read runs on the utterance path (REVERSED 2026-12-30)

**Rule.** App voice resolves the app in front from `foregroundAppPackage` - the UsageStats read - and from nothing
else. No caller read runs on the utterance path: not `SynthesisRequest.getCallerUid()`, not the caller's package, not
`ACCESSIBILITY_ENABLED`, not `ENABLED_ACCESSIBILITY_SERVICES`, not even when App voice is set up. The branch is still
guarded by `!bypassPrefix`, so a Test sentence stays out of it and speaks in the app whose voice screen pressed it.

**Why it was the other way, and why it is this way now.** From 2026-12-29 the caller's uid answered the question for an
ordinary caller and only a reader's caller went to the usage history (#84), because the usage read is the whole
retained history on every utterance. On 2026-12-30 the owner made the reverse a rule, knowing what it costs, in his own
words: *"पर वॉइस सेट हो तब भी. कोई ज़रूरत नहीं है. यह नियम होना चाहिए."*

**The trade, accepted by him, on the record.** An ordinary app that is not a screen reader now gets the app in front's
configuration instead of its own: with the caller check gone there is no way to tell an ordinary caller from a reader,
so the foreground app's languages and voice apply to every caller. `docs/CODE_NOTES.md`, "the caller is not asked",
carries the same sentence with the numbers.

**Gated by:** `tools/check/invariants.sh` #82. The mutation that proves it: put any caller read back - the uid, the
accessibility switch or the services list - and it fails by name.

## 83. The reading key is built from the caller's language, not the phone's

**Rule.** The locale that `tellCoreReading` turns into `neutralType` is the one the request carries
(`SynthesisRequest.getLanguage()/getCountry()/getVariant()`), with `Locale.getDefault()` only as the fallback for a
caller that names no language.

**Why.** The key decided how a language is read from the phone's own locale - a setting the reader never made for this
utterance. Reading a Hindi document on an English phone took the wrong neutral path, which the user hears as a wrong
word in the language he is actually reading.

**Gated by:** `tools/check/invariants.sh` #83 (every `tellCoreReading` call passes the request's locale, and
`requestLocaleOf` exists). The mutation that proves it: drop `readingLocale` from a call and it fails by name.

**Cost, as the code is (2026-12-29).** `coreReading` holds one key, the last one, and the rebuild happens when the
caller's language CHANGES - not once per language in use, and not cached per language. A steady language pays it
once; alternating languages pay one settings write per switch.

**When two blocks append at the same anchor (2026-12-29).** Both survive, in numeric order - this is how #79 from
0061 and #80 from 0062 merged, in the table row, the rule section and the checker, and the numbers gate agreed.

## 84. The route the one switch decides is the platform's (the reader record this rule held was REVERSED 2026-12-30)

**Rule, as it stands.** The utterance carries nothing of ours about the audio route: the client is given the
platform's own `AudioAttributes` pair for the state of the one surviving switch (`SpeechRoute.forStrip`), the pair is
built in `SpeechRoute.kt` and nowhere else, and the caller's own `audioAttributes` is removed from the request. The
force switch stays gone; OFF is the force.

**What this rule also held, and no longer does.** From 0064 to 2026-12-30 it also said that "is the caller a screen
reader" is answered from `Settings.Secure.ACCESSIBILITY_ENABLED` and `ENABLED_ACCESSIBILITY_SERVICES`, matched by
package, and that an unreadable record is never read as "not a reader" - because that answer decided whether App voice
looked past the caller at all, and a wrong "no" switched the feature off silently for that reader's utterances. On
2026-12-30 the owner made it a rule that the caller is not asked at all - *"पर वॉइस सेट हो तब भी. कोई ज़रूरत नहीं है.
यह नियम होना चाहिए."* - so those three reads are deleted and #82 checks that none comes back. The bug this half was
written for cannot happen any more, because there is no caller answer left to get wrong; what replaces it is the trade
written in #82.

**Gated by:** `tools/check/invariants.sh` #84 (the pair rule and the removal of the caller's attributes), and #82 for
the caller. The mutations that prove the remaining clauses, each failing by name: invert the switch, drop the put of
our attributes, drop the removal of the caller's, hand the legacy stream key a value that is not the accessibility one,
replace a platform constant with a number, or let the force switch come back.

## 86. The package manager's flags calls go through one place

**Rule.** `resolveActivity`, `queryIntentActivities`, `queryIntentServices` and `getApplicationInfo` are called through
`PackageQueries.kt` and nowhere else. That one file takes the typed `ResolveInfoFlags` / `ApplicationInfoFlags` overload
from API 33 and the int-flags overload below it, with the four suppressions the allowlist names.

**Why.** On API 33 the int-flags overloads were deprecated and each gained a typed one
(developer.android.com/sdk/api_diff/33/changes/android.content.pm.PackageManager). The typed form does not exist on 26,
which is the oldest Android this app installs on, so the guarded pair is the only correct shape - and it has to be one
shape, because the alternative is six copies of the same `if` drifting apart. Engine discovery, the per-app list, the
install-data button and the "is this package installed" answer all depend on these calls.

**Gated by:** `tools/check/invariants.sh` #86, a grep, BECAUSE THE COMPILER IS SILENT HERE: the deprecated overloads
build with no warning and no `@Suppress` in the tree, so `allWarningsAsErrors` cannot see them and a seventh call site
would be green and invisible. The mutation that proves it: put `pm.resolveActivity(intent, 0)` back in any screen and
the check fails by name, naming the file and the line.

## 87. A notification's level and sound are the channel's

**Rule.** No notification this app posts sets a priority or a set of defaults on its builder. Its level and its sound
come from its `NotificationChannelCompat`, which every one of them creates: `Announcements` at `IMPORTANCE_HIGH` with
the notification sound, the persistent notification and the voice-download one at `IMPORTANCE_LOW` without one.

**Why, and what changed.** `Announcements` built its notification with a priority of HIGH and a sound in its defaults
"for Android 7 and older, where the channel does not exist and the notification's own priority decides the heads-up
appearance". `minSdk` became 26 on 2026-12-29, so no device that can install this app lacks a channel, and on every one
that has one those two calls were ignored: the channel's importance was already what made the announcement a heads-up,
and its sound was already the channel's. Checker label #56 had a line requiring the builder's priority, which is the
same reason outliving its platform; that line is retired in this rule's patch and the comment on the code says what it
said. The level did not move anywhere: it was the channel's before and it is the channel's now.

**What would look different if this is wrong.** The announcement not appearing as a heads-up. That is the one thing a
device can answer and this box cannot.

**Gated by:** `tools/check/invariants.sh` #87 (no `setPriority(` or `setDefaults(` anywhere in `app/src/main`, the
announcement channel still at `IMPORTANCE_HIGH` with its sound), and #56 still requires the channel's importance. The
mutation that proves #87: put either call back and it fails by name, naming the file and the line.

## 88. A thread-safe collection is the platform's concurrent one

**Rule.** No `Collections.synchronizedSet`, `synchronizedMap`, `synchronizedList` or `synchronizedCollection` is built in
`app/src/main`. A set that several threads touch is `ConcurrentHashMap.newKeySet()`.

**Why.** The wrapper locks the whole collection on every read and write; the platform's concurrent set is the idiom
that needs no wrapper, and `EngineFinder.kt:209` already used it while `PiperEngine` (twice) and `PortDirect` built the
wrapper for the same job. Three places disagreeing about how a thread-safe set is made is how one of them ends up
iterated outside the lock. Nothing changes in behaviour: both hold non-null strings and both are safe across threads.

**Gated by:** `tools/check/invariants.sh` #88 (no `Collections.synchronized*` anywhere under the package, and the
platform's concurrent set still in use). This is the weakest gate of the three items cut with it and the patch says so:
a static check plus the compile, with no harness behind it, because a three-line change to a collection type has no
behaviour a harness could see that the type does not already guarantee.

## 89. The download notice is drawn from the download map

**Rule.** The map of downloads is the only thing that draws the download notice: `PiperVoices.downloadsFlow` is
collected once, and that collect calls `syncNotices(app, map)`. Delete the wire and the notice stops appearing; nothing
else may take its place as the source.

**Why.** The notice is the only thing that tells a person a voice is arriving. `syncNotices` iterates the map, shows a
notice per entry and cancels the ones that left it, so the map is both the source and the ending signal - and it is fed
by exactly one line (`PiperVoices.kt:759`). The notices harness calls `syncNotices` directly with maps of its own, which
is what makes it a good harness for the drawing and a blind one for the wiring: delete the collect and every one of its
cases still passes, the app simply never draws a notice again, and there is nothing on screen to say so. That is the
class this document exists for - a green that measured everything except the line that makes it happen.

**Gated by:** `tools/check/invariants.sh` #89 (the collect line exactly as the app writes it, and `syncNotices` still
where the wire feeds it), and `tools/check/selftest.sh` (the collect deleted must be caught). The harness still owns
what a notice says; this rule owns whether anything is ever asked to say it.

## 90. An announcement is kept before it is announced, the answer is per message, and the sender chooses the way

**Rule.** The record is written where the message arrives, before the notification is attempted, and "don't show again"
is keyed by that message's own id. There is no switch that silences announcements in general.

**Why.** Two ways reach a person and only one of them needs the notification permission: the notification, and the
dialog mounted in the main screen. An announcement that cannot be posted - the permission refused, the channel blocked -
is still one that can be read, so the record comes first. The second half is the owner's own instruction (2026-12-31):
"don't show again" is per message, because a global silence would swallow his NEXT announcement and that is the one
thing this must not do. Someone who ticks it will not see that particular message again - he accepted that knowingly,
and there is deliberately no other surface to soften it.

**The way it reaches people is chosen per message (owner, 2026-12-31).** A data key `mode` carries it: `dialog`
posts no notification at all, and a message with no key is a notification, because that is what his sender sent until
now and an old message must not start behaving differently. Both modes record: the dialog one unanswered, the
notification one read - so the dialog does not repeat what the shade already said - and a notification that could not
be posted is un-acknowledged again, so the message is still seen.

**The message's link is kept with it, and OK opens it (owner, 2026-12-31, through main).** His words: "if a link is
there, the OK button should bring the link" - and with no link, nothing about OK changes. So the link is recorded beside
the message, because the dialog is where the person is when they answer, and it is opened from OK and from nowhere else:
Cancel answers nothing and takes nobody out of the app. Only `https://` is a link this app opens, checked where the
message is recorded and again where it is opened, and an app that cannot take it gets a message rather than a crash.

**Gated by:** `tools/check/invariants.sh` #90 - the record's position relative to the permission check, the signature
that takes an id, the dialog answering with that id, the absence of a global silence, the wait before the dialog is
drawn, that no text size is set (the system's decides), that the link is kept with the message, that OK is the only
place it is opened from, and that a scheme that is not https opens nothing. The selftest deletes the record, points the
answer at nothing, drops the link from the record and answers without opening it, and each must fail by name.
