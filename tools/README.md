# tools

Everything here exists for one reason: **this app has to match AutoTTS exactly,
and reading the two side by side is not reliable enough.** Every bug found so
far was either caught by one of these, or was missed for weeks because the
equivalent check did not exist yet.

Until 2026-08-26 all of this lived in a scratch directory that was wiped between
sessions, so every investigation rebuilt the same harnesses from scratch before
it could start. That is why it is here now.

## First run

    tools/bootstrap.sh          # Gradle through the project's wrapper, the
                                #   Android SDK, android.jar, kotlinc, the Compose
                                #   plugin and the androidx classpath

Every download retries five times with a widening wait. Maven Central answers
**429** under load -- it did on the first run of the Kotlin 2.4.20 bump, and a
one-shot `curl` turned that into a missing Compose plugin. A **403** is not
retried: that is the egress policy answering, and the rule is to report the
blocked host rather than hammer it.

Everything else needs only `python3`, `javac` and `g++`, which are expected to
be on `PATH`.

## Before every push

    tools/check-all.sh          # ~1 minute

Runs, cheapest first:

| check | what it catches |
|---|---|
| `check/ktcheck.py` | unbalanced braces, quotes and parens per Kotlin file |
| `check/ktresolve.py` | a call to one of **our own** functions whose arity or parameter names do not match the declaration |
| `check/ktimports.py` | a capitalised name used but never imported, and the reverse — an import of something that is a scope member and cannot be imported |
| `check/xmlcheck.py` | an `@color/`, `@drawable/`, `@string/` or `?attr/` reference with nothing behind it |
| `check/invariants.sh` | the rules in `docs/INVARIANTS.md` that a grep can decide |
| `check/cpp-syntax.sh` | `g++ -fsyntax-only` over the native source |
| `check/minsdk-api.sh` | a call above `minSdk` that is not behind a reviewed `SDK_INT` guard |
| `check/workflow-shell.sh` | a `build.yml` shell fragment that the shell running it cannot run |
| `check/gradle-compile.sh` | **the real build**: app + androidTest compiled by Gradle, AGP, Kotlin and the Compose plugin CI uses; any error or compiler warning fails it |

`check/invariants.sh` is the one to notice. Each rule in `docs/INVARIANTS.md` is
there because breaking it caused a bug that took days to find, and most of them
are decidable by grep — so "did I break one" is a question with an answer rather
than a memory test. **`check/selftest.sh` proves that checker actually fires**,
by copying the repo, breaking each rule on purpose and asserting the check
reports it. Run it after touching `invariants.sh`; writing that script produced
two silent-failure bugs in a row, both recorded in its header.

### The type-check IS the real build now (2026-09-23)

`check/gradle-compile.sh` runs `:app:compileDebugKotlin` and
`:app:compileDebugAndroidTestKotlin` with the project's Gradle Wrapper (`./gradlew`,
the Gradle CI runs), against the Android SDK `bootstrap.sh` installs into
`tools/.cache/android-sdk`.
Zero errors and zero compiler warnings from our sources is the bar; it retries
Maven Central's 429s and nothing else. It was negative-tested both ways: a type
error and a new warning each fail it.

It replaced `check/kotlin-typecheck.sh` and `tools/fetch-deps.py`, a bare kotlinc
run on a classpath from a resolver of our own (owner: *"dependency humne khud
likhi hai ... usko hatakar jo already hai vah kar do"*). That resolver walked
every version it met rather than the ones Gradle selects, so it put
`transition`, `dynamicanimation` and `legacy-support` on the classpath although
the app has none of them, and nothing compiled the instrumented tests until CI
did. Compiling androidTest here also resolves the androidTest classpath, which is
where AGP pins every test library to the app's versions -- the conflict behind
builds 849-857 is now caught before a push.

`check/minsdk-api.sh` still compiles with kotlinc, because it has to compile
against **API 24's** `android.jar`. Its classpath is written by Gradle
(`check/classpath.init.gradle.kts`, `:app:evClasspath`), so it is the app's real
`debugCompileClasspath`, not an imitation.

## Proving behaviour, not just compilation

### What a new harness comes with (2026-12-27)

Three things. CI checks all three structurally, in `tools/ci/harness-run.sh`, before a single harness runs - but the
check is the backstop, not the design. Two harnesses arrived orphaned in one morning (`chars`, `icuwords`) and each
one cost a build before anyone noticed.

1. **A list entry.** `PUSH_SET` (every push), `NIGHTLY_SET` (the slow ones) or `HELD_OUT` (no job runs it, and a
   comment says why and what would move it). A directory in no list is compiled on every push and run by nothing.
2. **The `EV_COMPILE_ONLY` guard**, after the compile and before anything runs:

       [ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

   Without it the compile gate RUNS the harness it was only supposed to build.
3. **A `HARNESS VERDICT` line with figures**, printed by the last thing that runs:

       HARNESS VERDICT: PASS|FAIL <name> <figure>=<value> ...

   or an entry in `tools/ci/harness-verdict-exemptions.tsv` while it is being migrated. A green that cannot state a
   figure and a green that measured nothing read the same in an annotation.

    tools/verify/segmenter/run.sh        # ~1 min,  163,296 cases
    tools/verify/scriptfamily/run.sh     # ~3 min,  15 language sets x 1,114,112 code points
    tools/verify/normalizer/run.sh       # ~10 s,   1,114,112 code points, 1,062 mappings
    tools/verify/langcodes/run.sh        # ~10 s,   283 CLD2 codes: our IsoCodes.kt against AutoTTS's own c3.e
    tools/verify/speechtext/run.sh [cases.tsv]  # ~30 s, what Hindi and English SOUND like through Piper:
                                         #   our KOTLIN chunker (MixChunker.kt, compiled by kotlinc and run on a
                                         #   JVM) phonemised by eSpeak NG at the commit tools/ci/espeak.sh pins,
                                         #   before and after PiperText.prepare (abbreviations, dates, the rupee
                                         #   sign, the Hindi decimal), whose cases.tsv third column is what the
                                         #   emulator test PiperTextTest asserts. ~30 s includes eSpeak NG's own
                                         #   build and a kotlinc pass. EV_NEG=expect|langs must each FAIL.
    tools/verify/streamsched/run.sh [n] [ref]  # ~1 min, the stream clock's chunk sizes, ref (libpiper's rule) vs tree,
    tools/verify/audiofocus/run.sh         # ~15 s,  the app's own sound on a model of AOSP's focus stack: duck,
                                           #   pause for a call, resume, give the audio back; 20,000 histories per sound
                                         #   simulated: first sound the same, fast decoders chunk for chunk the same,
                                         #   a heavy decoder's gaps cut (INVARIANTS #46; EV_NEG=libpiper|nolook|noafter|always)
    tools/pgo/run.sh [--update]          # ~3 min,  native PGO: retrain (NDK clang, x86_64+i686 android),
                                         #          917,754 answers plain vs PGO, timing, both ABIs fit, ASan+UBSan
    tools/verify/autottslog/run.sh       # ~25 s, the KOTLIN port against the core's recorded answers for the
                                         #   81 emoji and mixed-script texts of stress.txt
                                         #   (corpus/stress.core.tsv, pinned in corpus/MANIFEST): chunk by chunk
                                         #   and language by language, no emoji cut in two, valid UTF-8
    tools/verify/autottslog/run.sh <auto_tts.log>   # the same port against what AutoTTS ITSELF spoke in a real log
    tools/verify/logger/run.sh [ref]     # old vs new EasyVoiceLogger, files byte for byte (ICU4J for android.icu;
                                         #   6 zones incl. two DST changes, with and without rotation; HEAD = java.time)
    tools/verify/langstore/run.sh [ref]  # LangStore answers + detect-set push logic + onGetVoices cache; every lookup through
                                         #   the language index vs the walk it replaced (EV_PREV, 98d44dd) after every kind of
                                         #   edit (EV_NEG=noinvalidate|noversion FAIL)
    tools/verify/scanmemory/run.sh       # the saved scan (ScanMemory) round-trips with AOSP's org.json: every JVM locale,
                                         #   engine shapes, random scans; junk decodes to null (EV_NEG=noscript|noctor|nocatch FAIL)
    tools/verify/usageaccess/run.sh      # usage access answered from memory, its AppOps watch: right once a change is
                                         #   reported, nothing kept without the watch (EV_NEG=nogen|noclear|refused|nowatch FAIL)
    tools/verify/langview/run.sh [ref]   # one language list kept per mode, every screen a view (INVARIANTS #38) vs the ref's
                                         #   per-screen rebuilds: same screens, no stale list, the native sets always told
                                         #   (EV_NEG=norequired|nolocale|noscan|noflush|nopush|noview FAIL)
    tools/verify/writequeue/run.sh       # LangStore's write queue on the real DataStore: a waiting write lands after every
                                         #   queued one; the main thread's cost of a save, waited vs queued (EV_NEG=parallel FAILS)
    tools/verify/voicerows/run.sh [ref]  # a language's voice rows from an index + Test's country map vs the ref's walks
                                         #   (EV_NEG=noinvalidate|nocase FAIL)
    tools/verify/enginetest/run.sh [ref] # Test's script check, the ref's sample table vs the system's (ICU UScript)
                                         #   (EV_NEG=noscript|nosubtag FAIL; fetches ICU4J 79.1, Android's ICU, once)
    tools/verify/scanmerge/run.sh [ref]  # the scan's voice merge through a map vs the ref's list walk, Locale's ISO3 getters
                                         #   emulated as Android answers them; ICU questions counted (INVARIANTS #40;
                                         #   EV_NEG=nocountry|nofold|newrow|noname FAIL)
    tools/verify/isocache/run.sh         # IsoCodes' Locale ISO3 cache vs Locale's own getters, values and throws, 4 threads
                                         #   (EV_NEG=nothrow|langkey FAIL)
    tools/verify/knownvoice/run.sh [ref] # a named voice from a per-engine map vs the ref's walk; one Voice object per voice
    tools/verify/namesearch/run.sh       # the lists' search (NameSearch: the phone language's Collator, letter by
                                         # letter) vs lowercase+contains, 48 phone languages, ICU4J 79.1
    tools/verify/langnames/run.sh        # language/country names (LocaleDisplayNames, list/menu capitals) vs libcore's
                                         # getDisplayLanguage/Country, every ICU locale; ListFormatter
                                         #   (EV_NEG=exact|lastwins|stale FAIL)
    tools/verify/evdirect.h              # for the native harnesses: processDirect as it was called before 2026-11-20
                                         #   (setReadingSettings, then processDirect(text))
    tools/verify/restore/run.sh          # the service's restore state machine, lifted, 16 scenarios (S10-S14: an engine update
                                         #   whose keep-alive never comes back; S11, S15, S16: Easy Voice chosen in the system's
                                         #   TTS settings; EV_NEG=gate|noquiet|norefusal|nolive|nowait|nochosen|anychange|nowalk)
                                         #   (the dormant-engine scenarios of 2026-12-09 went with that change, undone 2026-12-10)
    tools/verify/fgquery/run.sh          # per-app voice's foreground-app lookup, HEAD vs tree: same answers, fewer system queries
    tools/verify/invert/run.sh           # Invert TTS: a failure moves a language's setting only for a lasting failure of its own
                                         #   engine; 29 scenarios + 13,968 combinations vs the rule (EV_NEG=always|noempty|nofeature|
                                         #   nogone|nostandin|noagain|noappguard|nocache|nodrop FAIL)
    tools/verify/toiso3/run.sh           # cached toIso3 == uncached, 4 threads
    # (toiso3, voicelist, runlang, chunkiso3, prefetch, voicenow and logger run the app's library calls --
    #  androidx.collection's LruCache, Okio's
    #  utf8Size -- with the JVM jar tools/verify/libjar.sh fetches at the version gradle/libs.versions.toml names)
    tools/verify/persist/run.sh          # persist* write the same prefs, never under the list lock
                                         # (+ 2026-11-20: Voice setup's rows written by its own
                                         #  save alone; a later change survives another screen's
                                         #  save; persistAll reads nothing)
    tools/verify/sortkeys/run.sh         # sortedByName (Collator keys) == Collator.compare order, 20 locales; --negative = the old hand fold
    tools/verify/uilists/run.sh          # Voice setup row order + Languages filter == before
    tools/verify/enginefinder/run.sh     # built-in engine asked once, no labels; scan label map
    tools/verify/voicelist/run.sh        # voice list split once; findEngineForLocale == before
    tools/verify/rebuild/run.sh          # rebuildFromScan == before, under four default locales (EV_NEG=nolocale: the names
                                         #   kept per phone language never start afresh -- FAILS)
    tools/verify/runlang/run.sh          # a detected run's iso3 memoised per utterance == before
    tools/verify/runjoin/run.sh          # neighbouring detected runs of one language -> one speak(); EV_NEG=nolang|noreset|never|joinsep FAIL
    tools/verify/prefetch/run.sh         # loading the next language (or an app's voice, exact) while the SAME engine speaks == loading it after
    tools/verify/voicenow/run.sh [ref]   # the voice loads of <ref> (HEAD) vs the tree: the same voice on every chunk, never more
                                         #   binder calls; named voices from the scan's memory (EV_NEG=...|nomemory FAIL)
    tools/verify/scanyield/run.sh        # the scan yields to speech only once memory holds a result
                                         #   (EV_NEG=nogate|noresume|nopause|once FAIL)
    tools/verify/speakpipe/run.sh        # the whole speak loop, last commit vs working tree, on a simulated AOSP engine (half the scenarios with an app's voices)
    tools/verify/inappplayer/run.sh [ref] [n]  # ~15 s, the Piper player (InAppPlayer.kt) of ref and tree on an AOSP-shaped AudioTrack:
                                               # held chunks, take-backs, failures, interrupts, two rates, Android 11 and 12; EV_NEG=<name> breaks it
    tools/verify/playerstress/run.sh     # ~15 s, the Piper player under STRESS: an 18-minute chunk (sound held in RAM:
                                         #   47 MB unbounded, 2 MB with the bound), a burst of 200 utterances with stops and
                                         #   take-backs, the queue's cost per piece, release and reuse, a piece after an end;
                                         #   EV_NEG=nocap|linear FAIL
    tools/verify/scansched/run.sh        # the ONE scan's scheduling (INVARIANTS #36): nothing left unscanned, no needless,
                                         #   overlapping or mid-walk scan, nothing applied under another screen
                                         #   (EV_NEG=nobump|noreask|nowalkreask|nostopapply|noowedcheck|norunning|nowalkcheck|
                                         #   applyalways|openscans|noreturn FAIL)
    tools/verify/coldstart/run.sh        # the cold-start waiter under real threads: returns on every event, never early
    tools/verify/phoneroute/run.sh       # the phone-speaker request, the REAL PhoneSpeakerRoute.kt of 6625ddc and the tree on a
                                         #   model of AOSP's AudioDeviceBroker (Android 13-16: newest request first, the mode
                                         #   owner's, the 15+ activity rule): the speaker held at every sentence, never asked
                                         #   again during a call or another app's voice session, an app's ear request kept;
                                         #   6625ddc must show the bug (EV_NEG=nolisten|nomode|nosession|atonce FAIL)
    tools/verify/piperfiles/run.sh       # Piper's voice folders: the REAL PiperVoices folder code on random folders kept or
                                         #   deleted as the rule says, never a download in progress, and downloads
                                         #   registering while the clean-up runs (EV_NEG=nolock|noregcheck|nosplit|keepall FAIL)
                                         #   surrogates, U+0000, to 4000 units) and random settings through the core's REAL
                                         #   JNI entry points under ASan+UBSan; every answer whole, every string handed to
                                         #   NewStringUTF Modified UTF-8 as ART reads it (EV_NEG=utf|records FAIL)
    tools/verify/piperhost.sh            # (shared) the bridge + eSpeak NG built for this machine, cached; prints its folder
    tools/verify/espeaktree.sh <out>     # (shared) the data as the phone sets it up, for the harnesses that speak with it
    tools/verify/registernatives/run.sh  # the core's AND the Piper bridge's RegisterNatives tables vs the compiled classes,
                                         #   then both bound on a real JVM by JNI_OnLoad alone (EV_NEG=sig|noregister|
                                         #   piper-sig|piper-noregister FAIL)
    tools/verify/corebytes/run.sh [ref]  # native core of a commit vs the working tree, every JNI answer byte for byte
                                         #   (either processDirect shape; EV_NEG=reading FAILS; EV_LINES=n cuts the corpus)
    tools/verify/allscripts/run.sh       # every Unicode script through the KOTLIN PORT (PortDirect) + real IsoCodes,
                                         #   mix/auto/dual: each script in use today must reach its CLDR language, against
                                         #   the UCD/CLDR copy reference.pin fixes (EV_NEG=nofixed|noiso|truncate|onewrong fail)
    tools/verify/oldnew/run.sh [ref]     # ~1 min, the core AND Kotlin of commit <ref>
                                         #   (default ae274b9) against the working tree:
                                         #   what would be spoken, auto answers and log lines

The first three build **AutoTTS's own code** from `autotts_reference/` alongside
ours, run both over the same inputs, and diff. A failure prints the exact case.

CLD3 and its two harnesses (`cld3span`, `isocodes`) were removed on
2026-09-02 at the owner's instruction; see CLAUDE.md, "CLD3 IS GONE".

These are the pieces of the app small enough to isolate and important enough to
be worth proving:

- **the segmenter** — `c3.d0.t` versus `buildMixChunks`. It decides how an
  utterance is cut up and what type each piece gets, and the type decides the
  voice. One difference found here: `d0.k` stops at a whitespace segment and
  ours walked past it.
- **the script family** — `a.e(cp, enabled)` versus `familyLangForCpFiltered`.
  It is what the auto-mode detector falls back to whenever its answer is not an
  enabled language. Its Java side has a trap in it worth reading before you
  touch any Java harness: `verify/scriptfamily/java/README.md`.
- **the Unicode normaliser** — `clsCLD2.a` versus `FancyFold.mapOf`, every code
  point. The expectation is read out of AutoTTS's decompiled source on each run
  and pinned by sha256 (`verify/normalizer/reference.pin`); no copy of the table
  lives in the harness, because the Kotlin must never become its own reference.
  CLAUDE.md says outright: if the fold is ever touched, redo this sweep rather
  than hand-checking it. This is that sweep.
- **the language codes** — `c3.n.n`'s normalisation versus the native
  `toIso3()`, over **every** code CLD2's full build can return. It is the
  youngest of the four and it exists because of a specific worry: the 2026-09-08
  swap to CLD2's full tables handed the app a hundred languages it had never
  seen, and "does anything downstream choke on them?" deserved a measurement
  rather than a read. `n.n` does NOT normalise a three-letter code, our native
  `toIso3` never returns null, and the sweep asserts those two rules still agree
  code by code. It also pins the three deprecated ISO 639-1 pairs `c3.e` states
  by hand and fails if a fourth (`jw`) comes back -- see CLAUDE.md, 2026-09-09.
  It reads the ISO tables out of `IsoCodes.kt` at run time and fingerprints the
  C++ `toIso3()`, so neither side can drift away from it silently.

## Measuring, not proving

## How long a Piper utterance takes to be heard (2026-12-22)

    tools/verify/ttslatency/run.sh       # build, install, measure, print, compare to baseline.json

Time to first audio, the whole utterance, cold and warm, through the real
`PiperEngine` on a phone or an emulator: `speak()` -> `onStart` (the moment the
first sound arrives and the track starts), `speak()` -> `onDone`, and the
utterance's own length. The first baseline, its device and what moves it are in
`tools/verify/ttslatency/README.md`. CI runs the same harness on an x86_64
emulator: `.github/workflows/tts-latency.yml`.


    tools/verify/latency/run.sh          # ~1 min first run, then seconds

The odd one out: it asserts nothing. It links the real `tts_engine_core.cpp`
against CLD2, starts a JVM for a genuine `JNIEnv`, and
**times** the work that has to finish before the first word is spoken -- the
segmenter and then one `nativeGetLanguages` per chunk -- for a 30- and a
60-paragraph text.

It times the one detector there is. For 30 paragraphs: segmenting 0.3 ms,
CLD2 1.6 ms. CLD3 used to add a second column at 6.6 ms and is gone.

It exists because the owner reported a long wait before a long text starts
reading, and the honest answer to "is our own pipeline the delay?" is a number,
not an argument. Run it before blaming chunking or detection for anything the
owner reports as slow. The callgrind profile behind these numbers is in
CLAUDE.md; it was taken while CLD3 was still here, and CLD3's hidden layer was
40.67% of every instruction the program executed, which is most of what removing
it bought back.

`verify/segmenter/cpp/explore.cpp` is the same segmenter with a readable
main: 25 named cases printing type, kind, language and text. Use it to look at
one input rather than to prove anything.

Both `run.sh` scripts rebuild the C++ side **from the current tree**, so they
test what you have just edited. See each one's header and its `java/README.md`
for what was changed to make CFR's output compile, and why.

## Comparing AutoTTS releases

    tools/autotts/cmp_versions.py <old-decompile> <new-decompile>

Structural comparison with identifiers, literals, block labels and casts
normalised away, so only real structure and real string literals survive. This
is what showed that 5.7.7.18 → 5.7.7.26 changed only five files behaviourally
and that everything else was CFR noise.

## What is deliberately not here

- **A build.** The NDK, CMake, R8 and signing are CI's, and the owner triggers
  that manually.
- **`blocks.py` and `gentree.py`.** They existed to edit and materialise
  `ci/generate.py`, which embedded every source file as a Python string literal.
  The sources are real files now, so both are gone; edit the file directly.

## `ci/ort/` -- the smaller ONNX Runtime (2026-12-10)

    bash tools/ci/ort/build.sh <maven repo dir>   # the prebuilt if the key matches, else the source build
    tools/ci/ort/prebuilt.sh status               # the key, and whether the repository holds an artifact for it
    tools/ci/ort/prebuilt.sh regenerate           # after an ORT input changes: build, verify, print the commit
    tools/check/ort-inside.sh <apk> [smaller|official]

The 50-70 minute build is paid ONCE PER KEY, not once per run: its result is committed under
`tools/ci/ort/prebuilt/<key>/` with a sha256 of every file, `build.sh` verifies and reuses it, and only a change to
the inputs the key hashes (the build flags, `ops.config`, `make_ops_config.py`, the ONNX Runtime release, NDK, CMake,
minSdk) sends a run back to source. `tools/ci/ort/prebuilt/README.md` is the procedure.

ONNX Runtime's own build script (`tools/ci_build/build.py`) builds the release the catalog names for armeabi-v7a and
arm64-v8a without NNAPI, XNNPACK, WebGPU and ai.onnx.ml, keeping only the kernels of `ops.config`
(`--include_ops_by_config`); `package_aar.py` puts the two libraries into the official AAR (sha1 checked against Maven
Central) in a Maven repository Gradle takes with `-PevOrtRepo=<dir>`, from there only. docs/INVARIANTS.md #53.
- `scan_catalog_ops.py` reads every catalog model's operators with range requests into `catalog-ops.txt`. Re-run it
  when the catalog gains a source; then `make_ops_config.py` writes `ops.config` (the catalog's operators and what
  the optimizer can create, at the catalog's opsets; every other non-ML domain whole).
- `build.sh` retries ONNX Runtime's build only on a transient network failure (gradle-retry.sh's rule): ONNX
  Runtime's own Gradle AAR packaging, attached to its JNI library, fetches from Maven Central.
- `mirror_deps.py` (local only) git-clones the dependencies into ONNX Runtime's mirror layout
  (`ORT_DEPS_MIRROR`) where GitHub's archive downloads are refused, as in this container.
- `ort-inside.sh` says which ONNX Runtime an APK carries (the official library exports
  `OrtSessionOptionsAppendExecutionProvider_Nnapi`) and fails on the wrong kind; CI runs it on every APK.
- `tools/verify/ortreduced/run.sh` is the proof that it speaks: the same operator set built for this desktop, the
  app's Piper code run on it through `tools/verify/piper` (`EV_ORT_NATIVE=<dir>` runs that harness on any ONNX
  Runtime library). About half an hour to build the first time (`ORT_HOST_WORK` keeps it), seven minutes after.

## `check/native-pagesize.sh` -- 16 KB page size, against a built APK

    tools/check/native-pagesize.sh EasyVoice-<n>-arm64-v8a.apk
    tools/check/native-exports.sh <apk>  # libeasyvoice.so and libeasyvoicepiper.so export only Java_* and JNI_OnLoad, and
                                         #   no dex loads the excluded libdatastore_shared_counter.so (CI runs it)

Reads every PT_LOAD `p_align` out of each `lib/*/*.so` and requires 16 KB on the
**64-bit** ABIs. Android 16 runs a 4 KB-aligned 64-bit library in a compatibility
mode and shows the user a dialog; on a blind owner's phone that is an
unexplained interruption.

It is deliberately NOT part of `check-all.sh`: it needs a built APK, and there is
no NDK in the dev container. Run it when an APK is at hand -- the release assets
are downloadable now the repository is public.

32-bit ABIs are reported `n/a` and never fail: 16 KB pages exist only on 64-bit
devices, so `armeabi-v7a` being 4 KB aligned is correct rather than a defect.

NOTE (2026-12-23): `tools/verify/espeakdata` and `tools/verify/espeakcompile` were removed here, and only
one of the two proofs went with them. espeakdata read `app/espeak/assets/piper/espeak-ng-data.zip.xz`, the
whole-data archive the app replaced with the core archive plus per-language downloads, so the proof of the
data UNPACK is gone with the asset and #53 in docs/INVARIANTS.md is marked unverified. espeakcompile's
driver survives as `tools/verify/espeakdicts.c`: `piperhost.sh` builds it as `compile-dicts`, `espeaktree.sh`
runs it over every dictionary of the catalogue, and `piper` and `registernatives` call piperhost in their
build, so the app's own dictionary compile is still exercised and the gate still builds it. The compile half
of #59 and #68 therefore still has its proof; do not rebuild a dictionary harness, it exists under another
name.
