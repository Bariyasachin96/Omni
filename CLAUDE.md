# EasyVoice — Claude Session Context

## Project Overview
- **App name**: Easy Voice — Android TTS screen reader for 100% blind users
- **Goal**: an accurate, fast multi-language TTS router of our OWN design (owner, 2026-11-03: *"auto TTS wala Tarika Kuchh Nahin apna hai"*). It began as a port of AutoTTS (com.vnspeak.autotts) and the sections below record that; matching AutoTTS is no longer the goal.
- **Source**: real files under `app/`, checked in. Edit them directly.
- **Package / applicationId**: `com.sachinbaria.easyvoice` (was `com.tts.easyvoice` until 2026-09-23); **versionName `1.1`** (since 2026-11-05)
- **Working branch**: `claude/yaml-file-nk3czh`
- **Build**: Manual `workflow_dispatch` trigger on GitHub Actions — must trigger manually after each push

## SHERPA-ONNX SPEAKS EVERY IN-APP VOICE; NINADA AND EASY VOICE'S OWN PIPER RUNTIME ARE GONE (owner, 2026-12-02, latest)
*"Ninata pure pure Hata Do super tonic bhi pure pure Hata Do ke Maine Socha Hai Ki Sherpa library add karte hain ...
ismein Sabhi voices aur Sabhi languages a Jata Hai ... isko hi integrate karo aur Sahi tarike se properli baki sab Hata
Do"*, then *"Jo naya hai Vaisa hi Rakho na purane Ki Tarah Kyon karna hai ... upgrade hona hai"*. docs/INVARIANTS.md
**#46** (rewritten), **#48 RETIRED**, invariants.sh **#38**. **Every section below about PiperEngine, PiperSplit,
streaming, the stream clock, decoder working memory, Ninada, MMS or ONNX Runtime's aar is HISTORY.**
- **sherpa-onnx 2.0.3** (k2-fsa, Apache-2.0), its Android aar with ONNX Runtime linked in (`libsherpa-onnx-jni.so`
  per ABI, 16 KB aligned on arm64; empty manifest: no permission, no provider). Not on Maven: `tools/ci/sherpa.sh`
  fetches the GitHub release asset into `app/libs` (gitignored) at the catalog's `sherpaOnnx` version and checks its
  SHA-256 (7744a3a8...); all three CI jobs and `tools/bootstrap.sh` run it. ONNX Runtime 1.32.0's aar, its telemetry
  provider removal and ACCESS_NETWORK_STATE removal are gone. proguard keeps `com.k2fsa.sherpa.onnx.**` (its JNI
  reads config fields by name; the aar ships no rules) and `SherpaEngine$Sound.invoke(float[])`.
- **Removed, whole:** `PiperEngine`, `PiperSplit`, `VitsVoices`, `VitsText`, the Ninada screen, its strings and tests,
  `tools/verify/piper|vits|streamsched`, `tools/vits`, `lib_ort`. A phone that had them: `files/piper` (split voices --
  sherpa-onnx needs the whole model, so they are downloaded again), `files/ninada`, `files/mms`, `files/supertonic`
  deleted as the service starts (`SherpaVoices.deleteOldFiles`); a language on Ninada (`InAppVoices.REMOVED_NINADA`)
  is moved by the next scan like MMS's and Supertonic's.
- **New files:** `SherpaVoices.kt` (catalog: rhasspy's voices.json at run time, IhorShevchuk's, four pinned singles,
  then `assets/sherpa/models.json`, each key once; per-file downloads checked by size + MD5/SHA-256/git blob hash;
  `voice.json` last; rows per language and speaker), `SherpaEngine.kt` (load/keep 6 and 1.2 GB of files, preload that
  steps aside for speech, speak, stop by order, level, `release(through)`), `SherpaConfig.kt` (pure: the plan per
  family, pieces), `PiperText.kt` (PiperNative, eSpeak, the conversion), `SherpaVoicesActivity.kt` (the screen),
  `tools/sherpa/catalog.py` (writes the asset; `--check` in check-all, skipped without its cache).
- **The engine name stays `com.sachinbaria.easyvoice.piper`** (`SherpaVoices.ENGINE`, shown as "Sherpa-ONNX"), so a
  language set up on an in-app voice stays set up; invariants #38 fails if the name changes.
- **Phonemes are the NEWEST Piper's** (the owner's "naya"): sherpa-onnx 2.0 dropped eSpeak NG, its own app uses
  piper-phonemize 1.6.1 (older eSpeak: 1,503 of 4,599 phoneme strings differ from piper-tts 1.8.0), so the app gives
  sherpa-onnx `phonemeCodepoints` from its own eSpeak bridge at piper1-gpl's commit. Rhasspy's newest voices carry
  two-code-point vowel clusters ("aɪ"); sherpa-onnx reads one code point a token, so each gets a private-use code point
  in tokens.txt and in the phonemes (`Tokens.merge`).
- **The catalog: 110 sherpa-onnx models** (Piper 28, Coqui 26, VITS 19, Mimic 3 13, MMS 8, Matcha 5, Kokoro 4, Kitten
  3, Inflect 2, MeloTTS 2) beside rhasspy's ~190 Piper voices and IhorShevchuk's. Kokoro is offered for its English and
  Chinese speakers only (sherpa-onnx's own scope). Screen: Language, Voice (with its family: "rohan, Piper"), Quality
  (with its size), Speaker (a voice of several; a multilingual one's speakers of that language), Preview where the
  source publishes a recording, Download/Cancel/Delete. Hub: "Sherpa-ONNX voices" and "Downloaded voices" (grouped
  by family).
- **Two real defects found by the proof, both fixed:** the catalog left out rule FSTs the Chinese/Cantonese configs
  name (sherpa-onnx refuses such a config) -- every file a config names is now in its download; and Kitten's Generate
  never calls the callback -- a run whose callback said nothing is played from what it returns. Also fixed: the
  IhorShevchuk configs have no English language name and sherpa-onnx refuses an empty "language" (now the code), and
  `release()` used to stop through Long.MAX_VALUE - 1, silencing every later service instance's in-app chunks in the
  same process (now the instance's own `orderOf(-1)`).
- **Found reading the new code once more, fixed:** a voice's key is its folder on the phone and the lists come
  from the network (rhasspy's and a THIRD PARTY's collection), and Delete removes a voice's folder whole -- a key with a
  path separator, "." or ".." (or "#", which splits a variant) now makes the entry unusable (`SherpaVoices.plainName`;
  every real key passes, "pt_PT-tugão-medium" included), as does a bundled model's file name that is not a plain name;
  and a network entry can no longer pass itself off as a bundled sherpa-onnx model or choose its own download base
  (`parseCatalog` drops its "sherpa" plan and sets the base itself). Voice setup's variant labels are the in-app
  engine's only. Same day: **Compose BOM 2026.11.01 -> 2026.12.00** (released that day; lint's GradleDependency is an
  error under warningsAsErrors): compose ui/foundation/runtime/animation 1.13.0 -> 1.13.1, material3 1.5.0 unchanged.
- **What it costs, stated:** sherpa-onnx has no streamed VITS, so a piece is made whole before it is heard. Measured,
  x86 4 threads: a label 28-76 ms (medium/low voices; 243 ms "high"), a 90-character sentence 130-400 ms medium,
  0.6-1.9 s "high" (the old streamed Piper: ~63-74 ms). Families: Matcha, Mimic 3, Inflect, MeloTTS, Coqui-text 0.03-0.35
  s to the first sound of a sentence; MMS 0.8 s; Coqui English 1.7 s; Kitten 1.5 s (it returns its whole sound at the
  end); Kokoro 2.4-3.7 s. A phone is slower. Old Piper downloads must be downloaded again.
- **Proof:** NEW `tools/verify/sherpa/run.sh`. 1: eight Piper voices (hi rohan and mr google with clusters, 9 and 65
  speakers, kathleen low, lessac high, uk ukrainian_tts "text", gu arjun and de dii from IhorShevchuk), converted and
  spoken by the app's own PiperText/SherpaConfig on sherpa-onnx's desktop build, noise 0, against piper-tts 1.8.0:
  phonemes, pieces and samples IDENTICAL (dii fp16: 41.2 dB, lengths identical); `EV_NEG=noflag|nonfd|nocluster|
  nopieces|nometa` FAIL. 2: one model of each of 12 family/frontend shapes speaks. speakpipe 20,000 vs HEAD 0 differ;
  prefetch 400,000 / voicenow 3x400,000 0 differ; invert, restore, enginefinder, scansched pass; check-all ALL PASS
  (Gradle 9.9.2 compile 0/0, lint No issues, minSdk 27 allowlisted); selftest EVERY CHECK FIRES. New accessibility
  cases: the Sherpa screen (loading, list failed with the bundled models still offered, downloaded, downloading, a
  voice of several speakers), the two-button hub, the downloaded list by family. On a phone only: real latency, RAM.

## DOWNLOADED VOICES LIST; EVERY VOICE KEEPS ITS DECODER MEMORY; SIX STAY LOADED; HEAVY DECODERS' CHUNKS KEEP UP (owner, 2026-12-02)
*"Jo run time per Kam Nahin kar raha hai ya FIR Jo fast Nahin Hai ... voice switching Ho language switching ... Jaise
abhi yah fast Kiya Hai Vaisa Sab Kuchh fast kar do ... hamare pass already Ram jyada hi hai ... Sabhi Ke Pass 4GB ki
to Ram"*; *"downloaded voice ... list Nahin dikh rahi hai ... delete voice ka ... button ... Jab fir se Dekhte Hain To
Nahin Dikhta Hai ... uski Ek vaisi list honi chahie"*; *"chhoti si bhi gap Mile To usko Sahi kar dena"*.
docs/INVARIANTS.md **#48** (three new paragraphs).
- **The Delete button had not gone: the screen opened on its first language** (index 0 of the sorted list), so a
  voice downloaded earlier was several dropdowns away. Now: `PiperChooser` moves to the first downloaded voice once
  the voices on the phone are known (`placed`, never after a dropdown was changed by hand); the Language dropdown
  says "downloaded" too; Delete says so in a Toast (`voice_deleted`). This also makes the `ninadaVoicesDownloaded`
  test true (its downloaded voice is Hindi's, after Bengali, English and Gujarati).
- **"Downloaded voices"** (hub's third button; `DownloadedVoicesActivity` / `DownloadedVoicesScreen` in
  DownloadVoicesActivity.kt): every voice on the phone under "Piper voices" / "Ninada voices", one stop for what it
  is ("Hindi, India, rohan, Medium"), its size on the phone and "Used for Hindi" (`InAppVoices.languagesUsing`, the
  language list copied under its lock and resolved outside it), then a Delete button named for that voice
  (`EvButton(name = ...)`, new: several buttons share the word, ATF's DuplicateSpeakableTextCheck). Helpers in
  InAppVoices: `languageLabel`, `voiceLabel`, `fullLabel`, `sizeOnPhone`, `delete`. Ninada's "Female" /
  "Male" were English literals on screen: now `ninada_voice_female/male` (`VitsVoices.nameLabel`).
- **Every split voice's decoder keeps its working memory** (`load`: `keepWorkingMemory = true`,
  `decoderKeepsMemory = true`), Piper's too: hi_IN-rohan-medium 15.8 s of speech 268-275 -> 228-239 ms (13% less;
  13,792-17,248 page faults a 288-frame chunk -> 0), a request's first chunk 14-15 ms either way, RAM while speaking
  +86-94 MB against +32-52. The earlier "Piper gains nothing (58 ms)" was ONE chunk's time. The encoder gains
  nothing (labels 20.2-21.4 ms all three ways) and keeps the old way. No warm-up run: a fresh voice's first run is
  no slower (measured).
- **Six voices stay loaded** (`PiperEngine.KEEP_LOADED` = 6 split, 3 when one is whole; was 3 and 2) and the service
  preloads that many; a load costs 0.3-1.1 s (x86). **A preload steps aside for speech** (`speaksWaiting`: a preload
  that finds a speak request waiting goes back to the end of the synthesis queue), so the first word after a restart
  is not queued behind six loads.
- **Heavy decoders' chunks keep up** (`StreamClock.nextFrames(remaining)`, the scheduler proposed on 2026-12-02 and
  now done on this request): the rest of the piece played through on paper with libpiper's chunks and with chunks
  that keep up ((n + 32) r <= 0.8 n, else one chunk that lets the rest follow without a gap); libpiper's taken when
  its way leaves no gap or no worse silence + 0.1 s a gap. r <= 0.34 (every Piper voice): exactly libpiper. **An Int
  overflow near r = 0.8 was found by the simulation and fixed** (the size is worked out as a Double first).
- **The Piper harness had been broken since Ninada** (`Config(json, vits)`: its gen.py looked for the old header):
  it lifts VitsVoices' Family and Spec now, and streams with the app's own session options and `lastPiece`.
- **Proof:** NEW `tools/verify/streamsched/run.sh` -- 34,000 simulated requests (labels, sentences, paragraphs; r
  0.02-1.2; steady and +-15% noise): first sound IDENTICAL, fast decoders (11,000) chunk for chunk IDENTICAL, gaps
  797,169 -> 34,096, silence 205,137 -> 35,039 s, steady decoder no request worse; `EV_NEG=libpiper|nolook|noafter|
  always` FAIL. `tools/verify/piper/run.sh` ALL PASS (ids 21,567 pieces over 183 voices IDENTICAL; hi rohan and en
  kathleen sound identical; seven voices split, latent and decoder sound vs Piper's own split differ by 0, streamed
  -- kept decoder memory, new chunk sizes -- within 1.3e-5 of the whole model, fp16 dii 1.2e-4).
  `tools/verify/vits/run.sh` sound ALL PASS (four Ninada models: whole IDENTICAL, streamed <= 6.7e-5, infer 1 step).
  check-all ALL PASS (Gradle 9.9.2 compile app + androidTest + baselineprofile 0/0, lint No issues -- it caught four
  LocalContext getString calls in the new screen, now LocalResources), selftest EVERY CHECK FIRES (66). Four new
  accessibility cases (hub's third button; the list, empty, loading). On a phone only: Ninada's real speed and RAM.

## MMS REMOVED; NINADA'S DECODER KEEPS ITS MEMORY; GOOGLE MODE IS GOOGLE'S TTS (owner, 2026-12-02)
*"MMS voice to bilkul bakwas hai ... pura delete hi kar do"*; Ninada *"chal to raha hai per बड़े-बड़े text per chal
Nahin Raha ... Atak Atak Ke Chalti Hai"*; then, on the fix: *"pahle batao FIR tab likhna Jab Main bolunga"* and
*"vah location hi Badal dijiye ... phone ki memory se bilkul najdeek ho ... Karnal se bilkul najdi Ho Taki fast
chale"*; and *"Samsung ka phone hoga to Samsung ka TTS dhundhega ... Google ka TTS to aana hi chahie Har halat mein"*.
docs/INVARIANTS.md **#48** (rewritten), invariants.sh **#38** (Piper and Ninada).
- **MMS is removed, whole:** `MmsText`, `Family.MMS`, its catalog asset `assets/mms/voices.tsv` and
  `tools/vits/mms_catalog.sh`, `MmsVoicesActivity`, its hub button, 6 strings, 2 accessibility tests, and the MMS half
  of `tools/verify/vits`. A phone that had it: `files/mms` deleted as the service starts
  (`InAppVoices.deleteRemovedFiles`, beside Supertonic's folder); a language set up on it (`InAppVoices.REMOVED_MMS`)
  moved by the next scan or back to not set up (`EngineFinder.repointUninstalled` via `InAppVoices.isRemoved`, which
  `buildEngineList` asks too). The Download voices hub has two buttons (Piper, Ninada); its test asserts no MMS button.
- **Why Ninada stutters on long text, MEASURED (x86, the decoder that makes the sound, per second of speech):** Piper
  hi_IN-rohan-medium 0.03 s (4 threads) / 0.07 s (1 thread); Ninada mobile ("Fast") 0.08 / 0.22-0.25 s; Ninada studio
  0.22 / 0.63-0.74 s -- studio's HiFi-GAN is ~14 M weights against Piper medium's 1.6 M. Its encoder is light (40-74 ms
  a 220-character block). And libpiper's chunk sizing shrinks a chunk when the buffered sound runs low, while every
  chunk decodes 32 frames of context (24 own frames: 56 decoded, 2.3x), so a decoder near real time on a phone falls
  further behind and stutters through a long text. **That scheduler was changed later the same day, on the owner's
  "Jo run time per Kam Nahin kar raha hai ... sab Kuchh Sahi kar do"** (section above).
- **The owner's idea, done as what it measurably is:** WHERE the file is makes no difference (the same decoder from
  its file and from bytes in RAM: 2,452 vs 2,567 ms; a model is read once, at load). What IS near the kernel: with
  no arena, every run asks the kernel for fresh pages -- Ninada studio, 14.5 s of speech in six chunks: 412,451 page
  faults (1.6 GB zero-filled), 2,396 ms. So a Ninada voice's DECODER session keeps its working memory (ORT CPU arena,
  `sessionOptions(keepWorkingMemory)`; memory pattern off): 0 page faults, 2,046-2,060 ms (14-15%; mobile 818 -> 733),
  and the LAST decoder run of each request gives it back (`runStoppable(giveBack)`: run option
  `memory.enable_memory_arena_shrinkage` = `cpu:0`): RAM while speaking +87 MB vs +60, after it +34 vs +24 (the
  arena kept for good would be +112). ORT refuses a give-back on a session without an arena, so it is passed only
  where `Loaded.decoderKeepsMemory`. (Piper "gains nothing, 58 ms both" was one chunk; since the section above its
  decoder keeps it too.) The encoder gains nothing (no faults) and is unchanged.
  The Java API has only `setCPUArenaAllocator(boolean)` (no extend strategy) and `RunOptions.addRunConfigEntry`.
- **Google mode = Google's own TTS when installed** (`EngineFinder.refreshBuiltInEngine`): the engine in Google's
  namespace (`GOOGLE_NAMESPACE = "com.google."`, a vendor prefix, not one package name), system image first, then
  priority; else what AOSP ranks first, as before. Until now a Samsung/Xiaomi phone's Google mode -- its language
  list, voice rows, restores, engine list -- named the maker's engine. (Before writing it: `builtInEngine` was only
  "highest-ranked system engine", the 2026-09-24 no-package-name design.)
- **Proof:** `tools/verify/vits/run.sh` ALL PASS with the app's own session options -- 59,892 Ninada blocks and 8,098
  "same" blocks IDENTICAL, calibration 36 cases, four models whole IDENTICAL / streamed <= 6.7e-5 / infer 1 step;
  `EV_NEG=nokeep|givebackall` FAIL with ORT's own refusal (the give-back really reaches ORT), `nocontext`, `digits`
  still FAIL. `tools/verify/enginefinder` (default ref 9800ce1): 256,966 cases 0 differ against the rule written out
  on its own; Google's TTS in 87,737 checks, 63,510 where the old rule named another engine; the old rule
  (`EV_NEW` without the Google preference) 63,510 differ, FAILED. invert, scansched, restore, coldstart pass.
  check-all ALL PASS (Gradle 9.9.2 compile app + androidTest + baselineprofile 0/0, lint No issues, minSdk 27 symbols
  allowlisted); selftest EVERY CHECK FIRES (66). On a phone only: whether Ninada still stutters, and its RAM.

## NINADA AND MMS ARE BUILT IN: THE FAST VOICES, SPOKEN AS PIPER IS (owner, 2026-11-26)
**MMS was removed on 2026-12-02 (section above); what follows about MMS is history.**
*"Omni voice ... nahin chal raha hai To vah Humko Hata Dena chahie ... jo bhi ... acche se chal sakte hain vah Sare
add kar do matlab Jyada late hi nahin aur Jyada jaldi matlab fast chalne wale"*. docs/INVARIANTS.md **#48**,
invariants.sh **#38** (now Piper, Ninada and MMS).
- **OmniVoice had no code in the app** -- it was measured on a CPU and never built (section below); nothing to remove.
- **Ninada** (gnumanth/ninada at 25143ee2..., CC-BY-4.0): hi gu mr en bn pa or ta te kn ml sa, a male and a female
  voice, "Fast" (iSTFTNet, ~22.7 MB) or "Studio" (HiFi-GAN, ~29.3 MB), 24 kHz. **MMS** (Meta's facebook/mms-tts as
  willwade/mms-tts-multilingual-models-onnx at 4f49fc25..., CC-BY-NC-4.0): 1,130 languages whose own tokenizer reads
  their script (is_uroman false), ~114 MB each, 16 kHz; **MMS reads no digits and no punctuation** (not in its
  vocabularies). Measured first sound (x86, 4 threads, quiet machine): Piper 63 ms; Ninada Fast 55-66 ms a label,
  96-111 ms a sentence; Studio 85-192 ms; MMS 78-152 ms (OmniVoice was 6-48 s, Supertonic 0.55-0.64 s).
- **Not added, and why:** Pravega (research-only licence even for a free app; its demo run was refused by the
  environment's classifier and was not worked around); Mithi v2 Flash (~3 s a sentence, needs its own code);
  DviTTS-Nano (~3 s to first sound); Zonos3-Mini (heavy, its only Indian preset is Hindi).
- **How they speak:** `VitsVoices.kt` (catalogs, pinned downloads with SHA-256 / git blob checks, files under
  files/ninada and files/mms, `Spec`), `VitsText.kt` (each library's text step, ported), and the Piper machinery
  unchanged in shape: `PiperSplit` finds the decoder's first convolution also through Ninada's int8 Mul/Cast chain,
  `PiperEngine` reads `Config.vits` (noise from each library, `inputsFor` per family: Ninada `input_ids` + `scales`
  [length, noise, duration noise]; MMS `x`, `x_length`, `noise_scale`, `length_scale`, `noise_scale_w`), `piecesFor`;
  `InAppVoices.Choice` (engine, key, speaker, label) is what the service loads (`loadInApp`) and speaks
  (`inAppWrapper(engine)`). Screens: the hub has three buttons; `NinadaVoicesActivity` / `MmsVoicesActivity` are the
  Piper screen with the family's catalog, header, intro and quality names ("Fast", "Studio", "Standard").
- **Choices of ours, documented in VitsText.kt:** a Ninada voice always reads in its own language (the library's
  detection could name another model); letters of another script are dropped, not transliterated; a digits-only
  block is spoken (the library puts room tone there); no room tone, DC blocker or fades. MMS uses Ninada's sentence
  blocks (it has no splitter).
- **The proof found four real differences, all fixed:** `Py.isDigit` took Telugu's fraction digits (Numeric_Type
  Numeric) for digits; the letterless conversion lacked the library's Punjabi, Tamil, Bengali/Odia rules and
  Malayalam/Telugu replacements; MMS's pad token (id 0's, a letter in most voices -- Hindi's is फ) is a
  transformers special token, one token with no blank of its own; Romanian's comma-below t becomes the cedilla t.
- **The split check now reads the voice's own script.** It used Piper's test sentence, else the language's English
  name -- and Piper has no sentence for Gujarati, Marathi, Bengali, Tamil, Kannada, Odia, Punjabi, Thai and most of
  MMS's languages, so such an MMS voice had no input, was never split and always waited for its whole sound; a Ninada
  voice was checked on a single space. Now `NinadaText` / `MmsText.calibration`: the sentence when the voice reads at
  least eight of its characters, else letters of its own vocabulary in words of four (273 voice x sample cases
  checked in the harness).
- **The MMS catalog** is rebuilt from its sources by `tools/vits/mms_catalog.sh` (first eight columns IDENTICAL to the
  shipped file); its new `region` column (1,111 of 1,130) replaces the app's runtime English-name lookup, which broke
  invariant #35. `tools/vits/gen_ninada_tables.py` writes NinadaText's vocabulary table.
- **Proof:** `tools/verify/vits/run.sh` ALL PASS -- Ninada vocabularies at every code point IDENTICAL; 4,365 texts x 12
  languages (59,892 blocks) IDENTICAL to ninada 5.1.2 with our two choices, and the 8,098 blocks its own stream()
  speaks with the same model IDENTICAL to its ids; MMS 43,450 texts over 79 languages IDENTICAL to VitsTokenizer;
  sound: studio hi, fast hi female, studio en female, fast gu, MMS hin and guj split by the app -- whole IDENTICAL to
  onnxruntime on the original model, streamed within 6.7e-5 of the peak, infer within one 16-bit step. Twelve
  negatives FAIL. speakpipe 40,000 vs HEAD 0 differ; prefetch 400,000 / voicenow 3x400,000 0 differ; invert, restore,
  enginefinder (256,966 IDENTICAL), scansched, coldstart pass; check-all ALL PASS (Gradle compile app + androidTest +
  baselineprofile 0/0, lint No issues, minSdk 27 symbols all allowlisted); selftest EVERY CHECK FIRES (66, one new for
  #38). `ktimports` learned enum entries and `IntRange` (a planted unimported type is still caught). Five new
  accessibility cases (Ninada and MMS screens, the three-button hub). On a phone only: real latency and RAM.

## SUPERTONIC IS REMOVED; OMNIVOICE WAS MEASURED ON A CPU BEFORE ANY BUILDING (owner, 2026-11-26)
*"super tonic chahie hi nahin ... latency bahut aati hai super tonic mein ... pura super tonic ka jo humne banaya
tha vah hata do"*, and *"Jo achcha hai vahi dal do"* (OmniVoice, from the research answer the same day).
docs/INVARIANTS.md **#47 RETIRED**, invariants.sh **#38** Piper-only.
- **Removed, whole:** SupertonicEngine/Text/Voices/VoicesActivity, assets/supertonic, its 11 strings, its manifest
  activity, its five accessibility tests, tools/verify/supertonic, and every routing branch (`supertonicChoice`,
  `loadSupertonic`, `supertonicWrapper`, the speak branch's second engine, preload/trim/release). Kept and now
  Piper-only: `InAppPlayer` (Piper's player), `InAppVoices` (`isInApp` = `PiperVoices.ENGINE`), the
  "Download voices" hub (Piper's button; the place a second in-app engine would go).
- **What a phone that had it keeps, handled:** a language still set up on Supertonic (`InAppVoices.
  REMOVED_SUPERTONIC`) is moved by the next scan (every process start scans) to the first voice the scan found for
  it, whatever its Backup TTS switch says, or goes back to not set up when the scan found none
  (`EngineFinder.repointUninstalled`); it never becomes an engine client meanwhile (`buildEngineList`); the
  401 MB model folder `files/supertonic` is deleted as the service starts (`InAppVoices.deleteRemovedFiles`). App
  voices on it fall back as any unusable app voice does (the main voice).
- **OmniVoice (k2-fsa, CC-BY-NC model: not for a paid app) measured, NOT built:** PyTorch 2.8 CPU, this x86, 4
  threads, fp32 (3.27 GB download; Qwen3-0.6B backbone + audio tokenizer), one voice cloned from a 3 s reference
  (`create_voice_clone_prompt`). Non-autoregressive: the whole clip is made before any sound, so these ARE the
  time to first sound. 32 steps (its default): "Settings" 26.9 s, 45-char English 37.9 s, Hindi label 27.0 s,
  47-char Hindi 47.8 s, 22-char Gujarati 32.5 s. 16 steps: 11.6 / 16.6 / 13.5 / 22.8 / 17.7 s. 8 steps (its own
  paper: WER 1.30 -> 2.02): 6.0 / 7.9 / 6.7 / 11.8 / 7.9 s. Peak RSS 4 GB. Supertonic on the same machine was
  0.55-0.64 s, Piper's first sound 63 ms. Classifier-free guidance doubles every step; there is no streaming
  form. So it was not built: the owner's reason for removing Supertonic was latency, and OmniVoice is 10-45x
  slower on the same CPU. The owner's call, asked in the report.

## PIPER STREAMS AS LIBPIPER DOES; EVERY PIPER VOICE, EACH ONCE (owner, 2026-11-25)
*"Gujarati ki bhi voice chahie aur Baki Jo 400 voice ... Complete page ... double double voice is Nahin honi chahie
... sare quality ki"* and *"swiping ke time per ... latency a raha hai ... language change karne ki time per bhi"*.
docs/INVARIANTS.md **#46** (streaming, level, catalog paragraphs).
- **Where the delay was (measured, x86 4 cores, hi_IN-rohan-medium, ORT 1.32.0, a new 1-9 word label each time):**
  the whole model makes a chunk's ENTIRE sound before the first sample plays -- 111 ms per label, 247 ms for a 100-char
  sentence (a phone is slower). Piper's own answer is streaming (piper1-gpl docs/STREAMING.md names screen readers):
  split the model, run the encoder once, the decoder in chunks. Split + streamed: first sound 63 ms (encoder 47 + first
  chunk 15); a 100-char sentence's first sound ~74 ms instead of 247. Memory while speaking +31 MB instead of +167.
- **`PiperSplit.kt` (new):** the cut piper1-gpl's `split_voice_for_streaming.py` makes, done on the phone on the
  model file's own protobuf bytes (that script needs Python's onnx): latent = the input of the Conv reading
  `dec.conv_pre.weight` (Piper's script looks for "conv_pre" in the node NAME and fails on older exports --
  hi_IN-rohan-medium's node is `Conv_5814`); encoder = nodes the latent needs back to the inputs, decoder = nodes the
  sound needs back to the latent and sid; If-subgraph outer reads counted; initializers each part reads; latent named
  `z`; no value_info. Throws on anything unexpected (the voice then reads whole).
- **`PiperEngine`:** a voice is split once (`prepare` after download, at service start for older downloads, or at its
  first load -- on its own thread "EasyVoicePiperSplit", the voice reading whole meanwhile), then CHECKED on the phone
  (`splitVoice`, noise 0: whole model vs split at once vs split in chunks within 1e-3 of the peak) before the whole
  model is deleted; a failed check is remembered (`split.failed`). `streamPiece` = libpiper's
  `synthesize_next_streaming` (first chunk 32, later chunks from the measured decoder speed, at most half the unplayed
  sound, 24..256), with a context of **16** frames each side, not libpiper's 12: a "high" voice's decoder reaches further
  (en_US-lessac-high vs decoding the piece at once: context 12 -> 1.6e-4, 16 -> 4.0e-6; medium/low/x_low exact at 12). Every session sets `session.intra_op.allow_spinning` 0 (spinning made the
  decoder's first chunk wait for the encoder's threads: 43 ms vs 15).
- **Streamed level (`level`):** Piper's Python scales each sentence to its own peak; a stream cannot, and libpiper's
  raw sound differs per voice (rohan ~0.8, kathleen-low ~0.2). A streamed voice is scaled by the loudest raw sample it
  has made (starting from the check's), raised by a louder chunk BEFORE that chunk is scaled: never clips.
- **Language changes:** up to THREE split voices stay loaded (two whole; SIX and three since 2026-12-02, section at the top): split voices need far less on top while
  speaking, so Hindi, Gujarati and English on Piper move between each other without loading; the service preloads
  three.
- **Catalog (`PiperVoices`):** rhasspy's voices.json (183, 176 speakable), then the voices only
  IhorShevchuk/piper1-voices-fp16-quantized's voices.json has (26: Dii/Miro in 8 languages, Polish x4, Turkish x2,
  Persian, English), then four single voices pinned to a commit (gu_IN-nita, gu_IN-arjun, or_IN-ananya,
  tl_PH-filipino; SHA-256 / git blob hash) -- each key once, the first source's. 206 voices. Filipino joins "fil"
  (IsoCodes tl -> fil). A voice of several speakers is one variant per speaker in Voice setup (`<key>#<id>`, the sid
  given; Marathi 9, Bengali 16, Nepali 18, vctk 109, libritts 904 ...); the Piper page has a Speaker dropdown and
  plays that speaker's own sample. The rest of Hugging Face's "piper" repositories (1000+) are robot-arm policies,
  LLMs named PIPer, mirrors and conversions of these same voices, and training checkpoints -- not listed.
- **Proof:** `tools/verify/piper/run.sh` (Piper 1.8.0's own split as the reference, scratch venv), ALL PASS: ids
  24,355 pieces over all 206 voices, 0 differ (Piper's own sentences 15,455); sound hi rohan 4,603,904 and en
  kathleen 2,941,440 samples identical; `level` 5 checks (start peak, louder chunk raises before scaling, quieter
  after louder keeps the scale, no peak, silence) sample for sample. Section 3, seven voices split by the app's code
  (rohan, kathleen, vivos x_low, mr google, lessac high, de dii fp16, gu arjun; 180-395 ms each): latent and decoder
  sound vs Piper's own split differ by 0; streamed vs the whole model at most 3.7e-6 / 3.4e-7 / 2.0e-6 / 1.5e-6 /
  1.3e-5 / 1.2e-4 (fp16) / 5.4e-6; every text's first chunk 8,192 samples. `EV_NEG=nolevel|nocontext` FAIL.
  speakpipe 40,000 vs HEAD 0 differ, 0 hangs, silences identical. Same day: AGP 9.5.2 -> 9.5.3 (lint's
  AndroidGradlePluginVersion is an error under warningsAsErrors; 9.5.3's VersionCheckPlugin still wants Gradle 9.6.0,
  read in its jar; ours 9.9.2). check-all ALL PASS (Gradle compile 0/0, lint No issues, minSdk 27 symbols all
  allowlisted), selftest EVERY CHECK FIRES (64). On a phone only: the real first-sound time and memory.

## THE INBUILT PIPER VOICES ARE BUILT: DOWNLOADED IN THE APP, SPOKEN BY THE APP (owner, 2026-11-25, latest)
*"inbuild hi Rakhna Hai ... more option ke andar Jo download Piper voices ... language ... voice ... quality ...
preview button aur download button ... Koi compiler app Kuchh Bhi Nahin ... internet ki permission ... jo kuchh
jaruri ho vah sari chijen kar dena"*. Option A (inside Easy Voice), on the owner's word; the companion app was NOT
built. docs/INVARIANTS.md **#46**, invariants.sh **#38**.
- **Screen:** More options -> "Download Piper voices" (`PiperVoicesActivity`): Language, Voice and Quality dropdowns
  (LabeledDropdown; a quality shows its size), Preview (MediaPlayer streams rhasspy's `samples/speaker_0.mp3`,
  USAGE_MEDIA) and Download / Cancel download / Delete; the status line is a polite live region in 10 % steps
  (NumberFormat percent). Every voice the catalog has is listed, non-commercial ones included (the owner has not
  said otherwise). Not offered: he, ja, lt x2, th, zh_CN chaowen/xiao_ya (other phonemizers); a download checks the
  config's phoneme_type first. **No Gujarati voice exists in Piper.**
- **Files:** `PiperVoices.kt` (catalog `voices.json`, cached in files/piper; downloads in a process-wide scope with
  size + MD5 checked, `voice.json` written LAST as the installed marker; URL paths percent-encoded -- "tugão";
  `rows()` = one ScanVoice per language+country, `ENGINE = "com.sachinbaria.easyvoice.piper"`, engine name "Piper",
  Norwegian voices as nb), `PiperEngine.kt` (PiperNative JNI; eSpeak data unpacked from the asset once per
  version; ONNX Runtime 1.32.0, telemetry off, no arena/memory pattern (a Ninada decoder keeps its arena while it
  speaks, since 2026-12-02), <= 4 intra-op threads, two voices kept;
  threads "EasyVoicePiper" synthesis and "EasyVoicePiperPlay" playback), `piper_bridge.c` + the CMake section
  (libeasyvoicepiper.so, eSpeak NG at Piper's own pinned commit, built from an explicit source list),
  `tools/ci/espeak.sh` (CI's three jobs and bootstrap: sources + the reproducible data zip, 9.6 MB, gitignored),
  `assets/piper/test_sentences.tsv` (Piper's own first test sentence per language; Test falls back to the built-in
  engine's sample for a language Piper has none for, e.g. Marathi).
- **Routing:** a downloaded voice is a voice row; a language set up on it loads through `loadVoice` -> `loadPiper`
  (`piperChoice`, `engineIndex = -1`, the model preloaded), `speakChunk` hands it to PiperEngine with the same id,
  listener, commit, rate (length_scale / rate), pitch (PlaybackParams) and volume; the next chunk's language loads
  meanwhile; `onStop` stops it by ORDER (instance serial + generation); a failure goes through the listener's
  handOver like an engine's. Piper counts in Invert TTS (a backup when a voice is on the phone; "gone for good" =
  no voice left; a synthesis failure is not lasting), App voice configuration, the saved scan's restore and every
  scan. **Never a TextToSpeech client for it** (buildEngineList, recover, scan memory): see #46 for why.
- **One chunk, one piece (owner, same day, later: *"hamara Easy Voice break kar raha tha vah theek tha ... voice ke
  liye tukra wala logic nahin sahi hai"*).** A chunk's sentences are NOT read one by one (Piper's own synthesize
  does): their ids are joined and the model reads them at once, in exactly the form Piper's training gives a text of
  several sentences (piper1-gpl train/vits/dataset.py: the chain of each sentence's phonemes_to_ids). Measured
  (hi rohan, x86): sentence by sentence added ~0.5 s of the model's own silence at every sentence end (160 Hindi
  characters: 16.7 s of speech vs 12.9 s joined). Up to `MAX_IDS` = 300 per reading, because one reading's wait
  before the first word and its memory grow with its length (joined: 160 chars 0.60 s / +245 MB, 470 chars
  1.97 s / +665 MB, 800 chars 5.05 s / +943 MB); a longer chunk is read in pieces at sentence ends, each made while
  the one before plays. A sentence is cut only when it ALONE passes `MAX_SENTENCE_IDS` = 600 (no sentence end:
  Piper would read it at once whatever its length), at its last , ; : or space. Labels, notifications and short
  messages are one piece.
- **Its own player, and why:** Piper is no other app, so its sound plays on our AudioTrack (the request's
  attributes as AOSP builds them; our two audio switches applied), and the chunk's end is the track's marker at its
  last frame -- an event, no clock. A chunk shorter than the buffer is padded with silence (AudioFlinger's start
  threshold). This is NOT the 2026-10-14 player the owner rejected: that one played every engine's audio; this
  plays only Piper's, which nothing else can play.
- **Permissions now:** INTERNET (only the download screen: the list, previews, voice files; the speaking path never
  touches the network). ONNX Runtime's ACCESS_NETWORK_STATE and its TelemetryInitializer provider are removed.
- **Costs, stated:** GPL-3.0 (eSpeak NG) now covers Easy Voice, while About still says proprietary -- the owner's
  call; no licence UI (owner, 2026-09-23). ONNX Runtime's .so is ~36 MB arm64 / ~26 MB v7a, stored uncompressed.
  A loaded voice is ~90 MB of RAM (up to ~210 MB while synthesizing a long paragraph) in the process TalkBack
  depends on; released at TRIM_MEMORY_RUNNING_CRITICAL / COMPLETE. Arabic reads without Piper's diacritizer;
  `[[ phonemes ]]` blocks are not taken (a screen reader's text is text).
- **Proof:** `tools/verify/piper/run.sh`: the app's own phonemize/ids/pieces/infer (lifted) on the app's bridge
  and data vs piper-tts 1.8.0 itself (its EspeakPhonemizer, phonemes_to_ids, phoneme_ids_to_audio and scaling; the
  joining rule written out on its own in ref.py) -- 20,747 pieces over all 176 offered voices IDENTICAL (Piper's own
  sentences: 13,205; more pieces only where one sentence passes 600 ids), the sound of hi rohan medium and en
  kathleen low (noise 0) IDENTICAL to the sample (7,545,344 samples); `EV_NEG=noflag|nonfd|nopad|nocluster|nojoin`
  all FAIL (nojoin 21,706). speakpipe 200,000 vs HEAD 0 differ, 0 hangs, silences identical; prefetch,
  voicenow, restore, invert, coldstart, scansched, enginefinder, scanmerge, scanmemory, voicerows, voicelist,
  uilists, enginetest, langview, rebuild, persist, settingsread pass (Piper stand-ins added where they lift code);
  check-all ALL PASS (Gradle compile 0/0, lint No issues), selftest EVERY CHECK FIRES. On a phone only: real
  latency, memory and the marker on the owner's device.

## `googleEngineIndex` STAYS; IT IS NOT THE AFTER-UPDATE CAUSE (owner, 2026-11-25)
*"Google engine index hatana Nahin Hai ... index ka Kuchh aapko karna padega matlab working Mod per"*. **Do NOT
remove it.** Written once (`EasyVoiceTtsService.kt`, the init listener: `wantedPkg == EngineFinder.builtInEngine`),
read nowhere. **AutoTTS never reads its own either**, proven in the dex (dexdump -d of both APKs):
`AutoTtsService.e:I` has 2 `iput` (the `= -1` and the synthetic setter after `"com.google.android.tts"` comes up)
and **0 `iget`** in 5.7.7.18 AND 5.7.7.26. So it never helped Google after an update in AutoTTS; giving it a job now
would be a guess. The after-update fix is the 2026-11-25 recall order (section below); re-checked in code: the
first wave's `startEngineClient` calls `bindEngineKeepAlive` (a synchronous `bindService`) inside onCreate, before
onStartCommand's `EXTRA_RECALL` recall. If Google is still silent after updating to a build with that fix, the next
step is the owner's log (logging on, update, read Hindi), not a change on theory.

## EVERY LIBRARY THE CODE CALLS IS DECLARED; THE EMPTY -ktx SHELLS ARE GONE; JNI AND NNAPI ANSWERED (owner, 2026-11-25)
*"Aur Bhi Kuchh dependency Agar Rah Gai ho ... background ke liye ground ke liye ... Hath se likh diya Ho Jo ki
dependency ke through ho sakta ho"*. Before it, two research questions, both answered NO (nothing to adopt):
- **JNI glue:** Android has no replacement for JNI -- Java's FFM (`java.lang.foreign`) has 0 classes in the 37.2
  SDK jar. NDK 30's libnativehelper.so exports only JNI_CreateJavaVM/JNI_GetCreatedJavaVMs/JNI_GetDefaultJavaVMInitArgs
  and AFileDescriptor_*; AOSP's header-only helpers are Soong-only (Android.bp), not NDK/Maven, and worse for us
  (`toStringArray` = NewStringUTF, cuts at U+0000; `jniRegisterNativeMethods` ABORTS the process on one failure;
  `ScopedUtfChars` throws NPE on null and allocates). fbjni 0.8.1 (the only Gradle/Prefab one): prefab
  "stl": "c++_shared", 26 `throw` + 2 typeid/dynamic_cast in its headers, libfbjni.so 179,104 + libc++_shared.so
  1,253,544 bytes arm64, + soloader nativeloader. jni-bind: C++->Java direction, C++20, NewStringUTF. JNA: libffi
  per call, 176,520/126,496-byte .so + 223 KB classes. ART's @FastNative/@CriticalNative (public since API 34,
  api-versions.xml): Critical takes primitives only; Fast blocks GC and its own javadoc forbids "usually-fast, but
  generally unbounded" methods; gain ~80 ns/call (115 -> 35 ns, Google's table). Our glue: 9 helpers, 168 lines.
- **NNAPI:** not needed. It runs neural-network models and the app has none (CLD2 is "a Naive Bayesian classifier"
  over quadgram tables, its README); deprecated in Android 15 (69 functions `__NNAPI_DEPRECATED_IN(35)` in NDK 30's
  NeuralNetworks.h, "Users should migrate to TFlite"; developer.android.com: "NNAPI is deprecated").
- **Versions, all re-checked against maven-metadata / services.gradle.org / repository2-3.xml: every one current**
  (AGP 9.5.2, Kotlin 2.4.21, Gradle 9.9.2, NDK 30.0.16248370, CMake 4.1.2, build-tools 37.0.0, platform 37.2,
  cmdline-tools 23.0, BOM 2026.11.01, every library and constraint).
- **Used but undeclared, found by measurement:** every class the compiled release app references (constant pools)
  AND every name its sources import, mapped to the artifact holding it on the resolved classpath (a local init
  script dumped coordinates; not committed). Declared now: `activity` (ComponentActivity, enableEdgeToEdge, result
  API), `annotation` (@RequiresApi; 1.10.0 -> **1.11.0**, latest), `datastore-core` + `datastore-preferences-core`,
  `window-core` (was a constraint), `kotlinx-coroutines-core`, and through the BOM Compose `runtime`,
  `runtime-saveable`, `foundation-layout`, `ui-text`, `ui-unit`. Not declared, on purpose: ui-geometry (bytecode
  only, from inlined bodies), runtime-annotation and ui-util (package-level false matches: the `androidx.compose.ui.R`
  resource class), org.jetbrains:annotations (compiler-emitted), jspecify (a type annotation copied into metadata).
- **core-ktx and lifecycle-runtime-ktx were EMPTY shells**: core-ktx 1.19.1 = 0 classes, its POM depends only on
  core 1.19.1; lifecycle-runtime-ktx-android 2.11.1 = 0 classes. Now `androidx.core:core` and
  `androidx.lifecycle:lifecycle-common` (Lifecycle, LifecycleOwner, DefaultLifecycleObserver; nothing calls
  lifecycle-runtime itself). **Trap found and closed:** activity/activity-compose 1.13.0 ask for core-ktx **1.18.0,
  which still HAS code (135 classes)**, so without our declaration the debug COMPILE classpath took 1.18.0 (runtime
  stayed 1.19.1) = two copies of the extensions at compile time. `core-ktx` is now a CONSTRAINT (1.19.1).
- **Proof:** resolved releaseRuntimeClasspath (78) and debugCompileClasspath (62) before vs after: identical except
  annotation-jvm 1.10.0 -> 1.11.0. Gradle compile app + androidTest + baselineprofile 0/0, lint No issues, check-all
  ALL PASS (minSdk classpath regenerated, 27 symbols all allowlisted). androidTest and baselineprofile dependencies
  were NOT touched (the test graph is the one that took four red builds once).
- **Code:** PhoneSpeakerRoute (new since 2026-11-21) was the one place calling `getSystemService(X::class.java)`;
  it is `getSystemService<AudioManager>()` (androidx.core) like every other service lookup. Nothing else new since
  2026-11-20 does by hand what a library does (logger join = stdlib copyTo; device-type list and the empty player
  have no library form; earlier sweeps' "checked and left" lists stand).
- **Background/foreground: nothing missing.** Foreground service = ServiceCompat + NotificationCompat(+Channel/
  Manager)Compat, process state = lifecycle-process, receivers = ContextCompat.registerReceiver, work =
  coroutines; WorkManager has no job here (event-driven by design) and lifecycle-service stays rejected (2026-11-19).

## AFTER AN UPDATE GOOGLE TTS READ NOTHING: THE RECALL CAME BEFORE OUR OWN BINDING (owner, 2026-11-25)
*"jaise hi application ko update kiya ... us TTS se koi language read nahin kari"* (and NOT "skip the refused part,
speak the next" -- the owner rejected that as the bug: *"yah bag nahin hai"*). docs/INVARIANTS.md **#45**.
- **The log:** Google `setLanguage(hi_IN) = -2 again -- kept` on every Hindi chunk; every speak accepted; NO callback
  from Google ever (no onStart/onDone/onError, no onStop after our stop); one utterance waited 11 s. The same pattern
  as 2026-09-23 (force stop) and 2026-11-11 (RAM clear fixes it): Google itself stuck until its process dies.
- **Read in the sources:** TalkBack fails over to Google during the install and reads the installer with it; our
  recall (notifyChange TTS_DEFAULT_SYNTH) -> `FailoverTextToSpeech.updateDefaultEngine -> setTtsEngine`, whose first
  act is `attemptTtsShutdown(tts)` -- Google's client shut at once; AOSP ActiveServices brings an unbound, unstarted
  service down. `afterAppUpdated` recalled BEFORE starting our service and `MainActivity` recalled on every open, so
  Google's service lost its only client mid-sentence, was destroyed, and our bind re-created it in the same process.
- **Fix:** `recallWhenBound(ctx, why)` starts the service with `EXTRA_RECALL`; `onStartCommand` (always after onCreate,
  whose `initAllEngines` has already called `bindService` on every used engine) makes the recall. Only the service
  recalls, on itself (`recallScreenReader(this, ...)`). invariants **#37** + three selftest negatives.
- **Logs:** switching logging on writes "Logging on: Easy Voice <name> build <code>, Android <r> (API <n>)" and one line
  per engine (state, refusal, `refusedWhy` = the engine's own answers when it first refused); every "again -- kept"
  carries `refusedWhy`; the prefetch line says "-- but the engine refused this language".
- **What only a device shows:** that Google stays healthy now; and if it ever refuses again, the new log lines name why.
  The workaround meanwhile: force-stop "Speech Services by Google" (or clear Recents). killBackgroundProcesses cannot
  do it for us: since Android 14 it affects only the caller's own processes (all apps).

## "SCREEN READER VOICE ON THE PHONE": MEDIA ON BLUETOOTH, SPEECH FROM THE PHONE (owner, 2026-11-21)
*"phone per apna screen reader ki awaaz aana aur media volume jo hai vah bluetooth speaker per aana bus Yahi kam hai"*,
*"yah ek alag feature hai ... aur kisi ke sath yah link Mat Karna"*. The owner's idea was setSpeakerphoneOn.
docs/INVARIANTS.md **#44**.
- **Read in AOSP first** (Engine.cpp, AudioPolicyManager.cpp, AudioDeviceBroker.java at main and the 12-16 tags,
  AudioAttributes.java, TextToSpeechService.java): accessibility audio takes the media device (same case in
  Engine.cpp); a strategy's device is a system API (MODIFY_AUDIO_ROUTING); the TTS "beacon" stream
  (setLegacyStreamType(STREAM_TTS) gives FLAG_BEACON, routed to the speaker only) CANNOT START while any other
  output plays and is muted meanwhile; sonification plays on both; a TTS request names no device. **The one route
  an app has:** from Android 13 `updateCommunicationRoute` sets the communication device (setCommunicationDevice;
  setSpeakerphoneOn calls it from 12) as the preferred device of the ACCESSIBILITY strategy too. With no call it
  counts on 13 as asked; from 14 only while this app's own uid plays or records (CommunicationRouteClient.isActive),
  and 6 s after (CHECK_CLIENT_STATE_DELAY_MS). No permission (setCommunicationDevice checks none).
- **`PhoneSpeakerRoute`** (new file), its own switch on the Advanced tab (`phone_speaker`, key
  `speech_on_phone_speaker`, static `phoneSpeakerFlag`, default OFF, drawn only from Android 13), tied to no other
  setting: while ON and a Bluetooth media output (A2DP, LE audio) is connected (AudioDeviceCallback), the built-in
  speaker is asked for; otherwise cleared (wired headphones, a hearing aid, no Bluetooth: Android as always). From
  Android 14 an EMPTY player (see the next bullet) is started for as long as the request stands and released with
  it. Service onCreate asks again (Android drops the request with the process).
- **2026-11-24, later, owner: no silent sound at all, and no delay** (*"lagatar awaaz bahane na pade aur yah kam
  bhi karne Lag Jaaye ... Kuchh To Tod Hoga"*, then *"Thodi Si latency bhi nahin"*). The looped silent track is GONE.
  Read in AOSP main: "plays" is only Android's bookkeeping -- `AudioPlaybackConfiguration.isActive()` = state
  STARTED and not muted by client volume / volume shaper / PLAY_AUDIO op; the state comes from the app's `play()`
  (AudioTrack.startImpl -> baseStart), nobody checks a sample flows. Threads.cpp prepareTracks_l: a started stream
  track given no data is dropped from the mixer after kMaxTrackRetries (50) cycles ("BUFFER TIMEOUT"), stopOutput,
  output standby; the app's player stays STARTED. So `startKeeper` starts a MODE_STREAM accessibility AudioTrack
  (preferred device = the built-in speaker, so it never wakes Bluetooth) and NEVER writes to it or sets its volume
  (volume 0 = MUTED_BY_CLIENT_VOLUME = not counted). It starts BEFORE setCommunicationDevice, so the request counts
  the moment it arrives; our code waits for nothing. Backtalk (open source TalkBack fork, read 2026-11-24) does the
  same route with a looped zero-sample track; this is the no-sample form. Stated: it rests on a gap in Android's
  bookkeeping (a later Android or a maker's audio code may close it) -- only the owner's phone proves it. invariants
  **#36** (no write / volume / loop, stream mode, player before request, only the switch and onCreate call it; four
  selftest negatives).
- **2026-11-24, owner:** *"yah 6 second wala ... problem ... Kahin per bhi call mat karo ... bahut Sare simple
  Rakho"*. The track first played only while a text was spoken (`speechStarted`/`speechEnded` in onSynthesizeText),
  so after 6 s of quiet the request lapsed and the next text began on Bluetooth until the route came back -- the
  delay heard after a pause and after turning Bluetooth off and on. Both calls are GONE: nothing on the speaking
  path calls the feature; only the switch and the service's onCreate do. (The cost stated then -- the audio path
  awake while the switch is on -- went with the silent track: the empty player leaves the mixer within a second.)
  AudioService.getActiveStreamType (android14-release) has no accessibility branch, so the volume keys stay on media.
  Same day: AGP 9.5.1 -> 9.5.2 (lint's AndroidGradlePluginVersion is an error under warningsAsErrors). check-all
  ALL PASS (Gradle 9.9.2 compile 0/0, lint No issues, minSdk allowlisted).
- **Stated, for the owner's test:** only accessibility-type audio moves (TalkBack sends that type); during a call
  Android uses the calling app's route, not this one; a maker's own audio system may differ.
- **Proof:** persist 12,000 IDENTICAL with the key written exactly where the other flags are (a wrong value: 4
  DIFF, caught); settingsread pass; speakpipe 20,000 0 differ; check-all ALL PASS (compile 0/0, lint No issues,
  minSdk all allowlisted); selftest EVERY CHECK FIRES. The route itself is Android's: only a phone shows it.

## THE BUG HUNT'S SURE BUGS FIXED; BUG 6 IS EXPECTED, NOT A BUG (owner, 2026-11-21)
*"application update hone ke time per Kuchh TTS fail ho Jaate Hain ... pahle Puri list nikaalo"* (the list given
to the owner, 33 items), then *"Jo completely aapko pata hai ki yah bag hai usko hi fix karo"*, and
*"yah bag six Nahin Hai yah To Matlab expected behaviour hai"*: **a failed chunk with Invert TTS off ending the rest
of the utterance (handOver / retryOnDeath) is EXPECTED. Do not "fix" it.** docs/INVARIANTS.md **#43**.
- **1 Easy Voice updated -> TalkBack comes back.** Read in AOSP main: the install freezes the package
  (PackageFreezer -> killApplication -> forceStopPackageLocked; no restart), TalkBack's FailoverTextToSpeech moves to
  Google after 3 failed speaks and stays. NEW `AppUpdatedReceiver` (manifest, not exported,
  `ACTION_MY_PACKAGE_REPLACED`, which BroadcastHelper sends to this package alone with a temporary allowlist) ->
  `EasyVoiceTtsService.afterAppUpdated`: when Easy Voice is the default engine, `recallScreenReader` + start the
  service (ACTION_KEEP_STARTED). The startup walk's end recalls too ("its engines are ready"). No new permission.
- **2 A refusal ends with a success** (`EngineWrapper.loadSucceeded`, `refusedIso3`): every setLanguage/setVoice
  success of the refused language (any spelling, by ISO3) clears refusedLocale/refusedLasting; another language's
  success leaves it (the marshal stays off mixed text). Stale, it skipped the probe (a dead client "kept") and
  reused "lasting" (Invert TTS moved the language for good).
- **5 Every chunk reads with its own language's sliders**: `firstChunkParamLang` gone (Dual took the request's
  language, Auto with spans the LAST chunk's); the Test chunk (bypassed) is its own language in every mode.
- **18** Voice setup's "*Disabled" sets the entry to `Disable` + localeOf(iso3) in memory (as the file says).
  **19** Select all / Clear all change only the rows on screen. **9** a language picked in Mode settings is ticked at
  once (`tickPicked`). **10** Languages, Voice setup and Mode settings push the detector's sets on onPause.
  **20** "Logs cleared" Toast. **21** Share logs joins .3/.2/.1/current (oldest first, under the logger's monitor,
  off the main thread); Clear logs removes the rotated files and the joined copy. **22** a second Test while the
  engine's sample is on its way waits for it. **23** `variantsFor`: the saved variant, then ALL the others sorted (the
  sort stopped one short; a saved variant the voice lacks hid its last one). **25** CheckVoiceData answers from the
  file when nothing is loaded (`LangStore.parseLanguages`, `availableLanguagesOrStored`; loadLanguages = replaceAll
  of it).
- **27/28** `EngineWrapper.release()` (client shutdown, then stopExec.shutdown(): its prestarted CORE thread never
  ended) in onDestroy and initAllEngines; stop() skips / shutdown() runs inline after it. `pendingClients`: a client
  whose init has not come is shut down in onDestroy; a late init on a destroyed service releases its client and
  starts nothing (startEngineClient, initFinished, both listeners guarded). **30** loadAllSettings loads the
  languages, mode and built-in engine BEFORE buildEngineList (the phone language's engine first was dead in a fresh
  process).
- **Left on purpose** (not sure, or design): 3, 4, 6 (expected), 7, 8, 11-17, 24, 26 (the owner's guide is out of
  date: tabs, "checkbox", Dual, App voice configuration, Invert TTS -- the owner's file), 29, 31-33.
- **Proof:** speakpipe 200,000 vs HEAD 0 differ, 0 hangs, silences identical (old side handed its own first-chunk
  language; `EV_NEG=firstparam` FAILS); restore S17/S18 new (pending, late init on a dead service, walk-end recall),
  `lateinit|nopending|norecall` FAIL; invert S27-S30 new, `nosucceed|anysucceed|noiso3` FAIL; logger 60/60 IDENTICAL
  with 334 joined shares checked, `onlycurrent|keeprotated` FAIL; prefetch 400,000 / voicenow 3x400,000 0 differ;
  coldstart, scansched, settingsread, langstore, persist, voicerows, uilists, langview, rebuild, enginetest pass;
  check-all ALL PASS (compile 0/0, lint No issues); selftest EVERY CHECK FIRES.

## PLATFORM CLASSES WHERE OUR CODE STOOD: SEARCH, NAMES, LISTS, CASE, TIES, JOINED TEXT (owner, 2026-11-20)
*"Collator se aapane kuchh fix kiya tha ... aur bhi aise import classes Honge ... pahle Mujhe Batao"*, then *"Sabhi item
kar do completely ... aur bhi kuchh hoga vah bhi"*. docs/INVARIANTS.md **#42**, invariants.sh **#35**. Every item
measured on ICU4J 79.1 (the library behind android.icu) against what it replaced; nothing old kept beside it.
- **Search = `NameSearch`** (NEW file; Languages screen + Add app list, `rememberNameMatch`): each LETTER's primary
  collation weights from the phone language's `android.icu` RuleBasedCollator, query weights looked for in the
  label's. **ICU's StringSearch was tried and measured OUT**: grapheme-cluster matching hid a Hindi/Tamil/Thai/Burmese
  name while its first joined letter was typed ("फ़" did not find "फ़्रेंच"): 2,302 of 379,874 typed word starts not
  found. Whole-text weights lost 1,684 (contractions). Letter by letter: 0 not found, 0 of 14,256,000 old matches
  lost, 4,868 new (accents etc.). `tools/verify/namesearch` (NEW; `EV_NEG=tertiary|whole|stringsearch|old` FAIL).
- **Names = `LangStore.languageName/countryName`**: `LocaleDisplayNames` + `CAPITALIZATION_FOR_UI_LIST_OR_MENU`, kept in
  the names table per phone language, after libcore's own non-name answers (libcore read: getDisplayLanguage ->
  LocaleNative -> ICU on BCP 47 tags; "" / the code itself for what BCP 47 cannot hold). 906 phone languages x 305
  codes: 239,084 identical, 37,246 capitals only (fr "anglais" -> "Anglais"; cs da es fi fr hr it kgp pt ru sk sv
  uk yrl), 0 otherwise; countries 231,030 identical. The language subtag alone is named (`no_NO_NY` = "Norwegian",
  row "nor" -- rebuild found it). VoiceRows' country and the region heading use countryName. `tools/verify/langnames`
  (NEW; `EV_NEG=nocontext|nocheck` FAIL).
- **ListFormatter** (Android 8+, `@RequiresApi` method, commas below; minsdk allowlist): an app's languages in App
  voice configuration, names from `appLanguageName` (the label's " (" no longer parsed off).
- **`String.CASE_INSENSITIVE_ORDER`** (TreeMap, `EngineFinder.rowKeyOrder`) replaced yesterday's hand-written
  `caseKey` in the scan merge and `knownVoice` (libcore read: equal exactly where equalsIgnoreCase is). scanmerge
  5,026 scans / knownvoice 600,000 asks IDENTICAL vs **6f96d7c** (their default ref now: HEAD had moved past the
  walk), with libcore's comparator transcribed in the harness; negatives updated and FAIL.
- **Voice rows of one weight**: `java.text.Collator` keys on the whole engine name; `abbreviateEngineName` deleted.
  uilists checks the order against the rule written out (45,000 cases; 1,672 tie orders moved vs f62feee) and the
  search as a superset of the old (163 more found); `--negative` FAILS.
- **Joined text**: six whole slider-button strings (`slider_decrease_speed` ...; the lowered-label format strings
  gone) and `name_and_detail` ("%1$s, %2$s": a voice's country, a Configuration row's engine, a dropdown's choice).
  `availableLanguagesFor(pkg, iso3Only)` -> `availableLanguages()` (every caller passed null, true).
- **Harnesses moved with it**: rebuild/langview/uilists take ICU4J; rebuild names both sides with the JDK (it tests
  rows; its ISO3 is the JDK's, and ICU names "jw" Javanese where the JDK's ISO3 of jw throws); langview names both
  sides with the tree's naming; their negatives (nolocale, noview) still FAIL.
- **Checked and kept** (reasons in INVARIANTS #42): BreakIterator, generated Unicode tables, ISO tables, speaking-path
  threads, log rotation, the stored `Locale.toString()` form, the dropdown label's colon trim.
- **Proof, the rest:** persist 12,000 IDENTICAL; langstore 9,200,000 IDENTICAL; enginefinder 256,966 IDENTICAL;
  voicerows, scansched, scanmemory, restore, enginetest, sortkeys pass; voicenow 3x400,000 0 differ vs HEAD (its gen
  now drops the OLD placeholder too when the ref carries ParsedVoices). `ktimports.py` strips char literals (it read
  `'A'..'Z'` as the names A and Z; a real unimported name still reported). check-all ALL PASS (Gradle 9.9.2 compile
  0/0, lint No issues, minSdk 17 symbols all allowlisted incl. ListFormatter/O); selftest EVERY CHECK FIRES (55).

## VOICE SETUP'S ROWS ARE WRITTEN BY VOICE SETUP ALONE; persistAll READS NOTHING (owner, 2026-11-20)
*"prasist all yah Baki Kyon Rakha"* -- why persistAll's read was left after the eleven fixes. docs/INVARIANTS.md
**#41**, invariants.sh **#34** (and **#17** now covers Voice setup's save).
- **The answer:** persistAll's ONLY read was `putVoiceRows`'s question (is the language open on Voice setup already
  configured on disk -> the first-use default). Looking at it found an older bug: `currentVoiceRows` (that
  language's rows) stays in memory after Voice setup is gone and persistAll wrote them on EVERY call -- leaving the
  main screen, Languages, Mode settings, the scan's publish. So a **Delete configuration** made after visiting the
  language came back at the next start, and after a pick an **Invert TTS** or **scan** move was put back.
- **Now:** `persistAll` = everything but those rows, no read; `persistVoiceSetup` (Voice setup's onPause and
  Previous/Next only) = the same write + the rows, reading the stored copy only when no voice was picked;
  VoiceSetupActivity drops rows of an earlier visit before its first frame. `persistVoiceRows` (no app caller) gone.
- **Proof:** persist harness (gen.py lifts the names each side has): `persistAll` vs the old one with no rows and
  `persistVoiceSetup` vs the old `persistAll` -- 12,000 cases IDENTICAL against 7d8649e and eb83158; NEW history
  "after a visit" (leave Voice setup, change the key elsewhere, leave another screen): 2,000 histories, change
  undone old **1,486**, new **0**; persistAll's reads 0. Negatives (rows written again / read again) FAIL.
  check-all ALL PASS (Gradle 9.9.2 compile 0/0, lint No issues); selftest EVERY CHECK FIRES (53).

## ELEVEN DOUBLE WORKS REMOVED: THE SCAN MERGES THROUGH A MAP, ISO3 FROM A CACHE, THE CORE KEEPS ITS SETTINGS (owner, 2026-11-20)
*"Puri application ke andar Har hisson Mein ... double triple ... directly bahut fast ho sakti hai ... raim mein a sakti
hai ... Puri list"*, then *"Sabhi item kar do ... completely"*. docs/INVARIANTS.md **#40**, invariants.sh **#33**.
- **1 The scan's voice merge** (`EngineFinder.mergeVoice`, main thread): a map keyed `(pkg, caseKey(iso3), caseKey(country))`
  instead of walking every row per voice (normalizeLocale = 2 ICU calls + a Locale per row) and walking again after adding.
  `addVoiceToMatchingEntry`/`normalizeLocale` gone. Google-sized engine (431 voices, 75 languages): ICU 33,039 -> 150,
  Locales 15,798 -> 0. `caseKey` = lower-of-upper per char, String.equalsIgnoreCase's own key.
- **2** the saved scan's JSON (~49 KB / 550 voices, 0.32 ms warm desktop) is built, compared and written on LangStore's
  write queue (`saveScanMemory(ctx) { build }`); main takes only the snapshot.
- **3+4 `IsoCodes.cachedIso3Language/cachedIso3Country`** (LruCache 1024 by Locale value; a throw is remembered and thrown
  again): every `isO3Language/isO3Country` on the speaking path and in the scan goes through it. AOSP read: libcore
  Locale.java 2071/2106 call `ICU.getISO3Language/Country`, both `native` (ICU.java 692/694); a three-letter code is
  returned without them. The one-time tables (IsoCodes' maps, iso3OfCodeUncached, LangStore.twoLetterOf, VoiceRows'
  country map) still call the getters -- invariants #33 allowlists exactly those.
- **5+6 The core keeps the segmenter's settings**: NEW JNI `setReadingSettings(String[7], int[10])` (an immutable snapshot
  like HintState), `processDirect(text)` only. `tellCoreReading` (data-class key incl. the phone's Locale; neutralType worked
  out there) tells the core only on change; `fallbacksFor` normalizes the mix fallbacks and `iso3OfCode(autoLang)` only on
  change. RegisterNatives table updated. Harnesses: NEW `tools/verify/evdirect.h` (old-style call = set + process) used by
  allscripts/autottslog/devanagari/oldnew; corebytes calls either shape (weak `setReadingSettings`), gains `EV_NEG=reading`
  and `EV_LINES`; latency times the settings apart; pgo driver + fakejni (int arrays) tell the core on change; the
  registernatives stand-in has the new signatures. **PGO profile regenerated.**
- **7** `ParsedVoices`: the stored voice list keeps its first entry per engine+locale and per engine (loadVoiceImpl walked
  it on every non-"Do nothing!" load = every *Default utterance); loadVoiceDedicated reads `LangStore.entriesOnEngine`.
- **8** `knownVoice`: a per-engine `caseKey(name) -> Voice` map per scan result, one Voice object per voice (was a walk
  of ~470 + a new Voice per switch).
- **9** `applyAppLanguages` returns at once for the same app set (kept as the same object) over the same main sets;
  the stand-in key is built only where used. Each app language is still decided per utterance (engine state has no event).
- **10 One settings snapshot per load**: service start 8 runBlocking reads -> 1 (`loadAllSettings(settings)`,
  `buildEngineList/loadVoiceList/loadLanguages(settings)`, `ensureLoaded(ctx, given)`), ensureLoaded 4 -> 1, VoiceRows 2 -> 1,
  scan publish 1 + 2 per unread engine -> 1 (persistAll still reads after repoint's write).
- **11 Engine discovery: one query (MATCH_ALL)**, after reading AOSP 7.0/10/main: the service filter never reads MATCH_ALL or
  GET_META_DATA. enginefinder's fake made AOSP-faithful (it listed engines per flag independently).
- **Proof:** NEW scanmerge (5,026 scans / 568,189 voices / 103,842 rows IDENTICAL; `nocountry|nofold|newrow|noname` FAIL),
  NEW isocache (400,000 answers / 4 threads IDENTICAL; `nothrow|langkey` FAIL), NEW knownvoice (600,000 asks IDENTICAL;
  `exact|lastwins|stale` FAIL); voicelist 14,484,980 IDENTICAL (`lastwins` FAILS); langstore 9,200,000 IDENTICAL + per-app
  16,573 rebuilds skipped (`appmemo` FAILS); corebytes HEAD vs tree 1,035,840 cases 0 differ (`reading` FAILS);
  enginefinder 256,966 IDENTICAL (queries 622,404 -> 159,005 vs 9800ce1); registernatives 8/8; devanagari 64/64;
  allscripts 62/0; onecall 0 differ (+24 by design); stress 0 wrong; segmenter IDENTICAL (known £); oldnew 3,270 differ vs
  ae274b9 = the same 3,270 at HEAD (baseline); latency 165 chars 0.04 ms, 10,620 chars 1.28 ms one call; prefetch 400,000
  0 differ; voicenow 3x400,000 0 differ (binder calls identical); invert ALL PASS; speakpipe, restore, coldstart, scansched,
  scanmemory, voicerows, enginetest, langview, persist, rebuild, writequeue, usageaccess, fgquery, localespans, runjoin,
  toiso3, chunkiso3, runlang, langcodes, settingsread pass. PGO --update ALL PASS (1,061,438 answers plain == PGO, both ABIs,
  ASan+UBSan clean); check-all ALL PASS (Gradle 9.9.2 compile 0/0, lint No issues); selftest EVERY CHECK FIRES (50) -- its
  first #33 negative (a branch's tellCoreReading removed) was NOT caught by a 4,000-char look-back; #33 now requires each
  processDirect call's own tellCoreReading after the call before it.
- **Harness repairs on the way:** allscripts had not compiled since iso3OfCode's LruCache (2026-11-19) -- it takes the
  collection jar now; invert/prefetch/voicenow learned the Locale cache and ParsedVoices; invariants #1 matches
  `loadAllSettings(...)`.

## THE TABS ARE "SYSTEM VOICE CONFIGURATION" / "APP VOICE CONFIGURATION"; ONE LANGUAGE LIST IN MEMORY; TEST SPEAKS ONLY THE ENGINE'S SENTENCE (owner, 2026-11-20)
*"tab ka naam change karna hai system voice configuration ... app voice configuration"*, *"Baki vah Charon chijon
kar do"* (the RAM audit), *"build Mein Kuchh error aaya tha"*, *"XML mein jo naam hai ... mis match Nahin Hona
chahie"*, and *"Vakya sev karne ki jarurat kya hai ... jo engine Hai vahan Se Hi directly"*. docs/INVARIANTS.md
**#38, #39**; invariants.sh **#1** rewritten.
- **The red build:** lint (warningsAsErrors) in the accessibility job found newer versions -- Gradle **9.9.1 -> 9.9.2**
  (sha256 971fcd71...c76b), lifecycle **2.11.0 -> 2.11.1**, Compose BOM **2026.09.00 -> 2026.11.01** (Compose UI 1.13.0,
  **Material3 1.4.0 -> 1.5.0**). Material3 1.5.0 needed: `ExposedDropdownMenu` IMPORTED (now a top-level extension;
  `ktimports.py`'s scope-member list emptied); the stateless `Slider` is deprecated -> `Slider(state = SliderState, ...)`
  (with `onValueChange` given the state is not written, so `ValueSlider` sets `state.value` from the value each
  recomposition); `ListItem(headlineContent = ...)` deprecated -> the `content` trailing lambda, with
  `.semantics(mergeDescendants = true) {}` FIRST in the modifier (the new item merges after the caller's modifier, so
  the clearing node must still be head-most -- 2026-11-19's one-node rule). Compile 0/0, lint No issues.
- **Names:** tab, heading, switch, toasts and the app screen titles say **"System voice configuration"** (was
  "Configuration") and **"App voice configuration"** (was "App configuration"). The two description sentences the
  owner called extra are gone. **XML vs code:** every `R.string` the code uses exists and every string is used;
  the one mismatch was `per_app_removed`'s xliff id (`item` -> `app`). Resource KEYS are unchanged.
- **One language list per mode, kept (INVARIANTS #38):** `LangStore.ensureList` is the only rebuild (screens and the
  scan), only when its inputs changed (scan voices by identity, mode, required languages, built-in engine, display and
  default locale); it waits for its own save first (the FIFO queue lands queued edits), saves queued, and PUSHES at its
  end -- the scan's second push after it is gone. Screens read `LangStore.voiceView(modeInt)` / `voiceEntryAt`.
  `dualLangList`, `dualLanguageLabels`, `ModesScreen.rebuildLanguagesFor` gone. **`persistAll` is queued**
  (`writeLater`): leaving a screen or Previous/Next no longer waits for DataStore (stated risk: a kill in that instant
  can lose the last edit). Voice rows per language from `EngineFinder.rowsFor` (index rebuilt per scan list), row
  labels once, Test's country map once per process.
- **Test (INVARIANTS #39):** the engine's own `ACTION_GET_SAMPLE_TEXT` sentence, or nothing plus the toast "This voice
  engine has no sample sentence for this language". **`SampleTexts.kt` is deleted** (no table of ours); the engine's
  answer is kept for the process only, never saved. Script check from the system: locale script subtag, else ICU
  `UScript.getCode` (+ `UnicodeSet` SCRIPT -> our ids). Our `GetSampleText` answers `LANG_NOT_SUPPORTED`, so Android
  Settings speaks its own default sentence (AOSP `onSampleTextReceived`).
- **Checkers fixed on the way:** `minsdk-api.sh` compiled against a STALE androidx classpath -- Gradle 9.9.1's
  transformed jars were still on disk, so "every jar exists" passed while the file named material3 1.4.0 and the new
  import read as "above API 24"; it now also fingerprints the version catalog, the wrapper and the app's build file
  (`androidx-classpath.key`, written by bootstrap too). invariants.sh **#1** had gone to sleep (its loop skipped
  LangStore.kt, where the rebuild now is): it checks the push inside `ensureList`, `reloadLanguagesIfMissing` and
  `onCreate` now, four selftest negatives.
- **Proof:** NEW `langview` (old per-screen rebuilds vs the kept list: ~69,300 visits, rebuilds 69,316 -> 29,430, 0
  stale, 0 untold; `norequired|nolocale|noscan|noflush|nopush|noview` FAIL), NEW `writequeue` (real DataStore 1.3.0:
  2,301 queued writes after a waiting write, 0 not landed; a 1,000-key save 1.97 ms waited vs 0.001 ms queued on the
  main thread; `parallel` FAILS), NEW `voicerows` (263,679 row lookups + 1,008 country codes IDENTICAL;
  `noinvalidate|nocase` FAIL), NEW `enginetest` (33,856 pairs, same decisions but the two the system explains: Pashto
  keyed `pas` in AutoTTS's table, Santali = Ol Chiki; `noscript|nosubtag` FAIL). persist, rebuild, settingsread,
  uilists, enginefinder, scansched, restore, voicelist, langstore pass; check-all ALL PASS (Gradle 9.9.2 compile
  0/0, lint No issues, minSdk 15 all allowlisted); selftest EVERY CHECK FIRES (47).

## NINE ANSWERS KEPT IN MEMORY, AND NOTHING OLD KEPT BESIDE THEM (owner, 2026-11-19)
*"Ram mein le jaane layak ... application ko aur fast"*, *"han Sabhi kar do"*, and then the rule for all nine: *"alternative
mein purana wala kuchh nahin rakhna hai, jo bhi hoga vah bilkul naya wala hi hoga ... sirf item number 7 ki baat nahin hai,
yah sabhi ki baat hai"*. docs/INVARIANTS.md **#37**, invariants.sh **#32**. Filling an EMPTY memory once (first run, first
open of a list) is how memory starts, not an old path; there is no "if memory does not know, ask the old way" anywhere.
- **1 The last scan survives the process.** `ScanMemory` (org.json, Android's own) saves the scan whole under
  `scan_memory`: engines, voice rows, and every voice of every engine (name, locale parts, quality, latency, network).
  `LangStore.preload` (process start, off the main thread) -> `EngineFinder.restoreFromMemory`: parsed, uninstalled
  engines dropped, applied on the main thread only if no scan was applied yet. After a RAM clear the main screen shows
  the languages at once instead of the scanning page; the process-start scan still runs, in the background, and yields
  to speech now that memory holds a result (ScanYield's question is `applied > 0`; `ScanYield.wake` is gone).
- **2 Launcher apps and their names** (`AppNames`, per phone language): Add app opens from memory; any package
  broadcast forgets that app's name and the list.
- **3 Settings read once per process** (`loadAllSettings` -> `ensureLoaded`; the language list only when empty).
  DataStore already answered from memory; the real gain is that the service starting (the Test button starts it) no
  longer put the file's older copy back over an edit still queued for the disk.
- **4 Usage access from memory:** `AppOpsManager.startWatchingMode` (own uid, public) forgets the answer on a change; an
  answer read while a change arrived is not kept; nothing is kept if the watch is refused. `foregroundAnswerFresh` is
  gone (it only avoided the binder call). Known: an adb `pm grant` of PACKAGE_USAGE_STATS (no op change) is seen by the
  next process.
- **5 The language index** (`LangStore.indexed`: code -> entries in list order, first position, engine -> entries):
  rebuilt only when `replaceAll` drops it or `listVersion` moves; sliders/locale/variant read live from the entry.
  `localeFor`/`variantFor` gone; ONE path logging on or off (`loadLanguage` always `loadPlan`; the prefetch always
  `needEngine`; onDone's logging-only `engineFor` gone); `engineFor` logs its question and answer, not every language.
- **6 Language names per phone language** (`LangStore.languageNames`, keyed by the DISPLAY locale): rebuildFromScan,
  dualLangList, the scan and `appLanguageLabel` (now `LangStore.nameOf` from the index) no longer ask ICU per rebuild.
- **7 A named voice from memory:** `EngineFinder.knownVoice` (the scan's own read) feeds `setVoice`; `voicesCache`,
  `offerVoices`/`offerScannedVoices` and every voice-list fetch on the load path are gone. A voice the engine refuses
  (gone since the scan) now falls to `setLanguage` (the stale list used to leave the language unloaded); `setVoiceFailed`
  returns whether the client was kept. Only liveness probes still call getVoices (setLanguageFailed, setVoiceFailed,
  speakRefused) -- invariants **#32**.
- **8** the built-in engine is not re-asked per scan (the package receiver refreshes it); **9** the main screen's bar
  icon is drawn once per density.
- **Proof:** voicenow vs HEAD 80,000 cases 0 differ, binder calls 895,748 -> 807,333, voice-set marshals 300,001 ->
  211,586 (`nomemory` FAILS); voice uninstalled since the scan: chunks left in another language 106,443 -> 106,297.
  langstore 6,300,000 index lookups vs the walks (98d44dd) 0 differ, 9,200,000 IDENTICAL (`noinvalidate`/`noversion`
  FAIL). rebuild 16,002 ALL PASS (`nolocale` FAILS). NEW scanmemory: 1,069 JVM locales + 25 engine shapes + 20,000 random
  scans round-trip 0 wrong, 2,148 junk texts never throw (`noscript|noctor|nocatch` FAIL). NEW usageaccess: 50,000
  histories, 0 wrong after a change's report, AppOps asked 363,716 times for 1,310,582 answers
  (`nogen|noclear|refused|nowatch` FAIL). scanyield 100,000 PASS (`once` and the old three FAIL). prefetch 40,000 0
  differ; speakpipe 40,000 0 differ 0 hangs, silences identical; scansched, enginefinder, restore, coldstart, invert,
  persist, settingsread, uilists, sortkeys, voicelist, toiso3, runlang, chunkiso3 pass; fgquery 20,000 old == new.
  Harness repairs on the way: prefetch, voicenow, runlang and chunkiso3 had not compiled since `lruCache` (c74ee18) --
  they take libjar's collection jar now; fgquery's old arm never reset two fields (a generated `resetFields()` now).

## ONE SCAN, IN THE BACKGROUND, ITS RESULT IN MEMORY; "TICK" IS "SELECT"; THE LANGUAGE LIST SORTS BY COLLATION KEYS (owner, 2026-11-19)
*"aur bhi koi manual code bacha ho to vah bhi hata do ... library ke hisab se aur module ke hisab se complete karo"*,
*"scanning Ram Mein honi chahie ... jitni bhi double double scanning Jagah Jagah per ho rahi na vah Sab Hata Dena sirf ek
hi Jagah per scanning honi chahie vah bhi Ram Ke Andar"*, and *"tik wala Jo Shabd Hai vah Sahi Nahin Hai"*.
docs/INVARIANTS.md **#36**, invariants.sh **#31**. **Supersedes** every older note that says the main screen scans in
every onCreate (2026-09-30 "rotation ... as AutoTTS does", 2026-10-07 "the scan runs behind the settings").
- **What was double:** MainActivity started its own scan in EVERY onCreate (rotation and every return included) though
  the process held one and nothing had changed; a running service scan was superseded by it (engines read twice); the
  service put its scans off while the app was open; and MainActivity's dead "Test client" (no Test button there since the
  Voice setup screen) bound our own service after every scan.
- **Now one scan, one way in:** `EngineFinder.runScan` (private) and `scanIfOwed` (main thread). A scan starts only when
  a change is owed (`changeSeq > coveredSeq`): the process starting, a TTS engine's package changing (EngineFinder's OWN
  receiver, registered once per process with the application context -- it lives as long as the memory it guards; the
  service's receiver only re-readies its pool), Easy Voice chosen (service), and the app coming back from Download voice
  data or the system TTS settings (`rescanWhenBack`: voice data lives inside an engine, no package event says so). Never
  over a running or held scan (asked again in `resultApplied`), never during the service's startup walk
  (`EasyVoiceTtsService.startupWalkPending`; the walk's end asks again). The service's `tryOwedScan`, `requestScan`,
  `appOnScreen`, `screensClosedObserver`, `startupScanDone` and the scan generation are gone.
- **The result lives in memory** (`lastScanVoices`, `lastScanEngines`, `EngineFinder.scanState` StateFlow). MainActivity
  collects it (`collectAsStateWithLifecycle`), shows it at once and scans nothing; only a process with no applied
  result shows the scanning page, which waits for the same scan (the `ScanYield` question is asked per step; since the
  section above it is "does memory hold a result", and `ScanYield.wake()` is gone). A result is applied only while the main screen
  is in front or no screen of ours shows (`applyOrHold`; held until the main screen resumes -- `EngineFinder.mainScreen`
  observer -- or the app closes -- ProcessLifecycleOwner ON_STOP). The voice-order cache is cleared at apply, not at
  scan start (a scan can now start while Voice setup is open).
- **Stated cost:** a voice installed inside an engine's OWN app (not through our Download voice data or the TTS settings
  menu) shows at the next process start or engine package change, not at the next open of Easy Voice.
- **Wording:** `apps_intro` / `app_languages_intro` say **Select** (with "Select all" and "No apps are selected yet").
- **Sorting:** `LangStore.sortedByName` sorts by the Collator's own `CollationKey`s; the hand fold (NFD + every `\p{M}`
  removed) is gone. Measured with ICU4J 79.1 (Android's collation library) over 184 language names: en/fr/es/de/ar/ja/zh
  0 moved; the fold had put hi 123, gu 126, mr 119, bn 117, ta 124, te 120 names out of place (it stripped matras and
  virama), ur 26, tr 14, sv 13, ru 7 (й -> и), vi 4, pl 4.
- **Proof:** `tools/verify/scansched` rewritten for the real scheduler (EngineFinder + the service's startupScan /
  easyVoiceChosen): 200,000 histories, 2,452,190 changes, 558,661 main-screen opens (251,464 found the result in memory
  and read nothing), 777,903 scans -- 0 unscanned, 0 needless, 0 overlapping, 0 during the walk, 0 applied under another
  screen, 0 stuck pages; `EV_NEG=nobump|noreask|nowalkreask|nostopapply|noowedcheck|norunning|nowalkcheck|applyalways|
  openscans|noreturn` all FAIL. scanyield 100,000 PASS + new `nowake` FAILS (and nogate/noresume/nopause). restore 16 ALL
  PASS (S11/S15/S16 read EngineFinder's scan asks; new `noscanask` FAILS; the old ones still FAIL). rebuild 16,002 ALL
  PASS; enginefinder 256,869 IDENTICAL; sortkeys 16,000 == Collator.compare over 20 locales (the old fold 9,784 differ).
  speakpipe 20,000 vs HEAD 0 differ, 0 hangs, silences identical; coldstart 413 ALL PASS; uilists 45,000 and langstore
  9,200,000 IDENTICAL; check-all ALL PASS (Gradle 9.9.1 compile app + androidTest + baselineprofile 0/0, lint No issues);
  invariants **#31** (only `scanIfOwed` starts the scan, only when owed; no screen asks) and selftest EVERY CHECK FIRES
  (42; its first #31 negative was asleep on its own quoting -- an inner `\"` ended bash's string -- now fixed).
- **Library sweep, the rest checked and left:** every SDK branch left is for an API with no androidx compat (read in core
  1.19.1's jar: `PackageManagerCompat` has no ResolveInfoFlags/ApplicationInfoFlags form); `TextToSpeech.getLanguage`
  stays (memory read; `getVoice` marshals); activity onResume/onPause overrides are the lifecycle API itself; the scan's
  per-engine walk keeps Handler timeouts and the TextToSpeech callbacks (platform API; a coroutine rewrite of a proven
  walk is risk without gain -- offered, not done).

## LIBRARY MODULES WHERE HAND-WRITTEN CODE STOOD (owner, 2026-11-19)
*"humko manual code likhane ki jarurat nahin hai jo bhi ekadam latest tarika hai aur latest model available hai ...
vahi sari chijen implementation karo"*.
- **Versions, re-checked that day** (maven-metadata, services.gradle.org, repository2-3.xml): everything was already the
  latest stable -- AGP 9.5.1, Kotlin 2.4.21, Gradle 9.9.1, BOM 2026.09.00 (ui 1.12.1, material3 1.4.0), every androidx
  library, NDK 30.0.16248370, CMake 4.1.2, build-tools 37.0.0, platform 37.2, cmdline-tools 23.0.
- **The Kotlin tree was swept for code a library does** (earlier sweeps: 2026-09-03, 09-24, 10-07/08). Four were left:
  1. Per-app tab's "back on screen" check: **`LifecycleEventEffect(ON_RESUME)`** (lifecycle-runtime-compose), was a
     ContextWrapper walk + DisposableEffect + LifecycleEventObserver. Read in 2.11.0's source: the same observer
     underneath, plus rememberUpdatedState; an observer added to a resumed lifecycle gets ON_RESUME at once, as before.
  2. The two hand-capped caches (`iso3OfCode` 512, `parseVoiceNameAsLocale` 256): **androidx.collection
     `lruCache(max, create = ...)`** -- the library computes a miss itself and keeps the most recently used, where the
     cap kept the first N for good. toiso3 800,000 calls / 1,520 codes / 4 threads IDENTICAL (negative: a wrong
     cached answer, 469,948 differ); voicelist 3,984,980 IDENTICAL.
  3. The logger's byte count: **Okio's `String.utf8Size()`** (Okio ships in the APK through DataStore). Read in Okio
     3.18.2's Utf8.kt: a pair is 4 bytes, a lone surrogate 1 ('?'), as the hand-written one counted. logger 60/60
     IDENTICAL; negative (characters, not bytes) 30 of 30 DIFFER.
  4. The Add app list is sorted with **`java.text.Collator`**, like the language list; lowercased text compared by
     character put every accented or non-Latin app name after "z".
- **Declared** in the catalog and the app: `lifecycle-runtime-compose` (2.11.0), `collection` (1.7.0; was only a
  constraint), `okio` **3.18.2** (DataStore asked for 3.17.0). Harnesses: `tools/verify/libjar.sh` fetches a library's
  JVM jar at the catalog version; toiso3 and voicelist compile at `-jvm-target 17` (`lruCache` is inline, built for 11).
- **Checked and left hand-written, with the reason (do not re-sweep):** the speaking path's threads (Handler,
  HandlerThread, synchronized/wait-notify, stopExec: already library classes; a coroutine rewrite is risk without gain);
  the log file and its rotation (no androidx or Kotlin library writes a rotating file; java.util.logging's FileHandler
  writes its own format and .lck files); the usage access check (`AppOpsManagerCompat` has only noteOp, which RECORDS an
  access, no check); UsageStatsManager, the TTS_DEFAULT_SYNTH observer and the engine queries (platform only, no androidx
  wrapper); `LauncherApps.getActivityList` for Add app (from Android 10 it adds a synthetic entry for an app with no
  launcher activity, so the list would change); lifecycle-service's `ServiceLifecycleDispatcher` for the service's
  background scope (read in 2.11.0: it POSTS ON_STOP/ON_DESTROY with postAtFrontOfQueue, so the scope would be cancelled
  after onDestroy returns; ours is cancelled inside onDestroy); IsoCodes, UnicodeTables (UCD 18) and the native core
  (proven; Android's ICU is an older Unicode, and ICU's BreakIterator changes the voices); Hilt and Navigation Compose
  (2026-09-09 decisions).

## EASY VOICE CHOSEN IN SYSTEM SETTINGS MAKES EVERY ENGINE READY; THE SCAN RESTORES NOTHING; THE SWITCH ASKS FOR USAGE ACCESS (owner, 2026-11-19, later)
*"system se jo play karne wala Rakha Hai scanning ke time per vah Nahin Rakhna hai ... system ka jo Text tu speech output
Mein jakar Ham Jab yah iji voice ko chalu karte hain use time per hi yah sari prakriya Ho Jaani chahie"* and *"uses access
... switch chalu karne ke time per hi a Jana chahie ... alag se button ... time kharab karta hai"*; asked first, then
*"han bilkul kar do"*. docs/INVARIANTS.md (restore section, "2026-11-19").
- **"System se play" = the log's "restoreTts ... (the scan reached it / the scan found it) through the system".** Both
  are gone: `onEngineAnswered` and the companion's `engineAnswered` (EngineFinder.applyRead no longer calls it), and
  onScanFinished's viaSystem restore. An engine the scan finds that the pool lacks is still added at -1 with its
  keep-alive bound; the process coming back (onServiceConnected) restores it. The scan finding OUR ready client silent
  still calls clientIsDead (a dead client found, not a restore made by the scan).
- **Easy Voice chosen = TTS_DEFAULT_SYNTH turning INTO our package** (`watchDefaultEngine` in onCreate, a ContentObserver
  on the main handler, unregistered in onDestroy; `onDefaultEngineChanged` compares with the last value seen). Read in
  AOSP Settings main: TtsEnginePreferenceFragment.updateDefaultEngine binds the chosen engine (`new TextToSpeech(mContext,
  mUpdateListener, engine)`, so our service runs) and onUpdateEngine(SUCCESS) writes the setting; SettingsState.Setting.
  update notifies nothing for an unchanged value. Then `easyVoiceChosen`: rearmRestore every wrapper (viaSystem; a -1 one
  is restored at once, a restoring one gets one more try), count the change, tryOwedScan -- or, while the startup walk
  runs (the choice started the process), leave the scan to startupScan. recallScreenReader's notifyChange (value
  unchanged) and a change to another engine do nothing. **Kept on purpose**: package-event, process-back and
  language-needs-it restores (an update or a kill happens without Settings).
- **Usage access (PerAppScreen):** the "Grant usage access" button and its line are gone (strings `per_app_usage_access`,
  `_description` removed). Switch ON without access opens our own usage access page (`openUsageAccess`, now Boolean;
  neither page -> switch back off + `per_app_usage_access_unavailable`). An ON_RESUME observer on the screen's lifecycle
  (`lifecycleOf(LocalContext)`, lifecycle-common, not modeRefresh: a scan finishing while the page is in front must not
  flip it) turns the switch off with `per_app_usage_access_off` when it is on without access (back without granting, or
  revoked later). Android has no dialog for this permission: PACKAGE_USAGE_STATS is
  signature|privileged|development|appop|retailDemo ("grant ... through the Settings application", core/res manifest).
  The switch description now says turning it on asks for usage access.
- **Proof:** restore 16 scenarios ALL PASS (S11 rewritten: chosen restores a dead engine through the system + asks a scan;
  S14: the scan's silent-client finding waits for the process; S15 unchanged value / other engine do nothing; S16 chosen
  during the startup walk leaves the scan to it); negatives nochosen 3 / anychange 3 / nowalk 1 FAILED, the old five still
  FAIL. scansched with the chosen event in its histories: new 0 unscanned / 0 needless / 0 intrusive over 200,000;
  nochosenscan and the old negatives FAIL. AccessibilityChecksTest.perAppTab now asserts the switch turned itself off.

## AN APP'S VOICE IS LOADED AND QUEUED AHEAD; PER-APP VOICE IS NOW "APP CONFIGURATION"; INVERT TTS SAID SHORT (owner, 2026-11-19)
*"Maine Kisi application ke liye vah language aur voice setup kar rakhe FIR vah application ko open karta hun to Jo
swiping Mein ... system Mein ... turant bolane lag jata Hai To Aisa Nahin ho raha hai thoda time lagata hai"*, *"per app
ka naam kya Rakhna chahie voice bhi Sahi Nahin lag raha"*, *"discription ... language ka naam bar-bar ... short"*, and
*"strings ... XML Mein Nahin Dali hai ... Google Play ... upload ke time per error"*. docs/INVARIANTS.md **#35**.
- **The delay, found in the code:** a chunk with an app's own voice was loaded only at its turn (speakChunk's forced load,
  after the chunk before had ENDED: setVoice/setLanguage and the engine's own load in front of the speech) and
  `queueNextAhead` refused it, so an app's mixed text was read in pieces with a gap at every chunk, where the same text with
  the main voices ran on. **Now** `prefetchAppVoice` makes that same exact load while the chunk before is heard (one
  prefetch slot: `prefetchedApp` or `prefetchedLang`), speakChunk reuses it (`appLoadedAhead`), `queueNextAhead` queues an
  app's chunk on the speaking engine at the app voice's rate/pitch/volume with a listener that knows its Invert TTS, and
  `promote` starts the next chunk's work the moment a queued chunk becomes current (was its onStart).
- **Before the first word:** `hasUsageAccess` (AppOps binder call) only when the 800 ms foreground answer has aged
  (`foregroundAnswerFresh`); Android 15+: one query, not two, once the filtered query has found a resume on that phone
  (`resumedQueryAnswered`; AOSP main: `queryEvents` and `queryEventsWithFilter` reach the same
  `UserUsageStatsService.queryEvents`, same flags, the filter only skips other types). A single-language swipe in an app
  now costs the same as without the feature except, once per 800 ms, the access check and one usage-events query.
- **Names (strings only; resource keys unchanged):** tab and heading **"App configuration"**, switch **"Use app
  configuration"**, the app's screen "App configuration" / "<app> configuration", texts that said "with their own voices"
  say "their own configuration". **Invert TTS description:** "If the chosen TTS stops working, another TTS reads this
  language until it works again." (no placeholder; the heading names the language).
- **The Play upload error:** every per-app string IS in strings.xml (no UI text in Kotlin; 163 strings, none with a raw
  new line -- Play rejects "a string resource ... that has a new line with no escape"); `per_app_usage_access_description`
  now wraps "Easy Voice" in `<xliff:g id="app_name">` like every other mention. **The exact Play message is still needed.**
- **Proof:** speakpipe (half its scenarios now with an app in front; its fake load labels the voice a chunk was loaded
  with) **200,000 vs HEAD: 0 differ, 0 hangs, no chunk heard later**; silence between chunks with an app in front
  **17,358,366 -> 6,164,391 ms** (134,117 boundaries, -64%), without one equal or less. The harness now judges timing by
  when each chunk starts (a gap may grow by a hop only when the chunk before it was heard sooner: 86 such), sets the
  known 1 ms queued-chunk glitch apart before matching cuts, and holds a kind-3/4 interrupt that came sooner (its chunk
  was queued ahead) to "utterance 0 heard a prefix of the old". Negatives `noappparams|noappload|appexactfalse` FAIL
  (3,741 / 2,816 / 5,338 of 20,000) and every earlier one still FAILS; `otherengine` now removes BOTH checks (with the
  commit's own, since 2026-11-04, left in, removing the early one only moved a "speak 2" line). invert, voicenow,
  restore, coldstart pass. prefetch **400,000 0 differ** with
  app (exact) loads early vs late, `appnotexact`/`eagerengine` FAIL. fgquery 20,000 histories 0 differ (incl. builds whose
  filtered query answers nothing or throws), usage-events queries 7,440,375 -> 6,183,410, `unproven`/`throwtrust` FAIL.
- **Dependencies (lint's AndroidGradlePluginVersion / NewerVersionAvailable, errors under warningsAsErrors):** Gradle
  **9.9.0 -> 9.9.1** (released 2026-11-10, wrapper SHA-256 d8a18a7a...; the wrapper jar unchanged) and
  kotlinx-serialization-core **1.12.0 -> 1.13.0** (needs stdlib 2.4.10; ours 2.4.21). Checks on the final tree: gradle
  compile (9.9.1) app + androidTest + baselineprofile 0/0, lint **No issues found**, minSdk 15 symbols all allowlisted,
  invariants, ktcheck/ktresolve/ktimports/xmlcheck, C++ syntax, selftest **EVERY CHECK FIRES** -- whose #30 negative this
  change had first put to sleep: `prefetchAppVoice`'s guard was a word-for-word twin of the commit's
  `if (myGeneration != synthesisGeneration || isStopped || isFlushed) false`, and the negative's perl broke the twin; it
  is written as `val live = ...` now. Locally Maven Central kept answering Gradle 429 for two androidTest jars
  (javawriter, guava) while curl got them: lint ran with them served from a scratch folder (an init script, not
  committed).

## "INVERT TTS": A FAILURE NO LONGER MOVES A LANGUAGE OFF AN ENGINE THAT IS ONLY AWAY; USAGE ACCESS OPENS OUR OWN PAGE (owner, 2026-11-12)
*"uses access ... button per ... Puri app ki list khulati hai ... mujhe aisa Nahin chahie Direct Access"*, *"backup TTS
ki jagah per invert TTS ... uska koi error Ho Kuchh bag ho to usko fix kar dena"* (the name is **"Invert TTS"**, owner's
correction of a first "Inverter TTS"), *"voice ke related Aur Bhi Koi bag ho"*. docs/INVARIANTS.md **#34**.
- **Usage access** (`openUsageAccess`, PerAppScreens.kt): `ACTION_USAGE_ACCESS_SETTINGS` + `package:<ours>`. Read in AOSP
  Settings' manifest: `Settings$AppUsageAccessSettingsActivity` (`<data android:scheme="package"/>`, fragment
  `UsageAccessDetails`; in android-10.0.0_r1 and main, not 9) -- `AppInfoBase.retrieveAppEntry` takes the package from
  `intent.getData().getSchemeSpecificPart()`. A data intent cannot match the list's filter (no `<data>`), so Android 7-9 or a
  Settings without the page throws ActivityNotFoundException and the list opens as before. No `<queries>` needed.
- **The switch is shown as "Invert TTS"** (`backup_tts`; the keys `backup_languages` / `app_<pkg>_<iso3>_backup` and the
  code names stay, nothing stored changes), with a description that says it switches back, and it is now drawn only with a
  voice chosen (like Test and the sliders): with "*Disabled" it did nothing at all.
- **THE BUG: every failure moved the language's setting** (setUpAlternative / setUpAppAlternative), so an engine that was
  only AWAY lost its languages for good: an update (PackageFreezer kills it before any broadcast, the package still
  installed), a cold start (up, `setLanguage` -2 with ZERO voices until loaded -- the 2026-09-23 log), our walk/restore
  (state 0/1/-1), and a stand-in failing (moved to a third engine). With the switch on, one Google TTS update while Hindi
  was read left Hindi on another engine for ever. **Now** the chunk is still spoken elsewhere at once, and the setting
  moves only when the setting's OWN engine failed for good (`mayMoveSetting`, `failureIsLasting`): uninstalled (package
  manager; unknown = installed), or it answered and refused for good (-1, or voices listed and none INSTALLED for the
  language -- `KEY_FEATURE_NOT_INSTALLED` voices do not count; remembered per client as `refusedLasting` for the repeat),
  or it is up and answering and failed the chunk (onError other than ERROR_NOT_INSTALLED_YET, a refused/throwing speak on a
  live client). Away (no client, not ready, re-bound, died) never moves it by itself. Walk exemption and Google mode as
  before. The cheap answers are asked first; the package manager only when they say "for now".
- **An app's language whose engine is away is read by a STAND-IN** for the utterance (`appStandIns`, chunks forced to it,
  the app's voice keeps its own engine) and the stand-in is kept across utterances (`appStandInCache`) until the app's own
  engine is usable, so the search and its proving load run once per outage, not per utterance per language.
- **Proof:** NEW `tools/verify/invert/run.sh` (setLanguageFailed, clientIsDead, the decision functions, findAppBackup,
  appEngineUsable, appVoiceForLang and the exact call-site lines, lifted): 29 named scenarios ALL PASS and 13,968
  combinations vs the rule written out alone, 0 wrong; the old rule (`EV_NEG=always`) moves the setting in 3,330 of them
  instead of 783 (2,547 wrong); `noempty|nofeature|nogone|nostandin|noagain|noappguard|nocache|nodrop` all FAIL.
  speakpipe 200,000 vs HEAD 0 differ, 0 hangs, silences identical (its fake ignores setUp as it always did); prefetch
  400,000 0 differ; voicenow 3x400,000 0 differ; restore 14 ALL PASS; coldstart 413 ALL PASS; check-all (see the commit).

## AN ENGINE UPDATE NO LONGER NEEDS A RAM CLEAR; LANGUAGES SCREEN TAPS DO NOT WAIT FOR THE DISK; PER-APP LOOKUP INCREMENTAL (owner, 2026-11-11)
*"Google TTS ... Play Store se ... update ... scan Karke restore bhi nahin kar raha hai properli ... ram ko clear Karke
... fir Chalna shuru ho jata hai"*, *"switching ... speed thodi aur ... koi jugaadu nahin"*, *"language setting mein bhi
thodi si speed nahin hai"*. docs/INVARIANTS.md (restore section, "2026-11-11").
- **Researched in AOSP main first.** `ActiveServices.deferServiceBringupIfFrozenLocked`: a bind made while a package is
  frozen for its install is parked in `mPendingBringups` and brought up ONLY by `PACKAGE_CHANGED` for that package
  (`BroadcastController` -> `schedulePendingServiceStartLocked`) or dropped when its record is brought down
  (`PackageFreezer` -> `killApplication` -> `forceStopPackageLocked`; `PACKAGE_REMOVED(replacing)` force-stops again).
  System TTS sessions (`TextToSpeechManagerPerUserService`, `ServiceConnector.Impl`): a dead engine's session never
  reconnects; `binderDied` before `onServiceDisconnected` means the client is never told. `TextToSpeech.Connection.
  runAction`: `mService == null` answers the error value with NO reconnect.
- **The bug:** a restore waited for OUR keep-alive binding to see the engine's process (processGone/engineProcessUp)
  and refused otherwise -- after the package was replaced and after the scan had read the engine through a fresh client
  too. A binding parked by the freeze or refused by a maker's auto-start control never reports back, nothing else starts
  the engine (the reader speaks to us), so its languages stayed silent until our process died. And a ready (2) client
  whose session went away failed every `speak()` while the load made no call (params-locale / "Do nothing!" paths):
  nothing took it out of use, and the scan's engineAnswered restores only -1 wrappers.
- **Fixed:** (1) events that show the engine can be reached (package installed/replaced/changed, scan answered, an event
  during a failed restore, a scan-found engine) restore `viaSystem` -- the client's own system session starts the
  engine; (2) a language needing a -1 engine our binding has not seen back gets ONE `quiet` restore per episode
  (wrapper stays -1: no utterance waits on a maybe-installing engine); (3) `speakRefused`: a refused/throwing speak on a
  client that does not answer getVoices through its own engine -> clientIsDead; (4) the scan's silent live client ->
  `liveClientFailed` -> clientIsDead, then its own client's answer restores; (5) a successful restore clears processGone
  and re-makes a missing/parked keep-alive into the running process. The keep-alive stays an event source.
- **Languages screen:** every tick / Select all / Clear all, the open's second persist, the Configuration menu's
  delete/disable and the variant pick now `writeLater` (one FIFO queue: the next waiting write -- onPause, a rebuild's
  own persist -- runs after them, so nothing reads stale keys). Measured with the real DataStore 1.3.0 (desktop): a
  waiting write is 1.6 ms when nothing changed (file not rewritten), 2.7 ms median / 8.4 ms p90 for one changed flag --
  on the main thread at every tap before; a phone's flash is slower.
- **Per-app foreground lookup** (synthesis thread, before the first word, whenever the 800 ms answer aged): reads only
  events since the last answer (+5 s back for AOSP's late-stored events, `FG_REPORT_SLACK_MS`); none = the last answer
  holds. Before: ten minutes of every event (below Android 15) and, after 10 min in one app, a 4-hour usage-stats query
  per swipe. `tools/verify/fgquery`: 20,000 histories, 6.07 M lookups, old answer from an event 2.52 M -> new the same,
  0 differ; events sent 529 M -> 42 M, usage-stats queries 2.51 M -> 29 K; `EV_NEG=noslack|nokeep` FAIL.
- **Switching itself is at its floor on our side** (measured before: ~1 ms per utterance; named voices switch with one
  setVoice; the next chunk's language loads while the current plays). What remains is each engine's own model load and
  time to first audio. The *Default-voice cache stays declined (owner, 2026-10-15).
- **Proof:** restore 14 scenarios ALL PASS (S10-S14 new), negatives gate/noquiet/norefusal/nolive/nowait FAIL;
  speakpipe 60,000 0 differ 0 hangs; prefetch 400,000 / voicenow 3x400,000 0 differ; coldstart 413, scansched,
  persist 12,000 IDENTICAL, rebuild 16,002 ALL PASS; check-all and selftest (see the commit).
- **Descriptions:** the per-app switch, the app screen and the app's Add language no longer mention the Configuration
  tab (owner: describe only the function itself).

## AFTER A KILL ANDROID BRINGS EASY VOICE BACK, AND TALKBACK RETURNS TO IT; THE AUDIT FIXES (owner, 2026-11-11)
*"Xiaomi jaise devices mein ... automatically application kill ho jaati hai"*; Auto-start / App info buttons and
"Show persistent notification" ON by default were both REJECTED (*"default on nahin karna hai, kuchh aur bhi hoga"*);
then *"Android ka jo source hai usi ko chhan maro ... koi missing cheez hogi jo ham use nahin karte"*.
- **Read in AOSP main + TalkBack, not assumed:** `ActiveServices.scheduleServiceRestartLocked` brings a service back
  after its process dies ONLY when it was STARTED and not stop-if-killed (START_STICKY, "start-requested") or while a
  BIND_AUTO_CREATE connection is left ("connection"; `bringDownServiceIfNeededLocked` cancels it once neither is).
  **Easy Voice was never started, only bound** -- TalkBack's client binds through `TextToSpeechManagerPerUserService`
  (a `ServiceConnector.Impl`, BIND_AUTO_CREATE | BIND_SCHEDULE_LIKE_TOP_APP), and `ServiceConnector.binderDied()` calls
  `unbind()` the moment our process dies -- so the START_STICKY we always returned NEVER applied: after any kill (an
  OEM's, lmkd's) we stayed dead until TalkBack tried again and then started cold while it was speaking. TalkBack's
  `FailoverTextToSpeech`: every speak on the dead (or shut-down) client is ERROR -> `attemptTtsFailover`, each attempt
  shuts down the one still connecting, and at `MAX_TTS_FAILURES` = 3 it moves to the next engine (Google) and STAYS
  until TTS_DEFAULT_SYNTH changes (its ContentObserver -> `updateDefaultEngine`, a no-op when it is already on the
  default), media mounts, or TalkBack restarts. That is "app band ho jaati hai" as a blind user hears it.
- **Fix 1, `keepStarted`:** the service starts ITSELF (`startService` of its own class, action KEEP_STARTED) from
  onCreate, and once more at the first utterance if the start has not arrived (two tries per instance). Allowed only
  while our uid is active (`startServiceLocked` -> `getAppStartModeLOSP`: not idle) -- a reader bound through the
  system (IMPORTANT_FOREGROUND) or a screen of ours in front. A kill is then followed by Android's own restart, and
  the reader's next attempt finds us running. It ends by itself: no binding -> uid idle (~60 s) ->
  `stopInBackgroundLocked` ("Stopping service due to app idle"). No notification, no permission, no clock.
  **onStartCommand no longer stopSelf()s with the notification switch OFF, and `applyForegroundSetting` OFF only drops
  the foreground** (the 2026-11-06 stopSelf is reversed): the switch decides the FOREGROUND state, not the start.
  Only a screen's start clears a foreground refusal; ours and Android's restart (intent == null) do not.
- **Fix 2, `recallScreenReader`:** when TTS_DEFAULT_SYNTH is our package, `ContentResolver.notifyChange(Secure.
  getUriFor(TTS_DEFAULT_SYNTH), null, 0)` -- TalkBack re-reads the default and, if a kill moved it to Google, comes
  back; already on us, nothing happens (it reloads its engine list once). Allowed for any app: AOSP `ContentService.
  notifyChange` -> `checkContentProviderAccess`, the "settings" provider is exported with no permission. Nothing is
  written. Sent at Android's restart after a kill (onStartCommand, intent == null) and when MainActivity opens
  (savedInstanceState == null). **Tell the user: if TalkBack ever speaks in Google's voice, open Easy Voice once.**
- **Known, stated:** an OEM FORCE-STOP (no restart) or an OEM that blocks restarts (MIUI's Autostart off) is outside
  every app API; TalkBack can still fail over if it speaks 3 times during our cold start -- opening Easy Voice then
  brings it back. MediaSession/AccessibilityService/battery-exemption were considered and NOT used (a notification,
  a misuse of the API, or a Play-restricted dialog).
- **The audit fixes of the same sweep** (owner: *"voice loading, restore, media ... bug ho ... aadhunik technology
  ... Android API se ho sakta hai to native rakho"*): an app chunk's onError hand-over read the MAIN language's Backup
  TTS switch (now the app's own, `appVoice?.backup`); "mTTSIndex out of range" for an app chunk retried with the
  main setup's engine named as the failed one (now the chunk's forced engine); `awaitAppEngineStarting` was a second
  copy of the wait loop (one `awaitEngineSettled` now; coldstart lifts it); `keepAliveLockFor` = `computeIfAbsent`;
  the Test prefix split with `limit = 2` (a "]" in the sample sentence broke it); usage access decided as AOSP's
  `BinderService.hasQueryPermission` does (op MODE_DEFAULT -> the PACKAGE_USAGE_STATS permission; `checkOpNoThrow`, current
  again in the SDK 37 jar, where `unsafeCheckOpNoThrow` is the deprecated one); the foreground app from `UsageEventsQuery` (ACTIVITY_RESUMED only) on 35+, the full query as before
  otherwise and as a fallback; the Add app list read OFF the main thread (`produceState` + Dispatchers.IO; it read
  every app's label in composition) with API-33 `ResolveInfoFlags`/`ApplicationInfoFlags`.
- **Locale spans, three faults (ours since rule 5 retired):** `prevEnd = end + 1` dropped the character after every
  span; spans were walked in the order they were SET, not text order; a null `LocaleSpan.getLocale()` threw (`!!`);
  and mix/multilingual compared the span's TWO-letter code with a three-letter list (`hasEngineForLang("hi")`), so
  every span went to the auto-mode language -- `iso3OfCode` now. A piece of only white space (gap or span) is no
  chunk. **Proof `tools/verify/localespans/run.sh`** (lifts the real function, tree and HEAD, fakes of Spanned/
  LocaleSpan with Android's getSpans rule): 200,000 texts, tree 0 wrong; HEAD: realistic spans (apart, in order,
  with a locale) 34,613 texts, a letter dropped in 20,846. Negatives `EV_NEG=plusone|unsorted|nomax|nolocale` FAIL.
- **Proof, the rest:** coldstart 413 ALL PASS (+ its negatives); speakpipe 60,000 vs HEAD 0 differ, 0 hangs, silences
  identical; restore ALL PASS; check-all ALL PASS (Gradle 9.9.0: app + androidTest + baselineprofile 0 errors 0 warnings,
  lint No issues, minSdk: the six new API-29/33/35 names allowlisted behind their guards). Manifest unchanged: the same
  five permissions. The Add app accessibility test now waits for the list (read off the main thread) before ATF runs.

## PER-APP VOICE: ITS OWN TAB, THE MAIN SETUP'S OWN SCREENS, ANY LANGUAGE (owner, 2026-11-10)
First built the same day as ONE voice per app (switch + dropdowns on Voice setup) and rejected within hours:
*"per app voice iske liye Hamen Ek alag sa hi tab Rakhna chahie ... add application ka button ... add language ...
more action button ke sath ... TTS select karo ... variant select karo ... slider"*. The second build of that day
(3ea2057, build 204) gave each app its own languages and voices but on SEPARATE screens, a language list limited to
the Configuration tab's languages, and a "Main voice" row; the owner sent it back: *"extra screen banane ki jarurat
Kyon Padi ... add language per click karta hun to vahi language Aati Hai Jo configuration mein add kar rakhi hai ...
Puri list aani chahie ... voice setup wali Jo screen Hai vaise hi aani chahie ... yah kya men voice ... sare option
Sab Kuchh"*. **Now the app uses the MAIN screens.** The one-voice keys (`app_<pkg>_engine/...`) are unread leftovers.
- **Tab 3 of 4, "Per-app voice"** (`PerAppScreen`, PerAppScreens.kt; icon `ic_apps`): switch "Use per-app voices" +
  description, "Grant usage access" while Usage Access is missing, then "Apps" (ConfigurationScreen rows: name, its
  languages; More actions: Delete configuration, Remove app) and an **Add app** FAB.
- **Add app** (`AppsActivity`, `CheckListScreen`): every launchable app (MAIN/LAUNCHER `<queries>`, no
  QUERY_ALL_PACKAGES) as a tick list built from the Languages screen's pieces.
- **An app** (`AppConfigActivity`): its languages as ConfigurationScreen rows with the Configuration tab's OWN labels
  and actions -- status = the app voice's engine or "Not set up"; More actions **Delete configuration** (wipes the
  app's voice for it AND drops it from the app's list), **Disable language** (drops it, keeps the voice), **Download
  voice data** -- and **Add language** -> `LanguagesActivity` with `app_pkg`.
- **The app's Add language IS `LanguagesScreen(appPkg, appName)`**: the same full list for the mode (every scanned
  language; Google mode Google's; in Dual mode an app gets the two dual languages, where the main screen says "not
  used"), region grouping, search, Select all / Clear all / My languages; the ticks are the app's, no required
  languages, the main flags untouched. **A language new to an app starts with NOTHING of the app's own** --
  no voice ("Not set up", "*Disabled" first), *Default, sliders 100, backup off -- and keeps its main voice in the
  app until a voice is picked there (owner, 2026-11-11, REVERSING the same-day seeding: *"voice wale screen open
  karta hun ... Pahle Se Hi sari chijen setup Ho Rakhi Hoti Hai vaise set Nahin honi chahie ... default setting
  honi chahie"*). Ticked again later it gets back what was set for it IN THAT APP (its keys survive unticking).
  `undoMainCopies` (once, marker `per_app_main_copies_undone`): what the seeding build saved and is still exactly
  the main setup goes back to default -- each slider = main, and the voice (engine, locale, variant as one) only
  when NOTHING of it was changed for the app; anything set differently for the app stays (scratch test against
  the real DataStore 1.3.0 jars, 11 cases incl. an unticked language, a moved slider, Samantha/Lekha kept: ALL PASS).
- **The app's voice IS `VoiceScreen(..., appPkg, appName)`** (VoiceSetupActivity passes `app_pkg`): the same rows
  ("*Disabled" + every voice, Google-mode filter, same order; `VoiceRows.loadForApp`), variant, Test, sliders,
  Default, **Backup TTS (the app's own, `app_<pkg>_<iso3>_backup`)**, Dedicated engines (the global switch),
  Previous/Next and swipe through the app's languages. Heading "<language> voices in <app>". "*Disabled" in an app =
  no voice of the app's own: the language keeps its MAIN voice there. `AppVoiceScreen`, `AppLanguagesActivity`,
  `voiceLanguageCodes` and the "Main voice" strings are GONE.
- **Storage (LangStore.kt only, #4b):** `per_app_voice`, `per_app_list`, `app_<pkg>_langs`, `app_<pkg>_<iso3>` =
  "engine#locale", `_variant/_speed/_volume/_pitch/_backup`. Statics `perAppVoiceFlag`, `perAppSetups` (replaced
  whole; `AppLangVoice` fields @Volatile, edited live, looked up afresh). Loaded once per process.
- **ANY LANGUAGE, NOT ONLY THE MAIN ONES -- the detector learns them while the app is in front.** Per utterance
  (`onSynthesizeTextImpl`): `appRoutedLangs` = the app's languages whose voice is usable now (`appVoiceForLang`);
  `languageForDetectedRun`, `hasEngineForLang` and the auto branch route them as the app's even with no main engine;
  the auto first-chunk load skips them (speakChunk's forced load does it); and **`applyAppLanguages`** makes the core
  hold the main sets/hints PLUS those languages (detectOk += iso3, enabled/hints += iso2 appended after the main
  hints), and the main ones again once no such app is in front. The main sets/hints are recorded by pushLanguageSets
  / pushDetectSetsOnly (`mainDetectOk/mainEnabled/mainHints`); a push happens only when what the core holds differs.
  Known: a hint change resets the core's per-script context (it is keyed on the HintState), so moving between an app
  with its own languages and one without starts that context afresh.
- **AN APP'S VARIANT IS LOADED AS ASKED (owner, 2026-11-11: *"WhatsApp ke liye Samantha ... Telegram ke liye
  Lekha ... donon app mein alag-alag kaam nahin kar rahe"*).** `loadVoiceImpl` (AutoTTS's f0) looked the variant up
  AGAIN in the main language entries for the same engine+locale (`variantForEngineLocale`) and loaded THAT, so every
  app -- and the app screen's Test -- spoke the Configuration tab's variant. App chunks and the app's Test now pass
  `exact = true` (speakChunk: `chunkAppVoice != null`) and skip that lookup; a language's own load is unchanged.
  Two more holes of the same kind: a *Default request whose locale matched the current voice did nothing, so a named
  voice another app (or the main setup) left on the client stayed -- `EngineWrapper.namedBy` (0 default, 1 main's
  named, 2 an app's named) makes an app's load reset ANY named voice and the main setup reset an APP's; and
  "Dedicated engines" pinned whatever an app loaded -- `appLoaded` lets the language's own voice load back once.
  Without an app's voice namedBy never reaches 2 and appLoaded stays false, so every main load is decided as before.
  Picking another voice row now drops a variant that voice does not offer (`VoiceRows.offersVariant`, app and main).
  **Proof, voicenow** (per-app check added): 379,516 loads (189,850 an app's own), not on the voice asked for: HEAD
  54,549 -> **0**; OLD vs NEW main-only 120,000 cases **0 differ** (calls and marshals identical); negatives
  `EV_NEG=noexact|nonamed|pin` 26,201 / 7,365 / 4,938 caught. prefetch 80,000 0 differ; speakpipe 200,000 0 differ,
  0 hangs, silences identical; restore, coldstart, langstore 9,200,000, persist, settingsread, uilists, runlang pass.
- **The app's Backup TTS:** at the start of an utterance, a chosen app engine that is gone (not held, or dead) and
  the walk not pending -> `switchAppVoice` -> `findAppBackup` (the main `findBackupEngine`) -> `setUpAppAlternative`
  (the APP's voice, written later). Mid-speech (`retryChunkElsewhere`): an app chunk with backup on retries on another
  engine, sets it up for the app (not while the walk is pending), and moves every queued chunk of that voice to it.
  The main setup is never rewritten for an app chunk; with backup off an app chunk is not retried (as before).
- **The OFF guarantee, proven:** switch off / no access / no setup -> `appRoutedLangs` empty, `applyAppLanguages`
  returns on one boolean, `appChunkVoices` empty -> every gate is the old one. speakpipe vs 3ea2057 **200,000
  scenarios 0 differ, 0 hangs**, silences identical; runlang 100,000 IDENTICAL; langstore 9,200,000 IDENTICAL **+ a
  new per-app check: 200,000 utterances, core sets/hints = main + app languages, main again without an app, 0 wrong,
  0 sends on an app-less utterance after an app-less one** (negatives: no hints / no restore / always send -> 56,409 /
  108,100 / 65,630 caught). persist, settingsread, sortkeys, uilists, rebuild pass; check-all ALL PASS (Gradle 9.9.0
  compile app + androidTest + baselineprofile 0/0, lint No issues).
- **Tests (AccessibilityChecksTest):** perAppTab(+Empty), perAppRowMenuOpen, mainScreenAddAppButton, appsList,
  appConfigScreen(+Empty), appLanguagesList (LanguagesScreen for an app), appLanguagesListDual, appVoiceSetup
  (VoiceScreen for an app, Backup TTS present), appVoiceSetupNoVoice.
- **Known, stated:** the foreground app is read on demand (UsageStatsManager, on the phone, cached 800 ms); idle
  reading past the event window falls back to the most-recently-used app. Dedicated engines is one switch for
  everything, as on the main screen.

## NORWEGIAN, FILIPINO AND JAVANESE REACH THEIR OWN VOICE: CLD2'S CODE MAPS TO THE VOICE'S (owner, 2026-11-06, latest)
*"Norwegian, Filipino aur Javanese ke code jodna: CLD2 purane code deta hai (no, tl, jw) aur voices naye code wali
hain (nb, fil, jv) ... Pehle AutoTTS jaisa chhoda tha; ab apna design hai, to theek ho sakta hai."*
- **Measured first** (real core + CLD2 + genuine JNI, `tools/verify/devanagari`'s infra lifted into a scratch probe):
  with the language ENABLED, **auto/Google mode** sent Norwegian/Filipino/Javanese text to the preferred Latin voice
  (English), not the language's own voice. **Mix/multilingual already routed right** -- the shared-script sentence
  path's `cld2Pick` folds the two spellings through the core's existing `canonicalLanguage` (nb/nn<->no, fil<->tl,
  jv<->jw), so it emits the enabled code (nb/fil/jv) and `toIso3` reaches the voice. Auto mode's `detectWindowed`
  filters CLD2's answer against the iso3 detect set with `toIso3`/`g_iso2to3` (core line 2371,
  `okIso3.count(toIso3(detectedLang))`): CLD2 answers **"no"/"tl"/"jw"**, and `toIso3` mapped those to
  **"nor"/"tgl"/null** -- none in the enabled set {nob,fil,jav} -- so the window fell to the script's first enabled
  language. (The probe reproduced it: auto mode -> en for all three until the fix; the one enabled gate -- only en --
  still fell to en, i.e. no hijack.)
- **The whole fix is three lines in `IsoCodes.kt`, nothing in C++:** `toIso3Map["no"]="nob"`, `["tl"]="fil"`,
  `["jw"]="jav"`. `toIso3` feeds BOTH the Kotlin routing (`languageForDetectedRun`, the auto block's `toIso3(detected)`)
  AND the core's own iso map (`iso2Pairs()` -> `setIsoMap`, which `g_iso2to3` and the native `toIso3()` at
  cpp:1672/2371 read), so one change fixes the span routing and the auto-mode filter together. `no`->`nob` routes
  Norwegian to the **Bokmål** voice (Google's default `nb_NO`); Nynorsk still reaches its voice through the untouched
  `nn`->`nno`. The native `canonicalLanguage` spots (`isHinted`, `rebuildScriptLanguageTables`) were tried and then
  **reverted** -- the probe showed mix mode already worked without them and auto mode needs only the iso map, so a
  core change (and a PGO cycle) was not warranted.
- **The 2026-09-09 "leave jw as jw" note is REVERSED:** it stood only because rule 5 then governed detection, and the
  owner retired rule 5 on 2026-11-03 ("ab apna design hai"). The `langcodes` guard that enforced the deprecated set
  `[in, iw, ji]` now expects `[in, iw, ji, jw]`.
- **Proof:** the probe -- Norwegian/Filipino/Javanese each reach their own voice in mix (nb/fil/jv) and auto
  (no/tl/jw -> nob/fil/jav), an unenabled one still falls to the preferred voice; devanagari **64/64**; langcodes
  **IDENTICAL over 283 CLD2 codes** (0 real differences, toIso3 fingerprint unchanged -- the C++ is byte-identical);
  toiso3 **800,000 IDENTICAL**; corebytes vs HEAD **0 of 1,035,840 differ** (the owner's {hi,en,gu} and every standard
  set untouched); check-all **ALL PASS** (gradle compile 0/0, lint No issues). No native change, so **no PGO run**.

## APK SIZE: FULL LTO + lld -O2, NO DESUGARING, THREE UNREAD FILES OUT, R8 LOG RULE (owner, 2026-11-06)
*"APK ki size aur kam ... R8 ki hidden settings"*, then *".so ke liye ... jo 75% hai ... aadhunik technology ... compiler
update Nahin Hai to update ... hidden settings bhi enable kar dena"*. versionName stays 1.1.
- **Measured, local release builds of HEAD (15cec42) and this tree, same key and flags:** arm64 8,519,049 -> **8,376,760**
  (-142,289), armeabi-v7a 8,428,901 -> **8,296,950** (-131,951), universal 15,032,160 -> **14,867,269** (-164,891).
- **Where the APK is (arm64):** libeasyvoice.so 6.57 MB stored (77%); of it CLD2's tables (.rodata) 6.31 MB -- kQuad0122
  4,194,304, kDeltaOcta0122 1,048,576, kQuad0122Ind 569,836, the rest < 132 KB each -- and code (.text) only 178 KB. dex
  1.40 MB compressed (2.76 MB raw), icons 226 KB, resources.arsc 177 KB (stored), META-INF 41 KB.
- **The compiler is the newest:** NDK 30.0.16248370 (clang 21, r574158c), CMake 4.1.2, build-tools 37.0.0 -- Google's
  repository2-3.xml that day. Nothing to update.
- **Native, every setting built with the exact CMake compile/link lines (scratch harness, stripped bytes):** full LTO
  -26,304 arm64 / -16,588 v7a (.text -14 KB, .data.rel.ro -5 KB); lld -O2 (string tail merging) -1,888 / -1,264; MLGO
  size inliner -3,488 / -1,904 and import-instr-limit=5 -2,336 (ThinLTO only, full LTO beats both); --icf=all -800
  (unsafe for function addresses: not taken); outliner=always, -fno-ident, _LIBCPP_DISABLE_EXTERN_TEMPLATE,
  -fvirtual-function-elimination 0. **Adopted: `-flto` (full) + `-Wl,-O2`** (cppFlags, CMakeLists, tools/pgo/run.sh).
  MLGO, researched: the NDK clang embeds `arm64/inlining-Oz-chromium` (toolchain/llvm_android builders.py) and errors
  without `-ml-inliner-model-selector`; the names are Chromium's (build/config/compiler/BUILD.gn: arm32-size,
  arm64-mixed); AOSP soong passes `-enable-ml-inliner=release` for -Oz modules.
  Proof: tools/pgo/run.sh on full LTO ALL PASS (profile identical, plain == PGO, ASan+UBSan clean) and its answers vs
  thin LTO **1,061,438 IDENTICAL** (plain and PGO builds); speed the same within noise.
- **No core-library desugaring:** it was on (2026-10-07) only for the logger's java.time -- R8's L8 keep rules list
  LocalDateTime.now and DateTimeFormatter.ofPattern/format and nothing else, app and libraries. The logger uses
  `android.icu.text.SimpleDateFormat` (framework ICU4J, API 24 = minSdk), zone set per line (AOSP: Android's ICU default
  follows java.util.TimeZone's). -175,536 dex bytes (-72 KB of the APK). Proof: tools/verify/logger/run.sh HEAD (ICU4J
  79.1 for android.icu), **60/60 IDENTICAL**: 6 zones incl. a US spring-forward and a UK fall-back crossed line by line,
  5 seeds, with and without rotation; negative (UTC forced) 18 DIFFER. Known, left: without desugaring R8's API modeling
  outlines 399 calls to post-24 framework APIs (was 29), +11.8 KB in classes2 -- R8's own choice so API 24-28 classes
  verify; the net is still -165 KB.
- **Three files nothing reads, excluded:** DebugProbesKt.bin (kotlinx.coroutines README: "at no loss of
  functionality"), `*.kotlin_builtins` (12 KB; read only by kotlin-reflect, which is not on the classpath; the dex names
  none), libdatastore_shared_counter.so (10 KB per ABI; DataStore's multi-process counter, R8 removes SharedCounter).
  tools/check/native-exports.sh now fails an APK whose dex loads datastore_shared_counter.
- **R8's hidden settings, read in the AGP 9.5.1 and R8 9.5.29 jars:** every size option of AGP is already on by default
  (fullMode, optimizedResourceShrinking, integratedResourceShrinking "always enabled", strictFullModeForKeepRules,
  useMinimalKeepRules, globalOptionsInConsumerRules.disallowed, proguardAndroidTxt.disallowed); `android.r8.
  optimizedShrinking` is FeatureStage.Removed since 8.11 (no effect); useConditionalKeepRules matters only for layouts (we
  have none). R8's own rules: **`-maximumremovedandroidloglevel 4` adopted** (Log.v/d/i -> 0: every Log.d and Log.i(tag,
  msg) went, -748 dex bytes; the Throwable overloads are not matched by LogMethodOptimizer); `-processkotlinnullchecks` /
  `-convertchecknotnull` 0 (Intrinsics is already gone); Compose trace strings were already removed by R8.
- **What is left is the owner's call, not done:** (1) the GitHub APKs with a compressed .so
  (`jniLibs.useLegacyPackaging = true` for the -PevAbiSplit APK build only; the .aab stays uncompressed for Play):
  6,541,216 -> 4.82 MB deflated, about -1.72 MB per ABI APK and -3.4 MB universal, but Android then extracts the library
  on install (+6.5 MB on the phone) -- the "old" packaging removed on 2026-10-08; (2) CLD2's compact tables: -5.1 MB per
  ABI, ~100 quadgram languages lost; (3) lossy icons. Compressing the tables inside the .so was refused again: 6 MB of
  dirty RAM in the TTS process makes the low-memory killer likelier to stop speech.
- **Checks:** check-all ALL PASS (gradle compile 0/0, lint No issues -- NewApi with no desugaring, minsdk-api 9
  allowlisted); native-exports + 16 KB alignment on the new APKs ok; merged release manifest: the same four permissions.

## THE FOREGROUND SERVICE COMES BACK WITH ANY SCREEN; ONE speak() FOR NEIGHBOURING TEXT OF ONE LANGUAGE (owner, 2026-11-06)
*"background or foreground service abhi bhi sahi karni hai ... kuchh kuchh chijen missing hai"*, *"switching or
fast kar dena hai ... latency bilkul bhi nahin chahie"*, *"varjan name change mat karna jab tak main na bolo"*
(versionName stays **1.1**).
- **Researched first, in AOSP main** (ActiveServices, ServiceRecord, OomAdjuster, TextToSpeech,
  TextToSpeechManagerPerUserService, ActivityTaskSupervisor, AMS) and TalkBack's FailoverTextToSpeech:
  - TalkBack's `new TextToSpeech(ctx, l, engine)` has `isSystem = true`: the SYSTEM binds us
    (`BIND_AUTO_CREATE | BIND_SCHEDULE_LIKE_TOP_APP`, never auto-unbound). A persistent client gives us
    `PROCESS_STATE_IMPORTANT_FOREGROUND` and adj `VISIBLE_APP_ADJ` (100) while TalkBack holds us.
  - **Android 15+, targetSdk 35+ (USE_NEW_BFSL_LOGIC; ours 37):** background `startForeground()` counts only
    `[no-binding]` + `[by-bindings]`. The system binder's REASON_SYSTEM_UID lands in `[in-bind-service]`
    (ignored now), and `canBindingClientStartFgsLocked` skips persistent clients. So **every cold start by
    TalkBack (reboot, update, kill) had "Show persistent notification" refused**, unless battery
    optimization is off (`isAllowlistedForFgsStartLOSP`: the device-idle allowlist). That is exactly the
    owner's 2026-09-17 finding. Android 12-14 (legacy logic) allowed it. And nothing retried it: only
    switching the setting sent a start.
  - **Clear all** kills at once only a background process with no started service; any other is
    `setWaitingToKill` (see the corrected 2026-09-24 note). TalkBack: a failed speak re-creates its client to
    us; **3 failures move it to the next engine** until TTS_DEFAULT_SYNTH changes or TalkBack restarts.
- **Fix 1 (`EvActivity.onResume` -> `restoreForegroundFromScreen`):** switch ON and not foreground ->
  `startService` from the screen (REASON_PROC_STATE_TOP: allowed) -> onStartCommand -> startForeground, and
  the service is STARTED, which START_STICKY needs. One field read when it already runs. **Switching OFF
  now also `stopSelf()`s** (the start used to outlive the switch). Cold starts by TalkBack are still refused
  on 15+ unless battery optimization is off; there is no other exemption for us (no accessibility one;
  BOOT_COMPLETED may not start mediaPlayback on 35+).
- **Fix 2 (`ChunkJoiner`, mixed + multilingual):** neighbouring DETECTED runs whose final language is the
  same are one chunk, text joined as it was. A symbol outside c3.w's Latin blocks (→ ♪ ・ ✓ ★ ...) cut an
  English sentence into three utterances, each with its own synthesis start, AudioTrack and sentence-end
  pause. Locale spans and Specific-language number/punctuation/emoji pieces (types 3/4/5) never join.
  Real core, {hi,en,gu}: "Tap → next", "lua・13 new messages from 7 chats", "Done ✓ Saved", "Sent ✓✓ Read",
  "Music ♪ playing" 3 -> 1; "Hello नमस्ते World" stays 3; 11 texts 24 -> 13 speak() calls. Common ASCII and
  typographic punctuation (’ “ ” • … › ° © ₹) never cut a sentence (measured).
- **A real switch is at its floor on our side:** a named voice on the same engine is one `setVoice`, a voice
  already set is none, the next chunk's language loads while the current one plays (prefetch), and a chunk
  on the same engine is queued ahead. What remains is each engine's own time to first audio. The *Default
  cache stays declined (owner, 2026-10-15).
- **Proof:** `tools/verify/runjoin/run.sh` (lifts the real class, 200,000 random sequences: nothing lost
  or reordered, no join across languages or into a separate chunk, every possible join made; 30.5% fewer
  speak() calls there). Negatives `EV_NEG=nolang|noreset|never|joinsep` all FAIL. speakpipe 200,000 0 differ
  0 hangs; prefetch, voicenow, coldstart, restore, scansched, runlang, chunkiso3, voicelist, langstore,
  readers IDENTICAL / ALL PASS; check-all ALL PASS (compile 0/0, lint No issues).
- **AGP 9.5.0 -> 9.5.1** (released 2026-11-06; lint's AndroidGradlePluginVersion is an error under
  warningsAsErrors, so CI's lint would have failed). Its own jar says Gradle 9.6.0+ (VersionCheckPlugin);
  ours is 9.8.2. **`minsdk-api.sh` now rebuilds a stale androidx classpath**: the cached file named Gradle
  transform jars the AGP update had moved (71 of 89 gone), and every androidx symbol read as "410 calls above
  API 24". When any jar it lists is missing, it asks Gradle again (bootstrap's own task). Negative: a missing
  entry planted -> rebuilt -> passes.

## VERSION 1.1; MULTILINGUAL IS NO LONGER "EXPERIMENTAL"; THE 18 LIBRARY STRINGS STAY, AND PLAY'S TABLE IS WHERE THEY ARE SKIPPED; SDK 37.2 + BUILD-TOOLS 37 (owner, 2026-11-05)
*"XML strings mein m3c_ ... yah Kyon a Raha Hai ... Play Store wala usi ko bhi translate karna Shuru kar dega"*,
*"experimental ... vah Complete table ho gaya hai"*, *"varjan name ... 1.1"*, *"Jo Bhi dependency ... update aaya hai to
update kar dena Sab Kuchh check kar lena"*.
- **versionName 1.1**; `mode_multilingual` = "Multilingual mode" (the only "(experimental)" in the app).
- **The library strings were MEASURED, in the release APK and in the .aab Play reads** (aapt2 dump; the bundle's
  base/resources.pb read with aapt2-proto's own classes): 152 strings = our 134 + 18 of androidx's:
  `tab switch_role state_on state_off selected not_selected state_empty in_progress indeterminate template_percent
  default_error_message default_popup_window_title m3c_dialog m3c_dropdown_menu_collapsed m3c_dropdown_menu_expanded
  m3c_dropdown_menu_toggle androidx_compose_foundation_autofill androidx_startup`. AGP 9.5's optimized resource
  shrinking is ALREADY on (BooleanOption R8_OPTIMIZED_RESOURCE_SHRINKING defaults true, read in the jar), so these are
  only the ones live code reads. They are NOT junk and must not be removed or overridden: 16 are the words the
  accessibility delegate speaks for roles and states (2026-09-04: an emptied popup title made TalkBack say "sub
  panel"), `androidx_compose_foundation_autofill` is the text field's Autofill menu item, and **`androidx_startup` is
  compared at every process start** (AppInitializer.discoverAndInitialize: `getString(R.string.androidx_startup)`
  against each manifest meta-data value "androidx.startup") -- if it is ever translated, App Startup runs NO
  initializer in that language (SettingsPreload, ProcessLifecycleOwner, profile installer, emoji2). Each already
  ships Google's own translations in 85-86 locales.
- **What Play's table sees** (support.google.com/googleplay/android-developer/answer/9844778): it lists "all strings
  in strings.xml files in bundles"; "Any existing translations for these languages will be overridden"; the
  per-string **Translate** checkbox "will prevent that particular string from being translated into any language".
  **The bundle cannot say which strings are ours**: every string, ours and androidx's, has the one source
  `app-mergeReleaseResources-1:/values/values.xml`, and aapt2's Resources.proto `String` carries only its value --
  **no `translatable="false"`, no comment, no `<xliff:g>`** reach Play (measured: `app_name` and the commented,
  xliff-marked `scan_progress` arrive bare). So the 2026-11-03 comments and xliff marks help a human translator, not
  Play. **The owner's step, in Play Console > Grow users > Translations > App strings: untick Translate for the 18
  keys above and for `app_name`.** Nothing in the build can do it.
- **Dependencies, all checked 2026-11-05** (maven-metadata, a direct POM probe of the next versions, Gradle's
  versions API, the SDK's repository2-3.xml, `git ls-remote` for the Actions): only **uiautomator 2.4.0 -> 2.4.1**
  and **platform android-37.2** (stable minor SDK) were new. AGP 9.5.0, Kotlin 2.4.21, Gradle 9.8.2, Compose BOM
  2026.09.00, every androidx library, NDK 30.0.16248370, CMake 4.1.2, build-tools 37.0.0, cmdline-tools 23.0 and all
  seven Actions' majors were already the newest stable.
- **compileSdkMinor = 2** (app and baselineprofile; targetSdk stays 37: a minor SDK only adds APIs).
  install-sdk.sh and bootstrap.sh read the minor and install `platforms/android-37.2`.
- **buildToolsVersion = the catalog's 37.0.0, which the build never used:** AGP took its default 36.0.0 (lint
  model bootClasspath: build-tools/36.0.0/core-lambda-stubs.jar) while CI installed 37.0.0; now 37.0.0/... is there.
- **Checks:** check-all ALL PASS (gradle compile app + androidTest + baselineprofile 0/0, lint No issues); release
  APKs (split + universal) and .aab built with a throwaway key (deleted): exports, 16 KB ok; versionName 1.1; the
  same four permissions. No native change, so no PGO run.

## A CLOCK TIME THAT ENDS A TEXT IS READ IN ENGLISH UNDER "AUTO LANGUAGE"; MID-SENTENCE TIMES AS BEFORE (owner, 2026-11-04)
*"Select language for reading numbers ... auto per rakha hai ... WhatsApp per ... 10:23 ... Hindi text chal raha hai to
timing bhi Hindi mein hi bol deta hai ... timing jo hai vah English mein hi hona chahie"*, then *"sirf Hindi ke liye
mat fix karna ... sabhi language ke sath fix ho jaaye"*, and after the first version (07a41ef) made EVERY time
English: *"bich wala ... jaise tha pahle ... sirf aur jo last mein problem kar raha tha ... bus usi ko hi fix karna
tha"*. docs/INVARIANTS.md **#33**. **Do NOT widen it back to every time.**
- **Measured first** (real core, probe): "Auto language" gives a number the type of the nearest text BEFORE it
  (`surroundingType` = `c3.d0.k`), so "नमस्ते कैसे हो, 10:23 am" was one Hindi chunk "नमस्ते कैसे हो, 10:23" and English read
  only "am"; the same in every script (probe over 21 enabled languages).
- **The rule (`buildMixChunks`, `endingClocks`, no language list anywhere):** under number mode 0 only, a number
  segment that is nothing but clock times (`isClockTimeText`: `[0-9]{1,2}:[0-9]{2}(:[0-9]{2})?`, or a pair/range with
  spaces/ASCII punctuation between) that ENDS A TEXT -- text (type 1/2) before it and, past numbers, punctuation and
  emoji, nothing or text of the OTHER type after it ("10:23", "10:23 am", "10:23, Read") -- is **type 1**, Latin text,
  in `originalTypes` too. Mix/multilingual: detected with the Latin text beside it or, alone, script 0 = the Latin
  preferred language (English for the owner); dual: "en". All decided before any is changed.
- **Exactly as before:** a time with the same type of text on both sides ("कल 10:30 बजे मिलते हैं", "10:00 - 18:00 तक"),
  a time with no text before it ("10:23 नमस्ते", "10:23" alone), every other number, Primary/Secondary/Specific.
- **Times in a script's own digits** (`nativeClockLengthAt`; CLDR 48.2 `defaultNumberingSystem`: Marathi/Nepali,
  Bengali/Assamese, Urdu-India/Persian, Burmese write "१०:२३"): cut out as an ASCII number segment ONLY when it then
  ends a text -- segments are worked out with every such time cut out, then again without the ones that do not end a
  text, until each one still cut out does. A middle one ("काल सकाळी १०:३० वाजता") keeps its digits and its voice.
- **Known, stated:** an AM/PM word in the text's own script AFTER the time ("ص"/"م", Kannada "ಪೂರ್ವಾಹ್ನ") makes the
  time a middle one (as before); one BEFORE it ("上午10:23", Tamil "முற்பகல் 10:23") does not. Not times: "2:1",
  "123:45", "10:23.5", "1:23:45:67", "+05:30", "कल१०:२३", Assamese "১০.২৩".
- **Proof:** segmenter (AutoTTS reference plain + the rule written independently in Java, `-Dev.clock`) 202,176 cases,
  7,272 by design, IDENTICAL except the known '£' (270); negatives `EV_NEG=noclock|anywhere|nobefore|noputback|
  nonative|widehour|norange` all FAIL (6,408 / 6,480 / 1,440 / 3,024 / 3,888 / 432 / 1,224). corebytes vs 517315d
  (no clock rule): 12,864 of 1,035,840 differ, ALL mix/dual, number mode 0, a text whose time ends it; auto mode and
  fold/window 0; every mid-sentence text identical. stress 81/0 wrong; onecall 0 differ (+24 by design); PGO --update
  ALL PASS (1,061,438 plain == PGO, both ABIs, ASan+UBSan clean); check-all ALL PASS.

## AN INTERRUPT ALWAYS LANDS: FOUR LOST-STOP WINDOWS CLOSED; RESEARCH BEFORE ANY FIX (owner, 2026-11-04)
*"jaldi-jaldi swipe karta hai to ... pahla wala text bolna jari rakhta hai fir dusra wala text bolata hi nahin hai
jab tak pahla wala text band nahin ho jata ... kabhi kabhar"*, *"TTS ke pass text jaldi pahunch nahin raha ...
latency bilkul bhi nahin chahie"*, and HARD RULE 13 (research first). docs/INVARIANTS.md **#32**, invariants.sh **#30**.
- **Researched first, in AOSP's own source** (TextToSpeechService, PlaybackSynthesisCallback; identical in
  android-7.0.0_r1, android-10.0.0_r1 and main) and TalkBack's (FailoverTextToSpeech: QUEUE_DESTROY/QUEUE_FLUSH
  interrupts, onBeginSynthesis not overridden): `playImpl` sets `mSynthesisCallback` and only then calls our
  onSynthesizeText; `stopImpl` calls `callback.stop()` then our `onStop()` as soon as that callback is set;
  `PlaybackSynthesisCallback.start()` answers `errorCodeOnStop()` once stopped, before any AudioTrack.
- **The reported bug:** the reader's next swipe could run our onStop() before onSynthesizeText's first line, and that
  line reset isStopped/isFlushed: the stopped text spoke to its end and the next waited in AOSP's queue behind it.
  Now onStop counts (`stopsSeen`), the end of every onSynthesizeText records it (`stopsAtLastEnd`, in the wrapper's
  finally), and the reset -- generation bump included, ONE syncLock entry -- notices a stop in between and asks the
  callback with `start()`: stopped -> ends at once, unheard; fresh (a late stop of the utterance before) -> spoken,
  one AudioTrack on that rare path only.
- **Three more windows, same family:** (1) onStop read speakingPkg BEFORE releasing, outside the monitor; a chunk
  between its last check and `speakingPkg = pkg` played with nothing to stop it -> every speak (speakChunk and
  queueNextAhead) now COMMITS under syncLock (flags + generation, then speakingPkg) and onStop counts, releases and
  reads speakingPkg in that same monitor entry (chunk queue cleared before the wake); (2) the stop thread could take
  speakLock before the speak -> after the speak, `isFlushed` means stop again (stamped; a newer flush skips it);
  (3) a chunk not stopped in time could fail after the next utterance began and its listener's endSynthesis ended
  THAT one -> handOver ends only its own generation. Plus: after an interrupt the first-chunk language load is skipped
  (preflightLanguage, auto, none), so the reader's next utterance is not behind binder calls for a dead one.
- **Proof, tools/verify/speakpipe** (extended: AOSP's one-at-a-time queue, a stoppable fake callback, four interrupt
  windows), 200,000 scenarios vs 87e2aa8+a2a1d6e (HEAD), **0 differ**: stopped text heard after its interrupt old
  7,782 / 1,905 / 3,287 (18,512 s / 1,431 s / 2,628 s) -> 0; next utterance held behind a stopped one old 8,141
  (20,360 s) -> 0; an utterance ended while its audio played old 356 -> 0; silence between chunks identical. Negatives
  `EV_NEG=nogap|nocommit|nosecond|nogenguard` all FAIL; the old ones (noflushgen, nodone, start, nopost) still FAIL.
- **Latency, measured:** the native core is 0.05 ms for a 165-character label in one call (latency harness), 0.40 ms
  at the 4000-character ceiling -- not the delay. The delays on our side were these lost stops (up to a whole old text
  in front of the new one) and the dead utterance's language load; both gone. What remains is each engine's own
  time to first audio.
- **Checks:** check-all ALL PASS (gradle compile 0/0, lint No issues), invariants #30 (+5 selftest negatives; #27's
  onStop negative updated), selftest EVERY CHECK FIRES.
- **selftest.sh committed into the real repo AGAIN** (an EV_WORK whose parent did not exist; the 2026-10-22 guard was
  lost with the build-981 restore): undone with `git reset --soft HEAD~1`, nothing lost. Guard back: it makes the
  parent, stops on a failed copy, refuses to run in the real repo, and copies without tools/.cache and build outputs.
  Negative `EV_WORK=/proc/x` stops it (exit 1, no commit).

## ONE ROW PER LANGUAGE; NOTHING TICKED UNTIL TICKED; HINDI/MARATHI/NEPALI AND KEYBOARD LETTERS; ABOUT'S OWN WORDS UNTRANSLATED (owner, 2026-11-04)
*"Chinese language ... user setup nahi kar pata hai Baki Sabhi languages dekh lena"*, *"yah do language do Roj wala
... Jahan Jahan per bhi problem ... Sab fix karna hai"*, *"jab tak ... checkbox ... check Na lagaen tab tak ...
configuration wale screen Mein Nahin aani chahie"*, *"copyright or developer name ... x m l Mein vah chijen Nahin aani
chahie"*, *"voice setup wale Mein ... swiping"*, *"Pahle yah check kar lo text chunking ... Uske bad fix karna"*.
- **Chunking was checked first and is NOT the cause** (suite held-out, real processDirect + CLD2): the chunks named
  together equal the whole text named at once for all 18,305 one-language texts under every number/punctuation/emoji
  mode, and for 4,800 two-language messages with a stop between (0 differ each); with no stop between, 5-17 of ~4,800
  differ either way (a punctuation chunk's edge moves CLD2's input by a character).
- **One row per language** (`LangStore.rebuildFromScan`, `dualLangList`, `loadLanguages`). Every setting is keyed by the
  three-letter code, but rows were de-duplicated by the DISPLAY NAME, so one code under two names (Google's zh_CN
  "Chinese" + a three-letter engine's zho_CHN "zho" or cmn/hak/gan/lzh; de + deu; nb + nob; ff + ful; every code
  Locale cannot convert -> "zxx") was two rows over one `<code>_disabled`: saving wrote the other row's flag last, and
  onRowToggled changed the first row of the code, so such a language could never be ticked. Now a voice whose code
  has a row joins it, and the row's name comes from the code's two-letter language (`languageListName`, `twoLetterOf`
  = Locale.getISOLanguages), so it no longer depends on which engine was scanned first. A voice whose OWN name another
  code took is still left out, as before. `tools/verify/rebuild` rewritten (ref 87e2aa8): voices with two-letter codes
  give the same list field for field; any voices: no code twice, every code still listed with the same settings and
  at least the same engines, every voice in its row, flags written exactly where they changed; Chinese (zh_CN,
  zho_CHN, cmn, hak, zh_TW): before 4 rows (Chinese, cmn, Hakka Chinese, zho), now 1 "Chinese" with all three engines.
  16,002 cases ALL PASS; negatives (old dedup, no write) FAIL.
- **Nothing ticked until ticked.** rebuildFromScan decided "never ticked = cleared, the mode's languages ticked" in
  memory, then called persistDisabled() -- the flags of the list in memory BEFORE the rebuild. A fresh install's
  first scan saved language_N with no `_disabled` key, the next process (the TTS service a screen reader starts) read
  them all as ticked (loadLanguages' default), and its next rebuild saved "ticked" for every one: the whole phone in
  Configuration. Now the rebuild writes the flags it decided, for each language whose stored flag was missing or
  changed. **A phone already in that state keeps it: Add language -> Clear all once (or reinstall).**
- **About's own words are in AboutActivity.kt** (`ABOUT_PART_OF`, `ABOUT_DEVELOPER`, `ABOUT_THANKS`, `ABOUT_TELEGRAM`,
  `ABOUT_COPYRIGHT`), never in strings.xml: Play's app-strings translation would translate them. 134 strings remain;
  the page's labels (About, Version, About this app, Read user guide) are still translated.
- **Voice setup swipes again** (670d9a2's patch re-applied: Modifier.draggable, `SWIPE_THRESHOLD` 48dp shared from
  MainActivity.kt, leftwards = Next; sliders/dropdowns keep their own drags; Previous/Next stay).
- **Detection, three measured changes** (real core + CLD2, suite held-out half, base 87e2aa8):
  1. *Devanagari letters* (gen_tables.py `TEXT_NEVER`, `CLDR_MISSES` "mr" ॲ, `JOINED_NEUTRAL_AFTER` ॅ after ा): letters
     CLDR's MAIN set gives a language whose texts never write them -- chosen on the TUNE half (0 texts, a sibling 1%+),
     checked on the held-out half: hi ळ ङ ॅ (Hindi's own ॅ is after ा, "अनलाॅक", and says nothing there), mr ङ, ne ऑ ळ
     ॅ ॉ; Marathi writes ॲ, which CLDR gives no language. Alone: mr 89.67 -> 91.18%, ne 88.89 -> 89.46, hi equal,
     nothing worse anywhere.
  2. *Hindi beside Marathi or Nepali* (`kCloseScoreLog` -0.1, `cld2HintedScore`, cached): a sentence CLD2 calls Hindi
     is Marathi (Nepali) when CLD2's score for it, hinted as Marathi (Nepali), is above e^-0.1 of its score hinted as
     Hindi (Hindi texts: median e^-1.5; Marathi texts CLD2 calls Hindi: e^-0.14), and NOT sure -- the context reads it
     where one is set, so a Hindi page keeps its labels. CLD2's own numbers, no table of ours.
  3. *Keyboard letters* (`kbCounterparts`, `kKeyboardWords` 2): ي ى ك and ی ک stand for each other only where CLD2,
     reading the whole sentence, reliably names the language they ruled out (2+ lettered words); such a sentence's
     words do not switch away on those letters. Counting them both ways everywhere was best on keyboard text (94%)
     and worst on mixed text (Urdu+Arabic with no stop between 85.3 -> 62.7%): not taken.
  Together: one text alone 97.04 -> 97.69% (mr 89.67 -> 93.65; ne 88.89 -> 91.17 / 91.64; hi 99.81 -> 99.25 with mr,
  99.44 -> 98.23 with mr+ne, 99.63 -> 98.88 with ne -- labels alike in all three; ar one text, "لكل فرد حق", CLD2 says
  Urdu); two-language messages 93.72 -> 95.04 (hi+mr 84.67 -> 88.33, hi+mr+ne 83.11 -> 87.22, hi+ne 87.00 -> 91.67);
  texts one after another P 0.1 98.02 -> 98.52 (mr 93.23 -> 95.32, ne 93.86 -> 96.82, Hindi equal but one text of 580
  with mr), P 0.3 96.91 -> 97.38 (Hindi equal or better; Arabic one text in two sets); no stop between, equal or better;
  keyboard-typed held-out texts: Persian with ي ك 71.03 -> 87.71%, Arabic with ی ک 39.65 -> 75.68, Urdu with ي ك
  72.84 -> 73.70. The owner's {hi,en,gu}: every script one language, none of this runs.
- **What stays wrong, plainly:** a label spelled alike in Hindi and Marathi/Nepali (no evidence: alone it may go
  either way, in a stream the context decides); short Marathi/Nepali with nothing CLD2 can score apart; keyboard text
  of one word; Norwegian (CLD2 "no" -> nor, Google's voice nb -> nob), Filipino (tl/fil), Javanese (jw/jv): set up
  fine, but detected text names the other code.
- **Harnesses:** corebytes vs 87e2aa8 (now built with the REF's own headers -- it had compiled the old core against
  whatever headers an earlier run left in its work dir): 526 of 895,440 differ, ALL in {en,hi,mr}: two
  words written alike in Hindi and Marathi ("गुजराती", "नंबर") read alone are Marathi now (kCloseScoreLog); {hi,en,gu},
  {en,ar,ur,fa} and every other set 0; onecall 0 differ + 24 by design; devanagari
  64/64; allscripts 62/0; stress 0 wrong; segmenter only the known '£'; normalizer, scriptfamily, langcodes IDENTICAL;
  PGO --update ALL PASS (917,754 plain == PGO, both ABIs, ASan+UBSan clean); langstore, persist, settingsread,
  voicelist, uilists, enginefinder IDENTICAL / ALL PASS; gradle compile 0/0.

## BUILD 981 IS THE BASE AGAIN; A SHARED SCRIPT IS NAMED SENTENCE BY SENTENCE; EVERY UI STRING IS IN strings.xml (owner, 2026-11-03)
*"build 981 wala source code Lo ... Jo current kam kar rahe the vah Chhod do"*, *"Arabic wala Shabd Urdu wala TTS per
Chala Jata Hai ... chanking mein problem hai ... vah Hata Do ... uski Jagah per Kuchh smooth wala"*, *"isko is built ko
Ham publish Karenge"*, *"user interface ki jo strings Hai vah Hamen XML mein rakhni hai ... Play Store ... automatic ...
Jo faltu ke x m l Ban rahe hain usko mat rakhna"*.
- **The tree is build 981's (d80a764, 2026-10-16) again, plus what this section lists.** CLD2 (full tables) is the
  detector. There is no ML Kit, no word-and-ending model, no langblend/ortho/letters_rare, no kUniAttach mark rule in
  the core, and no INTERNET (981 never had it). **Every section below dated 2026-10-20 to 2026-10-29 is HISTORY**: the
  code it describes is not in the tree (nor its harnesses: allchars, automode, langsuite, mlkit, no-network). Taken from
  after 981: AGP 9.5.0 + Gradle 9.8.2 (981's AGP 9.4.1 fails lint now that 9.5.0 exists), DataStore 1.3.0, tracing
  2.0.5, kotlinx-serialization 1.12.0, gen_tables.py with CLDR's exemplar letters (`kUniSharedLangs`,
  `kUniLetterLangs<slot>`, `kUniJoinedNeutral`, new `kUniMark`), and the unicode harness's dump.cpp/reference.py.
  Postponed by the owner (later): the core in Kotlin (#47-49), Add-language redesign (#52). (Chinese not selectable, #51: fixed 2026-11-04, one row per language -- see above.)
- **What 981 got wrong:** a run of a script that two or more ENABLED languages write was named alone, one CLD2 call
  per run, each chunk on its own. An Urdu sentence and an Arabic one in one message got one voice, a short run fell to
  the script's first enabled language, and a number or comma chunk cut a sentence into separately guessed pieces.
- **Now (`nameSharedSentences`, `chunksSpansFlat`, tts_engine_core.cpp):** processDirect's chunks are named TOGETHER, so
  a sentence is a sentence whatever the segmenter cut. A script one enabled language writes is that language, as
  before (the owner's {hi,en,gu} never reaches the new code). A shared script (slots 1-6: Latin, Cyrillic, Arabic,
  Devanagari, Han/kana, Bengali) is named SENTENCE BY SENTENCE; a sentence keeps one voice from its first word to its
  last. The voice changes only at a sentence end (`kSentenceEnd`: . ! ? ; । ॥ ۔ ؟ ؛ newline ...; an ASCII "." before
  a small letter is an abbreviation, not an end) or where a word's own letters prove another language (Cyrillic,
  Arabic and Bengali scripts only, `lettersSwitchWords`). Each sentence, strongest evidence first: (1) its CLDR letters
  leave one enabled language (Urdu's ٹ ڈ ڑ ں ے ہ ک ی, Arabic's ة ي ك ى, Hindi's danda) = sure; (2) CLD2 on the whole
  sentence names first a language the letters allow, calls itself reliable, and the sentence has `kSureWords` lettered
  words (Devanagari 3, the rest 1 -- CLD2 with flag 0x4000 always says reliable) = sure; (3) else the language the
  script was last read in (per slot, set by the last sure sentence, process-wide, cleared when the language list
  changes); (4) else CLD2's best guess, then the script's first enabled language. A GUEST (a run of a script in a
  sentence where another script has more words: "اخلاق" in a Hindi sentence) is its own text and never takes the
  context.
- **Measured** (scratch harness: the suite's held-out texts through the real processDirect + CLD2; 981 -> now).
  {en,hi,mr}/{en,ur,ar}/... sets: one-language texts 96.70 -> 97.09% (Urdu 98.23 -> 99.72, Arabic 99.63 -> 99.91,
  Marathi 89.76 -> 89.67); a message of two languages, both right, 0.69 -> 93.94% (**Urdu+Arabic 0 -> 99.67**,
  Hindi+Marathi 0 -> 84.67); texts read one after another, P(language changes) 0 / 0.1 / 0.3: 99.71 / 96.23 / 96.64 ->
  99.86 / 98.07 / 96.96 (Marathi at 0.1: 86.94 -> 93.23). Other shared sets (ru/uk(/bg/sr), es/fr/de/pt/it, id/ms,
  bn/as, zh/ja): one-language 89.38 -> 90.13, two-language messages 0.07 -> 77.74, stream 95.61 / 89.79 / 90.42 ->
  97.51 / 91.85 / 92.14. Tried and dropped (measured worse): a sentence taking its neighbour's language (pairs 93.9 ->
  84.3), a one-word neighbour rule, CLD2 alone on short Devanagari (kSureWords 1).
- **What stays wrong, plainly:** a short label spelled the same in Hindi and Marathi follows the context (Marathi
  one-language texts 89.7%); Persian typed with Arabic-keyboard letters reads as Arabic; Indonesian/Malay and the
  Latin set are CLD2's own accuracy.
- **Harnesses on this tree:** corebytes vs d80a764 0 of 895,440 differ ({hi,en,gu} and every one-language-per-script
  set untouched); segmenter only the known '£' text; normalizer, scriptfamily, langcodes IDENTICAL; devanagari 64/64;
  allscripts 62/0; stress 0 wrong. **onecall** (`autottslog/run.sh --onecall`) now counts apart, as "named with the
  utterance (by design)", a shared-script record that processDirect names differently from nativeFoldAndDetect on that
  chunk alone -- 24 cases, all "मार्क" beside English under {en,hi,mr}: alone it takes the context (hi), with the
  utterance it is a guest and CLD2 reads it (mr). Only the language of a span holding a shared-slot letter may differ,
  in an utterance of 2+ named chunks; fold, covered text and latin flags must still agree. Negatives (singleStops
  ignored 3,312, en->de 34,524, Devanagari latin flag 14,208) still fail.
- **Every string the app's SCREENS show or speak is in `res/values/strings.xml`** (owner, same day: *"sirf ... user
  interface Jo application open karne ke bad ... Sabhi screen aur sari chijen ... Baki faltu strings ... Jahan Hai vahan
  per Rahane Do"*): 139 strings (134 since 2026-11-04: About's own words moved to AboutActivity.kt) -- screens, dropdown options ("*Disabled", "*Default" shown translated, stored as is),
  toasts, accessibility names and states, the scan line, the four activity labels (`@string/...` in the manifest).
  Compose reads `stringResource(...)`; a click handler `LocalResources.current.getString(...)` (lint
  LocalContextGetResourceValueCall rejects LocalContext's); formats are positional. **Researched first:** Play Console's
  app strings translation (Grow users > Translations > App strings; Gemini, free) reads `strings.xml` from the app
  bundle -- not raw files, not hand-made `values-xx/` (there are none); developer.android.com's localization guide: give
  translators context (comments above the ambiguous strings) and mark what must not change with `<xliff:g>` (the
  placeholders with an example, "Easy Voice", "Vision Hacks", "Sachin Baria", "Telegram", "\@visionhacks", "Google");
  `app_name` is `translatable="false"`. **Left where they were, on the owner's word (not the app's screens):** the
  persistent notification ("Easy Voice active"), the sentence spoken when a voice has no sample, GetSampleText's
  answer to Android's settings, the log share subject and chooser title (AOSP Intent.createChooser: the title is shown
  "only when the target action is not ACTION_SEND"), log lines, SampleTexts.kt, language/engine names, the helpers' names, and the user guide
  (res/raw/user_guide.txt, the owner's file -- Play does not translate raw files). Menu: "Text to speech settings" and
  "About and help" (were "TTS Settings", "About Easy Voice"). Every resource in res/ is referenced.

## A FAILED ML KIT QUESTION IS NOT KEPT; EVERY LOG NAMES ITS BUILD AND ML KIT'S ANSWERS; VOICE SETUP SWIPES; CI RUNS AGAIN (owner, 2026-10-29) -- HISTORY, see the section above
*"Akela ... Arabic wale TTS ke pass ... sentence Ke Sath ... Urdu ke sath Jata Hai"*, *"detection Ka Tarika change
karo"*, *"Main Jhooth Kyon bolunga ... uninstall Karke latest install Kiya"*, *"next aur previous wala ... swipe"*,
*"work flow Mein Kuchh error ... vah bhi dekh lena"*.
- **What the owner's log showed:** the WhatsApp paragraph's 18 chunks equal build 994's core with NO ML Kit answer,
  and equal build 993's core with ML Kit; between the two only "اخلاق" differs (ar with ML Kit, ur without). The log
  began when logging was switched on, so it had no version line, and GitHub then counted 0 downloads of 994's APKs.
  The owner says 994 (uninstalled, reinstalled): taken at their word -- so ML Kit gave the core no answer there.
- **A failure was kept for the life of the process.** Every ML Kit answer is cached per thread (word answers, stretch
  answers, span names, window answers) and one worked out while ML Kit FAILED (no answer at all; ML Kit always names
  something, "und" at worst) was cached too: one failed reading, and every later reading of that sentence was Urdu,
  while the word alone (another question) was asked afresh and came out Arabic -- the owner's report exactly.
  `t_lidMisses` (INVARIANTS #35 item 8): such an answer is returned and not kept. Measured with an identifier that
  fails the first reading (owner probe `failfirst`): 994's core ur then ur; this one ur then **ar**.
- **Why ML Kit failed on the phone is NOT known**, so the log says it now: **"Logging on: Easy Voice <name> build
  <code>"** whenever logging goes on (the switch, or a process starting with it on), and **"ML Kit: <text> = <tag
  millionths,...>"** for every question while logging is on (each text once per process, the core caches); a failure
  already logged "ML Kit language identification failed: <exception>". Read in the 994 release APK first (dexdump,
  aapt2): mlkitIdentify static (String)String kept; ThickLanguageIdentifier's three natives and
  IdentifiedLanguage(String, float) kept (its native code uses only that constructor); MlKitInitProvider and the
  three registrars in the manifest; the model and both .so stored uncompressed. ML Kit's TaskQueue, ModelResource
  and LanguageIdentifierImpl read for the inline executor (CFR): nothing that fails silently found.
- **On a device, every CI run:** `MlKitCoreTest` (androidTest) sends "ज्ञान के साथ अच्छे اخلاق और जिम्मेदारी भी
  ضروری हैं।" through processDirect -> core -> JNI upcall -> mlkitIdentify -> ML Kit on the emulator, {ar,en,gu,hi,ur}:
  اخلاق ar, ضروری ur, the Hindi hi. It had never run on a device -- nor had OfflineTest's ML Kit check: **the
  accessibility job had failed at lint since build 991** ("A newer version of com.android.application than 9.4.1 is
  available: 9.5.0", AndroidGradlePluginVersion, warningsAsErrors). **AGP 9.4.1 -> 9.5.0** (its VersionCheckPlugin
  wants Gradle 9.6.0+; ours 9.8.2); lint "No issues found".
- **Voice setup: a swipe moves to the next or previous language** (VoiceSetupActivity), the tabs' own gesture:
  Modifier.draggable (no semantics; TalkBack's two-finger swipe arrives as touch), one flick one language at
  `SWIPE_THRESHOLD` (48dp, now shared from MainActivity.kt), leftwards = Next; the sliders and dropdowns keep their
  own drags; Previous/Next stay.
- **Checks:** corebytes vs HEAD 0 of 895,440 (ML Kit never fails there, so nothing else moves); PGO --update ALL
  PASS (918,056 answers plain == PGO, both ABIs, ASan+UBSan clean); check-all ALL PASS (gradle compile app +
  androidTest + baselineprofile 0/0, lint No issues); owner probe: the phone text, phone order {ar,en,gu,hi,ur},
  Hindi non-Latin: اخلاق ar. Merged release manifest: the same four permissions (POST_NOTIFICATIONS,
  FOREGROUND_SERVICE, FOREGROUND_SERVICE_MEDIA_PLAYBACK, DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION).

## A SHARED-SCRIPT WORD INSIDE ANOTHER SCRIPT'S SENTENCE IS ITS OWN TEXT; ML KIT IS ASKED WITHOUT EDGE SPACES (owner, 2026-10-29)
*"اخلاق ... use TTS ke pass Ja hi nahin Raha Arabic wala ... ml kit ka pura documentation padh lo"*. (A return to
CLD2 was asked for and withdrawn within the hour: *"ml kit ke sath Jahan se kam Baki tha ... cld 2 wala bad Mein
Dekhenge Kabhi"* -- ML Kit stays, nothing of CLD2 was touched.)
- **ML Kit's documentation, read** (developers.google.com/ml-kit/language/identification and its Android guide):
  *"Confidence applies to the entire string. ML Kit does not detect multiple languages within a single
  string"*; only the first 200 characters are read; `identifyLanguage` answers at 0.5, `identifyPossibleLanguages`
  lists every language at 0.01+ (what we call), "und" when none; romanized "-Latn" tags only for ar, bg, el, hi,
  ja, ru, zh; no script or per-word API. So ML Kit handles nothing our word-by-word code does: one language per
  text is all it gives, which is why every word and stretch is its own question.
- **Guest words (`nameSharedScript`, INVARIANTS #35 step 7):** in each sentence, the words of a shared script
  with FEWER lettered words than another script are guests; a run of them is cut from the script's other runs
  (`hard`: no path change cost, no stretch or join across) and is not read in the script's context -- its
  letters, then ML Kit's own answer, name it. "ज्ञान के साथ अच्छे اخلاق और जिम्मेदारी भी ضروری हैं।": اخلاق -> ar (ML
  Kit 0.635), ضروری -> ur (ی); line 29: قدر -> ar (0.714), "طور پر مطالعہ کرنا چاہیے" -> ur. A sentence where the
  script has as many words as any other is read as before.
- **The space was the other half:** a run keeps the spaces after its last word, and that one space moved ML Kit:
  "قدر" ar 0.714 but "قدر " fa 0.329 sd 0.306 ar 0.080; "اخلاق " ar 0.575 fa 0.284. `identifyLanguages` (every ML
  Kit question) now leaves out whitespace at both ends.
- **Measured:** the suite's held-out half, every set -- one-language texts, pairs, the stream and words read cold:
  IDENTICAL to HEAD with both changes (nothing there is a guest). Owner probe (expectations now اخلاق=ar, قدر=ar):
  whole text 22 -> 24/24, line by line 22 -> 24/24, each line then its words 188/190 both, word by word 180/190
  both. The two left after a line: اخلاق and قدر read ALONE -- a word with no other script beside it is no guest,
  and the context (Urdu, from the line's ضروری / Urdu words) names it, as designed for a text read a piece at a time.

## ML KIT ANSWERS ON THE ASKING THREAD; PUNCTUATION MARKS FROM CLDR; WHY "اخلاق" IS URDU (owner, 2026-10-29)
*"speed bahut fast chahie ... Jitna fast ho sakta hai"*, *"Unicode detection Aur bhi satik ... karo"*, and
*"اخلاق ... Urdu TTS ke pass Jata Hai"*; then *"Jo test ki jarurat na ho ... vah test Mat Karna"* -- so this
round was compiled (Gradle 0 errors / 0 warnings) and invariants-checked, not put through every harness.
- **Speed:** the ML Kit client is `getClient(LanguageIdentificationOptions.Builder().setExecutor { it.run() })`.
  Read in ML Kit's bytecode (common 18.11.0): at default options every identification ran on its own
  `MlKitThreadPool` (ExecutorSelector -> ModelResource.callAfterLoad -> TaskQueue), so each word cost the
  synthesis thread two thread switches (desktop JVM: hand-off and wait 31 us median against 0.3 inline; more
  on a phone); the owner's 16-line text asks 86 words. Now it runs on the synthesis thread, same call, same
  answer; TaskQueue still runs one at a time. `mlkitIdentify` answers "" on the main thread BEFORE asking.
  `preloadLanguageIdentifier` reads the model in at service start (backgroundWork, IO). invariants #16b
  (+2 selftest negatives). Repeated texts are only 4 of 97 asks there, so no extra cache.
- **Marks (`CLDR_MARKS`, gen_tables.py; INVARIANTS #35 step 5):** CLDR's punctuation exemplars, kept only where
  CLDR and the suite agree: "।" never Marathi's, "۔" never Arabic's/Persian's, « » never Urdu's, ZWNJ never
  Arabic's, ¿ ¡ „ (Spanish/German), ’ never Russian's/Bulgarian's, ・ never Chinese's. Measured: nothing worse;
  Urdu/Persian pairs 79.8 -> 80.0, Hindi+Marathi 22.8 -> 23.6, +Nepali 32.8 -> 33.3, Latin set 65.5 -> 65.8%.
  extract_exemplars.py now writes CLDR's punctuation lines too. Owner probe unchanged (24/24, 190/190).
- **"اخلاق" is spelled the same in Urdu and Arabic.** ML Kit alone: ar 0.635, fa 0.199, ur 0.103 -- below the
  0.95/0.99 a lone word needs; its neighbour "ضروری" (ی, Urdu's) and the Urdu lines before make the stretch
  Urdu ("اچھے اخلاق": ur 0.998). Following ML Kit at 0.6 instead drops Urdu/Arabic words 99.5 -> 95.7% (P0),
  98.3 -> 92.0% (P0.5), and sends "قدر" (ar 71%) and "علم" (ar 84%) inside Urdu to the Arabic voice. Not changed.
- **Found, NOT changed (owner's call):** every ML Kit identification also calls Google Play services'
  `TelemetryLoggingClient.log` (language-id-common `zzlk.zzc`: API "mlkit:natural_language", a method key,
  status and latency; no text) unless one failed in the last 30 minutes. It goes to Play services on the phone,
  not over our network (we have no INTERNET).

## NOTHING LEAVES THE PHONE; LETTERS CLDR KEEPS ONLY FOR OTHER LANGUAGES; ASSAMESE READ AS ML KIT READS IT (owner, 2026-10-28)
*"Ham sirf ml kit hi Rakhenge ... Unicode ke through ... internet ki jarurat Nahin Hai ... Har Jagah se internet
Hata dena / firebase ki bhi jarurat na ho to ... Hata dena"*, then: **ML Kit stays exactly as it is** (Gradle +
Kotlin; "native" meant the other things), and *"Jo ml kit language support nahin karta hai vah Unicode script ke
through ... Usi se deduction bnao"*. CLD2 measured and NOT taken back (owner: ML Kit only).
- **Offline (#38):** the manifest removes INTERNET, ACCESS_NETWORK_STATE and datatransport's TransportBackendDiscovery,
  JobInfoSchedulerService, AlarmManagerSchedulerBroadcastReceiver. Read in the bytecode first (transport-runtime
  2.2.6, transport-backend-cct 2.3.3, language-id-common 16.1.0): ML Kit names `CCTDestination.INSTANCE` directly (so
  the library stays -- without it NoClassDefFoundError); the backend is found only through that service's meta-data
  (NameNotFoundException caught: "returning empty list"); with no backend `DefaultScheduler` logs "Transport backend
  'cct' is not registered" and returns BEFORE persist and schedule; every datatransport job runs in
  SafeLoggingExecutor (catches Exception). **Firebase stays only as ML Kit's plumbing** (firebase-components and
  encoders: MlKitComponentDiscoveryService registers ML Kit's parts through them; no Firebase service exists in the
  app). Checks: invariants #38 (+2 selftest negatives), `tools/check/no-network.sh` (CI "Check no network access"
  on every APK before publishing; negatives: a manifest with INTERNET, and build 991's own APK, both FAIL), `OfflineTest` on the emulator (no
  permission, no component, ML Kit names hi and en, an event sent ML Kit's way is refused). Merged release
  manifest: POST_NOTIFICATIONS, FOREGROUND_SERVICE, FOREGROUND_SERVICE_MEDIA_PLAYBACK and androidx's own
  DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION -- nothing else.
- **Letters (gen_tables.py `CLDR_FOREIGN`, #35 step 5):** a letter CLDR gives a language only in its AUXILIARY set
  (not its main alphabet -- asserted), which the suite's texts of that language never write (or only typed on
  another language's keyboard), while a sibling writes it in 1%+: bn ৰ ৱ (Assamese 81/27%), bg ы э ё, uk ъ ы э ё,
  ar پ چ ژ ک گ ی, fa إ ك, ur ة ټ ي أ ه (ي/أ/ه in 34/16/3 of 4,284 Urdu texts, "ليے"), mr the nukta, as র.
  Left alone because texts write them or CLDR's main has them: Persian ى ؤ ة, Nepali nukta and candra, Hindi ळ ङ ऽ
  ॅ, the Latin accented letters. **`kUniJoinedNeutral`:** Bengali's র beside the virama (reph, ra-phala) looks like
  Assamese's ৰ and Android's Assamese strings write it there ("পাছৱর্ড"): there it says nothing; alone it is in
  73.4% of Bengali texts and 0 of 4,038 Assamese.
- **A language ML Kit does not name (#35 step 6):** ML Kit gives all 300 Assamese texts asked "bn", so every ML Kit
  answer restricted to `langs` (word, stretch) gives Assamese just under Bengali's confidence (`readAsNamed`,
  `kMlKitReadsAs`; 0.999999): no lead either way, letters then context decide, Bengali where nothing does. A word
  ML Kit gives 0.99 is not certain between them (`certainWord` guard), and `sure` now also wants e^4 over the
  next (a no-op for every other language: 0.99 already means ln 99 > 4). Sanskrit has no one reading (mr 98, ne
  81, hi 26 of 206): unchanged.
- **Measured** (held-out half, HEAD -> this, scratch tuner; all sets): one-language texts wrong 12.52 -> 9.41%,
  mixed pairs 54.8 -> 62.1%; stream text/word/letter P0.1 90.7/91.7/90.7 -> 95.8/95.6/95.5, P0.5 85.2/91.0/86.3 ->
  89.8/94.8/90.7; words read cold (before their text) P0.5 72.3 -> 77.5%. **bn+as: wrong 50 -> 5.75%, pairs 0 ->
  61.2%, stream P0 0/0/0 -> 100/99.7/99.1**; ur+ar pairs 90.8 -> 95.2, cold words P0.5 93.3 -> 97.7, letters 79.5
  -> 92.6; ru+uk pairs 73.2 -> 75.2; hi+mr 21.5 -> 23.0. One loss: ar+fa+ur+ps 1 text more read in two (Android's
  Urdu "ليے" -> Pashto's voice, since Pashto writes ي and ے). automode vs HEAD: bn+as 67.88 -> 94.63% (0 broke /
  3,363 fixed), ar+fa+ur+ps 3/10, every other set 0 broke; {hi,en,gu} 100/100. corebytes vs HEAD 0 of 895,440;
  devanagari **64/64** (Assamese right now); allchars 464,866/0; allscripts 62/0.
- **The owner's Hindi/Urdu/Arabic/English text** (16 lines, {en,hi,gu,ur,ar}, mix, real processDirect + ML Kit,
  scratch probe `owner/`): whole 24/24 spans right, line by line 24/24, each line then its words 190/190 (HEAD
  too); its words read COLD (next line's words before the line) HEAD 168 -> 182/190 -- the 8 left are words spelled
  the same in Urdu and Arabic ("علم", "العلم") right after the language changed: the context names them.
- **Speed, measured** (desktop, ML Kit's library included): that whole 16-paragraph text 2.3-2.9 ms the first time
  (86 ML Kit answers -- the Arabic-script words; Hindi and English, one enabled language per script, never ask),
  0.3 ms again, one paragraph 0.1 ms; HEAD the same. Nothing left in Kotlin worth moving to C++; the language
  switch's time is the TTS engines' own.
- **What stays wrong, plainly:** Assamese text with neither ৰ ৱ nor anything else of its own (5.75%) is Bengali
  unless the context says otherwise; Hindi/Marathi/Nepali and Indonesian/Malay (their letters are shared); Han
  (zh/ja) letters are still not used (traditional Chinese would need zh_Hant's set; not done).

## THE LETTERS EACH LANGUAGE WRITES, FROM CLDR; LINGUA MEASURED AND NOT USED (owner, 2026-10-28)
*"cldr ka properli jo data hai Unicode ka theek hai sab Kuchh complete karo aur ekadam accurate result chahie"*, and
*"ml kit Na Use Karke main Ling Y use karun"* (Lingua). Unicode data, not a model of ours (#16's check now says so).
- **Data:** CLDR 48.2 exemplar characters (main + auxiliary + index) of the 87 languages of the six scripts 2+
  languages share (gen_tables.py `SHARED_LANGS`), with case forms and canonical decompositions from UCD 18;
  `tools/unicode/cldr/exemplars.txt` (written from CLDR's XML by `extract_exemplars.py`) -> unicode_tables.h
  `kUniSharedLangs` + `kUniLetterLangs<slot>`. Letters and marks of the slot's own script only, no Han ideograph.
  `languageSlot` reads its lists from that table. **`CLDR_MISSES`**: a letter a language's own words write that CLDR
  leaves out -- found by checking every letter each language's texts write against the others': Nepali writes ऱ
  (8 of 4,266 Nepali texts, Android's own strings: "नपुऱ्याउनुहोस्", "गऱ्यो"; Marathi 23 of 4,305). The rest were one
  text each, not letters of the language.
- **Rules** (INVARIANTS #35 step 5, #36): a letter no enabled language claims rules nothing out; a language with no
  CLDR locale (hmn, sm) or no auxiliary set (kk, la, ms) is `open`, never ruled out; ML Kit overrules the letters at
  0.95 for a language they rule out (`kLetterVetoP`); a ruled-out language costs the word path 9 (`kLetterCost`;
  9 and 15 equal, 4 and 2 worse); a stretch takes only a language its letters allow (ML Kit names none of them: the
  words' path, never the alphabet's first); letters that rule the neighbour out keep two stretches apart; letters of
  one language make a text sure (it sets the context); a word whose letters allow one language is read in it.
  Auto/Google window: letters first; 2+ allowed and ML Kit gives none of them anything -> UNKNOWN, the spans decide.
- **Measured** (scratch tuner, held-out half, vs c2ee9f4): no context -- one-language texts read in two 0.63 ->
  0.62%, wrong 9.85 -> 9.75%, mixed pairs both right 58.4 -> 60.9% (ur+ar 88.6 -> 90.8, ar+fa+ur+ps 72.0 -> 76.4,
  ru+uk 68.3 -> 73.2, ru+uk+bg+sr 61.2 -> 67.8, zh+ja 83.7 -> 87.7; hi/mr/ne and id/ms equal); a stream (text / words /
  letters one by one) equal or better at every P: P 0.1 95.3/95.1/95.0 -> 95.5/95.3/95.2, P 0.3 91.1/93.8/91.3 ->
  91.4/94.0/91.7, P 0.5 88.7/94.3/90.0 -> 89.1/94.5/90.2 (ur+ar P 0.3 97.9/99.5/97.9 -> 98.2/99.6/98.5). Auto mode
  (automode vs HEAD): **0 broke, 83 fixed** (ru+uk+bg+sr 93.91 -> 94.12, zh+ja 98.62 -> 98.77, ru+uk 97.75 -> 97.81,
  ar+fa+ur+ps 97.73 -> 97.77). urar probe: the Arabic label "الإعدادات" right after Urdu text -> Arabic now (was the
  failure written up below); "ٹ" -> Urdu, "ى" -> Arabic, "ب" -> context. corebytes vs HEAD 0 of 895,440 (the owner's
  {hi,en,gu} untouched); devanagari 63/64 (Assamese, as before).
- **Two faults the first version had, found by automode, fixed:** CLDR gave ऱ to Marathi alone (two Nepali UI
  strings read as Marathi), and when ML Kit gave none of the allowed languages anything the window took the
  alphabet's first ("Мы арабы": ML Kit says Kyrgyz, the letters allow ru and bg -> bg).
- **What stays wrong, plainly:** Assamese beside Bengali (CLDR's Bengali auxiliary set lists ৰ ৱ, and ML Kit has no
  Assamese); Devanagari letters say little (ऱ Marathi/Nepali, ॠ ॡ ॢ ॣ Sanskrit) and Latin little; Indonesian/Malay
  unchanged; a text spelt the same in two languages.
- **Lingua (pemistahl/lingua 1.2.2, JVM), measured and NOT adopted:** the same 16,233 held-out texts, each detector
  restricted to the set's languages: Lingua 88.4% (its low-accuracy mode 79.2%) against ML Kit's 90.1%; it has no
  Nepali, Pashto, Sindhi, Assamese or Sanskrit (0% there); its models preloaded (desktop JVM heap): ur+ar +77 MB,
  hi+en+gu +29 MB, en+ru+uk+bg+sr +144 MB, every language +1,450 MB and 8.4 s; the jar is 80 MB (every model), the
  APK would grow by about 75 MB. The owner's call if wanted anyway.

## EACH LANGUAGE TO ITS OWN VOICE INSIDE A SHARED SCRIPT: WORD BY WORD, CONTEXT FOR LETTERS (owner, 2026-10-28)
*"Urdu ke liye alag TTS ... Arabic ke liye bhi alag ... multi language Mod"*, then *"jo bhi language Ke Jo Bhi
characters ho ... Jo TTS set kara hai use TTS ke pass hi Jana chahie Ek single character bhi"* and *"100% ... Bhale hi
FIR uski lipiyan ... sem ... accurate result chahie 100%"*. Still ML Kit + Unicode only, no model of ours (#16).
The cause of "only the Arabic voice reads": ML Kit names ONE language for a whole text, and a script shared by 2+
enabled languages was one decision per sentence -- an Urdu sentence and an Arabic one in one message got one voice.
- **`nameSharedScript` (INVARIANTS #35)**: (1) every word of the script asked of ML Kit (cached), a Viterbi path
  (0.5 x ln p per word; a change costs 4 between words, 0.5 after ؛ ؟ ۔ । . ! ? newline ...); (2) each stretch named
  by ML Kit on its whole text, neighbours kept apart only when both are confirmed (e^2.3); (3) **context**: one
  stretch ML Kit is not sure of (sure = 3+ letters, 0.9+, e^4 ahead; one word only at 0.99) takes the language its
  script was last read in (`scriptContext`: the last text of 2+ words or a sure one; per script; a new language list
  clears it) unless ML Kit leads it by e^3 (2+ words, or one word at 0.95); (4) **certain words**: a word ML Kit
  gives 0.99 (2+ letters) is read in that language even inside another's sentence (the sentence keeps its name).
  Mix and multilingual mode (the span path); auto/Google mode's window detector is unchanged.
- **Why context, and why not ML Kit for letters, measured:** ML Kit on single letters is noise -- "ب" zh 0.885,
  "ع" names neither Urdu nor Arabic, "ل" ar 0.920 (a letter Urdu writes too); on short words it errs (Urdu "اقوامِ"
  ar 0.69, Marathi "मध्ये" hi 0.59). Even ML Kit's SURE answers on whole texts are wrong 0.75% of the time (Russian
  "Хранилище устройства" bg 0.992, Nepali "तिमीले खाना खायौ?" hi 0.986). A letter has no language; the text it came
  from does.
- **Measured** (scratch tuners over the suite's held-out texts; the owner's {hi,en,gu} never reaches this code):
  mixed pairs (two texts of two languages) both right 0% -> 58.4%, **Urdu+Arabic 0 -> 88.6%**; one-language texts
  read in two 0 -> 0.63% (**Urdu/Arabic 0**); a stream read one after another, right for whole texts / their words
  one by one / their letters one by one: all sets P(change) 0: 93.3/76.2/44.7 -> 98.9/98.9/99.1, P 0.1:
  91.1/70.3/45.6 -> 95.3/95.1/95.0, P 0.5: 91.1/68.9/44.6 -> 88.7/94.3/90.0; **Urdu+Arabic P 0: 99.7/97.5/95.2 ->
  100/100/100**, P 0.5: 99.0/89.7/68.5 -> 97.4/99.7/99.0. One Arabic word inside an Urdu sentence: its own voice
  19.8% (when ML Kit is 0.99 sure), the rest of the sentence untouched 99.2% (as before).
- **What stays wrong, plainly:** a short text right after the language changed (Arabic label "الإعدادات" right after
  Urdu text is read in Urdu: ML Kit gives it only 0.84); a text written the same in two languages has no language;
  Assamese beside Bengali (ML Kit has no Assamese); ML Kit's own confusions of close languages on short texts
  (Indonesian/Malay, Hindi/Marathi/Nepali). "Quick character read" ON sends a lone character to the preferred voice
  by its own definition -- keep it OFF for per-letter voices.
- **Proof:** urar probe through the real processDirect: Urdu۔ Arabic. -> ur|ar; no separator -> ur|ar; Urdu with an
  Arabic quote -> ur|ar|ur; one Arabic word ("المهمة") inside Urdu -> its own voice; every word and letter of an
  Urdu then an Arabic sentence read one by one -> 100% its own voice. devanagari 63/64 (was 62; Assamese the one).

## ML KIT IS THE LANGUAGE IDENTIFIER; THE APP KEEPS NO MODEL OF ITS OWN (owner, 2026-10-28)
*"Main original ml kit use karna chahta hun ... directly Gradle mein ... Kotlin mein ... yah model wala ... bahut
bada ho jata hai"*, then *"Hamen koi model rakhna hi nahin ... ML Kit use karenge har jagah ... aur Unicode use
karenge ... yah sab model yah sab jhanjhat hi nahin rakhenge"*. **The sections below that describe the word-and-
ending model, the letters/ortho rules, the context, langblend.h or "the model ML Kit runs" (langid.h) are HISTORY.** (Which letters each language writes came back the same day as Unicode's CLDR data -- the top section -- not
the learned letters.tsv.)
Do NOT bring any of them back: `invariants.sh` #16 fails on a model header or function (selftest: two negatives).
- **Gone:** langnb.h (16.3 MB of tables), langblend.h (letters, orthoSegment, rare-letter veto, context, kBlendC),
  langhan.h, langid.h + langid_model.h (our copy of ML Kit's network); tools/langid/ (train_nb.py, gen_model.py,
  gen_han.py, nb_model.tsv 49 MB, letters/ortho tsv, mediapipe sources, fetch_train.sh); tools/verify/langid (port vs
  ML Kit), tools/verify/mixedscript (ortho cuts), langsuite's Python mirror (combine.py). INVARIANTS #33 (veto half),
  #34 and #37 retired; #16, #35, #36 rewritten.
- **Now (tts_engine_core.cpp):** the script is Unicode's (unicode_tables.h). A fixed script, or a shared script ONE
  enabled language writes, is that language with no call at all -- **the owner's {hi,en,gu} in mix mode never asks ML
  Kit.** Where the text must name a language: a span of a script 2+ enabled languages write -> the one ML Kit gives
  the most (identifyPossibleLanguages, default 0.01), else scriptLanguageFallback (AutoTTS's); a span of a shared
  script none enabled writes -> ML Kit's most likely of that script, else "un"; an auto/Google window -> ML Kit's
  most likely among languages that write the window's letters, 2+ enabled of that script -> the most of them
  (UNKNOWN if none), else only at ML Kit's 0.5. (The "one script, one sentence, one decision" rule that stood here
  was replaced the same day by word-by-word naming + context: section above, #35.)
- **The call:** Gradle `com.google.mlkit:language-id:17.0.6` (catalog `mlkitLanguageId`); Kotlin
  `EasyVoiceTtsService.mlkitIdentify(text)` (one lazy client; Tasks.await, never on main; answers "tag
  confidence-in-millionths" lines, integers so no locale reads them; proguard keeps it); C++ `jniIdentify`, installed
  by `JNI_OnLoad` -> `installLanguageIdentifier` (GetStaticMethodID), behind the hook `evSetLanguageIdentifier
  (EvLidFn)`; the per-thread answer cache stays. ML Kit's own Java keeps the first 200 UTF-16 units of a text
  (javap: LanguageIdentifierImpl, String.substring) and passes String.getBytes(UTF_8).
- **What ML Kit brings (its AARs' manifests):** `INTERNET` + `ACCESS_NETWORK_STATE` for Google's datatransport usage
  logging (device and app info, performance, the identified languages -- never the text; HTTPS; ML Kit's "Prepare
  for Google Play's data disclosure" page), a JobService, a receiver, MlKitInitProvider, component discovery,
  GoogleApiActivity, AppCompat. **Play Data safety now has to declare it.** Removing INTERNET (manifest
  `tools:node="remove"`) would stop the logging: the owner's call, offered.
- **Desktop ML Kit for the harnesses -- `tools/mlkit/`:** `build.sh` (sourced) fetches the AAR (sha256-pinned) and
  builds the bionic shim (bionic.c, log.c) its x86_64 library needs; `host.c` = `evmlkit_load` / `evmlkit_identify`
  (EvLidFn's signature; mirrors Kotlin + ML Kit's Java exactly: 200 UTF-16 units, lone surrogate '?', 0.01,
  millionths); `mlkit.h` `installMlKit()` (weak `evSetLanguageIdentifier`, so an older core ignores it). corebytes,
  allchars, allscripts, automode, devanagari, latency and langsuite install it. The PGO driver (static android
  binaries) has none: those paths train as "no answer".
- **Measured (ML Kit's own library):** langsuite held-out 35,212 (2+ enabled share the script): **97.1% -> 90.0%**
  (hi+mr: mr 84.9; hi+mr+ne 86.3; hi+ne 90.6; id+ms 77.4; es/fr/de/pt/it 93.8; ru+uk 97.1; ru+uk+bg+sr 92.6;
  ar+fa+ur+ps 96.6; ur+ar 99.4; ur+fa 97.1; zh+ja 98.2; **Assamese beside Bengali 0%** -- ML Kit has no Assamese, and
  no Sanskrit either). Auto mode (automode vs HEAD, a stream grouped by language): {hi,en,gu} 100 / 100, hi+en 100,
  ur+en 99.95 both; shared-script sets drop (en+hi+mr 99.95 -> 93.38, en+id+ms 99.32 -> 77.60, en+bn+as 99.99 ->
  67.88). corebytes vs HEAD: 1,396 of 895,440 differ -- {hi,en,gu} mix 0; auto 4, all one letterless span of an
  unenabled script named "un" where the model named "sd" (same voice); the rest shared-script sets. devanagari 62/64
  (नवीन चॅट -> hi, Assamese -> bn). allchars 464,866 / 0 wrong / 0 dropped / 0 split; allscripts 62/0; langcodes
  IDENTICAL 312; segmenter only the known '£' (270); scriptfamily IDENTICAL; PGO --update ALL PASS (918,056 plain
  == PGO); latency 10,620 chars 0.75 ms one call (ML Kit included, desktop).
- **Also gone (2026-10-28), the page warming:** image_warm.h (a worker that read the library's pages in at load and
  back after an eviction; `nativeRewarmTables`, its JNI entry and the Kotlin call per utterance) and
  tools/verify/warmtables: it existed for the detector's tables, and the read-only image is 69 pages now (cold first
  read of every page 0.02 ms). RegisterNatives binds 6 methods.
- **The upcall, proven in a real JVM:** `tools/verify/registernatives` checks the core's GetStaticMethodID name +
  descriptor against the compiled class (static mlkitIdentify(String)String found), then loads the core in a JVM
  whose stand-in class answers like ML Kit: {en,hi,mr} Hindi -> hi, Marathi -> mr through jniIdentify (2 asked);
  negative `EV_NEG=noupcall` FAILS.
- **Size, measured (signed release build, throwaway key, deleted):** libeasyvoice.so arm64 16,885,584 -> **211,912**
  bytes, armeabi-v7a 16,858,404 -> **160,736**; ML Kit adds liblanguage_id_l2c_jni.so (arm64 1,019,552, v7a 609,628;
  16 KB aligned on arm64) and tflite_langid.tflite.jpg 315,520, plus its dex. APKs: arm64 **3,796,620**, armeabi-v7a
  **3,337,562**, universal **4,616,175** (build 987: 4,143,923 / 4,084,440 / 6,378,706; with the every-feature model
  they would have been ~18.8 / 18.7 / 35.7 MB). native-exports and 16 KB (ELF + in-APK offset) pass.
- **ML Kit's own dependencies raised to their newest SAME-major release** (constraints, catalog): play-services-base
  18.5.0 -> 18.11.1, -basement 18.4.0 -> 18.12.0, -tasks 18.2.0 -> 18.4.1, fragment 1.5.4 -> 1.9.1, drawerlayout,
  loader, customview 1.0.0 -> 1.2.0, viewpager -> 1.1.0 (each AAR + pom read: minSdk <= 24, nothing newer needed, no
  permission or component). Left as ML Kit brings them: datatransport 2.x and Firebase components / encoders /
  annotations -- their next majors are API changes (lint flagged a firebase-annotations 18.0.0 pin, so none is pinned).
- **Checks:** gradle compile 0/0, lint "No issues found", minSdk check (classpath regenerated: Gradle's
  androidx-classpath.txt now holds ML Kit's jars), check-all ALL PASS, selftest EVERY CHECK FIRES (40 negatives).
- **Owner's call, offered:** (1) drop INTERNET so nothing leaves the phone; (2) a small no-model rule (a span ML Kit
  is unsure of takes the script's last sure language) to win back shared-script streams.

## THE WORD-AND-ENDING MODEL HOLDS EVERY FEATURE IT LEARNED; ML KIT'S OWN MODEL IS UNCHANGED (owner, 2026-10-27, latest)
*"agar Bada model accurate Hai To properly accuracy ke liye Bada model Bhale Hi Bada Ho but accuracy Mujhe complete
chahie"*, then *"ml kit ka Bada model ki hi baat kar raha hun"*. Runs only where 2+ ENABLED languages share a script;
the owner's {hi,en,gu} hears nothing new (corebytes vs HEAD 0 of 895,440).
- **ML Kit's own model has ONE size**: language-id 17.0.6's graph (langid_model.h, 0.33 MB) is used whole; Google
  ships no bigger one. What has sizes is the word-and-ending model beside it, and that is the one made biggest.
- **Measured first** (research mirror, no context, the suite's held-out half, then the halves swapped): the shipped
  60k/40k/30k/40k/20k (MINC 3, 1.68 MB) 96.64 / 96.35%; 100k per script (4.0 MB) 96.91 / 96.52; every feature held
  3+ times (5.46 MB) 96.92 / 96.64; 2+ (7.74 MB) 96.95 / 96.66; **every feature (MINC 1, 16.32 MB) 97.01 / 96.72**.
  More is more often right on both halves, so `train_nb.py` MINC 1, KEEP None: 1,975,918 features (364,547 Latin,
  429,094 Cyrillic, 509,952 Arabic, 395,282 Devanagari, 277,043 Bengali); 92 dropped where a more informative one
  holds the same 32-bit FNV-1a hash (`prune()`).
- **Files**: langnb.h (35.7 MB) holds the tables as C string literals (4 bytes a hash, most significant first;
  -round(8 ln p) per language; `nbHashAt`/`nbLogpAt`): two million numbers took clang 30+ s, the strings ~2 s.
  nb_model.tsv is sparse (`language:count`, 49.1 MB, under GitHub's 50 MB warning); `load()` reads both forms.
  `train_nb.py eval` fixed on the way (it still read pipeline.tsv's columns from before 2026-10-21).
- **Retuned with it**: kBlendC Devanagari 5.00 -> **8.00** (combine.py's tune half picks it); **kCtxMargin 8 -> 9
  nats** (72): the stream at P 0 / 0.1 / 0.3 / 0.5 reads 99.82 / 98.82 / 96.92 / 94.98% at 8, 99.85 / 98.76 / 96.68
  / 94.56 at 9 -- the smallest margin at or above the 2026-10-22 model (99.85 / 98.72 / 96.55 / 94.31) at every P.
- **Measured.** Suite held-out 35,212, no context: **96.7 -> 97.1%** (104 broke / 224 fixed): Android UI 95.9 -> 96.4,
  Tatoeba 98.1 -> 98.3, short 92.8 -> 93.8, UDHR 96.3 -> 96.6; hi (hi+mr+ne) 98.6 -> 99.5, mr 94.7 -> 95.1, ne 95.9 ->
  96.3; bg 97.7 -> 98.6, sr 95.2 -> 96.5, uk 98.0 -> 98.1; ur (5 Arabic) 98.2 -> 98.9, fa 98.5 -> 98.9; as 97.9 ->
  98.7; es 96.4 -> 96.8, it 94.8 -> 95.1, id 84.9 -> 85.3, ms 80.6 -> 81.9; lost: en (en+id+ms) 98.5 -> 98.4, ru
  (ru+uk) 98.1 -> 98.0, bn 99.4 -> 99.3. C++ == Python 0 of 140,291 blend + 0 of 466,362 context. The model alone,
  sure at 10 nats (kNbMargin 80): 81.9% of the suite's multi-language test rows at 99.965%, FLORES devtest 96.2% at
  99.980%.
- **What got slightly worse, plainly**: auto mode over the whole suite (`tools/verify/automode`, a stream grouped by
  language, so the context is nearly always right): en+id+ms 99.54 -> 99.32%, Android UI 99.83 -> 99.80, es/fr/de/
  pt/it 99.36 -> 99.33, ru/uk/bg/sr 99.92 -> 99.90; Arabic-script, Devanagari and Tatoeba equal. Cause: one word's
  features add up ("Data": "wdata", "1a", "2ta", "3ata" all say Indonesian/Malay, and the English learning texts --
  short Tatoeba/CV sentences -- seldom end in -a), so the surer model overrules a right context more often. Tried and
  worse: kNbMargin 96/112 (en+id+ms 99.16 at 112), every feature 3+ and 100k per script (the same pattern, less
  held-out accuracy).
- **Proof**: mixedscript ALL PASS (one-language read in two 0; C++ cuts == Python 0 of 56,562); allchars 464,866 /
  0 wrong / 0 dropped / 0 split; allscripts 62/0; devanagari 64/64; latency 10,620 chars 0.65 ms one call; warmtables
  PASS (the read-only image is 4,146 pages, was 358: first read of every page 6.85 ms cold, 0.18 ms advised; the
  re-warm brings all 4,146 back); PGO --update ALL PASS (917,376 plain == PGO, both ABIs, ASan+UBSan clean);
  check-all ALL PASS (langnb.h current, compile 0/0, lint No issues); selftest EVERY CHECK FIRES.
- **Size, measured** (the core with the NDK's clang, shipped flags + PGO): arm64 2,249,344 -> **16,885,584** bytes,
  armeabi-v7a 2,222,260 -> **16,858,404** (+14.6 MB each; gzip -9 1.51 -> 9.63 MB). The library is stored
  uncompressed in the APK: build 987's APKs (arm64 4,143,923, v7a 4,084,440, universal 6,378,706) become about
  **18.8 / 18.7 / 35.7 MB**.
- **Next**: task #20 continues -- the auto-mode Latin loss above (one word's features counted as independent
  evidence) is the next thing to measure.

## THE WORD-AND-ENDING MODEL LEARNS ANDROID'S OWN UI TEXT; A MESSAGE'S FIRST SURE SENTENCE NAMES THE ONES BEFORE IT (owner, 2026-10-22)
*"Jahan se kam baki tha vahan se continue karo"* -- task #20, the owner's 100% (2026-10-21). Runs only where 2+
ENABLED languages share a script; the owner's {hi,en,gu} hears nothing new (corebytes vs HEAD 0 of 895,440).
- **Measured and DROPPED** (research mirror of combine.py, suite held-out half, no context, base 95.87%): Devanagari
  orthography letters as a step 0 (ॅ ऱ ॲ fall under the 1/200 bar; the 4 it learns -- ळ nukta ङ ॉ -- 95.88%: nothing);
  a learned bias per language beside kBlendC (95.78%: worse on the held-out half); 400k learning texts instead of
  150k (equal); bigram / prefix / trigram features (worse); one table per close pair: not tried.
- **Adopted, 1: Android's own UI text is always learned** (`train_nb.py learning_texts`: the suite's TUNE half + 25
  more strings.xml per language -- SettingsLib, PackageInstaller, keyguard, sysui-product, CompanionDevice,
  CredentialManager, PrintSpooler, Contacts, Calendar, Email, Media/Download/Contacts/Calendar providers ...,
  `fetch_train.sh` aosp/, 517 files, AOSP has no Pashto -- ~4,000 UI spans per language in FRONT, the rest of NTEXT
  from Tatoeba/CV/Wikipedia by hash). Not learned, on purpose: the ~4,500 strings per language of the suite's OWN
  three files beyond its 2,500 (the mirror says 97.12% with them -- the test's neighbours, so not honest).
- **2: KEEP per script** `{1: 60000, 2: 40000, 3: 30000, 4: 40000, 6: 20000}` (was 20,000 each; more where more
  languages share the script): the table data 0.82 -> 1.68 MB, **+0.86 MB per ABI**. Mirror: 20k everywhere 96.04,
  30k 96.36, 40k 96.53, this split 96.64, 60k 96.74, 100k 96.91% (+3.3 MB per ABI -- the owner's call if wanted).
  letters.tsv gained `ru uk ё` (learned).
- **3: kCtxMargin 6 -> 8 nats.** The surer model overruled a right context ("Data" in English after English: id/it
  UI writes "data" too, and the word's endings count again). With the context the text's own language / another
  with P 0.1 / 0.3 / 0.5: HEAD 99.78 / 98.63 / 96.45 / 94.16; new model at 6 nats 99.76 / 98.81 / 97.07 / 95.22; at
  8 nats **99.85 / 98.72 / 96.55 / 94.31** = above HEAD at every P; 10 nats 99.90 / 98.55 / 95.98 / 93.38.
  combine.py now READS kCtxMargin from langblend.h (EV_CTX_MARGIN tries another).
- **4: the utterance's own context** (`nameSpanTexts`, langblend.h `blendWithContext`): a piece that proves nothing
  BEFORE the first sure piece of its script in the utterance takes THAT piece's language as context, not the last
  utterance's (a title the same in Hindi and Marathi before a Marathi sentence is Marathi). Found by mixedscript:
  the new model alone read "Тутанкамонова гробница (KV62). KV62 је ..." in two (bg, then sr).
- **Measured.** Suite held-out 35,212: **96.1 -> 96.7%** (80 broke / 321 fixed): Android UI 95.0 -> 95.9, Tatoeba 97.8
  -> 98.1; mr (hi+mr) 94.8 -> 95.1, ne 95.1 -> 96.1, sr 93.8 -> 95.2, bg 97.0 -> 97.7, uk 97.0 -> 98.0, ru (5 Cyrillic)
  91.6 -> 92.4, pt 94.6 -> 96.3, fr 96.6 -> 97.2, id 81.2 -> 84.9, ms 76.4 -> 80.6; lost: en (en+id+ms) 99.0 -> 98.5,
  ar (en+ur+ar) 100.0 -> 99.9. C++ == Python 0 of 140,291 blend + 0 of 466,360 context (`EV_BASELINE` now reads this
  script's own pipeline.tsv too). Auto mode (automode vs HEAD) equal or better in every set: es/fr/de/pt/it 99.27 ->
  99.36, id+ms 99.42 -> 99.54, ru+uk+bg+sr 99.88 -> 99.92, hi+mr+ne 99.89 -> 99.95, {hi,en,gu} 100 both.
  mixedscript ALL PASS: one-language read in two 0 (0), dot 99.9-100, nopunct/embeds equal or +0.1-0.2 (ur+fa embed3
  88.1 -> 88.0). allchars 464,866 / 0 wrong / 0 dropped / 0 split; allscripts 62/0; devanagari 64/64; latency 10,620
  chars 0.74 ms one call.
- **What stays wrong, plainly:** a 1-3 word UI string the same in two languages (मायक्रोफोन, "Хранилище устройства")
  -- context decides it; Indonesian/Malay UI (85/81%); Russian UI beside Bulgarian (ML Kit's model says bg at 0.99
  for "Название сети").
- **Size, measured** (the core built with the NDK's clang and the shipped flags + PGO, HEAD vs this tree): arm64
  1,388,112 -> **2,249,344** bytes, armeabi-v7a 1,360,868 -> **2,222,260** (+861 KB each, = the tables' growth).
- **Same day, lint's GradleDependency:** DataStore 1.2.1 -> **1.3.0** (released 2026-10-21; minSdk 24; needs stdlib
  2.2.20, coroutines 1.9.0, okio 3.17.0 -- all at or below ours -- and brings kotlinx atomicfu 0.28.0 (new, small,
  R8-shrunk) and androidx.tracing (already ours); its libdatastore_shared_counter.so 16 KB aligned;
  no permission or component in any of its aars; `preferencesDataStore` is not deprecated -- the new
  `DataStore.Builder` replaces `DataStoreFactory`, which we never call) and androidx.tracing 2.0.4 -> **2.0.5**
  (minSdk 23). persist 12,000 IDENTICAL and settingsread ALL PASS on the real 1.3.0 JVM jars; compile 0/0, lint No
  issues; the merged release manifest is byte-identical (no new permission or component).
- **selftest.sh committed into the REAL repo once (same day):** with `EV_WORK` naming a missing directory its `cp` and
  `cd` failed and it carried on in the caller's directory -- `git add -A` + a "selftest base" commit on the branch
  (undone with `git reset --soft HEAD~1`, nothing lost). It now stops (exit 1) unless it is inside its own copy, and
  the copy leaves out tools/.cache and build outputs (118 MB, was 6.5 GB). Negative: `EV_WORK=/proc/x` stops it.

## CLD2 IS GONE: THE MODEL ML KIT RUNS IS THE DETECTOR; ONE SCRIPT, ONE SENTENCE, ONE DECISION (owner, 2026-10-21)
*"Jahan per cld Tu kam Karega vahan per ab ml kit kam Karega ... CLD2 Hata Do"*, then *"accuracy 100% ... Ek character
bhi ... galat Nahin Hona chahie ... Sabhi Lipi"*. The sections below describe CLD2's role as it was; where they say
CLD2 now read "the model ML Kit runs" (or, for AutoTTS's own library, libcld2.so). Do NOT bring CLD2 back:
`invariants.sh` #16 and the build-input check fail on any `CLD2::`, `compact_lang_det`, `cld2_src`, or `cld2` in
CMakeLists/build.yml (selftest: five new negatives). docs/INVARIANTS.md #16, #35, #36.
- **Gone:** CLD2's 24 sources and 6.1 MB of tables per ABI (CMakeLists builds `tts_engine_core.cpp` alone), the
  three CI clone steps, `cld2Bytes`, the CLD2 hint per script (the fallback table stays), CLD2's answer in
  langblend.h's step 3 and in step 0's veto (now the model's top + the word-and-ending model's best).
- **A span of a detector script (slots 1-6):** one enabled language of it -> that one; none -> the model's best label
  of the script (no voice of the user's reads it); two or more -> `blendDetectors`: 0 letters of the orthographies,
  1 learned letters / Han rules, 2 word-and-ending model sure, 3 ln p(model) + kBlendC x nb/8 (`kBlendC` 1.00 Latin,
  1.50 Cyrillic, 0.75 Arabic, 5.00 Devanagari, 0 Han/Bengali); a language the model lacks (as, sa): the
  word-and-ending model alone. Then the context (`blendFinal`), unchanged.
- **NEW, found the moment CLD2 left: one script, one sentence, one decision** (`nameSpanTexts`; processDirect's
  chunks named together by `chunksSpansFlat`). mixedscript showed 49 one-language texts newly read in two: mix mode
  cuts "Конгломерат Virgin приобрел ..." at every Latin word and a lone "Конгломерат" is any Cyrillic language. Now all
  runs of a shared script in one sentence of the utterance are joined, cut only by orthoSegment; a sentence end
  (`kOrthoSent`) between runs still parts them. Result: one-language texts read in two **0** (HEAD with CLD2: 128);
  two sentences after a stop 99.6-100%; the price: two languages with NO stop between 59-97% (68-99.7%).
- **NEW, auto/Google mode's window** (`detectWindowLangUncached`): (a) only a label whose script the window's letters
  are in (`lidLabelSlot`); unrestricted, the model said "en" for a lone Greek beta, "hi" for a rare Han character
  (allchars: 478 wrong in auto mode, 0 now); (b) no letter -> UNKNOWN (Khmer at 0.5+ for "😂😂😂"); (c) 2+ enabled
  languages of that script -> the blend, whatever the model's confidence (an UNKNOWN between close languages fell
  to the script's first enabled language: id+ms 90.1%, es/it/pt 91-94% before (c)); else ML Kit's 0.5.
- **Measured.** Suite, held-out 35,212 texts where 2+ enabled languages share a script: 96.2% (CLD2) -> 96.1%; with
  context 99.79/98.63/96.42/94.11 -> 99.78/98.63/96.45/94.16; C++ == Python 0 of 140,291 blend + 0 of 466,358
  context (combine.py rewritten as the no-CLD2 mirror; `EV_BASELINE=<old pipeline.tsv>` adds a "before" column).
  Per language, no context: ru (en+ru+uk+bg+sr) 97.1 -> 91.6, sr 96.4 -> 93.8, hi (hi+mr+ne) 99.2 -> 97.9, en
  (6 Latin) 99.3 -> 98.2; bg 94.1 -> 97.0, es 94.0 -> 96.2, as 96.6 -> 97.8, zh 98.5 -> 99.5, ms 73.2 -> 76.4.
  Auto mode, NEW `tools/verify/automode` (the suite's texts through HEAD's core and the tree's, real JNI): better in
  every set -- es/fr/de/pt/it 97.86 -> 99.27%, id+ms 98.71 -> 99.42, ru+uk+bg+sr 99.35 -> 99.88, hi+mr 99.81 ->
  99.95, the owner's {hi,en,gu} 100% both; 1-word texts 94.3 -> 97.8.
- **The owner's {hi,en,gu}:** every script has one enabled language, so mix mode reads every voice as before
  (corebytes vs HEAD: only spans of scripts nobody of theirs enabled name another language -- zh-Hant -> zh, ur ->
  ar -- and those fall to the preferred voice either way); auto mode: emoji / maths-bold / flag windows are UNKNOWN
  now and the spans name them (same voice). Logs say `[DETECT] detectWindow` where they said `[CLD2] cld2DetectWindow`.
- **Gained:** Filipino and Javanese voices are reached from Latin text (the model says "fil", "jv"; CLD2 said "tl",
  "jw", which no voice is: the 2026-10-16 "left, needs the owner's word" item is closed without a mapping change).
  **Lost:** a language the model has no label for, sharing a script with another enabled one (Sanskrit beside
  Hindi; rare Latin/Cyrillic/Arabic-script languages ML Kit lacks) -- only the word-and-ending model or letters
  speak for it.
- **Also proven:** allchars 464,866 right / 0 wrong / 0 dropped / 0 split; allscripts 62/0; devanagari 64/64 (now
  prints the model's top three); mixedscript ALL PASS (C++ cuts == Python, 0 of 56,562); langcodes IDENTICAL over
  312 codes (gen_codes.py: every code the core can answer, + CLD2's 283); segmenter only the known '£' (270);
  scriptfamily, normalizer, unicode, unicode2 IDENTICAL; stress 0 wrong; onecall 0 differ; warmtables pass (the
  read-only image is 358 pages, was 1,643); latency 10,620 chars 1.02 ms one call; PGO --update ALL PASS (917,376
  plain == PGO, both ABIs, ASan+UBSan clean); check-all; selftest EVERY CHECK FIRES.
- **Size, measured** (Gradle's release libeasyvoice.so, this tree vs HEAD built the same way): arm64-v8a 7,731,080 ->
  **1,391,144** bytes, armeabi-v7a 7,627,504 -> **1,331,944**. The library is stored uncompressed in the APK, so
  build 985's APKs (arm64 9,622,614, v7a 9,519,017, universal 17,285,541) become about **3.3 / 3.2 / 4.7 MB**.
- **Harnesses:** `tools/verify/clone-cld2.sh` (was tools/ci) clones CLD2 into tools/.cache/cld2 ONLY to build a
  core from before 2026-10-21; `latency/sources.py --includes <dir>` names its headers; corebytes, mixedscript,
  oldnew and automode build such a ref with it. oldnew's ae274b9 comparison now shows the detector change too.
- **Next:** the owner's 100% -- task #20 (accuracy research on every text that carries evidence).

## EACH LANGUAGE TO ITS OWN VOICE: THE LETTERS OF EACH ORTHOGRAPHY RULE A LANGUAGE OUT, AND A TEXT OF TWO IS CUT (owner, 2026-10-21)
*"Jo Nahin Badla hai usko badlo ... Arabic language Arabic voice ke pass bhi Jana chahie ... jo bhasha ke liye Jo
voice Chuna Hai vah bhasha ke liye Vahi voice ... aisa Nahin Ki Ek Hi voice do Bhasha Pade."* Runs only where 2+
ENABLED languages share Cyrillic, Arabic or Bengali; the owner's {hi,en,gu} meets none of it. docs/INVARIANTS.md #34.
- **Step 0 of blendDetectors (langblend.h orthoDecide):** `tools/langid/ortho.tsv` (train_nb.py `ortho`, emitted as
  kOrtho<slot> into langnb.h; 51 letters) = per letter, which languages write it (1/200+ of their words) and each one's
  word share; a non-writer gets ONE share, the worst any source shows (older spelling). A word's letters a language does
  not write cost it that share. When some word allows the best language ALONE, a language costing kOrthoM (32; 48
  Bengali) more is ruled out; one left is SURE (sets the context: "كتاب" with Arabic kaf after Urdu is now ARABIC);
  else the blend and the context choose only among those left. Vetoes: word-and-ending model kNbMargin above the best;
  CLD2 + model + word-and-ending model all naming it (Persian typed with ي ك). Letters a language LACKS never rule it
  out (first draft did: short Pashto phrases lost); "alone" because Pashto writes ي and ی (a Persian sentence quoting
  Arabic is not Pashto).
- **orthoSegment (emitScriptSpan):** pass 1 sentences (kOrthoSent . ! ? ; ؟ ؛ ۔ । ॥ \n) named by the letters or the
  word-and-ending model (kNbMargin, 3+ words); pass 2 inside: Viterbi over words' costs, change kOrthoPw (52; 1000 =
  never for Bengali/Assamese). Cut where the word-and-ending model puts the gap words best (sentence end / kOrthoStrong
  mark first; tie = later). Each piece detected alone (cached).
- **Proof:** NEW `tools/verify/mixedscript/run.sh`: C++ cuts == train_nb.py ortho_segment on 56,562 FLORES texts (0
  differ); real core (mix mode) vs HEAD's core word by word: two sentences of two languages 99.5-100% (HEAD 54.7-64.8),
  no stop between 68-99.7 (54.7-64.8), 3-word phrase inside 71.5-95.3 (65.3-87.0); one-language texts read in two 128
  (134), NONE new; the owner's 9 cases exact (كتاب after Urdu = ar, کتاب after Arabic = ur, تمام follows context, ur+ar+
  fa+ps sentences each own voice, ru then uk, bn then as). Negatives EV_NEG=nosegment / nostep0 FAIL. Suite: C++ ==
  Python 0 of 131,961 blend + 0 of 449,706 context; held-out 96.2%; context 99.79 / 98.63 / 96.42 / 94.11 (was 99.79 /
  98.60 / 96.31 / 93.93). corebytes vs HEAD 0 of 895,440 (now built with the REF's own headers: before, a header-only
  change could never show).
- **Known limit:** {ar,fa,ur,ps} all enabled: one word inside the other's sentence 94.8% (HEAD 95.4%).
- **combine.py keeps the shipped kBlend** unless a retune gains > LAM on the tune half (step 0 moved the Cyrillic argmax
  by 1 point while it lost 4 held-out); kBlend unchanged.
- **Only Urdu enabled, no Arabic voice:** Arabic text still goes to the Urdu voice (no other voice writes it) -- tick
  Arabic in Languages and give it a voice.

## URDU AND ARABIC: A LETTER A LANGUAGE NEVER WRITES KEEPS ITS CONTEXT AWAY; HARNESSES LOAD THE ISO MAP (owner, 2026-10-21)
*"aur Urdu aur arabik ke liye kya karta hai."* Measured through the real core (allchars probe + the suite):
- **What it does:** with {en, ur, ar} enabled, Urdu sentences go to the Urdu voice and Arabic to the Arabic one, in
  mix AND auto. Held-out suite (no context): {en,ur,ar} ar 99.9% / ur 99.5% (CLD2 alone 99.6 / 98.2); {en,ar,fa,ur,ps}
  ar 99.9, fa 98.6, ur 98.8. With only Urdu enabled every Arabic-script text is Urdu's (the per-script fallback).
  In the owner's {hi,en,gu} no language writes the Arabic script: such text goes to the non-Latin preferred voice
  (Gujarati) as before -- enable Urdu/Arabic and give it a voice.
- **Found 1, the harnesses:** allchars/allscripts never called `setIsoMap`, which the service does at its start
  (`initIsoMaps` = `IsoCodes.iso2Pairs()`), so the core's toIso3 left "ur" as "ur", auto mode's window answer never
  matched the iso3 detect set and EVERY window fell to the script family (Urdu read as "ar" in the probe). Both
  probes now take `isopairs.tsv` from the lifted Kotlin (`pairs` command) and refuse to run without it: allchars
  464,866 / 0 (12,797 auto answers now take the app's path), allscripts 62 / 0.
- **Found 2, the context overrode a letter:** after Arabic text the Urdu word "کتاب" (keheh) was read in Arabic;
  after Bengali an Assamese word with ৰ in Bengali. Keheh is in 9 of 10 Urdu texts and 1 of 4,300 Arabic ones, but
  `letters.tsv` decides only at 1 in 50,000. Fix: **`letters_rare.tsv`** (train_nb.py `letters`: the answer writes
  the letter in >= 1/200 texts, the context language in <= 1/2,000; the group's own script only) -> `kNbRare` in
  langnb.h -> `BlendResult::veto` (nbRareVeto, computed once a span is not sure) -> `blendFinal` refuses such a
  context; combine.py mirrors it (`train_nb.letter_veto`). 1/2,000 chosen on the held-out half: it put right 13 /
  42 / 64 texts whose context was another language (P 0.1 / 0.3 / 0.5) and turned NONE wrong; 1/1,000 starts to.
  Context: one-language stream 99.79% unchanged, P 0.1 98.57 -> 98.60, 0.3 96.19 -> 96.31, 0.5 93.75 -> 93.93.
  "كتاب" (Arabic kaf) after Urdu stays Urdu: Urdu writes that kaf in 1 of 250 texts, so it is not evidence.
- **Proof:** suite C++ == Python 450,522 context + 131,961 blend; corebytes vs HEAD 0 of 895,440 differ; allchars,
  allscripts as above; letters.tsv byte-identical after relearning; allchars negatives still FAIL (96+52 split / 368
  / 166 / 96); devanagari 64/64; PGO --update ALL PASS (917,754 plain == PGO, ASan+UBSan clean); check-all ALL PASS
  (langnb.h current, compile 0/0, lint No issues).

## EVERY CHARACTER OF EVERY SCRIPT REACHES A VOICE THAT WRITES IT, AND NO WORD IS CUT (owner, 2026-10-21)
*"ek character bhi nahin chhutna chahie koi bhi Bhasha ka ek character bhi nahin chhutna chahie ... Chahe Koi Bhi
Lipi Ho."* Identical text in two languages still carries no evidence (section below): context decides there.
- **Measured first, `tools/verify/allchars/run.sh` (new):** every assigned character of UCD 18 (Cc Cf Cs Co Cn Zs
  Zl Zp skipped) = 635,459 texts in 59 enabled sets, through the core's REAL JNI entry points (fakejni.h): alone
  under {hi,en,gu}, alone with its script's language enabled, and after a letter of its own script; mix, auto and
  dual; every answer turned into a voice by the REAL IsoCodes (lifted). Right = the voice writes one of the
  character's scripts (Script, else Script_Extensions); dual is judged for letters and marks; "split" = an
  after-case cut into two records. **Before: 506 wrong** (alone 473, after 33), and words cut at their marks.
- **Three causes, three rules (docs/INVARIANTS.md #32), all DELIBERATE DEPARTURES:**
  1. **A mark stays with its letter** (`kUniAttach`, gen_tables.py `attach_kind`): Script=Inherited, or Common
     Lm/Sk/Mn/Mc/Me, never an emoji, keeps the segmenter buffer of the character before it (UAX #24); with none
     before, that of the first character after it that is not one. c3.w's blocks knew none of them: NFD "café",
     "Oʻzbekiston", "Hawaiʻi", decomposed Vietnamese were cut and the mark read on its own (by the dual voice too).
  2. **A text of only neutral characters** takes the lowest script slot their Script_Extensions name
     (`kUniScxMask`) that an enabled language writes (`enabledNeutralSlot`); AutoTTS's case 0 (the Latin language)
     stands only when none does. A lone danda, Vedic sign, North Indic fraction, CJK full stop or bracket, Arabic
     comma or harakat went to English. Digits, ASCII punctuation and emoji have no scx: unchanged.
  3. **Every slot counts:** the single-slot Script_Extensions rule (`span_slot`) covers all 64 slots, not
     libcld2's 25 (165 code points move: the Arabic comma and harakat after a Syriac or N'Ko letter, Syriac and
     Limbu marks), and `kExtraSlotLangs` gives slots 26-32 (Syriac, Dhivehi, Cherokee, Inuktitut, Mongolian,
     Tagalog, Limbu) a hint and a fallback beside the 48 pairs -- with that language enabled a Limbu digit or a
     Syriac punctuation mark no longer comes back "un".
- **After: 464,866 judged right, 0 wrong, 0 dropped, 0 split** (161,408 alone-cases have no enabled voice for
  their script: not judged, they fall back as before). Negatives `EV_NEG=noattach` 96 wrong + 52 split,
  `noneutral` 368, `noextra` 166, `onlyold` (old slot rule) 96 -- all FAIL.
- **What the owner's {hi,en,gu} hears differently:** marks stay inside their word; a danda alone, or between two
  English words, is read by Hindi (corebytes vs HEAD: 384 of 895,440 cases differ, ALL the one text "A।B", the
  danda's record en -> hi); a danda followed by Hindi still joins the Hindi record. Quick character read is
  unchanged (it promises the preferred language).
- **Proof:** unicode 1,112,064 code points IDENTICAL (reference.py reads scxmask and attach on its own; its
  emoji set leaves out ZWJ as the generator does); segmenter vs AutoTTS only the known '£' (270 lines);
  allscripts 62/0; devanagari 64/64; scriptfamily, langcodes, normalizer IDENTICAL; stress 0 wrong; onecall 0
  differ; latency unchanged (10,620 chars 0.90 ms one call, was 0.92); langsuite unchanged (held-out 35,212:
  92.3 -> 96.1, context 99.79% / 98.57%, C++ == Python 131,961 and 450,522); PGO --update ALL PASS (917,754
  answers plain == PGO, both ABIs, ASan+UBSan clean); check-all ALL PASS (gen_tables --check, PGO fresh, compile 0/0, lint No issues).

## WHERE TWO ENABLED LANGUAGES SHARE A SCRIPT: LETTERS, A WORD-AND-ENDING MODEL, ML KIT'S MODEL, CONTEXT (owner, 2026-10-20)
*"ml kit hi rakhna hai ... native"*, then *"accuracy 100% hi chahie ... har language ke liye har lipi ke liye ... kuchh
bhi karo"* and *"99% nahin, 100% ... bilkul accurate aur bahut fast"*. Told plainly, more than once: a text that is
the same in both languages ("ब्लूटूथ", "प्रस्तावना" in Hindi and Marathi, "تمام", "Todos") carries no evidence, so no
detector can name it; for those the app now takes the language of the text around it.
- **Runs only where a span's script is shared by 2+ ENABLED languages** (Latin, Cyrillic, Arabic, Devanagari,
  Han/kana, Bengali). **The owner's own set {hi, en, gu} has one language per script: nothing here runs, every
  answer is byte for byte the old one** (corebytes: {hi,en,gu}, {}, {en} and the 8-language set 0 differ).
- **app/src/main/cpp/langblend.h**, in order: (1) letters: a letter one enabled language writes and every other
  practically never does (Cyrillic/Arabic/Bengali, LEARNED from data -- the old hand list had ळ, ৰ and ے wrong:
  Hindi Wikipedia writes ळ, Pashto writes ے); Han: kana -> ja, a Han character outside JIS X 0208 -> zh, 7+ Han
  without kana -> zh, a short text fitting neither GB 2312 alone nor CNS 11643 1-2 alone -> ja (電話番号); (2) the
  WORD-AND-ENDING model (Naive Bayes over each word and its last 1-3 letters) decides alone when its best language
  leads by e^10; (3) a language ML Kit's model lacks (as, sa) stays CLD2's; (4) else a log-linear blend of ML
  Kit's model, CLD2's top three and the word-and-ending score (kBlend). (1)-(2) are SURE; (3)-(4) are not.
- **Context** (blendFinal): a not-sure span takes the language of the last SURE span of its script (one per slot,
  mutex, shared by the span and window paths) unless the word-and-ending model puts its own pick 6 nats above it
  (8 since 2026-10-22, and before an utterance's first sure span that span's language: section at the top).
  The CLD2 cache stores the context-free answer (CachedAnswer); the context applies after it.
- **The model ML Kit runs** = `langid.h` + `langid_model.h` (tools/langid/gen_model.py from the MediaPipe
  language_detector.tflite = ML Kit language-id 17.0.6's graph): proven equal to ML Kit's own x86_64 library
  within 1e-5 on 58,714 texts (tools/verify/langid/run.sh: its machine code's quantization reproduced). No
  ML Kit dependency, no Play services, no INTERNET.
- **Generated, never hand-edit:** `langid_model.h` (gen_model.py), `langhan.h` (tools/langid/gen_han.py from
  han_sets.txt = Unihan 18 IRG sources), `langnb.h` (tools/langid/train_nb.py header from nb_model.tsv +
  letters.tsv: 20,000 features per script, FNV-1a hash, round(8 ln p)). check-all runs all three --check.
  Relearning needs tools/langid/fetch_train.sh (Wikipedia CC BY-SA, Tatoeba CC BY, Common Voice CC0, FLORES-200
  for test only) and the suite's cases: `train_nb.py learn cases.tsv` then `header`.
- **Proof, tools/verify/langsuite/run.sh** (fetch_data.sh once: Android's own UI strings from AOSP, Tatoeba,
  CLDR, Unihan): 131,961 decisions C++ == Python, context 450,522 C++ == Python. Held-out half (35,212 texts in
  multi-language sets): CLD2 92.3% -> 96.1% without context; with context, a stream in one language 99.79%
  (last sure language differs 10% of the time: 98.57%). What is still wrong is English names inside other
  languages' UI files ("Google Talk", "IMEI") and Indonesian/Malay. The word-and-ending model alone: FLORES-200
  devtest 96% of sentences decided at 99.99%+.
- **Cost:** the core grows ~1.17 MB per ABI (ML Kit's model 0.33, word-and-ending 0.82). Time: latency harness
  10,620 chars 0.92 ms in all (en+gu+hi+mr, so Devanagari spans pay it). Harnesses: corebytes 895,440 vs HEAD --
  only {en,hi,mr} (6 texts), {en,ar,ur,fa} (3) and {zh,ja,ko,th} (3) move; segmenter (the known £), scriptfamily,
  langcodes IDENTICAL; allscripts 62/0; devanagari 64/64; PGO --update ALL PASS (917,754 plain == PGO, ASan clean).
- **Same day, lint's NewerVersionAvailable:** Gradle 9.8.1 -> **9.8.2** (wrapper SHA-256 21bd5da2...; the wrapper
  jar is unchanged) and kotlinx-serialization-core 1.11.0 -> **1.12.0** (needs stdlib 2.4.10; we have 2.4.21).

## EVERY SCRIPT IN USE TODAY REACHES ITS LANGUAGE, IN EVERY MODE (owner, 2026-10-16)
*"Unicode script mein kuchh chijen aisi hogi jo detect nahin hoti ... sabhi mod mein ... latest Unicode ... jo
available na ho vah provide karai jaaye."* Unicode 18.0.0 is the latest (19.0 is a 404); CLDR release-48-2 is the
latest CLDR release.
- **Measured first, `tools/verify/allscripts/run.sh` (new):** one sample per Unicode 18 script (172, letters from
  the UCD) through the core's REAL JNI entry points (tools/pgo/fakejni.h, no JVM) in mix (processDirect + detect),
  auto (detectWindowOrSpans + clsCLD2.f weighing) and dual, under {hi,en,gu} and with the script's own language
  enabled; then the REAL IsoCodes.kt + UnicodeTables.kt (lifted, Check.kt) turn each answer into the voice's iso3.
  Before: **30 scripts in use today** (Ol Chiki/Santali, Meetei Mayek/Manipuri, Javanese, Sundanese, Balinese,
  Tifinagh, N'Ko, Adlam, Chakma, Lepcha, Newa, Syloti Nagri, Yi, Lisu, Tai Le/Tham/Viet, Osage, Wancho ...) came
  back "un" or CLD2's xx-Script pseudo-code even WITH that language's voice enabled (-> the non-Latin preferred
  voice), and auto mode cut every three-letter code to two letters (below), so Syriac/Cherokee/Limbu were lost there.
- **Data, not a hand list:** `tools/unicode/cldr/` = CLDR 48.2's scriptMetadata.txt (UAX #31 usage: RECOMMENDED /
  LIMITED_USE = in use today; EXCLUSION = historic) and the und_<Script> lines of likelySubtags.xml (each script's
  likely language), + UCD's PropertyValueAliases.txt (script name <-> code). gen_tables.py: a living script with a
  likely language that neither AutoTTS's 25 slots nor SLOT_EXTRA (CLD2's) name gets its own slot 34..63 (by name,
  stable), `kUniFixedSlotLang` = its language; `UnicodeTables.SCRIPT_LANGUAGES` = every living script's language.
  Historic scripts stay on SLOT_OTHER (no voice speaks them).
- **Core:** `emitScriptSpan` reads a fixed slot's language like SCRIPT_FIXED_LANG (no CLD2; latin false).
  **IsoCodes:** a three-letter SCRIPT_LANGUAGES code unknown to its tables (sat, mni, lif, ban ...) is known by
  itself, as codesWithoutIso2 are; nothing already mapped changes. **Auto branch:** the detected code goes to
  toIso3 WHOLE -- AutoTTS's `substring(0, 2)` (kept to drop zh-Hant / sr-ME / xx-Olck subtags) also made fil
  Finnish, kok Korean, sat Sanskrit, new Nepali, nnp Nynorsk; normalizeTag already cuts at '-'/'_', so two-letter
  and subtagged answers resolve exactly as before. Both DELIBERATE DEPARTURES. Without that voice, mix/multilingual
  fall back to the non-Latin preferred voice as before; auto mode does what it already did for the 19 fixed scripts.
- **Proof:** allscripts: 62 of 62 living scripts right in mix, auto and dual (negatives nofixed 30 / noiso 27 /
  truncate 29 wrong, all FAIL; it also fails if the service truncates again). unicode: slot IDENTICAL to the UCD
  (reference.py reads the CLDR files independently); devanagari 64/64 (Ol Chiki now "sat", was "xx-Olck");
  corebytes 895,440 0 differ; segmenter, oldnew, scriptfamily, langcodes 283 IDENTICAL, stress 0 wrong, runlang
  (lifts UnicodeTables now), chunkiso3, toiso3, readers, unicode2 unchanged; PGO --update ALL PASS (917,754 answers
  plain == PGO, ASan+UBSan clean); check-all 0/0 + lint No issues; selftest EVERY CHECK FIRES (35) -- its "#27 take
  the finally off onStop's release" had gone to sleep with 10-15's comment above the release, so its pattern now
  steps over comment lines.
- **Left, needs the owner's word:** CLD2 names Filipino "tl" (Android's voice is "fil") and Javanese "jw" (owner
  kept that on 09-09), so LATIN-script Filipino/Javanese text still misses those voices.

## WHAT THE SCREEN READER DOES ITSELF, WE DO NOT DO AGAIN (owner, 2026-10-15)
*"jaise TalkBack wala ... kuchh chijen hatai thi ... aur bhi chijen aisi hogi ... jo screen reader khud handle
karta hai vah hata dena."* Read in TalkBack's own source (google/talkback master: SpeechControllerImpl,
FailoverTextToSpeech, WindowEventInterpreter, compositor.json), not assumed.
- **Audio focus REMOVED** (requestAudioFocus/26, abandonAudioFocus/26, the listener, the two fields, the import;
  the minsdk allowlist's AudioFocusRequest / abandonAudioFocusRequest / VERSION_CODES.O). AutoTTS's l0() asked for
  permanent AUDIOFOCUS_GAIN in onCreate, i.e. at every process start: music or a podcast got AUDIOFOCUS_LOSS and
  stopped for good, and nothing in the speech used it (the engine plays in its own process). The reader ducks per
  utterance itself: TalkBack's handleSpeechStarting requests AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK and
  handleSpeechCompleted abandons it ("Audio ducking"). From Android 15 ours was refused in the background anyway.
  DELIBERATE DEPARTURE. INVARIANTS #14's "TTS" tag now has two sites (the notification-permission lines).
- **"Force to use audio accessibility stream" no longer overrides a reader that already asks for it.**
  `isForceAccessibility = forceAccessibilityFlag && (isStripAudioAttr || !readerAsksAccessibility(requestParams))`
  (BundleCompat.getParcelable of "audioAttributes", usage == USAGE_ASSISTANCE_ACCESSIBILITY). TalkBack sets
  USAGE_ASSISTANCE_ACCESSIBILITY + FLAG_LOW_LATENCY on its client (FailoverTextToSpeech, after its engine is up), so
  forcing replaced them with ours, which lack FLAG_LOW_LATENCY: the engine lost its fast output track. A reader
  that sends no attributes or another usage, or strip ON, still gets ours, as before. Switch OFF: unchanged.
  speakpipe's REST defines its own isForceAccessibility (flags off), so the harness is untouched.
- **One wake per interrupt** (owner, same day: "stop ... aur fast"): onStop's finally and the empty-utterance branch
  set isStopped AND isFlushed in ONE syncLock block with one notifyAll. Two blocks back to back made the woken
  synthesis thread find the monitor taken again (park + second wake) on every touch. Pushed without a local
  compile (owner stopped the runs); CI is the check.
- **Checked and NOT duplicates -- do not remove:** MainActivity's paneTitle (TalkBack's
  updateWindowTitleFromPane only REPLACES the window's stored title; one announcement); the toggle haptics
  (TalkBack's compositor vibrates on accessibility focus and TYPE_VIEW_SELECTED, never on a click); onStop's early
  stop of the speaking engine (kept 10-14: the reader's interrupt with no next utterance would leave it talking);
  the switch / slider / dropdown state descriptions, collectionItemInfo and the scan line's live region (each is
  something Compose does not give the reader); strip audio attributes and keep-alive (device workarounds, not
  reader work).

## THE OWNER'S OWN KEY SIGNS EVERYTHING, V1 TO V4; THE ABOUT PAGE IS VISION HACKS' (owner, 2026-10-14/15)
*"aage se aap sign karoge ... sabhi file ko naya wala keyStore se"*, *"sirf V2 signature aata hai ... V1 V2 V3 V4
jitna bhi hai"*, and an About-page prompt (colours: *"standard hi rakhna hai jo hamara chal raha hai"*).
- **Release key = the owner's `sachin.jks`**: alias `sachin`, store AND key password `sachin96`, CN=Sachin Baria,
  RSA 2048, valid 2015-2095, certificate SHA-256 `1E:37:9A:EF:8F:A5:1A:58:D6:0F:56:B6:09:46:B9:AE:D1:61:28:2F:AB:43:23:
  17:8B:B0:7B:7B:E0:B6:81:9B`. Base64 inline in build.yml's two "Restore Keystore" steps (build + baseline-profile),
  as the old key was (owner refuses Secrets); **no secret is read for it any more** (an old KEYSTORE_BASE64 secret
  would have signed with the old key). Passwords literal in the workflow env and app/build.gradle.kts defaults.
  The old key (CN=Sachin, OU=Omni, SHA-256 60:B5:65:5F...) is gone, so the first build with the new key does NOT
  install over an older one: uninstall once (settings + default-engine choice redone). No .jks file in the repo.
- **Every scheme**: `enableV1Signing/V2/V3/V4 = true` (AGP made only v2 at minSdk 24). v4 is a separate
  `<apk>.idsig` (ADB incremental install only); CI copies it beside each renamed APK and publishes the three.
  The .aab is jar-signed only (bundles have no v2+). apksigner reports v1 "false" at the APK's own minSdk (24 ignores
  JAR signing when v2 exists) -- `--min-sdk-version 23` shows it true; v4 needs `--v4-signature-file`.
- **`tools/check/release-signature.sh`** (CI "Check the release signature", before publishing): every APK verifies
  v1+v2+v3+v4 and every signer is the owner's certificate; the .aab's certificate too. Tested: the local signed
  release build (all three APKs + .aab) ok; negatives FAIL -- old key (apk and aab), v2-only, missing .idsig.
  Also on that build: native exports, 16 KB (ELF + in-APK offset) ok.
- **About (More options -> About)**, as of 2026-10-15: "About", "Easy Voice", "Easy Voice is a part of Vision
  Hacks.", Version; centred, titleLarge bold `primary`: "Developer and maintainer: Sachin Baria"; "Huge thanks to"
  + the four names ONE PER LINE again (owner, 2026-10-15: back to the first shape), spelled "Adil Hussain Shaikh",
  "Naresh Kushmi", "Rini Singh", "Syed Sharib Ali"; "About this app" + "Easy Voice is a TTS engine that works with the other TTS engines on your
  phone. It sends each language to the engine you set up for it, and numbers and punctuation can be read in a
  language of your choice." (NO "free", owner); exactly TWO EvButtons, SIDE BY SIDE (owner, 2026-10-15: "upar
  niche nahin, agal-bagal"; Row + weight(1f) + spacedBy(8.dp), the Share logs pair's shape, and
  `height(IntrinsicSize.Min)` + `fillMaxHeight()` so the wrapped Telegram label does not leave two heights):
  "Join our Telegram channel: @visionhacks" (`t.me/visionhacks`, ACTION_VIEW, Toast if nothing opens it), then
  "Read user guide"; Copyright last. The help bot, group and donation (UPI) buttons and the manifest's upi `<queries>` are GONE on
  the owner's word. No new colours.
- **User guide** = `res/raw/user_guide.txt`, the owner's file byte for byte (a new guide = a new file); in an
  AlertDialog, every non-blank line its own Text; a line <= 40 chars ending ':'/'?' is a heading (exactly the 4
  titles); Column scrolls; "Close" EvButton. Tests: `aboutScreen` (+ two asserts), `aboutUserGuideDialogOpen`
  (four headings, "Limitation:" not one, ATF both schemes -- tryPerformAccessibilityChecks checks every root, the
  dialog's included, read in ui-test 1.12.1). check-all ALL PASS (compile 0/0, lint No issues).
- **The bundle (.aab) is signed with the same key** (owner asked, 2026-10-15): jar-signed by AGP with the release
  signingConfig; keytool reads CN=Sachin Baria / 1E:37:9A:EF...; CI's "Check the release signature" fails the
  run before publishing if it is not.
- **Speed (owner, 2026-10-15: "jo lambi process ... jo directly ho jata hoga")**: re-traced; per swipe our side
  is still ~1 ms. ONE exact fix: loadVoiceImpl's params-locale path (2026-10-06) now also covers a NAMED voice in
  ANOTHER language than the client's params (`languageDiffersFromParams`): "Do nothing!" cannot fire there and
  setVoice decides, so the voiceNow() marshal of the engine's whole voice set is skipped; the named-branch
  fallback compares the params locale. Same language keeps the old read. voicenow vs HEAD 40,000 x 2: engines
  alive 0 differ, marshals 327,070 -> 300,001; Hindi(*Default)<->Gujarati(named) on one engine per switch 1.01
  -> 0.51; the two report-only runs differ only in the known kinds (an unnoticed death found at the load; an
  uninstalled voice now re-resolved to the engine's current default instead of the stale one). Negatives
  anyvariant 252 / known 276 caught; nameowed now equal by construction. prefetch 200,000 0 differ.
  **The owner DECLINED the remembered-default cache (2026-10-15: "vah to aapko nahin karna hai ... main khud
  setup kar lunga"): he picks NAMED voices in Voice setup himself, so a switch is one setVoice.** Do NOT build
  it: both languages on *Default on one engine still cost AOSP's setLanguage per switch (4 calls + the
  whole-voice-list marshal), and caching the resolved default is NOT exact (voicenow's default-flip scenarios
  would differ).
- **The engine-stop thread runs at THREAD_PRIORITY_AUDIO** (owner, same day: "lamba rasta ... directly";
  everything else on the swipe path re-read and already at its floor). On every interrupt onStop() hands the
  speaking engine's stop() to `stopExec` ("TtsStop"), and the next utterance's speak() to that engine takes the
  same `speakLock` -- so a stop holding the lock holds the next word. The thread was nice 0 while the synthesis
  and speak threads are AUDIO, so on a busy phone (a swipe is when TalkBack and the focus highlight draw) the
  stop could start late. Now set once at thread start (`Process.setThreadPriority`, in the ThreadFactory);
  nothing it does changes, so no harness can differ (the three gen.py regexes over `val stopExec:` ...
  `prestartCoreThread() }` still match, checked).

## EVERY BUILD REPORT ALSO LISTS THE PERMISSIONS, AND WHY (owner, 2026-10-15, standing)
*"build karne ke bad ... yah bhi batana ki ham kaun-kaun se permission lete hain aur kis liye ... play store
mein ... bata sake."* Read them from the MERGED release manifest
(`app/build/intermediates/merged_manifests/release/processReleaseManifest/AndroidManifest.xml`), not from
memory. As of 2026-10-15:
- `POST_NOTIFICATIONS` (runtime, Android 13+): only for "Show persistent notification" (OFF by default),
  asked when that switch is turned on.
- `FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_MEDIA_PLAYBACK` (normal): that same switch runs the TTS service as
  a foreground service of type mediaPlayback (speech playback) so Clear all / low memory does not kill it.
  **Play Console: App content > Foreground service permissions** must be filled for mediaPlayback (what it
  does, what the user loses if it is stopped, a video link, a use case) -- Google's answer 13392821/16965181.
- `<app>.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` (signature, added by androidx.core): only our own app holds
  it; it guards our package-change receiver. No declaration.
- `android.permission.DUMP` appears only as the permission a SENDER needs for androidx.profileinstaller's
  receiver (system/adb); the app does not request it.
- **INTERNET and ACCESS_NETWORK_STATE: GONE since 2026-10-28** (owner: "Har Jagah se internet Hata dena"). They came
  only with ML Kit's datatransport (usage-log upload); the manifest removes both permissions and the upload's
  JobService, receiver and backend discovery (#38 in docs/INVARIANTS.md). ML Kit still brings MlKitInitProvider,
  a component-discovery service and GoogleApiActivity, all not exported, none a permission. **Play Data safety:
  nothing is collected or sent** -- the language identification runs on the phone and nothing leaves it.
- NOT requested: QUERY_ALL_PACKAGES (gone 10-08; the four TTS `<queries>` intents suffice),
  REQUEST_IGNORE_BATTERY_OPTIMIZATIONS (gone 09-24), WAKE_LOCK (gone), no AccessibilityService. Data safety: the
  text is processed on the phone and handed only to the TTS engine the user chose for that language (that
  engine's own policy covers what it does); logs are local and leave only when the user taps Share logs.

## THE DIRECT PLAYER IS REVERTED; TWO STOPS THAT REPEATED THE READER'S OWN INTERRUPT ARE GONE (owner, 2026-10-14, latest)
*"yah player wala tarika mujhe achcha nahin laga ... pichhla build ... sahi tha ... jo screen reader kar sakta hai vah
bhi ham likh rahe hain is vajah se thoda delay ho raha hai."*
- **The direct player (own AudioTrack, synthesizeToFile) is REVERTED** (3ebdc11..7d9dab9): the tree is build 969's
  (236c56c) again, speakpipe is back, directplay is gone. Do not bring it back unless the owner asks.
- **The empty utterance flushes nothing.** A screen reader interrupts with speak("", QUEUE_FLUSH); AOSP's
  stopForApp has already run our onStop(), which stopped the speaking engine. The empty branch then sent
  speak("", QUEUE_FLUSH) to EVERY engine -- speakingPkg is cleared when the previous utterance ends, so the
  2026-09-17 "only the engine that was speaking" narrowing never applied there: one binder call per engine on the
  synthesis thread before the reader's next utterance, plus an empty request queued in each engine. AutoTTS's
  q0(FALSE) flush: DELIBERATE DEPARTURE.
- **onStop() stops only the engine that is speaking** (speakingPkg, set right before speak()); with none it stops
  nothing -- the walk over every engine is gone.
- **Proof:** speakpipe vs 236c56c, 60,000 scenarios: 0 hangs, 0 interrupted audio left playing, silence between
  chunks identical (3,887,688 ms both). 5 differ, all one kind: an interrupt within a few ms of a chunk's natural
  end -- the old empty flush landed a few ms before onStop's queued stop, so the chunk queued ahead was heard for a
  few ms (4 cases, 7 ms in all). The simulator gives a binder call no duration, so the saving itself does not show
  in its numbers. gradle-compile 0/0, invariants hold.

- **TalkBack's interrupt utterance builds no AudioTrack** (owner, same day: "aur bhi fast"). TalkBack cuts speech
  with speak("", ..., null) (FailoverTextToSpeech.stopAll / stopFromTalkBack, NO utterance id) on every touch and
  gesture interrupt; it never calls stop(). The empty branch did start()+done(), and start() makes AOSP build an
  AudioTrack in our process (SynthesisPlaybackQueueItem.run -> BlockingAudioTrack.init: createTrack, stop, release
  in audioserver) for no audio. Now done() only -- AOSP's own "done() was called before start()" path: a caller that
  gave an id still gets onDone. AutoTTS's N starts it: DELIBERATE DEPARTURE. `nativeRewarmTables()` moved below the
  empty check (it signalled the warm worker for the interrupt too). speakpipe vs 1a09f44 60,000: 0 differ (an empty
  utterance's callback is compared by done only); negative (done skipped) caught. Read and KEPT: onStop's early
  stop of the speaking engine (it pipelines the engine's stop work with our detection; the new speak's QUEUE_FLUSH
  would otherwise do it later, inline). start() at the engine's onStart for real speech was kept here too, and
  REMOVED later the same day (see "NO AudioTrack PER UTTERANCE" below).
- **CI: the release no longer waits for the baseline-profile job** (build 971 waited 41 min -- 11 compiling, 30 on the
  emulator -- and then its upload failed on the artifact storage quota, so 968-971 shipped no generated profile at
  all). `build` has no `needs`; it takes the newest `baseline-profile-*` an EARLIER run kept (`gh run download`,
  `actions: read`; a profile a build old still applies), else the hand-written ones. Profile retention 1 -> 7 days,
  R8 mapping 15 -> 7. All 205 artifacts (315 MB, 150 R8 mappings) deleted on the owner's word. The repo is PRIVATE:
  Actions minutes count, and the profile job is ~42 of a run's ~73 job-minutes -- so (owner: "han") it now runs
  ONLY WHEN DUE: a short `profile-due` job answers due when no `baseline-profile-*` artifact is kept or the newest
  is older than 6 days (jq `fromdateiso8601 | max // 0`, tested on empty / expired / live data); an API failure
  answers NOT due with a ::warning:: rather than spend 42 minutes on a guess. About once a week, then.

- **Latency, the last pass (owner, same day: "aur bhi fast ... antim charan"). Our side is at its floor; NO
  speaking-path change.** Re-traced with TalkBack's source (FailoverTextToSpeech: per swipe it sends
  speak("", QUEUE_FLUSH) then speak(text, QUEUE_ADD); setLanguage on us only when its attached locale changes)
  and AOSP's playback classes. Per swipe our process does ~1 ms of work (detection + the one speak() to the engine).
- **NO AudioTrack PER UTTERANCE ANY MORE (owner, same day: "audio wala ... jugaadu ... 1 MS ka bhi latency nahin";
  NOT the direct player).** Every utterance ends with done() alone (`finishCallback`); nothing calls start() but
  the keep-alive (`startCallback`, under syncLock, only while the utterance runs -- a start() after a done() would
  queue an item no done() finishes and block AOSP's playback thread). AOSP: done() with no start() dispatches
  onDone AT ONCE (+ one Log.w "done() was called before start() call"), stop() with no start() onStop at once.
  start() built a real AudioTrack in our process per swipe (createTrack in audioserver beside the ENGINE's own,
  a native thread, stop+release in front of TalkBack's onDone). What it gave was onStart/onBeginSynthesis:
  TalkBack's source uses onStart only for its latency stats (start actions: SpeakOptions.setStartingAction has no
  caller; TtsLogger empty); its queue moves on onDone/onStop. isSpeaking() unchanged (SynthHandler holds the item
  while onSynthesizeText waits). endSynthesis finishes any unfinished callback (O needed a started one).
  DELIBERATE DEPARTURE (AutoTTS's N/onStart start it). A screen reader that needs onStart would lose only that
  callback; revert = put `startCallback(callback)` back in the listener's onStart. releaseWaitWithoutSpeaking now
  sets the flag BEFORE its done() (as endSynthesis), so a speak-thread exit cannot let the keep-alive start late.
  **Proof:** speakpipe vs 63893e1 60,000: 0 differ, 0 hangs, silence identical; callbacks started 75,114 -> 0
  (now counted, and any new start fails the run); negatives `nodone`/`start` caught. check-all, selftest pass.
  **The one real cost left: a *Default voice switching language on a SHARED engine (Hindi<->Gujarati on
  Google).** AOSP's setLanguage = 4 binder calls, one of them getVoices(): Google's whole list (hundreds of
  voices), each Voice's Locale Java-serialized (Voice(Parcel) uses readSerializable; 500 Locales = 6 ms / 85 KB on
  a desktop JVM, several times that on a phone). A NAMED variant switches with setVoice = 1 call (voicesCache
  filled by the scan). So: pick a named (preferably "-local") voice for every language sharing an engine in Voice
  setup. Resolving *Default to the engine's default voice automatically is NOT exact (only setLanguage /
  getDefaultVoiceNameFor know it, the latter is hidden; mParams is not reflection-allowed) -- owner's call.
- **CI: run 972's red X was the baseline-profile job's device test** (973 passed with the same code; AGP's
  console said only "There were failing tests"). `why-failed.sh` now prints each failing device test's name,
  message and stack from the JUnit XML (both emulator jobs), and the profile step tries once more after
  printing the first failure. Tested on fake results (generic, ATF, none); workflow-shell OK.
- **The callback system swept again for useless work (owner, same day: "aur bhi aisi chijen ... faltu mein time
  badhati hogi ... usi jagah per").** One found and removed: after every accepted speak() the speak thread was
  woken to prefetch / queue ahead even when NO chunk waits (every one-language swipe) -- both functions return at
  once on an empty queue. Now posted only when one waits (speakChunk, and the queued-ahead chunk's onStart).
  Nothing refills the queue behind the check without posting itself (retryChunkElsewhere speaks what it puts back;
  an ahead chunk exists only when one waited). speakpipe vs 76dd9f9 60,000: 0 differ, 0 hangs, silences identical;
  speak-thread wake-ups 280,894 -> 235,722 (now counted); negative `nopost` (never post) FAILS (silence 3x).
  **Checked and left, with the measurement:** (a) CLD2 allocates ~175 KB per detection; glibc made that look like
  26 us, but Android's app-process allocator (Zygote: `mallopt(M_BIONIC_ZERO_INIT, 0)`, `M_DECAY_TIME 1`, read in
  AOSP main) costs 0.07 us per block -- measured with the NDK's static bionic: CLD2 1.7 us per call, buffer reuse
  changes nothing, so NO operator-new override. (b) TalkBack's empty interrupt makes AOSP's done() log
  "done() was called before start() call" (one logcat write); only start() avoids it = the AudioTrack. (c) The
  engine sends every audio buffer back to us (onAudioAvailable) because a chunk has an utterance id, which onDone
  needs -- the same traffic as TalkBack talking to the engine directly. (d) The re-warm check: mincore over the
  image = ~2 us, on the warm worker. (e) ADPF report: after the speak, rate-limited.

## NOTHING OLD: NO SHAREDPREFERENCES, NO RETRY, WRAPPER + CATALOG, ANDROID CLI, LIBS MAPPED FROM THE APK (owner, 2026-10-08 / 10-13, latest)
*"shared preferences, retry ... kuchh bhi purana nahin rakhna ... sab kuchh naye ke hisab se ... jitni bhi new
method hai vah saari use karo"*; 10-13: *"jo data store mein aata hai vah data store mein, jo proto buffer mein
aata hai vah proto buffer mein"* -- the settings STAY Preferences DataStore (no forced move to Proto DataStore).
- **SharedPreferences is gone from the app and its tests.** SharedPreferencesMigration, `legacyFileExists`,
  `sharedPrefsFile` and SettingsMigrationTest removed: every build since 10-07 moved the old XML and deleted it,
  so a phone that ran one has nothing left; a phone jumping from an older build starts with DEFAULT settings.
  **SharedPrefsManager is dissolved**: `iso3OfCode` (+ its 512 cache) is top-level in IsoCodes.kt, the reading
  mode is `LangStore.readingMode()/setReadingMode()`, the logging switch `LangStore.loggingEnabled()/
  persistLogging()`, the exit bookmark `LangStore.lastExitLogged()/persistLastExitLogged()`; no screen takes a
  `prefs` parameter. **Invariant #4c**: no old store, no retried settings read (2 selftest negatives).
- **No retry**: `LangStore.prefs` is the guide's pattern only -- catch IOException, emit emptyPreferences(); the
  `readFailed` latch stays (that process writes nothing). settingsread: one failure = read once, defaults, no
  write; the next process reads and writes; negatives retry/nocatch/norefuse/catchall all FAIL.
- **Old one-time migrations gone**: scanned_langs_iso3, disable_advanced_detection_default_off_applied,
  engine_fallback (and its removal on every write). Leftover keys in an old file are simply never read.
- **Build the current way**: Gradle Wrapper 9.8.1 (`gradlew`, distributionSha256Sum; the jar's SHA-256 equals
  Gradle's published one; setup-gradle validates it), **version catalog `gradle/libs.versions.toml`** -- every
  version incl. NDK/CMake/build-tools, read by CI and tools; plugins by `alias`; KGP on the buildscript
  classpath from the catalog (AGP 9's documented way to a newer KGP); `jvmTarget` dropped (built-in Kotlin takes
  compileOptions); configuration cache + build cache on; settings.gradle.kts repositories as Android Studio's
  template (google() limited to its groups); `android.useAndroidX` dropped (AGP 9 default). Kotlin **2.4.21**,
  androidx.tracing **2.0.4** (found by a one-off lint run with every check on; nothing else was behind).
- **CI**: JDK 21 (= local and Android Studio's); setup-android with command-line tools **23.0** (16111833) and the
  **Android CLI** (`android sdk install`) -- sdkmanager calls itself deprecated from 23.0 -- in ONE script,
  `tools/ci/install-sdk.sh` (used by all three jobs; success = package.xml/source.properties present, and only a
  HALF-installed package is ever removed: the first draft's cleanup deleted a COMPLETE NDK in a negative test);
  `tools/ci/clone-cld2.sh` likewise; Gradle through `./gradlew`.
- **Native libraries without legacy packaging** (`useLegacyPackaging` removed, AGP's default): stored
  uncompressed, 16 KB aligned, mapped straight from the APK, `extractNativeLibs=false`. Measured, release:
  arm64 APK 6,645,775 -> 8,375,343, armeabi-v7a 6,622,785 -> 8,295,701, universal 11,445,850 -> 14,865,938
  (download +1.7 MB per ABI); on the phone the extracted 6.5 MB copy is gone (~4.8 MB less in all). Play
  serves the bundle the same way. `native-pagesize.sh` now also checks each stored 64-bit library's OFFSET in the
  APK (negative: a library at offset 231 -> FAIL); CI runs it before publishing ("Check 16 KB alignment").
- **Play bundle**: CI builds `EasyVoice-<n>.aab` in its own Gradle run (AGP fails with ABI splits on:
  "Multiple shrunk-resources files found"); ~3 min, build cache reused. Published beside the APKs.
- **Manifest**: no `installLocation="auto"` (Android's page: a service on external storage "is killed and isn't
  restarted when external storage is remounted" -- the TTS engine IS a service), no `WAKE_LOCK` (never used), no
  accessibility attributes on the TTS `<service>` (they configure an accessibility service; cargo from AutoTTS).
- **New methods**: `localeOf` = `Locale.of` on Android 16+ (BAKLAVA), the constructor below (toiso3 proves both
  give the same Locale over every input shape; negative caught). The service's background work runs in a scope
  cancelled in onDestroy (was a throwaway CoroutineScope).
- **KEPT ON PURPOSE, each the only or the faster way**: `TextToSpeech.getLanguage()` (deprecated; the new
  `getVoice()` marshals the engine's whole voice list on every language switch -- the delay the owner heard;
  getLanguage reads memory); ~~the pre-26 audio-focus call~~ (the audio focus request is gone since 10-15); `onError(String)` (the framework's abstract method); Handler/HandlerThread/
  synchronized on the speaking path (current APIs; AOSP's TTS framework itself runs on them; a coroutine rewrite
  is risk without gain); the prestarted stop thread (owner, 09-02); Java 17 bytecode (Android's documented level);
  C++17 (CLD2 stays as it is).
- **Also**: a JVM crash log committed by accident on 10-06 (hs_err_pid1927.log) removed; `hs_err_pid*.log` ignored.
- **Verified**: gradle-compile 0/0 (Kotlin 2.4.21), lint "No issues found", check-all ALL PASS (minsdk 12 symbols
  incl. Locale.of/BAKLAVA), selftest EVERY CHECK FIRES (35 negatives); toiso3 800,000 calls + 150,678 localeOf
  inputs IDENTICAL (negatives fold 413 / locale 66,968 caught), chunkiso3, runlang, persist (vs 7d8649e and vs
  3038d16) IDENTICAL, settingsread ALL PASS (negative retry caught), coldstart, restore, speakpipe 200,000 0 differ,
  prefetch 400,000 0 differ, voicenow 3 x 400,000 0 differ, langstore 9,200,000, rebuild, voicelist, enginefinder,
  readers, scansched, scanyield, sortkeys, logger, uilists all pass. Signed release APKs + .aab built (throwaway
  key, deleted), exports + 16 KB (ELF and in-APK offset) + `zipalign -c -P 16` pass, manifest has neither
  WAKE_LOCK nor installLocation. The FINAL release build (owner's go-ahead) has every change: buildscript KGP
  resolves to 2.4.21, classes.dex calls Locale.of; exports, 16 KB (ELF + offset), zipalign -P 16 and apksigner
  pass, extractNativeLibs=false, the .aab carries both ABIs' libraries; key deleted. CI's first run is the first
  for the Android CLI install, Java 21, the wrapper validation and the bundle step.

## DATASTORE BY ITS OWN RULES, LINT AS A GATE, NO QUERY_ALL_PACKAGES (owner, 2026-10-08)
*"data store wale mein ... kuchh rah gaya ho ... library ke rule ke hisab se sab kuchh karo ... sab kuchh test
karke hi karna hai."*
- **DataStore read errors, the guide's own rule:** `LangStore.prefs` = `data.retry(1){IOException}.catch{IOException
  -> log, emit(emptyPreferences())}.first()`; any other exception is thrown. Before, an IOException came out of the
  service's FIRST read (`isLoggingEnabled`, unguarded, before super.onCreate) = a TTS service that could not start.
  **A process that once fell back to defaults writes NOTHING** (`readFailed`; `write`/`writeLater` refuse and log), so
  defaults never overwrite the real file. Proof `tools/verify/settingsread/run.sh` (the lifted real functions, the REAL
  DataStore JVM library + a fake store whose flow throws): healthy, one transient failure (retried), lasting failure,
  non-IO exception, unreadable path -- ALL PASS; negatives noretry / nocatch / norefuse / catchall all FAIL.
- **Migration handed over only while the old XML (or its .bak) exists** (`LangStore.legacyFileExists`, the library's
  own path definition `applicationInfo.dataDir/shared_prefs/<name>.xml`): MIGRATE_ALL_KEYS otherwise built a
  SharedPreferencesImpl + loader thread on every cold start. `SettingsMigrationTest.legacyFileIsWhereThePlatformWritesIt`
  proves the path on the device. (The migration never overwrites keys DataStore already has -- read in its source.)
- **Preload at process start:** `SettingsPreload` (androidx.startup `Initializer`, in LangStore.kt, manifest
  `InitializationProvider` meta-data, `startup-runtime:1.2.0` now declared) starts the read on Dispatchers.IO before the
  service's onCreate -- the guide's advice for synchronous readers. Release build: kept by name, in classes.dex
  (added to startup-prof.txt; the stale `DetectedRun` entry went, and gradle-compile.sh now fails on a profile class
  that does not exist -- negative-tested).
- **One snapshot per loader:** the service's `loadAllSettings` = `migrateLegacyScannedLangs` + LangStore's
  `loadModeLangs` (still guarded by autoLang) / `loadMode` / `loadFlags` -- same keys and defaults -- instead of ~25
  blocking reads (plus ~280 in getScannedLangs). `buildEngineList` one snapshot. The legacy scanned-langs move now
  WAITS for its write (writeLater could land after loadLanguages read). SharedPrefsManager lost its 16 readers and the
  generic getters; it keeps toIso3, reading mode, logging. **Invariant #4b is on the KEYS now** (only LangStore.kt may
  name a setting key); #4 also catches `LangStore.prefs(`/`settingsStore` on the synthesis path; selftest updated.
- **Engine calls on their own elastic view:** `Dispatchers.IO.limitedParallelism(Int.MAX_VALUE, "EasyVoiceEngineCall")`
  -- not counted against IO's 64 threads (coroutines' documented elasticity; `>= MAX_POOL_SIZE` returns the unlimited
  scheduler, read in Dispatcher.kt), so wedged engines cannot starve DataStore's own IO work.
- **Why the last process ended:** with logging ON, the service's start logs every `ApplicationExitInfo` (API 30+,
  `getHistoricalProcessExitReasons`, its own toString: reason, status, importance, memory) since the last one logged
  (`last_exit_logged` key), off the main thread. For the "suddenly stopped" reports.
- **QUERY_ALL_PACKAGES REMOVED** (Play-restricted; lint error). AOSP `AppsFilterUtils.canQueryViaComponents` matches our
  `<queries>` TTS_SERVICE intent against each app's manifest components (exported, enabled or not), and a package
  update swaps the rules in one `addPackage(isReplace)` -- so every engine stays visible. New on-device
  `PackageVisibilityTest`: the shell's `pm query-services` (same three flag sets) must equal the app's own engine list,
  and isInstalled/resolveService must answer for each.
- **Lint is a gate:** `lint { warningsAsErrors; abortOnError }`; default lint "No issues found." Fixed: NewApi (audio
  focus `@RequiresApi(O)`; `windowLightNavigationBar tools:targetApi="27"`), NonObservableLocale (Compose `LocalLocale`
  in LanguagesActivity/VoiceScreen; uilists harness taught it), UseSdkSuppress (test), Registered (EvActivity abstract).
  Suppressed AT THE LINE with the library-backed reason: InlinedApi x2 (ServiceCompat/ActivityCompat do the version
  check), PrivateResource (androidx's own On/Off words), DiscouragedPrivateApi (mCurrentEngine), ExportedService,
  DataExtractionRules + UnusedAttribute (manifest). `textReport/textOutput` are deprecated in AGP 9.4.1 -- not used.
  `tools/check/lint.sh` in check-all (negative: a reintroduced Locale.getDefault() -> FAILED); CI's accessibility job
  runs `lintDebug` before the emulator; why-failed.sh classifies lint failures. Left: AGP 9.4.1 itself calls the
  deprecated `Configuration.setVisible` (its BasePlugin/SourceSetManager, not our scripts).
- **Harness fixes found on the way:** readers' default ref is `1abbd7e~1` (HEAD has no recordsOf since 1abbd7e);
  toiso3's slice marker; ktimports knows `Class`.
- **Verified:** gradle-compile 0/0, lint No issues, check-all ALL PASS, selftest EVERY CHECK FIRES (33 negatives),
  settingsread, persist IDENTICAL, rebuild, langstore 9,200,000, toiso3, chunkiso3, enginefinder, voicelist, coldstart,
  restore, scansched, scanyield, voicenow 400,000 0 differ, runlang, readers 0 differ, logger, sortkeys, uilists,
  speakpipe 200,000 0 differ, prefetch 400,000 0 differ; signed release APKs build (throwaway key, deleted), exports and
  16 KB pass, manifest without QUERY_ALL_PACKAGES. The two new device tests run first on CI's emulator.
- **Researched, NOT done:** Direct Boot (TalkBack itself returns to the preferred engine after unlock; settings would
  move to device-protected storage), tracing-perfetto / ATrace, ADPF CPU_LOAD hints, C++20 (CLD2 + the PGO profile),
  ML Kit / TextClassifier language ID (CLD2 stays the only detector), SyntheticAccessor/IconExpectedSize (off by
  default; R8 removes accessors; nodpi art false positive). `libdatastore_shared_counter.so` is DataStore's own
  (multi-process only), 16 KB aligned.

## THE SETTINGS ARE JETPACK DATASTORE; EVERY LIBRARY ON ITS LATEST STABLE (owner, 2026-10-07)
*"jo library behtarin hai vahi ... shared preferences nahin use karna ... alag se class kyon ... sab kuchh naya karo."*
- **DataStore Preferences 1.2.1, used directly** (no wrapper class -- a first draft that put DataStore behind a
  hand-written SharedPreferences implementation was rejected by the owner and deleted). LangStore.kt holds the
  library's own delegate `val Context.settingsStore by preferencesDataStore(name = "easy_voice_settings",
  corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() }, produceMigrations = { listOf(
  SharedPreferencesMigration(it, PREFS_FILE)) })`: the old XML is migrated once (types kept, file deleted).
  `LangStore.prefs(ctx)` = `data.first()` (a `Preferences` snapshot); reads are typed keys
  (`p[intPreferencesKey(iso3 + "_speed")] ?: 100`). Writes: `LangStore.write(ctx) { }` (waits, was commit) and
  `writeLater(ctx) { }` (does not, was apply) both go through ONE queue (`Dispatchers.IO.limitedParallelism(1)`)
  so the file sees edits in order; a failed write is logged, never thrown. Persist functions fill a
  `mutablePreferencesOf()` delta ON THE CALLER'S THREAD from the statics; the queued edit only merges it.
  `Preferences.Key` equality is the NAME (read in the 1.2.1 sources), so removes and re-puts match the old keys.
  SharedPrefsManager keeps its name and reads the snapshot. No `getSharedPreferences` is left in the app.
- **Proof:** `tools/verify/persist/run.sh` now runs the NEW LangStore against the REAL DataStore JVM library (jars
  fetched into tools/.cache/datastore-<v>) and 3038d16's (the last SharedPreferences one) against a stand-in: 12,000 cases
  IDENTICAL, never under the list lock (negative: one key written from the wrong static -> 300 differ). The
  rebuild harness learned typed-key reads: IDENTICAL 12,004. New on-device `SettingsMigrationTest` (CI emulator):
  every key shape the app writes survives SharedPreferencesMigration with its type, and the XML is gone after.
  speakpipe 200,000 0 differ, prefetch 400,000 0 differ, restore, coldstart, scansched, scanyield, voicenow,
  enginefinder, voicelist, langstore, chunkiso3, toiso3, runlang all pass; check-all 0/0, selftest EVERY CHECK FIRES.
- **Updates:** core-ktx 1.19.1, collection 1.7.0, emoji2 1.7.0, navigationevent 1.2.0, tracing 2.0.3, Gradle 9.8.1.
  Re-checked latest: AGP 9.4.1, Kotlin 2.4.20, BOM 2026.09.00, NDK 30.0.16248370, CMake 4.1.2, build-tools 37.0.0.
  `EngineFinder.engineCalls` = `Dispatchers.IO.asExecutor()` (the library's blocking-call pool, a thread per
  waiting call) instead of a hand-made cached pool.
- **Second batch, same day ("sab kuchh ek saath"):** core library desugaring (`desugar_jdk_libs` 2.1.5) and the
  logger on java.time (`DateTimeFormatter`, immutable and thread-safe, was SimpleDateFormat) -- logger harness
  byte-identical over 5 x 4,000 ops; MainActivity's scan callbacks hop with `lifecycleScope.launch` (cancelled
  with the screen) instead of runOnUiThread. Verified after: debug and signed release APKs build (R8 keeps DataStore's
  protobuf fields, j$.time is in the dex), native exports + 16 KB checks pass, check-all 0/0, selftest. Toasts are KEPT: not deprecated, read by every screen reader, and a
  Snackbar queues (showSnackbar suspends) so the slider's -/+ value would lag behind repeated presses.
- **Third batch, the platform-API audit** (owner: "pure Android API ... androidx mein available ... manual"): every
  `android.*` the Kotlin touches was listed (60 types). Moved to androidx: LocaleSpan reading uses core-ktx
  `toSpannable()` + reified `getSpans<LocaleSpan>()`; the ADPF manager comes from core-ktx `getSystemService<T>()`;
  CheckVoiceData / GetSampleText extend androidx `ComponentActivity` (still finish in onCreate, Theme.NoDisplay).
  Already androidx before: ContextCompat (system services, receivers, permissions), ServiceCompat,
  NotificationCompat / NotificationChannelCompat / NotificationManagerCompat, PackageInfoCompat, HandlerCompat,
  ShareCompat, Activity Result API, `toUri`, `toBitmap`, `edit`. Platform-only, no androidx form exists: the whole
  TextToSpeech / TextToSpeechService / Voice / SynthesisCallback surface, PackageManager queries, bindService,
  Settings.Secure, Process priority, PerformanceHintManager, SystemClock, Looper. Verified: compile 0/0, check-all,
  selftest, speakpipe 200,000 / prefetch 400,000 / voicenow 400,000 0 differ, coldstart, restore, chunkiso3, runlang,
  langstore, persist, logger; signed release APK builds, exports + 16 KB checks pass.
- **Looked at, NOT changed, and why:** the speaking path's HandlerThread / synchronized / wait-notify / stopExec
  (AutoTTS-proven and harness-proven; a coroutine rewrite there is the riskiest change possible); Navigation
  Compose (no accessibility handling; screens are announced by their window titles); audio focus (androidx.media's
  compat is deprecated, media3's is @UnstableApi with Guava); the logger's SimpleDateFormat (java.time needs API 26
  or desugaring at minSdk 24 -- DONE in the second batch).

## A GENERATED BASELINE PROFILE, MADE ON CI'S EMULATOR EVERY BUILD (owner, 2026-10-07)
*"3 and 5 complete test karke"* -- item 3 of the kernel-level list.
- **`:baselineprofile`** (com.android.test + `androidx.baselineprofile` 1.5.0, benchmark-macro-junit4 1.5.0,
  uiautomator 2.4.0; root build.gradle.kts declares com.android.test 9.4.1 and the plugin). One test,
  `BaselineProfileGenerator`: open the app (the scan), then for Mixed / Auto / Dual (tapped by contentDescription),
  pressHome (onPause persists the mode) and speak 10 screen-reader-shaped texts (labels, time, number, emoji,
  Latin+Devanagari+Gujarati) through a `TextToSpeech` client bound to `com.sachinbaria.easyvoice`; every step
  tolerates a missing engine/label. maxIterations 5, stableIterations 2 (the default 15 could outlast the job);
  includeInStartupProfile = true. Its manifest `<queries>` our package + TTS_SERVICE.
- **App:** applies the plugin with `mergeIntoMain = true`, `automaticGenerationDuringBuild = false`,
  `baselineProfile(project(":baselineprofile"))`. Output path `app/src/main/generated/baselineProfiles/` (gitignored);
  the hand-written `baseline-prof.txt` and `baselineProfiles/startup-prof.txt` stay and merge with it.
- **CI:** new job `baseline-profile` (accessibility job's emulator, API 34 google_apis: BaselineProfileRule needs no
  root at 33+) runs `:app:generateBaselineProfile` and uploads `baseline-profile-<n>`. The **build job now
  `needs: baseline-profile` with `if: !cancelled()`**: it downloads the artifact (continue-on-error) before
  assembleRelease; without it the APK still ships, with a warning, and the release notes say which ("Baseline
  profile: ..."). COST: the APK is published only after the profile job (~10-15 min later than before).
- **Proven locally (no KVM here, so NOT the device run itself):** both APKs build (`:baselineprofile:assemble
  NonMinifiedRelease`, `:app:assembleNonMinifiedRelease`, throwaway key); a marker file in the generated dir appears in
  `merged_art_profile/release/.../baseline-prof.txt` (the release build really uses it); `assembleRelease -PevAbiSplit`
  unchanged (no generator task runs), exports + 16 KB checks pass; check-all compiles :baselineprofile too (0/0);
  workflow-shell parses the new step under dash. **The first CI run is the first time it executes on a device.**

## NATIVE PGO, AND CLD2 READ 4 MB PAST A TABLE FOR A U+0000 (owner, 2026-10-07)
*"3 and 5 complete test karke kar do"* -- item 5 of the kernel-level list (PGO of the native core).
- **`tools/pgo/run.sh [--update]`** trains with the NDK's OWN clang 21: static x86_64- AND i686-android executables
  run on this Linux kernel as they are (the NDK has no host profile runtime), around `tools/pgo/fakejni.h` (a JNIEnv
  without a JVM, ART string behaviour, every unused slot aborts) so `driver.cpp` calls the REAL JNI entry points over
  the corebytes corpus, weighted to mix-mode defaults under {hi,en,gu}. 32-bit too because size_t/long mangle
  differently: x86_64 alone left 31 core functions with no record on armeabi-v7a. Profile:
  `app/src/main/cpp/pgo/easyvoice.profdata` (113 KB, deterministic); CMakeLists passes `-fprofile-instr-use` (compile
  + link, OBJECT_DEPENDS). Static functions are keyed by the source BASENAME, so CI's paths do not matter (proven:
  the same core from another directory fits).
- **Proof (run.sh, all steps):** profile identical to the committed one; plain vs PGO build (shipped flags) **917,754
  answers byte-identical**; arm64-v8a AND armeabi-v7a compile with `-Werror=profile-instr-out-of-date` and
  `-Werror=profile-instr-missing` (0 and 0); ASan+UBSan over the whole training run clean. Measured (callgrind,
  x86_64-android): the core's own instructions **-8.9%** (buildMixChunks -13%, CLD2 DetectLanguageSummaryV2 -7.6%);
  wall clock ~5-7% (noisy). Cost: library +15 KB raw / +10 KB gz per ABI (Gradle's real arm64 .so 6,521,256).
- **Stale profile = check-all FAILS** (`tools/check/pgo-fresh.sh`: the core alone for arm64 with both -Werror;
  negative: one changed branch -> "1 has mismatched data"). After ANY tts_engine_core.cpp edit: `run.sh --update`.
  NOTE: `-w` silences a -Werror'd warning too -- the first draft of both checks passed a stale profile that way.
- **THE BUG PGO FOUND (`cld2Bytes`):** CLD2's UTF8GenericProperty* assume valid UTF-8. JNI modified UTF-8 spells U+0000
  as C0 80; C0 answers the table's error state 32768, then `Tbl_0[32768 << 6]` = 4 MB past a 32 KB table. The NDK
  driver and an ASan build of HEAD's core both SEGV on "plain\0after nul" (auto mode); on a phone it is garbage or a
  dead TTS process. Both CLD2 calls now get bytes where any ill-formed byte is a space (same length, offsets hold;
  ART's lone-surrogate ED A0..BF kept: the table has rows for them, probed). corebytes vs HEAD: 96 records differ,
  ALL in the three corpus texts holding U+0000, old answer garbage ('sa', UNKNOWN), new the right one ('hi', 'en').
  devanagari 64/64, onecall 0 differ, stress 0 wrong, segmenter (only the known '£'), registernatives, latency pass.

## "DOWNLOAD VOICE DATA" IN THE CONFIGURATION ROW'S MORE ACTIONS (owner, 2026-10-07)
*"Mor action ... download voice data ... jo TTS select kiya hai ... available hai vahan per."*
- `ConfigurationScreen`'s three-dot menu gains **"Download voice data"** after Delete/Disable, shown ONLY when the
  engine configured for that language resolves `TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA` (declared in
  `<queries>`), and it opens that engine's own screen. Resolved inside the menu's content, so the package manager is
  asked only when the menu opens. A failed start Toasts. No new screen, no new dependency.
- Test `AccessibilityChecksTest.configurationRowMenuShowsVoiceData`: menu left open, option shown exactly when the
  emulator's Google TTS has an installer, ATF over it. check-all 0/0, selftest EVERY CHECK FIRES.

## THE CORE'S ANSWER IS READ IN PLACE; ITS REPEATED STRINGS ARE MADE ONCE (owner, 2026-10-07)
*"teesra chautha aur paanchva ... 4 aur 5 kar do."* From a list for the voice-switch gap; measured first and stated
to the owner as microseconds, done on their word. Item 3 (speak the next chunk from onDone's binder thread) NOT done:
every speak-thread step is serial by design (no locks on currentPair/queue/ahead), and locking them costs more than
the ~0.1 ms hop. Item 1 (route all audio through our own callback) declined by the owner: resampling = quality loss.
- **4 (C++) `constantJavaString`**: a decimal 0..399 or "" in an answer (field counts, types, the retired "0", the ""
  fold slot, latin flags) is a GLOBAL ref made once per process (atomic slot, CAS; the loser deletes its own) instead
  of a NewStringUTF per call. corebytes vs HEAD: 895,440 cases 0 differ; Java strings made 7,934,998 -> 4,074,529
  (now counted in corebytes/main.cpp). Negative (slot = last digit only): 44,608 differ.
- **5 (Kotlin)**: `recordsOf`/`detectedRunsOf`/`runsFromFlat`/`detectLanguageRuns`/`DetectedRun` are gone;
  `forEachRecord` / `forEachDetectedRun` / `forEachRun` (inline, by index, no list/view/run object) and `fieldInt`
  (one digit without a parse). `detectedLangOf(lang, latin, ..., RunLangMemo?)`: one map per latin flag, no joined key.
  New `tools/verify/readers/run.sh [ref]`: HEAD's readers vs the tree's over oldnew's 54k real core answers + edge
  cases, quick on/off: 162,456 readings 0 differ; per answer 4.5 us / 747 B -> 1.4 us / 198 B (desktop JVM).
  Negative (latin flag flipped): FAILS. runlang IDENTICAL (gen takes RunLangMemo; negative memo-ignores-latin 18,416).
  oldnew unchanged at its known 1550 vs ae274b9 (gen.py lifts `private inline fun` now).
- Re-run: check-all 0/0, selftest EVERY CHECK FIRES, speakpipe 200,000 0 differ, onecall 0 differ, stress 0 wrong,
  devanagari 64/64, registernatives, latency.

## EVERY SCRIPT GETS A SPAN SLOT; DETECTION TESTED ACROSS ALL SCRIPTS (owner, 2026-10-07)
*"sabhi lipiyon ka kiya hai ya bus devnagri ka ... mujhe sabhi lipiyon ka sahi detection."*
- **Measured first** (`tools/verify/devanagari/run.sh`, now every script, real core + CLD2 + real JNI): 19 script-fixed
  languages all enabled together, Bengali/Assamese, Chinese/Japanese, 13 Latin languages together, 4 Cyrillic,
  Hindi/Marathi/Nepali, Arabic/Urdu/Persian -- all right. **Wrong: Thaana (Dhivehi), Cherokee, Syriac** -- read by the
  LATIN voice although CLD2 itself says dv/chr/syr 100%. Cause: libcld2's 25 script slots give those scripts NO slot, so
  they joined the run before them (Latin) and never reached CLD2. AutoTTS the same: DEPARTURE.
- **Fix (`gen_tables.py`, `SLOT_EXTRA`/`SLOT_OTHER`):** Syriac 26, Thaana 27, Cherokee 28, Canadian Aboriginal 29,
  Mongolian 30, Tagalog 31, Limbu 32 (the scripts CLD2 has a language for); every other real script 33 (CLD2 answers
  its `xx-Script` pseudo-code, latin = false, so the non-Latin preferred voice reads it, never the Latin one). A slot
  above 25 goes to CLD2 (`b.hi`), hint/fallback UNKNOWN; tables hold 40 slots. The 25 old slots are untouched.
- **Proof:** devanagari 64/64 (was 60/62; the Dhivehi/Cherokee inside an English sentence now come out as their own
  span); unicode slot IDENTICAL to the UCD (reference.py has the new rule); corebytes 895,440 0 differ (its texts hold
  none of the new scripts), segmenter unchanged, scriptfamily IDENTICAL, stress 0 wrong, onecall 0 differ; check-all
  (ktimports learned `ThreadLocal`), selftest EVERY CHECK FIRES. **Harness trap fixed:** the five real-core harnesses
  rebuilt an object only when its .cpp changed, so an edited generated header was invisible (it hid this very fix on
  the first run); they now rebuild when any .h beside the source is newer.
- **What cannot be better:** a language CLD2 has no model for (e.g. Santali in Ol Chiki) can only be told by its
  script, and no voice may speak it.

## KERNEL-LEVEL HINTS, AND THE LAST HAND-TYPED UNICODE GOES (owner, 2026-10-07)
*"Karnal level per ... bahut jyada hi fast ... unic code ka detection ... jo old hai vahan per sab kuchh update kar do."*
Twelve items, all done, each proven.
- **1 Synthesis thread priority:** AOSP builds `SynthThread` at THREAD_PRIORITY_DEFAULT (read in
  TextToSpeechService.java, main). `boostSynthesisThread()` raises it to THREAD_PRIORITY_AUDIO once (ThreadLocal).
- **2 ADPF (API 31+):** `PerformanceHintManager.createHintSession([synthesis tid, speak thread tid],
  HINT_TARGET_NANOS = 1 ms)`; each utterance reports entering onSynthesizeText -> first speak() accepted
  (`reportSynthesisWork`). The target is ADPF's required parameter, nothing waits. Null session = unsupported, no-op.
  Closed in onDestroy. minsdk allowlist has the four API-31 names (@RequiresApi(S) methods behind SDK_INT >= S).
- **3+4 image_warm.h rewritten:** one detached worker: at load WILLNEED (128 KB pieces) then MADV_POPULATE_READ
  (22, Linux 5.14+, EINVAL on older = step 1 stands); then it waits on a condvar. `nativeRewarmTables()` (new JNI,
  called at every onSynthesizeText start: mutex + signal) makes it mincore() the segments and read back only the
  128 KB pieces the kernel dropped. Proof `tools/verify/warmtables/run.sh`: first read of every page 2.5 -> 0.07 ms,
  minor faults 59 -> 1; after MADV_PAGEOUT + DONTNEED (0 of 1643 resident) an utterance start brings 1643 back.
  Negatives noadvise / nopopulate / norewarm all FAIL.
- **5 DEX startup layout:** `experimentalProperties["android.experimental.r8.dex-startup-optimization"] = true`
  (release; the property read out of AGP 9.4.1's ApplicationTaskManager) + `src/main/baselineProfiles/startup-prof.txt`
  (27 service-path classes, explicit, no wildcards). Local release build: classes.dex now holds exactly those 25
  classes R8 kept, everything else in classes2.dex.
- **6 RegisterNatives** in JNI_OnLoad, ONE method per call (a drifted signature costs only that binding; the Java_*
  names stay exported as the fallback). Proof `tools/verify/registernatives/run.sh`: the C++ table vs javap of the
  compiled class (7/7 IDENTICAL; negative `sig` FAILS), then a REAL JVM loading a build whose only export is
  JNI_OnLoad -- every native call works (negative `noregister`: UnsatisfiedLinkError).
- **7-12 Unicode from UCD 18 (gen_tables.py, + LineBreak, SpecialCasing, DerivedCoreProperties fetched):**
  `kUniJavaSpace` (one `isJavaWhitespace`, was typed twice -- identical), `kUniDigit` (Nd; `decimalDigitValue`;
  smart numbers, clock time, respace, phone shape, number edges, clsCLD2.c's first-letter skip -- AutoTTS used
  ASCII [0-9]: DEPARTURE), `kUniCurrency` (Sc outside ASCII, plus AutoTTS's 20A0-20CF block: DEPARTURE),
  `kUniNoSpace` (Line_Break SA ID CJ H2 H3 JL JV JT letters, ADDED to d0.p's blocks), `lowerCaseRoot` = Java
  toLowerCase(Locale.ROOT) exactly (simple Lowercase_Mapping + U+0130 + Final_Sigma; `static_assert` if
  SpecialCasing gains another unconditional mapping), Kotlin `UnicodeTables.scriptOf` (Voice setup's sample check,
  was the phone's Character.UnicodeScript). Proof `tools/verify/unicode2/run.sh`: all 1,112,064 code points vs the
  JDK (isWhitespace, isDigit/digit, CURRENCY_SYMBOL, toLowerCase, UnicodeScript) -- 0 differ wherever the JDK
  knows the code point (digits 90, lowercase 75, scripts 22,609 newer than JDK 21); 21 sigma/I-dot strings 0
  differ. Negatives nosigma / ascii-digits / ws / script all FAIL.
- **What it changes, measured:** native digits stay inside their own script's run (the Hindi voice reads ०१२३, as
  before); segmenter vs AutoTTS differs only on '£' (now currency, joins the number: 270 cases, one text);
  corebytes vs the last commit 1,680 records differ, ALL explained (144 non-ASCII digits: auto mode's fallback now
  skips a leading number to the first letter -- "１２３ Hello" is en, was UNKNOWN; 1,536 the '£' text).
- Re-run: check-all 0/0, selftest EVERY CHECK FIRES, speakpipe 200,000 0 differ, prefetch, coldstart, restore,
  scansched, scanyield, enginefinder, normalizer, scriptfamily, langcodes, unicode, devanagari 17/17, stress 0
  wrong, onecall 0 differ, latency; local release APK: exports only Java_*/JNI_OnLoad, 16 KB aligned.

## FOUR DELAYS REMOVED BY ORDERING THE WORK, NOT BY CLOCKS (owner, 2026-10-07)
*"yah Sare Charon fix Karne hain ... Jugaad Wale Hain Mujhe properli chahie Jo logicaly hone chahie."*
- **1 The next chunk's language loads the moment the engine ACCEPTS this chunk** (speakChunk: `speak() == SUCCESS`
  -> `speakHandler.post { prefetchNextLanguage(); queueNextAhead() }`), not at onStart: from acceptance the engine owns
  the chunk, so its whole start-up time was idle. onStart still starts it for a chunk QUEUED AHEAD (that one cannot
  earlier: the chunk in front holds the one prefetch slot). **Found by the harness on the way, an OLD bug:**
  `retryChunkElsewhere` kept a prefetch made before the retry, and switchToAlternative had moved engineIndex, so the
  next chunk was spoken/queued on the retry's engine with the language loaded on another -- **old: 1,971 chunks handed
  to an engine in a language they do not need; new: 0**. A prefetch is "the last load", so the retry drops it
  (`prefetchedLang = ""`) and the retry's own speak() starts the next load. speakpipe now counts that at speak()
  (`run.attempts`, `wrongIn`); an utterance the old code got wrong is a fix (and what followed from it in that
  scenario), never a difference; any new wrong voice fails. 200,000 scenarios 0 differ, 0 hangs, 0 longer gaps.
  Negative (retry keeps the prefetch): 240 differ, new wrong 246 -- caught.
- **2 The CLD2 tables are read in at library load** (`app/src/main/cpp/image_warm.h`, called first in JNI_OnLoad):
  madvise(MADV_WILLNEED) over this object's read-only PT_LOAD segments, found with dl_iterate_phdr, on a detached
  thread, IN 128 KB PIECES (the kernel reads one readahead window per request -- one whole-segment call read only
  ~4 MB of 6.4; measured). Nothing is detected, copied or pinned; the library load is the event. `make_core_inc.py`
  drops the include (only JNI_OnLoad uses it). Proof `tools/verify/warmtables/run.sh` (real core + CLD2 built as a
  .so, file pages evicted, one process per round): resident at first read 121 -> 1636 of 1636 pages, first read of
  every page 3.0 -> 0.28 ms (container NVMe; phone flash is slower). Negative (MADV_NORMAL): FAIL.
- **3 A background scan reads an engine only while nothing is being spoken** (`ScanYield.kt`, pure Kotlin):
  `scanLanguages(..., yieldToSpeech = true)` from tryOwedScan; every step of the walk (first engine, next, retry)
  goes through `walk.step {}`, which parks it while `synthesizingNow` (set/cleared around onSynthesizeText); the end
  of an utterance (`ScanYield.speechEnded()`, posted only if a step is parked) runs it. The 180 s watchdog counts
  WALKING time only (taken down while parked, put back with what was left). The user's scan does not yield. Overlap
  left: at most one read that started in a gap. onDestroy releases a parked step. Proof
  `tools/verify/scanyield/run.sh` (the real file, virtual clock, 100,000 histories): 0 reads during speech, 0 scans
  unfinished, 0 user scans waiting, watchdog 0 early / 0 missed (1,639 walks past budget). Negatives nogate /
  noresume / nopause all FAIL.
- **4 The main screen does not wait for a scan it already has**: `scanning` starts false when this process holds a
  finished scan (`lastScanEngines` non-empty -- the service's startup scan or the last one), and the scan runs behind
  the settings. Its result is APPLIED (`scanLanguages(..., publish = ...)`, finalize split into finalizeScan +
  publishScan) only while MainActivity is in front: Voice setup / Languages / Mode settings hold entries of the list
  they opened with (VoiceScreen captures `entry`), so a rebuild under them would lose edits. A held result runs in
  onResume (after that screen's onPause persisted) or onDestroy; publishScan re-checks the generation. First run
  still shows the scanning screen (nothing to show). Not harness-proven (Activity lifecycle); gradle-compile 0/0.
- Re-run: check-all 0/0, selftest EVERY CHECK FIRES, prefetch 400,000 0 differ, scansched 0/0 (fake took the new
  param), coldstart, restore, enginefinder, corebytes 895,440 0 differ, segmenter, scriptfamily, normalizer,
  langcodes IDENTICAL, oldnew 690 (the known Unicode-18 baseline), devanagari 17/17, latency.

## SWITCHES ANNOUNCE ON/OFF AGAIN: COMPOSE 1.11 CHANGED THE EVENT (owner, 2026-10-07)
*"switch on off karte hain to TalkBack announce nahin karta ... Samsung ... components use karo ... manually nahin."*
- **Cause, read in the libraries:** Compose UI's delegate reports a ToggleableState change with
  `CONTENT_CHANGE_TYPE_STATE_DESCRIPTION` in 1.8.3 / 1.9.0 / 1.10.0 and with **`CONTENT_CHANGE_TYPE_CHECKED`**
  from **1.11.0** (1.12.1 shipped here; 1.13.0-alpha03 still does it). That flag is **API 36**; Android 15 and
  older, and TalkBack builds that do not know it, drop it. Open-source TalkBack (google/talkback, 2026-03) has
  `supportCheckedAccessibilityEvent()` and never calls it. And TalkBack's click rule
  (`EventTypeViewClickedFeedbackRule`) says NOTHING for a node that has a state description -- it waits for the
  STATE_DESCRIPTION change -- while Compose gives every Role.Switch one ("On"/"Off"). So: silence on toggle.
- **Fix (`SettingSwitch`, the only switch in the app):** its clearing node also sets
  `stateDescription = stringResource(androidx.compose.ui.R.string.state_on / state_off)` -- androidx's OWN words,
  the ones Compose already used, so nothing is hand-written; the change now fires the delegate's StateDescription
  branch (`CONTENT_CHANGE_TYPE_STATE_DESCRIPTION`), which every TalkBack speaks. Test:
  `AccessibilityChecksTest.switchStateDescriptionChangesOnToggle`. Not changed: checkboxes (Compose gives them no
  state description, so TalkBack's click rule speaks checked/not checked itself) and radio rows.

## BACKUP TTS IS PER LANGUAGE, ON THE VOICE SETUP SCREEN; TWO SMALLER LOADS (owner, 2026-10-06)
*"pahla aur dusra karna hai ... backup TTS ka option ... voice wali activity ... us language ke liye ... switch hai
uske upar rakhna ... purana delete karke bilkul nai tarike se ... test karke."*
- **Backup TTS moved from the Advanced tab to Voice setup, one switch per language**, above "Dedicated engines".
  Storage: one key `backup_languages` (comma iso3) read into the static `EasyVoiceTtsService.backupLangs`
  (immutable set, replaced whole); `LangStore.setBackup` writes it at once; `backupFor(lang)` is the only test.
  Migration (`loadBackupLanguages`): an install with the old global `engine_fallback` ON gets every configured
  language once; the old key is removed. Gates per language: switchToAlternative, retryChunkElsewhere (the
  chunk's language), the onError hand-over (`makeListener(..., lang)`), EngineFinder.repointUninstalled (per key).
- **The search is rewritten** as `findBackupEngine(lang, tried)`: (1) the last scan's voices in scan order, (2)
  every live engine asked isLanguageAvailable, (3) installed engines not up are brought up for the next chunk;
  the first that LOADS the language wins. It loads at `"*Default"` (the variant setUpAlternative stores) -- it
  passed "", which loadVoice reads as "keep this engine's current voice", so another language's named voice
  could be kept. The setting is still updated at the moment of failure (owner's 2026-09-23 decision).
- **Item 1:** the scan's getVoices() of a LIVE client (`liveClientFor`) is handed to that client's
  `voicesCache` (`offerVoices`, on main, identity-checked against `wrapper.tts`, only into an empty cache): the
  first switch to a NAMED voice no longer marshals the same set again.
- **Item 2:** `loadLanguage(..., stale)` -- the prefetch passes "my utterance ended", asked after the monitor is
  taken, so a stale prefetch that won the (unfair) lock over a new utterance's load does no setLanguage.
- **Proof:** speakpipe 40,000 scenarios 0 differ (fallback scenarios = backup on for every language); negative
  `nobackup` caught (1,300); `stalewins` NOT caught and equal by construction (the simulator runs each step
  whole, and a stale prefetch's result is never used). persist 120,000 IDENTICAL (the two backup keys are the
  intended change and are left out of the comparison). New ATF case `voiceSetupBackupOn`. check-all 0/0.

## BUILDS 951 AND 952 ARE REVERTED; A LANGUAGE SWITCH DROPS ONE VOICE-SET MARSHAL (owner, 2026-10-06)
*"951 aur 952 ... vah changes hata do ... 950 wala hi theek hai ... performance top notch ... koi jugaad nahin."*
- **Reverted** (515646e; tree byte-identical to e2d0895 = build 950): the quick-read lone-matra change (78b8dfb) and
  the script audit (a7b7f33). For comparison Vajra TTS 1.1.0 was decompiled: no detection library, Unicode block
  ranges + Hindi/Marathi word lists, and a lone matra rewritten to a HAND-WRITTEN name before the engine sees it.
  Not adopted.
- **loadVoiceImpl, *Default request, voice name unknown after a setLanguage, logging off:** the current voice's locale
  comes from the client's params via `TextToSpeech.getLanguage()` (AOSP: "No service call"; setLanguage stored the
  chosen voice's getISO3Language/getISO3Country/variant there) instead of `voiceNow()`'s getVoices() marshal.
  `localeMatchesParams` = localeMatches over those fields. Kept in `EngineWrapper.paramLocale` exactly as long as
  voiceNow would keep its voice (dropped by the `currentVoiceKnown = false` setter and by forgetClientState). If the
  engine stores a NAMED variant for the locale, the name is fetched as before. Hindi<->Gujarati on one engine: per
  switch 5 binder calls / 2 voice-set marshals -> 4 / 1.
- **NOT done, and why:** a cached setVoice instead of setLanguage would save the other marshal but cannot be exact --
  whether the engine's default voice for a locale changed is only knowable via getDefaultVoiceNameFor, which
  TextToSpeech does not expose.
- **Proof `tools/verify/voicenow/run.sh [ref]`:** the real loadVoice family of the ref and of the working tree against
  an AOSP-line-accurate fake: engines alive, voices installed **400,000 cases 0 differ** (logging on: identical calls).
  Reported, not failed: an engine that died BEFORE our keep-alive noticed (76 of 400,000: found at the load instead of
  at the speak; the real notice runs forgetClientState), and a voice uninstalled mid-session with no package event
  (603: the staleness the 2026-09-11 voice cache already accepts). Negatives caught: name never fetched (17), any
  variant (383), country ignored (1,073), known voice bypassed (138), remembered locale outliving a setLanguage
  (1,054). prefetch 400,000 / speakpipe 200,000 0 differ (both fakes got getLanguage); restore, voicelist, coldstart,
  chunkiso3 pass; check-all 0/0, selftest EVERY CHECK FIRES.

## THE UNICODE IS GENERATED FROM UCD 18.0 NOW, NOT TYPED BY HAND (owner, 2026-10-06)
*"detection Mein Ham Jo Unicode use kar rahe hain ... bilkul Purana Hai ... latest likho aur latest hisab se karo."*
Every Unicode table the app reads comes from `tools/unicode/gen_tables.py` over `tools/unicode/ucd/` (UCD 18.0.0,
emoji 18.0, fetched from unicode.org) into `app/src/main/cpp/unicode_tables.h` and `UnicodeTables.kt`. **Do not
edit those two files; regenerate.** check-all runs `gen_tables.py --check`. To move to Unicode 19: new files in
tools/unicode/ucd, run the generator, then `tools/verify/unicode/run.sh` and the detection harnesses.
- **isEmoji** = Extended_Pictographic + Emoji_Component minus # * 0-9 and ZWJ (was a Unicode-11-era hand list: missed
  every newer emoji and the tag characters, so 🟠🫠 went to the NON-LATIN voice and tag flags were cut). Unicode
  18's Ext_Pict no longer lists some old symbols (★ U+2605), so those stopped being emoji -- per the data.
- **isLetterCodepoint** (Java isLetter, smart-number keyword edges) = General_Category L*.
- **span script slot** (`spanScriptSlot`, libcld2's classifyScript) = Script, else a single-slot Script_Extensions,
  else none (the danda stays neutral by the data). Adds CJK Ext G-J, Cyrillic Ext-C/D, Arabic Ext-B/C, Mtavruli,
  Myanmar/Ethiopic extensions...; × ÷ and U+FEFF are neutral now.
- **bidi strip** = Bidi_Control (adds the isolates U+2066-2069). **Latin buffer** (`isLatinBufferCp`) = c3.w's
  blocks PLUS Script=Latin (only adds). **fold** = clsCLD2.a first, then styling compatibility forms to one ASCII
  letter/digit (85 new: outlined digits, modifier capitals...; not Latin-1 ª º, not emoji ℹ).
- **script-family fallback** (a.java): where its Unicode-6 block ranges give nothing, the Script picks the same
  family a.java gives that script (only fills "un"/"" answers). Kotlin `isLatinCommonInherited` = own table, not
  the phone's Character.UnicodeScript.
- **Not changeable:** CLD2's own internal script/quadgram tables (generated 2014 by tools not in its repo).
  VoiceRows' Test-sample script check still uses the platform (UI only).
- **Proof:** new `tools/verify/unicode/run.sh`: every one of 1,112,064 code points through the real functions vs an
  independent reading of the UCD -- fold, emoji, letter, slot, latin buffer, bidi, family, Kotlin all IDENTICAL;
  changed vs the old tables: fold 85, emoji 2,145, letter 117,750, family 7,986. Negatives caught (tag chars lost 95,
  danda as Devanagari 2, a letter lost 2, an isolate lost 1, wrong fallback family 81, fold without clsCLD2.a 132).
  segmenter IDENTICAL 163,296 vs AutoTTS; scriptfamily identical wherever a.java answers (32,806 added; negative:
  an old answer changed = BAD 120); normaliser IDENTICAL; corebytes vs the last commit: 6,536 records in 11 texts
  differ, every one a Unicode-18 change (new emoji, fullwidth/small-caps Latin now "en", an unassigned code point no
  longer "Lao"); oldnew 690 (the coloured-circles text); onecall, stress, devanagari, runlang, langstore pass;
  `make_core_inc.py` pastes the table into slices. check-all 0/0, selftest EVERY CHECK FIRES.

## THE DOUBLE-WORK SWEEP: SEVEN ITEMS, BOTH SIDES (owner, 2026-10-06)
*"double double processing ... Kati side bhi aur Si plus plus side bhi ... ek hi bar mein ... saaton kar do test karke."*
Read first: the first chunk is NOT loaded twice (speakChunk(true) never reloads after the preflight). What was left:
- **1 One Java string per distinct short value** (`toJavaStringArray`): counts, types, the retired "0", the "" fold
  slot, latin flags and language codes were each a NewStringUTF; values of <= 8 bytes are shared (<= 32 per call).
  Over corebytes' answers: Java strings made 560,532 -> 297,248 (53%).
- **2** processDirect moves the utterance into the segmenter (was a full copy). **3** `foldAndSpansFlat(..., forRecord)`
  / `languageSpansFlat(..., blankWhole)` never build the fold slot or a whole-chunk span that processDirect sent as ""
  (built, compared, cleared before). **4** records and spans are MOVED into the answer.
- **5 `TextChunk.iso3()`** memoises toIso3(lang) per chunk (keyed by lang, one immutable Pair);
  `SharedPrefsManager.toIso3Cached` is the static cache both reach.
- **6 `LangStore.loadPlan(raw, lang, mode)`**: onLoadLanguage's isAvailable(raw) + voiceTargetFor(lang) in ONE walk
  (logging off; logging on keeps the old calls and log). **`parseVoiceNameAsLocale` caches** (256, NO_LOCALE = null).
- **7** the prefetch's engineFor(raw) check comes from the same plan: `loadLanguage(..., needEngine = true)` answers
  null for "no engine" (logging on: old engineFor + onLoadLanguage pair).
- **Proof:** corebytes 895,440 cases 0 differ (negatives: share by length 877,168; blank any offset-0 span 11,264;
  shared ref freed early = abort; NOT caught and output-equal by construction: fold slot built again); langstore
  9,200,000 IDENTICAL incl. every raw/lang/mode loadPlan (negatives 839,250 / 539,125 / 910,692 / 1,440,000);
  voicelist 3,984,980 IDENTICAL incl. 200,000 cached-vs-old parses (negatives sentinel leak, key cut: FAILED);
  new `tools/verify/chunkiso3` IDENTICAL (negative nokey 1,788,624); speakpipe 200,000 0 differ (logging off on
  every other seed; the no-engine negative is invisible to its fake engine -- langstore proves that part); prefetch
  400,000 0 differ; toiso3, runlang, coldstart, restore, scansched, enginefinder, oldnew, onecall, stress, segmenter,
  devanagari all pass; check-all 0/0, selftest EVERY CHECK FIRES.

## THE SECOND PERFORMANCE SWEEP: ELEVEN ITEMS, COLD START FIRST (owner, 2026-10-01)
*"process over kar raha ho ... performance kharab ... latency ... Puri list ... Sabhi kar do."*
Native core measured at the floor (165 chars ~0.05 ms), so the list was the Kotlin side:
- **1 Two-wave engine start** (`startNextInitEngine` -> `firstWaveOf(walk, usedEnginePkgs())`, `startEngineClient`):
  only engines a language is set up on (+ built-in in Google mode, + walk[0]) are bound and built at once; the rest
  start in `initFinished` the moment the first wave has all answered (init / failure / its 30 s watchdog) -- an
  EVENT, no clock. None used -> all at once as before. **And `restoreEngineMain` refuses state 0 with no client**
  ("first start still pending"): a restore during a pending first start built a SECOND client (pre-existing hole,
  now open longer for wave 2). Restore harness S7-S9 added; negatives (wave 2 never started, guard removed) caught.
- **2 Scans read the service's live clients** (`EasyVoiceTtsService.liveClientFor`: state 2, not restoring, bound to
  its own engine): no new TextToSpeech per engine, cell stays null so release() never shuts it; a "(retry)" builds
  its own as before. The startup background scan therefore binds nothing new.
- **3 Foreground start moved BELOW loadAllSettings** in onCreate (the flag was still false in a fresh process, so
  the persistent-notification service never started at service start). AutoTTS has the same order: DEPARTURE.
- **4 `isForegroundActive()` = `foregroundStarted`** (no activeNotifications IPC), and a refused start is not
  retried per utterance (`foregroundRefused`, cleared by onStartCommand).
- **5 `LangStore.replaceAll` bumps `listVersion` only when iso3/enginePkg/enginePkgs/disabled differ** in order
  (every screen resume rebuilt an identical list and threw away the service's detect sets and onGetVoices list);
  **`pushLanguageSets` skips `setLanguageHints` for the same ordered hints** (a new HintState drops the native CLD2
  span cache). **Found while proving it:** a rebuild writes `disabled`/`enginePkg` on its FRESH entries before
  replaceAll, and those setters bumped the version anyway -- item 5 did nothing. `LangEntry.attached`
  (set/cleared only by replaceAll): a setter bumps only for an entry in the list; replaceAll decides for the rest.
- **6 persistAll/persistVoiceList/persistEngines keep the service's list OBJECT when content-equal**
  (`publishVoices/publishEngines`): the service caches parsed voices by identity, so every onPause re-split
  hundreds of entries at the next switch. (An unchanged SharedPreferences commit already writes nothing: AOSP
  skips the disk when memoryStateGeneration did not move.)
- **7 `awaitEngineStarting` fast path**: no wrapper in state 0/1 -> return before the language walk.
- **8 loadVoice variant lookup** = `LangStore.variantForEngineLocale` (one lock, locale string once).
- **9 the last chunk's onDone ends on the binder thread** (queue empty, nothing ahead, same generation): no hop.
- **10 `isSameEnginePkg`** answers equal strings first (no normPkg allocations per chunk); **11** `splitByLocaleSpans`
  takes the caller's plain text instead of a second toString.
- **Proof (all re-run):** langstore 1,100,000 IDENTICAL + 9,951 identical rebuilds with 0 version bumps (negatives
  caught: attached gate removed 8,981 bumps, fresh never attached 142,072 differ, hints skipped whenever any were
  sent 9,850); persist IDENTICAL, 0 content-equal lists replaced on a repeat (negative: always replace = 33,298);
  restore ALL PASS incl. S7-S9; coldstart ALL PASS (negatives norestore/nogate caught, nostop/nogeneration hang =
  caught); speakpipe 200,000 0 differ / 0 hangs; prefetch 400,000 0 differ; scansched 0/0; enginefinder,
  voicelist, rebuild, sortkeys, uilists, runlang IDENTICAL; check-all 0/0 (invariants #29 now reads the init
  watchdog in startEngineClient), selftest EVERY CHECK FIRES.
- **Not changed:** the screen-resume rebuild itself (it is what picks up Voice setup's writes); its costs above
  are what went.

## THE NATIVE LIBRARY EXPORTED 698 SYMBOLS; ICONS ARE LOSSLESS WEBP (owner, 2026-10-01, latest)
*"application ki size bahut jyada hai ... native side ... R8 jaisa ... kuchh delete bhi na ho ... ho sake to kar bhi dena."*
Measured on the SHIPPED build 945 APK this time, not on a host link -- which is what the 2026-09-09 pass did, and
why it said `--exclude-libs` / `--pack-dyn-relocs` "measured zero". On the real NDK 30 output they did not:
- **arm64 libeasyvoice.so exported 698 dynamic symbols** (the static libc++), so --gc-sections had to keep that code,
  and **3,485 relocations were plain RELA**. `app/src/main/cpp/exports.map` (version script: only `Java_*` and
  `JNI_OnLoad`; nothing uses RegisterNatives) + `--exclude-libs,ALL` + `--pack-dyn-relocs=android` (API 23+, minSdk 24):
  exports 698 -> 7, .text 171,904 -> 122,612, .eh_frame 23,940 -> 8,536, .so 6,667,704 -> 6,450,712 (gz -48 KB).
  `.rodata` (CLD2 tables) unchanged -- nothing the detector reads moved.
- **12 launcher PNGs -> lossless WebP** (`exact=True`, method 6), each decoded back and compared RGBA byte for byte:
  ALL IDENTICAL, 316,040 -> 214,516 bytes (stored uncompressed in the APK, so the saving is real). API 18+ reads them.
  `tools/icon/make_icons.py` now writes .webp.
- **Local release build (throwaway key), APK:** arm64 6,577,097 -> 6,438,313; armeabi-v7a 6,551,965 -> 6,417,205;
  universal 11,388,808 -> 11,204,520.
- **Guard:** `tools/check/native-exports.sh <apk>` (only Java_*/JNI_OnLoad exported, >= 6 Java_, JNI_OnLoad kept),
  run in CI before publishing ("Check native exports"). Negative: build 945's APK -> FAIL 691 extra. Its first draft
  had the `nm | grep -q` + pipefail SIGPIPE trap (false "lost JNI_OnLoad"); it reads into a variable now.
- **What is left is the tables**, 4.78 MB of the 6.44 MB arm64 APK; they ARE the detection. The only further native
  lever is pre-compressing them (xz) and inflating at first run: ~550 KB per ABI, at the cost of ~6 MB extra storage
  or dirty RAM, first-run decode, and a failure mode where detection has no tables. Not done. META-INF/*.version
  (~25 KB) kept: they are what the dependency audits read.

## AFTER A COLD START THE FIRST UTTERANCE WAITS FOR ITS ENGINE INSTEAD OF BEING DROPPED (owner, 2026-10-01, latest)
*"package se jo scan ... blind ... restore ... kuchh to problem ho rahi hai ... TTS select karte hain vahan se lekar
puri app start aur close ... koi gap ... overload ... required dependency."*
- **The gap:** after every cold start of our process (boot, Clear all, memory kill, an update of us) the screen reader
  binds and speaks AT ONCE while each engine's client is still being built (state 0) or restored (state 1). loadVoice
  takes only state 2, so those utterances hit "TTS is not ready" and were dropped silently. A prefetch made in that
  window also cached the failure (engineIndex -1), so the next chunk was dropped too.
- **Fix (`awaitEngineStarting`, top of onLoadLanguage, BEFORE `synchronized(this)`):** on a thread that set
  `mayAwaitEngine` (the synthesis thread inside onSynthesizeText; the speak thread inside loadOrPrefetched's load),
  never on main, it waits on `syncLock` while the language's engine is 0 or 1. Ends ONLY on existing events: init /
  restore answering (`engineSettled()` from initFinished, the restore listener's finally, the restore watchdog and
  constructor catch -- the 30 s watchdogs that already exist bound it), interrupt (onStop sets isStopped/isFlushed and
  notifies syncLock), a new utterance (generation), onDestroy. No new clock. AOSP's queued LoadLanguageItems do not
  wait (an interrupt does not reach our onStop there). `prefetchedReady`: a prefetch that found no client is not reused.
- **Proof `tools/verify/coldstart/run.sh`** (the lifted real functions, real threads): 413 cases incl. 400 random
  histories -- ALL PASS (never returns early, never hangs). Negatives caught: no notify (hangs), interrupt ignored,
  restore state not waited for, gate removed, generation ignored. Also re-run: speakpipe 200,000 scenarios 0 differ /
  0 hangs, restore ALL PASS (driver got an `engineSettled` stub), prefetch 400,000 0 differ, scansched 0/0,
  check-all 0/0, selftest EVERY CHECK FIRES.
- **Read and left as they are (no defect found):** keep-alive bind/rebind on death, force-stop and update
  (onBindingDied rebinds; REPLACED rearms), restore once per episode, the package receiver, the owed-scan count.
  **Noted, not changed:** the startup background scan binds a second client per engine right after the walk, which
  competes with the first utterances (owner's own 2026-09-24 request; no clock allowed to defer it). **No dependency
  is missing**: everything used is androidx already on the classpath.

## ITEMS 5-13: A CLD2 ANSWER CACHE AND EIGHT SMALLER LOADS, EACH PROVEN (owner, 2026-10-01, latest)
*"Baki Jo 5 se 13 tak ki jo chijen Hain vah bhi complete kar hi dijiye theek hai test Karke."*
- **13 CLD2 answer cache** (`Cld2Cache`, thread_local, 256 entries per table, cleared when full): span answers
  keyed by script + span bytes, the span table dropped whenever the hint state pointer changes; window answers
  (auto/Google `detectWindowLang`) keyed by the window bytes (no hints there). CLD2 keeps no state between calls.
  Measured on a 705-byte mixed text: 215 -> 30 us for a repeated label, ~49 us when only the first span is new.
- **5** splitByPunct types a punctuation run while scanning it (0 if all Java whitespace, else 4) instead of
  segmentTypeOf; **6** `emojiRunLengthFrom` takes the code point the caller already decoded; **7**
  `needsFancyFold` lets buildMixChunks / foldAndSpansFlat keep their own string instead of a copy; **8** smart
  numbers measure each context piece once and join once (was re-measuring and front-inserting each step), and
  `keywordMatchesAnywhere` runs once per keyword; **9** `isLetterCodepoint` answers ASCII first and checks the
  exception list only from U+0300; **11** detectWindowOrSpans builds the aggregate's text from the UTF-16 units it
  already read (`utf16to8` = ART's modified UTF-8: pair 4 bytes, lone surrogate 3, U+0000 C0 80 -- what
  jstringToStd gets) instead of a second JNI read; **12** toIso3 copies once, span strings are moved out.
- **10 nothing crosses JNI twice**: in processDirect's detected records the fold (always the record's text since
  item 2) and a span covering the whole text go as "". Kotlin `runsFromFlat(..., sameAs = text)` reads "" back as
  the text; only processDirect records pass sameAs (a real fold/span text is never empty).
- **Proof:** corebytes (now also every text under all 8 hint sets back to back, twice round, for the cache):
  **895,440 cases, 0 differ**; `corebytes/sweeps.cpp`: isLetterCodepoint 0 of 1,114,112, punct-run typing 0 of
  22,499 runs; segmenter IDENTICAL 163,296; oldnew 0 (real Kotlin of both); onecall 0 (decoder expands ""); stress
  0; devanagari 17/17; normaliser/scriptfamily IDENTICAL; langcodes IDENTICAL (toIso3 fingerprint updated, change
  is copy-only, mirror unchanged). Negatives caught: window cache key cut (28), cache kept across a hint change
  (152, only after the back-to-back pass was added -- the first run missed it), punct run always 4, smart window
  short, fold skipped where needed (416), span "" when not whole (11,264), Kotlin ignoring "" span (50,944) / fold
  (51,456), auto text with U+0000 as NUL (34). NOT caught, and equivalent by construction: the cache key without
  the script -- a span's script is a function of its bytes (its classified chars all share one script), so the
  script is kept in the key only as a guard.
- check-all 0/0, selftest EVERY CHECK FIRES.

## FOUR C++ LOADS REMOVED FROM THE SEGMENTER, PROVEN BYTE FOR BYTE (owner, 2026-10-01, latest)
*"1 2 3 4 jo hai pahle vah Charon complete karo test Karke."* From a callgrind profile of the native core
(705-byte mixed text: segmentation ~64 us, detection ~367 us, most of the latter inside CLD2 itself).
- **1 `wholeSegmentKind` is gone.** It re-read every chunk to say all-number / punctuation / emoji, and the Kotlin
  never reads `parts[1]` (it branches on the resolved type). `ChunkResult` lost `kind`; the record still carries
  "0" in that slot so the layout is unchanged.
- **2 processDirect's chunks are not folded twice.** They are pieces of the text buildMixChunks already folded
  (cut at code-point boundaries, plus respaceDigits' ASCII spaces), and f(f(c)) == f(c) for all 1,114,112 code
  points (`tools/verify/corebytes/foldtwice.cpp`: 1062 change, 0 change again). `foldAndSpansFlat(..., true)`
  only there; nativeFoldAndDetect and detectWindowOrSpans still fold.
- **3 runs are appended whole**: the whitespace collapse, the bidi strip (which now copies nothing when the
  text has no bidi control) and the Latin/non-Latin buffer (a contiguous stretch, cut once) no longer append one
  code point at a time.
- **4 fewer allocations**: segs/merged/result `reserve`, both merges `std::move` their text, splitByPunct moves
  its pieces (the TYPE is computed first -- a braced list evaluates left to right, moving first empties it).
- **Proof `tools/verify/corebytes/run.sh [ref] [--mask-kind]`** (new): the real JNI entry points of the ref's
  core and the working tree's, same 270-odd texts x 8 enabled sets x 8 mode triples x quick x smart off/1/2/3 x
  punctuation-in-flow x neutral type, plus detectWindowOrSpans and nativeFoldAndDetect: **890,848 cases, 3,164,448
  records, 0 differ** (kind masked). Also: segmenter IDENTICAL 163,296, oldnew 0, onecall 0, stress 0,
  devanagari 17/17, normaliser/scriptfamily/langcodes IDENTICAL. Negatives caught: fold skipped where the text was
  not folded (416), last collapse run dropped (875,520), bidi stretch off by one (9,216), splitByPunct moved
  before typed (452,928), buffer start not moved and moved text read again (segmenter differs; the first one makes
  corebytes' output explode, so it is checked there). Measured: segmentation 39 -> 27 us, detection ~5-10% less.
- Items 5-13 followed the same day (section above).

## TALKBACK'S "THREE TIMES" IS ITS OWN CODE; THE BACKGROUND SCAN NOW NEVER DROPS OR DOUBLES A CHANGE (owner, 2026-10-01, latest)
*"talk back teen bar wala ... Google TTS per chala jata hai ... aisa nahin hona chahie ... scanning or restore
... background aur foreground mein ... chhote mote gap."*
- **TalkBack (read in google/talkback `FailoverTextToSpeech`, `MAX_TTS_FAILURES = 3`):** `attemptTtsFailover` runs
  ONLY when TalkBack's own `tts.speak()` returns ERROR / throws, or a new client's init fails -- i.e. Easy Voice's
  process is not reachable (being updated, killed by Clear all / memory, crashed, or still starting). Our
  `onError`/`onStop` NEVER count (they only decide `success` for resetting the counter). After 3 such failures it
  moves to the next installed engine and stays there until `TTS_DEFAULT_SYNTH` changes, the media mounts, or
  TalkBack itself restarts (`updateDefaultEngine` at its start). Not changeable from our app. Levers: "Show
  persistent notification" ON (Clear all / memory kills skip a foreground service); after an update, TalkBack
  off/on. **Corrected while reading AOSP:** a bind while our restart is pending does NOT wait --
  `ActiveServices.bindServiceLocked` calls `unscheduleServiceRestartLocked` ("BIND SERVICE WHILE RESTART PENDING"),
  so TalkBack's re-bind starts us at once; the window is our cold start, not the restart delay.
- **Background scan scheduling is a COUNT now** (`EngineFinder.changeSeq` / `coveredSeq` / `scanOwed()`): every
  change that needs a scan takes the next number (the process start is #1); a scan covers everything numbered up to
  the value it saw when it STARTED, whoever's scan it is. Service: `requestScan(why, pkg)` (package events; a change
  the running scan will read anyway owes nothing) and `tryOwedScan(why)` (walk finished, a scan finished, the app's
  screens closed): starts only when owed, no scan running, no app screen open. Replaces `scanInBackground` +
  `rescanWanted`, which (a) DROPPED the startup scan when the service started while a non-scanning screen (e.g. Voice
  setup) was open, and (b) scanned again after the app closed even when the main screen's scan had already covered
  the change. Proof `tools/verify/scansched/run.sh` (the REAL functions of the last commit and the working tree,
  200,000 random histories): old 142 changes never scanned, 26,846 needless scans; new 0 / 0, and 0 scans started
  while the app was open or over a running scan. Negatives caught: observer not asking, no count bump, onScanFinished
  not asking (gaps); app check and running check removed (intrusive scans).
- Restore reviewed again with the restore harness: ALL SCENARIOS PASS; no new gap found by reading.

## THE NEXT CHUNK IS QUEUED AHEAD, THE SPEAK STEPS HAVE THEIR OWN THREAD, AND A STOP NO LONGER LEAVES OLD AUDIO PLAYING (owner, 2026-10-01, latest)
*"court mein jo donon chijen ... properli test ... simulator bhi aap banaa sakte hain ... complete karke kariye."*
This replaces the "2 NOT done" and "8 NOT done, on purpose" decisions below.
- **Queued ahead (EasyVoiceTtsService, `queueNextAhead`/`AheadChunk`):** if the next chunk goes to the engine
  speaking now (same `speakingPkg`), the prefetch already loaded its language with an answer that is not "not
  supported", and the client is live and bound, it is spoken with **QUEUE_ADD** while the current one plays.
  Built exactly as speakChunk(false) would build it then (rate/pitch/volume per language, id with the counter and
  retry suffix). Until the chunk in front is done the client carries a ROUTING listener (its id -> its own
  listener, everything else -> the one that was there). Every way back is handled: onDone of the chunk in front
  -> `promote`; that chunk fails -> its queued one is stopped at once from the binder thread and taken back
  (`cancelAhead`: queue head, chunkCounter, prefetch restored) before the error is handled; the engine dies ->
  taken back, then the retry; the queued one fails before its turn -> held (`deferFailure`) and handled at
  promote; an interrupt flushes both; a taken-back chunk's onStart does not prefetch / queue again.
- **Speak thread:** `speakHandler` on a HandlerThread "EasyVoiceSpeak" (THREAD_PRIORITY_AUDIO) runs every step
  after the first chunk -- onDone's next step (and the end when the queue is empty), onStart's prefetch + queue
  ahead, the error hand-over, and the engine-death retry (`retryOnEngineDeath` now posts there and returns
  true, releasing the wait itself when nothing takes the chunk). Still ONE thread, so currentPair / queue /
  ahead stay unlocked and serial; main can no longer hold the next chunk up. Restores it triggers still go to
  main through onMainThread.
- **The stop rule (`EngineWrapper.stop`):** a stop ordered for generation G is skipped only if a NEWER utterance
  has FLUSHED that engine since (`flushedGeneration`, written under `speakLock` with every QUEUE_FLUSH speak
  and the empty-text flush). The old test (`forGeneration != synthesisGeneration`) also skipped it when the new
  utterance was on ANOTHER engine or had not reached this one yet, so the old chunk played on over the new one,
  and its late onDone/onError could end the next utterance early. Both are gone.
- **Proof `tools/verify/speakpipe/run.sh`:** lifts the whole speak loop (releaseWaitWithoutSpeaking ..
  speakChunk(true)), the empty-text flush, onStop, onEngineProcessGone, the end helpers and EngineWrapper from
  the LAST COMMIT and the WORKING TREE; drives both on one virtual clock against an AOSP-shaped engine (synthesis
  overlaps playback by ~500 ms, flush/stop, binder delay, immediate and mid-play errors, engine death, interrupts
  followed by empty / new utterances, busy or idle main, fallback on/off, modes 1/2/4/5). **200,000 scenarios,
  0 differ** in chunks heard (engine, text, rate, pitch, volume, language), the interrupted chunk, endSynthesis /
  unlock numbers, callback start/done, wait released; 0 hangs. Silence between chunks 45.6 -> 12.3 million ms
  over 247,940 boundaries (idle main: avg 170 -> 49 ms); none longer by over 0.3 ms. Old: 9,128 interrupts
  left audio playing (3.6 million ms), 129 next utterances changed by it; new: 0. Stated costs: the queued
  chunk is heard ~1 ms (one binder hop) when the chunk in front fails (6,501 cases), and in 32 cases ~3 ms
  between an interrupt and its stop landing. Negatives caught: old stop rule (905), no cancel on error (248),
  no defer (827), death not taken back (317), queue ahead on another engine (1,428), rate not set (2,628).
- **Not covered, stated:** real engines that mishandle QUEUE_ADD (AOSP's TextToSpeechService does the queueing,
  so every engine built on it behaves the same), and true thread preemption (each simulated step runs whole).
- Items 3 (locale cache), 4 (already gone), 5 (bundle/listener reuse): measured sub-microsecond, NOT done.

## THE NEXT LANGUAGE LOADS WHILE THE SAME ENGINE IS STILL SPEAKING (owner, 2026-10-01, latest)
*"pahla wala complete karte hain ... pahle test karo ... pura sem result Milta Hai ... problem mile to mat karna."*
- **prefetchNextLanguage no longer stops at a different engine.** Hindi -> Gujarati on ONE engine paid setLanguage's
  4 binder calls (one a full getVoices marshal) AFTER the chunk ended; now they run while it plays. Engine-neutral.
- **Why the old gate can go:** it existed because a failed setLanguage restored the engine (shutdown = the playing
  chunk cut). Now setLanguageFailed/setVoiceFailed KEEP a connected client; only clientIsDead shuts one down, and
  that needs getVoices == null or a re-bound client, i.e. an engine that is already gone (speakChunk never speaks
  through a re-bound client).
- **Proof `tools/verify/prefetch/run.sh`:** lifts loadVoice, loadVoiceImpl/Original/Dedicated, setLanguageFailed,
  setVoiceFailed, clientIsDead, voiceEntries, EngineWrapper verbatim; AOSP-shaped fake engine (loads only touch the
  client's params, a dead engine answers -2/null/-1, only stop/shutdown reach the playing chunk); old order vs new:
  **400,000 cases (200k scenarios x logging off/on), 0 differ** in engine/language/voice per chunk, cuts, wrappers,
  restores, recovers; 859,284 binder calls moved into playing time. Negatives caught: an engine that applies a load
  to the playing utterance (17,814), setLanguageFailed shutting a live client (5,618). A first draft that re-bound a
  LIVE engine showed cuts -- unrealistic (re-bind only follows a death), so death and re-bind come together.
- **Not covered, stated:** an engine whose own onIsLanguageAvailable is not thread-safe while it synthesizes
  (AOSP documents these as callable from multiple threads). check-all 0/0, selftest EVERY CHECK FIRES.

## THE KOTLIN SWEEP: SIX MORE, ONE DECLINED ON PURPOSE (owner, 2026-10-01, latest)
*"Sub complete but Sab Kuchh behtarin karna ... jo best Ho test Karke complete karna."*
- **1 EngineFinder.attach asks once.** Every screen's onCreate, the service's onCreate and loadMode re-ran
  refreshBuiltInEngine: 3 package-manager queries + loadLabel (another app's resources) for EVERY engine, on the
  main thread. Now attach asks only the first time (`builtInKnown`); a scan and the package receiver refresh it;
  the built-in engine, isTtsEngine and switchToAlternative's list query WITHOUT labels (`withLabels = false`); a PM
  that cannot be asked keeps the old answer and is asked again. `tools/verify/enginefinder/run.sh`: 256,869 cases
  IDENTICAL; loadLabel calls 521,891 -> 20,791, queries 613,572 -> 467,115. Negatives caught (last voice wins,
  attach never asks, system filter lost). Gap stated: a package change while the service is NOT running is
  picked up at the next scan (main screen open), not at the next screen open.
- **2 The service's voiceList is split once** (`VoiceEntry`: parts + lazy Locale / iso3 / country;
  `voiceEntries()` reparses on a new or grown list). loadVoice, loadVoiceDedicated, findEngineForLocale (three
  walks, a Locale per entry per walk) and switchToAlternative use it. `tools/verify/voicelist/run.sh`: 3,790,442
  cases IDENTICAL; negatives caught.
- **3 persistAll is ONE commit** (was 7, every onPause and every Voice setup Previous/Next): the parts are
  `put*` helpers into one editor; standalone persist* unchanged. persist harness now covers persistAll and the
  mode/flag persists: IDENTICAL, commits 324,728 -> 110,003; negatives caught.
- **4 engineLabel** looks the scan's label up in a map built once per scan result (was a walk of every scanned
  voice per Configuration row per recomposition). In the enginefinder harness.
- **5 rebuildFromScan**: HashSet for seen names, first-entry-per-iso3 map, one display-name/ISO lookup per
  language subtag. `tools/verify/rebuild/run.sh`: IDENTICAL under 4 default locales; negative caught. (Two names
  sharing an iso3 read the same `_disabled`, so a filtered entry in the map is unobservable -- shown, not assumed.)
- **7 Per utterance (mix/multilingual):** `detectedLangOf` memoises a run's iso3 per (lang, latin) while logging
  is OFF (on: every run as before, log unchanged); the three specific languages are normalised once per
  utterance. `tools/verify/runlang/run.sh`: IDENTICAL; negative (latin dropped from key) caught.
- **6 NOT done, measured:** SilentText's draw-time measure is a TextMeasurer cache hit after the first frame, and
  reusing the layout result would move RTL/centred labels (paragraph width differs). No real saving.
- **8 ~~NOT done, on purpose~~ DONE later the same day (speak thread, see the top section):** moving the next-chunk step / prefetch off the main looper. Those steps, the error
  hand-over and the engine-death retry are serialised ONLY by all running on main (no locks on currentPair,
  prefetch, retryCount); a second thread would race them on the speaking path. 1-3 removed the main-thread work
  that competed with them instead.
- Re-run: all Kotlin harnesses IDENTICAL, oldnew 0 differ, check-all 0/0, selftest EVERY CHECK FIRES.

## NINE MORE LOADS REMOVED, EACH PROVEN (owner, 2026-10-01, latest)
*"ek se no complete test Karke properli Sahi tarike se karna 1 se lekar 9: Tak Puri Sabhi chijen."*
- **1** `persistLanguages/Disabled/Engines/VoiceList` commit OUTSIDE `synchronized(languages)` (a `snapshot()` is
  copied under it); `persistVoiceRows` is ONE commit for all rows (was one per row). `tools/verify/persist/run.sh`:
  100,000 cases, same prefs map + engineList/voiceList; commits 142,710 -> 90,259, under the lock 72,765 -> 0.
  Negatives caught: snapshot drops disabled, commit back under the lock, own-key read at every row, put order.
- **2** `LangStore.sortedByName` folds each name ONCE (rebuildFromScan, dualLangList, EngineFinder.finalizeScan);
  EngineFinder's COMBINING_MARKS went. `tools/verify/sortkeys/run.sh`: 10,400 sorts, 13 default locales, IDENTICAL;
  negative (unfolded) caught.
- **3** detect sets are `shared_ptr<const unordered_set>` snapshots; `detectWindowed` no longer copies both sets.
- **4** language hints are ONE immutable `HintState` (list, codes, hint[40], fallback[40]) swapped by
  setLanguageHints; span detection takes one snapshot per text instead of 3-5 mutex trips per span.
- **5** `engineFor`'s log-only per-entry test runs only while logging is on (langstore harness now compares
  engineFor's answer AND log lines with logging off/on: IDENTICAL; negative `!logging` caught).
- **6** `activeSmartNumberKeywords` checks its cache first and returns a const reference (hints read outside
  smartNumberMutex, double-checked).
- **7** buildMixChunks appends with `append/assign(str,pos,n)` instead of substr temporaries.
- **8** `familyLangForCpFiltered`'s 18 gates are lazy lambdas, asked AFTER the code-point range (Latin block =
  65-90, 97-122, 192-591, 7840-7929); the `[SCRIPT]` hex is formatted only with a log.
- **9** Languages filter lowers labels once (`remember(labels)`) and the query once; Voice setup computes each row's
  weight and tie-break label once (a single row is still never looked up). `tools/verify/uilists/run.sh`: 45,000
  cases IDENTICAL; negative caught.
- Native proof for 3/4/6/7/8: segmenter IDENTICAL 163,296 (also under -Oz/LTO flags), scriptfamily IDENTICAL,
  oldnew 0 differ (negatives: fallback slot 2 = 15,576; ok/enabled swapped = 1,625), onecall 0, stress 0,
  devanagari 17/17, normaliser/langcodes IDENTICAL; segmenter negatives (assign 0 bytes, cache inverted) caught.
  Local NDK 30 externalNativeBuildRelease: arm64 .so builds, 6 `Java_*` exports. check-all 0/0 (ktimports learned
  `Collection` and `fun <T>` type params, negative-tested), selftest EVERY CHECK FIRES.

## ITEMS 6-9 DONE; THE AFTER-AN-UPDATE SILENCE: THREE HOLES IN RESTORE (owner, 2026-10-01, latest)
*"6 se 9 wala bhi complete kar do test karke ... application ko update karta hun ... tab kam nahin karta."*
- **6** `SharedPrefsManager.toIso3` caches answers (ConcurrentHashMap, cap 512, `toIso3Uncached` is the old body).
  Proof `tools/verify/toiso3/run.sh`: 800,000 calls, 1517 codes, 4 threads IDENTICAL; negative (lowercased key) caught.
- **7** the discarded `LangStore.engineFor` in mix/multilingual onDone runs only while logging is on (it only logs).
- **8** `onGetVoices` caches its list keyed by `LangStore.listVersion`; each caller gets a copy. langstore harness
  checks it after every step (IDENTICAL); negative (never invalidate) = 199,996 differ.
- **9** the two syncLock resets are one block; text trimmed once; `localeIso3` uses `when`, no list.
- **Restore, read by hand (no device here, no KVM):** (a) a startup init that failed AFTER the keep-alive's
  "process back" had already fired left the engine at -1 until an utterance needed it -> `afterStartupFailure`:
  restore now if the process is up, else processGone + bind (its connect restores). Called from the init
  listener's failures, the 30 s init watchdog and the constructor catch. (b) a restore that failed with the
  process UP waited for an event that might never come -> `recoverEngineNotReadyMain` gives ONE more restore
  per episode when a language needs it (`needRetryUsed`, cleared by `rearmRestore`). (c) the init listener's
  catch could skip `initFinished` -> `finished` flag. Proof `tools/verify/restore/run.sh` (lifted functions,
  fake TTS/handler/binder): 6 scenarios PASS; 4 negatives caught. selftest's two #29 patterns updated.
- **TalkBack itself (read in google/talkback FailoverTextToSpeech):** after we are updated its client to us is
  dead; on 3 speak failures it moves to the next installed engine (e.g. Google) until TTS_DEFAULT_SYNTH changes.
  Not ours to fix. **Next step: a log with logging ON taken right after an update.**

## EXTRA WORK REMOVED, FIVE ITEMS (owner, 2026-10-01, latest)
*"van se lekar 5 tak complete kar do ... test karke."* From a sweep of the speaking path; each one proven.
- **1. Logger: no stat per line.** `rotate()` (exists + length) ran before EVERY line although the size is counted;
  the count was CHARACTERS, so Hindi under-counted. Now `utf8Length` counts BYTES (pair 4, lone surrogate 1 = the
  encoder's '?', separator from `System.lineSeparator()`), `rotate()` runs only when the writer opens or the count
  hits the cap, and the line is joined with `+` instead of `String.format`. Measured: 10.6 -> 6.2 us/line here.
  Proof `tools/verify/logger/run.sh`: the logger of 99393a3 vs the new one, fake clock, 1500-byte cap, 5 seeds x
  4000 ops (Hindi, emoji, lone surrogates, clear, logging off/on): all four files IDENTICAL. Negative: chars not
  bytes, emoji as 2, separator changed, lone surrogate as 0 -- caught. Over-counting is self-correcting BY DESIGN
  (the reopen stats the real file), so "lone surrogate as 3" changes nothing, correctly.
- **2. `EasyVoiceLogger.debug(tag) { msg }` is inline with a lambda**: the message is not built while logging is off.
  All 147 call sites moved mechanically (the expression text unchanged); none has a side effect (the one call,
  `LangStore.engineFor` in "engine: ", only logs). `loggingOn` / `writeLine` are `@PublishedApi internal`
  (`loggingEnabled` as a name clashed with `setLoggingEnabled` on the JVM). The logger harness asserts the lambda
  runs only while logging is on (negative caught). `error()` is unchanged: it always goes to logcat.
- **3. The detect sets are not even BUILT unless the list changed.** `LangEntry.iso3 / enginePkg / disabled` are
  properties whose setters bump `LangStore.listVersion` (AtomicLong), and `replaceAll` bumps it. pushDetectSetsOnly
  reads the version first and returns if it equals `pushedListVersion`, recorded only when `sendDetectSets` says the
  core holds the sets (a throw resets it, so it retries). pushLanguageSets records it too.
- **4. One walk instead of three**: `LangStore.voiceParamsFor(lang)` = speed, pitch, volume per chunk;
  `voiceTargetFor(lang, mode)` = locale, engine, variant in onLoadLanguage, used ONLY while logging is off -- with
  logging on the three old logging walks run so the log is unchanged. Engine keeps its own rule (first iso3 match,
  "Disable" if disabled); locale/variant from the first match with a usable engine; mode 3 = lang / builtInEngine.
- **5. `LangStore.isAvailable(name)`** replaces `availableLanguagesFor(null, true).contains(..)` in
  onIsLanguageAvailable and onIsValidVoiceName (no list built).
- Proof for 3-5: `tools/verify/langstore/run.sh` lifts the old LangStore walks (99393a3) and the new functions +
  the service's push logic from the real files: 1,100,000 cases IDENTICAL (20k random lists x langs x modes, and
  200k utterances of random setter/replace/throw steps checked against the truth). Negatives caught: engine from
  first usable entry, pitch/volume swapped, disabled ignored, disabled setter not bumping, replaceAll not bumping,
  failed push remembered. Also re-run: check-all 0/0, selftest EVERY CHECK FIRES, oldnew 0 differ, stress 0 wrong,
  onecall 0 differ, devanagari 17/17, segmenter IDENTICAL.
- **Not done (owner chose 1-5):** 6 Locale-based toIso3 via the table, 7 the discarded engineFor in mix onDone,
  8 voice list cache, 9 small ones.

## THE OTHER THREE: AUTO MODE IN ONE CROSSING, NO BYTE BUFFER, AN ARRAY INSTEAD OF A PACKED STRING (owner, 2026-10-01, latest)
*"Jo baki teenon rahe the usko bhi test karke complete kar do ... paanchon ke pure sab kuchh check kar lena."*
- **#2 auto/Google mode crosses once.** `detectLanguageFull` is GONE; `detectWindowOrSpans(text, lat, nonLat,
  disableAdv, wantLog, singleStops)` answers `[windowed result + \x01 + log]` and, ONLY when that result is
  "unknown" (any case), the fold + lang/latin/text triples nativeFoldAndDetect would give for the same text. C++:
  `detectWindowed` (no JNI) + `isUnknownWord`. Kotlin: `detectWindowThenAggregate` replaces `detectLanguage` + the
  `if unknown -> detectLanguageAggregate` lines; `aggregateOf(flat, first, quick)` is clsCLD2.f's weighing, shared.
  The two early answers (empty, lone char under quick) and a throw still go the old way (`detectLanguageAggregate`).
- **#4 processDirect takes the String.** No `toByteArray` + `ByteBuffer.allocateDirect` + `put`; the core reads
  UTF-16 with `GetStringRegion` and `javaUtf8Bytes` is String.getBytes(UTF_8) byte for byte: U+0000 = 0x00,
  supplementary = 4 bytes, a lone surrogate = '?'.
- **#5 processDirect answers Array<String>**: per record a field count, then type/kind/lang/text[/fold+spans]. Kotlin
  `recordsOf`; `packField`, `decodeChunkText` and the \x1E/\x1F splitting are gone.
- **Proof: `tools/verify/oldnew/run.sh`** builds the core of `ae274b9` (before these three) AND the working tree's,
  feeds both the same 282 texts (stress + segmenter TEXTS + `extra.txt`: lone surrogates, U+0000, the old separators)
  x 8 enabled sets x mix(6 mode triples x quick x smart) / dual / auto(disableAdv x quick), then runs EACH VERSION'S
  OWN KOTLIN (lifted function by function by `gen.py`, natives stubbed with that build's answers) and compares what
  would be spoken, the auto answer and its log lines: **90,240 cases, 265,632 chunks, 3,937 aggregate fallbacks, 0
  differ.** Negative tests caught: lone surrogate as 3 bytes (576), kind/lang swapped (39,584), last record dropped
  (80,640), emoji as two 3-byte halves (24,480), aggregate index off (51,416), log lines dropped (8,960). NOT caught,
  because they change nothing observable: U+0000 as C0 80 into processDirect, and spans computed despite singleStops
  (aggregateOf answers "un" before reading them). All other harnesses re-run IDENTICAL / 0 wrong, check-all 0/0,
  selftest EVERY CHECK FIRES, NDK 30 arm64 .so exports exactly the 6 `Java_*` Kotlin declares.

## ONE CROSSING PER SPAN, DETECT SETS ONLY WHEN THEY CHANGE, U+0000 KEPT (owner, 2026-10-01, latest)
*"number one or number 3 donon complete kar dijiye ... jo ek chij chhod di thi vah bhi ... pahle test kariye."*
- **#1 processDirect detects too.** Two new params `detect, singleStops`. In mix/multilingual (`detect = true`,
  `singleStops` = the `quick` local read ONCE per utterance) every non-empty type-0/1/2 record carries, after its four
  fields, exactly what `nativeFoldAndDetect` answers for that chunk: folded text, then lang/latin/text triples
  (packed and escaped then; array elements since the section above). Shared helper `foldAndSpansFlat` (C++); Kotlin `detectedRunsOf(parts, quick)` / `runsFromFlat`
  (one reader for both carriers). Split with NO limit now. Dual passes `false, false`. A record without fields (empty
  chunk) falls back to `detectLanguageRuns`, which answers empty without the core.
- **#3 setDetectSets only when the sets change** (`sendDetectSets`, compared as SETS -- the core stores
  unordered_sets; a throw is not remembered). `pushLanguageSets` (= s0) always sends and records it.
- **The left-over: processDirect split its buffer on 0x00** (vestige; Kotlin never puts a separator there), so a U+0000
  became a space. It is ONE sentence now. buildMixChunks fed U+0000 whole == d0.t on 192 cases (segmenter harness,
  dual/mixed/multilingual x 4 mode ints).
- **Proof: `tools/verify/autottslog/run.sh --onecall`** -- same binary, old two-step path vs one call, 270 texts
  (stress.txt + the segmenter's TEXTS) x 8 enabled sets x 6 mode triples x quick x smart: **171,360 records, 115,680
  detected chunks, 0 differ**. Negative tests caught: singleStops ignored (3,312), a latin flag dropped (38,464),
  type 0 not detected (3,648). stress.txt gained `\0` escape + two U+0000 lines: 0 wrong; the old split put back = 2
  wrong. Latency harness has a ONE CALL column (desktop JVM: within noise; the saving is the per-chunk ART crossing).

## THE ONE-CALL DETECTOR HAD THREE HOLES, NOW CLOSED (owner, 2026-09-30, latest)
*"Si plus plus mein jo function banaya tha usmein koi na koi to kami hai thodi si."* Found and fixed:
- **Everything after a U+0000 was lost.** `NewStringUTF(s.c_str())` stops at a raw 0x00 byte, and the core
  makes one two ways: `appendCodepointUtf8` (the fold) and processDirect's buffer (Kotlin fills it with REAL
  UTF-8). Measured through the real core: `"plain\0after nul"` came back from `nativeFoldAndDetect` as 5 code
  points, now 15. **`newJavaString(env, s)` is the only way the core returns a string now**: a 0x00 becomes
  C0 80 (modified UTF-8 of U+0000). Used by processDirect, nativeGetLanguage and every array element.
- **`toJavaStringArray` made a JNI call with an exception pending and held up to 385 local refs.** Each
  element is null-checked (OOM), `DeleteLocalRef`'d after `SetObjectArrayElement`, and the array is dropped on
  failure.
- **The Kotlin fallback lost the chunk.** `foldAndDetect`'s catch answered `arrayOf(text)` -- no span, so the
  mix/multilingual loops added nothing and that chunk was never spoken. It now answers ONE `"un"` span
  (latin from the first code point), i.e. the preferred language, and logs the throw.
- Harnesses after: segmenter IDENTICAL 163,296, normaliser/scriptfamily/langcodes IDENTICAL, stress 0 wrong,
  devanagari 17/17, gradle-compile 0/0. (processDirect still drops a U+0000 inside a chunk -- unspoken anyway.)

## TROUBLESHOOT IS GONE; THE NEW DETECT CALL IS THE ONLY ONE; DESCRIPTIONS SEPARATE AGAIN; SCAN DOUBLES REMOVED (owner, 2026-09-30, latest)
*"naya function hi chahie ... purana function nahin chahie ... description alag-alag chahie jo pahle tha ...
troubleshoot wala sab kuchh hata do ... scanning, package scanning, restore ... koi chijen double double nahin honi chahie."*
- **`nativeFoldAndDetect` is the ONLY route.** The JNI exports `normalizeFancy` and `nativeGetLanguages` are deleted;
  `foldAndDetect()` on a throw answers `arrayOf(text)` (no spans), never the old path. `tools/verify/foldanddetect/`
  is deleted (nothing left to compare against); latency, autottslog and devanagari harnesses call the new function.
- **A switch and its description are two focus stops again** (`SettingSwitch(label, ...)` then
  `SettingDescription(text)`), which reverses 2026-09-17's folding. `SettingDescription` has no `spoken` flag now.
- **Troubleshoot removed entirely**: `TroubleshootActivity.kt` (and `SystemScreens`), its manifest entry, the menu
  item, the service's `troubleshootEngines`/`engineUnresponsive`, the scan's `repair`/`onReport`/`EngineReport`,
  `lastMissingData` and the per-language `isLanguageAvailable` calls the scan made only for it, both androidTest
  cases, the allowlist lines. TTS Settings in the menu uses the literal action. **The sections below that describe
  Troubleshoot are history.**
- **Scan doubles removed:** (1) the PROBE is gone -- the non-quiet scan bound a TextToSpeech to OUR OWN service only
  to call getEngines(), the same package-manager question `getEngines(ctx)` already asked, and its failure finalized
  the scan with no engine read; the `quiet` flag went with it. (2) a package event during a running scan no longer
  queues a second scan when that scan has not reached the engine yet (`EngineFinder.runningScanWillRead`,
  `scanPending`) or the package was removed -- finalize now DROPS every engine that is no longer installed (read or
  not; before, a failed read of an uninstalled engine kept its old voices). (3) an update's ADDED(replacing) no
  longer rebinds and re-arms the restore; REPLACED does, once. (4) ~~rotation reuses the finished scan~~ **REMOVED, owner:** *"phone ghumane wale ki chijen
  ... jarurat hai hi nahin ... usko hatao"* -- a ViewModel was tried (18a0ef3) and reverted too; the main
  screen scans in every onCreate, rotation included, as AutoTTS does. Do not add rotation handling back.
  Kept: `EngineFinder.cancelGlobalTimeout` is GONE -- it cleared every scan's watchdogs (the service's
  background scan too) whenever the main screen closed.
- Restore reviewed and left as it is: one per episode, handed back only by events; no double found.

## ONE JNI CROSSING PER CHUNK, AND NO NOTIFICATION IPC PER UTTERANCE (owner, 2026-09-30, latest)
*"naya wala Tarika fast hai ... vah Tarika kar do aur ... Bulane Mein der lagti hai ... usko bhi Sahi kar do."*
- **`nativeFoldAndDetect(text, singleStops)`** replaces `normalizeFancy` + `nativeGetLanguages(folded)` in
  `detectLanguageRuns` / `detectLanguageAggregate`: element 0 is the folded text, the triples follow; with
  `singleStops` (= quickCharacterFlag) and a one-UTF-16-unit fold, no spans are computed. Both JNI entry points now
  share `languageSpansFlat` (no JNIEnv) + `toJavaStringArray`. (fallback removed the same day, see above). **Measured before it was chosen** (Java through the real core +
  CLD2, alternating order, 25 rounds): tens to a few hundred NANOSECONDS either way, sign flipping between runs; the
  owner chose it anyway, which is their call. **Proven equal**: `tools/verify/foldanddetect/run.sh`, 1,768 texts and
  words x quick on/off under ART's string behaviour, 0 differ; negative test (spans from the unfolded text) = 14
  differ. Segmenter IDENTICAL 163,296, stress 0 wrong, gradle-compile 0/0, NDK 30 arm64 .so exports 8 `Java_*`.
- **The notification IPC per utterance is gone.** With "Show persistent notification" OFF (the default),
  `onSynthesizeTextImpl`'s `else if (!showNotificationFlag && isForegroundActive())` asked
  `getActiveNotifications()` over binder on EVERY utterance, because `foregroundStarted` is false there. It tests
  `foregroundStarted` alone now: only this service starts its foreground state and a new instance starts without
  it. The ON branch still uses `isForegroundActive()` (it short-circuits on the flag once started). This was
  AutoTTS a0() parity, recorded as the owner's call; the owner has now made it.
- **What is still the delay and cannot be ours:** the downstream engine -- `setLanguage` at `*Default` is 4 binder
  round trips inside AOSP, and the engine's own time to first audio. Everything on our side is measured under a
  millisecond.

## EVERY CONTROL IS ONE ACCESSIBILITY NODE, STILL FROM THE COMPONENTS (owner, 2026-09-30, latest)
*"jaldi-jaldi swipe ... automatic scroll ... Puri item Sahi tarike se bolata tha ... koi screen reader ...
button button ... components use karo ... but properly accessible karo Sabhi screen reader ke sath."*
- **Cause, read in Compose UI 1.12.1:** every `Text`, `clearAndSetSemantics { }` included, is a layout node WITH a
  semantics node. A Button/Tab/Chip/menu item/row holding one has children, so `SemanticsNode.emitFakeNodes` hangs
  the role and our name on FAKE child nodes and the delegate puts neither on the focused node (gate:
  `replacedChildren.isEmpty()`). Since evControl went (2026-09-29) that is what fast swipes, auto-scroll and the
  second reader met. Nothing is re-declared by hand now either -- the fix removes the CHILDREN, not the component's
  semantics.
- **Inside a Material component: `SilentText`** (ComposeTheme.kt) draws the label with Compose's own
  `rememberTextMeasurer` + `drawText` and adds no semantics node; colour/style resolve like M3 Text; baselines are
  published (Tab uses them with an icon). Used in EvButton, the Tabs, the FilterChip, every DropdownMenuItem and the
  dropdown anchor. Only for words the control's name already says.
- **Our own rows: the name goes LAST, as `clearAndSetSemantics`**, after `toggleable`/`selectable`/`clickable`.
  Semantics are merged tail to head, so a clearing node at the TAIL resets nothing of ours and the component, head-ward,
  still writes role, state and click on top; the clear drops the children. SettingSwitch, LanguageCheckRow, both radio
  rows. **Never clear a node that CONTAINS an interactive child** -- so the Configuration row and its three-dot
  IconButton are SIBLINGS in a Row now (they were parent and child).
- **The FABs use Material's CONTENT overload** (`FabLabel`, MainActivity.kt): the icon+text overload wraps its label in
  its own `Row(Modifier.clearAndSetSemantics {})` (material3 1.4.0 FloatingActionButton.kt), itself a child.
- **Enforced:** `AccessibilityChecksTest.assertEveryControlIsOneNode()` runs in every `sweepSchemes()`: every node
  with OnClick (text fields excepted) must have NO semantics children and its own name. **It counts what the
  delegate counts** (build 925 went red on this): `SemanticsNode.children` in the unmerged tree still lists what a
  clearing node dropped, while the delegate reads `replacedChildren`, empty when `config.isClearingSemantics`. So a
  cleared row counts as zero children. The failure message names each child's semantics keys.
- **`graphicsLayer` IS a semantics node** (`GraphicsLayerModifier.kt`, ui 1.12.1), so anything Material animates with
  a fade (AnimatedVisibility) is a child. Build 925 found the one real case: the SELECTED "My languages" chip, whose
  `leadingIcon` Material fades in. The check icon now sits in the chip's `label` slot beside the SilentText.
- **Text processing stress** (`tools/verify/autottslog/run.sh --stress`, `stress.txt`, 80 texts: ZWJ families, skin
  tones, keycaps, flags, tag flags, VS16, emoji-only, 300-emoji runs, Hindi/Gujarati/Arabic/CJK/Thai/Tamil, fancy
  letters, bidi, odd whitespace, numbers/phones/times/prices, the 1024-byte window): nothing lost or added, no emoji
  cut, valid UTF-8. **0 wrong.** It found one harness bug (its chunk decoder) and ONE real split: a tag flag
  (England/Scotland) after Latin text is cut between the black flag and its tag characters -- **AutoTTS's d0.t does
  exactly the same** (segmenter harness), so it is left, owner's call.

## A REAL AutoTTS LOG, REPLAYED THROUGH OUR CORE; THE DROPDOWN STATES THE GUIDELINE REQUIRES (owner, 2026-09-30, latest)
*"accessibility ki guidelines padhani chahie thi ... auto TTS ka log ... khud process karke dekhna ki auto TTS kis
tarike se process kar raha hai ... hamare mein kya kami hai."*
- **`tools/verify/autottslog/run.sh <auto_tts.log>`**: `extract.py` turns an AutoTTS log into cases (each `Speak:`
  text, then every `speak N:` chunk with the language `loadLanguage` loaded for it); `main.cpp` runs the same text
  down OUR real mixed path (processDirect -> normalizeFancy -> nativeGetLanguages -> languageForDetectedRun) and
  compares. Only the prefix AutoTTS reached is compared (a screen reader cuts utterances off). **The owner's
  2026-09-25 log: 250 utterances, 251 chunks, 0 differ.** Settings read OFF the log: mixed, Latin eng / non-Latin guj,
  `updateLanguage2LetterCodes [hi, en, gu]`, smart numbers ON at group 2 (`83201` spoken `83 20 1`) -- with smart
  numbers off the harness reports that phone line, which is its negative test. **Do not commit the log**: it holds
  the owner's contacts and a phone number.
- **Harness trap: HotSpot is not ART.** HotSpot's NewStringUTF/GetStringUTF* speak MODIFIED UTF-8 and mangled every
  emoji (and cut the span short); ART reads/writes a supplementary character as real 4-byte UTF-8, which the core is
  written for. `main.cpp` swaps those three JNI functions for ART-behaving ones. Any new real-JNI harness that sees
  emoji needs the same.
- **Also seen in the log and already ours:** Keep-alive ON (`Keep-live activated`), the empty-text flush
  (`calling speak empty for`), `updateLanguage2LetterCodes` = s0. The 50 ms before the first `speak` is AutoTTS's
  postDelayed, removed on purpose (2026-08-12).
- **Dropdown, per W3C's combobox/listbox patterns** (read from w3c/aria-practices on GitHub; m3.material.io is
  JS-only): the anchor states `Expanded`/`Collapsed` (aria-expanded) and the option shown with the check mark is
  `selected = true` (aria-selected). **The 2026-09-29 removal of both was wrong**: a component that does not supply a
  REQUIRED state is not a reason to drop it. material3's own `Modifier.expandable` writes exactly
  `stateDescription = if (expanded) "Expanded" else "Collapsed"` for SecondaryEditable; our PrimaryNotEditable gets
  nothing, so that line is ours (its string resources are private: the aar's public.txt is empty). `selected` is set
  ONLY on the chosen item, never `false` elsewhere, so the other 136 do not say "Not selected".
  `languageDropdownOpen` asserts all three. The three-dot menu buttons are left without expanded (W3C: optional for a
  menu button).

## THE WHOLE-APP SWEEP: LIBRARY PIECES WHERE WE HAD HAND-MADE ONES (owner, 2026-09-29, latest)
*"aur bhi kuchh components rah gaya ho user interface mein ... user interface ke alava kuchh aur chijon mein
bhi ... manually kahin per likha hai ... puri app ki baat kar raha hun."* Swept by hand (rule 11). Changed:
- **UI:** dropdown arrow = `ExposedDropdownMenuDefaults.TrailingIcon(expanded)` (Material's ArrowDropDown,
  turns over while open; `ic_arrow_drop_down.xml` deleted). Slider -/+ = `OutlinedIconButton` + Material
  `remove`/`add` icons (`ic_remove.xml` verbatim from google/material-design-icons); name on the button, icon
  without one, so role AND name land on the focused node for every reader. `EvButton` uses Material's
  button-with-icon recipe: `ButtonDefaults.IconSize` (18dp), `IconSpacing`, `ButtonWithIconContentPadding`
  (was a 24dp icon + hand 8dp). FilterChip: `FilterChipDefaults.IconSize`, and `leadingIcon = null` when not
  selected (an empty lambda still reserved the icon padding). Int/Float states are `mutableIntStateOf` /
  `mutableFloatStateOf` (Compose's own primitive holders). `rememberSaveable` for the tab, the Languages search
  text and the "My languages" filter: they survive rotation / font / theme change. Voice labels show the
  engine's WHOLE name (`abbreviateEngineName`'s "Speech ... Google" was AutoTTS cutting for a one-line
  Spinner; Compose's Text wraps) -- the abbreviation still breaks sort ties, so row ORDER is unchanged.
- **Non-UI:** the service's troubleshoot check runs on `EngineFinder.engineCalls` (not a raw Thread);
  `onSynthesizeText`'s catch-all uses the logger's own `errorWithStack`; the `onCreate` foreground failure goes
  through `EasyVoiceLogger` (logcat + the shared file) instead of raw `Log.e`; App info uses
  `Uri.fromParts("package", pkg, null)`. **Manifest `android:extractNativeLibs` removed**: AGP writes it from
  `packaging.jniLibs.useLegacyPackaging = true` -- measured: the freshly merged release manifest still says
  `extractNativeLibs="true"` and is byte-identical to the packaged one built WITH the attribute.
- **Deliberately NOT changed, with the reason:** the hand-written NAMES (INVARIANTS #7). Read in Compose
  UI 1.12.1's delegate: a merging node with children still gets neither `text` nor `contentDescription` on
  the focused node, so the owner's non-TalkBack reader needs them (it said "button, button, button" without).
  IconButtons keep name-on-button / icon-without-one (moving it onto the Icon adds a child and takes the role
  off the focused node). The slider's "N of max" (library fallback is a wrong percentage). `SectionHeader`
  (M3 1.4.0 has no subheader). The dropdown anchor stays a Button, not the sample's read-only TextField
  (that would expose it as an edit box). Storage/`IsoCodes`/detection/speaking path (AutoTTS-proven),
  `stopExec`, `syncLock` wait/notify (AutoTTS `o.wait()`, flags read in many places), the logger's own
  format, `installedEngines` (`TextToSpeech.getEngines()` needs a bound client; `TtsEngines` is @hide),
  `checkSignatures`, the auto-start table.

## STATES COME FROM THE COMPONENTS; THE SYSTEM'S HAPTIC TICK ON TOGGLES (owner, 2026-09-29)
*"not selected selected switch on switch off ... manually kyon karna hai jab components available hai ... system
mein halka sa haptic hota hai ... jo system mein set ho vaisa hi."* (The "corrupted APK" of the same week was a bad
download on the owner's side, now fixed by them; nothing in the build was wrong.)
- **`evControl` is GONE.** It cleared each control's semantics and declared the role, the on/off or selected state
  and the click again by hand. Now `toggleable` / `selectable` / `Button` / `Tab` / `FilterChip` /
  `menuAnchor` supply all three (read in androidx Clickable.kt, Toggleable.kt, ExposedDropdownMenu.kt). The spoken
  words ("On", "Off", "Selected", "Not selected", "Switch", "Tab") are androidx's own string resources, which is why
  they appear in an APK resource viewer; `strings.xml` holds only app_name.
- **Still ours, none of it a state:** the NAME (`semantics { contentDescription }` + the label Text silenced,
  INVARIANTS #7), `collectionItemInfo` on list/menu rows (no component sets it), and the slider's "100 of 500"
  (the library's only fallback is a percentage, and 100 on Speed is the normal rate, not 20 percent).
- **Removed as hand-written states:** the dropdown anchor's "Expanded"/"Collapsed" (material3 states them only
  for SecondaryEditable; ours is PrimaryNotEditable), and `selected` on dropdown items (DropdownMenuItem has none in
  1.4.0; it made 136 languages say "Not selected"; the anchor already names the chosen one).
- **Cost, stated to the owner:** the role word reaches a reader only through Compose's fake role child again, which
  TalkBack walks. A reader that looks only at the focused node may again not say "button"/"switch" -- the 2026-09-03
  report evControl was written for. If the owner's other reader goes quiet on roles, this is why.
- **Haptics = `LocalHapticFeedback` + `HapticFeedback.toggled(on)` in ComposeTheme.kt.** Compose maps the type to
  HapticFeedbackConstants and calls `ViewCompat.performHapticFeedback(view, constant)` with NO flags, so the OEM's
  own pattern plays and the system touch-feedback setting is obeyed; no VIBRATE permission. Below API 34
  HapticFeedbackConstantsCompat falls back (TOGGLE_ON -> CONTEXT_CLICK, TOGGLE_OFF -> CLOCK_TICK). Where:
  ToggleOn/ToggleOff on every Switch (SettingSwitch), the language checkboxes, the "My languages" chip, and a radio
  being chosen (only when the choice changes); SegmentTick on picking a different dropdown item. Nothing else ticks
  (buttons, tabs, sliders). Fired from the component's own onValueChange/onClick, so a double tap ticks too.
  Material3 Switch and foundation toggleable give no haptic of their own (read in their sources).

## BATTERY DIALOG REVERTED; RESTORE WAITS FOR A LIVE PROCESS; NATIVE FLAGS REALLY APPLY (owner, 2026-09-24)
*"Agar Google mana kar sakta hai to aapko yah karna hi nahin chahie tha ... purana wala ... restore wala ...
properly research ... compiler ki properly settings sahi nahin hai."*
- **The one-tap battery dialog is GONE** (Play restricts REQUEST_IGNORE_BATTERY_OPTIMIZATIONS): the permission
  left the manifest, `SystemScreens.batteryRequest` is deleted, Advanced opens the battery list as before and
  Troubleshoot offers the list + App info. **Do not bring it back.**
- **Restore, read in AOSP** (`TextToSpeechManagerPerUserService`, `ServiceConnector.Impl`: the system session
  gives up after 30 s with `onError`; `SystemConnection.disconnect()` does nothing while still connecting).
  The hole: a restore made while the engine's process was NOT up (keep-alive still connecting, or its bind
  failed mid-update) failed, spent the episode's one restore, and no event gave it back -- silent until the app
  was opened. Now: the keep-alive binding keeps the engine's IBinder (`engineServiceBinders`), and
  `restoreEngineMain` restores only when `isBinderAlive()` (local, no IPC); otherwise `processGone` + bind and
  its `onServiceConnected` restores (not spent). A failed restore goes through `restoreFailed`: process not up
  -> wait for it; an event that arrived mid-restore (`restoreWanted`, set by `rearmRestore`, the ONE hand-back
  used by process-back / scan / package events) -> one more restore; else wait for the next event. Still one
  restore per episode, no clock on the speaking path. `invariants.sh` #29 + selftest updated (new negative test).
- **Native compiler flags were never in effect.** AGP builds release as CMake `RelWithDebInfo`, whose
  `-O2 -g -DNDEBUG` comes AFTER `CMAKE_CXX_FLAGS` on every compile line (read off compile_commands.json), so
  the library shipped -O2 with debug info. `-DCMAKE_{C,CXX}_FLAGS_{RELWITHDEBINFO,RELEASE}=-DNDEBUG` now let
  `-Oz -g0` win: arm64 .so 6,706,928 -> 6,662,064; 8 JNI exports; four harnesses IDENTICAL under the flags.
- **Kotlin compiler stated**: `kotlin { compilerOptions { jvmTarget = 17; allWarningsAsErrors = true } }` --
  CI now fails on a warning too. gradle.properties' stale "Gradle held at 9.5.0" note removed; -Xmx3072m.

## TROUBLESHOOT: ONLY ENGINES WITH A VOICE, ONE BUTTON PER PERMISSION; SCAN OFF THE MAIN THREAD (owner, 2026-09-24, latest)
*"jis TTS ke pass voice hai sirf vahi aane chahie ... hamare jaise TTS nahin aane chahie ... jo bhi permission
jaruri hoti hai vah permissions ke buttons ... package name se scan ... library se verify ... background aur
foreground mein acche se."*
- **Troubleshoot lists only engines with a voice of their own.** Left out: an engine that never listed a
  voice (`languageCount == 0`, which counts kept voices too), and one whose `synthesizeToFile` test file has
  NO SOUND -- a proxy (Easy Voice, AutoTTS) speaks through another engine and the framework's
  FileSynthesisCallback writes a 44-byte WAV header and nothing (or zero-sample keep-alive silence). Measured
  by any non-zero byte after the header (`wroteSound`), not guessed from voice names. Kept anyway when one
  of the user's languages is set up on it ("no voice of its own. Set these languages up on another engine").
  A silent engine is remembered per package + `PackageInfoCompat.getLongVersionCode` for the process, so a
  proxy does not speak the test sentence aloud on every run.
- **Findings are items now** (`TroubleshootItem(text, fixes)`): each line has its buttons right under it,
  a line that is fine has none; `dedupe` keeps one button per label per finding. Section
  "Easy Voice permissions": background restricted, battery optimization, pause-if-unused, persistent
  notification, notifications, auto-start (text now says "Easy Voice and each voice engine": MIUI-style
  auto-start also blocks other apps binding an engine). `SystemScreens` holds every system screen.
- **~~Battery: the one-tap system dialog~~ REVERTED the same day, see above** (`ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`), manifest now
  declares `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` (normal permission). AOSP Settings'
  RequestIgnoreBatteryOptimizations shows it only if the TARGET package holds that permission, so for an
  engine it is offered only when `checkPermission(..., pkg)` is granted, else the list + App info. The
  Advanced tab's button uses it too. **Play policy**: direct exemption only "unless the core function of the
  app is adversely affected" (accessibility is not in Google's example table) -- stated to the owner.
- **Notifications**: `ActivityCompat.shouldShowRequestPermissionRationale` false after a denial -> the
  app's notification page. **The foreground service no longer needs POST_NOTIFICATIONS** (Android's page:
  "Apps don't need to request the POST_NOTIFICATIONS permission in order to launch a foreground service"):
  `hasNotificationPermission` gate removed; `foregroundStarted` instance flag beside AutoTTS's a0() check.
  **Switching "Show persistent notification" on starts it at once** (`applyForegroundSetting` ->
  `startService` while the screen shows -> `onStartCommand` -> startForeground, which Android allows for an
  app on screen); off -> stopForeground on the running instance, `stopSelf(startId)`.
- **Engine discovery in ONE place** (`EngineFinder.installedEngines` / `isTtsEngine`, shaped after AOSP
  TtsEngines: service label, system flag, priority; union of MATCH_ALL / GET_META_DATA / 0 as B0 did, query
  order kept). Replaced three queryIntentServices and three `resolveService != null` copies (service
  keep-alive bind keeps its own resolveService: it needs the component). `repointUninstalled` treats "PM
  could not be asked" as installed (`whenUnknown = true`). `EngineFinder.forget(pkg)` clears the label and
  signature caches on every package broadcast.
- **Scan robustness:** clients use `ctx.applicationContext` (API 24-30 bind with the given context; the
  main screen closing/rotating mid-scan used to unbind every engine being read). `getVoices` and
  `isLanguageAvailable` run on `EngineFinder.engineCalls` (cached daemon pool), with the 30 s timeout still
  armed -- on the main thread a wedged engine froze the screen AND the timeout meant to skip it.
  `shutdownLater` (shutdown takes the same mStartLock). Troubleshoot's test does setLanguage /
  synthesizeToFile there too.

## TROUBLESHOOT WORDING SHORT; CLEAR ALL READ IN AOSP; SMALL FILES MERGED; C++ RESEARCHED (owner, 2026-09-24)
- **Troubleshoot text is short and plain** (owner: "bahut lamba ... AI generated lag raha hai ... speak shabd
  mat use karo ... sirf itni language"). Engines say "Working. N languages." (`languageCount`, no names);
  summary "Done. N working, M need attention."; every line is "Thing: state. Action." Keep it that way.
- **Clear all, read in AOSP main** (`ActivityTaskSupervisor.killTaskProcessesIfPossible`): removing our
  task from recents kills our process UNLESS it `hasForegroundServices()`. **CORRECTED 2026-11-06:** that
  is only the first test. `ActivityManagerService.killProcessesForRemovedTask` then kills AT ONCE only a
  process in a background proc state with no started service; any other is `setWaitingToKill` and dies
  when it later drops to background. While TalkBack's TTS session binds us we are IMPORTANT_FOREGROUND /
  VISIBLE (see the 2026-11-06 section), so on stock Android Clear all does not kill us then. The restart is then
  `ActiveServices.scheduleServiceRestartLocked`: 1 s first, x4 if restarted within 60 s, spaced **10 s
  apart from every other restarting service** (`SERVICE_MIN_RESTART_TIME_BETWEEN`) plus 10/20/30 s under
  memory pressure (`mExtraServiceRestartDelayOnMemPressure`). Clear all kills many apps at once, so we
  queue behind them: that is the "minutes". Only FLAG_PERSISTENT (system apps) skip it. **No library or
  dependency changes this** (WorkManager/Alarm are deferred further). The one app-side lever is the
  foreground service = "Show persistent notification" ON; still OFF by default, owner's call.
  (`excludeFromRecents` would also keep AOSP's Clear all off us, but hides the app from recents.)
- **Files merged, no behaviour change:** Locales.kt -> IsoCodes.kt; TabViews.kt + ModeSettingsActivity ->
  ModesScreen.kt; EngineSample + LanguagesVoicesViews -> VoiceRows.kt; CheckVoiceData + GetSampleText ->
  EngineActivities.kt (both stay separate classes: the manifest names them).
- **C++ researched, from NDK 30's own headers and libandroid.so exports:** no TTS, power/battery,
  package, notification or job API in the NDK; `APermissionManager` (API 31) only checks. libnativehelper
  in the NDK is a 6-symbol stub (no JNIHelp). Embeddable synthesizers: sherpa-onnx (Apache-2.0, ready
  Android TTS engines; 1.13.8: Hindi 4 voices, Gujarati 1, no Marathi) but its Piper voices build
  eSpeak NG (GPL-3.0); eSpeak NG (GPL-3.0, hi/gu/mr/...); Flite CMU Indic (BSD-like). Detection: fastText
  lid.176 (code MIT, model CC-BY-SA-3.0, 917 KB), Android `TextClassifier.detectLanguage` (API 29). Not
  adopted; a built-in backup voice is the owner's decision.

## BACKGROUND SCAN FROM THE SERVICE, AUTO-START IN TROUBLESHOOT, TEST SAMPLE IN THE RIGHT SCRIPT (owner, 2026-09-24)
*"troubleshoot mein auto start wala bhi button ... background mein scanning nahin ho rahi ... RAM clear ho
jaaye to automatically scanning shuru ho jaani chahie ... voice data ke liye koi button nahin ... Vocalizer
Hindi ... test button ... English bol raha hai."*
- **Background scan** (`EasyVoiceTtsService.scanInBackground`, `EngineFinder.scanLanguages(quiet = true)`:
  no probe, no Toast). Runs once per PROCESS when the startup walk finishes (`startupScan` from
  `initFinished` / `count == 0`) -- the service start IS the "phone came back" event: a screen reader binds
  the preferred engine at boot and again after a RAM clear. Also on a TTS engine's package
  ADDED/REPLACED/CHANGED/REMOVED (update halves with EXTRA_REPLACING skipped). Never while one of the app's
  screens shows (`ProcessLifecycleOwner`, `androidx.lifecycle:lifecycle-process:2.11.0` now declared -- it
  was already in the APK via emoji2) and never while another scan runs (`EngineFinder.scanRunning`; a newer
  scan supersedes the older and its screen would never finish). A put-off package scan runs on the
  process ON_STOP or when the running scan ends (`rescanWanted`). Every scan ends in
  `EasyVoiceTtsService.scanFinished()` -> `onScanFinished` adds engines the pool never had (-1, keep-alive,
  restore). **Cannot help** when the OEM blocks auto-start: then the system never starts the service.
- **The scan no longer drops an engine the system did not list but that is still installed**
  (mid-update): `finalizeScan` adds every previous engine (`lastScanEngines`, `engineList`, `engine_N`) that
  `getApplicationInfo` still finds, as an engine it could not read -- voices kept, place kept. Only an
  uninstalled package is dropped. This is one real way "voices deleted" happened. `finalized` makes a scan
  finalize ONCE (the 180 s watchdog used to finalize a scan whose walk later finalized again), and an empty
  engine list finalizes at once instead of indexing `engines[0]`.
- **Troubleshoot "Easy Voice in the background" is always shown**, one line each: battery optimization /
  background restriction; "Pause app activity if unused" (`PackageManagerCompat.getUnusedAppRestrictionsStatus`,
  a ListenableFuture read with the main executor; fix `IntentCompat.createManageUnusedAppRestrictionsIntent`
  launched FOR RESULT, as its docs require); persistent notification (off -> "Turn on persistent
  notification" action: flag, `persistFlags`, POST_NOTIFICATIONS request; on but blocked on 33+ ->
  `ACTION_APP_NOTIFICATION_SETTINGS`, app info below 26); **Auto-start** when this phone has the screen.
  `TroubleshootFix` has `intent` / `forResult` / `action`.
- **Auto-start table = AutoStarter 1.1.0's components** (Xiaomi, Letv, Asus, Huawei/Honor, Oppo, Vivo,
  Nokia, Samsung, OnePlus), read from its source; **the library is NOT used**: it picks by `Build.BRAND`
  (misses Realme/iQOO/OnePlus-on-ColorOS), last release 2021, pulls deprecated
  kotlin-android-extensions-runtime, MIT notice. Each component is resolved through the package manager and
  offered only if it exists and is `exported`. Its on/off state cannot be read by any app.
- **"Download voice data"** (was "Download languages") on EVERY engine whose `ACTION_INSTALL_TTS_DATA`
  resolves, working or broken; the "Not downloaded yet" line stays scan-driven.
- **Test sample** (`EngineSample`): extras are two-letter (`IsoCodes.toIso2`, country via
  `Locale.getISOCountries`) as Settings sends; the answer counts only at `resultCode == LANG_AVAILABLE`
  (AOSP `onSampleTextReceived`) and only if its dominant `Character.UnicodeScript` matches the table
  sample's (Han/kana/Hangul one group; no table sample -> accepted). Vocalizer answered its English
  sentence for Hindi. Cannot catch English for another LATIN-script language.
- **C++ libraries asked about:** the NDK has no TTS, package-manager, battery or notification API, so none
  of this can move to native code; the native core stays detection/segmentation only.

## FEWER VERSION BRANCHES, IMPORT/EXPORT GONE, TROUBLESHOOT SPEAKS OF LANGUAGES (owner, 2026-09-24)
*"jitna ho sake utna system API ... import export ki jarurat nahin ... Android version wale naam
... troubleshoot mein voice nahin, language batana hai ... download screen nahin khul sakti to kuchh
nahin ... kaun-kaun se TTS ka battery optimization on hai ya off."*
- **Import/Export code deleted** (was unreachable since 2026-09-17): MainActivity's picker, dialog,
  restart and install polling, `RequiredEnginesItem`/`RequiredEnginesDialog` + its test,
  SharedPrefsManager's `settingsXmlFile/exportSettingsFile/importSettingsXml/
  getReferencedEnginePackagesFromXml`, the `cache/shared` FileProvider path, `ic_get_app`.
  `QUERY_ALL_PACKAGES` KEPT: Troubleshoot still asks `getApplicationInfo` about configured engines
  that may no longer be TTS services (invisible to `<queries>`).
- **Version branches removed where one call does it**: `localeOf` is the (Java-19-deprecated,
  suppressed) `Locale(l,c,v)` on every Android -- same object as `Locale.of`; MainActivity asks for
  POST_NOTIFICATIONS only when `NotificationManagerCompat.areNotificationsEnabled()` is false.
  **Kept, because minSdk 24 has no one call for them**: audio focus (O; androidx.media is
  deprecated), the service's `hasNotificationPermission` (TIRAMISU; areNotificationsEnabled would
  stop the foreground service below 33 when the user muted notifications), Troubleshoot's
  `isBackgroundRestricted` (P, no compat).
- **`callback.start(16000, PCM_16BIT, 1)` is REQUIRED and is now written once (`startCallback`)**:
  AOSP PlaybackSynthesisCallback -- without start() there is no onBeginSynthesis/onStart for the
  screen reader, done() returns ERROR ("done() was called before start() call"), and the
  keep-alive's audioAvailable refuses. The numbers only declare a format for audio never written.
  The notification channel's name is `R.string.app_name`, not a literal.
- **Troubleshoot**: "Working. It speaks N languages: ..." (distinct iso3 from `lastScanVoices`),
  never a voice count; "Download languages" appears ONLY when `resolveActivity(ACTION_INSTALL_TTS_DATA
  .setPackage(pkg))` finds one; every engine gets "Battery optimization: on/off"
  (`PowerManager.isIgnoringBatteryOptimizations(pkg)`) with the battery list as the fix; onResume
  rebuilds the whole report from the stored scan inputs so those lines update after a fix.
- **Second pass, same day:** every `Looper.myLooper() == Looper.getMainLooper()` is the framework's
  `Looper.getMainLooper().isCurrentThread` (API 23); EngineFinder's two main-looper Handlers are
  `HandlerCompat.createAsync` like the service's; an engine with battery optimization on gets its
  App info (Android 12+ keeps Unrestricted there) beside the battery list. Checked and kept: the
  TTS_DEFAULT_SYNTH read (Settings.Secure is the system's own source), the GET_SAMPLE_TEXT extras
  (no public constant), the troubleshoot worker Thread (stopExec must not be delayed behind it).

## NO PACKAGE NAME IS HARD-CODED; MISSING VOICE DATA OPENS THE ENGINE'S INSTALLER (owner, 2026-09-24, latest)
*"kisi bhi TTS ka package name likhane ki jarurat nahin ... package name change hote rahte hain ...
pura system sahi uthao ... voice ka data download na ho ... scanning ke time per download ho jana
chahie."*
- **Google mode's engine is `EngineFinder.builtInEngine`**, asked of the system: installed TTS
  services from the SYSTEM IMAGE (FLAG_SYSTEM / UPDATED_SYSTEM_APP), highest intent-filter
  priority first -- AOSP TtsEngines' own ranking. Not ours. Empty = "Google not installed"
  (loadMode drops mode 3 to 0 then). Refreshed by `EngineFinder.attach(ctx)` (service onCreate,
  loadMode, every scan) and by the service's packageReceiver. **Since 2026-12-02 Google's own TTS
  comes first** (a `com.google.` engine, when installed); the ranking above is only the fallback --
  see the 2026-12-02 section at the top.
- **Ours = `isSelfEngine`**: own `BuildConfig.APPLICATION_ID`, or any package with the same signing
  certificate (`checkSignatures`, cached) -- the old `com.tts.easyvoice` install is caught by
  that. The `"easyvoice"`/`"multilingualtts"` substrings are gone.
- **The 40-entry engine-name table (AutoTTS `c3.v`) is gone**: names are Android's `loadLabel`,
  else built from the package (`friendlyName`). FileProvider authority is `${applicationId}`.
- **Voice data**: the scan asks each engine `isLanguageAvailable` for every language set up on
  it; `LANG_MISSING_DATA` (or an engine that lists 0 voices after its retry) is RECORDED in
  `lastMissingData` and logged -- **the scan opens nothing** (owner reversed the auto-open the
  same day: *"download screen nahin khul jaani chahie"*). Troubleshoot lists it per engine with
  an "Install voice data" button, the only place the engine's `ACTION_INSTALL_TTS_DATA` opens.
- **SDK checks name the framework's own constants**: `Build.VERSION_CODES.O/P/TIRAMISU/BAKLAVA`
  instead of 26/28/33/36 (inlined ints; allowlisted in minsdk). Left as numbers on purpose:
  `callback.start(16000, ENCODING_PCM_16BIT, 1)` (sample rate and channel COUNT have no
  constant) and the reading-mode ints 0-5 (ours, not the framework's).

## TROUBLESHOOT VOICE ENGINES, IN MORE OPTIONS (owner, 2026-09-24, latest)
*"troubleshoot voice engine naam ka ek option ... jo bhi TTS work nahin karte honge ... scan karke
sab kuchh sahi ho jaega aur automatically kaam karne lag jaega."* `TroubleshootActivity`
(label "Troubleshoot voice engines"), opened from the overflow menu below TTS Settings.
- **Automatic repair:** (1) `EngineFinder.scanLanguages(repair = true, onReport = ...)` -- fresh
  client per engine, voices read, `engineAnswered` hands restores back; languages on an
  UNINSTALLED engine move even with Backup TTS off (`repointUninstalled(always)`), lists saved.
  (2) `EasyVoiceTtsService.troubleshootEngines()`: adds engines the pool never had, clears
  `restoreSpent`, rebinds missing/dead keep-alives, restores every -1, and asks each state-2
  client OFF the main thread (getVoices null / boundEngineOf mismatch) -- only a dead one is
  replaced, a live engine is never torn down. (3) every answering engine gets a SILENT
  `synthesizeToFile` test sentence; no onDone/onError in 20 s = "accepts text, never finishes"
  (the one failure the speaking path cannot see), and `engineUnresponsive` replaces our client.
  The 20 s is a diagnostic screen's clock, never the speaking path's.
- **Reported with the system's own screen:** not preferred engine (Settings.Secure.TTS_DEFAULT_SYNTH)
  -> TTS settings; Easy Voice background-restricted (API 28, allowlisted) / battery optimised ->
  app info / battery list; engine with no voices -> its ACTION_INSTALL_TTS_DATA; broken engine ->
  app info (+ battery note); configured engine not installed -> Play Store (web fallback);
  turned off -> app info. Each engine lists the languages set up on it. Run again; onResume
  re-reads the system findings. Two AccessibilityChecksTest cases cover both states.
- **Deliberately NOT automatic:** moving languages off an engine that is INSTALLED but failing.
  That is how Google's configuration used to vanish on a cold start; it stays the user's choice.
- **Library/magic sweep, same day:** `LangStore.GOOGLE_TTS` replaced 14 literal Google package
  names; `BuildConfig.APPLICATION_ID` replaced the 4 literal own-package names; onError's -5/-8 ->
  `TextToSpeech.ERROR_OUTPUT` / `ERROR_INVALID_REQUEST`; one `TTS_SETTINGS_ACTION`. Checked and left:
  EngineFinder's two main-looper Handlers (cancelGlobalTimeout clears one wholesale, so merging
  would cancel per-engine timeouts); the GET_SAMPLE_TEXT extras and @hide param keys (no public constant).

## SAME BEHAVIOUR, WRITTEN WITH THE LIBRARY (owner, 2026-09-24, latest)
*"jo chijen auto TTS jaisi hai vah badal nahin sakte, but uske jaisa to kar sakte hain ... library
se ho gaye to accurate aur achcha hoga."* The rule this sets: AutoTTS-mirrored BEHAVIOUR stays,
but where a library or the framework already names or does the same thing, use it. Every swap
below produces the same values, reads and writes as before (verified: check-all, selftest, real
R8 full mode; dex 2,402,440 bytes).
- **One settings opener**: `LangStore.prefs(ctx)` (`PREFS_FILE`, `Context.MODE_PRIVATE`) replaced
  24 hand-written `getSharedPreferences("easy_voice_settings", 0)` in five files. Same instance
  (ContextImpl caches per package+file).
- **core-ktx `edit(commit = …) { }`** at every simple write (LangStore's persists, clearConfiguration,
  persistVoiceRows, setUpAlternative, SharedPrefsManager). It expands to edit -> puts -> commit/apply,
  i.e. the same code. **Left alone:** `repointUninstalled` (`if (changed) commit()` -- the KTX form
  would write every time) and the unreachable `importSettingsXml`.
- **Framework constants for magic numbers**: `setUsage(11)/setContentType(1)` -> one shared
  `accessibilitySpeech` AudioAttributes (was built four times); `setLegacyStreamType(...,3)` ->
  `Engine.KEY_PARAM_STREAM`/`DEFAULT_STREAM`; `"utteranceId"`/`"streamType"` -> `KEY_PARAM_*`
  (the other keys -- pitch, rate, language, country, variant, voiceName, audioAttributes -- are
  @hide, read from API 37's android.jar, so they stay literals); `setSmallIcon(17301540)` ->
  `android.R.drawable.ic_media_play`; `Voice(..., 400, 100, ...)` -> `QUALITY_HIGH`,
  `LATENCY_VERY_LOW`; `queryIntentServices(..., 131072 / 128)` -> `MATCH_ALL` / `GET_META_DATA`;
  `getPackageInfo(pkg, 1)` -> `GET_ACTIVITIES`; `setLanguage/setVoice >= 0` -> `>= LANG_AVAILABLE`
  / `>= SUCCESS`.
- **The service's version log reads `BuildConfig`** (no PackageManager call, no API-33 branch; the
  minsdk allowlist lost `EasyVoiceTtsService.kt:PackageInfoFlags`, 7 -> 6).
- **Engine names come from Android** (`EngineFinder.engineLabel(ctx, pkg)`): the last scan's label,
  else the installed TTS service's own `loadLabel` (cached), and AutoTTS's `c3.v` table only for a
  package that is not installed. The scan always used `loadLabel`, so Voice setup and the
  Configuration list named the same engine differently; now they agree. VoiceRows' not-found row
  and the import dialog use it too.
- **Checked and deliberately NOT swapped** (behaviour would change): `hasNotificationPermission` ->
  `areNotificationsEnabled` (below 33 it reflects the user toggle); the Google-installed checks ->
  `resolveService` (differs for a disabled package); `stopExec` -> `newSingleThreadExecutor`
  (loses the owner's prestarted thread); the logger -> `java.util.logging` (different file format);
  `IsoCodes`/`parseStoredLocale`/the native core (harness-proven AutoTTS ports). No public constant
  exists for `"com.android.settings.TTS_SETTINGS"` or the GET_SAMPLE_TEXT extras.
- **Still unreachable, left for the owner**: Import/Export (`importSettingsLauncher`,
  `handleImportedSettingsFile`, `exportSettingsFile`, `importSettingsXml`) -- no UI calls them since
  2026-09-17.

## RESTORE IS ONCE PER EPISODE, PER ENGINE, ON AN EVENT; ONE ASYNC MAIN HANDLER (owner, 2026-09-23)
*"restore wala baar-baar try mat karaya karo, is vajah se hi problem ho rahi hai ... ek bar mein
sab restore ho jaaye ... har kona chhan maro ... double double chijen ... library se."*
- **AOSP read first** (`TextToSpeechManagerPerUserService`): on an engine death the system session
  calls `onDisconnected` then `mCallback = null`, so a dead client NEVER reconnects -- one restore
  per death is needed, and one is enough. Also read: a system broadcast reaches a NOT_EXPORTED
  receiver (`ActivityManager.checkComponentPermission`: "system server get to do everything").
- **Gone:** global `restoringIndex` (one engine at a time), `restoreCount` + the 10-cap (refilled by
  onStart/reconnect, so it tore a failing engine down on every utterance), and the restores made
  FROM the death callbacks (they were repeated from onServiceConnected; a bind to a service pending
  restart only waits anyway).
- **Now, per EngineWrapper:** `restoring` (in flight, state **1** so loaders skip it),
  `restoreSpent` (one per episode), `processGone` (keep-alive saw the death). `restoreEngine(pkg, why)`
  runs on the main looper and refuses with a log line when restoring / spent / process down.
  The restore is handed back ONLY by events: `onStart` (it spoke), `onEngineProcessBack` (keep-alive
  reconnect), `packageReceiver` (ACTION_PACKAGE_ADDED/REPLACED/CHANGED, `ContextCompat.registerReceiver`
  NOT_EXPORTED, rebinds a missing/dead keep-alive), `engineAnswered` (EngineFinder's scan read the
  engine's voices; companion WeakReference to the service). Engines restore in parallel; each has
  its own 30 s watchdog Runnable removed by identity.
- **Death:** `onEngineProcessGone` marks the wrapper -1 + `processGone`, no restore; the reconnect
  restores once. `clientIsDead(wrapper, why)` is the one path for a dead client found while
  speaking (setLanguage/setVoice with no connection, client re-bound elsewhere): -1, shut the client
  down at once (releases the manager session), ask for the restore. `setVoiceFailed` keeps a live
  client like `setLanguageFailed`. speakChunk no longer speaks into a wrapper whose state != 2.
  `recoverEngineNotReady` binds the keep-alive if missing and only ASKS for the restore.
- **setLanguageFailed marshals the voice set once, not per chunk:** -1 is kept without asking;
  a refusal already proven live is remembered in `refusedLocale` (cleared by forgetClientState).
- **Library / duplicates:** the service's three main-looper Handlers plus one new Handler PER CHUNK
  are one `HandlerCompat.createAsync(mainLooper)` (async: UI drawing's sync barrier in this same
  process no longer delays the next-chunk hop); 9 inline `replace("-","").replace("_","")` are
  `normPkg()`; `"android.intent.action.TTS_SERVICE"` / `"sampleText"` are
  `TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE` / `EXTRA_SAMPLE_TEXT`; About reads
  `BuildConfig.VERSION_NAME` (`buildFeatures.buildConfig = true`) instead of PackageManager with an
  API-33 branch. `minsdk-api.sh` generates a BuildConfig stub like R; `ktimports` knows it.
  onDestroy shuts down every client the pool holds and no restore starts after it.
- **No new dependency was needed**: everything used is androidx.core already on the classpath.
  `invariants.sh` #29 rewritten for the new rules, `selftest.sh` breaks each (8 ways, all caught).
- **What to look for in the next log:** `restoreTts <pkg> (<why>)`, `... restored once already --
  waiting for it to come back`, `... its process is down -- restoring it when it is back`,
  `<pkg> restored`, `Package <pkg>: ...`, `is not ready (state N)`.

## JNI: NO LIBRARY FITS; THE HAND-WRITTEN PART FOLLOWS ANDROID'S JNI TIPS NOW (owner, 2026-09-23, latest)
*"jni function ko handle karne ke liye bhi kuchh library hoti hogi."* Checked, and none fits:
**fbjni** needs C++ exceptions and RTTI (we build `-fno-exceptions -fno-rtti`) and ships its own
`.so`; **libnativehelper** (`ScopedUtfChars`, `JNIHelp`) is AOSP-internal, not NDK public API;
jni.hpp-style wrappers throw. The surface is 7 entry points and ~40 `env->` calls. Done instead,
per developer.android.com/training/articles/perf-jni:
- `jstringToStd` reads with **`GetStringUTFLength` + `GetStringUTFRegion`** (no VM allocation,
  nothing to release, no OOM-null); same modified UTF-8 bytes.
- **Every** jstring read goes through it: `normalizeFancy` and `detectLanguageFull`'s two
  fallback strings used to keep making JNI calls with an exception pending, which JNI forbids.
- `java/lang/String` is a **global ref cached once** (`stringClassRef(env)`, filled from the new
  `JNI_OnLoad`) instead of `FindClass` per `nativeGetLanguages` call. It takes a `JNIEnv*` so the
  harness slicer drops it.
- Verified: segmenter/normaliser/scriptfamily/langcodes identical, latency + devanagari (real JVM,
  real JNI symbols) pass, and a local NDK 30 `externalNativeBuildRelease` exports all 8 symbols.
- **Not done: `RegisterNatives`.** The tips recommend it, but it would change every symbol the two
  real-JNI harnesses call; ask first.

## BACKUP TTS SCANS AT THE MOMENT IT FAILS; THE APP'S OWN CODE HAS A BASELINE PROFILE (owner, 2026-09-23, latest)
*"backup TTS ... Hindi padhta hun to kuchh awaaz nahin ... use time per kuchh scan nahin hota ...
profile dekho ... missing dependency bhi milegi."*
- **`switchToAlternative` step 3**: after the last scan's voices (1) and the live pool (2),
  it reads the system's installed TTS services (`queryIntentServices(TTS_SERVICE)`) and brings
  up every usable one that is not live (`recoverEngineNotReady`: added to the pool / restored).
  Binding is async, so the current chunk still cannot wait; the next one finds it live and step
  2 asks it. Log: `bringing up <pkgs> to look for <lang> on the next chunk`.
- **Still undetectable without a clock** (owner banned timeouts): an engine that ACCEPTS speak()
  and never calls back. Fallback fires on setLanguage failure, onError, speak failing, re-bind
  and process death; a silent accept gives no event. Need a log with Backup TTS ON to go further.
- **`app/src/main/baseline-prof.txt`** (`HSPLcom/sachinbaria/easyvoice/**->**(**)**` + class
  rule): the libraries' ~3,000 rules were merged but nothing covered our own classes. Verified in
  `r8_art_profile/.../baseline-prof.txt` after a local `minifyReleaseWithR8`: the service and
  activities are there, the rest under R8's names. `profileinstaller:1.4.1` declared directly
  (was only transitive) so sideloaded installs get the profile.

## A LIVE ENGINE IS NOT RESTORED, AND EVERY ENGINE STARTS AT ONCE (owner, 2026-09-23)
*"force stop karta hun to Google mar jata hai ... find karna chahie ki TTS mar kyon jaate hain
... phone restart ke bad jaldi bolata nahin."* The logging-only answer below was not enough.
- **`setLanguageFailed` keeps a client that is still connected to its own engine** (AOSP:
  `getVoices()`'s runAction error result is null; a connected engine answers a Set, even empty)
  and bound to it (`boundEngineOf`). A cold Google (after reboot / after force-stopping us)
  answers -2 until its voices load; restoring it built a new session again and again during
  its start-up and burned the 10-restore cap (the cap itself is gone since the section above). Now the client
  is kept and the next utterance simply calls setLanguage again. Dead or re-bound-to-us clients
  still restore. Log: `is connected and answering -- kept, not restored`.
- **Startup constructs every engine's client at once** (`startNextInitEngine`), not engine N+1
  inside engine N's onInit. Each already had its own cell/index/one-shot flag/30 s watchdog;
  the pool is filled up front so no index moves. `initializingIndex` now COUNTS finished inits
  (`initFinished()`), which keeps `walkPending`/`recoverEngineNotReady` meaning "walk still
  running". A language no longer waits for every engine ahead of it after a reboot.
- Segmentation was NOT swapped for a library (ICU BreakIterator etc.): `buildMixChunks` is
  proven identical to AutoTTS's `d0.t` over 163,296 cases; a library would change the voice.

## GOOGLE TTS ANSWERS BUT HAS NO VOICES: THE OWNER'S LOG, READ (2026-09-23, latest)
*"Google TTS already setup hai per fir bhi nahin kar raha hai ... bilkul bolna hi band ho jata hai."*
One minute of log, 88 utterances, mix mode. Counted, not skimmed:
- **Eloquence (English) spoke every time.** Every Hindi/Gujarati chunk on Google went
  `hi_IN vs zxx` -> `setLanguage` failed (not -1, so no "no voice data" line) -> `restoreTts` ->
  `-restore is not applicable!` (restoreCount already 10 before the log began) -> `speak()`
  returned SUCCESS -> **no onStart, no onError, no onDone from Google, ever** (7 of 7).
- **The scan, with FRESH clients, got SUCCESS from Google and 0 voices, twice** ("no voices
  yet", retried, "keeping it with 81 voices from before"). AutoTTS and evvdroid the same.
- AOSP `setLanguage` returns LANG_NOT_SUPPORTED when the engine's `getDefaultVoiceNameFor` is
  empty or its `getVoices()` lacks that name. A live Google that lists no voices is exactly
  that. **So the fault is inside Google TTS on the phone (no voice data / stuck), not a dead
  client of ours** -- `speak` could not have returned SUCCESS through a dead client.
- Recovery needs no restore: `curLocale` stays zxx, so every utterance calls `setLanguage`
  again, and the moment Google lists its voices it works. Backup TTS is OFF (owner's choice).
- **Shipped, log-only:** `setLanguageFailed` now logs the code plus Google's own
  `isLanguageAvailable` and voice count (`<pkg> setLanguage(x) = -2; engine says ...`), and the
  scan says whether getVoices was null (connection lost) or 0 voices, and logs the second
  failure. Library swap: `ContextCompat.getSystemService(AudioManager)` instead of the `as` cast;
  abandon is null-safe. **The next log decides it** -- read the `engine says` line.

## THE REAL BUILD RUNS HERE NOW; LIBRARIES OVER HAND-WRITTEN CODE; ZERO WARNINGS (owner, 2026-09-23, latest)
*"jo nahin kiya hai vah bhi update kar hi lo ... dependency humne khud likhi hai ... usko hatakar jo
already hai vah kar do ... Kt programming language ... sara logic update kar do."*
- **Kotlin 2.4.20 IS the latest stable** (Maven Central: 2.5.0 is only Beta1 on this date). Not
  moved to a beta, same rule as lifecycle alpha. What "update the logic" produced instead: the
  real compiler's warnings, all fixed -- **0 warnings in app AND androidTest.**
  - `localeOf()` in `Locales.kt` is now the ONLY way the app builds a Locale: `Locale.of` at
    `SDK_INT >= 36` (api-versions.xml: since 36), the deprecated constructor below. Same object
    either way. minsdk allowlist has `Locales.kt:of`.
  - `syncLock` stays `java.lang.Object` (wait/notifyAll) with `@Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")`.
  - unnecessary `?.` after smart casts removed; `onError(String)` override marked `@Deprecated`.
  - the test uses `androidx.compose.ui.test.junit4.v2.createAndroidComposeRule` (v1 deprecated in
    ui-test 1.12; same return type; every state change already waits with waitForIdle/onNode).
- **androidx.core replaced hand-written platform code**: `NotificationChannelCompat` +
  `NotificationManagerCompat.createNotificationChannel` (the API-26 guard and method are gone),
  `NotificationManagerCompat.activeNotifications`, ONE `ServiceCompat.startForeground` call for
  every API level (it passes the manifest's mediaPlayback type on 29+), `PackageInfoCompat.
  getLongVersionCode`, `ContextCompat.checkSelfPermission`. Defaults read in core 1.19.0's source.
- **Audio focus deliberately stays on the platform `AudioFocusRequest`.** Tried and measured:
  androidx.media 1.8.0's AudioManagerCompat/AudioFocusRequestCompat/AudioAttributesCompat are ALL
  `@Deprecated` ("migrate to media3"), cost +23,868 bytes of R8 dex, and below 26 ask on
  STREAM_ACCESSIBILITY which Android 7 lacks. Media3's version is `@UnstableApi` in media3-common,
  which pulls all of Guava. Do not re-add either.
- **androidx.tracing 2.0.2** (a major): javap shows Trace/TraceKt keep every 1.3.0 member, so the
  1.x callers (startup-runtime, androidx.test) still link; the androidTest graph resolves it.
- **proguard-rules.pro lost rules the libraries already ship**: the coroutines `volatile` keep
  (in the jar's META-INF r8 rules) and six blanket `-dontwarn`s. Proven by running the REAL R8
  (full mode) locally with them gone: success, no missing classes. Dex 2,399,648 bytes.
- **THE HAND-WRITTEN BUILD IMITATION IS GONE.** `tools/fetch-deps.py` (it followed every version
  it met, not Gradle's selected ones, so transition/dynamicanimation/legacy-support were on the
  local classpath though the app has none) and `tools/check/kotlin-typecheck.sh` are deleted.
  `tools/bootstrap.sh` installs **Gradle (version from build.yml) + Android SDK cmdline-tools,
  platform 37, build-tools 37** into `tools/.cache` (AGP then fetched NDK 30 itself), and
  `tools/check/gradle-compile.sh` compiles app + androidTest with the real build; any error or
  warning fails it (negative-tested both). `minsdk-api.sh` keeps kotlinc against API 24's jar, on a
  classpath written by Gradle (`tools/check/classpath.init.gradle.kts`, `:app:evClasspath`).
  Locally runnable now: `ANDROID_HOME=tools/.cache/android-sdk tools/.cache/gradle-9.7.1/bin/gradle
  :app:minifyReleaseWithR8` etc. Maven Central 429s are normal; retry.
- **Re-checked latest the same day:** AGP 9.4.1, Gradle 9.7.1, NDK 30.0.16248370, CMake 4.1.2,
  build-tools 37.0.0, coroutines 1.11.0, and the GitHub Actions (read with `git ls-remote`):
  checkout v7.0.1, setup-java v6.0.1, upload-artifact v7.0.1, setup-android v4.0.4, gradle v6.3.0,
  action-gh-release v3.0.3, emulator-runner v2.38.0 -- all on the majors we pin.
  `platforms;android-37.2` exists (a minor SDK); compileSdk stays 37, no TTS API is in it.

## NO LICENCE SECTION AT ALL; EVERY LIBRARY ON ITS LATEST STABLE (owner, 2026-09-23)
- **Everything licence-related is GONE from the app**: the About screen's "View Licenses"
  button, `LicensesDialog`, `res/raw/apache_license_2_0.txt`, `ic_info.xml` (only that button
  used it) and the `licensesDialog` accessibility test. Owner: *"licence ke related kuchh bhi
  chijen nahin rakhni hai ... jab rakhni hogi to main bata dunga"*. **Do not add any of it back
  until the owner asks.** About is now: heading, "Easy Voice", Version, Developer, Copyright.
- **kotlinx.coroutines was already on 1.11.0, the newest release** (maven-metadata `<release>`
  1.11.0, no 1.11.1/1.12 on Maven Central, and the GitHub CHANGES.md tops out at 1.11.0). Its
  1.11.0 changes were read: the one API deprecation (`CoroutineDispatcher` as a context key) does
  not touch us -- the app uses coroutines only through Compose (`LaunchedEffect`,
  `rememberCoroutineScope`, `coroutineContext[MotionDurationScale]`). The jar ships its own R8
  rules (`META-INF/com.android.tools/r8/coroutines.pro`, including 1.11.0's new
  ReadonlySharedFlow/StateFlow job keeps); `proguard-rules.pro` now says so.
- **The transitive libraries were the ones behind.** Read from build 903's own META-INF
  `*.version` files and compared with maven-metadata: 21 were older than their latest stable.
  They are raised with a `constraints {}` block in `app/build.gradle.kts` (a constraint only
  raises a module already in the graph, never adds one). Each new release's module + AAR
  manifest was read first: minSdk <= 23 everywhere, nothing it needs is newer than what we
  resolve, and graphics-path 1.1.0's `.so` is 16 KB aligned on every ABI. **Same major only:
  androidx.tracing stays 1.x (1.3.0)** -- 2.0.x is a major bump and startup-runtime/androidx.test
  are 1.x callers. `concurrent-futures` went 1.2.0 -> **1.3.0** (the test graph's `requires 1.2.0`
  accepts it; its module constrains `-ktx` to 1.3.0 too). The local classpath now comes from Gradle itself.
- **Already latest, re-checked the same day:** Kotlin 2.4.20, AGP 9.4.1, Gradle 9.7.1, NDK
  30.0.16248370, CMake 4.1.2, build-tools 37.0.0, platform 37, Compose BOM 2026.09.00 (ui
  1.12.1, material3 1.4.0), core 1.19.0, lifecycle 2.11.0, activity 1.13.0, splashscreen 1.2.0,
  adaptive 1.3.0, test junit 1.3.0 / runner 1.7.0. The GitHub Actions could not be re-read
  (other repos answer 403 in this session); they float within the majors set on 2026-09-10.
- Kept from before: **"Backup TTS"** switch (`engineFallbackFlag`, default OFF), Advanced tab
  ending with notification, battery, logging, and the native library **`libeasyvoice.so`**.
- **Build 903's universal APK did not install on the owner's phone ("package appears to be
  invalid"); the arm64 one did.** Both verify with apksigner (v2, same key), zipalign and aapt2.
  The owner said to leave it.

## NEW PACKAGE, VERSION 1.0, THE LICENCE ALONE, AND A TTS THAT STOPS HANDS OVER (owner, 2026-09-23, last)
- **Package `com.sachinbaria.easyvoice`, versionName `1.0`.** Namespace, applicationId, both source
  trees, every `package` line, the seven JNI symbols (`Java_com_sachinbaria_easyvoice_...`) in the
  core and in `tools/verify/{latency,devanagari}/main.cpp`, the manifest's FileProvider authority,
  `tts_engine.xml`, proguard, `build.yml`'s source-archive check and every checker path. Lowercase,
  because a package name is. **On the phone it is a DIFFERENT APP**: settings do not carry over, it
  must be chosen as the default TTS again, and the old `com.tts.easyvoice` should be uninstalled
  (the scan still skips it -- `isSelfEngine` matches "easyvoice"). `genr.py` now takes the package
  from the sources beside `R.kt` (else the gradle namespace), and `kotlin-typecheck.sh` extracts a
  pre-rename baseline from the old `com/tts/easyvoice` path.
- **~~The licences dialog is the Apache License 2.0 text and nothing else.~~ Superseded: see the section above.** For a binary only 4(a)
  applies (a copy of the licence); 4(b) and 4(c) are about source, and 4(d) needs a NOTICE file --
  none in any shipped jar/aar, HTTP 404 for CLD2, androidx, kotlinx.coroutines and
  material-design-icons, and Kotlin's `license/NOTICE.txt` says it is "for the Kotlin Compiler
  distribution". libc++'s LLVM exception waives 4(a)/(b)/(d). `res/raw/apache_license_2_0.txt` is
  cut after "END OF TERMS AND CONDITIONS" (the appendix is instructions, not terms). The copyright
  lines, component list and "Show license text" button are gone. About still says Developer and
  copyright **Sachin Baria**.
- **A TTS that stops working hands its language over AT THAT MOMENT, and the setting changes
  then too** (owner, same day, correcting the first version: *"usi time per ... app kholne per
  nahin ... settings bhi update ho jaani chahie"*). `switchToAlternative(lang, excluded, setUp, why)`
  searches the last scan's `voiceList` in scan order, then asks every live engine
  `isLanguageAvailable` right now; the first that loads the language wins and `setUpAlternative`
  writes `<iso3> = pkg#locale` + `_variant = *Default` at once. It runs (a) from `onLoadLanguage`
  when `voiceLoadFailed` (no live client, or setLanguage failed incl. missing data), and (b) from
  the speak path via `retryChunkElsewhere`, which puts the SAME chunk back at the head of the queue
  and speaks it on the new engine: on `onError` (except -5 output and -8 invalid request), on
  `speak()` failing or throwing, on the client being re-bound elsewhere, on no client, and on the
  engine's process dying (`retryOnEngineDeath`). Engines that failed this utterance are excluded,
  so it ends; the id gets `_r<n>` so a late callback cannot match. **Not persisted** in Google mode,
  or while the startup walk has not reached the configured engine yet (`walkPending`) -- that is not
  a failure. Scan time still moves languages off uninstalled engines (`repointUninstalled`). Log:
  `-- speaking <lang> with <pkg>`, `<lang> is now set up on`, `no other working engine speaks`.

## GOOGLE'S VOICE STILL WENT FROM EVERY LANGUAGE: FOUR WRITERS, NOT THE SCAN (owner, 2026-09-23, later)
*"vahan per dikhai de raha hai but ... uska voice sab ko to chala jata hai ... aisa kuchh karo
ki vah jaaye hi na ... properly core check karo ... aur bhi TTS honge."* The scan fix below kept
Google IN the list; the configuration was still being overwritten afterwards. Done by hand --
the workflow's agents all died on the session limit.
- **Voice setup wrote over the configuration.** `persistVoiceRows` writes `<iso3> = rows[0]`
  on every persist, including before EVERY Previous/Next. Rows came only from the last scan and
  were ordered only by weights, so when Google was not read (or a process was restored straight
  onto that screen with no scan) another row was first and was written back -- walking the
  languages with Next reassigned all of them. **`VoiceRows.pinConfigured` now makes the stored
  configuration the first row**, and a configured voice the scan did not return is shown anyway,
  labelled "(not found in the last scan)" (`ScanVoice.notFound`). Only picking a voice changes it.
  **And `persistVoiceRows` writes the `<iso3>` key only when `LangStore.currentVoiceChosen`**
  (set by `moveToFront`, cleared by `load`) or nothing is stored yet -- Google mode lists only
  Google's voices, so just opening the screen there rewrote other engines' languages to Google.
- **`persistEngines` with no scan in the process** wrote `engine_0 = "end"` and gave the running
  service an empty list. It returns now when `lastScanEngines` is empty, like `persistVoiceList`.
- **`finalizeScan` also keeps each language's own configured voice** for an unread engine, since
  an older build had already emptied Google's `voice_N` history.
- **The service:** the init walk copies its list (`walkList`) because the UI replaced
  `engineList` under it; **every walk step has restoreEngine's 30 s watchdog** (one engine that
  never answered left all later engines at state 0 for ever); and **"TTS is not ready" now calls
  `recoverEngineNotReady`** -- restore a -1 wrapper (and re-bind keep-alive), or add a configured,
  installed engine the pool never had. That utterance is still silent; the next one speaks.
  `invariants.sh` #29 enforces all three, negative-tested.
- **About:** Developer and copyright are **Sachin Baria** again (never remove the owner's name).
  The licences dialog is the four copyright lines plus one Apache 2.0 sentence; the licence
  text (4(a)) is in the app behind "Show license text".
- **Updates:** only AGP 9.4.0 -> 9.4.1 was behind. Every other dependency, Gradle 9.7.1, NDK
  30.0.16248370, CMake 4.1.2 and build-tools 37 are the latest stable (checked against
  maven-metadata and repository2-3.xml). concurrent-futures stays 1.2.0 on purpose. The Android 17
  behaviour pages list nothing beyond the 2026-09-17 audit, and no TTS class gained API after 34.

## GOOGLE KEPT VANISHING: ONE FAILED SCAN WIPED AN ENGINE (owner, 2026-09-23)
*"Google baar-baar skip ho jata hai ... Google fir ismein dikhta hi nahin ... jo ham package
name se TTS lete hain vah TTS chalte hi nahin hain."* Both symptoms had one cause in
`EngineFinder.scanLanguages`: an engine that failed ONE attempt (ERROR, bound to another
engine, or SUCCESS with an empty voice list) was dropped, and `finalizeScan` then PERSISTED
the result -- its languages vanished, and `persistEngines` removed it from `engine_N`, so the
service never bound it again and every language configured on it was silent.
- **One retry** on ERROR / wrong binding / no voices / constructor throw. Not on the 30 s
  timeout (a hung engine would cost another 30 s).
- **An engine that is still not read keeps its place and its previous voices** -- from
  `lastScanVoices` in this process, else rebuilt from the saved `voice_N` keys. That covers
  the probe failing and the 180 s watchdog too, which used to save an EMPTY list.
- **Init listeners hop to the main thread.** Read from AOSP main: the public 3-arg
  constructor passes `isSystem = true`, so every client connects through `SystemConnection`
  (the system's TextToSpeechManagerService binds the engine). SUCCESS still arrives on main
  via `onPostExecute`, but `onError` -> `dispatchOnInit(ERROR)` runs on a BINDER thread.
  The scan listener, the probe (its Toast throws off a looper) and the service's
  `EngineInitListener` / `RestoreInitListener` all assumed main.
- **There were NO recent framework changes to adopt.** `TextToSpeech.java`,
  `TextToSpeechService.java` and `TtsEngines.java` are byte-identical in android-15.0.0_r1,
  android-16.0.0_r1 and main (diffed 2026-09-23). Gitiles history needs a login.

**Also that day:** licences are a DIALOG on About (the Activity is deleted), listing only
what the app uses -- CLD2, AndroidX/Compose, Kotlin stdlib + coroutines, Material icons --
plus the full Apache 2.0 text from `res/raw/apache_license_2_0.txt`
(apache.org, byte for byte). The proprietary sentence, the Developer line and Build number
are gone, and the copyright no longer names a person. 16 KB alignment is now stated with
`-Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384` rather than inherited from the
NDK default. The five CLD3 history sections were cut from this file.

## THE AOSP PASS: THE LOOP WAS A QUEUE, AND THE FRAMEWORK RE-BINDS BEHIND OUR BACK (owner, 2026-09-23)
*"sirf aapane auto TTS ka najriya dekha hai, baki aur bhi AOSP ke hoga ... ek bhi chij mat
chhodo ... makkhan ki tarah TTS chalna chahie."* Done by hand. The eight-agent workflow died
on the session limit, which is the case the owner asked to be handled this way. AOSP's
`TextToSpeech`, `TextToSpeechService`, `PlaybackSynthesisCallback`,
`SynthesisPlaybackQueueItem` and `BlockingAudioTrack` were read at the line. **Three defects,
all on the path that silences the phone. Everything else checked is listed at the end so it is
not redone.**

### 1. LAST SESSION'S BACKSTOP WAS DEAD, AND THE LOG ITSELF SAYS WHY
The section below claimed the 707 cycles were ONE STACK. The owner's log disproves it in
three lines:

    Set voice 3: eng_USA res = 0 android.speech.tts.TextToSpeech@d1a8f0c
     -success                         <- the LAST line of onLoadVoice
    onLoadVoice eng                   <- and only then does the next one begin

Nested calls would print every `onLoadVoice` first and every `-success` at the unwind. The
mechanism is in AOSP: the Stub's `loadVoice` **enqueues** a `LoadVoiceItem` on our
`SynthHandler` and returns. So the self-bound client's `setLanguage` queued one more
`onLoadVoice` for our own synthesis thread, every cycle, for ever. The thread-local flag was
cleared by its `finally` before the queued item ran, so the refusal could never fire.

**What DOES run inline, and is the detector now.** An in-process binder call is a direct Java
call (`Stub.asInterface` answers `queryLocalInterface`), so the parts of `setLanguage` and
`setVoice` that are not queued run on the calling thread: `isLanguageAvailable`,
`getDefaultVoiceNameFor`, the Stub `loadVoice`'s `onIsValidVoiceName`, and `getVoices`. The
log shows exactly those inside one `loadVoice`, at one timestamp. For a real engine those four
calls are answered in another process. So **one of our engine-facing overrides running while
this thread is inside `loadVoiceImpl` ⇔ the client is bound to us.** It is exact:
`onLoadLanguage` asks `onIsLanguageAvailable` BEFORE `loadVoice`, outside the flag, and grep
finds no other direct call. `calledFromOwnClient()` makes the four answer
`LANG_NOT_SUPPORTED` / `""` / `ERROR` / empty. That stops `setLanguage` **before** it queues
anything, and hands `loadVoice` the negative result its failure branch already turns into
`restoreEngine`. **No reflection anywhere in it.**

### 2. A SECOND ROUTE INTO THE SAME HOLE THAT NO LISTENER CAN SEE
`TextToSpeech.Connection.runAction`, verbatim:

    } catch (RemoteException ex) {
        if (reconnect) { disconnect(); initTts(); }
        return errorResult;

`speak`, `stop`, `setLanguage`, `setVoice` and `getVoices` all run with `reconnect = true`. So a
call that lands on an engine as its process dies re-runs `initTts()` with `useFallback = true`.
**`mInitListener` is already null** (`dispatchOnInit` clears it after the first init), so NEITHER
of our init listeners hears about it. With the engine mid-update, the client comes back bound
to the default engine, i.e. us. If the voice cache then says "Do nothing!", no `setLanguage` is
made, #1 cannot see it, and `speak` queues the chunk on OUR `SynthHandler` behind the
`onSynthesizeText` that is parked waiting for it.

**Closed at the speak site:** `speakChunk` checks `EngineFinder.boundEngineOf(tts,
wrapper.rawPkg)` before every chunk. On a mismatch it calls `restoreEngine` and ends the chunk
through `releaseWaitWithoutSpeaking`. **The empty-text flush skips such a client too**:
`speak("")` on it queues an empty utterance for us, which flushes again. `boundEngineOf` now
caches its `Field`, so a chunk costs one `Field.get`, and a blocked platform logs its stack
trace once instead of once per chunk.

**The reflection is NOT blocked today.** Read at the line: `@UnsupportedAppUsage private
volatile String mCurrentEngine`, with **no `maxTargetSdk`**. That is the unsupported list,
readable at any targetSdk.

### 3. `setLanguage` = -1 NO LONGER TEARS DOWN A LIVE ENGINE
AutoTTS's `f0` restores on any negative `setLanguage`, and so did we. AOSP gives the two
values different meanings. **-2** is `runAction`'s error result for `setLanguage`: a dead
client, or the engine refused. **-1** can only be the engine's own `isLanguageAvailable`
answer, `LANG_MISSING_DATA`, passed through unchanged; every other exit in the method is -2.
So -1 means a HEALTHY engine that has not downloaded that voice. A restore cannot fix that. It
does shut down the only client that engine has, which cuts off its other languages (Hindi,
while this was Gujarati on the same Google TTS). And **our `onStart` resets
`restoreCount`**, so AutoTTS's `k < 10` cap never runs out: it tore the engine down again on
every attempt for the life of the process. `setLanguageFailed()` now logs and keeps the engine
on -1, and restores exactly as before on -2 and on null. **DELIBERATE DEPARTURE**, one value
wide. `setVoice` is untouched: its -1 is `ERROR`, which is also the dead-client answer.

### CHECKED AGAINST AOSP AND CLEAN -- do NOT re-audit
- **The zero-sample playback path.** `callback.start()` creates a `SynthesisPlaybackQueueItem`,
  whose `run()` builds a real `AudioTrack` on the `AudioPlaybackHandler` thread. With zero bytes
  written, `waitAndRelease` stops it (`mBytesWritten < mAudioBufferSize`), `blockUntilDone`
  returns at once (`mBytesWritten <= 0`), and it is released. That is one AudioTrack
  create/release per utterance, off our thread and in parallel with the downstream audio. It is
  AutoTTS parity and adds no latency to speech.
- **`onGetDefaultVoiceNameFor` answering the bare iso3 is consistent.** `setLanguage` then
  finds `Voice("eng", Locale("eng"))` through `getVoices`, and `Locale("eng").isO3Language` is
  `eng`. The contract holds end to end.
- **`onGetLanguage`'s one-element array reaches no modern client.** Only the Stub's
  `getLanguage` returns it, and `TextToSpeech` stopped calling that at API 18. It reads
  `mParams` instead.
- **Both downstream bindings pass our importance on.** The clients use `BIND_AUTO_CREATE`,
  and the keep-alive binding uses `BIND_AUTO_CREATE | BIND_IMPORTANT`, so the freezer cannot
  take an engine while we are bound.
- **The Stub's `loadVoice` / `loadLanguage` enqueue at `QUEUE_ADD` and never run inline.**
  That is why #1 is a queue loop, and why prefetch cannot stop anything.

### WHAT CANNOT BE DONE, stated so it is not attempted
- **`TtsSpan`s are dropped** (`rawCharSeq.toString()`), exactly as AutoTTS drops them. The
  chunks are cut from the NORMALISED text (whitespace collapse, fancy-letter fold, bidi strip),
  so their offsets do not map back onto the original spans.
- **`onRangeStart` cannot be forwarded.** `rangeStart` sets a frame marker on OUR AudioTrack,
  which never plays a frame, so the marker would never fire.
- **`synthesizeToFile` still gives an empty WAV.** Proxying it means one `start()` format per
  utterance, and a multilingual utterance spans engines with different sample rates.
- **The next-chunk hop still goes through the MAIN looper.** When the settings UI is busy it
  competes, but no log has shown it and moving it is a threading change on the speaking path.
  Ask first.

## THE ENGINE POOL WAS HOLDING A CLIENT BOUND TO US, AND IT RECURSED (owner, 2026-09-22)
*"yah ek log file send kari hai ... ek phone mein problem a raha tha, matlab ki TTS ka
kuchh issue hai, chal hi nahin raha hai."* The log is the whole diagnosis and it names the
mechanism by itself.

### WHAT THE LOG SAYS, COUNTED RATHER THAN SKIMMED
`easy_voice.log`, 24,762 lines, and the timestamps span **1.644 seconds**. That is roughly
15,000 lines a second. Reduced to distinct shapes it is **707 identical cycles** of

    onLoadVoice eng -> onLoadLanguage: eng -> loadLanguage eng -> getVoice4Language eng
      -> getEngine4Language eng -> eloquencetts -> LoadVoice ... -> found!
      -> onGetVoices -> last eng eng -> Check voice 1 -> onGetVoices
      -> onIsLanguageAvailable: eng USA -> onGetDefaultVoiceNameFor eng USA -> -eng
      -> onGetVoices -> Set voice 3: eng_USA -> -success -> onLoadVoice eng -> ...

and **`onSynthesizeText` does not appear once in the entire file.** Nothing was ever spoken;
the service was spinning.

**THE LINE THAT PROVES WHOSE VOICES ANSWERED IS `last eng eng`.** That is `loadVoice`
printing `curLocale` and `curVoiceName` out of `wrapper.voiceNow()`, and a `Voice` **named
`eng` with locale `eng`** is exactly what **our own `onGetVoices`** publishes -- it builds
`Voice(names[i], Locale(names[i]), 400, 100, false, HashSet())` from iso3 codes. Eloquence
answers `eng_USA` / `Locale("en","US")`. So `wrapper.tts` was a `TextToSpeech` bound to
**com.sachinbaria.easyvoice** while `wrapper.pkg` still said `com.codefactoryglobal.eloquencetts`.

~~**It is ONE stack, 707 levels deep.**~~ **WRONG, corrected 2026-09-23 -- see the section
above this one.** The log prints `-success` (the END of `onLoadVoice`) before every next
`onLoadVoice eng`, so each cycle finishes before the next starts: it is a loop through our
own `SynthHandler` queue, and the stack-recursion backstop described below could never fire.

### THE CAUSE IS IN AOSP AND IT IS TWO LINES
Read at the line rather than recalled -- `TextToSpeech.java:761`:

    public TextToSpeech(Context context, OnInitListener listener, String engine) {
        this(context, listener, engine, null, true);     // <- useFallback = TRUE
    }

and `initTts()`:

    // Step 1: Try connecting to the engine that was requested.
    if (mRequestedEngine != null) {
        if (mEnginesHelper.isEngineInstalled(mRequestedEngine)) {
            if (connectToEngine(mRequestedEngine)) { mCurrentEngine = ...; return SUCCESS; }
            else if (!mUseFallback) { ... return ERROR; }     // <- NOT TAKEN
        } else if (!mUseFallback) { ... return ERROR; }       // <- NOT TAKEN
    }
    // Step 2: Try connecting to the user's default engine.
    final String defaultEngine = getDefaultEngine();
    if (defaultEngine != null && !defaultEngine.equals(mRequestedEngine)) {
        if (connectToEngine(defaultEngine)) { mCurrentEngine = defaultEngine; return SUCCESS; }
    }

**The only public constructor that takes an engine name sets `useFallback = true`**, so an
engine that is missing for a moment -- mid-update, or frozen by an OEM battery manager, which
is this owner's phone exactly -- does not fail. It binds **the user's default engine** and
reports **SUCCESS**. And Easy Voice IS the default engine on any phone where it is doing its
job. AOSP's own comment three lines further down says there is no way to ask:

> *"NOTE: The API currently does not allow the caller to query whether they are actually
> connected to any engine."*

### THREE CHANGES, AND THE THIRD IS A SECOND ROUTE INTO THE SAME HOLE
1. **`EngineFinder.boundEngineOf(client, expectedPkg)`** -- the `mCurrentEngine` read that
   `EngineFinder`'s scan has ALWAYS done, lifted out of its one call site into a named
   function so the service can use it too. **The scan was already rejecting a fallen-back
   client; the service's own engine pool was not.** That asymmetry is the whole defect.
2. **Both init listeners now verify it.** A client bound to something other than the engine
   asked for is shut down and the wrapper goes to `state = -1`, never 2 -- so `loadVoice*`
   (which only ever matches 2) cannot select it, and `onEngineProcessBack` can still recover
   it when the engine genuinely returns.
3. **`EngineWrapper.rawPkg`, and `restoreEngine` constructs with it.** `pkg` is AutoTTS's
   loose comparison key and strips `-` and `_`, so it is **not a package name**:
   `com.x.my_tts` normalises to `com.x.mytts`, which is not installed. `restoreEngine` handed
   that to the constructor, so for any engine with an underscore **every restore fell through
   step 1 and bound Easy Voice.** Construct with `rawPkg`, compare with `pkg`.

### ~~AND A BACKSTOP THAT CANNOT BE BLOCKED~~ -- SHIPPED DEAD, REPLACED 2026-09-23
It refused a `loadVoice` nested inside `loadVoice` on one thread. The loop never nests (see
above), so it never fired. The replacement keeps the same thread-local flag and checks it
where the self-bound client's calls DO run inline -- see the 2026-09-23 section.

**DELIBERATE DEPARTURE.** AutoTTS uses the same constructor and carries the same hazard.
This is the class the owner has overridden rule 5 for repeatedly -- the outcome is no speech
at all and only a force stop clears it -- and here it is worse than silence: the service
burns a core until it is wedged.

**WHAT TO LOOK FOR IN THE NEXT LOG:** `asked for <pkg> and got a client bound to <other>`,
`restore of <pkg> came back bound to <other>`, and (since 2026-09-23) `was called from
inside loadVoice on the same thread`, `client for <pkg> is bound to <other>` and
`not flushing <pkg>`.
Any of the three naming an engine means that engine could not be bound at that moment; the
language goes silent rather than taking the phone down with it.

## THE APP FOLLOWS THE SYSTEM AGAIN, AND PITCH BLACK IS NOW THE DARK HALF (owner, 2026-09-22)
*"system dark mode system light mode -- yah system nahin hai, kyunki abhi dark to hai hi
already. But ham jab system se light mode karte hain to app light mode mein nahin jaati hai,
to uska sab kuchh sahi tarike se complete kar do."*

**THE 2026-09-17 PITCH-BLACK REQUEST IS NOT REVERSED -- IT BECAME THE DARK HALF.** Dark mode
is byte for byte the scheme that shipped then. What was missing is that there was no light
half at all: `EasyVoiceTheme` took one `darkColorScheme` and `darkTheme` resolved to it
either way, so a phone switched to light stayed black.

**TWO SCHEMES, THE SAME SIX OVERRIDES**, which is what keeps this one decision rather than
two palettes:

    background / surface     Neutral0  #000000   <->  Neutral100 #FFFFFF
    primaryContainer         Primary40 #6750A4   <->  Primary40  #6750A4
    onPrimaryContainer       Primary100 #FFFFFF  <->  Primary100 #FFFFFF
    secondaryContainer       Primary40           <->  Primary40
    onSecondaryContainer     Primary100          <->  Primary100

**The button deliberately does NOT flip.** "Dark purple background with white text" was asked
for as *the button*, not as a dark-mode button, and `#6750A4` + `#FFFFFF` is Material's own
LIGHT baseline `primary`/`onPrimary` pair -- so keeping it in both schemes is a pairing the
library guarantees either way. Light's baseline `primaryContainer` (`#EADDFF` with `#21005D`)
would have made the button and the top app bar pale.

**THE OPTION LABELS NEEDED NO CALL-SITE CHANGE, and that is the payoff of pointing them at
`colorScheme.primary` instead of a hex.** In dark, `primary` IS `Primary80 #D0BCFF` -- the
light purple that was asked for, 12.32:1 on black. In light it is `Primary40 #6750A4` --
6.68:1 on white. The ROLE carried the intent across; a literal could not have.

| pair | dark | light | floor |
|---|---|---|---|
| body `onSurface` on the page | 14.35 | 16.10 | 4.5 |
| option label `primary` on the page | 12.32 | 6.68 | 4.5 |
| description `onSurfaceVariant` | 10.91 | 9.19 | 4.5 |
| white on the `#6750A4` button | 6.44 | 6.44 | 4.5 |
| button FILL vs the page | 3.26 | 6.68 | 3.0 |
| control outline on the page | 5.87 | 4.61 | 3.0 |

### THE SYSTEM BARS HAVE NOW FLIPPED **FOUR** TIMES -- READ THIS BEFORE A FIFTH
The correct answer is decided entirely by whether the app follows the system:

    before 2026-09-08   always dark    -> SystemBarStyle.dark(...) correct, auto() a bug
    2026-09-08          follows system -> auto() correct, dark(...) a bug
    2026-09-17          always BLACK   -> dark(...) correct again
    2026-09-22          follows system -> auto() correct again

So `EvActivity` is the **bare `enableEdgeToEdge()`** again, and that is not a shortcut: its
defaults are `auto(TRANSPARENT, TRANSPARENT)` and `auto(DefaultLightScrim, DefaultDarkScrim)`,
and `auto` picks the icon colour with `(uiMode and UI_MODE_NIGHT_MASK) == UI_MODE_NIGHT_YES`
-- **the same predicate `isSystemInDarkTheme()` reads**, so the bar icons and the page behind
them cannot disagree. Keeping `dark(...)` would have pinned LIGHT icons and put the clock,
the battery and the signal meter white-on-white on a light phone. `DefaultLightScrim` also
matters again now that the page can be pale, and stating `TRANSPARENT` by hand removed it.

**`values-night/` IS BACK**, for the third time, and for the reason it existed the first
time: with two schemes one file cannot state both, and a light phone opening on a black
rectangle is a flash. `AppTheme` is split (framework light vs dark parent, both `windowLight*`
flags true vs false); `AppTheme.NoActionBar` and `Theme.EasyVoice.Splash` stay defined **only**
in `values/`, because they resolve `@style/AppTheme` and `@color/ev_background` per
configuration -- so the night file carries one style and cannot drift.

### THE CI GATE HAD TO BE TOLD, AGAIN, AND IT IS NOW THE GUARD THAT WOULD HAVE CAUGHT THIS
`AccessibilityChecksTest.sweepSchemes()` asserted `light == dark && dark is black` for the
five days the app had one scheme. It asserts three things now: the two passes **differ**, the
dark one is **pitch black**, and the light one is **pure white**. **That last one is the bug
this session fixed** -- while the theme was hardcoded, asking for light gave black back, and
no check anywhere said so.

## `dummy_ae_*` ARE THE HOLES LEFT BY DELETED RESOURCES (owner, 2026-09-22)
*"yah faltu mein dummy vagaira pata nahin kya-kya aapane add kar diya extra"*, and when the
first answer was not good enough: *"vah aap bol rahe the vah to sirf comment hai, but vah string
mein likha hua aata hai ... yah sab chahie nahin, aisa kachra."*

**THE FIRST ANSWER WAS RIGHT THAT IT IS NOT OURS AND WRONG ABOUT WHAT IT IS, and the way it was
wrong is the part worth keeping.** It said the rows were `@id` entries whose names the shrinker
had stripped. That was inferred from two unnamed TYPE slots and never checked at the entry level.
The resource table was then decoded properly -- every type, every entry, every key resolved
against the key string pool -- and it says something different and simpler.

### THE DECODE, FROM THE SHIPPED APK'S OWN `resources.arsc`
    package 0x7f, 12 types, 198 key names, and EVERY entry in every type has a REAL name

    type  5 'id'      111 entries   111 distinct names   indices 0x00..0x6e   (no gaps)
    type  9 'string'   19 entries    19 distinct names   indices 0x00..0x60   <- 97 SLOTS, 19 USED

**The string type owns 97 index slots and only 19 of them exist.** The other 78 were REMOVED by
`isShrinkResources = true`. A resource id is `0x7f09<index>` and the surviving ones are already
compiled into the dex, so the shrinker can delete an entry but can never renumber the ones after
it. What is left is a hole.

**The viewer invents a name for a hole**, and that is the whole phenomenon: it walks 0x00..0x60,
finds no entry at 0x01, and prints `dummy_ae_1` with a value of `false`. The screenshot's numbers
-- `dummy_ae_1`, `4`..`c` (2 and 3 skipped because those two slots ARE filled), then `25`..`30`
-- are exactly the gaps in that range. The 19 that survive print their real names in the same
list: `app_name`, `tab`, `template_percent`, `m3c_dropdown_menu_*`, `state_on`, `selected`.

**PROVEN THREE WAYS THAT THE NAME IS NOT IN THE APK:** `dummy_ae` appears **zero** times in the
whole APK as UTF-8, **zero** as UTF-16LE and **zero** as UTF-16BE. (The first pass searched only
UTF-8, which would have missed a UTF-16 pool -- that is why the search was redone in every
encoding before saying it again.)

**SO THERE IS NOTHING TO DELETE.** Those rows are the ABSENCE of 78 resources. Deleting them
means putting them back: turning `isShrinkResources` off restores all 78 with real androidx names
and grows the APK. The 19 that remain are the ones the accessibility delegate speaks out of
(`tab`, `switch_role`, `state_on`/`state_off`, `selected`/`not_selected`) and are load-bearing --
that is recorded twice already, once from a shipped regression.

### THE ONE REAL PIECE OF JUNK IN THERE, MEASURED, AND IT IS THE OWNER'S CALL
Decoding the config chunks says where `resources.arsc` actually goes:

    type  9 'string'   **86 locale configs   64,000 bytes**   <- 54% of the whole table
    type 10 'style'      8 configs            2,228 bytes
    type  5 'id'         1 config             2,304 bytes
    everything else                          ~5,000 bytes
    resources.arsc total                    119,384 bytes

**Nineteen strings, carried in eighty-six languages.** That is androidx shipping "Tab", "Switch",
"On", "Off" translated for every locale it supports. `androidResources.localeFilters` is the one
legitimate lever -- verified against AGP 9.3.2's own DSL jar rather than the docs:

    public interface ApplicationAndroidResources extends AndroidResources {
        public abstract java.util.Set<java.lang.String> getLocaleFilters();
    }

so `androidResources { localeFilters += listOf("en") }`. It removes about 85/86 of that 64 KB.

**IT DOES NOT REMOVE THE `dummy_ae` ROWS** -- the holes are in the index space and have nothing
to do with locales -- and it costs something real: on a phone set to Hindi, TalkBack would
announce this app's roles and states in ENGLISH. The app's own UI is English-only, so it is
consistent, and it is still a change to what a person HEARS. **Not done; one line when asked.**

## THE CALLBACK MACHINE, READ A TO Z FROM AOSP -- AND THERE IS NO HOLE (owner, 2026-09-17)
*"on stop wala bahut sari jagahon per ... on done on event is sab chijen lagi hui hai ...
call back yah thoda ek bar research karke complete karo properly TTS ka jo properly jo
system hota hai na exactly A to Z ekadam properly research karke vah lagao."*

The owner called the mechanism **"tukke"** -- patches -- and they were right about the
shape. This is the research they asked for, done against AOSP's own source rather than
recalled, and it produced one refactor and one settled answer. **Do NOT re-derive this.**

### THE COUNT IS THE COMPLAINT, AND IT WAS NINETEEN AGAINST FOUR
This file had **19** places writing `synchronized(syncLock) { isStopped = true;
syncLock.notifyAll() }` by hand. **AutoTTS has FOUR**, and three of those are two named
functions plus the empty-text flush:

    O(cb, n)   noexc:300   "endSynthesis #n", set the flag, notify, then done() ONLY if
                           the callback has already started and has not finished
    r0(n)      noexc:2250  "unlockSynthesis #n", set the flag, notify, and touch the
                           callback NOT AT ALL
    q0(...)    noexc:2238  the empty-text flush -- sets BOTH flags

So AutoTTS funnels and we inlined. **Ten sites now go through `endSynthesis()` and
`unlockSynthesis()`, which are those two functions with AutoTTS's own names, log lines
and guard.** Nineteen becomes eight distinct sites, two of which are the helper bodies.
Zero behaviour change -- our sites already wrote the identical log lines in the identical
order; they spelled the body out instead of calling the function.

**Three did NOT move and the difference is not cosmetic.** `releaseWaitWithoutSpeaking`,
the `onDone` catch and the `onSynthesizeText` catch-all call **`startAndFinish`** --
AutoTTS's `N` -- which **STARTS** a callback that never started. `O` never starts one.
Those are the paths that exist precisely because nothing was spoken, so folding them in
would change what the framework sees. Our `onStop()` override and the empty-text flush
set BOTH flags (AutoTTS's `q0`); `onEngineProcessGone` releases on an event, not at an
exit.

### `stopImpl()` HAS TWO BRANCHES, AND THIS FILE ONLY EVER DESCRIBED THE OUTCOME
Read at the line rather than recalled:

    protected void stopImpl() {
        AbstractSynthesisCallback synthesisCallback;
        synchronized (this) { synthesisCallback = mSynthesisCallback; }
        if (synthesisCallback != null) {
            synthesisCallback.stop();
            TextToSpeechService.this.onStop();      // <- OUR override, when synthesis STARTED
        } else {
            dispatchOnStop();                        // <- the LISTENER, when it never started
        }
    }

So `stopImpl` itself dispatches **nothing** on the live branch -- the listener's `onStop`
arrives from the PLAYBACK side instead (`PlaybackSynthesisCallback.stop()` ->
`item.stop(STOPPED)` -> `SynthesisPlaybackQueueItem` -> `dispatcher.dispatchOnStop()`,
verified 2026-09-09). The conclusion this file has carried for weeks -- **onStop, and
neither onDone nor onError** -- is correct; only the mechanism was stated loosely.

**And `stopForApp` really is synchronous where it matters.** `current.stop()` runs on the
calling binder thread; only `endFlushingSpeechItems` is posted. So our `onStop()` override
runs before the next item can play, which is what the generation guard relies on.

### THE END-STATE TABLE: EVERY WAY AN UTTERANCE ENDS, AND WHAT WAKES THE PARKED THREAD
`onSynthesizeText` parks the screen reader's ONE synthesis thread. If it is not woken the
whole phone is mute until force-stop, so this table is the thing that matters most in the
project. Every row verified against AOSP this pass:

| how it ends | what AOSP does | what wakes us |
|---|---|---|
| TalkBack calls `stop()` / QUEUE_FLUSH | `stopForApp` -> `current.stop()` -> `stopImpl()` -> our `onStop()` | our override, in a **`finally`** |
| TalkBack's process dies | `CallbackMap.onCallbackDied` -> `stopForApp` -> same | same |
| our service destroyed | `SynthHandler.quit()` -> `current.stop()` -> same | same |
| flushed BEFORE becoming current | `setCurrentSpeechItem` false -> `speechItem.stop()`, `mSynthesisCallback == null` | **nothing to wake** -- `onSynthesizeText` was never entered |
| rejected by `isValid()` (>4000 chars) | `dispatchOnError(ERROR_INVALID_REQUEST)` before `play()` | same -- never entered |
| downstream engine finishes | its `onDone` | the listener, under `id == expectedId` |
| downstream engine errors | its `onError` | the listener, both overloads |
| **downstream utterance stopped by something that is not us** | its `onStop`, and **neither onDone nor onError** | **nothing** -- and see below, because the cause was ours and is fixed at the source |
| downstream engine's PROCESS dies | **no callback at all** | `onEngineProcessGone`, off our own binding |
| we never issue `speak()` | -- | `releaseWaitWithoutSpeaking`, three exits |
| anything throws | -- | the `onSynthesizeText` catch-all |

**ONE ROW WAKES NOTHING, AND THE CAUSE TURNED OUT TO BE OURS.** Everything else has a
reachable release, and the two rows where the method was never entered park nothing.

### THE onStop RELEASE SHIPPED AND WAS REVERTED -- FOR THE SECOND TIME, AND THIS IS WHY
On 2026-09-17 the listener's `onStop` was made to release the wait under
`id == expectedId`, reasoning that the generation in the id had finally made that guard
mean what it says. **The guard IS correct. The change was still wrong**, and the owner
reported it within the day: *"explore by touch karte hain vahan per ... stop ho jata hai
... vah problem fir se a gai hai."* That is the 2026-09-03 regression, reproduced from the
other end.

**THE CALLBACK IS NOT STALE, WHICH IS THE WHOLE POINT.** Our own `onStop()` override
QUEUES `wrapper.stop()` on the **one** `stopExec` thread and then releases the wait in its
`finally`. AOSP calls `stopForApp` synchronously on the binder thread, so the reader's
NEXT utterance can already be speaking by the time that queued stop runs -- and it stops
**that** one. The engine then dispatches `onStop` carrying the **new** utterance's id,
which matches its `expectedId` exactly. So the release cut off a live utterance, every
time, and explore-by-touch is a continuous stream of interrupts.

**THE ROOT CAUSE IS FIXED WHERE IT BELONGS: `EngineWrapper.stop(forGeneration)`.** A stop
order carries the generation it was issued for and the worker skips it when the generation
has moved on. **No clock** -- the generation advancing IS the event. It is correct rather
than merely convenient because the late stop is **redundant as well as harmful**: every
`speakChunk` issues `speak(..., QUEUE_FLUSH, ...)`, so the new utterance has already
flushed whatever the old one left. The two shutdown callers (`initAllEngines`,
`restoreEngine`) pass nothing and are unconditional, as they must be.

With the late stop gone, the utterance that used to park because nothing followed that
stop **is never stopped in the first place**, so the hole closes from the other side and
the listener's `onStop` is a bare log again -- AutoTTS's own shape (noexc:2770).

**THE CORNER THIS LEAVES, stated rather than hidden:** if the interrupt is followed by an
utterance that resolves NO engine (`engineIndex < 0`), the new generation never issues a
`speak`, so nothing flushes the old audio and the skipped stop is not replaced by
anything. That needs the engine pool to be in the state where nothing can speak at all,
which is already the broken case, and it is bounded by the reader's next interrupt. It is
written down so the next session recognises it rather than rediscovering it.

**THE LESSON, and it is the fourth time this exact shape has cost a build.** The note that
used to sit above that line described this mechanism in full -- "it then stops THAT
utterance" -- and warned that the fix "is the one change that has already broken this app
once". I read it, checked the id guard, found it sound, and shipped. **The id guard was
never the question.** Judge a change on the speaking path by what it does when it fires at
the moment it is DESIGNED to fire, not only by whether its guard is correct.

### THE SWIPE PATH IS ALREADY AT THE FLOOR, AND THE TWO CANDIDATES ARE BOTH PARITY
*"swipe left to right ... jo element ke upar jo focus jata hai aur bolata hai ... bilkul
jaldi ... turant hi bolate hain."* Measured and read rather than guessed. On the common
case -- a short label in the SAME language as the previous utterance -- what runs is:

    reloadLanguagesIfMissing      one lock, one boolean
    isForegroundActive()          ONE BINDER CALL              <- see below
    segmentation + detection      ~0.2 ms (harness-measured)
    onLoadLanguage -> loadVoice   the "Do nothing!" short-circuit fires; `voiceNow()` is
                                  cached since 2026-09-11, so **no binder call at all**
    tts.speak()                   one binder call -- the point of the app

So beyond the unavoidable `speak()` our overhead is **one extra binder call and about two
tenths of a millisecond.** Two things looked like fat and both were refuted at the source:

- **`isForegroundActive()` on every utterance** is a `getActiveNotifications()` binder call,
  and because the notification switch is OFF by default the `else if (!flag && active)`
  branch really does run every time. **It is exact parity**: AutoTTS's `onSynthesizeText`
  carries the identical two-branch shape at **noexc:1548-1551**, calling its own `a0()`.
- **log strings are built even when logging is off**, because `debug(tag, msg)` takes an
  already-built String and the `if (!loggingEnabled) return` is inside `writeLine`. **Also
  parity** -- AutoTTS builds a `StringBuilder` at each call site the same way, and it emits
  the same lines, including the `"engine: "` line whose value comes from a real `Q(lang)`
  call (noexc:1940-45).

**Both are therefore the OWNER'S CALL, not ours**, and neither can be changed under rule 5
without them saying so. The honest split to give them: our side is at the floor; what they
hear is the downstream engine's own time-to-first-audio plus the second `TextToSpeech` hop,
which is what this app IS.

## EVERY ANDROID FROM 24 TO 37, AUDITED FROM GOOGLE'S OWN PAGES (owner, 2026-09-17)
*"har har ek version ke liye ... jitne bhi Android version support karta hai ... sab kuchh
acche se research karke completely is app ko complete karo ... source se verify karke."*

`minSdk 24` and `targetSdk 37`, so the app has to work on **fourteen API levels**, and because
targetSdk is 37 **every "apps targeting API N" change for N <= 37 applies cumulatively**. The
earlier pass audited Android 17 only; this one closes 15 and 16, re-verifies the minSdk end, and
writes the result down so it is not researched a fourth time.

### THE minSdk END: ALL TEN GUARDS RE-READ, ALL CORRECT
`tools/check/minsdk-api.sh` compiles the app against **API 24's own android.jar** and reports
every symbol above it; `minsdk-allowlist.txt` is the record that a person reviewed each one.
All ten were read at the line again:

    PackageInfoFlags        x2   API 33   both behind if (SDK_INT >= 33)
    longVersionCode              API 28   versionCode()'s branch
    POST_NOTIFICATIONS      x2   API 33   hasNotificationPermission(), and MainActivity's request
    FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK  API 29  used only at SDK_INT >= 34
    NotificationChannel     x2   API 26   createNotificationChannel() returns below 26
    AudioFocusRequest            API 26   requestAudioFocus26(), its own method
    abandonAudioFocusRequest     API 26   abandonAudioFocus26(), its own method

The whole app contains exactly **four** guard levels -- 26, 28, 33, 34 -- and nothing else above
24 is touched. The API-26 and API-33 calls each live in **their own method**, which is the shape
that keeps the verifier from ever having to resolve the class on an older device.

### ANDROID 15 (API 35) -- TWO REAL ONES, AND ONE NEAR MISS WORTH THE NAME
| change | verdict |
|---|---|
| **Audio focus request restrictions** | **APPLIES.** See the correction above -- this, not Android 17, is where it starts. |
| **SequencedCollection: `List.removeFirst()`/`removeLast()`** | **THE NEAR MISS.** Compiled against `compileSdk 35+` these bind to the Java interface methods, which **do not exist below API 35**, so they are a hard `NoSuchMethodError` on **Android 14 and every version below it** -- which is most phones. We are `compileSdk 37`, `minSdk 24`, and the service pops a queue every chunk. **Swept: zero uses of `removeFirst`, `removeLast`, `first()` or `last()` anywhere.** `chunkQueue` uses `removeAt(0)` and `firstOrNull()`, which are API 1 and a Kotlin inline extension. Clean **by luck rather than by design, so do not "tidy" `removeAt(0)` into `removeFirst()`.** |
| Edge-to-edge enforced, status/navigation bar colours disabled | already handled: `enableEdgeToEdge()` in EvActivity, `safeDrawing` padding in EasyVoiceTheme. `styles.xml` still sets the two bar colours and that is CORRECT -- they are ignored at 35+ and still do their job on 24-34. |
| `Configuration.screenWidthDp` now includes system bars | **no read of it anywhere** -- the View-era `applyResponsiveWidth` went with the Compose migration; sizing is `currentWindowAdaptiveInfoV2()`. |
| `elegantTextHeight` defaults true; TextView width/line-height changes | TextView only. The app has **no View at all** (INVARIANTS #26). |
| dataSync / mediaProcessing 6-hour FGS timeout | our type is `mediaPlayback`, which is not timed out. |
| BOOT_COMPLETED receivers barred from starting mediaPlayback FGS | **the app declares no BroadcastReceiver.** |
| PendingIntent background-activity blocking, task-finish, arbitrary launches | **no PendingIntent anywhere**, and the notification sets no contentIntent. |
| TLS 1.0/1.1, DND, String.format validation, Random.ints, Arrays.asList | no network, no DND, no `String.format`, no `Random`, no `Arrays.asList` on this path. |
| Locale `iw`/`ji`/`in` no longer auto-converted | `IsoCodes` carries the three deprecated pairs EXPLICITLY (`iw`->heb, `id`->ind, `yi`->yid) rather than relying on the platform's conversion, so the behaviour is ours on every version. That was AutoTTS parity; it turns out to be version-proofing as well. |

### ANDROID 16 (API 36) -- ONE NEW THING, AND IT IS THE NATIVE LIBRARY
| change | verdict |
|---|---|
| **16 KB page size compatibility mode** | **MEASURED ON THE REAL APK AND IT PASSES** -- see the section below. |
| **Predictive back: `onBackPressed` no longer called** | **swept: nothing in the app intercepts back.** No `onBackPressed`, no `OnBackPressedCallback`, no `KEYCODE_BACK`; the single `BackHandler` hit is a COMMENT describing what ExposedDropdownMenu does internally. `enableOnBackInvokedCallback="true"` is declared. |
| **`announceForAccessibility` deprecated** | the app banned it in 2026-08-13 and **`invariants.sh` #5 fails the build on it** -- including, as this session found, on the word appearing in a comment. Ahead of the platform by a year. |
| Edge-to-edge opt-out removed; large-screen orientation/resizability ignored | nothing to opt out of: no `screenOrientation`, no `resizeableActivity`, no aspect-ratio attrs. |
| `elegantTextHeight` disabled -- taller Arabic/Tamil/Myanmar/Telugu text | the app draws language names in **137 scripts**, so this is the app's real exposure. Swept for fixed heights that could clip: the ONLY `.height()` in the tree is a 12dp `Spacer` with no text in it. Every text container is intrinsic or `heightIn`. |
| **ART internal changes -- non-SDK interfaces may break** | the app's ONE reflection is `TextToSpeech.mCurrentEngine` in EngineFinder. It is read, never written, inside `try/catch (Exception)` whose fallback is `expectedPkg` -- the value it would have got anyway. A non-SDK block throws `NoSuchFieldException`, which is an Exception, so it degrades rather than crashing. |
| JobScheduler quotas, abandoned jobs | **no JobScheduler, no WorkManager, no jobs.** |
| Ordered broadcast priority now per-process | no receivers. |
| Themed app icons | `ic_launcher_monochrome.xml` already ships. |
| Intent redirection, Bluetooth, CompanionDeviceManager, MediaStore | none of those surfaces exists here. |

### ANDROID 26 TO 34 -- ALREADY CLOSED, WITH WHERE
Not re-researched because each was closed against a source when it was found, and the record is
in this file: **API 26** background limits and notification channels (the API-26 crash pair found
by compiling against API 24's jar, 2026-09-10); **API 28** `FOREGROUND_SERVICE` permission,
declared; **API 30** package visibility -- the `<queries>` block declares all four TTS intents
(`TTS_SERVICE`, `INSTALL_TTS_DATA`, `CHECK_TTS_DATA`, `GET_SAMPLE_TEXT`) **plus**
`QUERY_ALL_PACKAGES`, so engine discovery cannot be blinded by it; **API 31** foreground-service
background-start refusal, caught and logged; **API 33** `POST_NOTIFICATIONS`, requested when the
switch is turned on; **API 34** mandatory `foregroundServiceType`, declared `mediaPlayback` with
its matching permission and passed to `startForeground`.

### THE LAST OPEN ITEM IS CLOSED: 16 KB ALIGNMENT, MEASURED ON THE SHIPPED APK
It was written up as "only the built APK can prove it" and then the repo went public, which made
the release asset fetchable where it had always been 403 through the egress proxy. So it was
measured rather than left open -- `EasyVoice-889-arm64-v8a.apk` downloaded, the `.so` extracted,
and every PT_LOAD program header's `p_align` read straight out of the ELF:

    arm64-v8a/libeasyvoice_core.so        p_align 16384 (16 KB)   OK
    arm64-v8a/libandroidx.graphics.path.so p_align 16384 (16 KB)  OK

**So the app loads natively on a 16 KB-page device** -- no compatibility mode, no system dialog
at the owner. NDK r30's default did it; now it is proven instead of assumed.

**`tools/check/native-pagesize.sh` makes it permanent.** It is NOT in `check-all.sh`, because it
needs a built APK and there is no NDK in the dev container; run it against a release asset. It
was negative-tested the way everything here has to be -- a copy of the library with its PT_LOAD
`p_align` patched down to 4 KB was planted in the APK, and the check reported it and exited 1.

**AND THE FIRST DRAFT OF THAT CHECK WAS WRONG, which is the part worth keeping.** It required
16 KB of EVERY library and so reported `armeabi-v7a/libeasyvoice_core.so` (4 KB) as a defect.
It is not one. Google's own page is explicit -- apps "must support 16 KB memory page sizes on
**64-bit devices**", and its own verification step says *"if any **arm64-v8a or x86_64** shared
libraries are UNALIGNED, you'll need to update the packaging for those libraries"*
(developer.android.com/guide/practices/page-sizes). 16 KB pages exist only on 64-bit devices, so
a 32-bit library can never be loaded on one. The check reports a 32-bit ELF as **n/a** now and
never fails on it. **A real measurement found the checker's bug, not the app's** -- which is the
same lesson as the `dash -n` workflow check that passed the very bug it was written for.

## ANDROID 17 AUDITED AT THE SOURCE, ITEM BY ITEM (owner, 2026-09-17)
*"Android 17 ka pura support dena hai ... har device ke liye acche se compatible honi chahie ...
sab kuchh acche se research karke completely is app ko complete karo."*

`targetSdk` is **37 = Android 17**, so BOTH of Google's pages were read rather than recalled --
`behavior-changes-17` (targeting) and `behavior-changes-all` (every app, whatever it targets) --
and every entry on them was checked against this app. **The result is that the app is already
compatible, and exactly ONE change touches it.** Written down item by item so this is not
re-researched from scratch.

### THE ONE THAT TOUCHES US: AUDIO FOCUS -- AND IT STARTS AT ANDROID 15, NOT 17
**CORRECTED 2026-09-17, the same day it was first written wrong.** The note below said this
arrived with Android 17. It did not. **Android 15 (API 35) "Audio focus request restrictions"**
already says an app *"must be top app or running a foreground service to request audio focus"*
and otherwise gets `AUDIOFOCUS_REQUEST_FAILED`. Android 17 HARDENS the same rule for every app
whatever it targets. So this has been in force on the owner's phone **since Android 15**, which
is the difference between "a change that is coming" and "a change that is already happening".

### BACKGROUND AUDIO HARDENING (applies to ALL apps)
> *"Audio framework enforces restrictions on background audio interactions (playback, audio
> focus, volume APIs); calls fail silently or return `AUDIOFOCUS_REQUEST_FAILED` when app is
> not in valid lifecycle."*

`requestAudioFocus()` runs from **`onCreate`**, which fires when the system BINDS the engine --
in the background by definition -- so on Android 17 a denial here is **expected rather than
exceptional**.

**AND IT IS HARMLESS, which is worth stating because it looks alarming in a log.** Easy Voice
never produces a sample: it hands text to another engine and THAT engine holds the focus for
the audio it plays. The request is AutoTTS's `l0()` carried over, not something the speech
depends on. The targeting page adds that an app needs *"a foreground service with while-in-use
capabilities"* to interact with audio in the background -- `mediaPlayback` IS such a type, and
it is the service the notification switch starts, which is the same lever as everywhere else in
this file.

**What changed in the code is the LOG ONLY**: the raw result code sits beside the boolean now,
because GRANTED is 1, **FAILED is 0 and DELAYED is 2** and a boolean cannot tell the last two
apart -- which is the exact distinction between "Android 17 refused it" and "the system
deferred it".

### EVERY OTHER ENTRY, AND WHY IT DOES NOT APPLY -- do NOT re-audit these
| change | verdict |
|---|---|
| Memory limit on RemoteViews Bitmaps/Icons | `buildNotification()` is `setContentTitle` + `setSmallIcon` + `setOngoing`. **No bitmap, no RemoteViews.** |
| App memory limits (`MemoryLimiter:AnonSwap`) | the 6.4 MB per ABI is CLD2's `.rodata`, file-backed from the APK rather than anonymous. |
| Lock-free `MessageQueue` -- breaks reflection on its privates | the app's ONLY reflection is `TextToSpeech.mCurrentEngine`, an instance field, read not written. |
| Static final fields unmodifiable by reflection | already checked when targetSdk moved to 37; same single reflection. |
| Safer Native DCL -- `System.load()` must be read-only | we use `System.loadLibrary()`, which loads from the APK's own read-only lib dir. |
| BAL restrictions extended to `IntentSender` | **there is no PendingIntent anywhere in the app**, and the foreground notification sets no `contentIntent`. |
| Large screens: orientation/resizability opt-out REMOVED | the manifest never declared `screenOrientation` or `resizeableActivity`, so there was no opt-out to lose. |
| `ACCESS_LOCAL_NETWORK`, ECH, CT, cleartext deprecation | the app makes **no network call at all**. |
| Restrict implicit URI grants (warning now, enforced in Android **18**) | **already future-proof.** Share logs goes through `ShareCompat.IntentBuilder`, which sets the ClipData and adds `FLAG_GRANT_READ_URI_PERMISSION` explicitly rather than relying on the implicit grant -- which is precisely what that change removes. This is the second time that choice has paid for itself. |
| IME visibility not restored after rotation | the only text input is the Languages search field; nothing restores its keyboard today. |
| Password hiding, SMS OTP, CP2/Contacts, keystore limits, cross-profile loopback, Bluetooth RFCOMM/re-pairing, touchpad pointer capture, `setContentCaptureEnabled` | none of these surfaces exists in this app. |
| Accessibility: complex IME physical-keyboard typing (CJKV) | **additive API for accessibility SERVICES and IMEs.** Easy Voice is a TTS ENGINE; it is not affected, and there is nothing to adopt. |

### WHAT THIS DOES *NOT* SETTLE, STATED PLAINLY
The owner's report is that speech stops until battery optimization is turned off, and **Android
17 did not turn out to be the explanation.** Background audio hardening is real and is on the
page, but it hits a focus request this app does not need.

So the standing answer is unchanged and it is the one in the foreground-service note above:
**"Show persistent notification" is OFF by default and it is what starts the foreground service
at all** -- and a foreground service is the app's only defence against Doze, the app-standby
buckets and the cached-app freezer, which is exactly what a battery-optimization exemption
turns off. The two silent failures in `startForegroundIfPossible` are logged now, and the raw
audio-focus code is logged now. **The next log the owner sends is what decides it** -- read it
for `foreground service started`, `foreground service refused`, `notification permission is not
granted`, and the focus code -- rather than guessing at a platform change that the source says
is not the cause.

## ONE FOCUS STOP PER SETTING, STANDARD BUTTONS, AND AN ENGINE THAT CAN GO AWAY (owner, 2026-09-17)

### THE REVIEW CAUGHT A HIGH-SEVERITY BUG I HAD JUST WRITTEN -- READ THIS ONE FIRST
The overflow menu shipped behind `if (!compactHeight) TopAppBar(...)`, and that gate had been
correct right up until the bar gained actions. `evIsCompactHeight()` is a window under 480dp,
which is **an ordinary phone in LANDSCAPE and either half of a portrait split-screen** -- so on
a rotated phone the bar was not composed, and with it went the app's **only** route to About
and to the system TTS settings. No gesture, no swipe, no focus traversal; nothing on screen to
say they existed. The build number and the version -- the two facts the owner is asked for when
reporting a bug -- were unreachable.

**`AccessibilityChecksTest` could not have caught it**: the emulator runs portrait, so
`compactHeight` is false under every test. The bar is composed unconditionally now. Google's
"decide whether to show the top app bar based on window size class" still holds for a bar that
is only a title; it does not hold for one that is a destination.

**THE METHOD LESSON, and it is the fourth time this shape has appeared here:** the change was
correct about the mechanism and wrong about the consequence in a window shape nothing tests.
An adversarial review found it in one pass. **Run one before shipping a change that moves where
a control lives.**

### THE DESCRIPTION IS PART OF THE SWITCH'S NAME NOW, WHICH REVERSES A DEVICE TEST
*"TalkBack ka ek extra focus jata hai description ke liye ... uske sath hi vah description join
kar do taki mujhe alag se description ke liye swipe na karna pade."*

One focus stop per setting instead of two. `SettingSwitch` takes a `description`, appends it to
the accessible name inside `evControl`, and the visible paragraph is silenced with
`SettingDescription(text, spoken = false)` -- drawn, and out of the accessibility tree.

**`clearAndSetSemantics`, not `hideFromAccessibility()`**, on that API's own advice: its KDoc
says to use clearAndSetSemantics for content redundant with its parent and reserves
hideFromAccessibility for content that is OCCLUDED.

**ListItem's `supportingContent` STILL cannot be used**, which is why the folding happens in
the NAME rather than in the row: `evControl` is `clearAndSetSemantics`, and clearing a node
drops its whole subtree, so a description inside the row is visible and completely inaudible --
the mechanism that made the Configuration menu unreachable in build 832.

**THIS REVERSES A REJECTION THE OWNER MADE ON A DEVICE.** In the View era the same folding was
tried and rejected, because TalkBack then read the whole paragraph before you could act. The
complaint now is the opposite one, and the owner asked for it directly. **The revert is two
arguments**: stop passing `description` to `SettingSwitch`, drop `spoken = false`.

`spoken` defaults to **true** and that matters -- About and the Licenses screen use
`SettingDescription` for text nothing else says, and silencing those would delete the version,
the developer and the whole Apache notice for the one person this app is built for.

### THE BUTTONS ARE STANDARD SIZE
*"jo bhi bade-bade buttons hain ... vah buttons bilkul standard kar do."* `ActionButton` and
the Voice screen's Test were `fillMaxWidth()`, so they stretched edge to edge and read as slabs.
Material sizes a Button from its own content and padding, which is what standard means, and a
wrap-content button is also the shape the 48dp minimum is specified against. **Nothing
accessible moved** -- name, role, click action and minimum target all come from `EvButton`.

**The `weight(1f)` PAIRS are deliberately left**: Share logs / Clear logs, Select all / Clear
all, Previous / Next language. They are half-width rather than full, the side-by-side row is a
shape the owner asked for by name on 2026-09-03, and they are not what "bade-bade" describes.
Say the word if they should be wrap-content too.

### AN ENGINE THAT IS NO LONGER THERE NOW FALLS BACK, AND IT IS A DEPARTURE
*"maan lijiye koi TTS band ho gaya jo humne configure kar rakha hai ... us language ke liye koi
dusra TTS system mein available ho to vah set ho jaye automatically."*

**What used to happen is total, not partial.** A `LangStore` entry keeps the package it was
configured with. If that engine is uninstalled, mid-update, has lost its voice data or failed
to initialise, `engineFor` still answers it, `loadVoice` finds no wrapper at `state == 2`,
`engineIndex` goes to -1 and the utterance ends through `releaseWaitWithoutSpeaking`. **That
language is silent for the life of the process** even when another installed engine speaks it.

**AutoTTS does not do this** -- its `d0` falls back only when the engine string is EMPTY, never
when it names something absent -- so it is a **DELIBERATE DEPARTURE**, asked for by name, in
the class the owner has overridden rule 5 for repeatedly: the outcome is no speech at all and
only a force stop clears it.

    engineIsLive(pkg)             a walk of the engine pool, same "-"/"_" normalisation
                                  loadVoice uses -- comparing a RAW name against a wrapper's
                                  is the exact defect that broke onEngineProcessGone
    findLiveEngineForLocale(loc)  findEngineForLocale's precedence (exact -> language+country
                                  -> language) over LIVE engines only

**Why it is safe:** on the ordinary path the configured engine is live, `engineIsLive` answers
true and **nothing else runs**. The search happens only in the case that is already broken.

`findLiveEngineForLocale` is a SEPARATE function rather than a flag on `findEngineForLocale`,
because that one is a byte-for-byte port of `o0` and must stay one. Two deliberate differences:
one pass keeping the best match instead of three, and an unparseable row is **skipped** where
`o0` abandons the whole search on it.

**WHAT THIS DOES NOT DO, stated rather than implied:** it repairs the SPEAKING path, not the
stored configuration. The Configuration screen still shows what was configured, and a scan is
still what rewrites `LangStore`. If the owner wants the entry itself re-pointed and persisted,
that is a storage change on top of this one -- say the word.

### THE FOREGROUND SERVICE: TWO SILENT FAILURES, NOW LOGGED -- AND THE LEVER IS THE OWNER'S
*"jab maine battery optimization ko off karke dekha to acche se chal raha tha ... mujhe lag raha
hai ki yah foreground ki hi koi problem hai."*

**The instinct is sound and the mechanism lines up.** Turning battery optimization off exempts a
process from Doze, App Standby buckets and the cached-app freezer, and a foreground service is
the app's only other defence against exactly those. So both point at the same place.

**`startForegroundIfPossible` had TWO exits that said nothing**, and either one reproduces the
report on its own:
1. `if (!hasNotificationPermission()) return` -- on Android 13+ the switch is turned ON,
   POST_NOTIFICATIONS is not granted, and the whole feature does nothing, with no line anywhere.
2. `catch { error(ex.message ?: "") }` -- a null message logged an **empty string**. A TTS engine
   is NOT on Android 12's exemption list for starting a foreground service from the background,
   so `ForegroundServiceStartNotAllowedException` is a real outcome and it was arriving as a
   blank line.

Both are logged now, success included, **with no behaviour change** -- every branch does what it
did. The next log the owner sends states which of the three happened.

**WHAT WAS DELIBERATELY NOT DONE, and it needs the owner:** "Show persistent notification" is
**OFF by default**, because AutoTTS's is, and it is the switch that starts the foreground
service at all. Defaulting it ON is very likely the actual fix for this report -- and it puts a
permanent notification on the owner's phone and needs POST_NOTIFICATIONS, so it is a product
decision rather than a bug fix. **Do not flip it without being asked.**

**AND NOTHING HERE WAS GUESSED ABOUT ANDROID 17.** `targetSdk` is 37 and rule 6 forbids
inventing behaviour: the API-35 foreground-service timeout covers `dataSync` and
`mediaProcessing` and not our `mediaPlayback`, which is the last change that can be stated from
a source. If the log shows the service starting and speech still stopping, that is the next
thing to research -- with the log in hand rather than from theory.

## THE TWO BUTTONS THAT NAVIGATE MOVED TO AN OVERFLOW MENU (owner, 2026-09-17)
*"Add a 'More Options' menu at the top right, placing the 'Text to Speech Settings' and
'About' buttons inside it. On the Advanced screen, completely remove the Import/Export
settings along with their descriptions, provide a unified description for 'Smart Number
Reading', and conditionally display the 'Group Size' combo box only when toggled ON. Style
the 'Easy Voice' title with large font, bold weight, and the light purple accent color with
no background bar. In the 'About' screen, vertically stack the app name, version, build
number, developer name, and copyright, followed by a dedicated 'View Licenses' button that
displays all open-source license information."*

All six, and **the line running through them is the same one**: the Advanced tab had become
a column with two things in it that were not settings at all, and the About screen had one
thing in it that was five paragraphs long. Each has moved to where it belongs.

### THE MENU IS THE CONFIGURATION ROW'S OWN SHAPE, COPIED RATHER THAN REINVENTED
`Box` -> `IconButton` -> `DropdownMenu` -> two `DropdownMenuItem`s, which is what
`ConfigurationScreen` has drawn since 2026-09-04, so the two menus in the app behave
identically and one set of decisions covers both:
- **the IconButton takes a plain `semantics {}` block, NOT `evControl`**, and that is the
  documented distinction rather than a shortcut: its `Icon(contentDescription = null)` adds
  no semantics modifier at all, so the button has **no semantics children**, the delegate's
  `replacedChildren.isEmpty()` gate passes by itself and `android.widget.Button` already
  lands on the focused node. Clearing it would gain nothing;
- **each ITEM takes `evControl(name, action = ...)`**, because a `DropdownMenuItem` has a
  text child and therefore fails that gate;
- **no `listItem` on either**, for the reason written out at the other menu: nothing here
  publishes a `CollectionInfo`, and `setCollectionItemInfo` writes the developer property
  with no cross-check, so half a declaration hands a reader a position out of a collection
  whose size it was never told;
- **`onClick` and `evControl`'s `action` are the same lambda and it fires ONCE either way.**
  `clearAndSetSemantics` resets the configuration, so the item's own semantics `OnClick` is
  replaced by ours and a screen reader's ACTION_CLICK runs it once; a finger goes through
  the untouched `clickable` pointer input and runs it once. They are different routes to one
  call, never two.

**`mainScreenMoreOptionsMenuOpen` is the test**, and it exists for more than coverage: a
`DropdownMenu` is a Popup drawing on **`surfaceContainer`**, so its two items are the only
text in `MainScreen` measured against something other than the page. The click also proves
the button is reachable **by its name in the MERGED tree**, which is the exact assertion
that caught `evControl` wrapping an interactive child in build 832.

### THE TITLE IS THE ACCENT NOW, AND IT IS THE MORE LEGIBLE OF THE TWO
    was    titleLarge 22sp Normal, white-on-#6750A4 inside a filled bar      6.44:1
    is     headlineSmall 24sp BOLD, primary #D0BCFF, containerColor Transparent  12.32:1

So "quieter" and "more readable" are the same change here -- the fill was what held the
ratio down. `Color.Transparent` rather than the background colour, so the bar cannot
disagree with whatever is painted behind it if the scheme ever moves, and the title states
its own colour on the `Text` so `titleContentColor` is not set as well: one place decides it.

### THE ADVANCED SCREEN LOST WHAT WAS NEVER A SETTING
- **About and TTS Settings** are gone from it. Both NAVIGATE, which is what an overflow menu
  is for; and reaching either used to mean swiping to the third tab and past its whole
  column. From the bar they are two stops from anywhere in the app.
- **Import/Export is gone entirely**, buttons and paragraph, and the `launchImportPicker`
  parameter went with it through `AdvancedScreen` and `MainScreen`. **What is now
  UNREACHABLE and was deliberately LEFT**: the picker launcher and
  `handleImportedSettingsFile` in `MainActivity`, the `RequiredEnginesDialog` they raise,
  and `SharedPrefsManager`'s `exportSettingsFile` / `importSettingsXml` / `settingsXmlFile`.
  The storage half is AutoTTS-mirrored code that **rule 5 governs**, and the dialog carries
  its own accessibility test. **Say the word and they go too** -- it is a bigger, riskier
  deletion than this request needed. Three drawables that really were orphaned by it
  (`ic_file_download`, `ic_file_upload`, `ic_record_voice`) ARE deleted.
- **Smart number reading has ONE description now.** There were two -- one under the switch,
  one under the dropdown -- and with the dropdown drawn only while the switch is ON, the
  second would appear and disappear with it, so what the group sizes mean would only ever be
  readable **after** you had already turned the feature on. Said once under the switch, it is
  there either way.

### THE GROUP SIZE BOX IS HIDDEN RATHER THAN DISABLED, AND THAT COSTS SOMETHING
`if (smartNumber) { LabeledDropdown(...) }` replaces `enabled = smartNumber`. **AutoTTS
disables it** -- `c3.k` calls `D0.setEnabled(e0)` at build time and again from the switch's
own listener -- so this is a **UI departure under the carve-out**, not a parity break; the
int it writes and when it is persisted are untouched.

**What it costs a screen reader, stated rather than skipped:** a control that is not drawn
cannot be reached to be told it is unavailable, where `disabled` at least announced itself
as a disabled control. The switch that brings it back is the row immediately above it, and
`smartNumber` is ordinary state so flipping it simply recomposes -- **nothing is announced
by hand, and nothing may be**: INVARIANTS #5 bans the deprecated announcement API, and the
check enforcing it greps for the NAME, so it cannot even appear in a comment. (It fired on
exactly that while this was being written.)

### THE LICENCES ARE A SCREEN, AND THAT IS WHY IT IS AN ACTIVITY
`LicensesActivity` / `LicensesScreen`, `android:label="Open source licenses"`, holding the
block cut out of `AboutScreen` **verbatim** -- the heading, the proprietary-software
sentence, the CLD2 entry, the AOSP entry and the two Apache paragraphs. The notice the app
carries is byte for byte what it carried before.

**An Activity rather than an expanding section, for the reason every other screen here is
one:** a screen reader speaks a window's title when the window appears, so "Open source
licenses" is announced on entry and the system back gesture leaves. An in-place disclosure
announces nothing at all.

**No obligation moves.** Apache 2.0 section 4(a) asks that recipients receive the licence and
4(d) that a `NOTICE` be reproduced **if one exists** -- CLD2 has none (HTTP 404) -- and every
word is still in the app, one tap away, with the licence's own URL written into its text.

**On About itself only the ORDER changed besides:** Version now precedes Build number, which
is the owner's own sequence, so the block reads from what the app IS down to who owns it.

## THE APP IS PITCH BLACK AND PURPLE NOW, AND IT FOLLOWS NOTHING (owner, 2026-09-17)
*"Set a pure, pitch-black background across all screens. Remove background bars for all
section headers, and use a small, regular-weight light purple font for option labels. For
buttons, use a dark purple background with white text. In the Advanced screen, remove all
section headers, and integrate descriptions directly with each option, excluding descriptions
from the 'About' and 'Text-to-Speech Settings' buttons."*

**THIS REVERSES "THE THEME IS MATERIAL 3's OWN AND IT FOLLOWS THE SYSTEM" (2026-09-08).**
That section is still an accurate record of what was measured; its *conclusion* is superseded.
A light purple label is a light purple label on black and nothing at all on white, so the
request only means one thing if there is **one** scheme. The app is black in every system
mode, and the two window themes and the bar-icon style go back with it.

### THE OWNER ASKED FOR THE LIBRARY TO BE SEARCHED FIRST, AND IT WAS -- IN THE JAR
*"pahle to library aur open source se hi hamen pata karna chahie taki chijen hamen already
mil jaye."* The pinned artifact itself was interrogated rather than the docs, which is the
strongest possible source for the version this build actually ships:

    unzip -l material3-android-1.4.0.jar | grep -iE "amoled|contrast|subheader"
        -> NOTHING, across all 1,367 classes

| asked for | already in the library? |
|---|---|
| pitch-black scheme | **no AMOLED/true-black factory, no contrast API** in 1.4.0. `darkColorScheme(background = ...)` is the hook, and `#000000` is `PaletteTokens.Neutral0` -- a Material TOKEN, not an invented hex |
| section header with no bar | **no list-subheader composable exists.** M3 the *spec* has one; M3 *Compose* 1.4.0 does not. Our own `SectionHeader` stays, and was already barless since 2026-09-16 |
| light purple option labels | **already `colorScheme.primary`** -- the dark scheme's primary IS `PaletteTokens.Primary80` `#D0BCFF`. Nothing to override; the labels are simply pointed at it, through `ListItemDefaults.colors(headlineColor = ...)` |
| dark purple button, white text | **`ButtonDefaults.buttonColors`**, fed from `primaryContainer`/`onPrimaryContainer` |
| a settings-screen library | **none from Google.** `androidx.preference` is 1.2.1 and View-only -- checked in Google Maven's own `group-index.xml` -- and adopting it would break `invariants.sh` **#26**, which fails the build on any `android.view.*` |

`material3` **1.4.0 is still the latest stable** (1.5.0 is at alpha28), so there was nothing to
upgrade to either.

### THE PALETTE IS SIX ROLES, AND EVERY VALUE IS A MATERIAL TONE READ OUT OF BYTECODE
`PaletteTokens` builds each tone with `Color(r, g, b)`, so `javap -c` over the pinned jar
gives the exact values instead of a recalled hex:

    background, surface          = Neutral0   #000000
    primaryContainer             = Primary40  #6750A4   <- the dark purple
    onPrimaryContainer           = Primary100 #FFFFFF
    secondaryContainer           = Primary40            <- the selected filter chip
    onSecondaryContainer         = Primary100

**`primary` is NOT overridden** -- it is already `#D0BCFF`. And **`#6750A4` + `#FFFFFF` is
Material's own `primary`/`onPrimary` pair out of the LIGHT baseline scheme**, so the button
pairing is one the library ships and guarantees rather than two hexes chosen to look nice.

| pair | ratio | floor |
|---|---|---|
| body text `#E6E0E9` on black | **16.20** | 4.5 |
| option label `#D0BCFF` on black | **12.32** | 4.5 |
| description / header `#CAC4D0` on black | **12.32** | 4.5 |
| filled button + app bar, white on `#6750A4` | **6.44** | 4.5 |
| button FILL `#6750A4` vs the page | **3.26** | 3.0 |
| control outline `#938F99` on black | **6.63** | 3.0 |

A pure black page is the easiest background in the palette to sit on, so this **improves**
nearly every ratio the 2026-09-08 table recorded. The two still under 3.0 are the menu fill
(1.29) and the divider (2.25) -- decoration, no ATF check exists for a fill against the page,
and the menu is actually better separated than it was on `#141218` (about 1.09).

**THE ONE THING THIS RULES OUT, and it is why `primary` stayed light.** Setting
`primary = #6750A4` so Material's `Button` defaults to it would also repaint the **outlined**
button's label, which is `primary` too -- `#6750A4` on black is **3.26:1**, fine for a fill and
a **failure** for text, and ATF's `TextContrastCheck` fails the build on it. The filled button
states its own colours instead.

### THE DESCRIPTIONS COULD NOT USE THE LIBRARY'S OWN SLOT, AND THAT MATTERS
Material's answer to "integrate the description with the option" is `ListItem`'s
**`supportingContent`**, and it is the right call everywhere except here. `evControl` is
`clearAndSetSemantics`, and **clearing a node drops its WHOLE SUBTREE** from the accessibility
tree -- the same mechanism that made the Configuration row's three-dot menu unreachable in
build 832. A description inside the row would be **visible and completely inaudible**: gone
for the one person this app is built for.

So the binding is **spacing**, expressed once as `SettingOption(label, description, ...)` --
row, description, 16dp gap -- instead of a number repeated at thirteen call sites.
`SettingDescription` itself is **unchanged**, because the About screen runs four of them in a
row as Build number / Version / Developer / Copyright and widening that gap would have spread
those facts out. The one paragraph that *introduces* two switches rather than describing one
(the Oppo/OnePlus/Realme line) stays a bare `SettingDescription` with an `OptionGap()` above
it, since "Advanced Synthesis Options" is gone and it is now the only thing saying why those
two switches exist.

### WHAT THE HEADER REMOVAL COSTS, STATED RATHER THAN BURIED
The Advanced screen had **eight** heading stops and now has none. Heading navigation is how a
TalkBack user jumps a long list instead of swiping through every control, so this is a real
loss on the app's longest screen. **ATF has no check for a screen without headings**, so the
CI gate will not notice it either way -- it is the owner's call and it was asked for by name.
Reverting is putting the eight `SectionHeader` calls back. **Every other screen keeps its
headings**; only this one was named.

### THE SYSTEM BARS HAVE NOW FLIPPED TWICE -- READ THIS BEFORE FLIPPING THEM AGAIN
The correct answer is decided entirely by whether the app follows the system:

    before 2026-09-08   always dark    -> SystemBarStyle.dark(...) correct, auto() a bug
    2026-09-08          follows system -> auto() correct, dark(...) a bug
    2026-09-17          always BLACK   -> dark(...) correct again

`enableEdgeToEdge()`'s bare default is `SystemBarStyle.auto(...)`, which picks the icon colour
from **the system's** dark-mode setting. On a phone in light mode it would ask for DARK icons
and draw them over our `#000000` bar: **the clock, battery and signal meter black on black.**
`EvActivity` states `SystemBarStyle.dark(Color.TRANSPARENT)` for both bars, and
`values/styles.xml` says the same for the first frame with both `windowLight*` flags false.
`SystemBarStyle.dark(int)` is ordinary public API in the pinned activity **1.13.0** -- `javap`
over that jar, not androidx-main, which is where it *is* deprecated.

**`values-night/` IS DELETED.** Both files could now only hold the same value twice, and two
copies of one colour is exactly how a theme drifts. `ev_background` is `#FF000000` and must
stay equal to the scheme's `background` or the splash-to-Compose handover is a flash.

### THE CI GATE HAD TO BE TOLD, AND IT WOULD HAVE FAILED ON THE APP BEING CORRECT
`AccessibilityChecksTest.sweepSchemes()` asserted `light != dark` to prove the flip reached the
composition. With one scheme by design **that assertion fails all 29 tests** -- red on the app
being right, which is the worst kind. It now asserts the new truth instead of being deleted:
the two passes must **agree**, and the colour must be **pitch black**. So reintroducing a
second scheme fails here and has to be done deliberately, and a theme edit that moves
`background` off `#000000` is caught even though every contrast ratio would still pass.

### WHAT ONLY A DEVICE CAN ANSWER
The colour work is measured and the CI job measures it again on every run, so the risk is not
contrast. It is **how the option labels read at 14sp** -- the labels dropped from `bodyLarge`
16sp to `bodyMedium` 14sp, which is the "small" the owner asked for, and only their eye can
say whether it went too small. That is one word to change back: `bodyMedium` -> `bodyLarge` in
`SettingSwitch`, `LanguageCheckRow`, `LabeledRadioGroup`, `LabeledDropdown` and `ValueSlider`.

## THE LANGUAGE SWITCH IS PREFETCHED NOW, AND ONE THING NEARLY BROKE IT (owner, 2026-09-16)
*"ek text hai jismein alag-alag bhashaen hain ... alag-alag bhashaen read karne ke liye jo
TTS change hote hain to vah time thoda lagata hai ... switching bahut fast honi chahie.
Vah sahi tarike se research karke properly fix karo."*

**THIS IS THE ONE IDEA THE 2026-09-11 `getVoice()` NOTE WROTE DOWN AND DID NOT TAKE**, on
the grounds that it "does not address the reported case (a single-language utterance after
a switch)" and needed asking first. The owner has now reported exactly the case it DOES
address, and asked. So it is done.

### WHERE THE TIME GOES, read out of AOSP rather than guessed
The whole chain after chunk N's audio stops was serial:

    onDone (binder) -> post to the MAIN LOOPER -> onLoadLanguage(N+1)
      -> loadVoice -> setLanguage / setVoice -> speak()

and **`TextToSpeech.setLanguage` is FOUR blocking binder round trips** (1606-1626):

    service.isLanguageAvailable(...)
    service.getDefaultVoiceNameFor(...)
    service.loadVoice(...)
    getVoice(service, voiceName)      <-- a FULL service.getVoices() marshal

The fourth is the engine's **entire** voice set, hundreds of `Voice` objects for Google
TTS, and AOSP's own comment says it exists only *"so #getLanguage will return the currently
set voice locale"* -- which **nothing in this app reads** (swept: the only live read is
`tts.voice`, and that is cached). It cannot be removed from inside the framework, so the
only lever is WHEN it runs.

**And the `*Default` path cannot avoid it.** Resolving the engine's own default voice
ourselves would need `getDefaultVoiceNameFor`, which **`TextToSpeech` does not expose** --
only `getDefaultVoice()`, which is the default locale's, not an arbitrary one's. Checked;
rule 6 closes that door, exactly as the earlier note said.

### SO THE LOAD MOVES TO `onStart`, AND AOSP's OWN CONTRACT IS WHAT MAKES IT SAFE
Three facts from `TextToSpeechService.java`, each read at the line:
- **`loadVoice` and `loadLanguage` enqueue at `QUEUE_ADD`** (1443, 1470). Only
  `QUEUE_FLUSH` calls `stopForApp`. **Preparing an engine cannot stop an utterance already
  playing on it**, let alone on another engine.
- **`isLanguageAvailable` (1396) and `getDefaultVoiceNameFor` (1478) are plain binder
  methods**, answered off the binder thread pool, never touching `SynthHandler`. They
  answer while the engine is speaking.
- so the whole four-call cost fits inside the time chunk N is being read.

`prefetchNextLanguage` is posted from `onStart` -- **posted**, not run there, for the same
reason `onDone` posts: it can construct or shut down a `TextToSpeech` and that must not
happen inside an engine callback.

**(SUPERSEDED 2026-10-01: the gate is gone, see the top section.) IT ONLY FIRES WHEN THE NEXT CHUNK IS ON A DIFFERENT ENGINE, and that gate is
load-bearing.** `loadVoice` calls `restoreEngine` when `setLanguage` fails, and
`restoreEngine` shuts the client down and builds a replacement -- on the engine speaking
right now that would cut the current chunk off. A different engine cannot be the one
speaking. Same-engine switches keep exactly the behaviour they had and are the cheap case
anyway (the voice set is cached, the model is already in that process). **It is also
precisely the owner's setup**: English on Eloquence, Hindi and Gujarati on Google.

**The RESULT is remembered, not just the fact.** `loadOrPrefetched` answers from the
prefetch only when it was for the same language, so `onDone`'s three branches keep every
check they had -- including `LANG_NOT_SUPPORTED` and its release of the parked thread.

### THE THING THAT NEARLY BROKE IT, and it is why this was researched before it was written
**`engineIndex` is read by the empty-text flush**, not only by `speakChunk`. Prefetching
moves `engineIndex` to the next chunk's engine while the current one is still speaking --
so a TalkBack flush (an empty utterance, which is how it interrupts) landing in that window
would have flushed **the engine that has not started** and the current phrase would have
carried on. That is the identical defect the 2026-09-02 `isSpeaking()` note fixed,
re-introduced from the other end, and a naive prefetch would have shipped it.

So the flush **walks the pool** now, which is what our own `onStop()` has always done --
same loop, same `state == 2 && listenerSet` test, and `speak("", QUEUE_FLUSH)` on an idle
engine is the documented no-op that site already relies on. It is strictly more reliable
than reading one index, which could already miss.

**NARROWED ON 2026-09-17, AND THE REASONING ABOVE IS WHY IT COULD BE.** The owner counted
the cost: *"screen ko touch karne se stop hota hai vah to khud TalkBack ka function rehta
hai na, to aap kyon is tarike ka kam karte ho ... do teen jagah pe aapne stop wala on stop
wala laga rakha hai."* One explore-by-touch step ran BOTH walks -- `onStop()` stopping
every engine, then this flush flushing every engine -- so roughly **2xN binder calls when
exactly ONE engine was producing audio**, and every extra queued stop is another chance for
one to run late and land on an utterance it does not own.

Both now target **`speakingPkg`**, and that is the signal this whole note was reaching for.
It is **not `engineIndex`** -- the defect above -- and it is **not `isSpeaking()`**, whose
window is why the 2026-09-02 departure dropped it. `speakingPkg` is OUR OWN state, assigned
immediately **before** `tts.speak()` at the speak site, so there is no window in which an
engine is speaking and the field is empty. The empty-text branch needed a snapshot
(`wasSpeakingPkg`), because the preamble clears `speakingPkg` before that branch runs --
which is exactly why it had no way to tell one engine from another and walked them all.

**The walk is still there as the FALLBACK**: when nothing recorded an engine, both sites do
precisely what they did before. So the narrowing can only ever do LESS work and can never
miss a stop the pool walk would have made. **Do not widen it back** without a log showing a
stop that was needed and skipped.

### WHAT TO WATCH, stated rather than hidden
This is the speaking path and **it cannot be tested in this container**; this file records
three regressions from exactly that shape. What it can do at the wrong moment was walked
one case at a time -- interrupt (harmless, the next utterance resets `engineIndex`), flush
(the fix above), a failing prefetch (`restoreEngine` on an idle engine, which is what would
have happened after `onDone` anyway), lock order (`this -> languages`, the order
`onLoadLanguage` already uses, so `invariants.sh` #3 still passes).

**The log now carries `prefetch <lang> on <pkg> = <result>`**, so the next log the owner
sends says whether it is firing and for which engine. **To revert it is two lines**: drop
the `chunkHandler.post { prefetchNextLanguage(pkg) }` in `onStart`. The flush change stands
on its own and should stay either way.

## THE SAMPLE TEXT: 156 DEAD KEYS CUT, AND THE ENGINE-SAMPLE QUESTION ANSWERED (owner, 2026-09-16)
*"yah GATE sample text wala ... vah sample text to har TTS ke paas rahata hi hai ... vah
mere khyal se jyada accurate rahata hai, yah humne extra likh rakha hai ... yah sare
classes nahin rakhne chahie."*

**The owner's instinct is the PLATFORM'S OWN PATTERN, and it still does not let either
class go.** Everything below is read from AOSP and from our own tree, not recalled.

### The two classes do opposite jobs, and only one of them is a table
- **`GetSampleText`** is an **exported engine component**: `<action
  android:name="android.speech.tts.engine.GET_SAMPLE_TEXT">`, `Theme.NoDisplay`. Android
  **Settings calls it to demo OUR engine**. It is the same class of surface as
  `CheckVoiceData` -- the one this file already records as the place the UI carve-out does
  **not** reach -- and deleting it makes us a non-conforming TTS engine. It is AutoTTS's
  own `GetSampleText` byte for byte plus two crash guards. **It cannot go.**
- **`SampleTexts`** is the table both it and the Test button read. It is `c3.f0`.

### THE MEASUREMENT THAT MATTERED: 46% of that table could never be read
Both callers pass a pure ISO3 -- `GetSampleText` uses `locale.isO3Language`,
`VoiceRows.speakTest` uses `EngineFinder.iso3Of`, which returns `loc.isO3Language`. And
that method's output length was **measured rather than assumed**: 1,257 calls over every
entry of `Locale.getAvailableLocales()` and `Locale.getISOLanguages()` --

    lengths seen {0, 3}      non-empty-but-not-3: 0      exceptions: 0

    340 keys   184 iso3  REACHABLE
               124 iso2  dead   ("gu", "mr", "ta", ...)
                32 lang_COUNTRY dead ("eng_USA", "zho_TWN", "fr_BE", ...)

So **156 entries, 46% of the file, could not be consulted by anything.** They came across
with the rest of `f0`, whose key set ours matched at all 340 -- and **this file claimed we
had deliberately dropped them, which was simply not true.** They are dropped now, 346
lines to 214. Proven non-behavioural rather than argued: the 184 survivors are
**byte-identical in key AND value** to the old table's iso3 subset, and a map entry whose
key is never looked up is never consulted.

### THE ENGINE-SAMPLE IDEA IS RIGHT, IS AOSP's OWN, AND MAKES THE CODE BIGGER
`Settings/src/com/android/settings/tts/TextToSpeechSettings.java` does exactly what the
owner described -- and then keeps its canned table anyway:

    private void getSampleText() {
        Intent intent = new Intent(TextToSpeech.Engine.ACTION_GET_SAMPLE_TEXT);
        intent.putExtra("language", ...); putExtra("country", ...); putExtra("variant", ...);
        intent.setPackage(currentEngine);
        try { startActivityForResult(intent, GET_SAMPLE_TEXT); }
        catch (ActivityNotFoundException ex) { Log.e(TAG, "Failed to get sample text ..."); }
    }
    private void onSampleTextReceived(int resultCode, Intent data) {
        String sample = getDefaultSampleString();          // <-- ITS OWN CANNED TABLE FIRST
        if (resultCode == LANG_AVAILABLE && data != null
            && data.getStringExtra("sampleText") != null) sample = data.getStringExtra("sampleText");
    }

Four things follow, and each is from the source:
- **it is an ACTIVITY.** `@SdkConstant(SdkConstantType.ACTIVITY_INTENT_ACTION)` on
  `ACTION_GET_SAMPLE_TEXT`. Not a binder call -- `startActivityForResult` and a result
  callback, i.e. a **window change on the Voice setup screen**, on the one button a blind
  owner presses to hear a voice. This file records three regressions from exactly that
  shape of untested change on exactly that kind of path.
- **the answer is OPTIONAL.** The Javadoc says the result ***may*** contain
  `EXTRA_SAMPLE_TEXT`, and Settings catches `ActivityNotFoundException`. **So the table has
  to stay as the fallback** -- which is why this cannot be what removes it.
- **AOSP hedges on the request side**: *"This is currently a hidden private API. The intent
  extras and the intent action should be made public if we intend to make this a public
  API. We fall back to using a canned set of strings if this doesn't work."*
- **AutoTTS never fires it.** Grepped the whole decompile: two hits, its own answering
  activity and the manifest. Its `<queries>` entry is so the activity resolves, not so it
  can ask.

**And the platform's own canned table is SIX languages** -- `eng fra deu ita spa kor` --
plus `tts_default_sample_string` = *"This is an example of speech synthesis"*. AOSP leans
on the engine and keeps a thin net; we lean on 184 entries and never ask. Neither is wrong.

### WHAT IT WOULD ACTUALLY BUY, counted
**49 of the 185 ISO3 codes a scanned voice can produce have no sample here** -- `pus`,
`div`, `nav`, `nya`, `run`, `sag`, `srd`, `ssw`, `tso`, `twi`, `ven`, `zha` and the rest.
Today each of those speaks **"Sorry. Sample text for language X is missing."** instead of
demonstrating the voice, so the owner cannot test those voices at all. **That is the real
win, and it is a real one.** For a language the table already has, "more accurate" does not
apply -- a demo sentence has no accuracy dimension, it just has to be in the right language.

### THE OWNER CHOSE SHAPE 2, AND IT IS SHIPPED (2026-09-16)
*"Hamen kuchh aisa function banana chahie ... jo ki use direct TTS se hi vah text mange."*
Done, in AOSP's exact shape: ask the engine, keep the table as the fallback.

    EngineSample.kt          the cache + the intent (extras: language, country, variant,
                             setPackage(engine) -- Settings' own four lines)
    VoiceSetupActivity       the ActivityResultLauncher, because only an Activity can
    VoiceRows.speakTest      a `sampleProvider` parameter, defaulted to null

**`sampleProvider` answers three ways and the middle one is the whole design:** a
non-empty string is the engine's sentence; `""` means asked-and-it-had-none, so the table
answers; `null` means gone-to-ask, and `speakTest` returns **without speaking** until
`retry` -- itself with the same arguments -- runs again once the result lands. Recursion
is bounded at two because the provider writes the key before replaying, even for a null
answer. **With no provider the method is byte for byte what it was**, which is what keeps
all 29 `AccessibilityChecksTest` cases and every other caller unchanged.

**IT IS CACHED PER ENGINE+LOCALE, and that is an ACCESSIBILITY decision rather than a
performance one.** An activity round trip is a window change, and a screen reader speaks a
window's title when a window appears -- this app spent three sessions making each screen
introduce itself exactly once. Cached, the trip happens on the **first Test for a
language** and never again for the life of the process; every later press is the instant,
silent path it has always been. An engine that declines caches `""` and is never asked
again; `ActivityNotFoundException` does the same, which is what AOSP's Settings catches.

**THE ONE THING ONLY A DEVICE CAN ANSWER, stated rather than guessed.** The engine's
`GET_SAMPLE_TEXT` activity is `Theme.NoDisplay` and finishes inside `onCreate`, so it
never draws -- but whether that still costs one extra window announcement on the owner's
phone cannot be measured in this container. `VoiceSetupActivity` overrides **no
`onResume`**, so nothing rebuilds and focus is not reset, which removes the regression
shape this file records three times. **If a Test press starts announcing the screen twice,
that is this change** and the fix is one line: stop passing `::engineSample`.

## THE SECTION HEADER IS A QUIET LABEL NOW, NOT A FILLED BAR (owner, 2026-09-16)
*"Replace all section headers with smaller, regular-weight, and neutral-colored
titles that maintain their semantic heading structure for screen readers without
being visually prominent ... redesigned to fit this clean, compact aesthetic."*

UI carve-out, and **one component, so one edit covers every heading the owner
named**: Modes, Set up voices, About, Text-to-Speech Settings, Advanced Synthesis
Options, Keep-alive Mode, Persistence Options, Language Detection Options,
Import/Export Configuration, Logging -- all ten go through `SectionHeader`, and so
do the seven they did not name (Voices, `<language>` voices, Open source licenses,
Languages, `<region>` languages, All languages, `<Mode>` settings).

    was    Surface(primaryContainer) { Text titleMedium 16sp Medium onPrimaryContainer }
    is     Text titleSmall 14sp Normal onSurfaceVariant, no fill at all

**The semantics did not move.** It is still a plain `Text` carrying
`Modifier.semantics { heading() }` and no `contentDescription` -- `invariants.sh`
#18 still passes, and dropping the `Surface` makes it *more* exactly the shape
INVARIANTS #18 and the Compose semantics page prescribe, not less.

### `letterSpacing` is the only differentiator, and that is deliberate
At 14sp Normal `onSurfaceVariant` a heading would be **pixel-identical to the
`SettingDescription` directly beneath it** on the Advanced tab -- same size, same
weight, same colour -- so the section structure would vanish for a sighted user
while staying perfectly navigable for a blind one. Every other way to separate
them (heavier weight, larger size, an accent colour, a rule above) is precisely
the visual prominence the owner asked to be rid of. `letterSpacing = 0.5.sp` is
**Material3's own `labelMedium`/`labelSmall` value**, not a number of ours, and it
is purely visual: it changes the glyph advance and **not one character of the
string**, so a screen reader announces exactly what it announced before.

### Two things went with it, and one deliberately did not
- **`VoiceScreen`'s "Experimental"** (was a hand-rolled `titleMedium` + `heading()`)
  and **`ModesScreen`'s "Other options"** (a hand-rolled `bodyMedium`) now go
  through `SectionHeader`. They are section headers in every respect and were only
  ever separate because of the filled bar. Left alone, "Experimental" would have
  become **the single loudest heading in the app** -- the exact prominence this
  change removes.
- **`LabeledRadioGroup`'s title STAYS a plain Text.** It is the accessible NAME of
  a radio group, not a section header, and it is the only thing naming the group at
  all; its labelling has been device-tested twice. Its comment used to justify
  itself with "SectionHeader draws a filled bar", which is now false -- the comment
  is corrected, the code is not. It sits one weight level ABOVE SectionHeader now,
  which is the right hierarchy for a sub-heading inside a screen.
- **The two removed headings of 2026-09-03 stay removed.** "Preferred languages"
  and "Numbers, punctuation and emojis" were dropped because heading NAVIGATION
  stopped on them before every group -- that is about traversal, not about the
  look, so redrawing the component does not reopen it. Do not add them back.

### The horizontal padding was wrong and the fill was hiding it
It was **8.dp**; every other element in the app -- `SettingDescription`,
`ActionButton`, `LabeledRadioGroup`, every `LanguageChoice` -- sits at **16**. With
a full-width bar behind it nobody saw the half-indent; without one it is the first
thing the eye lands on. Now 16 horizontal, **16 above and 4 below**: the space
belongs to the break BETWEEN sections, not between a heading and the content it
introduces. That is the compact part.

**Contrast is not argued here.** `onSurfaceVariant` on the page is the pair
`SettingDescription` already draws on every screen -- 8.88:1 light, 10.91:1 dark,
against a floor of 4.5 -- and `AccessibilityChecksTest` runs ATF's
`TextContrastCheck` over 29 screen states in **both** schemes on every CI run, and
that job fails the build. The old filled bar's own 1.23 / 1.99 fill-vs-page ratio,
carried in this file as an accepted non-issue, is simply gone with the fill.

**The `Surface` import left `LanguagesActivity.kt` with it** -- it had no other
user -- and `heading` left `VoiceScreen.kt`, which now has no hand-rolled heading
of its own.

## THE LAST TWO AUDITS, DONE BY HAND (owner, 2026-09-16)
*"agent per mat chhod do na yaar ... kabhi agent bahut limit kha jata hai, aap hi
karo completely."* The concurrency and callback sweeps were killed twice by the
usage limit, so they were done by reading the code instead. **Two defects, both
fixed; four things checked and CLEAN; one hole left open on purpose.**

### CLEAN -- do NOT re-audit these
- **`onStop()` does NOT take the `this` monitor.** It takes `chunkQueue` then
  `syncLock`. So even with a binder thread stuck inside `onLoadLanguage` holding
  `this` across a blocking call into a wedged engine, the one thing that unparks
  the synthesis thread can still run. That closes the worst deadlock shape.
- **Holding `this` across binder calls is PARITY.** AutoTTS's own
  `onLoadLanguage` is `synchronized (this)` (noexc:1478-1479). Not ours to change.
- **`listenerSet` is never cleared and that is harmless.** It gates only
  `wrapper.stop()` in `onStop` and the empty-text flush, and a stale `true` means
  "stop one more engine", which is the safe direction. It is the one member of
  the client-describing family that does NOT belong in `forgetClientState()`.
- **`speakingPkg`'s lifetime is sound**: cleared at the top of every utterance,
  set at the `speak()` site, cleared after the wait, cleared by the catch-all,
  and cleared by `onEngineProcessGone` when it matches.

### FIXED: a dead engine left its cached voice behind
`forgetClientState()` ran only where `tts` was **replaced**. A process death does
not replace it -- the same object sits there, now dead -- so `currentVoice`
survived, `loadVoice`'s **"Do nothing!"** short-circuit answered from that cache,
and the method **returned without touching the engine**. The utterance then spoke
into a dead client.

**The 2026-09-11 cache is what opened it**, which is what makes it ours: that test
used to read `tts.voice` LIVE, and AOSP answers null once the connection is gone,
so the short-circuit could not fire and the method fell through to `setLanguage`,
which failed, which called `restoreEngine`. Caching removed the only way the
ordinary path could notice. `onEngineProcessGone` clears it now -- that runs on a
process death and never on the speaking path, so the caching win is untouched.
`invariants.sh` #28 requires it.

### THE ONE HOLE LEFT OPEN, AND IT IS THE OWNER'S CALL
**Our own `onStop()` releases the wait while the stops it ordered are still only
QUEUED.** `stopExec` is one thread; AOSP calls `stopForApp` **synchronously on the
binder thread** before posting the next item, so the screen reader's NEXT utterance
can already be speaking when that queued `stop()` finally runs -- and it stops
*that* one, for which `stopImpl` dispatches **`onStop` and neither `onDone` nor
`onError`**. Our listener's `onStop` is log-only, so that utterance's thread parks.

It **recovers on the reader's next interrupt** (our `onStop()` override arrives on
a binder thread and sets `isStopped`), so it costs an utterance rather than the
process -- which is why it reads as "text skipped" rather than "dead".

**The fix is one line and its precondition is now met**: releasing the wait here
under `id == expectedId` is correct, because the id has carried the per-utterance
generation since 2026-09-09 and a stale callback can no longer match it. **It is
still not done.** The 2026-09-03 attempt at exactly this killed explore-by-touch
outright, AutoTTS's listener is a bare log, and no log has shown the hang.

**What was shipped instead is the diagnostic that settles it**, at zero risk: the
listener's `onStop` now logs `mine=` and **`parked=`**. `parked=true` on a matching
id **IS** the hang; anything else is a stale callback doing no harm. One line in
the log the owner already shares decides whether to spend the fix.

## "USE DEDICATED ENGINES" WENT SILENT: A FLAG OUTLIVED THE CLIENT IT DESCRIBED (owner, 2026-09-15)
*"kuchh karte-karte automatically jo TTS hai vah stop ho jata hai ... phir mujhe
force stop karna padta hai"*, and *"yah dedicated engine wala jo hai na vah
completely fix karo ... jaise hi maine on kiya tha to vah sabhi TTS bolna band ho
gaya tha. Mere khyal se vah uska pattern sahi hai, mechanism sahi hai, per uska
coding structure thoda gadbadi wala hai."*

**The owner was right on every count, including that the pattern is fine and the
structure is not.** The guard they suspected is untouched; what was wrong is the
FIELD it reads.

### EngineWrapper has two kinds of field, and five of them describe an OBJECT
    pkg, state, restoreCount        describe the engine PACKAGE -- survive anything
    voicesCache, currentVoice,      describe THE TextToSpeech OBJECT in `tts`
    currentVoiceKnown,
    audioAttrSet, localeSet

A new `TextToSpeech` is a new binder connection with **empty `mParams`**, so
replacing `tts` makes all five false at once. Two had already been caught this
way -- `voicesCache` (2026-09-02) and `audioAttrSet` (2026-09-03, a recorded
DELIBERATE DEPARTURE because AutoTTS leaves its `k0.h` stale too). **`localeSet`
is the one that pass missed**, and it is the worst of the three.

### WHY IT WAS SILENCE RATHER THAN A WRONG VOICE
`loadVoiceDedicated` opens with `if (dedicated && wrapper.localeSet) return` --
AutoTTS's `h0` inverted (noexc:1023), parity, and **it stays**. The damage is not
the skipped language. It is that the guard returns **before any `setLanguage` or
`setVoice`**, and those two calls are the only things in the app that can notice a
client is dead, because their failure branch is the only caller of `restoreEngine`:

| path | after a bad restore |
|---|---|
| `loadVoice`, dedicated **OFF** | calls `setLanguage`, it fails, `restoreEngine` runs again -- **self-healing** |
| `loadVoiceDedicated`, **ON** | returns at the guard, calls nothing, notices nothing -- **wedged** |

The wrapper sits at `state == 2` holding a client that can never speak; all three
loaders keep selecting it (they all match `state == 2`); `onEngineProcessBack`
cannot help because it only acts on `state == -1`. **Force-stopping the process is
the only cure -- the report, symptom for symptom.**

**And it explains "jaise hi maine on kiya tha".** Before the switch every wrapper
already carries `localeSet == true` from the ordinary `loadVoice` path, so the
moment dedicated engines goes ON that guard fires for EVERY engine and the
self-healing above is disabled app-wide from that instant.

**THE FIX is one line, and it goes in `forgetClientState()`**, not at the
listener: that function's contract is already "the client was replaced" and all
four assignment sites go through it, so the fifth field cannot be missed the way
the fourth was. **`audioAttrSet` stays OUT of it deliberately** -- both listeners
set it `true` on the NEW client immediately *before* assigning `tts`, so clearing
it in there would undo the value just written and re-create the 2026-09-03 bug.

### The second defect, found on the way: a queued shutdown killed the NEW client
`EngineWrapper.stop()` and `shutdown()` read `tts` **inside** the queued runnable,
so the field is read when the worker runs it, not when the method is called.
`stopExec` is `ThreadPoolExecutor(1, 5, 60s, UNBOUNDED LinkedBlockingQueue)`, and
an unbounded queue's `offer()` never fails, so `execute()` never reaches
`addWorker` and the pool **can never grow past one** -- `maximumPoolSize = 5` is
dead config and everything runs strictly FIFO on ONE thread.

`restoreEngine` is the only site that reuses a wrapper: it queues `stop()` and
`shutdown()`, builds a replacement, and the listener assigns the new client on the
main looper. **One stop already ahead in that queue is enough** for the pending
shutdown to read the field and shut down the brand-new client. Both methods
capture the client at call time now.

### HOW THIS WAS ARRIVED AT -- the first diagnosis was too broad and got corrected
Three independent adversarial reviewers were asked to **refute** the claim that a
state-2 wrapper with a dead client is unrecoverable. **Two refuted it and they
were right**: on the ordinary `loadVoice` path the restore listener clears
`voiceName` and `locale`, which forces the next load past its "Do nothing"
short-circuit into `setLanguage`, which fails, which restores again. **That
refutation is what located the real defect** -- the dedicated path is the one
where that self-healing cannot run, and `localeSet` is why. The claim as first
written would have produced a wider and worse change. **Ask to be refuted before
changing the speaking path.**

**ENFORCED:** `invariants.sh` **#28** fails the build if `tts` is assigned without
`forgetClientState()` beside it, or if that function stops clearing all four of
its fields. Negative-tested three ways in `selftest.sh`. Written up as
`docs/INVARIANTS.md` **#30**.

## THE SOURCE OF EVERY BUILD IS PUBLISHED WITH IT (owner, 2026-09-11)
*"GitHub repository per har build ke sath pura jo latest build ka source code hai
vah bhi a jana chahie."* Every release now carries **`EasyVoice-<n>-source.zip`**
beside the three APKs, built with `git archive` from the commit that was just
compiled -- so build output, `tools/.cache`, Gradle's caches and everything
gitignored are **structurally incapable** of getting in, and the archive stays
reproducible from the commit. It carries `BUILD-INFO.txt` (run number, commit,
branch, time), and the step asserts the service and the native core are really
inside before the release is published.

**One exclusion, declared in `.gitattributes` with the reasoning beside it:**
`autotts_reference/`. It is not this app's source -- it is AutoTTS's own APK (two
copies, 11 MB each) plus its decompilation. Including it makes the archive
**19.8 MB instead of 1.0 MB**, 95% of it somebody else's app, and puts a
third-party APK on a public download page. **Deleting that one line ships it too;
nothing else changes.**

### Two things found in the repo while doing it
- **`tools/check/minsdk-api.sh` had been compiling with NO R CLASS AT ALL.** It
  passed `genr.py` a **directory** where the only argument is the destination
  FILE, so `open(dest,'w')` raised `IsADirectoryError`, the `2>/dev/null` ate it,
  and no `R.kt` was ever written. Measured: **45 kotlinc errors instead of 18**, 26
  of them `unresolved reference 'R'` which the grep below filters **by name** --
  which is why nobody noticed. The filtered ones were never the risk; the cascade
  was (one casualty is visible today at `MainActivity.kt:408`). Its verdict is
  unchanged, so the fix carries no risk; what it removes is the blindness. A
  `[ -s R.kt ] || exit 1` beside it means the setup can no longer fail silently.
- **A tracked file literally named `--out`** sat at the repo root -- `genr.py`'s
  generated R class, whose own first line says *"do not commit"*, written to a
  file named after the flag meant to introduce it. Harmless to the APK, but it
  would have shipped in every source archive from now on. Deleted.

## MARATHI IN THE HINDI VOICE: DETECTION IS CLEAN, THE DEDICATED SWITCH IS NOT (owner, 2026-09-11)
*"Marathi ke liye maine voice select kari hai, vah voice ki awaaz nahin a rahi
hai, Hindi wali voice se awaaz a rahi hai ... Marathi pehle rakhun ya Hindi baad
mein rakhun, tab bhi yah problem a rahi hai ... ab to aapko focus karna hai
detection ke upar."*

**The owner asked for detection, so detection was MEASURED rather than argued --
and it is clean.** `tools/verify/devanagari/run.sh` is the new harness: it links
the REAL `tts_engine_core.cpp` with CLD2 and a genuine `JNIEnv`, pushes a real
enabled set through `setLanguageHints`/`setDetectSets` exactly as
`pushLanguageSets` does, and asks `nativeGetLanguages` what each span gets --
printing CLD2's own summary, top three and percentages beside the answer, which
is the only way to tell "the detector was wrong" from "our filter dropped a right
answer".

    Devanagari, enabled {en gu hi mr}     10 of 10   mr 95-99%, hi 94-99%
    Devanagari, only Marathi enabled       2 of 2
    Cyrillic, {en ru uk}                   2 of 2
    Arabic script, {en ar ur fa}           3 of 3     ur / ar / fa all correct
    THE REAL PATH: processDirect first, then detect each chunk
                                          12 of 13 chunks

**CLD2 names Marathi correctly even for "नवीन चॅट" -- eight characters, 95%.** The
one miss in the real path is **`मायक्रोफोन`**, and it is not a defect: that
loanword is spelled identically in Hindi and Marathi, so no detector can separate
it and neither could a person without context.

**The rest of the chain was verified too, and every link is right:**

| link | verified |
|---|---|
| `mr` reaches the hint list | `IsoCodes.toIso2("mar")` = `mr` from `Locale.getISOLanguages()`; not the `jw` class of hole |
| the per-script hint | with hi AND mr enabled `matched[4] == 2`, so the hint is UNKNOWN and CLD2 runs unguided -- which is what the measurement above exercises, and it still answers `mr` |
| `languageForDetectedRun` | `toIso3("mr")` = `mar`, then the engine check |
| `LangStore.engineFor/localeFor/variantFor` | exact `lang == entry.iso3`, no prefix matching |
| **the mix and multilingual FIRST-CHUNK preflight** | ours calls `preflightLanguage(chunks[0].lang)` -- AutoTTS's `onLoadLanguage` at noexc **1956** (mix) and **2029** (multilingual). Present and matching. |

**I was wrong about that last one mid-investigation and checked before acting.**
Reading a summary rather than the code, I concluded the mix branch never loaded
the first chunk's language and had a fix half-written. The code says otherwise --
lines 1827 and 1886 do exactly what AutoTTS does. **Read the file, not the note
about the file.**

### SO WHAT PRODUCES THE SYMPTOM: `loadVoiceDedicated`'s guard pins ONE VOICE PER **ENGINE**

    ours      if (dedicated && wrapper.localeSet) return
    AutoTTS   if (!bl || !((k0)f.get(d)).f) { <the whole body> }      h0, noexc:1023

Those are the same condition written the other way round, and **`localeSet` is
assigned at the SAME SEVEN SITES in both apps** -- three in `loadVoice`, one in
`loadVoiceOriginal`, three in `loadVoiceDedicated` (AutoTTS 897, 912, 928, 975,
1118, 1156, 1167). So this is **parity, not our defect**, and it must not be
changed on my own judgement.

**What it means is the report.** "Use dedicated engines" assumes **one engine per
language**. Put Hindi, Gujarati and Marathi all on Google TTS and the FIRST of
them to load pins that engine's voice; every other language on that engine is
skipped at this guard and speaks in the first one's voice **for the life of the
process**, whatever the detector said. That is:
- **deterministic** -- not a probability, which is why no amount of re-reading
  detection could find it;
- **order-independent in the way the owner described** -- whichever language
  loads first is right and the other is always wrong, so swapping them just
  swaps which one is broken;
- **invisible in the log**, because the guard returned without writing a line.

**The log line is added** (that is all that was changed -- no behaviour). It now
prints what it is keeping and what it refused to load, so the next log the owner
sends names this in one look.

**THE OWNER'S LEVER, and the question to ask before changing anything:** turn
**"Use dedicated engines" OFF**. It exists for one-engine-per-language setups;
theirs is three languages on one engine, which is the case it cannot serve.

**THE FIX, IF THEY WANT ONE, IS THEIRS TO ORDER.** The guard's intent is "a
dedicated engine already serves its language, do not re-set it", and the defect
is that it tests *ever loaded* instead of *already loaded with what we want* --
which is precisely what the `*0 Do nothing` comparison twelve lines below already
computes. Deleting the early return and letting that comparison decide would fix
it, and would also make a genuinely dedicated engine re-check its voice on every
switch. It is the service path, rule 5 governs, and this file records three
regressions from exactly this shape of untested change. **Say the word.**

## THE FIRST UTTERANCE AFTER A LANGUAGE SWITCH WAS SLOW, AND IT IS `getVoice()` (owner, 2026-09-11)
The owner's report is the most precise one this project has had, and it names the
mechanism by itself:

*"Maine English ke liye vocalizer use kar raha hun aur Hindi aur Gujarati ke liye
Google ... Jab main Hindi read kar raha hun to turant read karne lag jata hai ...
fir jab main Gujarati text read karne jata hun to thodi der ke bad read karta hai
... fir dusri bar jab main focus rakhta hun to turant ... English mein kyon time
nahin lagta hai?"*

Three facts in that, and together they are the whole diagnosis:

| observation | what it rules in |
|---|---|
| slow on the FIRST utterance after a language CHANGE | the work happens in `onLoadLanguage`, which a screen reader calls **only when the locale changes** |
| instant on the SECOND utterance of the same language | on a repeat `onLoadLanguage` never runs at all, so whatever is slow is inside it |
| **English never slow** | English is on **another engine**. Same code, different engine -- so the cost scales with something the ENGINE owns |

**THE ANSWER, read out of AOSP rather than reasoned about.**
`TextToSpeech.getVoice()` is not a local read:

    public Voice getVoice() {
        return runAction(service -> {
            String voiceName = mParams.getString(Engine.KEY_PARAM_VOICE_NAME, "");
            if (TextUtils.isEmpty(voiceName)) return null;
            return getVoice(service, voiceName);
        }, null, "getVoice");
    }
    private Voice getVoice(ITextToSpeechService service, String voiceName) {
        List<Voice> voices = service.getVoices();     // <-- THE WHOLE SET, EVERY CALL
        ...                                           //     then a client-side scan by name
    }

So **every `tts.voice` marshals the engine's ENTIRE voice set across a binder** and
then picks one entry out of it locally. For Google TTS that is hundreds of `Voice`
objects, each carrying a name, a Locale, two ints, a boolean and a feature `Set`.
For Vocalizer it is a handful -- **which is exactly why English is instant and the
two Google languages are not.** It is the same expensive call the 2026-09-02 pass
already cached for the variant scan, and `tts.voice` was left uncached beside it.

**How many of those a single switch was paying, counted rather than estimated:**

| `loadVoice`, named variant | before | after |
|---|---|---|
| `wrapper.tts.voice` (the "Do nothing!" test) | **1 full marshal** | 0 |
| `wrapper.voicesCache` | 1 on the first switch only | 0 |
| the `!matchedAVoice` re-query | **1 more**, and on the FIRST switch it re-fetched data we had just fetched, back to back | 0 |
| `setVoice(voiceObj)` | 1 cheap binder (`loadVoice` only) | 1 cheap binder |

| `loadVoiceDedicated` ("Use dedicated engines" ON) | before | after |
|---|---|---|
| `wrapper.tts.voice` | **1 full marshal** | 0 |
| `wrapper.tts.voices` -- **completely uncached** | **1 full marshal, every single switch, for ever** | 0 |

**THE FIX: mirror `mParams[KEY_PARAM_VOICE_NAME]` instead of asking for it.** AOSP
writes that param in exactly two places, so the mirror is EXACT rather than
approximate -- this is not a guess about what `getVoice()` "probably" returns:

    setVoice(v)       on SUCCESS only, param = v.name   -> currentVoice = v, known
    setLanguage(loc)  on success, param = the engine's own getDefaultVoiceNameFor(),
                      a name we are never told          -> currentVoiceKnown = false
    either one FAILS  writes nothing                    -> leave both untouched
    `tts` replaced    a new client has empty mParams    -> null, known

`EngineWrapper.voiceNow()` returns the cached answer when it is known and asks the
engine only when it is not, so a binder call happens exactly where we genuinely do
not know -- and never on the path the owner walks. `forgetClientState()` clears the
voice cache and this pair together, at all four sites where `tts` is replaced.

**Why this cannot answer differently from `getVoice()`:** that method reads OUR
client's own `mParams`, which only OUR calls write -- another app's `setVoice` goes
to its own client. The one divergence is a voice being UNINSTALLED between our
`setVoice` and the next read, where AOSP's name lookup would now answer null; that
is the same staleness `voicesCache` has accepted since 2026-09-02, and both are
cleared together when the client is replaced.

**DELIBERATE DEPARTURE**, on exactly the footing of the `voicesCache` change --
same owner, same symptom, same engine pair, and that change's own note already said
the marshal "runs ON THE MAIN THREAD" and is "the halka sa delay the owner hears
between languages even when both sit on the same engine". This finishes it.

### WHAT IS LEFT, stated rather than hidden
**At `*Default` one marshal remains and it is INSIDE AOSP, not ours.**
`setLanguage(loc)` is four blocking binder calls -- `isLanguageAvailable`,
`getDefaultVoiceNameFor`, `loadVoice`, and then `getVoice(service, voiceName)`,
which is a full `getVoices()` -- written so that `getLanguage()` will report the
right locale afterwards. We cannot remove a call from inside the framework.
**`setVoice(v)` is ONE binder call and no marshal**, so a language configured with a
NAMED voice now switches with no voice-set marshal at all, while one left at
`*Default` still pays AOSP's. Resolving the default ourselves from the cache would
mean inventing the engine's own choice of default voice, which is rule 6, so it is
**not** done.

**The engine's own model load is also still there and is not ours.** `setVoice`
queues a `LoadVoiceItem` on the target engine's `SynthHandler` and our `speak` queues
behind it, so Google TTS loading the voice is serialised before the first word. That
is already as pipelined as the API allows on this path: the screen reader calls
`setLanguage` on us *before* it calls `speak`, so the load is already started when
the text arrives.

**One idea NOT taken.** In mix mode the NEXT chunk's `onLoadLanguage` runs inside
`onDone`'s post, i.e. after the previous chunk has finished -- it could in principle
be issued while the previous chunk is still speaking, since the engine queues the
load behind the current item anyway. That is a change on the speaking path that
cannot be tested here, it does not address the reported case (a single-language
utterance after a switch), and this file records three regressions from exactly that
shape. Ask before writing it.

## THE FOURTH ROUND OF "ACHANAK SE BOLNA BAND HO JATA HAI" — IT IS THE CLASS, NOT A HOLE (owner, 2026-09-11)
*"actually khaas karke TTS wali jo chij hai vahan per bahut problem a rahi hai ki
achanak se bolna band ho jata hai ... properly research karke ekadam sahi tarike
se check karo."*

The first three rounds each found ONE hole and closed it: the three exits that
ended an utterance without waking the wait, the terminal `state = -1`, and the
utterance id that was not unique. All three are still correct and still in place.
This round found no fourth hole of that kind. **What it found is the class those
three belong to, and the class is now enforced rather than patched.**

**THE ONE SENTENCE THAT MATTERS: an escaped `Throwable` on the speaking path is
fatal, not annoying.** Read from AOSP rather than assumed —
`SynthesisSpeechItem.playImpl()` calls `onSynthesizeText` directly,
`SpeechItem.play()` calls `playImpl`, and `play()` runs from a `Runnable` on
**`SynthHandler`, a plain `HandlerThread` with no catch anywhere above it**. So
an uncaught throw there goes to the default handler and **kills the engine
process**; the screen reader's `TextToSpeech` loses its binding and stays mute.
That is the report, symptom for symptom, and it is intermittent because it needs
one of the races below to land.

**The method's one existing `try` covered SEGMENTATION ONLY.** Everything before
it (`reloadLanguagesIfMissing`, the foreground check, the params-bundle read —
which unparcels another app's `Bundle`) and everything after it (`onLoadLanguage`,
the queue fill, **the whole of `speakChunk`** with its `loadVoice` call, its
`Bundle` copy and its `putParcelable`) was bare. The body is now
`onSynthesizeTextImpl` and the override is a wrapper that releases the wait and
finishes the callback. **`Throwable`, not `Exception`**, and that is not fussiness:
the failures that actually reach these points are **Errors** —
`NoClassDefFoundError` from an API above `minSdk` (two real crashes, 2026-09-10),
`OutOfMemoryError` from the JNI guards of the same day, and
`ArrayIndexOutOfBounds`/NPE from the races below. `catch (Exception)` holds
neither of the first two.

**The other two entry points on that path, and why each is fatal in its own way:**
- **`onStop`** — its last two lines unpark the screen reader's ONE synthesis
  thread. `enginePool` is a lock-free `ArrayList` walked here on a **binder
  thread** while `EngineInitListener` appends on the main thread, and
  `wrapper.stop()` and the logger can throw too. Any of them aborted `onStop`
  *before* the release, and the parked thread then had nothing left that could
  wake it. The release is in a **`finally`** now.
- **the four `ServiceConnection` callbacks** — delivered on the **main looper**,
  where an escape is also a process death. `onServiceDisconnected` is the worst:
  it both unparks a waiting thread (`onEngineProcessGone`) and recovers the engine
  (`restoreEngine`), so a throw in the first silently skipped the second. They are
  separate `try` blocks now.

All three shapes are **`invariants.sh` #27**, written up as `docs/INVARIANTS.md`
#29, negative-tested three ways. **The third negative test caught the check being
too weak on its first draft** — it matched the signature and `catch (ex: Throwable)`
anywhere on the line, so replacing `try {` with `run {`, which is exactly how the
guard would be lost in a refactor, still passed. That is the third time writing
the negative test is what found the checker.

### The five specific defects found on the way, each real on its own
1. **`initIsoMaps` set its "already done" flag BEFORE doing the work.** The guard
   was `if (isoToIso3.isNotEmpty()) return`, the map was filled next, and
   `setIsoMap` — the native push — came last inside `catch (_: Throwable) {}`. So
   one transient failure left **the native side with an EMPTY ISO map for the life
   of the process**: every `toIso3()` in the core answers the code unchanged, no
   detected language resolves to anything the engine list knows, and the app reads
   everything in the fallback language or nothing at all until it is force-stopped.
   Permanent damage from a transient failure, with no log line. The same method
   also wrote a plain `HashMap` from the main thread AND the synthesis thread —
   two threads resizing one `HashMap` together is the classic livelock, which here
   is a spinning synthesis thread. Both go away by making the flag mean what it
   says and dropping the map, which had no other reader. **The retry is free**:
   `onSynthesizeText` calls it once per utterance.
2. **The last two unsynchronized walks of `LangStore.languages` were on the
   SPEAKING path** — in `loadVoice` and `loadVoiceDedicated`. The 2026-09-10 pass
   made `replaceAll` the only writer and closed every other reader; it missed
   these two, which are the only ones that cost a blind user speech rather than a
   settings screen. A bare `size` read then `get(index)` against `clear()+addAll`
   is `IndexOutOfBoundsException`, not a stale element. Both go through
   `LangStore.entryAt`.
3. **`wrapper.tts!!` in `loadVoice`, and `state == 2` does NOT imply a non-null
   client.** `restoreEngine` calls `shutdown()` and constructs a replacement
   *without* first clearing `state` or `tts`, so a wrapper sits at state 2 for the
   whole bind-and-init window; and both init listeners assign `cell[0]`, which is
   null on AOSP's inline-ERROR dispatch.
4. **`onEngineProcessGone` compared a RAW package against a NORMALISED
   `speakingPkg`.** `speakingPkg` is `wrapper.pkg`, and `EngineWrapper` strips `-`
   and `_`; the callback is handed the raw name from `engineList`. For any engine
   package with an underscore, the one mechanism that unparks the synthesis thread
   when an engine dies could never match.
5. **`onLoadLanguage`'s `catch (_: Exception) {}` around `loadVoice` was silent.**
   That is where a "wrong voice" or "no voice" bug begins — the voice was never
   loaded, `engineIndex` may already have been written, and the utterance speaks
   with whatever the engine happened to be set to — and it was invisible in the log
   the owner shares.

### The logger must never be the reason the app cannot speak
`EasyVoiceLogger.writeLine` is reached from every thread in the app **including
from inside the catches above**, so a throw escaping it would defeat the very
guard that called it. Its catch was `IOException` and is now `Throwable`;
`rotate()` — four filesystem calls, each able to throw `SecurityException` — moved
inside the guard from beside it; and `init()`, which is the **first line of the
service's `onCreate`, before `super.onCreate()`**, is guarded too (`getFilesDir()`
can fail when storage is not ready, `mkdirs()` can throw). A diagnostic that can
break the thing it is diagnosing is worse than no diagnostic.

### onCreate and onDestroy: each step on its own
A throw anywhere in `onCreate` leaves the TTS service dead, the phone with no
voice at all, and `START_STICKY` restarting it into the same state — the shape of
both API-26-against-`minSdk`-24 crashes of 2026-09-10. The five steps are guarded
**separately**, because they are independent: a device where audio focus cannot be
taken should still get its settings, its language sets and its engines. The
concrete new risk is `getSystemService(AUDIO_SERVICE) as AudioManager` — `as` on a
null answer is an NPE, and a modified OEM build is exactly where a system service
comes back null. `onDestroy` had the opposite shape: `stopForeground`,
`abandonAudioFocus` and the engine-pool walk shared ONE `try`, so a throw from
either of the first two skipped the shutdown that stops this process leaking a
connection into every TTS engine on the phone — and `abandonAudioFocus`
dereferences `audioManager!!` and `audioFocusRequest!!`, both null if
`requestAudioFocus` failed at startup.

### The two exported activities any app on the phone could crash
`CheckVoiceData` and `GetSampleText` are `exported`, so a throw in either is an
"app has stopped" dialog raised by somebody else's intent. Both now always
`setResult` and `finish`. **`GetSampleText`'s `intent.getStringExtra` unparcels
the WHOLE Bundle**, so any app can send an extra carrying a class this process
cannot load and get `BadParcelableException`. **`CheckVoiceData` keeps
`CHECK_VOICE_DATA_PASS` on every path deliberately** — an empty list is a state
callers already handle, because this app answers with one in a cold process
(AutoTTS's `n.i(null, true)` loads nothing either); `FAIL` would be a NEW outcome
telling the caller to install voice data, and we declare no `INSTALL_TTS_DATA`
activity.

### THE BACKGROUND/FOREGROUND QUESTION IS SETTLED — AutoTTS HAS NOTHING WE LACK
*"jo background mein chalti rahti hai ... background foreground wali chij hai."*
The two manifests were listed component by component rather than remembered.
**AutoTTS declares no `BroadcastReceiver`, no boot receiver, no `JobService`, no
WorkManager and no second service of its own.** Its whole component list is:

    service    com.vnspeak.autotts.AutoTtsService          <- ours, attribute for attribute
    activity   CheckVoiceData / GetSampleText / NewSettingsActivity   <- ours
    activity   PlayCoreDialogWrapperActivity               <- the licence gate, carve-out
    activity   com.pairip.licensecheck.LicenseActivity     <- the licence gate, carve-out
    receiver   androidx.profileinstaller.ProfileInstallReceiver   <- androidx's own, merged
    provider   androidx.core.content.FileProvider          <- ours
    provider   androidx.startup.InitializationProvider     <- androidx's own, merged

The two `androidx` entries are contributed by those libraries' own manifests and
merge into ours the same way; the two licence activities are the standing
carve-out. Its `<service>` attributes match ours byte for byte, including the
three that are inert on a TTS service and are cargo in AutoTTS too. Its permission
list differs by exactly `com.android.vending.CHECK_LICENSE` and the
androidx-generated `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`. **So there is
nothing running in the background in AutoTTS that is missing here, and no
component to add. Do not re-sweep this.** (The one genuine difference is
`extractNativeLibs`: AutoTTS `false`, ours `true`, which is the deliberate
smaller-download choice recorded under APK size.)

## CLD3 IS GONE — CLD2 IS THE ONLY DETECTOR (owner decision, 2026-09-02)
*"cld3 library hai na, ham hata hi dete hain properly … jitna bhi cld3 ke saath juda
hua hai sab kuchh, A to Z … only CLD2 hi rakhna hai."* Done, and it is not a pause:
**do not reintroduce CLD3, its switch, its flag or its build inputs** without the
owner reversing this in writing. `tools/check/invariants.sh` #16 fails the build if
any `cld3*` / `useCld3*` / `NNetLanguageIdentifier` symbol reappears in the core or
the service, and a second check fails if `cld3`, `protobuf` or `protoc` reappears in
`CMakeLists.txt` or `build.yml`. Both are negative-tested in
`tools/check/selftest.sh`.

**What went, in one list.** The native detector arm (`cld3DetectRaw`,
`cld3FindLanguageGated`, `cld3TopNGated`, `isRomanisedTag`, `isCld3Unknown`,
`scriptOfLanguageCode`, `baseLanguageTag`, the squeeze gate, the `#define private
public` include wrapper); the **detect-context store and the span widening** that
existed only to feed it; the `useCld3` parameter on all three JNI entry points and
their Kotlin declarations; `useCld3Flag` and the `use_cld3` preference with its load
and persist; the Advanced-tab switch and its description; **nineteen CLD3 sources,
three generated protobufs and the whole protobuf runtime** from `CMakeLists.txt`;
the cld3 and protobuf clones and the protoc step from **both** CI jobs; and two
harnesses that existed only for it, `tools/verify/cld3span/` and
`tools/verify/isocodes/`.

**Why, in one line the owner earned by testing it for days:** CLD3 reads short
Devanagari at about 50%, a coin toss, and is wrong in both directions; CLD2 scores
24 of 25 on the same corpus at every length. The measurements that killed every
attempted fix used to be kept here in five long sections; they were cut on 2026-09-23 at
the owner's request (*"cld3 ka jyada description nahin chahie"*). The one-line verdict: below
about 80 bytes CLD3 is a coin toss between Hindi and Marathi and no threshold, re-rank,
padding or fallback fixes that, while CLD2 scored 24 of 25 on the same corpus. The full
record is in git history before commit that date.

**Two things got better on the way out, both measured, neither of them the point:**
- the detection path is now **12x faster on long text** — the latency harness reads
  3.9 ms for 60 paragraphs where CLD3 plus the widening read 47.3 ms;
- the APK loses the protobuf runtime, nineteen CLD3 translation units and a protoc
  download from every CI run.

**The CLD2 path is byte-for-byte what it was.** That is the one thing this change had
to guarantee and it is proven, not asserted: `tools/verify/segmenter/run.sh` is still
**identical over 163,296 cases** after the removal, and `check-all` reports no new
type errors.

## LATENCY: where it actually is, measured after CLD3 went (owner request, 2026-09-02)
*"latency bilkul aani hi nahin chahie."* Measured rather than guessed, and the
answer moved the work somewhere unexpected.

**The detector was never the problem, and the number that made it look like one was
the wrong number.** The latency harness repeats three fixed paragraphs, and the row
being quoted was 60 paragraphs = 10,620 characters. **That utterance cannot exist**:
`TextToSpeechService.SynthesisSpeechItem.isValid()` rejects anything over 4000
characters before `onSynthesizeText` is ever called. Measured against the sizes a
screen reader really sends, CLD2 alone, with `normalizeFancy` timed too because
`detectLanguageRuns` calls it per chunk:

| chars | chunks | segment | detect | fold+detect | TOTAL |
|---|---|---|---|---|---|
| **165** | 5 | 0.07 | 0.17 | 0.09 | **0.16 ms** |
| **334** | 7 | 0.04 | 0.18 | 0.22 | **0.26 ms** |
| **531** | 9 | 0.12 | 0.38 | 0.28 | **0.41 ms** |
| 1,758 | 29 | 0.29 | 0.91 | 0.86 | **1.15 ms** |
| 3,520 (the ceiling) | 55 | 0.33 | 1.27 | 1.25 | **1.58 ms** |

The owner's own logged utterances run 20 to 400 characters, so the real figure is
**a tenth to three tenths of a millisecond**. `normalizeFancy` costs nothing
measurable: its fast path returns immediately when the text carries no decorated
letter, which is almost always.

**THE REAL LATENCY WAS THE LOGGER, and it is about a hundred times the detector.**
`EasyVoiceLogger.writeLine` is a byte-for-byte port of AutoTTS's `c3.p.h`, which
opens the file, writes ONE line and closes it again, after calling `exists()` and
`length()` first. That is **five syscalls per line** — and one language switch
writes **32 lines** between `onDone` and the next `speak()`, on the main thread, so
roughly **160 syscalls with the next word already waiting**. The owner's own logs
measured that whole step at **15 to 44 ms**.

**The writer is held open now.** Measured on this container's NVMe, 32 lines:

    open/write/close per line   1.177 ms
    one held writer + flush     0.170 ms      7x

A phone's flash is slower and busier than an NVMe, so the real saving is larger
than 7x rather than smaller. **DELIBERATE DEPARTURE** from AutoTTS, on the same
footing as the two 50 ms `postDelayed` removals.

**The log file is byte-identical, and that is proven rather than claimed.** A
harness ran the old and the new implementation over the same 120 operations --
including random `clear()` calls and repeated rotations at a deliberately tiny cap
so rotation really fires -- and compared all four files (`easy_voice.log` and `.1`
`.2` `.3`) byte for byte. Identical on both trials. What changed is the open and
the close, not the durability: `flush()` still runs after **every** line, so a crash
or a kill loses no line a caller had already logged.

**Three places close the handle, and each is a real bug if it is missed:**
- **logging switched off** — otherwise the file stays open for the life of the
  process;
- **`clear()`** — the held writer carries its own offset, so writing through it
  after the file is truncated would leave a hole of NUL bytes where the old content
  was. It closes BEFORE truncating;
- **rotation** — the handle would otherwise keep writing to the renamed inode, and
  the new `easy_voice.log` would stay empty.

The rotation test is the in-memory byte count rather than two `stat` calls, seeded
from the real `file.length()` when the writer opens, so it is never an
underestimate and the file cannot grow past the cap unnoticed.

## APK size: it is CLD2's tables x two ABIs, not the code (measured 2026-09-03)
Owner: *"unused file unused code hata do jahan per bhi ho aur APK size kam kar do
aur koi tarkeeb laga R8 ki."* Measured rather than guessed, and the measurement
moves the answer away from R8 entirely.

**Baseline: build 818 is 3,837,769 bytes** (the release asset, from the API).
**The release APK could not be opened here** -- the GitHub download answers 403
through the egress proxy, and that is a policy denial, not to be routed around --
so the native side was measured by compiling the exact source list
`CMakeLists.txt` names, with the same `-Os -g0 -fvisibility=hidden
-ffunction-sections -fdata-sections`, and summing `.text + .rodata`:

| object | bytes |
|---|---|
| **`cld2_generated_quadchrome_16`** | **814,971** |
| `cld_generated_cjk_uni_prop_80` | 75,077 |
| `cld2_generated_deltaoctachrome` | 70,227 |
| `getonescriptspan` | 61,011 |
| `generated_language` | 38,990 |
| the other 19 objects together | ~100,000 |
| **CLD2 total, per ABI** | **1,160,930** |

So **one quadgram table is 70% of CLD2, CLD2 is ~1.11 MB per ABI, and the APK
ships TWO ABIs** (`armeabi-v7a` + `arm64-v8a`). The native libraries are most of
the download; the Kotlin is not where the size is.

**THE TABLE CHOICE WAS REVERSED BY THE OWNER ON 2026-09-08 -- THE APP NOW BUILDS
THE FULL SET.** This paragraph used to say we build the SMALLEST of CLD2's five
quad tables and must never change it. That is no longer true and the reasoning
it rested on was incomplete, so read the CMakeLists comment for the current
story. In short:

    compile.sh      quadchrome_16 + deltaoctachrome + distinctoctachrome
                    + score_quad_octa_2 + cjk_delta_bi_4        <- was ours
    compile_full.sh quad0122 + deltaocta0122 + distinctocta0122
                    + score_quad_octa_0122 + cjk_delta_bi_32    <- is ours now

They are a matched SET and must be swapped together; the score and CJK-delta
tables are built for their quad table. **Both quad tables define exactly the
same two public symbols** (`CLD2::kQuad_obj`, `kQuad_obj2`), so this is a
file-list change and no C++ moves -- verified with `nm -C --defined-only`, not
assumed.

**What it buys, from CLD2's own evaluation files** (`docs/evaluate_cld2_small_
20140122.txt` and `docs/evaluate_cld2_large_20140122.txt`, same corpus, same
date): **82 languages to 183**. The extra hundred are the ones the QUADGRAM
scorer needs a bigger table to name -- Frisian, Breton, Corsican, Luxembourgish,
Occitan, Maori, Samoan, Xhosa, Shona, Wolof, Kurdish, Pashto, Sindhi, Tajik,
Kazakh, Uzbek, Turkmen, Uighur, Tatar, Bashkir, Mongolian, Sanskrit and the
rest. Accuracy on the languages both sets already had is equal or better
(Bihari 0.7769 -> 0.8541; Arabic and Bengali reach 1.0000).

**It does NOT change the script-defined languages, and that correction matters.**
Gujarati, Tamil, Telugu, Kannada, Malayalam, Punjabi, Oriya, Sinhala, Khmer,
Lao, Georgian, Armenian and the rest are decided by their Unicode SCRIPT, never
by the quad table -- CLD2's README says so and our own `SCRIPT_FIXED_LANG`
ladder is that same rule. They worked before this change and are untouched by
it. They are missing from the small evaluation file only because that run did
not cover them, which is why that file's 82 counts quadgram-scored languages
rather than what the build can detect. **Do not read a language's absence from
that file as "the compact build cannot detect it".**

**What it costs, measured by compiling both sets with the project's own flags
and reading the object sizes:**

| | bytes | per ABI |
|---|---|---|
| compact tables | 951,416 | 0.91 MB |
| full tables | 6,103,648 | 5.82 MB |
| **delta** | **+5,152,232** | **+4.91 MB** |

and the APK ships TWO ABIs, so about **+9.8 MB uncompressed**. This is the one
change in the project that makes the download substantially bigger, and it sits
directly against the earlier "APK size kam kar do" request -- the owner asked
for the full detector knowing the tables are what the size is.

**Latency is unaffected, and that was measured rather than hoped.**
`tools/verify/latency/run.sh` links the REAL core and reads its source list from
`CMakeLists.txt`, so it compiled exactly what the app compiles:

    chars   3,520 (the ceiling)   1.38 ms   (compact was 1.58 ms)
    chars     165                 0.17 ms   (compact was 0.16 ms)

within noise in both directions. A bigger table is a bigger lookup, not more
work. `tools/verify/segmenter/run.sh` is still **IDENTICAL over 163,296 cases**,
which it must be -- it slices the core above `buildMixChunks` and never links a
table.

**To go back**, swap those five names in `CMakeLists.txt` for `compile.sh`'s and
change nothing else.

**What was actually changed, and what was deliberately NOT.**
- **R8 full mode is now stated** in `gradle.properties` instead of inherited from
  the AGP default. It changes nothing today (AGP 9 defaults it true) -- it is
  there because `proguard-rules.pro` is WRITTEN for full mode
  (`-allowaccessmodification`, `-repackageclasses ''`) and would quietly stop
  paying for itself if a default ever flipped. The comment in that file used to
  claim gradle.properties said so; now it does.
- **Kotlin's `Intrinsics` null checks are stripped.** Every public Kotlin function
  with a non-null parameter carries a `checkNotNullParameter` call plus its
  parameter-name string, and R8 does not remove them on its own even in full mode.
  Safe here for a reason rather than by hope: the framework entry points all
  declare their parameters **nullable**, so no check is generated for them, and
  the JNI boundary is the only other source of a null -- every entry point in
  `tts_engine_core.cpp` returns `NewStringUTF`/`NewObjectArray` and cannot return
  null, with a `try/catch` around every Kotlin call into it besides.
- **`android.util.Log` is NOT stripped, and that was a measurement, not a
  preference.** It is the obvious next `-assumenosideeffects` line and it is
  wrong here: `EasyVoiceLogger` itself calls `Log.e`/`Log.w` **and
  `Log.getStackTraceString`**, which is what puts a stack trace INTO
  `easy_voice.log` -- the file the owner shares when reporting a bug. Stripping it
  would delete that trace and save nothing worth having, because the message
  strings are built by our own code and handed to `EasyVoiceLogger`, so they stay
  in the APK either way. There is a comment in `proguard-rules.pro` saying so.

**THE ONE BIG LEVER IS THE DOUBLE ABI, AND IT IS THE OWNER'S CALL** because it
changes what gets published, so it was not done unilaterally. Three shapes:
an **AAB**, which is what a Play Store listing needs anyway and lets Play deliver
one ABI per device; **ABI splits**, which publish two APKs and mean picking the
right file; or **dropping `armeabi-v7a`**, which is the smallest change and takes
32-bit-only phones away -- the same kind of cost as raising `minSdk`, which this
project has always refused.

**The unused sweep came back nearly empty, which is the real answer to "unused
hata do".** Every `res/` file and every `values/` entry is referenced; no Kotlin
declaration is unused (the one apparent orphan, `marketIntent`, is a local read
on the next line); no `static` in the native core is uncalled. Two real findings:
`abbreviateEngineNameFor` was a pure pass-through to a `private` function in the
same file, so the private modifier went and the wrapper with it; and **five tool
files nothing runs** were deleted -- `tools/check/ktown.py` (superseded by the
metric `kotlin-typecheck.sh` computes inline), `tools/autotts/extract_method.py`,
`tools/autotts/showskel.py` + `skelmod.py` (showskel imports skelmod and nothing
imports showskel; `cmp_versions.py` imports neither), and
`tools/verify/normalizer/cpp/e2e.cpp` (`run.sh` builds only `sweep.cpp`).
**`Norm.java` in that same harness LOOKS orphaned to a grep and is not** -- the
script copies `java/*.java` and runs `java Norm`. None of this touches the APK;
tools are not shipped.

## Easy Voice is STANDALONE now, and About is the first thing that shows it (owner, 2026-09-03)
*"kya donon mein jo nahin hai uski jarurat padegi? Agar uski jarurat hamare mein
pad sakti hai to hamare mein dalne mein koi harj nahin hai. Hamara alag hi
proper, hamara standalone hai."*

**What this changes, and what it does NOT.** It is a standing permission to ADD
things AutoTTS has no counterpart for, when the app needs them. It is **not** a
repeal of rule 5: anything AutoTTS *does* have is still mirrored exactly, and
detection, the service and storage are untouched. The test is "AutoTTS lacks it
and we need it", never "AutoTTS has it and I would do it differently".

### The About screen
Asked for in the same message: an **About section at the very top of the
Advanced tab**, and tapping it shows the license and everything else. The
developer is **Sachin Baria**.

`AboutActivity` / `AboutScreen`, a separate screen for the same reason Languages
and Mode settings are screens: the license notice is long and the Advanced tab
is already the longest thing in the app to swipe through. Its content is in the
order the owner gave:

    About                          (SectionHeader -- names the SCREEN)
    Easy Voice                     (headlineSmall -- the app's name)
    Build number: <n>
    Version: <name>
    Developer: Sachin Baria
    Copyright (c) 2026 Sachin Baria. All rights reserved.
    Open source licenses           (SectionHeader)
    the Apache 2.0 line, CLD2, AOSP/Jetpack, the verbatim notice
    [Apache License 2.0]  [CLD2 on GitHub]      side by side, last

**Three things the owner sent it back for on 2026-09-03, all fixed. Do not undo
them:**
1. **The first heading names the SCREEN, not the app.** It said "Easy Voice",
   so heading navigation opened on the app's name, which reads as content --
   *"vah vahan per developer ke upar aa hi nahin raha hai, jaise aur screen mein
   heading aati hai"*. Every other screen's first heading names the screen
   ("Languages", "<Mode> settings"), and About now does too. The app's name sits
   under it as a `headlineSmall` title, which is what it actually is.
2. **The two link buttons are SIDE BY SIDE, never stacked** -- *"button ko upar
   niche nahin, baju mein karna hai"*. It is the `Row` + `weight(1f)` +
   `spacedBy(8.dp)` shape Import/Export and Share logs/Clear logs already use.
   **They carry NO icons**, which is the app's own recorded rule for a row of
   buttons: at a compact width half the row leaves about 112dp for the label,
   and 24dp of icon plus 8dp of padding overflows it. That is also why the
   labels are short -- "Apache License 2.0" and "CLD2 on GitHub" -- and
   `ic_open_in_new.xml` was deleted with them, since nothing referenced it any
   more.
3. **The AOSP/Jetpack line moved UP.** It was one run-on sentence stranded
   *below* the buttons, so the page ended on a footnote instead of on its
   actions. It is a licence entry like CLD2's, so it now reads like one and sits
   beside it, and the buttons are last.

**The licence text comes from CLD2's OWN repository, not from the old Licenses
tab.** The first version of this screen reused the wording recovered from the
generator in commit `a4dc250`; the owner rejected that the same day -- *"licence
info ... repository se dekhna chahie ... jo CLD2 ki repository hai vahan se
uthana chahie ... purana wala ko aapko nahin dekhna chahie"* -- so it was written
again from `github.com/CLD2Owners/cld2`, which is what `build.yml` clones. What
was read there, and what each thing settled:

| in the repo | what it gave the screen |
|---|---|
| `LICENSE` | the Apache 2.0 text, **byte-identical** to our clone's copy (`diff` clean) |
| `README.md` | the name, the author line **Dick Sites (dsites@google.com)**, and "These **83** languages are detected" |
| every `.cc` / `.h` header | `Copyright <year> Google Inc. All Rights Reserved.` plus the Apache notice |
| **`NOTICE`** | **does not exist -- HTTP 404** |

Two things that only reading the repo could have told us:
- the copyright line is **"2013, 2014"**, not 2013 alone. Of the 24 CLD2 files
  `CMakeLists.txt` compiles, 21 headers say 2013 and **three say 2014**
  (`cld2_generated_quadchrome_16`, `cld2_generated_deltaoctachrome`,
  `cld2_generated_distinctoctachrome`). The old wording said 2013 only.
- there is **no `NOTICE` file**, so Apache 2.0 section 4(d) asks us to reproduce
  nothing extra; the copyright line plus a pointer to the License is the whole
  obligation.

The two Apache paragraphs on the screen are the notice **verbatim**, exactly as
it sits at the top of every CLD2 file we compile and in the LICENSE's own
appendix. **Do not paraphrase them** -- being verbatim is the point. The screen
also carries a button to the repository itself, because that is where the code
comes from, and a line for AOSP/Jetpack, whose headers were checked the same way
(`Copyright <year> The Android Open Source Project` plus the same notice, read
from `androidx/androidx`; note androidx has no root `LICENSE` -- that URL is a
404, the headers are the source of truth).

**The licence section is COMMERCIALLY load-bearing -- its heading AND its
first sentence (owner, 2026-09-03).** The heading is **"Open source licenses"**,
not "License": on a paid listing a section called "License" sitting above an
Apache 2.0 notice invites the reader to think the APP carries that licence, while
this name says plainly that the licences below belong to the open source PARTS.
It is also what a store listing's own section is normally called. The owner is preparing a **PAID** Play Store listing and asked
about this line before anything was implemented -- *"main isko purchase rakhna
chahta hun ... yah text mere khyal se thoda sahi nahin hai"*. They were right. It
read:

    Easy Voice is built on open source work, and all of it is used under
    the Apache License, Version 2.0.

Three things wrong with it, all of which matter only once money is involved:
- **"all of it" reads back to "Easy Voice"**, so the sentence could be understood
  as putting the WHOLE APP under Apache 2.0. That is false, and on a paid app it
  is a statement working directly against the thing being sold.
- **"built on open source work"** invites the reader to assume the app itself is
  open source, and therefore obtainable free somewhere else.
- **nothing in the section said who owns Easy Voice**, so there was no line drawn
  between our code and the components we merely include.

It now reads *"Easy Voice itself is proprietary software. The third-party
components below are open source, and each one is used under the Apache License,
Version 2.0."* **Do not shorten it back to something friendlier.**

**Selling it is NOT a licence problem, and that was checked at the source rather
than assumed.** Apache 2.0 section 2 grants a *"perpetual, worldwide,
non-exclusive, no-charge, royalty-free, irrevocable copyright license to
reproduce, prepare Derivative Works of, publicly display, publicly perform,
**sublicense, and distribute** the Work"*, and section 4 imposes exactly four
conditions -- (a) give recipients the licence, (b) mark modified files, (c) keep
the copyright and attribution notices, (d) reproduce `NOTICE` **if the work has
one**, and CLD2 has none. Nothing anywhere forbids charging. The About screen
already satisfies all four.

**The AutoTTS question was raised once and the owner has decided.** Told plainly
that this app's code was written from AutoTTS's decompiled source and that a paid
listing raises a copyright and Play-policy question worth a lawyer's hour, the
owner answered: *"mujhe usse koi fark nahin padta hai kyunki humne khud likha hai
to hamara hi ho gaya ... uske liye hamen kuch likhne ki jarurat nahin hai."*
**That is their call and it is settled -- do not add an AutoTTS credit, notice or
attribution anywhere, and do not raise it again unless the owner does.**
(`autotts_reference/` is repo-only and has never been part of the APK.)

**Two details that are load-bearing, not style:**
- **The Advanced tab's "Information" section is GONE, folded into About.** It
  showed Build number and Version at the bottom; About now shows both, and
  leaving the old section would make a screen reader meet the same two facts
  twice on one tab. Nothing was lost -- it is the same `PackageManager` read,
  moved. (It was AutoTTS's `c3.k:1187-1188`; this is a UI departure under the
  carve-out. Say so if it should come back.)
- **The header says "About" and the button says "About Easy Voice", on purpose.**
  ATF's `DuplicateSpeakableTextCheck` warns when two elements share a speakable
  name and either is clickable, which a header reading "About" directly above a
  button reading "About" is exactly. Do not "tidy" them to the same string.

Two new icons, both fetched verbatim from `google/material-design-icons`
(`src/action/info` and `src/action/open_in_new`); `ic_open_in_new` is
`autoMirrored` because it is directional. `AboutScreen` is covered by
`AccessibilityChecksTest.aboutScreen`, so the emulator job checks its contrast,
label and touch target on every run.

## The half-done sweep, and the AOSP TTS class read end to end (owner request, 2026-09-02)
*"jo bhi function mein jo bhi jagah per aadha adhura lagta hai … completely fix
karo"*, *"sab kuchh static rakho … preferences wala sahi nahin rahta"*, and
*"TTS wala jo class hai … properly uske bare mein sab kuchh nikalo"*. Three
findings, all fixed; the rest of the sweep is recorded so it is not redone.

### 1. The empty-text flush still had the `isSpeaking()` race — FINISHED
The `onStop` fix of earlier the same day dropped
`f.get(i3).g().isSpeaking()` from the stop path, and the note here said the
**other** `stopAllTts` site was *"left alone deliberately"* because it was a
different trigger. That was the half-done thing.

`q0(FALSE)` at `AutoTtsService:1886` carries the identical guard on the identical
race: `isSpeaking()` is a binder query into another app's engine and answers
FALSE in the window between our `speak()` and that engine really starting. And
this is the path a screen reader takes when it interrupts with an **empty
utterance**, which is how TalkBack flushes — so landing in the window meant the
flush never happened and the previous phrase carried on. Same defect, same
evidence, same fix, and it is a **DELIBERATE DEPARTURE** on the same footing.
`speak("", QUEUE_FLUSH, null, null)` on an idle engine is harmless: it flushes an
empty queue, and the null utterance id means AOSP dispatches no callback for it.

### 2. A guard of ours that could only ever do harm — REMOVED
`onLoadLanguage` tested `&& ::prefs.isInitialized`. AutoTTS's `d0` has nothing of
the sort, and had it ever been false this method would have reported the language
**available** and loaded **no voice at all**, silently. It also cannot be false:
AOSP's own `TextToSpeechService.onCreate` **ends** with

    onLoadLanguage(defaultLocale[0], defaultLocale[1], defaultLocale[2]);

so the earliest possible call is our own `super.onCreate()`, six lines after
`prefs` is assigned, and no binder call can arrive before `onCreate` returns.
AutoTTS's `onCreate` has the same shape — logger, version log, `super.onCreate()`,
and only then `e0()` / `n.o()` / `n.q()` — so at that first call BOTH apps see an
empty language list and answer LANG_NOT_SUPPORTED. Parity, not luck.

### 3. Statics: already complete, and now ENFORCED rather than asserted
Every settings flag is read from preferences exactly **once**, in the service's
`loadAllSettings`, and every Advanced/Modes/Voices control reads and writes
`EasyVoiceTtsService.<flag>` directly. `getReadingMode`/`setReadingMode` look
like preference accessors and are not — they read and write
`EasyVoiceTtsService.modeInt`. So the answer to *"sab kuchh static rakho"* is
that it already is; what was missing was anything stopping it from drifting back.
**`invariants.sh` #4b** now fails the build if any screen calls one of the
sixteen settings accessors, negative-tested in `selftest.sh`. Written up as
`docs/INVARIANTS.md` #4b.

### What the AOSP read produced, so it is not redone
`TextToSpeechService.java` and `TextToSpeech.java` were read against our service
method by method. **The override surface matches AutoTTS exactly**: fourteen
overrides including `onTaskRemoved` (both just call super) and all five
`UtteranceProgressListener` members including the API-21 `onError(id, code)` and
`onStop(id, interrupted)`; `onGetFeaturesForLanguage` is overridden by neither.
`onStartCommand` returns 1 = START_STICKY in both.

Four contracts checked and clean, so **do not re-audit**:
- *"the engine must NOT hold on to the callback or call any methods on it after
  the method returns"* — `callback` is a **parameter** captured by the listener
  closure, never a field, and `onSynthesizeText` is still parked on `syncLock`
  while those callbacks run. A late callback after the wait is released is
  AutoTTS's shape too, and AOSP's `PlaybackSynthesisCallback` answers `ERROR` and
  does nothing once stopped.
- *"return values HAVE to be consistent with onLoadLanguage"* —
  `onLoadLanguage` literally returns `onIsLanguageAvailable`'s result.
- **the wait cannot be orphaned by service death**: `SynthHandler.quit()` calls
  `current.stop()` → `stopImpl()` → `synthesisCallback.stop()` **and**
  `TextToSpeechService.this.onStop()`, so `onDestroy` releases it. Our
  `super.onDestroy()` is last, as AutoTTS's is.
- **`d0`'s `variant.contains("autotts.") && n3 == 2` branch is dead**, like the
  `n3 == 1` / `n3 == 2` blocks already recorded: `onIsLanguageAvailable` answers
  only 0 or −2.

Two more pieces of AutoTTS dead code confirmed and left dead on purpose:
`AutoTtsService`'s static field **`m0`** (assigned by `onLoadVoice`, read
nowhere — not to be confused with the *method* `m0(String)` at :1503) is our
`lastLoadedVoiceName`, now carrying that explanation; and `k0.h` is
`wrapper.audioAttrSet`, one-shot per engine under `if (!Y || h) break`, which is
byte for byte our `if (isForceAccessibility && !wrapper.audioAttrSet)`.

**Mechanical sweeps that came back empty**, so there is nothing else of this kind
to find: no `TODO`/`FIXME`/"for now"/"not implemented" anywhere in the app
sources; every Kotlin declaration is referenced (the only apparent orphans are
framework overrides); every `static` in the native core is called; and the single
`(void)` cast is `disableAdvancedDetection` in `buildMixChunks`, inert by design
and verified at the line.

## The sliders: a swipe moves 5, the buttons move 1 (owner request, 2026-09-02)
*"TalkBack se slider ko badhate hain ghatate hain to 5% 5% nahin badh raha hai,
aage piche ho jata hai"*, and *"increase decrease button se to ek-ek percent hi
aage badhna chahie"*. Both fixed in `ValueSlider` (`VoiceScreen.kt`). Speed,
Volume and Pitch are percentages -- 100 is the engine's own rate -- so one unit
IS one percent, which is what makes "5%" and "one percent" the same vocabulary.

**Why it drifted, read from the delegate rather than guessed.** Compose turns a
screen-reader swipe into a value ITSELF, without asking the component:

    var increment = if (rangeInfo.steps > 0) (max - min) / (rangeInfo.steps + 1)
                    else (max - min) / AccessibilitySliderStepsCount   // = 20
    return setProgressAction.action?.invoke(rangeInfo.current + increment)
        -- AndroidComposeViewAccessibilityDelegateCompat, ACTION_SCROLL_FORWARD

A continuous slider therefore moves by a **twentieth of its range**: 24.5 for
Speed (10..500), 4.5 for Volume (10..100), 9.5 for Pitch (10..200). Not one is
a whole number, and the value we keep is an `Int`, so `onValueChange`'s
`toInt()` threw the half away every single time:

    100 -> swipe up -> 124 -> swipe down -> 99

That is the "aage piche" exactly -- up and back down does not return -- and it
is why the step the owner heard alternated between four and five.

**The fix is to answer the action ourselves**, with `setProgress` in the
semantics block we already pass through `modifier`. **That block overrides the
component's own, and here is why it does**: `LayoutNode.calculateSemantics-
Configuration` walks `nodes.tailToHead(Nodes.Semantics)` writing every node into
ONE shared config, so the modifier nearest the head -- the FIRST in the chain,
which is ours, since Slider does `modifier.<...>.sliderSemantics(state, enabled)` --
is written last and wins. (The older `collapsePeer` path agrees from the other
end: it keeps the value already present, and ours is collapsed first.) Slider's
own `progressBarRangeInfo` is deliberately left alone; the delegate needs it to
offer the scroll actions at all.

A swipe now steps to the next multiple of 5, so it is exactly 5 in both
directions and always lands on the same grid whatever the buttons did in
between. Verified over every value of all three sliders: every step is 5, and
up-then-down returns. The buttons step by 1.

**Setting `steps` on the Slider is the obvious alternative and is wrong twice**:
`SliderState.value`'s setter snaps to the nearest tick, so it would quietly
round away the single percent a button had just added, and the default track
draws a tick mark per step -- 98 of them on Speed. Do not "simplify" to it.

Voice Access asking for a specific value is still honoured exactly; the
platform's increment is compared only to tell the two kinds of call apart, and
nothing depends on it being any particular size.

## READ THESE BEFORE ANYTHING ELSE
Four documents were written on 2026-08-26 so that a session does not have to
reconstruct the same knowledge every time. They are short and they are the fastest
route into the code:

| file | what it answers |
|---|---|
| `README.md` | what the repo is, where things are, how to change one |
| `docs/ARCHITECTURE.md` | one utterance from the system to the speaker, stage by stage — **start here to find the code that owns a symptom** |
| `docs/AUTOTTS_MAP.md` | every AutoTTS class and method and its counterpart here, with what is verified and how |
| `docs/INVARIANTS.md` | thirteen rules that must hold, each one there because breaking it caused a real bug |

`tools/README.md` covers the checks and the four proof harnesses.

## THE SOURCE IS CHECKED IN NOW (2026-08-26) — there is no generator
**Do NOT reintroduce one.** Every Kotlin, C++, XML and Gradle file used to be embedded
as Python string literals inside `ci/generate.py`, which CI ran to materialise the tree.
That is gone. `app/`, `build.gradle.kts`, `settings.gradle.kts` and `gradle.properties`
are ordinary files; **edit them with `Edit`**, and `git diff` shows the real change.

What went with it, and must not be resurrected:
- **`blocks.py`** — the string-splicing tool that was the only safe way to edit a
  `write_source` block. It had already swallowed a whole file once.
- **`gentree.py`** — materialised the tree into a scratch dir.
- the **"Generate Complete Project"** step in `build.yml`.

Proved before deleting, not assumed: `ci/generate.py` parsed to 67 top-level statements
with no conditional, no environment read and no computation; two runs under different
environments produced byte-identical trees; and the 62 checked-in files were each
compared byte for byte against the generator's output.

**The 500 KB ceiling that forced the generator out of `build.yml` no longer applies to
anything** — the workflow is 11 KB and has nothing in it that can grow. The rule is
recorded in `docs/INVARIANTS.md` #12 for the day someone is tempted to inline something
again. In short: GitHub's limit is **512,000 bytes per workflow file**, and over it a run
is created and numbered but **never parsed** — queued forever, zero jobs, no
`startup_failure`, and cancel answers HTTP 500. It cost two debugging sessions.

**One thing genuinely lost.** Three launcher drawables were spliced from a shared
`launcher_mark` literal, so editing one changed all three. They are independent copies
now; change them together by hand.

## Navigating the two big files (2026-08-26)
`tts_engine_core.cpp` and `EasyVoiceTtsService.kt` each carry a table of contents:

    grep -n "^//  [A-Z]"   app/src/main/cpp/tts_engine_core.cpp
    grep -n "^ *//  [A-Z]" app/src/main/java/com/sachinbaria/easyvoice/EasyVoiceTtsService.kt

Every banner names the AutoTTS counterpart of the section under it, and the ones over
proven code say which harness proves it. Inside `onSynthesizeText` the five mode
branches are marked too — that method is 571 lines and was the hardest thing in the
project to navigate.

**Three dead things were deleted from the native core at the same time**, all verified
by grep to have no caller and all already dropped by the compiler at `-Os`:
`scriptLangForCp` (65 lines — a *third* copy of the code-point ladder, sitting right
after `processDirect` and looking exactly like live code; the live port of `a.b`/`a.d`
is `familyForCp`), `isEmojiJoiner`, and four forward declarations that declared nothing.
The one forward declaration that IS load-bearing — `currentLanguageHints`, called 1,288
lines before it is defined — stays and now says so.

**Neither file was split.** The Kotlin cannot be: Kotlin has no partial classes, and
almost every member of `EasyVoiceTtsService` touches instance state, so a split would
mean rewriting call sites rather than moving text. The C++ could be, and there is a
worked plan for it — but it needs headers, internal-linkage changes and a CMake edit,
and none of that can be verified without an NDK build. Do it when a build is available
to check it, not before.

## Local validation before every push
    tools/bootstrap.sh          # once per container: android.jar, kotlinc,
                                #   the Compose plugin and the androidx classpath
    tools/check-all.sh          # ~1 min, everything static
    tools/verify/*/run.sh       # the behaviour proofs, when you touch what they cover

**Accessibility is checked in CI, not here.** `app/src/androidTest/.../AccessibilityChecksTest.kt`
runs Google's Accessibility Test Framework — the engine behind Accessibility Scanner — over
every screen, and catches the four mechanical things this document has been computing by
hand: missing labels, colour contrast, touch target size and traversal order.
`enableAccessibilityChecks()` needs **API 34** and is a no-op under Robolectric, so it runs on
an emulator in the workflow's **`accessibility` job**. **That job failing fails the run.** It is
a separate job only so it runs in *parallel* with the APK build; an accessibility regression is
a real defect and is to be fixed, never tolerated because the APK happened to build. Do not add
`continue-on-error`. It still cannot judge whether a label is the *right* label — INVARIANTS
#6, #7, #9 and #18 are a careful read and the owner's ear.

`tools/check-all.sh` runs, cheapest first: `ktcheck` (structure), `ktresolve` (our own
call signatures), `ktimports`, `xmlcheck`, `cpp-syntax.sh`, and `kotlin-typecheck.sh`.

**That last one changed completely on 2026-09-09 and the old advice is now wrong.**
It used to report ~1,254 errors, none of them meaningful, and had to be judged by the
NEW error texts alone. With Full network access it resolves androidx, generates `R`,
runs the Compose compiler plugin and reports **0** — so the count is real, and **any new
error fails the run**. It prints which of its two modes it is in on every run; see
"THE LOCAL CHECK NOW RESOLVES androidx" below for both, and for why REDUCED never fails.

Running it with no real `android.jar` at all would be worse than useless: kotlinc then
checks **nothing** at `android.*` call sites, which is how a wrong trailing lambda once
reached CI — and the same was true of androidx, which is how build 827 failed.

`kotlin-typecheck.sh` still understands the old layouts — it reads a baseline from real
files, else `ci/generate.py`, else the generator inlined in `build.yml` — so a baseline
from before 2026-08-26 still works.

**The local `kotlinc` now MATCHES the project (2026-08-27).** `tools/bootstrap.sh` pins
**2.4.10**, the same Kotlin the build uses, so the local check finally sees what CI sees;
it used to be 1.9.22, which could not diagnose anything Kotlin 2.x specific. The
Compose-migration note far below still says 1.9.22 / Compose Compiler 1.5.10 /
BOM 2024.02.00 — that is a record of the migration, not current fact.

**Moving to K2 broke a checker silently, and it is worth knowing why.** Kotlin changed the
wording of its most common diagnostic:

    K1 (1.9.22):  unresolved reference: androidx
    K2 (2.4.10):  unresolved reference 'androidx'.

`kotlin-typecheck.sh`'s "our-own-name unresolved refs" metric grepped for the K1 form, so
after the bump it matched **nothing** and read 0 where it had read 9 — a checker going
blind, dressed up as an improvement. It matches both forms now, and it carries a guard: if
the compiler reports unresolved references at all while the pattern matches none of ours,
the script fails and says the wording has changed. Negative-tested both ways.

## HARD RULES (NEVER violate)
**Rules 5-8 (AutoTTS parity, CFR first) are SUSPENDED (owner, 2026-11-03: *"Ham bilkul ab auto TTS wala Tarika Kuchh Nahin apna hai ... Apna dimag lagaenge"*).** Design changes are ours now; measure them instead. Rule 6's spirit stays: no guesswork -- every change is measured or read at the source.
1. **NEVER build/push without explicit user request**
2. **Fix #16 (Disable engine handling) — IMPLEMENTED 2026-07-10** (user override: "exactly AutoTTS"). `m.o()` (in `m.c` and not disabled, **no engine test**) is what `clsCLD2.b` accepts a detection with and what `a.e(cp, m.f)` filters by; on our side that is the `detectOk`/`enabledOk` arrays handed to the native detector. The auto and mix span resolution use a *different* test — `M(lang)` empty or `"Disable"` — which is `isLangRoutableRaw`. Do not merge the two. Dual mode untouched (type-based, no k.o). Previously set-aside; no longer.
3. **Always develop on branch `claude/yaml-file-nk3czh`**
4. **After every push, manually trigger GitHub Actions** (workflow_dispatch, workflow ID: 262884892)
5. **ZERO OWN DECISIONS — fix EXACTLY like AutoTTS, always. This is the #1 rule, blink on it every single edit.** I have NO independent decision, EVER. The user has said this many times; never make them say it again. Concretely:
   - NEVER add anything AutoTTS does not have, and NEVER remove/change anything AutoTTS has — no matter how "small", "big", "cosmetic", or "internal".
   - FORBIDDEN justifications for diverging: "minimal risk", "behaviorally same", "cosmetic/inaudible", "already equivalent", "defensive", "robustness", "hardening", "prevents a hang/leak/stray", "efficiency", "cleaner", "safer", "structural necessity". If AutoTTS does X — even if X looks like a bug — do EXACTLY X. If AutoTTS does NOT do Y, do NOT do Y.
   - Before ANY behavioral edit: find the exact AutoTTS source, and mirror it byte-for-byte / field-for-field / order-for-order (UI strings, control flow, defaults, method calls, side effects, everything).
   - Saying "already fine" / "inaudible" / "I'll leave it (my decision)" without a full AutoTTS source match IS a violation.
   - Past self-inflicted violations already reverted (commit 3b02624): multilingual whitespace-chunk skip, multilingual empty→emptyList, speakRunnable stop-guard, initAllTTS restoringIndex reset, RestoreInitListener captured-idx guard, restoreEngine field pre-clearing, bindEngineKeepAlive in restore-listener. Do not reintroduce this class of "improvement".
   The user's decision IS AutoTTS's actual behavior; there is no other source of truth.
6. **NO GUESSWORK, ANYWHERE (user rule, 2026-07-29). Every line must trace to AutoTTS source.**
   - I may NEVER "infer", "assume", "reason that it is equivalent", or fill a gap from what seems
     sensible. If I have not SEEN the exact AutoTTS code for a behaviour, I do not write that
     behaviour — I go and find it (CFR → smali → arm64 disassembly of the `.so`).
   - "Behaviourally equivalent", "same outcome either way", "unreachable in practice",
     "redundant but harmless" are NOT reasons to keep my own version. Write what AutoTTS writes.
   - This covers the WHOLE app, every mode (none/dual/auto/google/mixed/multilingual), the
     service, the native code, the UI, the manifest and the resources — not just the parts under
     discussion.
   - Where I previously guessed and later verified, the verification must be recorded (commit
     message or `autotts_reference/ANALYSIS_5.7.7.10_mix.md`) so it is never re-guessed.
   - Known past guesses, all since replaced by verified ports: span cap (now confirmed
     `mov w3, #0x80` = 128), the multilingual latin flag (now `script == 1`), the emitter's
     merge/cap-stretch, `y.g`'s defType, the mix two-stage fallback, `a.c` vs `a.b` selection.
7. **CFR FIRST, SMALI ONLY AS FALLBACK (user rule, 2026-07-29).** Reading order is fixed:
   - **Always start with the CFR `.java` files** in `autotts_reference/decompiled_java/`. Read the
     WHOLE relevant file(s) — all methods, big ones included, unfiltered, byte-by-byte.
   - **Fix everything that CFR alone makes clear.** CFR's accuracy is very high; do not second-guess
     it or go hunting in smali "just to be sure". That wastes the pass and is what the user objected to.
   - **Open smali ONLY when CFR is actually broken or unreadable** for that specific spot — e.g.
     `** GOTO lblNNN`, `// 2 sources`, `** continue`, `ConfusedCFRException`, an obviously wrong
     `varX = varY` alias, or a control-flow shape that cannot be understood as written.
   - When CFR *is* clear, smali is not needed and must not be the basis of the fix.
   - Practical note: CFR often renders as ONE expression what smali scatters across many `cond_*`
     labels (e.g. the onSynthesizeText mode gate) — that is precisely why CFR comes first.
   - Regenerate CFR with the commands in `autotts_reference/README.md`; for stubborn methods add
     `--forcetopsortnopull false --aexagg true` before falling back to baksmali.

8. **HOW RULE 7 IS ACTUALLY EXECUTED (added 2026-07-29 after the user caught me skipping it).**
   The failure mode is not disagreeing with the rule — it is starting to EDIT before the CFR
   read is finished. So the order is mandatory and has no shortcut:
   1. **List the chain first.** Name every CFR file and every method the feature touches
      (the fragment method, the layout XML, the strings, every helper class it calls, and the
      service fields it writes). Write that list down before touching an editor.
   2. **Read all of it in CFR.** Whole methods, no filtering, including the ones that look
      boring. Aliases like `CheckBox cb = findViewById(...)` followed by `other.setChecked(...)`
      are exactly the bugs worth finding — CFR shows them plainly.
   3. **Only then edit.** No file is modified until step 2 is complete for the whole chain.
   4. **Smali is a last resort, and the reason gets recorded.** Allowed only when CFR itself
      says it failed (`ConfusedCFRException` / "Decompilation failed") or renders something
      unreadable. If a smali trip only confirms what CFR already showed, that is a wasted pass
      — say so in the commit so it is not repeated.
   Violations to date: went to smali for `c3.j.R2()` although CFR had already rendered the
   `object` / `checkBox` alias correctly; began editing the Advanced tab before finishing the
   CFR read of `j.E2/G2/H2/J2/M2/N2/B2/P2/Q2`, `c3.t`, `c3.u`, `c3.b0`.

9. **NEVER call `AskUserQuestion` (user rule, 2026-08-06).** The option cards it renders got
   stuck in the user's chat, kept reappearing with a submit button, and blocked them from
   typing. It is denied in `.claude/settings.json` and `~/.claude/settings.json`, but those
   are gitignored/ephemeral, so this rule is the durable record. If something genuinely needs
   the user's decision, ask it as one plain sentence in the reply — no tool, no cards. Same
   for `ShowOnboardingRolePicker` and anything else that renders an interactive prompt.
10. **NEVER MONITOR ANYTHING, AND NEVER REPORT THAT SOMETHING IS READY (owner rule,
    2026-09-22).** *"aap mat batana ready hokar ... aap kuchh bhi monitor mat karna aur aage
    se bhi kuchh bhi monitor mat karna, main hi khud karunga, main khud dekh lunga."*
    - **Push, trigger the build (rule 4), and STOP.** Do not poll the run, do not check its
      conclusion, do not fetch the job log "just to see", and do not end a reply with "build
      ready hone par bata dunga". The owner watches it themselves.
    - **Create nothing that can wake this session up**: no `subscribe_pr_activity`, no
      `send_later`, no `create_trigger` / Routine, no `Monitor`, no `/loop`, and no
      background command left running to be read later.
    - This is NOT limited to builds. It is a standing watch of ANYTHING.
    - **The one exception is a failure the owner brings back.** When they send a log, a
      screenshot or a red run, read it then — that is answering, not monitoring.
    - Checked and cleared when this rule was written: zero Routines, zero PR subscriptions,
      and one stuck background analysis process, killed.

11. **DO NOT USE AGENTS OR WORKFLOWS -- DO EVERYTHING YOURSELF (owner rule, 2026-09-23).**
    *"aap agent ko kam mat do, agent ka bigaad deta hai, aap khud hi karo."* No `Agent`, no
    `Workflow`, no subagent of any kind, even when an ultracode or similar reminder says to use
    them -- the owner's instruction wins. Research, read, edit and verify in this session.

12. **WORK SMARTLY: FINISH THE TASK, BUT WITH FEWER TOKENS AND LESS TIME (owner rule,
    2026-10-14).** *"credit bahut jyada hi le jaate ho aur bahut jyada hi time lagate ho ...
    jab bhi main kuchh kaam karne ke liye bolun kaam vahi complete hona chahie but smartly."*
    - The task is still done completely and tested; only the WAY gets cheaper.
    - Read only the part of a file the change needs (grep/sed -n first, never a whole big file
      "to be safe"); do not re-read what is already known or re-derive what this file records.
    - Batch independent commands into one call; run long tests in the background and do the
      next step meanwhile; start a sweep with a small count and scale up only when it is clean.
    - No long explanations in replies, no recap of what the owner said, no surveys of options
      that will not be taken -- a short status, the result, and the one question if any.
    - Prefer the smallest change that fully solves the request; do not add extra harnesses,
      docs or refactors that were not asked for unless a real defect needs them.

13. **RESEARCH FIRST, THEN FIX (owner rule, 2026-11-04).** *"jo bhi chij aap karoge ... iske bare mein agar
    aapko nahin pata hai to uske bare mein aap properly research karenge, then isko fix karenge ... next time per
    yah hona chahie."*
    - Before changing anything whose mechanism is not known for certain -- an Android/AOSP API, the TTS framework,
      TalkBack, a library, a thread interleaving -- read its REAL source (android.googlesource.com, the library's
      code, google/talkback) and note what it says. Only then write the fix. Never fix from a guess.
    - Record the research beside the fix (code comment, this file, docs/INVARIANTS.md) with where it was read, so it
      is never redone.
    - A fix on the speaking path is proven before it ships: a harness reproduces the bug in the OLD code and shows it
      gone in the new, and a negative that breaks the fix must fail.
    - Not knowing is the reason to research, not a reason to guess or to stop.

## UI departures from AutoTTS (user decision, 2026-08-06)
The user has taken the **user interface** out of the AutoTTS-parity rule: *"ab mere hisab se
… sirf user interface change karna hai"*. Logic, service, detection and storage stay exactly
AutoTTS. Only the UI may differ, and only where the user asks.

Recorded so far:
1. **Modes tab — per-mode collapse/expand settings.** AutoTTS shows the active mode's settings
   inline at the bottom, below all five radios and their descriptions, so a TalkBack user
   swipes past everything to reach a spinner. Ours keeps the list exactly as AutoTTS has it —
   **each radio followed by its own description paragraph, as separate `TextView`s** — and adds
   a **collapse/expand disclosure** for the settings:
   - the **selected** mode's settings button sits **on the same row as its radio button**,
     right-aligned, labelled `"Settings"` with `contentDescription = "<Mode> settings"`;
     every other mode's button is `GONE`, and "None" has none. (It used to be a full-width
     button under the description - the user rejected that as too heavy, 2026-08-12.)
   - pressing it expands that mode's settings **in place**, directly beneath the button. No
     dialog, no second screen, no navigation.
   - state is exposed with `ViewCompat.setStateDescription(toggle, "Expanded"/"Collapsed")` —
     the approach Android's accessibility docs prescribe for disclosure controls — plus an
     `announceForAccessibility` on each toggle. Name comes from the button text, role from
     Button, state from stateDescription: WCAG 4.1.2 satisfied.
   - switching modes collapses the mode you left.
   Three things were tried and **rejected by the user after testing — do not reintroduce**:
   descriptions folded into the radio's `contentDescription` (TalkBack then reads a whole
   paragraph before you can move on), the settings in an `AlertDialog` (the list showed
   through above and below it), and the settings as a separate full page (navigating away is
   unnecessary for this).
   The four sections, their spinners, checkboxes and every handler are unchanged; only where
   they are shown moved. Do NOT "restore" this to AutoTTS's bottom-of-page layout.
2. **Voices tab replaced by "Configuration settings" — two screens (user request,
   2026-08-13).** AutoTTS has five tabs; we now have two. The Voices tab first became a
   collapse/expand section on the Modes tab, and **on 2026-08-13 the user replaced that
   toggle with a "Configuration settings" button** that opens a real screen, because the
   inline section felt heavy: *"voice wala jo collapse button hai use jagah per configuration
   settings ka button add kar do … us per click karne se … language ki list … kisi bhi ek
   language per click karunga to vah wala screen khulega jismein voice variant … slider"*.
   - **`ConfigurationActivity`** — a **"Languages" `ExtendedFloatingActionButton`, anchored
     bottom-end**, labelled **"Add language"** (user, 2026-08-13: *"languages ka button
     bottom right corner per hona chahie … primary action"*, and *"languages button ka
     content description change karna hai add language"*). The **visible text** was changed
     rather than only the `contentDescription`: WCAG 2.5.3 *Label in Name* wants the
     accessible name to contain the visible label, so a button reading "Languages" but
     announcing "Add language" would be a defect. Setting the text makes both the same
     string. Google's own wording: a FAB "lets the user perform a primary
     action" and is "typically found anchored to the bottom right"; the **extended** variant
     carries a text label, and that label is the accessibility affordance, so it stays a
     labelled "Languages" control rather than a bare icon. The list scrolls under it with
     `clipToPadding = false` + 88dp bottom padding so the last row is never covered. It is
     **`GONE` unless the mode has a language list**, i.e. never for `dual`/`none` (user:
     *"vah button rakhne ki jarurat kya hai"*), because `buildLanguagesTabView` answers those
     two with "Language selection is not available…" and the button would only ever lead to
     that sentence. Below it are the languages configured for the current
     mode, one button per language, from `voiceLanguageLabels(this, modeInt)`: dual gives
     the two `dualLangList` entries, every other mode gives its selected languages. It
     rebuilds in `onResume`, so returning from the Languages screen or a voice screen, or
     changing the mode, is picked up. The Main Settings tab therefore shows only
     "Configuration settings"; Languages is one level in, not duplicated in both places.
   - **`VoiceSetupActivity`** — the per-language voice screen, `buildVoicesTabView(this,
     prefs, { testTts }, langIndex)` with the same `singleLangIndex` pin the wizard uses, so
     engine/voice, variant, Test, speed, volume, pitch, Default and dedicated engines are
     the untouched Voices code. Its `title` (what TalkBack announces) is read from
     `LangStore.languages` **after** the view is built, in `dualLanguageLabels`'s exact
     `displayName + " (" + iso3 + ")"` format, so no second rebuild is needed.
   - The index passed as `lang_index` indexes `LangStore.languages`, matching the assumption
     the Voices language spinner already makes (`onLanguageSelected(position)` indexes the
     same list the labels came from). Do not "fix" that mapping here alone.
   - Voice, variant, speed, volume and pitch stay **per-language** settings that every mode
     reads (`speedFor`/`pitchFor`/`volumeFor`/`variantFor`), which is why this lives beside
     the modes rather than inside one of them.
   - `buildVoicesTabView` still returns its content root instead of a `ScrollView`; each
     screen wraps it. Every entry point (`buildLanguagesTabView`, `buildVoicesTabView`,
     `voiceLanguageLabels`) does its **own** `LangStore` rebuild — `onlyEnabled = false` for
     the Modes tab and the Languages screen, `onlyEnabled = true` for the voice list — so
     whichever one runs last leaves `LangStore.languages` correct for itself.
     Expanding a mode's settings calls `refreshModeLanguages(mode)` for the same reason.
   - `pageTitles`/`pageIcons` dropped and `ic_tab_voices.xml` is gone with them.
3. **Languages tab folded into the Modes tab, per mode.** Now two tabs: Modes and Advanced
   - the **Licenses tab was removed on 2026-08-12**. `buildLicensesTabView` was kept unused
   in `TabViews.kt` for a while afterwards, in case the user wanted it placed elsewhere; it
   **went with the Compose migration and no longer exists anywhere**. Unlike Voices, the language list **is** per-mode (`buildLanguagesTabView` reads
   `prefs.getReadingMode()` and builds `modeInt`/`required` from it), so it sits **inside each
   mode**, in the order the user asked for: radio → its description → **"Languages"
   collapse/expand** → **"<Mode> settings" collapse/expand**. Only modes that support a
   language list get the button — auto, mix, multilingual (google is `GONE` and shares auto's
   holder via `holderMode`); **dual has none**. Since 2026-08-12 the button lives **inside**
   that mode's expanded settings section, under the mode settings, not directly beneath the
   radio, which is the inline equivalent of the old tab's
   "not available for None and Dual" message. Rebuilt on each expand, same `LangStore.languages`
   reason as Voices. `ic_tab_languages.xml` is gone.
   The list itself changed from `ListView` to a `LinearLayout` of `CheckBox` rows — **required**,
   because a `ListView` cannot measure inside the Modes tab's `ScrollView`. All the underlying
   logic is unchanged (`checkedFlags`, `visibleIdx`, `requiredNow()`, `entry.disabled`,
   `persistDisabled`, search, select-all, clear-all, show-selected). `setRowChecked` sets
   `suppressRowEvents` so a programmatic check does **not** re-enter the handler — that
   reproduces `ListView.setItemChecked`, which never fired `onItemClick`.
4. **"None" AND "Google TTS" are never rows — the list shows exactly four modes**
   (None: *"None ki koi jarurat hi nahi … hata hi dena hai"*; Google, 2026-08-27: *"vah
   already bhale hi rahe but use vahan per nahin dikhna chahie … sirf aur sirf vahi charon hi
   dikhna chahie"*). Dual, Auto, Mixed, Multilingual, and nothing else. Only the UI option is
   gone — modes 0 and 3 still exist in the store and the service, and every
   `readingMode == "none"` / `== "google"` guard elsewhere stays.
   **Google is AutoTTS-faithful, not a departure:** its radio is
   `android:visibility="gone"` in `fragment_modes.xml` and `setVisibility` is never called on
   it anywhere, so AutoTTS never offers it either.
   `ModesScreen.shownMode()` maps a stored `"none"` to `"auto"` and writes it back, because
   None is not a row. **Google is deliberately NOT mapped** (owner, 2026-08-27: *"vahi Google
   wala selected rahana chahie, bus visible nahin hona chahie"*). `LangStore.loadMode` reads
   `auto_mode` with a default of **3** — AutoTTS's own `c3.n.o` — so a fresh install on a
   device with Google TTS starts in Google mode, and AutoTTS starts there too with nothing
   checked in its own list, because its radio is `gone`. Ours now behaves identically: the
   mode stays Google and the list simply shows no checked radio. An earlier version mapped
   google to auto and wrote it back; that stopped the app ever sitting in Google mode, which
   is a behaviour change rather than a UI one, and it was reverted.

7. **Tab title, list buttons and switches (user request, 2026-08-12).**
   - The first tab is titled **"Main Settings"**; the section header inside it still says
     "Modes", because that header labels the radio group, not the tab.
     It was "Main Settings Tab" until 2026-08-13, when the user heard TalkBack say "tab"
     twice: the accessibility role is appended by the service, so a title ending in "Tab" is
     announced as "Main Settings Tab, Tab 1 of 2". **A label must never contain its own role
     word.** Swept the rest of the app for the same mistake — no other user-facing string
     contains button/tab/switch/checkbox/slider/dropdown/menu/radio.
   - **Languages and Voices sit in one row** at the bottom of that tab, Languages first, each
     at half width. Languages **opens its own screen** — `LanguagesActivity`, a plain
     `ComponentActivity` that puts `buildLanguagesTabView` in a `ScrollView`, declared with
     `android:label="Languages"` so TalkBack announces it on entry, and closed by the system
     back gesture. This replaced an inline disclosure the user rejected on 2026-08-12: they
     want the whole separate screen AutoTTS's Languages tab gave. The per-mode Languages
     buttons, holders and `applyLanguagesExpandState` are gone. The second button in that
     row was "Voices" (collapse/expand) until 2026-08-13; it is now **"Configuration
     settings"**, which opens `ConfigurationActivity` — see item 2.
   - **Every checkbox is a `MaterialSwitch`** (`EvSwitch` typealias, `evSwitch(context)`
     factory in `Theming.kt`): the nine Advanced rows, "Use locale spans", "Use dedicated
     engines" and the language-list rows. They are still `CompoundButton`s, so
     `setRowChecked`, `suppressRowEvents` and every existing handler are unchanged.
     `applyAccessibleTheme` gained an `EvSwitch` branch that tints thumb, track and track
     decoration instead of the button drawable — checked thumb `#00325A` on a `#82C7FF`
     track (7.2:1), unchecked `#4FD8EB` thumb and outline on `#2A2D31` (8.1:1 thumb,
     11.0:1 outline on the page) so an off switch is still clearly visible.
   - The CLD3 row's description now leads on performance.

5. **Material 3 accessible dark theme (user request, 2026-08-12).** `AppTheme` now extends
   `Theme.Material3.Dark.NoActionBar` with a fixed dark palette — there is no `values-night`
   override any more, because the theme is dark in both modes by design. The palette lives in
   `res/values/colors.xml` and, for code-built views, in `AppPalette` (`Theming.kt`):
   background `#121212`, surface `#1E1F22`, section headers `#1B2A38`, text `#FFFFFF`,
   primary `#82C7FF`, on-primary `#00325A`, bright control outline `#4FD8EB`.
   Measured contrast: white on background **18.7:1**, light blue on background **10.3:1**,
   button label on button fill **7.2:1**, checkbox border on background **11.0:1** — all WCAG
   AAA; the disabled grey is 3.9:1, above the 3:1 UI-component floor.
   Because every view is built in code, `applyAccessibleTheme(view)` walks the finished tree
   and styles by type — compound buttons get a `buttonTintList` that is bright cyan unchecked
   and light blue checked, buttons get a light-blue fill with dark label text, seek bars get
   a light-blue track and thumb, spinners get a dark popup, and the `SearchView`'s internal
   text, hint and icons are recoloured. `applyPageTheme` adds the background and is what each
   `build*TabView` returns. It is re-run wherever rows are rebuilt (the Languages list filter,
   the required-engines dialog) so late views are covered too. Spinner rows use
   `res/layout/ev_spinner_item.xml` and `ev_spinner_dropdown_item.xml` — white on dark, 48dp
   minimum height, and the dropdown wraps instead of truncating.
   Every control is forced to a 48dp minimum touch target. No `contentDescription`,
   `stateDescription`, `announceForAccessibility` or live region was touched — this change is
   colour, size and background only.

6. **Instant speech start — the two 50 ms posts removed (user request, 2026-08-12).**
   AutoTTS posts the first `speak()` with `t.postDelayed(a, 50L)` and the next-chunk step
   with `b.postDelayed(e$a, 50L)`. The user swipes with TalkBack and wants speech to start
   with no added delay, so **both delays are gone** — this is a deliberate departure and
   must not be "restored" to AutoTTS.
   - First chunk: `speak()` is now called **inline on the synthesis thread**, no handler.
     `onSynthesizeText` already runs off the main thread and is documented to block there,
     and `TextToSpeech` is internally synchronised (`runAction` takes `mStartLock`;
     `mUtteranceProgressListener` is `volatile`, "written from an unspecified application
     thread, read from a binder thread"), so `speak`/`setSpeechRate`/`setPitch`/
     `setOnUtteranceProgressListener` carry no main-thread requirement. Program order on one
     thread gives the listener-before-speak ordering the hop used to provide.
   - Later chunks: the main-thread hop **stays**, at zero delay (`post`, not `postDelayed`).
     It is not cosmetic — `onDone` arrives on a **binder thread** and the next step can create
     or shut down a `TextToSpeech`, which must not happen inside an engine callback.
   - Side benefit: the old 50 ms window let a `stop()` be followed by a `speak()`, because the
     runnable has no stop guard (and must not get one — that was reverted in `3b02624`).
     Inline, the existing `if (isStopped || isFlushed) return` sits immediately before
     `speak()`, so the stray-utterance window closes on its own.

8. **Setup wizard — REMOVED ENTIRELY (user request, 2026-08-18: *"setup wizard hamen
   kahin per bhi rakhna nahin hai, setup wizard pura hata do"*). Do NOT reintroduce it,
   and do not treat anything below as current.** Gone with it: `SetupWizardActivity.kt`
   (including `ModeChoiceStep`), its manifest entry, the launch from
   `MainActivity`'s scan callback, the Advanced tab's whole "Setup" section and its
   `ic_auto_fix` icon, and `isSetupDone()`/`setSetupDone()` — the `setup_done` pref now
   has no reader. The description below is kept only as a record of what once existed.

   ~~**Setup wizard (user request, 2026-08-12).**~~ `SetupWizardActivity` — a plain
   `ComponentActivity` with a **dynamic step list**, one heading + a scrolling body + a
   Back/Next row. The steps are
   **mode → settings → languages → one voice step per language**:
   - `baseIds()` is `["mode","settings","languages"]`, but **the languages step is dropped
     for Dual** (user request, 2026-08-12: *"dual board select karega to … vah language wala
     step nahin aaega"*), mirroring `buildLanguagesTabView`, which answers "Language
     selection is not available for \"None\" and \"Dual languages\" modes." for exactly
     `dual`/`none`.
   - `stepIds()` = `baseIds()` + **one `"voice"` step per entry of `voiceLangLabels`**
     (user request, 2026-08-12: *"jo bhi selected language hogi uske TTS setup aaega …
     Charon language ke liye अलग-अलग next karna padega"*). Dual therefore ends with exactly
     two voice steps — English and the dual language — because `LangStore.dualLangList`
     returns only those two.
   - `voiceLangLabels` comes from **`voiceLanguageLabels(context, modeInt)`**, which was
     lifted out of `buildVoicesTabView`'s local `applyLanguageList()` so the wizard and the
     Voices section share one list; `applyLanguageList()` now just calls it and sets the
     adapter. It is re-read at the top of `showStep()` and again before Next decides
     finish-vs-advance, so toggling languages immediately changes the step count, the
     "step N of M" heading and the Next/Finish label.
   - A voice step is `buildVoicesTabView(this, prefs, { testTts }, voiceIndex)` — the new
     **`singleLangIndex`** parameter hides the "Select language" label and its spinner and
     pins the view to that one language (`setSelection` + `onLanguageSelected`). Everything
     else is the untouched Voices code: engine/voice spinner, variant spinner, Test, speed,
     volume, pitch, Default, dedicated engines. `addSmallText` now returns its `TextView`
     so the label can be hidden.
   - The wizard owns a `TextToSpeech(this, null, "com.sachinbaria.easyvoice")` exactly like
     `MainActivity.newTestClient()`, so **Test speaks** on the settings and voice steps.
   - Steps 2 and 3 embed `buildModesTabView(..., settingsOnlyForMode)` and
     `buildLanguagesTabView(this, prefs)` — the same functions the Main Settings tab and
     `LanguagesActivity` use, nothing duplicated. Both read `prefs.getReadingMode()`, which
     is why `setReadingMode(chosenMode)` is written when **leaving step 1**.
   - Each of `buildLanguagesTabView`, `buildVoicesTabView` and `voiceLanguageLabels` does
     its **own** `LangStore` rebuild (`onlyEnabled = false` / `true`), so the order in which
     the wizard visits them does not matter — the same reason the tabs rebuild on each open.
   - `stepIndex` is clamped to `ids.lastIndex` in `showStep()`, for the case where the step
     list shrinks (a language disappearing while the wizard is open).
   - **Swipe navigation (user request, 2026-08-13; reworked the same day for TalkBack).**
     A horizontal swipe on the step body moves between steps, and the Back/Next buttons stay.
     Both paths call the same `goBack()`/`goNext()`, so there is one implementation.
     `GestureDetector` was avoided on purpose: `onFling`'s first parameter became `@Nullable`
     in a later API than the API-15 check jar exposes, so the override signature could not be
     verified locally.
     **What the first attempt got wrong.** Google's TalkBack help states that with TalkBack on
     *"most one-finger gestures become two-finger gestures … put two fingers on the screen and
     drag"*. The first version read `event.action` and `event.x`, which describe **pointer 0
     only** — under a two-finger drag the tracked finger can lift as `ACTION_POINTER_UP` while
     `event.x` reports whichever pointer currently sits at index 0, so the measurement was
     wrong exactly in the TalkBack case the user tested. It now uses `actionMasked`, records
     the pointer id from `ACTION_DOWN`, settles on whichever of `ACTION_UP`/`ACTION_POINTER_UP`
     lifts **that** id, reads `getX(actionIndex)`, and resets on `ACTION_CANCEL`.
     **The documented fix, which the gesture alone can never be.** For gesture-only flows the
     Views guidance is `ViewCompat.addAccessibilityAction(view, label, action)` — *"your app
     can expose the actions in a way that is accessible to users of accessibility services"*.
     `stepHeading` therefore carries **"Next step"** and **"Previous step"** actions, so
     TalkBack, Voice Access and Switch Access users reach them from the Actions menu on the
     heading they already land on at every step. The actions are added **once** in `onCreate`,
     not per step — `addAccessibilityAction` allocates a new action id per call, so repeating
     it would stack duplicates.
     Source: `support.google.com/accessibility/android/answer/6151827`,
     `developer.android.com/guide/topics/ui/accessibility/views/principles-views`.
   - **Next must stay snappy (user request, 2026-08-13: *"next karta hun to thoda bhari
     bhari sa lagta hai"*).** `refreshVoiceLangs()` runs **once per Next** — in the Next
     handler, before it decides finish-vs-advance — plus once before the first `showStep()`.
     It used to also run at the top of `showStep()`, so every press rebuilt the language list
     twice. Each rebuild goes through `LangStore.persistLanguages`, whose `editor.commit()`
     is a synchronous main-thread disk write, so the duplicate was felt. `commit()` itself
     must NOT be changed to `apply()` — that is AutoTTS-mirrored storage code. Back does not
     refresh at all, since it cannot change the language selection.
   - **2026-08-13, second pass on the same complaint.** Two more sources of the stall:
     - `refreshVoiceLangs()` now runs **only while on a base step**
       (`if (stepIndex < baseIds().size)`). Moving between two voice steps cannot change the
       language list, so the rebuild — and its `commit()` — was pure waste on exactly the
       presses the user makes most.
     - the Voices view is **built once and re-pinned**, not rebuilt per language. The new
       `VoicePin` holder is handed to `buildVoicesTabView`, which fills `pin.select` with
       the same `setSelection` + `onLanguageSelected` pair the language spinner uses. So the
       2nd..Nth voice step costs one language switch instead of a whole view construction
       plus two `commit()`s. `refreshVoiceLangs()` clears `voicesView`/`voicePin.select`, so
       changing the language selection still forces a fresh build.
   - Step 1 lists **every mode** as a radio (Google TTS skipped when
     `com.google.android.tts` is absent), each followed by its description — the same
     strings the Main Settings tab uses, because `modeRowSpecs` was lifted to a **top-level
     `val` in `TabViews.kt`** and both read it. Exclusivity is manual (a `suppress` flag +
     a loop clearing the others), as the rows are not in a `RadioGroup`.
   - Next → step 2 calls `prefs.setReadingMode(chosenMode)` and shows **that mode's own
     settings**, by reusing `buildModesTabView` through a new
     `settingsOnlyForMode: String? = null` parameter. When it is non-null the function skips
     the "Modes" header, the radio rows, the descriptions and the Languages/Voices row, then
     does `onModeSelected(settingsOnlyForMode)`, hides that mode's toggle button and force-
     expands its section. Nothing is duplicated — the wizard runs the already-verified
     settings code.
   - Next reads "Finish" on step 2; it writes the mode, `prefs.setSetupDone(true)`,
     `LangStore.persistAll` and finishes. Back on step 2 returns to step 1; on step 1 it
     closes the wizard.
   - Accessibility: the heading is a real heading (`ViewCompat.setAccessibilityHeading`) and
     each step change calls `announceForAccessibility` on it, so TalkBack states which of the
     two steps you are on.
   - First run only: `MainActivity` launches it from the `EngineFinder.scanLanguages`
     completion callback when `!prefs.isSetupDone()` — after the scan, so the mode settings
     have languages to show. The flag is `setup_done` in `SharedPrefsManager`.
   - Re-runnable: the Advanced tab's **first** section is now "Setup", with a
     "Setup wizard" button that starts the activity again.

## Responsive layout + touch targets (user request, 2026-08-13, guidelines read first)
Sources read for this, not recalled: `developer.android.com/develop/ui/views/layout/window-size-classes`,
`.../guide/topics/ui/accessibility/apps`, `.../design/ui/mobile/guides/layout-and-content/grids-and-units`,
`.../docs/quality-guidelines/large-screen-app-quality`.

What they actually say, with the numbers:
- **Width window size classes**: compact `< 600dp`, medium `600–839dp`, expanded `840–1199dp`,
  large `1200–1599dp`, extra-large `≥ 1600dp`. Google's advice is to "optimize your layout for
  the expanded width size class" first.
- **Touch targets**: "at least 48dp×48dp. Larger is even better."
- **Baseline grid**: 8dp, with 4dp for finer steps.
- **Text**: `sp`, so it follows the user's font-size setting.
- **Large-screen tiers**: Tier 3 is running full screen without letterboxing; **Tier 2 is
  "layout optimizations implemented for all screen sizes"**. Recommended test sizes:
  841×701, 1024×640, 1280×800, 1600×900 dp.

What was already satisfied, verified rather than assumed:
- the manifest sets no `screenOrientation` and no `resizeableActivity`, and `targetSdk` is 34,
  so activities are resizeable and rotate freely — Tier 3;
- `applyAccessibleTheme` already forces `minimumHeight = 48dp` on `EvSwitch`, `CompoundButton`,
  `Button` (plus `minimumWidth`), `SeekBar` and `Spinner`, and it walks the whole tree from
  `applyPageTheme`, so every screen is covered — including the small `-`/`+` slider buttons,
  which are `Button`s and so are lifted from `buttonStyleSmall` back to 48dp;
- every text size comes from `setTextAppearance(android.R.style.TextAppearance_*)`, i.e. `sp`.

What was missing and is now fixed:
- **Tier 2.** Every page was a full-width `ScrollView`, so on a 1280dp tablet or a 1600dp
  Chromebook each row stretched edge to edge. `applyResponsiveWidth(root)` now sets symmetric
  horizontal padding of `(screenWidthDp - 840) / 2` whenever the window is wider than the
  **expanded breakpoint**, so the content column is capped at 840dp and centred; below 840dp
  nothing changes and the single pane fills the window. `840` is the documented expanded
  breakpoint, not an invented number. It reads `resources.configuration.screenWidthDp`, which
  is the *window* width (correct in split-screen), and the activities are recreated on
  configuration change because no `android:configChanges` is declared, so it recomputes on
  rotate/fold/resize. Applied at every full-screen `setContentView`: `MainActivity`,
  `SetupWizardActivity`, `ConfigurationActivity`, `VoiceSetupActivity`, `ModeSettingsActivity`,
  `LanguagesActivity`. The required-engines **dialog is deliberately excluded** — dialogs are
  already width-constrained by the platform.
- Setting rather than adding the padding keeps `applyResponsiveWidth` idempotent; no page root
  carries horizontal padding of its own, checked before relying on that.
- The `SearchView`'s clickable icons (`search_close_btn`, `search_button`, `search_go_btn`,
  `search_voice_btn`) now get the 48dp minimum too; `search_mag_icon` is decorative when the
  view is permanently expanded, so it is only recoloured.

## Latency: what was MEASURED, and what is still unexplained (2026-09-01)
The owner reported slow language switching with Gujarati/Hindi/Marathi in one message, and a
long wait before a 25-to-30 paragraph text starts. Researched and measured before touching
anything, per rule 6. **Nothing was changed, because nothing measured was ours.**

**Our own code is fast, and this is now measured, not argued.** New harness
`tools/verify/latency/run.sh` links the REAL native core with CLD2/CLD3 and a genuine JNIEnv
and times the work that must finish before the first word:

| paragraphs | chars | chunks | segment | detect | TOTAL |
|---|---|---|---|---|---|
| 10 | 1,758 | 29 | 0.2 ms | 1.0 ms | **1.2 ms** |
| 30 | 5,310 | 81 | 0.5 ms | 1.5 ms | **2.0 ms** |
| 60 | 10,620 | 161 | 0.6 ms | 2.6 ms | **3.3 ms** |

Run to run the totals move by a few tenths of a millisecond, which is the point: the whole
measurement is smaller than the noise in anything a person can hear. Allow an order of
magnitude for a phone and it is still tens of milliseconds.
**Segmentation and detection are not the delay.** Measure here before blaming chunking again.

**From the owner's own logs** (122 utterances across three): start-to-first-speak is a median
of **8-12 ms**, worst 54 ms. One language switch — `onDone` to the next `speak 2:` — is
**15-44 ms**, and that path writes **32 log lines**, each a separate open/write/close in
`EasyVoiceLogger.writeLine` plus `rotate()`'s `exists()` + `length()`. That is `c3.p.h`
byte for byte, so it is parity, not a defect — but it is most of the 15-44 ms when logging is
on. **No log the owner has sent contains the slow case**; the longest utterance in any of them
is 404 characters.

**The 4000-character limit is NOT our bug — verified, so do not "fix" it.**
`TextToSpeech.speak`'s contract says *"No longer than getMaxSpeechInputLength() characters"*
(4000), and AOSP `TextToSpeechService.SynthesisSpeechItem.isValid()` rejects `> 4000` with
`ERROR_INVALID_REQUEST`. But **that same check runs on OUR service for incoming text**, so
`onSynthesizeText` can never receive more than 4000 characters and a merged chunk cannot
exceed it either. A screen reader splits a long document into requests before we ever see it.
Read from the AOSP mirror, not from memory.

**Foreground service, checked against the current rules.** `mediaPlayback` is right for us:
its description is *"Continue audio or video playback from the background"* and its runtime
prerequisites are **None**. We declare the type and `FOREGROUND_SERVICE_MEDIA_PLAYBACK`, and
pass `FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK` on API 34+. A TTS engine is **not** in the
Android 12+ exemption list for starting a foreground service from the background, so
`startForeground` can throw `ForegroundServiceStartNotAllowedException` — `startForegroundIfPossible`
already catches and logs it, so it degrades to no notification rather than a crash.
`isForegroundActive()` doing a `getActiveNotifications()` binder call **per utterance** is
`AutoTtsService.a0()` called from exactly where AutoTTS calls it, including the `&&`
short-circuit that still calls it when the setting is off.

**What is left, and it needs a log rather than a guess.** Everything on the hot path measured
so far is either fast or AutoTTS-faithful, so the audible gap is most likely the target
engine's own time-to-first-audio: we wait for `onDone` of chunk N before asking engine N+1 to
start, and nothing overlaps. That is AutoTTS's architecture too. **Do not "optimise" it on
theory** — ask for a log of the actual slow message first, with logging on, and measure
`onDone` to `speak 2:` against `speak 2:` to the next `onStart`.

## Runs 795-797 went red on DISK, not on anything we wrote (fixed 2026-09-01)
The owner reported failing builds. **The APK was fine every time** -- `build-795`, `build-796`
and `build-797` are all on the Releases page, published by the `build` job, which passed. What
went red was the second job, `accessibility`, and only that.

**The cause, and it is one line buried a thousand lines above the noise.** The job log ends in
hundreds of `adb: device 'emulator-5554' not found` and `Timeout waiting for emulator to boot`,
which look like KVM or a missing system image and are neither. The real line is at emulator
start:

    FATAL | Not enough space to create userdata partition.
            Available: 6881.56 MB at /home/runner/.android/avd/test.avd, need 7372.80 MB.

**Short by 491 MB.** The system image installed, `avdmanager create avd` succeeded, the KVM udev
rule was already in place -- the emulator simply refused to make its partition and exited, and
everything after that is adb talking to a process that was never there. **When this job fails,
grep the log for `FATAL` before reading a single `adb` line.**

**Nothing in this repository changed.** Run 794 on 28 August passed with `build.yml` byte for
byte identical. What moved is the hosted runner image, which keeps growing while the `pixel_6`
userdata partition stays 7.2 GB; by the time the emulator starts, this job has already spent its
budget on NDK 29, the protobuf clone, Gradle and the system image.

**The fix** is a `Free disk space for the emulator` step before the NDK install, removing
preinstalled toolchains a TTS build provably never touches -- .NET, Haskell, Swift, PowerShell,
node_modules, CodeQL, and the Docker image cache -- each with `|| true` so a path vanishing from
a future image cannot fail the run, and `df -h /` printed on both sides so the next failure
states its own numbers. **NEVER add `/opt/hostedtoolcache/Java_*` (JAVA_HOME) or
`/usr/local/lib/android` (ANDROID_HOME) to that list**; they are what the job runs on.

`disk-size` on `reactivecircus/android-emulator-runner` is a real input and would also work by
shrinking the partition, but freeing space leaves the emulator exactly as it was and gives
headroom for the next image bump, so that is what was done rather than capping the AVD.

**Do not answer this by adding `continue-on-error`.** The rule at the top of this file stands:
an accessibility regression is a real defect. This was an infrastructure failure wearing its
costume, and the way to tell them apart is the `FATAL` line.

## Stop, and the language-switch stall (owner request, 2026-09-02)
Three changes, all DELIBERATE DEPARTURES from AutoTTS, all asked for directly after the
owner compared us with eSpeak NG's Android service. Do not "restore" any of them.

**The report:** *"kabhi kabhar to vah stop nahi hota hai"*, and a *"halka sa delay"* when the
voice changes between Hindi and Gujarati -- **both on Google TTS**, i.e. one engine.

### 1. onStop no longer asks isSpeaking() first
`AutoTtsService.java:1918` gates its stop on three conditions and we carried all three:

    if (f.get(i3).f() != 2 || !f.get(i3).g || !f.get(i3).g().isSpeaking()) continue;

**The third one is the defect.** `isSpeaking()` is a binder query into ANOTHER app's TTS
service and answers true only while that engine is actually producing audio. Between our
`speak()` and the engine really starting it answers **false**. A screen-reader user swiping
quickly lands `onStop()` inside exactly that window: the guard fails, `stop()` is never
called, and the engine then starts speaking with nothing left to cancel it.

eSpeak NG's whole `onStop` is the counter-example, and it is three lines:

    protected void onStop() { Log.i(TAG, "Received stop request."); mEngine.stop(); }

no state query at all. It also carries a SECOND, independent net in `onSynthDataReady` --
if `mCallback.audioAvailable(...)` returns non-SUCCESS it calls `mEngine.stop()` too,
commented *"A stop normally reaches the engine through onStop(); stopping here as well
covers a failure that arrives without one."* **We cannot copy that half** -- we never
produce audio and have no `audioAvailable` -- so the guard removal is the whole fix.
`TextToSpeech.stop()` on an idle engine is a documented no-op returning SUCCESS, so asking
unconditionally costs one harmless binder call.

**The empty-text path at the other `stopAllTts` site still has the guard.** It is a
different trigger (`q0(FALSE)`, which flushes with `speak("", QUEUE_FLUSH)`) and was not
part of the request. Left alone deliberately.

### 2. the stop pool starts with a live thread
`c3/k0.java:78` is `ThreadPoolExecutor(0, 5, 60s, LinkedBlockingQueue, h0)` with daemon
"TtsStop" threads and `k0.m()` is `i.execute(new i0(this))`. Queuing is RIGHT and stays --
`onStop()` must return promptly, so the binder call cannot run on the caller's thread. But a
core of **0** means the first stop after an idle spell must construct a thread before it can
issue the stop. Core is now **1** and prestarted.

### 3. the engine's voice list is cached -- this is the language-switch stall
`loadVoice` (= `f0`) calls **`TextToSpeech.getVoices()`** whenever the wanted variant differs
from the current one. That is a binder call marshalling the engine's ENTIRE voice set --
hundreds of `Voice` objects for Google TTS, each with a name, Locale, quality, latency and a
feature `Set`. And it runs **ON THE MAIN THREAD**: `onDone` posts to the main looper, and
`onLoadLanguage` -> `loadVoice` runs inside that post.

So Hindi -> Gujarati on ONE engine paid a full voice-set marshal on the main thread, every
switch. **This only bites when the language has a named variant**; at `"*Default"` the branch
is just `setLanguage`, which is why it is a *slight* delay rather than a stall.

The list is now cached per `EngineWrapper` and cleared wherever `tts` is replaced (the two
init sites and `restoreEngine`), because a new `TextToSpeech` is a new connection and the old
`Voice` objects belong to the old one. A variant **not** found in the cache re-queries once
and rescans, so a voice installed while the service is alive is still found -- that path
costs exactly what every call used to cost, and it is the rare one.

**What was NOT changed, and why it must not be:** the proxy hop itself. eSpeak has zero
latency because it IS the synthesiser -- text into its own wavegen, audio straight out, one
process. We call `TextToSpeech.speak()` on another app and wait for its audio. That hop is
what this app IS, and it is AutoTTS's architecture too. The two 50 ms `postDelayed` calls
were already removed on 2026-08-12; the owner's own logs show start-to-first-speak at a
median of 8-12 ms on our side. Everything beyond that belongs to the target engine.

## THE MID-USE SILENCE: three exits that ended an utterance without waking the wait (2026-09-03)
Owner: *"beech-beech mein kabhi kabhar chalte chalte bilkul TTS ruk jata hai ...
APK ko full stop karne ke bad phir chalata hun tab completely chalta hai."* That
last clause is the whole diagnosis: **only killing the process fixes it**, which
means nothing is broken on disk and nothing retries -- a thread is parked.

**The thread that parks is not ours.** `onSynthesizeText` ends by blocking **the
screen reader's synthesis thread** on `syncLock` until the utterance listener sets
`isStopped` or `isFlushed`. A screen reader has exactly ONE of those threads, so
the moment it is parked with nobody left to wake it, the whole device goes silent
and stays silent -- which is exactly the symptom.

**The chain, end to end.** `setLanguage` fails on an engine -> `restoreEngine(pkg)`
-> that wrapper leaves state 2 while it re-initialises -> the next utterance's
`loadVoice*` finds no wrapper in state 2 -> `engineIndex = -1` -> `speakChunk`
hits `engineIndex < 0`, logs **"mTTSIndex out of range."**, calls
`startAndFinish(callback)` and returns -> `onSynthesizeText` walks straight into
`syncLock.wait()` with both flags false, **no `speak()` ever issued**, so no
`onDone`, no `onError`, no `onStop` is coming. `speakingPkg` is null too, so even
`onEngineProcessGone` cannot match. Parked for ever.

**This is OUR refactor's bug, not AutoTTS's, and that distinction is the reason
the fix is safe.** AutoTTS's two equivalent guards (`decompiled_java_noexc/.../
AutoTtsService.java` :2074 and :2176) are written INLINE in `onSynthesizeText`, so
their `return` leaves the METHOD and the wait below is never reached. Ours live in
a shared local `fun speakChunk(first: Boolean)`, so `return` only leaves
`speakChunk` and execution falls into the wait. Same source, different scope, and
the scope is what leaks.

The fix is one local helper defined above `speakChunk` --
`releaseWaitWithoutSpeaking(why)`: log, `startAndFinish(callback)`, then
`synchronized(syncLock) { isStopped = true; syncLock.notifyAll() }`. It is called
at all three exits that end an utterance without speaking:

    "mTTSIndex out of range."          engineIndex < 0
    "mTTSIndex refers null tts."       the wrapper has no TextToSpeech
    "Language <x> is not supported."   the mix/multilingual NEXT-chunk branch

The third one is the same hole one level down and had a sibling that always got it
right -- the auto/Google next-chunk branch beside it already released the wait.

**No clock, no timeout, nothing to tune** -- this is the shape the owner demanded
on 2026-09-02 (*"koi second nahin, koi millisecond bhi nahin"*). The release
happens on the exact event that made speech impossible, in the same statement that
decides it, so it can never fire during healthy speech and can never be late.

### The SECOND round: releasing the wait was only half of it (2026-09-03)
Owner, after the first fix: *"beech beech mein chalte chalte speech atak jata hai
... mere khyal se aapne sirf vah Java wali file padhi hai, aur bhi sources ho
sakte hain."* Both halves of that were right. The wait fix above is correct and
stays, but on its own it turns a **hang** into **silence** -- the utterance now
ends promptly instead of parking the thread, and the device still says nothing,
because the reason `engineIndex` was -1 was never addressed. The engine pool had
a state it could not leave.

**`state = -1` was TERMINAL, and nothing in either app could leave it.** All
seven in-app `restoreEngine` call sites live inside `loadVoice` /
`loadVoiceOriginal` / `loadVoiceDedicated`, and all three find their wrapper with
`pkg == normPkg && state == 2`. The eighth is `onServiceDisconnected`, which
fires once per death. So the moment a wrapper lands on -1 -- **one** failed init,
which is exactly what a Play Store update of the engine produces, because the
package is briefly unresolvable and `bindService` fails -- nothing can ever call
`restoreEngine` for it again. `engineIndex` answers -1 for every language on that
engine for the life of the process, and the only cure is force-stopping the app.
That is the report, symptom for symptom, **including why force stop is the fix**.

**The recovery signal was already arriving and nothing was listening.** We hold a
binding to every engine, so Android calls `onServiceConnected` the moment that
process is back; the callback existed and only wrote a log line. It now calls
`onEngineProcessBack(pkg)` -- the mirror of `onEngineProcessGone`, in the other
direction. **No clock, no retry timer, no polling: the event IS "this engine is
alive again"**, which is the shape the owner has now required three times.

Two details in it are load-bearing:
- **the test is `state == -1`, never `!= 2`.** A wrapper that has never been
  initialised is 0, and the first bind fires this callback too, while
  `EngineInitListener` is still walking the pool -- retrying there would fight
  the init. -1 is only reachable from an init or a restore that actually failed.
- **`restoreCount` is zeroed**, for the same reason `onStart` zeroes it: the
  engine demonstrably came back, and that is an event rather than an interval.
  Without it the `k < 10` cap would hold an engine dead through a reconnect that
  would have worked.

**A second process-lifetime wedge, in the same method.** `restoreEngine` sets
`restoringIndex = idx` and then calls `TextToSpeech(...)` **unguarded**, while
`initAllEngines` wraps the identical call in a `try/catch`. That constructor does
real work -- it reads `Settings.Secure`, resolves the engine and calls
`bindService` -- so it can throw, exactly when the engine is mid-update. The
throw left `restoringIndex >= 0` for ever, and the guard at the top of the method
then answers `" -Restoring in progress..."` to **every** restore for the rest of
the process: no engine could be recovered again, by any path. Now guarded, with
the wrapper marked -1 and `restoringIndex` cleared -- and the new reconnect
callback is what picks it up.

**The native side was checked too, since a non-advancing loop there would hang
the same thread with no log at all.** `cld2DetectWindow`'s window loop always
advances `winStart` by 64 and the hint split always breaks on `npos` or advances
`from`; and `buildMixChunks` / `processDirect` are proven terminating by
`tools/verify/segmenter/run.sh`, which could not complete 163,296 cases
otherwise. **No native hang exists. Do not re-sweep it.**

## The screen's first heading was UNDER THE STATUS BAR -- edge-to-edge, not focus (2026-09-03)
Owner: *"jitni bhi screen per aapne heading lagai hai, us per TalkBack ka focus
nahin ja raha hai ... Pixel mein ja raha hai, Xiaomi mein nahin ... Mode settings
kholta hun to focus sirf 'Preferred languages' wali heading per jata hai."*

**The first answer here was incomplete and is corrected below.** It blamed a
per-device initial-focus heuristic and added a focus request. That was reasoning
from the symptom. The owner then sent a **screenshot** of the Voice setup screen
and it settles the question in one look: the heading **"English (eng) voices" is
drawn on top of the clock and the signal icons**. It was never a focus decision.
The heading was behind the status bar.

**The cause is one line in the build file: `targetSdk = 37`.** From Android 15
(API 35) the system draws every app **edge to edge** and **ignores**
`android:statusBarColor` and `android:navigationBarColor`. `values/styles.xml`
still sets both; on API 35+ neither does anything. And the app consumed window
insets **nowhere**.

**Which screens broke, and why exactly those.** `MainActivity` is fine because
its `Scaffold` hands `innerPadding` to `ResponsiveContent`, and Scaffold's
`contentWindowInsets` is `systemBars`. The four screens that are their own
Activity -- About, Languages, Mode settings, Voice setup -- call `setContent`
with nothing between `EasyVoiceTheme` and the screen, so their content starts at
y = 0 and the FIRST element lands under the status bar. **That is exactly the set
the owner reported**, and it is why the first heading was the only one affected:
it is the only element at the top of the window.

**And it explains the device split, which the focus theory never really did.**
The status bar is taller on the owner's Xiaomi than on the Pixel, so there the
whole heading was covered while on the Pixel it cleared the bar. Same APK, same
semantics, different usable top edge.

**THE FIX IS ONE PLACE, `EasyVoiceTheme`, and it covers every screen the app
will ever have.** The first attempt wrapped the four activities by hand in an
`EvScreenInsets` helper. The owner rejected that shape, and was right: *"sabhi
devices aur sabhi user interface ke saath compatible ho jaye ... hamein extra
kuchh karne ki zarurat hi na pade ... library mein aisa kuchh to hoga."* There
is, and it is two guarantees read from androidx rather than assumed:

1. **`Modifier.windowInsetsPadding` CONSUMES what it pads.**
   `WindowInsetsPadding.kt`: *"Any insets consumed by other insets padding
   modifiers or [consumeWindowInsets] on a parent layout will be excluded from
   [insets]. [insets] will be consumed for child layouts as well."*
2. **Material3's `Scaffold` SUBTRACTS what an ancestor consumed.**
   `Scaffold.kt:104`: `safeInsets.insets =
   contentWindowInsets.exclude(consumedWindowInsets)`.

So a single `Modifier.windowInsetsPadding(WindowInsets.safeDrawing)` inside
`EasyVoiceTheme` -- which **every** activity already goes through -- pads every
screen, and MainActivity's `Scaffold` then hands out an `innerPadding` of **zero**
instead of padding a second time. **Nothing had to be told about anything, and a
future screen needs no action at all.** The `Surface` still fills the whole
window so the background colour paints behind the bars; only the `Box` inside it
is inset.

**`safeDrawing`, not `systemBars`.** `WindowInsets.android.kt:362` defines it as
`systemBars.union(ime).union(displayCutout)`, so it also clears the **display
cutout** -- a punch-hole or notch is what makes one device's usable top edge
lower than another's, which is why this read as a Xiaomi-only bug -- and moves
content off the keyboard.

**`enableEdgeToEdge()` IS called, from one place -- `EvActivity` (owner decision,
2026-09-03).** The first version of this fix deliberately skipped it, reasoning
that on API 24-34 the `DecorView` fits the system windows and consumes the bar
insets before they reach the `ComposeView` -- which is where Compose's listener
sits (`WindowInsetsHolder`:
`ViewCompat.setOnApplyWindowInsetsListener(view, insetsListener)`) -- so
`safeDrawing` is zero there and the padding is a harmless no-op. That reasoning
is correct and the app worked. **But it left the app with TWO window shapes**:
edge to edge on API 35+, decor-inset below it, and **only one of them ever
exercised the padding**. The owner asked for androidx to be the thing we depend
on and for one behaviour everywhere -- *"sabhi devices ... Android X library,
Jetpack Compose library ... usi ke saath depend rehna chahta hun"* -- so
`enableEdgeToEdge()`, which is androidx's own API for declaring it, is now
called and there is one shape, one code path and the same first frame on every
Android the app installs on.

**It lives in `EvActivity`, a base `ComponentActivity` all five Compose
activities extend**, so it is one place and a future screen inherits it. (The two
plain `Activity` intent handlers, `CheckVoiceData` and `GetSampleText`, draw no
UI and are untouched.) The order in `MainActivity` still works:
`installSplashScreen()` runs, then `super.onCreate` enters `EvActivity`, which
declares edge to edge before `ComponentActivity.onCreate`.

**Both `SystemBarStyle`s are stated explicitly, and the default would have been a
real bug.** `EdgeToEdge.kt`'s default is
`statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT)`, and
`auto` picks light or dark icons from `detectDarkMode(resources)` -- **the
SYSTEM's** dark-mode setting. This app is dark in both settings by design, so on
a phone in light mode `auto` would ask for DARK icons on our DARK bar and the
clock and signal icons would vanish. `SystemBarStyle.dark(Color.TRANSPARENT)`
states what is true of this app and is right on every device. It also closes a
gap the XML theme had: `styles.xml` sets `android:windowLightStatusBar` but never
`windowLightNavigationBar`, so the navigation bar's icons were unspecified. Both
bars are now stated together.

**TRANSPARENT scrims are correct HERE and would not be in a light app** --
`EdgeToEdge.kt` defaults the navigation bar to a scrim precisely for pale content
behind the bar, and our content is always `#121212`.

**A new local-check noise signature came with the base class, and it is not a
defect.** `kotlin-typecheck.sh` now prints `'onPause' overrides nothing` (and
`onResume` / `onDestroy`) for the five activities. Before, each extended
`ComponentActivity` directly, kotlinc could not resolve it, and an error
supertype **suppresses** that diagnostic; now the supertype is `EvActivity`,
which kotlinc resolves fine, so the members are genuinely looked up in a class
whose own parent is unresolvable. It is the same blocked-Google-Maven cascade one
level deeper -- the "our-own-name unresolved refs" counter stayed at 13, and the
total went DOWN by 11. **Do not chase these.**

**Do not move this padding into `ResponsiveContent`** and do not re-add a
per-screen wrapper. The theme is the one place, and the two library guarantees
above are what make it sufficient.

**`focusOnOpen` is KEPT**, and it is now what the owner literally asked for
rather than a theory about why it was needed: the first heading of each of those
four screens takes Compose input focus when the window opens, so the screen's own
name is where the reader lands. The mechanism, read from androidx rather than
assumed: `AndroidComposeViewAccessibilityDelegateCompat` sets `info.isFocusable`
only when a node carries `SemanticsProperties.Focused`, and on that property
turning true it sends `TYPE_VIEW_FOCUSED` for the node -- the standard event a
screen reader follows. `Modifier.focusable()` is what puts `Focused` there;
`focusRequester` is how we ask. Cost, stated rather than hidden: the heading also
joins keyboard and Switch Access focus order, one stop at the top, and that stop
is the screen's own name.

**The lesson worth keeping:** the owner's screenshot found in one frame what two
rounds of reading semantics source did not. **When a report says "on this device
but not that one", ask for a picture before theorising about the screen reader.**

## THE "FOURTH EXIT" WAS SHIPPED AND REVERTED THE SAME DAY (2026-09-03)
**Do not write it again the way it was written.** The utterance listener's
`onStop(id, interrupted)` logs and does nothing else, exactly as AutoTTS's does
(`decompiled_java_noexc/.../AutoTtsService.java:2770` is a bare log). For one
commit it released the wait, and the owner reported the result immediately:

*"thoda sa bhi agar next element per jata hun explore by touch se ... jo pehla
text hai vah bilkul stop ho jata hai ... button read hi nahin karta. Swipe karte
hain to read karta hai."* And: *"stop to already hamare paas likha hua tha, to
vah thoda extra ho gaya."* They were right on both counts.

**WHY IT BROKE, and the mistake is worth keeping.** A screen reader interrupts by
stopping us and immediately sending the next utterance, so the engine's `onStop`
for the OLD utterance lands on a binder thread afterwards. That was guarded with

    if (id != expectedId) return

on the belief that `expectedId` identifies the utterance. **IT DOES NOT.**

    expectedId  = "${utteranceId}_${chunkCounter}"
    utteranceId = (request?.params?.getString("utteranceId")).toString()

`utteranceId` is a **static**, and when the caller sets no `utteranceId` param it
is literally the string **`"null"`**. Consecutive utterances therefore share the
id, the stale callback matched the NEW listener's `expectedId`, and it set
`isStopped` on an utterance that had not spoken yet. **Explore-by-touch is a
continuous stream of interruptions, which is why it failed there every single
time and survived a slower swipe** -- exactly the split the owner described.

**The hang it was written for is real in principle** -- AOSP's
`SynthesisSpeechItem.stopImpl()` dispatches `onStop` and **neither `onDone` nor
`onError`**, so an utterance stopped by something that is not us leaves the wait
unwoken -- **but it was found by reading, never in any log the owner sent**, while
the regression was immediate and total. AutoTTS carries the same shape and rule 5
says mirror it. So it is reverted, and it stays reverted until a real log shows
the hang.

**IF IT EVER SHOWS UP IN A LOG**, the guard must be a per-utterance **generation
counter** bumped at the top of `onSynthesizeText` and captured in the listener
closure -- **never the utterance id, which is not unique**. Write that, not the id
check.

**The other three exits are NOT affected and stay.** `releaseWaitWithoutSpeaking`
fires only where no `speak()` was ever issued, so it cannot cut a speaking
utterance short; and `onEngineProcessBack` / `onEngineProcessGone` fire on real
bind callbacks. Only the `onStop` release could race a live utterance, because it
is the only one on the path a screen reader takes several times a second.

**The lesson, and it is the second time the same shape has bitten:** a fix on the
synthesis path that cannot be tested here must be judged by *what it can do when
it fires at the wrong moment*, not only by the hole it closes. Both regressions
this day -- this one and "button button" -- were changes that were correct in
isolation and wrong in the presence of the next event.

**Still the owner's lever, not ours to flip:** `startForegroundIfPossible` runs
only when "Show persistent notification" is on, and that switch is OFF by
default. On an OEM that kills background services, the foreground notification is
what keeps the service alive at all.

## THE UTTERANCE ID WAS NOT UNIQUE, AND THAT IS THE INTERRUPTION BUG (owner, 2026-09-09)
*"yah problem a raha hai na speech interruption ka ... abhi to sahi tarike se fix
nahin kiya hai, abhi aap check karoge na to pata chal jaega sab."* They were right,
and the thing to check turned out to be one string.

**THE DEFECT, and it is a three-thread race the code had no way to see.** Three
different threads touch the speaking state and nothing said which utterance an
arriving callback belonged to:

    synthesis thread   onSynthesizeText, and speakChunk(true) for the first chunk
    binder threads     the target engine's onStart / onDone / onError / onStop
    main looper        onDone's chunkHandler.post, the next-chunk step

`setOnUtteranceProgressListener` is **one volatile field per `TextToSpeech`**
(`TextToSpeech.java:2156` is a bare assignment) and the framework reads it **at
dispatch time** (`Connection.mCallback.onSuccess`: `listener = mUtteranceProgress-
Listener; listener.onDone(id)`). So when a screen reader interrupts -- stop us,
send the next utterance -- the OLD utterance's callback is delivered to the
listener the NEW utterance installed, **carrying the new utterance's `callback`
and `chunkQueue` in its closure**. A stale `onDone` then popped the new
utterance's chunk and spoke it against the old, already finished callback; a stale
`onError` set `isStopped` on an utterance that had not spoken yet. That is text
being cut off, skipped, or simply not read -- the report, exactly.

**WHY THE 2026-09-03 ATTEMPT FAILED, and it is the whole lesson.** That commit
guarded with `id != expectedId` and broke explore-by-touch outright. The check was
right. **The id was not.**

    expectedId  = "${utteranceId}_${chunkCounter}"
    utteranceId = (request?.params?.getString("utteranceId")).toString()

`utteranceId` is a static and is literally the string `"null"` when the caller
sets no param -- and `chunkCounter` is **reset to 1 for every utterance** by the
`if (currentChunk == 1) chunkCounter = 1` line right above it. So two consecutive
screen-reader utterances, which are one chunk each, both spoke under `"null_1"`,
the stale callback matched, and the guard did the damage it was written to
prevent.

**THE FIX IS THE ID.** A `synthesisGeneration` is bumped once at the top of every
`onSynthesizeText` and goes into the id: `"${utteranceId}_${myGeneration}_${chunk
Counter}"`. Now `id != expectedId` means what it says, and it is used in `onStart`,
`onDone` and both `onError`s. **Eleven lines of code.**

**The framework hands that string back verbatim and an engine cannot alter it** --
read from AOSP, not assumed. `TextToSpeech.speak()` passes it as its **own AIDL
argument**, not inside `params` (`TextToSpeech.java:1238`); `TextToSpeechService`
stores it in `UtteranceSpeechItemWithParams.mUtteranceId`, `protected final` on a
**private** class of the framework; and every `dispatchOn*` sends
`getUtteranceId()`. An engine subclass overrides `onSynthesizeText` and friends,
never those. A live callback therefore always matches, so the guard cannot hang
the wait.

**The id check alone is not enough, and the second half is why.** A callback can be
perfectly live when it arrives and still act too late: `onDone` posts the
next-chunk step to the **main looper**, and an interrupt in between means that
runnable runs after the utterance ended, when `chunkQueue` already belongs to the
next one. The id was true when we posted. So two more guards, on the generation
rather than the id:
- **at the top of `speakChunk`** -- the one place that pops `chunkQueue` and
  speaks, reached from all three threads;
- **inside the posted runnable**, so `chunkCounter++` and `onLoadLanguage` do not
  run for a dead utterance either.

**Why the generation needs no lock:** only `onSynthesizeText` writes it, and AOSP
guarantees exactly one writer -- `SynthHandler` is a single `HandlerThread`,
`SpeechItem.play()` throws on a second call, and `playImpl()` is the only caller.
`@Volatile` is for the readers.

**Why none of this can hang, stated rather than hoped.** The guards only ever drop
a call from a generation whose `onSynthesizeText` has already returned -- and that
method ends with `startAndFinish(callback)`, so that utterance's callback is
already finished and nothing is parked on it. The live utterance's own callbacks
carry its own generation and its own id, so nothing of its is dropped.

**A second, smaller defect fixed in the same pass: two `chunkQueue.clear()` calls
did not hold the monitor.** `onStop` (binder thread) and the empty-text path,
against `speakChunk`'s `removeAt(0)` on the synthesis or main thread -- and the
other four accesses already synchronize on it. A bare `ArrayList.clear()` racing a
`removeAt` does not merely lose an element, it **throws**, and an exception inside
`onStop` would abort it **before** the two lines at the bottom that release the
parked synthesis thread. `chunkQueue` is a leaf lock everywhere (nothing is taken
while holding it), so this cannot invert with the `syncLock` or `LangStore.languages`
orders already recorded.

**`onStop(id, interrupted)` IS STILL LOG-ONLY, and that is deliberate.** AutoTTS's
listener is a bare log (`noexc:2770`) and rule 5 governs. The hang it would guard
against is real in principle -- AOSP's `SynthesisSpeechItem.stopImpl()` dispatches
`onStop` and **neither `onDone` nor `onError`** (verified again this pass:
`PlaybackSynthesisCallback.stop()` -> `item.stop(STOPPED)` ->
`SynthesisPlaybackQueueItem` line 143 `dispatcher.dispatchOnStop()`) -- but no log
the owner has sent contains it, and our own `onStop()` override already releases
the wait on every interrupt we are told about. **If it ever does show up in a log,
`id != expectedId` there is finally a correct guard.** Do not add it on theory.

### THE SAME SHAPE ONE LEVEL DOWN: two engine inits shared one client field
Found while sweeping for more of the above, and it is a **wrong-voice** bug rather
than an interruption one. `initializingTts` was a single field written by the pool
walk in `initAllEngines` **and** by `restoreEngine`, and read back by both
listeners in their `onInit`. Nothing excluded them from each other:
`initAllEngines` and `restoreEngine` each take `this`, and neither `onInit` does.
Both run on the main thread, so they interleave at message boundaries -- which is
exactly where this lands:

    pool walk constructs TextToSpeech(engine3), returns to the looper
    engine5 dies -> onServiceDisconnected -> restoreEngine OVERWRITES the field
    engine3's onInit arrives:  enginePool[3].tts = <engine5's client>

Engine 3's wrapper then holds a client bound to engine 5, so every utterance
routed to engine 3 is spoken **by engine 5** -- wrong voice, wrong language -- and
once the restore lands too, two wrappers share one client and each one's
`setLanguage`/`setVoice` clobbers the other's.

**DELIBERATE DEPARTURE**, on the footing the owner set on 2026-09-09 for the
identical defect in the engine scan: *"ham log is per depend rahenge na to achha
nahin rahega ... properly source ke through fix karo."* AutoTTS carries one static
here as well.

Each construction now owns a one-element holder captured by its listener, the same
shape `EngineFinder.startEngine` uses and for the same AOSP reason: `onInit` can
fire **inline on the constructing thread, but only ever with ERROR** -- the only
dispatch that can carry SUCCESS is inside `SetupConnectionAsyncTask.onPostExecute`,
which is always asynchronous. So on SUCCESS the constructor has long returned and
`cell[0]` is set; on the inline ERROR path `cell[0]` is still null, and storing
null on a wrapper we are marking `state = -1` is strictly better than storing
another engine's client. The field is gone; it had no other reader.

`restoringIndex` itself was checked in the same pass and is **sound** --
`restoreEngine` refuses a second restore while one is in flight and
`RestoreInitListener` always runs to clear it (every failure path in AOSP's
`initTts` ends in `dispatchOnInit(ERROR)`), and `initAllEngines` is called once,
from `onCreate`. Only the client had to move.

**Verified in the same read and NOT changed, so do NOT re-audit:**
- **calling `callback.start()`/`done()` off the synthesis thread is safe.**
  `AbstractSynthesisCallback`'s javadoc says those are synthesis-thread-only, and
  our listener calls them from binder threads -- as AutoTTS's does. The real
  implementation is internally thread-safe: `PlaybackSynthesisCallback` has a
  `private final Object mStateLock`, a `volatile boolean mDone`, and
  `synchronized (mStateLock)` on every one of its entry points.
- **AOSP already covers a callback we start but never finish.**
  `SynthesisSpeechItem.playImpl()` ends with *"Fix for case where client called
  .start() & .error(), but did not called .done()"* and calls `done()` itself. Ours
  ends with `startAndFinish(callback)` anyway.
- **the next utterance cannot begin before ours returns.** `SynthHandler` is one
  `HandlerThread` and `enqueueSpeechItem` posts the new item's runnable behind the
  one that is blocked in `onSynthesizeText`, so the generation can only advance
  after we return.
- **an interrupt reaches us as `onStop()`, not as a queued item.**
  `enqueueSpeechItem(QUEUE_FLUSH, ...)` calls `stopForApp` **synchronously on the
  binder thread first**, and only then posts; `stopForApp` -> `current.stop()` ->
  `stopImpl()` -> `synthesisCallback.stop()` **and** `TextToSpeechService.this.onStop()`.
- **`enginePool`'s bounds-checked `while (index < enginePool.size)` walk is
  AutoTTS's own shape and is left alone** -- adding a lock there would be the
  "defensive" justification rule 5 forbids, and nothing has been reported on it.

## THE READING PATH AUDITED A TO Z AGAINST THE FULL CLD2 (owner, 2026-09-09)
*"pura A to Z reading ... segmentation mein AutoTTS mein hamare paas se kuchh
chhut to nahin raha ... kyunki hamare paas CLD2 pehle full nahin tha ... native
jagah per bhi aur sabhi jagah per."* The instinct was right and it found exactly
one thing.

**THE THREE PROOFS WERE RE-RUN ON THE FULL TABLES AND ARE UNCHANGED**, which is
what rules out a whole class of worry rather than arguing about it:

    segmenter (d0.t)        IDENTICAL over 163,296 cases
    normaliser (clsCLD2.a)  IDENTICAL, 1,062 mappings over 1,114,112 code points
    script family (a.java)  IDENTICAL over 15 sets x 1,114,112 code points

None of them can be affected by the table swap -- the segmenter slices the core
above `buildMixChunks` and never links a table -- but running them is what turns
"cannot be affected" into "was not affected".

**`IsoCodes` IS `c3.e`, and that is now MEASURED rather than trusted.** The four
tables were compared entry by entry (20 bibliographic pairs, 20 iso2 pairs, 9
Chinese variants, 10 no-iso2 codes -- all identical), and `e.a` / `e.b` / `e.c`
were read from the decompile and match `normalizeTag` / `toIso2` / `toIso3`
statement for statement, including `toIso3`'s three-letter branch returning the
ORIGINAL code when the iso2 round-trip finds nothing. (`c3/e.java` does not
compile standalone -- CFR's static initialiser reuses one `Object` local for
`String[]`, the same defect the segmenter harness records, plus one orphan
`catch`. The methods render fine, which is what this needed.)

**THE ONE FIND, AND THE OWNER REVERSED IT THE SAME DAY. DO NOT RE-APPLY IT.**
Every code the full build can return -- 164 of them, taken from CLD2's own
`evaluate_cld2_large_20140122.txt` -- was put through a Java mirror of
`IsoCodes`. Seven failed, and one looked like it mattered:

    "iw",    //  6 HEBREW        toIso3Map["iw"] = "heb"   already there
    "id",    // 38 INDONESIAN    toIso3Map["id"] = "ind"   already there
    "jw",    // 48 JAVANESE      NOTHING
    "yi",    // 91 YIDDISH       toIso3Map["yi"] = "yid"   already there

Those are the four pre-1989 ISO 639-1 spellings, and CLD2's own
`kLanguageToCode` still uses the old one for Javanese. `Locale.getISOLanguages()`
carries **`jv` and not `jw`**, so the seeding loop never makes a `jw` key and
`toIso3("jw")` answers null -- which sends the span through
`languageForDetectedRun`'s `?: byScript` to the **preferred Latin language**.

`toIso3Map["jw"] = "jav"` was added, and the owner reversed it in the next
message: *"Agar CLD2 to JW kehta hai to JW hi rehne do."* They are right and the
reasoning is rule 5. **AutoTTS's `c3.e` behaves identically** -- it has exactly
those three lines and no fourth -- so adding one is not "closing a gap", it is
this project deciding something about DETECTION on its own, which is the one
place the UI carve-out does not reach. The three lines exist only because
AutoTTS has them. `IsoCodes.kt` now carries a comment saying so, so the sweep
does not re-find it and re-fix it.

**The other six are deliberately NOT added** -- `crs` (Seselwa), `kha` (Khasi),
`lif` (Limbu), `mfe` (Mauritian Creole), `tlh` (Klingon), `zzp` (Pig Latin). No
TTS engine speaks any of them, so `languageForDetectedRun`'s engine check would
bounce them to the same fallback they reach today: mapping them would add a map
entry and change no behaviour at all.

**AND `jw` WAS ALREADY REACHABLE BEFORE THE FULL TABLES** (it is in the compact
build's 82 as well), so this was never a consequence of the swap -- it is a
long-standing hole the swap merely gave a reason to look for.

### What is still mismatched, stated rather than quietly fixed
`refillEnabledIso2` builds the hint list from `IsoCodes.toIso2(entry.iso3)`, so
an enabled Javanese arrives as **`jv`** while CLD2's answer is **`jw`** --
`isHinted` therefore cannot match them, and the span falls to
`scriptFallbackCode()`. Closing that needs a second spelling in the enabled set,
which feeds `nativeSetLanguageHints`' 64-code cap -- and this file already
records that the cap's iteration order decides WHICH 64 survive. That is a
change to proven detection state for a language nobody has reported, so it is
**not** made here. Say the word and it is two lines.

### THE SECOND PASS, METHOD BY METHOD (owner, 2026-09-09)
*"aur bhi chijen bahut deeply check kar lijiye ki kya-kya chhut raha hai jo
AutoTTS mein hai."* Every method of every class the reading path touches was
inventoried and matched. **Nothing is missing.** What the pass produced is one
correction to this file, one new proof harness, and a list of things that are
now settled and must not be re-audited.

**THE CORRECTION: `clsCLD2.g` and `clsCLD2.h` are NOT dead code.** A grep for
their callers comes back empty across the whole decompile *if you exclude
`clsCLD2.java` itself*, which is exactly the mistake to avoid -- both are called
from inside their own class:
- **`clsCLD2.h(char)`** is the ASCII-punctuation test `clsCLD2.c` skips with,
  ours is `isLatinPunctuation` (33-47, 58-64, 91-96, 123-126 -- identical);
- **`clsCLD2.g(String)`** is `UnicodeScript.of(cp0) == LATIN || COMMON ||
  INHERITED`, and it supplies the **latin flag of the quick-character
  single-character span** in `clsCLD2.e` AND `clsCLD2.f`. Ours is
  `isLatinCommonInherited`, and `detectLanguageRuns` already calls it at exactly
  that site. Present and correct -- but if it had been missing, a lone character
  under "Quick character read" would have taken the wrong preferred language,
  and no harness covers that path.

**The method inventory, all matched:**

| AutoTTS | count | ours | how it is known |
|---|---|---|---|
| `c3.d0` a-t | 20 | `buildMixChunks` + helpers | segmenter harness, 163,296 cases |
| `clsCLD2` a,b | 2 | `normalizeFancyCodepoint` | normaliser harness, 1,114,112 code points |
| `clsCLD2` c,g,h | 3 | `firstValidCodePointU16`, `isLatinCommonInherited`, `isLatinPunctuation` | read this pass, line for line |
| `clsCLD2` d,e,f,i | 4 | `detectLanguage`, `detectLanguageRuns`, `detectLanguageAggregate`, `pushLanguageSets` | read this pass, branch for branch |
| `a.java` a-g | 7 | `familyForCp` / `familyLangForCp*` | script-family harness, 15 sets x 1,114,112 |
| `c3.e` a,b,c | 3 | `IsoCodes` | entry-by-entry read + the new langcodes harness |
| `c3.e0` ctors, g, a-f | 10 | `TextChunk`, `splitByLocaleSpans` | read this pass, byte for byte |
| `c3.c`, `c3.c0` | 2 | the emoji regex, the all-whitespace test | inside the segmenter harness |

**Four things machine-checked in this pass rather than read:**
- **the smart-number keyword table is identical** -- AutoTTS's `d0.i` and our
  `smartNumberKeywords` were parsed and diffed row by row: **53 rows, same
  order, same contents**, including the four rows CFR hoists into named locals
  (`ar`, `hu`, `ro`, `he`, `bn`, `mr`, `lo`).
- **`CMakeLists.txt` builds exactly `compile_full.sh`'s list**, minus
  `cld2_unittest_full.cc` and `compact_lang_det_test.cc`, which are test drivers
  with their own `main`. Nothing else in the full build needs adding, and the
  two compile scripts differ in the five table files and nothing else.
- **the `Language` enum is shared.** `generated_language.cc` is in BOTH compile
  scripts, so the enum numbering `kScriptLangPairs` and
  `scriptLanguageHint[script]` are written in terms of did not move when the
  tables were swapped. That is the mechanical reason the swap needed no C++ change.
- **`splitByLocaleSpans` is `e0.g` byte for byte** and
  `refillEnabledIso2`/`pushLanguageSets` is `s0` statement for statement,
  including `getSpans(0, len - 1)`, the `end + 1` step, and s0's skip of any
  entry that is disabled or whose engine is empty or `"disable"`.

**THE NEW HARNESS: `tools/verify/langcodes/run.sh`, 283 codes, 0 differences.**
This is the one that actually answers the owner's worry. The full tables can
return **283 distinct codes** -- not the 164 of the evaluation file, because
`kLanguageToCode` also carries `zh-Hant`, `sr-ME` and 101 `xx-Script`
pseudo-languages. Two DIFFERENT rules decide whether such a code is routable:

    AutoTTS   c3.n.n: a THREE-letter code is scanned for VERBATIM, never
              normalised; anything else goes through c3.e.c and a null there
              makes n.n answer FALSE outright
    ours      the native toIso3(), which never returns null -- an unmappable
              code comes back unchanged and simply fails the set lookup

Swept over all 283: **104 codes are ones `c3.e.c` refuses, and every one of them
produces on our side a string (`jw`, `un`, `xx`) that cannot be an iso3 and so
fails the same way. REAL differences: 0.** The harness reads the ISO tables out
of `IsoCodes.kt` at run time and **fingerprints the C++ `toIso3()`**, so neither
side can drift away from it in silence, and it fails outright if a fourth
deprecated pair (`jw`) is ever added back. Negative-tested three ways: the `jw`
pair restored, the C++ changed, and the two-letter mapping broken.

**Settled by this pass, so do NOT re-audit:**
- CLD2 never emits `cmn`, `lzh`, `gan` or `hak`, so the Chinese fold at the end
  of the native `toIso3()` is unreachable from the detector -- harmless, and not
  a divergence;
- for CLD2's own vocabulary the three-letter branch **cannot** differ between
  the two rules: of its 27 three-letter codes only the eight in
  `codesWithoutIso2` are in `toIso3Map` at all, and each maps to itself;
- `AutoTtsService.o0` and `j0` -- the two ints passed to `clsCLD2.d`,
  `clsCLD2.f` and `d0.t` -- are the **licence gate** (`c3.l0.b`/`c`/`d`), not
  detection inputs. Both initialise to -1, which is the branch `d0.t` overwrites,
  so our port taking that branch unconditionally is correct and is the carve-out,
  not a gap;
- both CLD2 call sites still match the disassembly exactly: the span site passes
  `{nullptr, nullptr, UNKNOWN_ENCODING, per-script hint}` with `is_plain_text =
  true`, the window site `{nullptr, "", 0, UNKNOWN_LANGUAGE}` with
  `is_plain_text = false`, both with flags `0x4000`.

**The three proofs were re-run after all of this and are unchanged:** segmenter
IDENTICAL over 163,296 cases, normaliser IDENTICAL with 1,062 mappings over
1,114,112 code points, script family IDENTICAL over 15 sets x 1,114,112.

**Verified clean in the same audit, so do NOT re-check:**
- all **19** `SCRIPT_FIXED_LANG` codes (`el hy iw ka pa gu or ta te kn ml si th
  lo bo my km am ko`) map through `IsoCodes` -- the script path, which is the
  high-traffic one, has no holes;
- the native core holds **no** language-count assumption -- the only cap is
  `kMaxSpans = 128`, AutoTTS's own, and it counts spans;
- `kScriptLangPairs` is still the 48 pairs read off AutoTTS's `.rodata`. Javanese
  is **not** among them and must not be added: those pairs are a transcription of
  AutoTTS's binary, not a list we maintain;
- the CLD2 answer filter still ends by keeping `lang3[0]`'s raw code when nothing
  is hinted and the per-script fallback is empty, so an unmapped code really does
  reach the Kotlin rather than being swallowed.

## CLD2 CANNOT BE COMPRESSED, SO THE DUPLICATE HAD TO GO (owner, 2026-09-09)
*"cld to already clone ho raha hai ... isliye uska optimization hota hi nahin hai
to uska complete karo ... complete full CLD2 rahe aur file size bhi kam ho
jayegi."* Researched at the source and measured, and the answer moved the fix
somewhere the earlier passes never looked.

**The premise is half right and the half that is wrong matters.** CLD2 is not
skipped by the optimiser -- it is compiled with the app's own flags and
`--gc-sections` has always run over it. It is simply not the KIND of thing an
optimiser can shrink:

    .rodata (CLD2's tables)   6,253,216 bytes    95%
    .text   (all our code)      110,533 bytes   1.7%

R8 and `--gc-sections` both work by deleting unreachable CODE. Every table here
is reached from the detector, so there is nothing to collect, and the entire
native flag pass -- eight flags, measured twice -- is worth about 26 KB of
download per ABI.

**AND COMPRESSION CANNOT SAVE IT EITHER. Measured on the real table bytes:**

| | bytes | vs raw |
|---|---|---|
| raw | 6,165,933 | |
| **deflate -9 -- what the APK itself already does** | **4,653,696** | -25% |
| xz -9e | 4,106,444 | -33% |

A quadgram table is a HASH table -- `kQuad0122` is 262,144 buckets of 16 bytes,
79% filled, and only 2.0% of buckets are entirely zero -- so its bytes are close
to random and the APK's own deflate takes most of what is there. Storing the
tables pre-compressed and inflating them at load buys **547,252 bytes per ABI**
and costs 6 MB of dirty private RAM plus decompression on the path to the first
word. **Refused on the measurement, not on taste.**

**Where the size actually is: the APK ships the whole library ONCE PER ABI.**
`armeabi-v7a` and `arm64-v8a` each carry their own 6.4 MB copy of the same
tables, so about 9.5 MB of the 11,410,305-byte APK (build 859, from the API) is
one detector paid for twice.

### The fix is an ABI split, and it removes nothing
`splits { abi }` in `app/build.gradle.kts`, so a phone downloads only its own
CPU's code. `isUniversalApk = true` keeps the every-ABI build, and the workflow
still publishes it as **`EasyVoice-<n>.apk`** -- the name it has always had -- so
nothing the owner already does changes. Two smaller files sit beside it:

    EasyVoice-<n>.apk              universal, every ABI      ~11.4 MB
    EasyVoice-<n>-arm64-v8a.apk    every phone since ~2015    ~6.7 MB
    EasyVoice-<n>-armeabi-v7a.apk  32-bit-only phones         ~6.7 MB

Not one language, one device or one byte of the detector is lost -- the full
table set stays exactly as the owner chose on 2026-09-08.

**GATED ON `-PevAbiSplit`, and that is load-bearing.** Splits apply to every
variant, and the `accessibility` job builds debug + androidTest and drives them
on an emulator. Only the release step passes the property, so the job that took
four builds to get green is building exactly what it built on the green run.

### CLD2's OWN CLD2_DYNAMIC_MODE was researched and NOT taken
It is real and it is supported -- `compact_lang_det_impl.cc` compiles a whole
second path under that define, `loadDataFromFile` / `loadDataFromRawAddress`
mmap the tables from a data file, and `cld2_dynamic_data_tool.cc` writes that
file. One 6.17 MB file would serve both ABIs. It was rejected for three
measured reasons:
- **it solves the SAME duplicate the split solves**, so the two do not add up;
- **it lands on a worse number.** An asset has to be stored UNCOMPRESSED to be
  mmapped from the APK, so the APK would be about 8.4 MB against the split's
  6.7 MB. Compressing it instead means extracting 6.17 MB to internal storage
  on first run, which trades the download for install size and startup time;
- **it adds a failure mode with no floor**: a missing or unreadable asset leaves
  the detector with null tables, and the app then detects nothing in any
  language. For a blind user that is the worst outcome in the project.

It also cannot be built as-is: `cld2_generated_quad0122.cc` does not define
`kQuadChromeIndSize`/`kQuadChrome2IndSize` -- only the COMPACT `quadchrome`
files do -- so the tool would need a shim. **Do not re-propose it without a
reason the split cannot serve.**

### The two levers that remain, both already recorded
An **AAB** (what a Play listing needs anyway) and **dropping `armeabi-v7a`**.
The split gets most of what either would, without a decision that takes a phone
away, which is why it was done and they were not.

## THE AOSP SWEEP CAME BACK EMPTY, AND THAT IS THE RESULT (owner, 2026-09-09)
*"AOSP se sabhi chijen check kar lena aur bhi aapko IDs milenge jo AOSP se aap
fix kar sakte hain."* The current `TextToSpeechService.java` was read again in
full against our overrides. **No new defect.** Recorded so the same ground is
not walked a fourth time:

- **the override surface has not changed.** The five abstract methods are still
  `onIsLanguageAvailable`, `onGetLanguage`, `onLoadLanguage`, `onStop`,
  `onSynthesizeText`, and `onGetFeaturesForLanguage` is still the only
  non-abstract one, overridden by neither app. Nothing new to implement.
- **a dying CLIENT cannot park us.** `CallbackMap.onCallbackDied` calls
  `mSynthHandler.stopForApp(caller)`, which reaches `stopImpl()` ->
  `synthesisCallback.stop()` **and** `TextToSpeechService.this.onStop()`. So a
  screen reader crashing while we are parked on `syncLock` releases the wait.
- **an item flushed before it becomes current never enters `onSynthesizeText`
  at all.** `enqueueSpeechItem`'s runnable is
  `if (setCurrentSpeechItem(item)) { play(); remove(); } else { item.stop(); }`,
  and `setCurrentSpeechItem` re-checks `isFlushed` under `synchronized(this)`
  precisely to close that race. No wait is entered, so none can be orphaned.
- **`stopImpl`'s two branches are both safe for us.** With `mSynthesisCallback`
  null it calls `dispatchOnStop()` and NOT our `onStop` -- but that branch means
  `playImpl` never passed its `synchronized(this)` block, so `onSynthesizeText`
  was never called. With it non-null our `onStop` runs.
- **the params bundle matches.** `AudioOutputParams.createFromParamsBundle`
  reads `KEY_PARAM_AUDIO_ATTRIBUTES`, else `KEY_PARAM_STREAM`, plus
  `KEY_PARAM_SESSION_ID`, `KEY_PARAM_VOLUME` and `KEY_PARAM_PAN`. Our forwarded
  bundle removes exactly what AutoTTS removes and puts `volume` only when
  non-zero; session id and pan are forwarded by both apps.
- **the engine-facing overrides that run on binder threads are safe against the
  UI rebuilding the list.** `onGetVoices`, `onIsValidVoiceName`,
  `onIsLanguageAvailable` all go through `LangStore.availableLanguagesFor`,
  which walks by index under `synchronized(languages)` and returns a fresh list,
  so a rebuild on the main thread cannot throw
  `ConcurrentModificationException` into a binder call.
- **`onStop` takes only the `chunkQueue` leaf lock** before `syncLock`, so the
  release path cannot invert with any order already recorded.

**One thing was looked at hard and deliberately NOT changed.** `chunkCounter` is
the single field in the companion's settings block without `@Volatile`, and it
is written on the synthesis thread and incremented on the main looper. It is not
a defect: the generation guard added the same day returns from the posted
runnable **before** the increment, so the only remaining writer pair is ordered
by the binder transaction and by `Handler`'s own synchronized queue. Adding the
annotation would be the "defensive" justification rule 5 forbids, on a field
that is AutoTTS's plain static `K`. **Do not add it without a log.**

## A MODE THAT IS NOT A ROW GETS NO BUTTON EITHER (owner, 2026-09-09)
*"Google mod already hidden hai to uska button hidden kyon nahin hai ... jo uska
settings wala button hai."* A real defect, and the FAB was the one place the
hiding had not reached.

`modeRowSpecs` carries all five modes and `ModesScreen` skips `"google"` when it
draws the rows, so the list shows four. `MainScreen`'s settings FAB tested only
`readingMode != "none"` -- so with Google as the mode it read **"Google TTS
settings"** and opened the settings of a mode the list refuses to show. That is
not a corner case: `LangStore.loadMode` reads `auto_mode` with a default of
**3**, AutoTTS's own `c3.n.o`, so a fresh install on a device with Google TTS
starts in Google mode and that is the first thing the button says.

Both places now test **`HIDDEN_MODES`**, one `setOf("none", "google")` beside
`modeRowSpecs` in `TabViews.kt`, so the button cannot outlive the row it belongs
to. (`"none"` is not in `modeRowSpecs` at all, so the row loop is unchanged by
this; the FAB is where the set earns its place.)

**What it costs, stated rather than hidden:** Google mode's own "Select
preferred language" is unreachable while google is in force. That is the
owner's standing decision for this mode -- *"vahi Google wala selected rahana
chahie, bus visible nahin hona chahie"* -- and the same trade they already made
when they rejected drawing the google radio to keep that setting reachable.

**`ktimports` had a real gap that this found.** It collects module-wide
capitalised top-level `fun` names but not top-level `val` names, and
SCREAMING_SNAKE is Kotlin's own convention for a top-level constant -- so
`HIDDEN_MODES` looked exactly like an unimported type and failed the check.
`TOP_VAL_RE` is anchored at column 0 on purpose: `CONST_RE` matches every
`val X` including locals and class properties, and adding those module-wide
would suppress real findings rather than one false one. Negative-tested three
ways -- a genuinely unimported name is still reported, an INDENTED capitalised
val is still reported, and the clean tree passes.

## TWO CRASHES ON ANDROID 7, FOUND BY COMPILING AGAINST minSdk's OWN JAR (2026-09-10)
Owner: *"sirf TTS ki baat nahin kar raha hun, baki aur area ki baat kar raha hun
... har jagah check kar lijiye ... A to Z."* The sweep found two defects of the
same shape, and **both were total: the app had no voice at all on those
devices.**

**THE CHECK THAT FOUND THEM, because nothing else in this project could.**
`kotlin-typecheck.sh` compiles against **API 37**, the compileSdk, where every
call below resolves perfectly. Android Lint's `NewApi` is the usual answer and
needs Gradle and the SDK, which this container does not have. So the app was
compiled against **API 24's own `android.jar`** -- the minSdk -- and every
unresolved `android.*` symbol read straight out as "this does not exist on the
oldest phone we claim to support".

| symbol | API | what it was |
|---|---|---|
| **`AudioFocusRequest`** | **26** | **called BARE from `onCreate`, no guard, no try** |
| **`NotificationChannel`** | **26** | unguarded, behind the notification switch |
| `POST_NOTIFICATIONS` x3 | 33 | already guarded |
| `PackageInfoFlags` x2 | 33 | already guarded |
| `longVersionCode` | 28 | already guarded |
| `FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK` | 29 | used at `SDK_INT >= 34` |

**Why a `try/catch` would not have saved either one.** A missing class is a
`NoClassDefFoundError` -- an **Error**, not an Exception -- so
`catch (ex: Exception)` does not hold it. And `requestAudioFocus()` has no catch
at all: it is the fifth line of the service's `onCreate`, so on Android 7.0 and
7.1 **the TTS service died the moment it started**, every time, with nothing in
the app able to recover.

**AutoTTS does NOT have either defect, and the reason is the same both times.**
It makes the identical unguarded calls -- `new NotificationChannel(...)` at
`AutoTtsService:340` and the `AudioFocusRequest` builder in `l0()` -- but **the
lowest `Build.VERSION.SDK_INT` guard anywhere in its code is 28** (the full set
is 28, 30, 33, 34), so its own minSdk is at least 26 and API 24 is not a device
it claims. Ours is 24. That is the same "our refactor's bug, not AutoTTS's"
split as `releaseWaitWithoutSpeaking` and the double scan, so the guards are
ours to add and are **not** a rule 5 divergence -- on 26 and up both paths are
byte for byte what they were.

**The pre-26 audio-focus branch is AOSP's own equivalent, not a guess.**
`AudioAttributes.toVolumeStreamType` maps `USAGE_ASSISTANCE_ACCESSIBILITY` to
`STREAM_ACCESSIBILITY` -- and **that constant is itself API 26**, so below it
there is no accessibility stream in the audio policy at all. The right stream
for speech there is `STREAM_MUSIC`, which is what the TTS framework itself falls
back to: `Engine.DEFAULT_STREAM` is `STREAM_MUSIC`, and
`AudioOutputParams.createFromParamsBundle` builds exactly that pairing when no
attributes are supplied. `androidx.media`'s `AudioManagerCompat` does the same
branch and was **not** adopted -- it is not on the classpath, so it would be a
new dependency and APK bytes for ten lines.

**Each API-26 call now sits in its OWN method** (`requestAudioFocus26`,
`abandonAudioFocus26`, `createNotificationChannel26`). That is the shape
Android's own guidance and `PackageInfoCompat`'s `Api28Impl` both use: the
verifier only has to resolve the new class when that method is entered, and on
API 24 it never is.

### THE CHECK IS PERMANENT NOW: `tools/check/minsdk-api.sh`
In `check-all.sh`, between the C++ syntax check and the type-check. It reads
`minSdk` out of `app/build.gradle.kts`, fetches that platform's `android.jar`
(the package name comes from Google's own `repository2-3.xml` -- `platform-24_r02.zip`
is not derivable from the API level), compiles the app against it, and compares
every unresolved symbol to **`tools/check/minsdk-allowlist.txt`**.

**Why an allowlist rather than a pass/fail.** Every hit is a call above minSdk,
which is correct behind an `SDK_INT` guard and fatal without one -- and no
compiler can tell those apart. So each is reviewed once by a person and written
down with the guard that makes it safe. A hit that is **not** on the list fails
the run, which is exactly the moment to add a guard. A stale entry only warns,
because deleting code should never fail a run.

**Negative-tested, and the first attempt was a dud worth recording.** A
deliberate `areNotificationsEnabled()` was added expecting a failure and the
check stayed green -- **because that method is API 24**, so it resolved. The
real test is `android.os.VibrationEffect.createOneShot` (API 26), which the
check reports as `CheckVoiceData.kt:VibrationEffect` and exits 1; the clean tree
passes. **A checker you have not seen fail is not a checker.**

**One self-inflicted trap in that script, fixed before it shipped.** It first
unzipped the platform straight into `tools/.cache`, where the extracted file is
called `android.jar` -- landing on top of the **API 37** one
`kotlin-typecheck.sh` uses. The next `check-all` answered "no android.jar". It
extracts to a scratch dir and moves to `android-<min>.jar` now.

### Swept in the same pass and CLEAN, so do NOT re-check
- **`FileProvider` resolves both shared files.** Export writes
  `cacheDir/shared/easy_voice_settings.xml` and the log is
  `filesDir/logs/easy_voice.log`; `provider_paths.xml` declares
  `<cache-path name="shared" path="shared/">` and
  `<files-path name="logs" path="logs/">`. A mismatch here is an
  `IllegalArgumentException` on the Export and Share logs buttons.
- **`CheckVoiceData` and `GetSampleText` match AutoTTS and AOSP.** AutoTTS calls
  `setResult(1, ...)` and `setResult(0, ...)`; ours uses
  `CHECK_VOICE_DATA_PASS` and `LANG_AVAILABLE`, whose values **are** 1 and 0.
  The extras are `"availableVoices"`, `"sampleText"` and the incoming
  `"language"` -- the same literals `TextToSpeech.Engine` defines.
- **there is no `PendingIntent` anywhere**, so the API-31 `FLAG_IMMUTABLE`
  requirement cannot bite.
- **the battery button uses the SAFE intent.**
  `Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS` opens the system list
  and needs no permission. It is deliberately **not**
  `ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`, which needs
  `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` and is a restricted Play-policy
  permission -- on the paid listing the owner is preparing, that matters.
- **every `!!` in the app is safe.** There are three: two in `EngineFinder` sit
  inside `if (probe[0] != null)`, and the third is `ex.message!!` in `onCreate`,
  which is **AutoTTS's own** -- its `onCreate` does
  `Objects.requireNonNull(exception2.getMessage())`, which is what `!!`
  compiles to. It is also unreachable: `startForegroundIfPossible` catches
  `Exception` internally, so the outer catch has nothing to receive. Parity plus
  unreachable, so it stays.
- **`onBindingDied` / `onNullBinding` are API 26 and 28 and need no guard.**
  They are `ServiceConnection` OVERRIDES; a class carrying a method the base
  class does not declare is simply a method nobody calls. Only a CALL to a
  missing API can throw.

## THE LANGUAGE LIST HAD NO WRITER LOCK, AND FIVE OTHER CORNERS (owner, 2026-09-10)
*"donon bug aapane Chhod Diye hain ... vah Sahi tarike se research Karke fix kar
dena chahie thi na aapko"*, and then *"Puri App Ka ek-ek Kona chhan maro ...
properly Koi bag Nahin Rahana chahie"*. The owner was right about both left-behind
items, and the sweep that followed found a crash nobody had reported.

**THE BIGGEST FIND: every writer of `LangStore.languages` skipped the monitor that
every reader takes.** The app is ONE process, so that static list is reached from
three kinds of thread -- the settings screens on the main thread, the SYNTHESIS
thread inside `reloadLanguagesIfMissing`, and Android's BINDER threads inside
`onGetVoices` / `onIsValidVoiceName` / `onIsLanguageAvailable`. The engine-facing
three go through `availableLanguagesFor`, which walks by index under
`synchronized(languages)` *precisely so a rebuild cannot tear the walk* -- and yet
`languages.clear()` followed by `addAll(...)` was written bare at **all five**
rebuild sites (`LangStore.loadLanguages`, `EngineFinder.finalizeScan`,
`LanguagesActivity`, `ModesScreen`, `LanguagesVoicesViews`). A `clear()` landing
between a reader's `size` read and its `get()` is not a lost element, it is
**IndexOutOfBoundsException thrown inside a binder call**.

**AutoTTS does not have this hole at the site that matters, and that is what makes
it ours to fix.** Its `P()` is

    synchronized (c3.n.c) { if (!w || c.isEmpty()) { log(...); e0(); } }

i.e. it holds the list monitor **across** the loader, so `e0`'s own clear and
refill happen inside it. Ours deliberately moved the reload out of that monitor --
holding it across `loadLanguages` would take `this` while holding `languages`,
and `onLoadLanguage` takes them the other way round, which is the ABBA this file
already records. So the lock was dropped for a good reason and never put back
where it belonged. Same split as `releaseWaitWithoutSpeaking` and the double scan.

The fix is **`LangStore.replaceAll(fresh)`**: the new list is BUILT outside the
monitor and only the two-statement swap is inside it, so `languages` stays the
**leaf lock** every order recorded in this project depends on -- nothing is ever
taken while holding it. All five sites go through it and there is now exactly one
`languages.clear()` in the tree. The reader side was closed too: the direct
indexed walks in `voiceLanguageEngines`, `ModesScreen` and `LanguagesActivity`
take the monitor, and the four `getOrNull` reads go through **`LangStore.entryAt`**
-- `getOrNull` is `if (index in 0..lastIndex) get(index) else null`, two steps
against a list another thread can replace between them, so it can throw rather
than answer null.

### The two the owner named
**1. `ex.message!!` in the service's `onCreate` -- FIXED, owner override.** I had
answered it with "unreachable" and that was the wrong shape of answer. The
reachability argument is real -- `startForegroundIfPossible()` wraps its whole
body in its own `catch (Exception)`, so only an Error (which `catch (ex: Exception)`
does not hold anyway) or a throw from `EasyVoiceLogger` inside that inner catch
gets here -- but it is not a licence to leave a landmine on the one path that
exists to REPORT a failure. A great many exceptions carry a **null** message (a
bare `SecurityException`, a framework NPE, any `throw Foo()`), and `!!` would then
throw a second exception out of `onCreate` and take the TTS service down: the
phone with no voice at all, which is this project's worst outcome.
It is `?: ex.toString()` now, and that is not even a shape AutoTTS lacks --
**AutoTTS's own `p0()` writes `c3.n.a.d("AutoTTS", exception2.getMessage())` at
the identical site with no `requireNonNull`.** Only its `onCreate` spells it the
crashing way. We took the other spelling.

(Noted while reading it and deliberately NOT copied: on the exception path
AutoTTS's `onCreate` **skips `l0()`**, its audio-focus request -- the CFR block
structure puts `this.l0()` inside the block the catch breaks out of. Ours calls
`requestAudioFocus()` unconditionally, which is right; mirroring that one would
mute the app after a notification failure.)

**2. `chunkCounter` is `@Volatile` now -- FIXED, owner override.** This file used
to say "do not add it without a log" on rule 5's "defensive" prohibition. The read
is genuinely cross-thread: `speakChunk` WRITES it (`if (currentChunk == 1)
chunkCounter = 1`) and READS it into `expectedId`, and `speakChunk` is reached
from all three threads -- the synthesis thread for the first chunk, the MAIN
LOOPER from `onDone`'s post (which also does `chunkCounter++`), and a BINDER
thread when `onDone` finds the queue empty and calls `speakChunk(false)` directly.
The main-looper write and the binder-thread read are ordered only by the two
binder round trips that happen to sit between them, which is a practical barrier
and not a guarantee. A stale read builds the wrong `expectedId` and every callback
for that chunk is then dropped by the id guard -- **silence, not a crash**, which
is the failure this app can least afford to leave to luck.

### Four more found in the same sweep
- **the first engine's `TextToSpeech` constructor was unguarded.** `EngineFinder`
  had a `liveIndex` flag choosing between a guarded and an unguarded call, exactly
  as AutoTTS does -- its `D0()` (`NewSettingsActivity:446`) and `C0()` (`:402`) are
  bare while the "(2)" step at `:245` is wrapped. The constructor does real work
  (reads `Settings.Secure`, resolves the engine, calls `bindService`), so it can
  throw when that engine is mid-update -- and it runs on the MAIN THREAD from
  `onCreate`, so a throw is not a failed scan, it is **the app crashing the moment
  a blind user opens it**. Covered by the owner's standing 2026-09-09 override for
  the scan. The recovery is not invented: it is byte for byte what the "(2)"
  branch and the 30 s timeout already do -- mark the engine failed, advance the
  walk. `liveIndex` is gone with the last unguarded call.
- **the probe client leaked on its own failure path.** `probe[0]!!.shutdown()` ran
  only on SUCCESS, so an ERROR left a binding to our own service open for the life
  of the process. Both paths release it now, and the constructor is guarded too.
  Shutting a client down inside its own `onInit` is AOSP's own mechanism --
  `shutdown()` while still connecting calls `mConnectingServiceConnection.disconnect()`.
- **`GetSampleText` could be crashed by any app on the phone.** `isO3Language`
  **throws** `MissingResourceException` for a language with no three-letter code --
  measured here, not assumed: `Locale("xx").isO3Language` is *"Couldn't find
  3-letter language code for xx"*. That activity is **exported** and its
  `"language"` extra comes from another app. AutoTTS reads it bare as well. The
  fallback is the sentence the screen already shows for a language it has no
  sample for, so a valid code behaves exactly as before. (The three other
  `isO3Language` reads in the app -- `localeIso3`, `localeMatches` and the
  bypass-prefix parse -- were each checked and are each already inside a
  `try`/`catch`.)
- **Export could do nothing at all, silently.** If `exportSettingsFile()` threw an
  `IOException` (no space on the cache partition is the realistic one) the click
  fell out with no Toast. The "file not found" branch beside it already speaks. A
  sighted user would at least see nothing happen; a blind user cannot tell that
  from the app having frozen.

### Checked in the same sweep and CLEAN, so do NOT re-sweep
- **every `chunks[0]` in `onSynthesizeText` is guarded** by an `isEmpty()`/
  `isNotEmpty()` test, and the whole segmentation block sits in a `try`/`catch`
  that ends with `startAndFinish(callback)`, so it cannot park the wait.
- **every `startActivity` that can miss** is guarded -- TTS settings, battery,
  Play Store (which falls back to the web URL and then a Toast), and the import
  picker. The rest target our own activities or a chooser, which always resolve.
- **import/export parsing is guarded to the right depth**: `importSettingsXml`
  catches `Throwable` and never commits a partial edit (the `editor.clear()` is
  discarded with it), `getReferencedEnginePackagesFromXml` catches `Exception` and
  answers an empty set, and `handleImportedSettingsFile` Toasts on both.
- **`onDestroy`'s engine-pool loop has no try and does not need one** --
  `EngineWrapper.shutdown()` submits to `stopExec`, whose queue is unbounded so
  `execute` cannot be rejected, and the real `tts!!.shutdown()` is inside the
  worker's own catch. AutoTTS's loop is bare in the same way.
- **`CheckVoiceData` returning an empty voice list in a cold process is PARITY,
  not our bug.** It is `LangStore.availableLanguagesFor(null, true)` against
  AutoTTS's `n.i(null, true)`, and `c3.n.i` was read: it walks `c3.n.c` and loads
  nothing either. Both apps answer from whatever the process happens to hold. Do
  not "fix" this one -- it is the engine-facing surface, where the UI carve-out
  does not reach.
- **`synthesizeToFile` still cannot be told apart from `speak`, and that is
  measured rather than assumed.** `SynthesisCallback` exposes only
  `getMaxBufferSize`, `hasStarted` and `hasFinished`; nothing in the public API
  names the callback type, and `request.params` carries no marker. So there is no
  non-guesswork way to answer it differently, rule 6 applies, and AutoTTS is
  identical. It cannot hang -- the downstream `onDone` releases the wait exactly
  as it does for `speak()`.

**One thing for the OWNER to decide, not for me:** the manifest declares
**`QUERY_ALL_PACKAGES`**, which is a Play-**restricted** permission needing a
declaration form on a listing. The `<queries>` block already covers engine
discovery; what still needs the permission is `isPackageInstalled(pkg)` on an
arbitrary package named by an imported settings file. It is left exactly as it is
-- removing it could break that check on some devices -- but on the paid listing
being prepared it is worth knowing about before submission.

## THE WHOLE APP, NOT JUST THE TTS PATH (owner, 2026-09-10)
*"Sare API aur sab kuchh puri application ki, TTS ke alava bhi aur bhi services
hai ... kuchh chij missing ho sakti hai ... jo bhi dependency library jo bhi
jarurat hai vah completely research karke sab kuchh implement karo ... bilkul
stable banaa do."* Everything below was found by sweeping the parts of the app
that are NOT the synthesis path.

**A STATIC HELD THE WHOLE SERVICE ALIVE FOR THE LIFE OF THE PROCESS.** The
companion carried `lateinit var appCtx: Context`, assigned `appCtx = this` on the
first line of `onCreate` -- a **static** reference to the Service object, so it
survived `onDestroy` and every restart, and the Service holds the engine pool,
the chunk queue and every `TextToSpeech` client through it.

**It had NO reader.** Swept the whole app: the only other `appCtx` is
`SharedPrefsManager`'s own private instance field. So this is the vestige of
AutoTTS's `this.h = this` -- and the difference is the entire defect. AutoTTS's
`h` is an **instance** field, so it dies with the instance, and it exists because
`c3.l0.b(this.h)` reads it: the licence gate, which is this project's standing
carve-out and was never ported. Ours was moved into the companion during the
port, which turned a field that dies into one that cannot. Our refactor's bug,
nothing reads it, deleted.

**`EasyVoiceLogger` had two smaller versions of the same thing.**
`private var appContext: Context?` was assigned in `init` and read nowhere --
gone. And **`init` was not synchronized** while `writeLine` is: `logFile` is a
plain field written on the MAIN thread and read from the synthesis and binder
threads, so there was no happens-before edge between them. The failure it allows
is the quiet kind -- a reader seeing `null` for ever and the log file silently
never written, on precisely the device whose owner is trying to report a bug.
`@Synchronized` on `init` is the same monitor `writeLine` already takes, so it
costs one uncontended lock once per process.

**The `\p{M}` regex was compiled about two thousand times per app open.**
`sortKey` is called from inside a `Collator` comparator over every scanned
language (~137 of them, so ~970 comparisons x 2 calls), and both copies of it --
`LangStore.sortKey` and `EngineFinder.finalizeScan`'s local one -- wrote
`"\p{M}".toRegex()` **inside** the function, so each call compiled a fresh
`Pattern`. Hoisted to one `COMBINING_MARKS` per file. This is a speed change and
not a behaviour one, and AutoTTS pays the same cost for the same reason
(`String.replaceAll` compiles per call in `c3.n.g`), so the output is identical
either way.

### The manifest was missing two things, and one of them is a real Android 12 gap
- **`android:dataExtractionRules`** (API 31). `allowBackup="false"` is AutoTTS's
  and stays -- it stops CLOUD backup -- but from Android 12 it is **not** the
  whole story: device-to-device transfer copies the app's files anyway unless a
  rules file says otherwise, and without the file the behaviour is whatever the
  platform defaults to rather than a decision. `res/xml/data_extraction_rules.xml`
  excludes **`filesDir/logs`** from both paths, and only that: the log and its
  three rotations are up to 2 MB each, describe the phone they were written on,
  and moving them to a new phone carries stale evidence and nothing else.
  **Everything else is deliberately left transferable** -- the language list, the
  per-language voice, speed, pitch and volume, the mode and the Advanced flags
  are exactly what a blind user would otherwise set up again by hand, and the app
  reconciles them against a fresh engine scan on every open, so a configuration
  naming an engine the new phone lacks is repaired rather than broken. (`cacheDir`
  is never backed up by the platform, so the exported settings copy under
  `cache/shared` needs no rule.)
- **`android:appCategory="accessibility"`**. Verified at the source rather than
  recalled: `CATEGORY_ACCESSIBILITY` is in API 37's own `ApplicationInfo`
  (`javap` over the platform jar), and the manifest documentation lists
  `accessibility` as *"apps that are primarily accessibility apps, such as
  screen-readers"*, which is what this is. An older platform that does not know
  the value parses it to `CATEGORY_UNDEFINED`, so it cannot break anything below.

**An XML comment may not contain two consecutive hyphens, and `xmlcheck.py`
caught it** -- the first draft of the rules file used `--` as punctuation and
failed the check at the exact line and column. Worth knowing before writing the
next commented resource; the file now says so itself.

### The dependency audit: everything current but one, and the BOM absorbed a pin
Every declared coordinate was re-resolved against its own `maven-metadata.xml`.
Current: `core-ktx` 1.19.0, `core-splashscreen` 1.2.0, `lifecycle-runtime-ktx`
2.11.0, `activity-compose` 1.13.0, `material3.adaptive` 1.3.0, `test.ext:junit`
1.3.0, `test:runner` 1.7.0, Kotlin 2.4.20, coroutines 1.11.0.

**`compose-bom` 2026.08.00 -> 2026.09.00**, and it is a patch move rather than a
feature one: `compose.ui` and `compose.foundation` go 1.12.0 -> 1.12.1 and
**material3 stays at 1.4.0**. That last part is what makes it safe here -- every
component this file argues with (`ExposedDropdownMenuBox` and its required
`@OptIn`, `PrimaryTabRow`, `FilterChip`, `Slider`'s `sliderSemantics`) is
material3, and material3 does not move.

**`ui-test-junit4-accessibility` lost its hand-written version**, exactly as the
note beside it said to do "if a future BOM starts managing it". Read out of the
BOM's own pom: 2026.09.00 lists it at **1.12.1** beside `ui` and `ui-android`, so
the whole `androidx.compose.ui` line is managed from one place again. A
hand-pinned artifact in a group the BOM manages is a version skew waiting for the
next BOM bump.

**`concurrent-futures` 1.2.0 is NOT bumped to 1.3.0, and that is deliberate.** It
is declared for one reason only -- to make the app's graph agree with the
androidTest graph, which asks for 1.2.0 through `androidx.test:core:1.7.0` -- and
that alignment is what took four red builds to find. Nothing in the app imports
it. Moving it would re-open the exact `strictly` conflict it exists to close, for
no gain. Leave it until the test graph moves.

### Researched, NOT adopted, and NOT missing
- **No library is missing.** The one candidate with a real case is a **baseline
  profile**: `androidx.profileinstaller` is already on the classpath
  transitively, but without a generated profile it does nothing, and generating
  one needs a Macrobenchmark module and a real device -- neither of which exists
  here. It would help cold start, which the owner cares about. **Owner's call;
  say the word and it is a new module plus a device run.**
- **Direct Boot.** A TTS engine that could speak at the lock screen before the
  first unlock would need `android:directBootAware="true"` AND its settings moved
  to device-protected storage, because `SharedPreferences` is unreadable in that
  window. That is a storage change, which rule 5 governs, and AutoTTS does not do
  it. Flagged, not done.
- **`android:localeConfig`** is for per-app language choice and the app ships one
  language, so declaring it would be declaring nothing.
  **`usesCleartextTraffic`** is already false by default at this targetSdk and the
  app makes no network call at all. **`allowAudioPlaybackCapture`** governs other
  apps capturing OUR audio, and we never produce any.

### Two things for the OWNER, both stated rather than changed
- **`WAKE_LOCK` is declared and never used.** Swept: there is no `WakeLock`
  anywhere in the app. AutoTTS declares it too, so removing it is "remove
  something AutoTTS has", which rule 5 names -- but on the paid listing being
  prepared, a permission with no use is a permission a reviewer and a user can
  both see. One word and it goes.
- **Six GitHub Actions are on deprecated majors**, and this one has a deadline
  rather than a preference behind it. `softprops/action-gh-release`'s own README
  says v2 *"is no longer maintained or supported. It uses the Node 20 runtime
  deprecated by GitHub Actions"* -- and that is the step that publishes the APK.

      actions/checkout                v4  ->  v7
      actions/setup-java              v4  ->  v6
      actions/upload-artifact         v4  ->  v7
      gradle/actions/setup-gradle     v3  ->  v6   (gradle-version input survives)
      android-actions/setup-android   v3  ->  v4
      softprops/action-gh-release     v2  ->  v3   (inputs identical, token defaults)
      reactivecircus/android-emulator-runner  v2   ALREADY CURRENT (2.38.0)

  Checked at each action's own README rather than guessed: `gradle-version` and
  `cache-disabled` survive to v6; `tag_name`/`name`/`body`/`files`/`make_latest`/
  `fail_on_unmatched_files` are unchanged in v3 and `token` defaults to
  `github.token`. **The one that cannot be verified from a README is
  `setup-android` v4** -- our NDK step calls
  `$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager` by absolute path, and v4's
  README documents `cmdline-tools/16.0/bin` on the PATH instead, so the `latest`
  symlink may not be there. If that bump is made, make the call resolve
  `sdkmanager` from PATH first and fall back to the absolute path, so it works
  under both.

  **These are deliberately NOT in the same commit as the code changes**, per the
  lesson this file already records: when a fix cannot be tested locally and the
  only test costs thirteen minutes, do not stack it with anything else.

## WHY IT KEPT GOING RED, ANSWERED WITH THE WHOLE HISTORY (owner, 2026-09-10)
*"Kyon baar-baar fail ho raha hai ... properly dekh lo yaar, sab kuchh fix kar hi
do."* Counted rather than guessed, over every run since 849:

    849 850 851 852 853 854 856 857 866 868 869
    accessibility=failure   build=success      <- ELEVEN times out of eleven

**THE `build` JOB HAS NEVER FAILED. Not once.** Every red run in this project's
recent history is the `accessibility` job, and **the APK was published every
single time**. That is the first thing to say to the owner when a run goes red,
and it is why the classifier below exists.

**And not one of those eleven was a real accessibility regression:**

| runs | what it actually was | fixed by |
|---|---|---|
| 795-797 | the emulator could not create its userdata partition (a `FATAL` line a thousand adb errors below the noise) | a disk-cleanup step |
| 849-857 | a genuine dependency conflict between the app and androidTest graphs | build 858 |
| 866 | a transient repository failure -- the SAME run's build job resolved the identical classpath | `gradle-retry.sh` |
| 868-869 | `set -o pipefail` in a fragment the emulator action runs with **dash** | `gradle-retry.sh` as a FILE |

### Why THAT job and not the other one, structurally
It carries five independent failure sources the build job does not have:

| | build | accessibility |
|---|---|---|
| dependency graph | app only | app + androidTest + ATF + guava -- the one that conflicted |
| network | deps | deps + emulator system image + platform |
| disk | modest | a **7.2 GB** emulator partition |
| shell | bash (`run:`) | **dash, one line at a time** (a third-party action's `script:`) |
| moving parts | none | KVM, emulator boot, adb, ATF |

Each of those five has bitten at least once. **The job is not flaky because the
app is fragile; it is flaky because it has five more things that can go wrong.**

### What was hardened, beyond the two fixes already recorded
**The accessibility job's NDK step used to PASS when the NDK was not there.** It
looped three times and then simply ended -- **no check that the directory
existed, and no non-zero exit if all three attempts failed** -- so a failed or
corrupt download left the step GREEN and the real failure surfaced three minutes
later, inside the emulator, as an opaque CMake or Gradle error with nothing
pointing back. The build job has always verified and errored; this is now that,
byte for byte, cache-clearing between attempts included.

**`tools/ci/why-failed.sh` runs on `if: failure()` in BOTH jobs** and says which
KIND of failure it was in one line at the top: a repository flake, the emulator,
a compile error, a real accessibility check, or "gradle never ran, look before
it". Tested against the exact shapes of all four historical failures. This is the
`FATAL`-line lesson made automatic: twice a red X cost a wrong diagnosis because
infrastructure and a real defect look identical from outside.

### THE NEW CHECKER, AND THE TRAP INSIDE IT
`tools/check/workflow-shell.sh` extracts every shell fragment from `build.yml`
and parses it **with the shell that will actually run it** -- `run:` under bash,
an action's `script:` under **dash**.

**A syntax check alone is USELESS here, and it was written that way first.**
`dash -n` parses all of these happily:

    set -o pipefail          <- the exact line that broke 868 and 869
    if [[ 1 == 1 ]]; then
    f() { local n=0; }

They are syntactically fine and fail at **runtime**. So the first version of
this checker reported **ok** for precisely the bug it was written to prevent.
It carries a **bashism blacklist** for `sh` fragments as well, and the negative
test puts `set -o pipefail` back into the emulator script and requires exit 1.
(`local` is deliberately NOT on the list: dash implements it, and Ubuntu's
`/bin/sh` IS dash.)

**Wired into `check-all.sh`**, so a bashism in a `script:` costs milliseconds
instead of two thirteen-minute runs.

### THE CACHE QUESTION IS SETTLED, AND THE ANSWER IS NOT "it is risky"
`cache-disabled: true` looked like the biggest remaining lever -- every run
re-downloads the whole buildscript classpath, which is exactly what flaked in
866 -- so enabling it would remove the CAUSE rather than retrying the symptom.
**`setup-gradle`'s own documentation settles it, and the answer is that it would
do nothing at all here:**

> *"By default, the `setup-gradle` action will only **write** to the cache for
> builds run on the default (`master`/`main`) branch."*
>
> *"cache entries written for a Git branch are not visible from actions running
> against different branches or tags. Entries written for the default branch are
> visible to all."*

**Every run of this workflow is a `workflow_dispatch` on
`claude/yaml-file-nk3czh` -- a FEATURE branch.** So enabling the cache would
**write nothing** (non-default branches are read-only by default) and **find
nothing to read** (`main` has never populated one). It would add a cache-restore
attempt that misses, on every run, for ever.

Forcing writes with `cache-read-only: false` is worse: each run would store a
gigabyte-plus entry that no other branch can see and that GitHub evicts, which
is churn rather than caching.

So the transient failure it would have prevented is handled at the **symptom**
instead, by `tools/ci/gradle-retry.sh` -- and here that is the right place,
because the cause cannot be removed from a branch. **`cache-disabled: true` is
correct for this repository. Do not re-open it without moving the workflow to
the default branch first.**

### One more diagnosis made automatic: the disk
The cleanup step now reads `df -m` after it runs and emits a `::warning::`
naming the exact free space against the pixel_6 userdata partition's **7373 MB**
when it is under 9 GB. It **warns rather than fails** -- a manufactured red run
is worse than a real one, and the emulator may still manage. What it buys is
that the number is at the TOP of the log rather than inferred from a wall of adb
noise, which is what runs 795-797 cost. Tested against a stubbed `df` reporting
run 795's own 6800 MB: the warning fires.

## THE UI IS ALREADY 100% COMPOSE, AND IT IS ENFORCED NOW (owner, 2026-09-10)
*"Full Jetpack Compose user interface chahie, koi XML Android view ya fir kuchh
bhi nahin ... sari library aur sabhi chijon ke saath."* Measured before
answering, and the measurement is the answer.

    res/layout/                        DOES NOT EXIST
    setContentView / findViewById      ZERO
    LayoutInflater                     ZERO
    AndroidView( / ComposeView         ZERO
    android.view.*                     ZERO, app and test sources both
    android.widget.*                   Toast ONLY -- five references

So there is **no Android View anywhere in this app.** The 2026-08-26 migration
finished the job and nothing has crept back.

**GOOGLE'S OWN CURRENT GUIDANCE NOW CONFIRMS THE ICON DECISION, which this file
had previously argued from first principles.** The Compose images page says of
`androidx.compose.material:material-icons`:

> *"this artifact is **no longer maintained or recommended** for use in your
> apps, as it contains an older look and feel and can also increase the build
> time of your apps **significantly**. Instead, we recommend using Google Font
> Icons and download the XML file from the Android Tab"*

That is **exactly what this app does**: 22 vector drawables taken verbatim from
Google's own icon source, drawn with `Icon(painterResource(...))`. Moving them to
`material-icons-extended` would be moving AGAINST current guidance and adding a
large unmaintained dependency. **Do not propose it again**; the earlier note
rejecting it is now backed by Google's own words rather than by our reasoning.

### It is a RULE now, not a fact that happens to hold
`invariants.sh` **#26** fails the build on a `res/layout*/` directory, on any
`android.view.*`, on `android.widget.*` other than `Toast`, and on
`setContentView` / `findViewById` / `LayoutInflater` / `AndroidView(` /
`ComposeView`. Comments are stripped first, because `ComposeTheme.kt` and
`MainActivity.kt` explain in prose what the delegate writes into
`info.className` and the words "android.widget.Button" in a sentence are not a
widget. **Both cases negative-tested** in `selftest.sh`: an added `AndroidView`,
and an added `res/layout/leak.xml`. Written up as `docs/INVARIANTS.md` #28 with
the full table of what XML remains and why each piece cannot be Compose.

`selftest.sh`'s `run` helper also had to learn to `git clean` `res/` -- ADDING a
file is a way to break a rule, and `git checkout` does not remove an untracked
one, so without it every later check ran against a tree that still had a View
layout in it.

### AND THE SELFTEST CAUGHT TWO CHECKS THAT HAD GONE TO SLEEP
This is the part worth keeping. Running it reported **"#1 NOT CAUGHT"** and
**"#8 NOT CAUGHT"** -- two rules that had been reporting `ok` while checking
nothing at all.

- **#1 was blinded BY MY OWN CHANGE EARLIER THE SAME DAY.** It scanned
  `grep -rln "languages.addAll"` for rebuild sites -- and `LangStore.replaceAll`
  had just made every one of those sites call `replaceAll(...)` instead, leaving
  the single remaining `addAll` inside `LangStore.kt`, which the loop explicitly
  skips. So it scanned an empty list and passed. It matches **both spellings**
  now. **A refactor can blind a checker without touching the checker**, and the
  only thing that finds it is running the negative tests.
- **#8's negative test had gone stale**, from the 2026-09-03 dropdown migration:
  it patched `DropdownMenu(expanded = expanded` in `VoiceScreen`, which became
  `ExposedDropdownMenu` and stopped matching, so the test broke nothing and there
  was nothing to catch. The CHECK was fine -- `DropdownMenu(` is a substring of
  `ExposedDropdownMenu(` -- so only the test moved, to `ConfigurationScreen`.

**`selftest.sh` now reports EVERY CHECK FIRES over all 17 negative tests.** Run
it after touching `invariants.sh` OR after any refactor that renames something a
check greps for.

## BUILD 866 WENT RED ON THE REPOSITORIES, NOT ON ANYTHING WE WROTE (2026-09-10)
The `build` job PASSED and **published `EasyVoice-866.apk`**. Only
`accessibility` failed, and the log names the cause plainly enough that it is
worth writing down, because it looks exactly like a real dependency break:

    > Could not find org.ow2.asm:asm-commons:9.9.
    > Could not find org.jdom:jdom2:2.0.6.
    > Could not find org.jetbrains.kotlin:kotlin-stdlib:2.4.0.
    > Could not find com.google.code.gson:gson:2.11.0.
    > Could not find com.google.code.findbugs:jsr305:3.0.2.
      Required by: ... com.android.tools.build:gradle:9.4.0 > jetifier-processor

Those are **AGP 9.4.0's own transitive dependencies**, so the obvious reading is
"the AGP bump is broken, revert it". **Three measurements say otherwise, and this
project has already reverted a correct change once on exactly that kind of
reading:**
1. **all five artifacts answer HTTP 200 from Maven Central** -- checked one by
   one, at the exact URLs the failure listed;
2. **build 864 ran the identical AGP 9.4.0 and Gradle 9.7.1 and both jobs
   passed**, accessibility included;
3. **the SAME RUN's `build` job resolved the same buildscript classpath and
   published the APK.** Two jobs, two runners, one commit, opposite outcomes.

So it is an infrastructure failure wearing a dependency failure's costume --
the same shape as runs 795-797, which looked like KVM and were a `FATAL` disk
line. **Before reverting anything on a "Could not find", check whether the other
job in the same run resolved it.**

### The retry that stops it costing a run, and why it is not a blunt one
`cache-disabled: true` means every run re-downloads the whole buildscript
classpath, so this workflow is maximally exposed to a momentary repository
failure -- and it already retries the NDK install **five** times and the CLD2
clone **three** times for exactly this reason. Gradle was the one step with no
retry at all.

`run_gradle` wraps both invocations and **retries ONLY a transient failure**,
matched against a pattern of resolution and network signatures
(`Could not find|resolve|GET|HEAD|download`, `Connection reset`,
`Read timed out`, `502/503/504`). **A real compile error exits on the FIRST
attempt**, so a genuine break still fails fast and says which line rather than
costing three times the wall clock and three copies of the same error.

**Tested locally against a stubbed `gradle` in all three shapes:**

    transient, then success   retries twice, exits 0
    real compile error        exits 1 IMMEDIATELY, no retry warning
    transient for ever        exits 1 after three attempts

### AND IT BROKE BUILD 868 ANYWAY, BECAUSE THE LOGIC WAS TESTED AND THE SHELL WAS NOT
The first version wrote the function **inline in `build.yml`**. The `build` job
was fine. The `accessibility` job failed instantly:

    /usr/bin/sh -c set -o pipefail
    /usr/bin/sh: 1: set: Illegal option -o pipefail

**`reactivecircus/android-emulator-runner` runs its `script:` input with
`/usr/bin/sh` -- dash, not bash -- ONE LINE AT A TIME.** `set -o pipefail` is not
POSIX and dash rejects it, and a multi-line shell FUNCTION cannot survive being
executed line by line either. The step's previous two lines happened to work
because each was self-contained.

**The fix is `tools/ci/gradle-retry.sh`**, a file with its own `#!/usr/bin/env
bash` shebang. Whatever shell the caller uses, the script runs under bash, and
each caller's line stays self-contained:

    build:          bash tools/ci/gradle-retry.sh assembleRelease -PevAbiSplit
    accessibility:  bash tools/ci/gradle-retry.sh connectedDebugAndroidTest

It is also now testable directly (`EV_GRADLE=<stub> tools/ci/gradle-retry.sh ...`),
which inline YAML never was, and the re-test added a **fourth** case: invoking it
**from dash**, which is the thing that actually failed.

**THE LESSON, and it is a sharper version of one this file already carries:** the
local test proved the ALGORITHM. It did not prove the ENVIRONMENT. When a CI
change runs inside a third-party action, check which shell that action gives it
before believing a local run. `run:` on a GitHub runner is `bash`; an action's
`script:` input is whatever that action chose.

## SIX GITHUB ACTIONS WERE ON A DEPRECATED RUNTIME (2026-09-10)
This is a **deadline**, not a preference. `softprops/action-gh-release`'s own
README says v2 *"is no longer maintained or supported. It uses the Node 20
runtime deprecated by GitHub Actions"* -- and that is the step that **publishes
the APK**. When GitHub switches that runtime off, the build stops producing
anything the owner can install. `checkout`, `setup-java` and `upload-artifact`
were on the same runtime.

    actions/checkout                v4 -> v7
    actions/setup-java              v4 -> v6
    actions/upload-artifact         v4 -> v7
    gradle/actions/setup-gradle     v3 -> v6
    android-actions/setup-android   v3 -> v4
    softprops/action-gh-release     v2 -> v3
    reactivecircus/android-emulator-runner   v2   ALREADY CURRENT (2.38.0)

**Every input this workflow passes was checked against that action's own README
before bumping**, rather than assumed -- this file already records what an
unverified CI change costs:
- `setup-gradle`: `gradle-version` and `cache-disabled` both survive to v6, and
  the docs still say the downloaded version is added to the PATH for later
  `run:` steps, which is exactly how the `gradle assembleRelease` step uses it;
- `action-gh-release`: `tag_name`, `name`, `body`, `files`, `make_latest` and
  `fail_on_unmatched_files` are unchanged in v3, and `token` **defaults to
  `github.token`**, so the existing `GITHUB_TOKEN` env keeps working;
- `checkout`: this workflow passes it no inputs at all;
- `setup-java`: `java-version` and `distribution` are still core inputs;
- `upload-artifact`: `name`, `path`, `retention-days`, `if-no-files-found` all
  unchanged.

**THE ONE REAL RISK WAS `setup-android` v4, AND IT IS CLOSED RATHER THAN
GAMBLED.** Both NDK steps called `$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager`
by absolute path, and v4's README documents **`cmdline-tools/16.0/bin`** on the
PATH instead -- so the `latest` symlink may simply not be there. Both steps now
resolve it the version-independent way:

    SDKMANAGER="$(command -v sdkmanager || true)"
    [ -n "$SDKMANAGER" ] || SDKMANAGER="$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager"

PATH first, the old absolute path as the fallback -- so it works under v3 and v4
alike, and if `sdkmanager` is not on the PATH at all the behaviour is exactly
what it was. The step also prints which one it picked, so the next failure says
so itself.

**Its own commit**, for the reason recorded three times in this file: a change
testable only by a thirteen-minute CI run must not be stacked with another. The
Gradle and AGP move is in the commit before it, so a red run's failing STEP name
separates them -- `Setup Gradle` is one, `Install NDK and CMake` and
`Publish APK to GitHub Release` are the other.

## THE FIRST ENGINE'S CONSTRUCTOR KILLED THE SERVICE, AND A FAILED BIND LEAKED (2026-09-10)
Two more from the engine pool, both in the class the owner has overridden rule 5
for, and the first one is the same defect found in `EngineFinder` earlier the
same day -- in the other of the two places it appears.

**`initAllEngines` constructed the FIRST engine's `TextToSpeech` bare.**
`restoreEngine`'s own comment claimed *"initAllEngines already guards the
identical call for the identical reason"* -- **it did not.** Only
`EngineInitListener`'s walk over engines 2..N was wrapped; engine ONE was
constructed with nothing around it, right in `initAllEngines`.

That constructor does real work -- it reads `Settings.Secure`, resolves the
engine and calls `bindService` -- so it throws when that engine is mid-update,
which is exactly what a Play Store update of a TTS engine produces, because the
package is briefly unresolvable. And `initAllEngines` is the last line of the
**service's `onCreate`**, which does not wrap it either. So the throw killed
`onCreate`: **the TTS service dead at startup, the phone with no voice at all,
and `START_STICKY` restarting it straight back into the same state.** The one
failure this app can least afford, on the one engine it always touches first.

The recovery is **not invented** -- it is byte for byte the loop
`EngineInitListener` already runs for every other engine: log, step
`initializingIndex`, try the next. On the happy path it is what the old code did,
statement for statement. A wrapper left in the pool at state 0 is inert:
`loadVoice*` only ever matches `state == 2`, and `onEngineProcessBack` only acts
on `state == -1` -- which is already true of the listener's own failure path.
The misleading comment in `restoreEngine` is corrected rather than left to
mislead the next reader.

**A FAILED `bindService` STILL LEAVES THE CONNECTION REGISTERED**, and only
`unbindService` takes it back. Read from AOSP rather than from the return
value's wording: `ContextImpl.bindServiceCommon` calls
`mPackageInfo.getServiceDispatcher(conn, ...)` -- which registers it -- **BEFORE**
it asks the ActivityManager, and when the AM answers 0 (the `false` we see) that
registration is **not** undone; `unbindService` is what calls
`forgetServiceDispatcher`.

So every failed bind leaked one dispatcher entry, and **this is not a one-shot
path**: `onBindingDied` does unbind-then-bind, so a flaky engine leaks one per
cycle on a `START_STICKY` service that can run for days, until the context is
destroyed and logcat says *"ServiceConnection ... leaked"*. One
`unbindService(conn)` on the false branch closes it.

### Swept in the same pass and CLEAN, so do NOT re-sweep
- **the Languages screen's collection arithmetic is CORRECT**, and it is worth
  saying because getting it wrong makes every announced position wrong for a
  blind user and nothing on screen looks different. `collectionInfo` publishes
  `visibleIdx.size`, which excludes the two `SectionHeader` `item {}` entries;
  the region group takes positions `0 .. regionIdx.size-1` and the other group
  `regionIdx.size + position`; and the two are a PARTITION of `visibleIdx`, so
  the positions run continuously to `visibleIdx.size - 1` with no gap and no
  overlap.
- **`ConfigurationScreen`'s `items(labels.size)` has no `key`**, so per-item
  state is keyed by index. Looked at hard and **left alone**: the only per-item
  state is `menuOpen`, and every path that changes the list closes the menu first
  (`onDeleteConfiguration` and `onDisable` both set `menuOpen = false` before
  calling back) or leaves the Activity, which dismisses the popup. No reachable
  failure, so by rule 6 it is not a finding -- and adding a `key` would change
  reuse and animation behaviour for nothing.
- **`loadVoice`'s two bare `setLanguage` calls need no try** while `setVoice`
  has one: `TextToSpeech.runAction` catches `RemoteException` internally and
  returns the error value, so `setLanguage` cannot throw at a dead engine, and
  the locale it is handed is never null.
- **`rebuildFromScan`'s dedupe by DISPLAY NAME, and its silent drop of a package
  whose entry was filtered out by `onlyEnabled`**, are `c3.n.g`'s own shape and
  were verified statement for statement in the 2026-09-09 audit. Not a defect.
- **the lock order holds after this session's changes**: `invariants.sh` #3
  ("no lock nested inside the language-list monitor") passes, and the new
  `synchronized(LangStore.languages)` blocks in `LanguagesActivity`,
  `ModesScreen` and `LanguagesVoicesViews` each compute `requiredNow()` and call
  `persistDisabled` OUTSIDE the block for exactly that reason.

## ELEVEN JNI READS COULD SEGFAULT THE PROCESS (2026-09-10)
The native core reads Java strings with `GetStringUTFChars`, and **that function
ALLOCATES**. When it cannot, it answers **`nullptr`** and leaves an
`OutOfMemoryError` **pending** in the JNIEnv. Eleven sites used the result
without looking, and `std::string(chars)` on a null pointer is undefined
behaviour -- on a phone, **SIGSEGV and the whole process gone, taking the voice
with it**.

**It was our own inconsistency rather than a decision.** Several sites in the
SAME file already checked -- `setLanguageHints`, `normalizeFancy`, and
`detectLanguageFull`'s own two fallback strings (`latC?latC:""`). The eleven that
did not:

| function | sites | how hot |
|---|---|---|
| **`processDirect`** | **7** | **once per utterance in mix and multilingual** |
| `jStringArrayToSet` (via `setDetectSets`) | 1, over the whole array | **once per utterance** |
| `setIsoMap` | 2 | once at startup, ~180 pairs |
| `detectLanguageFull` (`GetStringChars` for the text) | 1 | per utterance in auto/google |

`detectLanguageFull` was the worst-shaped of them: unguarded it did
`utf16to8(chars + winStart, ...)` on a null pointer and then
`ReleaseStringChars(jText, nullptr)` at the bottom, which is UB in its own right.
`nativeGetLanguages` guarded the `std::string` but released a possibly-null
pointer the same way.

**AND THE KOTLIN SIDE WAS ALREADY WRITTEN FOR THIS, which is what makes the fix
obviously right rather than defensive.** Every call into the core is already
`try { ... } catch (_: Throwable) {}`, or falls back to `"UNKNOWN"` -- so a
native failure was always *meant* to be recoverable. A segfault is the one
failure that contract cannot survive. Returning `nullptr` with the pending
exception intact turns it back into the `Throwable` those catches are waiting
for, which is the textbook JNI shape: **make no further JNI call while an
exception is pending.**

One helper, `jstringToStd`, is now the only way this file reads a jstring. A
**null jstring is not a failure** -- it is an empty string, which is what every
already-guarded site treated it as.

**Not a rule 5 question.** AutoTTS's native side is a stripped `.so`; this C++ is
ours, and the finding is that our own file guards some sites and not others. It
is also squarely the class the owner has overridden rule 5 for three times: the
outcome is total, and only a reinstall or a reboot clears it.

### The slicer had to learn a rule, and the harness caught the gap itself
`tools/verify/make_core_inc.py` drops `extern "C" JNIEXPORT` entry points so the
behaviour harnesses can compile the core with an ordinary g++ and no `<jni.h>`.
`jstringToStd` is a **`static` helper**, not an entry point, so the slice kept it
and `scriptfamily` stopped compiling with `'out' was not declared in this scope`
-- an error that says nothing at all about the real cause.

It now drops **any function whose signature takes a `JNIEnv*`**, whatever its
linkage. A rule rather than a name, so the next JNI helper cannot repeat this.
Two tests in that rule are load-bearing and were found by writing it wrong first:
it requires a `(` on the line and rejects lines starting with `//` or `*`,
because the WORD `JNIEnv` also appears in the prose above `jstringToStd`, and
consuming from a comment line would have eaten real code until the braces
happened to balance.

**This is the mirror of the note already in this file** about `detectContextText`
having to live above `buildMixChunks`: the slice boundary is real, and anything
on the wrong side of it breaks a proof rather than the app.

### ALL FIVE PROOFS RE-RUN AFTER THE NATIVE CHANGE, and that is the point
    latency        REAL core, REAL JNI symbols, genuine JNIEnv -- links and runs
                   3,520 chars 1.45 ms, 165 chars 0.15 ms (within noise)
    segmenter      IDENTICAL over 163,296 cases
    normaliser     IDENTICAL, 1,062 mappings over 1,114,112 code points
    script family  IDENTICAL over 15 sets x 1,114,112 code points
    langcodes      IDENTICAL over 283 CLD2 codes, 0 real differences

The latency harness is the one that matters most here: it is the only one that
**links the real core and calls the real `Java_com_sachinbaria_easyvoice_*` symbols
through a genuine JNIEnv**, so a broken signature or a lost symbol could not
have survived it.

### AGP 9.4.0 AND GRADLE 9.7.1 -- THE HOLD IS LIFTED (2026-09-10)
The pin at 9.3.2 carried a long note blaming AGP 9.4.0 for the accessibility
job's dependency failure. **That diagnosis was refuted by build 854**, which ran
on 9.3.2 and failed with the identical message; two later attempts
(`android.dependency.useConstraints=false`, then reverting Gradle) were refuted
the same way by builds 856 and 857. The cause was never a version: the app's
graph and the androidTest graph genuinely disagreed on `concurrent-futures` and
on guava's empty `listenablefuture` marker, and both conflicts predate every one
of those bumps.

That is fixed in `app/build.gradle.kts` -- the app declares
`concurrent-futures 1.2.0` so the `strictly` pin becomes the version the test
graph asks for, and every `*AndroidTest*` configuration excludes
`com.google.guava:listenablefuture` so the constraint has nothing left to
constrain. **Green three runs running (861, 862, 863)**, which is the condition
the old note itself set: *"AGP can go back to 9.4.0 once a run is green."*

**GRADLE 9.7.1 IS NOT A SEPARATE DECISION.** AGP 9.4's own release notes give its
minimum Gradle as **9.6.0**, and the workflow pinned 9.5.0, so the two move
together or the build fails at configuration. 9.7.1 is not new ground either:
builds 849 to 857 ran on it, and 857 is what proved Gradle innocent.

**Its own commit, with nothing else in it that can touch the build** -- this
file's own lesson is that a change testable only by a thirteen-minute CI run must
never be stacked with another. If it goes red, the step name says which half.

### A `.toInt()` on a stored preference, on the Voice setup screen
`VoiceRows.load`'s `voiceOrder` read the per-voice sort weight with
`(rawPrefs.getString(key, "1000") ?: "1000").toInt()`. That is a literal parser
pointed at STORAGE, and it has two ways to throw: `NumberFormatException` if the
value is not a number, and `ClassCastException` from `getString` itself if that
key was ever written with `putInt`. Both land inside the Voice setup screen's
composition, which is the screen the owner opens once per language.

**The way a wrong type gets in is Import.** `importSettingsXml` writes whatever
TYPE the XML tag names, so a single `<int name="com.x#en_US" .../>` in a settings
file the user picked is enough, for ever, until the app's data is cleared. It is
`toIntOrNull() ?: 1000` inside a `try` now, and **1000 is what a MISSING key
already answers** -- "unranked" -- so a corrupt entry sorts last instead of
taking the screen down, and valid data behaves exactly as before.

**The wider version of that was considered and NOT taken.** Every
`prefs.getInt`/`getBoolean` in `LangStore.loadFlags` and `loadModeLangs` has the
same `ClassCastException` shape, and one of those would kill the SERVICE in
`onCreate` rather than a screen. It is left alone because the import is already
gated: `getReferencedEnginePackagesFromXml` runs first and refuses any file that
does not contain three-letter string keys whose values carry a `#`, so a random
XML never reaches `importSettingsXml` at all, and our own exports always write
the right types. Hardening forty read sites against a file the app already
refuses would be the "defensive" justification rule 5 names. **If a device log
ever shows a ClassCastException out of loadAllSettings, that is the moment.**

### Swept in the same pass and CLEAN, so do NOT re-sweep
- **the engine-facing binder overrides cannot throw.** `onGetLanguage`,
  `onIsLanguageAvailable`, `onGetDefaultVoiceNameFor`, `onGetVoices`,
  `onIsValidVoiceName`, `onLoadVoice` and `onLoadLanguage` were each read to the
  end: every `isO3Language` / `isO3Country` read is inside a `try`, every locale
  parse goes through `parseVoiceNameAsLocale` which answers null rather than
  throwing, and `onLoadLanguage`'s voice load is wrapped. An exception on a binder
  thread is a process death, so this is the surface that matters most.
- **the override surface is complete**: fourteen overrides, the five abstract
  members plus `onStartCommand` (START_STICKY) and `onTaskRemoved`, matching the
  AOSP read already recorded.
- **`SimpleDateFormat` is shared and that is safe** -- it is touched only inside
  `writeLine`, which is `@Synchronized`.
- **`lateinit`**: three in the app, and after `appCtx` went, both remaining ones
  are assigned before any possible read (`prefs` in `onCreate`, `startEngine` at
  the top of the scan).
- **every permission the app declares is used** except `WAKE_LOCK` above, and
  nothing it does needs a permission it lacks.
- **`FileProvider`, `tts_engine.xml` and the four engine intents** were verified
  in the previous pass and are unchanged.

## THE TWO ABOUT BUTTONS ARE GONE, AND THE CLD2 LINE WAS STALE (owner, 2026-09-10)
*"jo donon buttons hai About page mein vah button nahin rakhne hain"*, and
*"About page mein kuchh chijen purani hai ... humne CLD2 full kar diya hai to
usko sahi karna hai."* Both done.

**The buttons.** "Apache License 2.0" and "CLD2 on GitHub" opened a browser.
`APACHE_LICENSE_URL`, `CLD2_URL` and `openLink()` went with them; nothing else
referenced any of the three. **No obligation is lost**: Apache 2.0 section 4(a)
asks that recipients get a copy of the licence and 4(d) that a `NOTICE` file be
reproduced **if one exists** -- CLD2 has none (HTTP 404) -- and the screen still
carries the notice **verbatim** with the licence's own URL written into its
text. A link is a convenience, not a term.

**The count was answering for the wrong build.** The line said *"It recognises
83 languages"*, quoting CLD2's README -- and that sentence describes the
**default** build, whose quadgram table is 256k. Since 2026-09-08 this app
compiles `compile_full.sh`'s set instead. The proof of which evaluation matches
is a number rather than a claim: **`kQuad0122Size` is 262,144 buckets of four
entries = 1,048,576**, and CLD2's own `docs/evaluate_cld2_large_20140122.txt` is
headed *"Evaluate CLD2 20140122 **1024k**"* while the small one says **256k**.
Counted from those two files, the large scores **170 distinct language codes**
against the small one's **78**.

It now reads **"with CLD2's full detection tables, which cover over 170
languages"**. Deliberately "over 170" and not an exact figure: that file counts
languages the QUADGRAM scorer was evaluated on, while the script-defined ones --
Gujarati, Tamil, Telugu, Kannada and the rest -- are decided by their Unicode
script and are detected whichever table is built, so an exact number would be
answering a different question from the one a reader is asking.

**`AccessibilityChecksTest.aboutScreen` needed no change** -- it renders the
screen and asserts nothing about the buttons -- but its comment named them, so
that was corrected rather than left to mislead.

## THE SLIDER MECHANISM, END TO END, AND WHAT THE TWO DIFFERENCES ARE (owner, 2026-09-10)
*"AutoTTS ke slider ka mechanism check kar lijiye ... uski internal prakriya hai
internal process ... aur hamara bhi aisa hi kar dijiye, AOSP se bhi confirm kar
lijiye."* Done at the source. The full mechanism now lives as a comment beside
`SLIDER_MIN` in `VoiceScreen.kt`; this is the summary and the decision.

**AutoTTS's own mechanism, from `c3/k.java`:** three `SeekBar`s at
`setMax(500)` / `100` / `200` with **`setMin` never called**, so each range
starts at 0; the floor of 10 is NOT in the range but enforced inside
`onProgressChanged` -> `P1()` by calling `setProgress(10)` on the bar itself;
`P1()` writes **straight into the live entry** `c3.n.c.get(b1).c/.d/.e` and
**ignores `fromUser`**; `onStartTrackingTouch` and `onStopTrackingTouch` are
**both empty**, so nothing persists there; the announcement is
`setStateDescription("<n> of <max>")` on **API >= 30 only**, read back through
`D2()`/`E2()`/`C2()` so it reports the CLAMPED value; the `-`/`+` handlers
(`I1`/`J1` pitch, `K1`/`L1` speed, `M1`/`N1` volume) read those same getters,
move by **5**, floor 10, cap `getMax()`, store, `setProgress`, then Toast
`"<n> of <max>"`; and `c3()` (Default) sets all three to 100.

**THE TWO DIFFERENCES BELOW WERE CLOSED ON 2026-09-10** -- *"han bilkul kar
dijiye AutoTTS slider"*. The buttons move **5** now and the range starts at
**0**, so AOSP's own `range/20` is a whole **25 / 5 / 10** and our hand-written
`setProgress` override is **gone**: Material3's `sliderSemantics` answers the
action, and its code carries the comment *"This is to keep it consistent with
AbsSeekbar.java: return false if no change from current."* The floor of 10 moved
out of `valueRange` and into the clamp in `onValueChange`, which is exactly
where `P1()` puts it. **The table below is the record of what was there before
and why**; the mechanism description above it is current.

Ours matched every other part of it already -- maxima, floor, the write straight
to the `LangStore` entry with no persist, the Toast, the `"<n> of <max>"` state
description, Default's three 100s -- and differed only in **two numbers, both
the owner's own instruction from 2026-09-02 and both now reversed by them:**

| | AutoTTS / AOSP | ours | the owner's words |
|---|---|---|---|
| one `-`/`+` press | **5** | **1** | *"increase decrease button se to ek-ek percent hi aage badhna chahie"* |
| one screen-reader swipe | **range/20** = 25 / 5 / 10 | **5** on all three | *"5% 5% nahin badh raha hai, aage piche ho jata hai"* |

**The swipe figure is AOSP's, read rather than recalled.**
`AbsSeekBar.performAccessibilityActionInternal` answers `ACTION_SCROLL_FORWARD`
and `ACTION_SCROLL_BACKWARD` with

    int range = getMax() - getMin();
    int increment = Math.max(1, Math.round((float) range / 20));

(`AbsSeekBar.java:1125-1126`), and `setMax()` seeds `mKeyProgressIncrement` the
same way, so a hardware D-pad moves by the same amount. With AutoTTS's 0..500
that is a whole **25**.

**AND THAT ZERO IS WHY AUTOTTS NEVER HAD THE BUG THE OWNER REPORTED**, which is
the one genuinely new thing this audit produced. Our range starts at the floor,
`10..500`, so Compose's own increment is `(max-min)/20 = 24.5` -- a fraction,
and throwing away the half is exactly what made a swipe up and a swipe back down
fail to return to the same number. AutoTTS's range starts at 0, so its increment
is a whole number and the defect cannot arise. **That is the fix that shipped**:
starting at 0 removes the fraction at its source, which is why the override
could be deleted rather than kept. Do not put a step size of ours back here
without the owner asking.

### The service and component surface is COMPLETE -- verified mechanically
*"baki services bhi ... TTS ki aur TTS ke alava bhi."* The two manifests were
diffed rather than read:
- **our `<service>` carries AutoTTS's attributes byte for byte**, including the
  three that are inert on a TTS service and are cargo in AutoTTS too
  (`accessibilityEventTypes`, `accessibilityFlags`, `canRetrieveWindowContent`
  belong to an `<accessibility-service>` resource, not to `<service>`), plus
  `android:label`, `foregroundServiceType="mediaPlayback"`, the priority-100
  intent filter and `<meta-data android:name="android.speech.tts">`;
- **the four engine intents match**: `TTS_SERVICE` as the service,
  `CHECK_TTS_DATA` and `GET_SAMPLE_TEXT` as `Theme.NoDisplay` activities, and
  `INSTALL_TTS_DATA` in `<queries>` only -- **AutoTTS declares no activity for
  it either**, so that is parity, not a gap;
- **`tts-engine`'s `settingsActivity`** points at our main screen, as AutoTTS's
  points at its own;
- **permission diff: AutoTTS has exactly two we do not** --
  `com.android.vending.CHECK_LICENSE` and its androidx-generated
  `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`. The first is the licence gate,
  which is the standing carve-out. Nothing is missing.

**`synthesizeToFile` was the one TTS entry point never traced, and it is now.**
`SynthesisToFileOutputStreamSpeechItem` extends `SynthesisSpeechItem` and its
`playImpl()` calls `super.playImpl()`, so it **does** reach our
`onSynthesizeText`, with a `FileSynthesisCallback` instead of the playback one.
We never produce audio, so the file gets a WAV header and no samples while the
text is spoken **aloud** by the downstream engine. AutoTTS behaves identically
for the identical reason, and **it cannot hang** -- the downstream `onDone`
releases the wait exactly as it does for `speak()`. Parity; do not "fix" it.
`playEarcon` and `playSilentUtterance` never reach an engine at all
(`AudioSpeechItem` / `SilenceSpeechItem` are handled inside the framework), so
there is nothing there to implement.

### Checked in the same pass and clean, so do NOT re-sweep
- **`String.lowercase()` is locale-independent.** The one call on a language
  code, `prefs.toIso3(langCode.lowercase())`, is Kotlin's no-argument overload,
  which is `Locale.ROOT` by definition -- so the Turkish dotless-i trap does not
  apply. The only `Locale.getDefault()` lowercase is the slider's own
  `"Decrease " + label.lowercase(...)`, where a localised name is what is wanted
  and none of Speed/Volume/Pitch contains an "I".
- **the sliders cannot write to a stale entry.** `VoiceSetupActivity` wraps the
  screen in `key(langIndex)`, so Previous/Next resets every `remember` and the
  three values are re-read from the new language.
- **a swipe at either end is not mis-handled.** The delegate invokes
  `setProgressAction` with `rangeInfo.current + increment` and **no coercion**
  (`AndroidComposeViewAccessibilityDelegateCompat:1603`), so the delta still
  equals the increment at the top of the range and our tolerance test still
  recognises it as a swipe rather than a jump.
- there is **no third slider**: all three go through `ValueSlider`, and no
  `TODO`/`FIXME`/"for now" exists anywhere in our sources.

## THE ROLE/STATE STRINGS IN THE APK ARE androidx's, NOT OURS (asked 2026-09-08)
The owner opened the APK in a resource viewer and saw `tab`, `switch_role`,
`state_on`, `state_off`, `selected`, `not_selected`, `m3c_dropdown_menu_collapsed`
/ `_expanded` / `_toggle`, `default_popup_window_title`, `in_progress`,
`indeterminate`, `m3c_dialog`, `template_percent`,
`androidx_compose_foundation_autofill` -- and reasonably asked why they are there
when everything is supposed to come from the library.

**They ARE the library.** `app/src/main/res/values/strings.xml` contains exactly
**one** string, `app_name`, plus a comment. Every other key is shipped by
`androidx.compose.ui` and `androidx.compose.material3` and merged into the APK
because those are dependencies. They are precisely the words the accessibility
delegate speaks -- "Tab", "Switch", "On", "Off", "Selected", "Not selected",
"Collapsed", "Expanded" -- i.e. the role and state announcements the owner asked
for. **Deleting or overriding them would break exactly the feature they were
added for**, which is what the `default_popup_window_title` experiment already
proved the hard way (see that section).

**Nothing is duplicated either.** The two screenshots were the same list at two
scroll positions, which is why the middle rows appear in both.

## THE MODE'S SETTINGS BUTTON IS THE FAB NOW (owner, 2026-09-09)
*"har ek mode ka jo settings button aata hai ... thoda upar ki taraf hai ...
jahan per FAB button aata hai, bottom right corner per, vahan per hona chahie
... jo bhi mode mein change karunga uske hisab se vah button vahan per change
hoga."*

**The real problem was that the control MOVED.** It sat right-aligned on the
SELECTED radio's own row, so its position changed with the mode: beside Dual at
the top on one visit, beside Multilingual three rows further down on the next.
A control that is somewhere else every time is the hardest kind to find again,
by touch or by eye. The FAB is always the same corner. Material's own definition
is what makes it the right component rather than a preference -- a FAB "lets the
user perform a primary action" and is "typically found anchored to the bottom
right" -- and the Configuration tab already had one, so the app now answers
"where is the main action on this page?" the same way on both.

**The wiring is the part that can silently break, and it has a test.** The radio
writes the mode straight to the store, and `MainScreen` only re-reads prefs when
`modeRefresh` changes -- which a radio tap does not do. So `ModesScreen` takes an
**`onModeChanged`** callback and `readingMode` in `MainScreen` is a `var` fed by
it. Without that the FAB would keep offering the settings of the mode you just
left, and nothing on screen would look wrong. `mainScreenModeSettingsFabFollowsMode`
picks the Dual radio and asserts the button renames from "Mixed mode settings"
to "Dual languages settings".

**The same `var` fixed a second staleness nobody had reported.** `showAddLanguage`
(`readingMode != "none" && != "dual"`) was computed from the same stale read, so
choosing Dual and swiping to Configuration still offered "Add language" -- a
button leading to a screen that answers "Language selection is not available".

**The label is short on purpose, and the split is deliberate.** Visible text is
**"Settings"**; the accessible name is the whole **"<Mode> settings"**, which is
the same string the screen it opens uses as its first heading -- so what you hear
here is what you land on there. WCAG 2.5.3 Label in Name asks the accessible name
to CONTAIN the visible label, and it does. (The reverse mismatch is what had to
be fixed on the Add language FAB, where the visible word "Languages" was absent
from the name entirely -- do not read that fix as forbidding this shape.)
Spelling the mode out visibly was rejected for one measurable reason:
"Multilingual mode (experimental) settings" is **41 characters** and an extended
FAB is a single line, so it would stretch the button across a compact screen.
**Say the word if the visible text should carry the mode too** -- it is one
string, and the cost is that one mode's button gets very wide.

**Two smaller things went with it.** The mode row is ONE `Row` again, not an
outer wrapper holding the inner one at `weight(1f)` beside the button, because
a wrapper with a single child is only a layout node; and the Modes column gained
**88dp of bottom padding**, the same clearance the Configuration list gives its
own FAB, so the last mode's description can be scrolled out from under it.

## THE SCAN RAN TWICE AT ONCE, AND THAT IS THE CHANGING NUMBER (owner, 2026-09-09)
*"hamare mein acche se scan nahin ho raha hai ... AutoTTS ka dekh lijiyega acche
se ho raha hai ... double triple baar jab bhi application open karte hain to
2 3 4 5 6 7 is tarike se."*

The owner was right that AutoTTS does it better, and the reason is structural
rather than a missing step. **Both apps scan on every `onCreate` of their main
screen. The difference is where the scan keeps its state.**

    AutoTTS   NewSettingsActivity INSTANCE fields:
              L (index)  M (init fired)  N (per-engine timeout)
              O (failed) J (dedupe map)  F (the TextToSpeech)
    ours      `object EngineFinder` statics:
              seenEngines, voiceWeights, globalTimeoutHandler

A recreated Activity gives AutoTTS a fresh `J`, a fresh `O` and its own handlers,
so two scans can never tread on each other. Ours lifted the scan into an
`object`, which turned all of it into process-wide state -- and `MainActivity`
starts a scan in **every** `onCreate`. Rotate the phone, or reopen the app while
the previous scan is still walking engines at 30 seconds apiece, and two scans
run at once over the same fields:

- `getEngines()` did `seenEngines.clear()` on entry, so scan 2 wiped the dedupe
  set that scan 1's probe callback was about to read -- which is how the engine
  list came out different every time;
- `finalizeScan()` did `removeCallbacksAndMessages(null)` on the SHARED handler,
  cancelling the other scan's watchdog;
- and both scans reached `finalizeScan()` and each did
  `LangStore.languages.clear()` + `rebuildFromScan()` + `persistAll()` with its
  own half-finished engine list. **That is the 2, 3, 4, 5, 6, 7.**

**This is our refactor's bug, not AutoTTS's**, which is the same distinction that
made `releaseWaitWithoutSpeaking` safe to write: the defect exists because the
code was moved into a shared object, not because AutoTTS does something we left
out.

### The fix is AutoTTS's own shape, restored
- **`seenEngines` is gone.** `getEngines(ctx, seen)` takes the caller's map, so
  the dedupe set is per scan exactly as AutoTTS's `J` is per Activity. Nothing
  outside `EngineFinder` ever read it.
- **A generation counter decides who may publish.** `scanGeneration` is bumped at
  the top of every scan; `finalizeScan` returns immediately if a newer scan has
  started, so a superseded scan writes nothing. `scanNextEngine` checks it too,
  so the old scan stops walking engines instead of fighting the new one for the
  progress line and holding engine bindings open.
- **The watchdog is cancelled by identity**, `removeCallbacks(myTimeout[0])`
  rather than clearing the whole handler.

### THE LATE-INIT RACE IS FIXED, FROM AOSP (owner override, 2026-09-09)
*"properly sources ke through fix karo ... ham log is per depend rahenge na to
achha nahin rahega ... latency bilkul nahin aani chahie."* The section above had
recorded this race as AutoTTS's own and left it under rule 5. The owner has
overridden that explicitly, so it is fixed -- and read out of
`frameworks/base/core/java/android/speech/tts/TextToSpeech.java` rather than
reasoned about.

**What was wrong.** There was ONE shared `OnInitListener` reading the mutable
`index`, and the 30 s timeout advanced the walk **without shutting the abandoned
client down**. A slow engine's `onInit` therefore arrived after the walk had moved
on and was attributed to the NEXT engine: it set the shared `initFired`, masking
that engine's own timeout; it read `holder[0]`, which by then held a different
client; it could mark the wrong index failed; and it called `scanNextEngine()` a
second time, so an engine was skipped. Every abandoned client also stayed bound
for the life of the process.

**Three facts from AOSP decide the fix:**

| line | what it says |
|---|---|
| `shutdown()` 956-964 | *"Special case, we are asked to shutdown connection that did finalize its connection"* -- while still connecting it calls `mConnectingServiceConnection.disconnect()`, which is `unbindService`. **After that `onServiceConnected` never arrives, so `dispatchOnInit` never runs.** |
| `dispatchOnInit` 930-938 | calls the listener then sets `mInitListener = null`, so one client fires `onInit` **at most once** |
| 871, 877, 907, 2385, 2476 vs 2324 | **every INLINE dispatch is ERROR.** The only one that can carry SUCCESS is inside `SetupConnectionAsyncTask.onPostExecute`, which is always asynchronous |

So **shutting the abandoned client down at the timeout is what PREVENTS the late
callback**, and it releases the binding in the same move. That is the fix, and it
is AOSP's own mechanism rather than a guard invented here.

That third row is what makes the code safe to write: on SUCCESS the constructor
has long returned and the client cell is set; on the inline ERROR path the cell is
still null and that path does not need a client.

**Each engine now owns its whole step** -- its index, its client, its timeout and a
one-shot `handled` flag, all captured together. `handled` is the belt to
`shutdown()`'s braces: `unbindService` stops future callbacks, but one already
queued on the main looper can still land, and such a callback now releases its own
client and returns **without touching `failed` and without advancing the walk**.
No lock is needed -- every path here is the main thread, because
`onServiceConnected` and `onPostExecute` are, and the inline ERROR dispatch runs on
the constructor's thread, which is also main.

**NO LATENCY IS ADDED, and this was the owner's condition.** Nothing new waits.
The 30 s per-engine and 180 s overall timeouts are AutoTTS's own numbers and are
untouched. The change only stops abandoned work from continuing, so the scan does
strictly less than before: a timed-out engine's binding is released at once
instead of being held for the life of the process, and a superseded scan stops
walking.

**And there is no faster API to move to, which was checked rather than assumed.**
`TextToSpeech.getEngines()` returns `EngineInfo` only -- name, label, icon -- so
voices genuinely require binding each engine. The `Executor`-based init that would
make dispatch explicit is a **private `@hide` constructor**; the three public ones
take no executor. There is nothing newer to adopt here.

### Checked against AutoTTS and deliberately NOT changed
- **the engine list is built the same way.** `B0()` is our `getEngines`: the same
  three `queryIntentServices` flag passes (131072, 128, 0) with a dedupe map;
  then the probe's `getEngines()` adds what that missed, skipping its own package.
  Identical.
- **the probe-failure path matches.** AutoTTS shows a Toast and calls `z0()`;
  ours shows a Toast and calls `finalizeScan()`, and `z0` **is** our
  `finalizeScan` -- distinct the failed indices, reverse-sort, remove, rebuild
  the language list, persist, then make a new `TextToSpeech`.
- **THE LATE INIT CALLBACK: this bullet is SUPERSEDED -- the owner overrode rule
  5 the same day and it is fixed.** It used to say the race was AutoTTS's own
  (`j.onInit` really does set `M = true`, clear `N` and compare against
  `c3.n.b.get(L)` with no generation of its own) and must not be touched. See
  "THE LATE-INIT RACE IS FIXED, FROM AOSP" below for what replaced it.
- **`D0()`'s index arithmetic was NOT re-derived.** CFR renders it as
  `this.L = n3 + 1` followed by `while ((n3 = ++this.L) < size && get(L).a())`,
  which reads as a double increment and is exactly the ambiguous shape rule 7
  says to take to smali. Ours is `index++` then skip while self-engine, which is
  clear and has been scanning correctly. Chasing an ambiguous decompile to
  "match" it risks breaking a working walk for nothing.

## THERE IS NO `NativeEngine` CLASS ANY MORE (owner, 2026-09-09)
*"native engine wala class ... APK ko unpack karke dekhta hun to yah alag class
padta hai ... vah sari native method aa jaaye services wale ke andar hi, alag se
class na bane."*

The owner decompiled the shipped APK and found `NativeEngine` sitting there under
its own real name. That was not an accident and it was not R8 failing: **a class
that holds native methods cannot be renamed or merged away**, because JNI resolves
by symbol name and the symbol contains the class name. `proguard-rules.pro` had a
`-keep` for exactly that reason, so the class was pinned by design.

The seven `external fun`s now live in **`EasyVoiceTtsService`'s companion, marked
`@JvmStatic`**, and `NativeEngine.kt` is deleted.

### `@JvmStatic` on a companion `external fun` is the ONE form that works
All three candidates were compiled with the project's own kotlinc 2.4.20 and read
back with `javap`, rather than reasoned about:

| Kotlin form | where the native method lands | verdict |
|---|---|---|
| instance member of the class | `EasyVoiceTtsService`, but non-static | needs an instance, and **three** of the twelve call sites are in the companion |
| plain `companion object` member | **`EasyVoiceTtsService$Companion`** | the separate class is still there, and the symbol gains `_00024Companion` |
| **`@JvmStatic` companion member** | **`public static final native` on `EasyVoiceTtsService` itself** | one class, callable unqualified from both scopes -- **taken** |

So the JNI symbols moved from `Java_com_sachinbaria_easyvoice_NativeEngine_*` to
`Java_com_sachinbaria_easyvoice_EasyVoiceTtsService_*`, in the core and in
`tools/verify/latency/main.cpp`, which declares them by hand.

**`System.loadLibrary` is safe where it is, and that was verified too.** The
companion's `init` block compiles **into `EasyVoiceTtsService.<clinit>`** --
`javap -c` shows the `ldc "easyvoice_core"` and `invokestatic
System.loadLibrary` right there in the outer class's static initialiser. So
touching any of these statics initialises the class and loads the library first;
it does not depend on the companion being touched separately. That was the one
way this change could have failed at runtime with `UnsatisfiedLinkError`.

### Proven, not assumed
**`tools/verify/latency/run.sh` links the REAL core and calls the REAL symbols
through a genuine `JNIEnv`.** It compiled, linked and ran clean after the rename,
which is exactly what a mismatched symbol name could not do. Timings unchanged
(165 chars 0.23 ms, the 3,520-char ceiling 2.62 ms).

### AND THIS WAS THE ONLY CLASS LEFT WITH A REAL NAME
Worth writing down so the question does not come back. After this change
`proguard-rules.pro` contains **no `-keep class` rule at all** -- only
`-keepclassmembers`. So the classes a decompile can still name are exactly the
**eight the manifest forces**, because Android instantiates them by name:

    EasyVoiceTtsService  MainActivity  AboutActivity  LanguagesActivity
    ModeSettingsActivity VoiceSetupActivity  CheckVoiceData  GetSampleText

Nothing can change those. Everything else -- `LangStore`, `EngineFinder`,
`IsoCodes`, `EasyVoiceLogger`, `SampleTexts`, `SharedPrefsManager`, `VoiceRows`,
`EvActivity`, `LangEntry`, `TextChunk`, `RequiredEnginesItem` -- is obfuscated to
a short name in the root package by `-repackageclasses ''`. **`NativeEngine` was
the single exception, and it is gone.**

## THE NATIVE FLAGS WERE REDONE PROPERLY, AND THE OLD PASS WAS WRONG TWICE (owner, 2026-09-09)
*"R8 or baki native type ke jo rules hai ... sare rules lagakar aur bhi optimise
kar dena ... extreamli rules laga do sabhi jagah per full full extremely."* The
section below this one measured these flags once and rejected two of them. **Both
rejections were wrong, and this pass proves it rather than arguing.** Read this
one; the one below is the record of how it was first done.

### What the earlier pass got wrong
- **`-fno-exceptions -fno-rtti` was called "a real behaviour change".** It is not,
  and one grep settles it: there is **not one `try`, `catch`, `throw`,
  `dynamic_cast` or `typeid`** in `tts_engine_core.cpp` or anywhere in CLD2.
  Nothing can be caught that was not already going to `terminate`.
- **`-Oz` was called "+12,648 WORSE".** True at the time -- with exceptions on and
  no LTO. With `-fno-exceptions` and ThinLTO it is **16,632 bytes BETTER**.
- **The biggest apparent win is already banked, and that had to be checked.**
  `--pack-dyn-relocs=android` measured -71,696 on a host link -- and **clang's own
  driver already adds it below API 28** (`clang/lib/Driver/ToolChains/Linux.cpp`
  line 288, read at the source), which is exactly our `minSdk 24`. Adding the flag
  would change nothing. The NDK's own cmake files were checked too, over HTTP range
  requests into the 738 MB zip rather than downloading it: they set `ANDROID_RELRO`
  and say nothing about relocation packing.

### The measurement, against a base that already carries what the NDK adds
So every number here is what a real Android build actually gains:

| | raw .so | gzipped | x2 ABI download |
|---|---|---|---|
| base (today + what the NDK already adds) | 6,464,816 | 4,765,627 | -- |
| no exceptions/rtti/unwind + inlines-hidden | **-42,864** | -17,419 | **-34,838** |
| + `--icf=safe` | -45,760 | -17,492 | -34,984 |
| + `-flto=thin` | -58,896 | -19,832 | -39,664 |
| + `-Oz` instead of `-Os` | **-75,528** | **-26,463** | **-52,926** |

**Measured zero or noise, and NOT added:** `--exclude-libs,ALL`, `--hash-style=gnu`,
`--as-needed`, `-z nostart-stop-gc`, `-fmerge-all-constants` (+528),
`-fno-semantic-interposition` (0). `--icf=all` beats `--icf=safe` by 448 bytes and
can fold two functions to one address, so `safe` is taken.

### The codegen flags were PROVEN, which closes a limitation this file recorded
`-Oz` and `-flto=thin` change codegen, and the older note said plainly that the
harnesses could not certify such a flag because they compile at their own `-O1`/
`-O2`. **That is fixed: all four harnesses now honour `EV_CXXFLAGS`**, and were
re-run under the exact flags that ship:

    EV_CXXFLAGS="-Oz -flto -fno-exceptions -fno-rtti -fno-unwind-tables \
                 -fno-asynchronous-unwind-tables -fvisibility-inlines-hidden"

    segmenter        IDENTICAL over 163,296 cases
    normaliser       IDENTICAL, 1,062 mappings over 1,114,112 code points
    script family    IDENTICAL over 15 sets x 1,114,112 code points
    latency          UNCHANGED within noise -- the 3,520-char ceiling reads
                     1.11 ms against 1.16 ms, and 165 chars is 0.15 vs 0.16

**Latency mattered more than the bytes here** and was checked for exactly that
reason: `-Oz` can cost speed, and this app's first rule is that it must not. It
does not, because the hot path is table lookups rather than code.

**And the one way this could break at runtime was checked:** `nm -D --defined-only`
finds **7 of 7** `Java_com_sachinbaria_easyvoice_*` entry points on the most aggressive
build. A missing symbol would be `UnsatisfiedLinkError` on the first utterance.

### The R8 side is already at its limit, and the two remaining levers are stated
`isMinifyEnabled`, `isShrinkResources`, R8 full mode, `-repackageclasses ''`,
`-allowaccessmodification` and the `Intrinsics` strip are all on. Two things are
deliberately NOT done:
- **`-keepattributes SourceFile,LineNumberTable` STAYS.** Dropping it shrinks the
  dex, and it also deletes the line numbers from the stack trace
  `EasyVoiceLogger` writes into `easy_voice.log` -- the file the owner sends when
  reporting a bug. Same reasoning as not stripping `android.util.Log`.
- **`androidResources.localeFilters` (locale filtering) is the OWNER'S CALL.**
  androidx ships **7,646 string entries across 86 locales** (measured from the
  three aars: compose.ui 1,719, material3 5,670, foundation 257). Filtering to
  English would drop about 85/86 of that from `resources.arsc` -- the only
  legitimate way to reduce those strings. The cost: on a phone set to Hindi,
  TalkBack would announce "Tab", "Switch", "On", "Off" in English instead of
  Hindi. Say the word and it is one line.

### THE STRINGS ARE androidx's AND DELETING THEM BREAKS TALKBACK -- asked again 2026-09-09
The owner listed `tab`, `switch_role`, `state_on`, `state_off`, `selected`,
`not_selected`, `template_percent`, `m3c_dropdown_menu_*`, `m3c_dialog`,
`default_popup_window_title`, `default_error_message`, `in_progress`,
`indeterminate`, `state_empty`, `androidx_compose_foundation_autofill` and said
*"TalkBack already announce karta hai to ye sab faltu add kar rakhi hai ... hata
dena"*. **The premise is backwards, and it is now proven at the source rather
than asserted.** Each aar was downloaded and grepped:

    tab, switch_role, state_on/off, selected, not_selected,
    template_percent, in_progress, indeterminate, state_empty,
    default_popup_window_title, default_error_message   <- androidx.compose.ui
    m3c_dialog, m3c_dropdown_menu_collapsed/expanded/toggle <- material3
    androidx_compose_foundation_autofill                 <- compose.foundation

**Our `strings.xml` contains exactly one string, `app_name`.** Not one of those
names is declared or referenced anywhere in our code -- the only greps that hit
are COMMENTS in `ComposeTheme.kt` and `LanguagesActivity.kt` explaining where the
words come from.

**And they are not "extra beside" what TalkBack says -- they ARE what TalkBack
says.** The accessibility delegate reads "Tab" out of `R.string.tab`, "Switch"
out of `switch_role`, "On"/"Off" out of `state_on`/`state_off`,
"Selected"/"Not selected" out of `selected`/`not_selected`. Delete them and the
role and state announcements this app spent three sessions getting right go
silent.

**This was already proven the hard way once.** Overriding one of them --
`default_popup_window_title`, with an empty string -- shipped on 2026-09-04 and
was reverted the same day, because an untitled window makes a reader fall back to
"sub panel", the activity and the package name. The owner heard it and accepted
the revert. `strings.xml` carries a comment saying so.

## THERE IS NO NATIVE R8, AND THAT IS MEASURED (owner asked 2026-09-09)
*"R8 mein to aapne shrink kar diya hai ... to native size bhi file size kam ho
jaani chahie na ... native side mein jaisa kuchh compiler hoga na jiske through
bilkul file size kam ho jayegi."*

A fair question with a disappointing answer, so here is the evidence rather than
the opinion. **R8 shrinks by deleting unreachable CODE. This library is not code.**

    .rodata  (CLD2's lookup tables)   6,253,216 bytes    95%
    .text    (every line we wrote)      110,533 bytes   1.7%

Every one of those tables is reached from the detector, so there is nothing for a
garbage collector to collect -- and **`-Wl,--gc-sections` was already enabled**,
paired with the `-ffunction-sections -fdata-sections` in `build.gradle.kts`, so
the one flag that IS R8-shaped has been doing its job all along.

**Every remaining candidate was built and weighed**, against the real source list,
with the project's own flags (host clang 18 + lld; absolute bytes are x86-64, the
deltas are what transfer):

| flag | delta | verdict |
|---|---|---|
| `-Oz` instead of `-Os` | **+12,648** | **WORSE.** Measured, not guessed |
| `-Wl,--icf=all` | -3,696 | noise, and it can fold two functions to one address, so a function-pointer compare could change meaning |
| `-Wl,--exclude-libs,ALL` | **0** | exactly nothing |
| `-fno-exceptions -fno-rtti` | -28,256 | a real behaviour change; the owner said "bina kuchh badle" |
| **`-Wl,--strip-all`** | **-47,184** | **free and safe -- TAKEN** |
| all the safe ones together | -52,648 | 0.8% of the library |

**`--strip-all` keeps the app working, and that was checked rather than hoped:**
it removes `.symtab` and `.strtab` only. All **seven** `Java_...` JNI entry points
live in `.dynsym`, which a shared library must keep to be loadable, and `nm -D
--defined-only` finds all seven after stripping.

**And the honest number is smaller still.** The APK stores `.so` **compressed**
(`useLegacyPackaging = true`, which is already the smaller of the two packaging
choices for download size). Gzipped, the library is 4.78 MB, and stripping saves
**10,621 bytes of actual download**. That is 0.2%.

**THE REAL APK, FROM THE RELEASES API, IS WHERE THIS LANDS.** Build 849 is
**11,428,505 bytes (10.90 MB)**, and the compact-table build 818 was 3,837,769 --
so the full table set the owner chose on 2026-09-08 is about **+7 MB**, exactly as
that section predicted. Against that:

    native .so, two ABIs, compressed      ~9.6 MB      ~88% of the APK
    everything else (dex, resources)      ~1.3 MB
    what every flag above can save          10 KB      0.09%

**So the flags are finished. Do not chase them again.** The two levers that would
actually move this are both already recorded above and both are the owner's call:
the **full CLD2 table set** (+4.91 MB per ABI over the compact one, chosen on
2026-09-08 for 183 languages instead of 82) and the fact that the APK ships **two
ABIs**, which doubles all of it. An AAB, ABI splits, or dropping `armeabi-v7a`
are the only changes with a megabyte in them.

**A limitation worth stating.** The three proof harnesses compile the core with
their own `-O1`/`-O2` under g++, not with the app's flag set, so they cannot
certify that a codegen flag is behaviour-neutral. That did not matter here --
`--strip-all` is a link-time symbol-table removal and cannot change codegen -- but
if a future flag DOES touch codegen, teach the harnesses a `CXXFLAGS` override
first and re-run them under the app's real flags.

## EVERYTHING IS ON THE LATEST STABLE NOW (owner, 2026-09-09)
*"sab kuchh latest hi use karna. Aisa nahin ki AutoTTS mein purane component use
kiye hain to ham bhi pura nahin use karenge ... sab kuchh latest version hi hona
chahie."*

**This is a standing instruction and it OVERRIDES one decision recorded the same
day.** The note beside `core-splashscreen` argued for staying on 1.0.1 because
1.2.0 adds an AppCompat artifact; the owner has taken that cost knowingly. Do not
restore that reasoning, and do not decline a version bump again on the grounds
that the old one still works.

**AutoTTS's own component ages are NOT a reason to stay behind.** That is the
sentence the owner led with, and it is the general rule this section establishes:
rule 5 governs **behaviour** -- what the code does -- never the **version** of the
library or toolchain it is built with.

### What moved, each checked against its own metadata rather than recalled
| | was | now | source of truth |
|---|---|---|---|
| Android Gradle Plugin | 9.3.2 | **9.3.2 -- HELD, see below** | Google Maven `maven-metadata.xml` |
| Kotlin (+ the Compose plugin, which must match exactly) | 2.4.10 | **2.4.20** | Maven Central |
| Gradle | 9.5.0 | **9.7.1** | `services.gradle.org/versions/current` |
| NDK | 29.0.14206865 | **30.0.16248370** | the SDK's own `repository2-3.xml` |
| CMake | 3.22.1 | **4.1.2** | same |
| build-tools | 36.0.0 | **37.0.0** | same |
| `core-splashscreen` | 1.0.1 | **1.2.0** | Google Maven |

**build-tools was a real inconsistency, not just an old number**: `compileSdk` is
37 and build-tools was still 36.0.0.

**Everything else was already current** and that is measured, not assumed --
`activity-compose` 1.13.0, `core-ktx` 1.19.0, `lifecycle-runtime-ktx` 2.11.0,
`compose-bom` 2026.08.00, `material3.adaptive` 1.3.0, `kotlinx-coroutines` 1.11.0,
`test:runner` 1.7.0, `test.ext:junit` 1.3.0, `ui-test-junit4-accessibility` 1.12.0.

### AGP 9.4.0 WAS BLAMED FOR THE accessibility FAILURE AND IT WAS INNOCENT
**READ THE CORRECTION AT THE END OF THIS SECTION BEFORE ACTING ON ANY OF IT.**
Build 849 is where it started, and the first diagnosis below was wrong.

**The `build` job PASSED and published the APK.** Every step green: Install NDK
and CMake, Build APK, Publish. So **NDK r30, CMake 4.1.2, Gradle 9.7.1, Kotlin
2.4.20 and build-tools 37 are all proven to work** -- the four bumps that could
not be tested in the container are now tested by CI, and none of them was the
problem.

**Only `accessibility` failed**, on `:app:mergeDebugAndroidTestAssets`:

    Could not resolve androidx.concurrent:concurrent-futures:{strictly 1.1.0}
      1.1.0 - from lock file
      1.2.0 - transitively via androidx.test.ext:junit:1.3.0
    Could not resolve com.google.guava:listenablefuture:{strictly 1.0}
      ... version resolved in configuration ':app:debugRuntimeClasspath'
          by consistent resolution

That `{strictly}` is **AGP's own consistent resolution**, which pins the
androidTest classpath to whatever the app resolved. 9.4.0 applies it harder, and
the two graphs genuinely disagree: the app resolves `concurrent-futures` 1.1.0
and `listenablefuture` 1.0, while the Accessibility Test Framework drags in guava,
whose `listenablefuture` is the empty `9999.0-empty-to-avoid-conflict-with-guava`
marker.

**It is NOT `core-splashscreen` 1.2.0, and that was measured rather than assumed.**
`tools/fetch-deps.py` resolved the app's graph both ways: `concurrent-futures`
stays 1.1.0 and `listenablefuture` stays 1.0 either way, and the upgrade adds only
`appcompat-resources` plus two `vectordrawable` artifacts.

**Why it is held rather than worked around.** Neither force is safe: pinning
`listenablefuture` to 1.0 puts a second copy of `ListenableFuture` beside guava's,
and the 9999.0 marker is an EMPTY jar that would take the class out of the app.
And none of it can be tested here -- there is no Gradle or Android SDK in this
container -- so a `resolutionStrategy` would be a hunch spending thirteen-minute
CI runs. AGP holds at **9.3.2**, the combination build 848 proved green.

**This is the same carve-out as lifecycle 2.12.0-alpha**: "latest" means the
newest version that actually works, and one that fails the accessibility gate is
not one. Revisit on the next AGP.

**THE CORRECTION (2026-09-09, build 854).** AGP was already back at **9.3.2**
and build 854 failed with the **identical** error, so the diagnosis above is
refuted: AGP 9.4.0 is not the cause and holding at 9.3.2 buys nothing.

What it actually is, measured rather than eliminated by hand-waving:
- **the two graphs genuinely disagree, and always did.** `tools/fetch-deps.py`
  resolved both -- the app resolves `concurrent-futures` **1.1.0** and has no
  guava at all, while adding the androidTest roots brings `concurrent-futures`
  **1.2.0** (via `androidx.test:core:1.7.0`) and **guava 31.0.1-android** (via
  ATF 4.1.1), whose `listenablefuture` is the empty
  `9999.0-empty-to-avoid-conflict-with-guava` marker that `strictly 1.0` can
  never accept;
- **`core-splashscreen` 1.2.0 is innocent too** -- resolved at 1.0.1 and 1.2.0,
  and neither artifact moves; it only adds `appcompat-resources`;
- **by elimination the version that changed the behaviour is Gradle 9.5.0 ->
  9.7.1.** Nothing else in that batch can touch dependency resolution: Kotlin,
  NDK, CMake and build-tools cannot. Both conflicts are older than the batch and
  were simply tolerated before.

**The fix is `android.dependency.useConstraints=false`** in `gradle.properties`,
with the whole reasoning written beside it there. The option was read out of the
**AGP 9.3.2 jar** rather than recalled -- `BooleanOption.USE_DEPENDENCY_CONSTRAINTS`,
`ApiStage.Stable`, and it is exactly what `VariantDependenciesBuilder.
maybeAddDependencyConstraints()` gates on. It affects the debug/androidTest
classpath only; the release APK the owner installs comes from the `build` job,
which passed on every one of these runs.

**THE SECOND CORRECTION (build 856): `android.dependency.useConstraints=false`
DID NOT WORK EITHER.** The option is real -- read out of the AGP 9.3.2 jar,
`BooleanOption.USE_DEPENDENCY_CONSTRAINTS`, `ApiStage.Stable`, gating
`VariantDependenciesBuilder.maybeAddDependencyConstraints()` -- and build 856 set
it and failed with the **same message**, still reasoned *"by consistent
resolution"*. So it does not gate what that message comes from. The line was
removed rather than left in as dead config.

**GRADLE IS BACK AT 9.5.0.** By elimination it is the only variable left, and
9.5.0 is the version build 848 proved green with this exact dependency graph.
Same carve-out as lifecycle 2.12.0-alpha, and the owner's own rule: "latest"
means the newest version that actually works.

**The real repair, for a green baseline rather than mid-firefight:** make the two
graphs agree -- add `androidx.concurrent:concurrent-futures:1.2.0` to the app so
both classpaths resolve 1.2.0, and keep guava's empty `listenablefuture` marker
off the androidTest classpath so the app's `1.0` is not contradicted. Neither can
be tested in this container, so each is one CI run; do them one at a time on top
of a green run, not stacked.

**AGP can go back to 9.4.0 once a run is green** -- it was never the cause. Say
the word.

**THE THIRD CORRECTION (build 857): GRADLE WAS INNOCENT TOO.** 9.5.0 ran (the
error's own doc URL says `docs.gradle.org/9.5.0/`) and failed with the identical
message. So AGP, `useConstraints` and Gradle have each been reverted or set and
each still fails, and `core-splashscreen` was measured twice -- resolving the
app graph at 1.0.1 and 1.2.0 moves neither artifact, it only adds
`appcompat-resources`. **848 really was green and 849 really is the first red**
(checked against the run list, not recalled), so the break is in that commit --
but every candidate in it that can touch dependency resolution is now excluded.

**SO THE FIX ATTACKS THE ERROR, NOT ITS ORIGIN**, and both halves are in
`app/build.gradle.kts` with the reasoning beside them:
- **`implementation("androidx.concurrent:concurrent-futures:1.2.0")`** -- the app
  resolved 1.1.0 and the test graph needs 1.2.0, so the `strictly` pin was
  unsatisfiable. Declaring 1.2.0 makes the pin *become* 1.2.0.
- **`exclude(group = "com.google.guava", module = "listenablefuture")` on every
  `*AndroidTest*` configuration** -- the app has it at 1.0 while ATF's guava needs
  the empty `9999.0-empty-to-avoid-conflict-with-guava` marker. With no dependency
  edge left in that configuration the constraint has nothing to constrain, and
  guava itself supplies `ListenableFuture` there. The app's own classpath keeps
  1.0 and is untouched.

**Gradle stays at 9.5.0 for this run** even though it is now proven innocent --
restoring 9.7.1 in the same commit would add a variable to a run that is already
testing two changes. It is one line once a run is green.

**THE METHOD LESSON, and it is the third time this shape has cost a run.** Both
wrong diagnoses were *mechanically* well-sourced -- the AGP release behaviour and
the AGP jar's own option table -- and both were wrong about the OUTCOME. When a
fix cannot be tested locally and the only test costs thirteen minutes, prefer the
change that is **known** to have been green over the one that is **reasoned** to
work, and keep the reasoned one for a run that can afford to fail.


### LATEST STABLE, not latest published -- and the difference is deliberate
`lifecycle` publishes **2.12.0-alpha02** and `lifecycle-runtime-compose` shows it
as its `<release>`. It stays at **2.11.0**. An alpha is not a version you ship in
the app a blind person depends on every minute, and "latest" in the owner's
instruction means the newest one its authors call finished. Every check in this
project filters `alpha|beta|rc|dev|eap` for that reason.

### What is verified here and what only CI can test -- stated rather than blurred
- **Kotlin 2.4.20 IS verified locally.** `tools/bootstrap.sh` downloads that exact
  compiler and its matching Compose plugin, and `check-all` type-checks the whole
  app with them. A Kotlin regression would have shown up before the push.
- **The dependency graph IS verified**: `tools/fetch-deps.py` re-resolved every
  artifact at the new versions off Google Maven and Maven Central.
- **NDK r30 IS verified safe for `minSdk 24`, and that mattered.** Every NDK
  release raises its floor eventually, and this project has always refused to
  raise `minSdk`, so "the NDK dropped API 24" would have been a silent way to
  break the app for old phones. Read from the NDK's OWN
  `meta/platforms.json` rather than from release notes -- **without downloading
  the 0.74 GB archive**: `dl.google.com` answers range requests (HTTP 206), so
  the zip's central directory was fetched from the tail, walked for that entry,
  and just that member inflated. It says **min 21, max 37** -- 24 clears the
  floor, and the ceiling is exactly our `compileSdk`. **Reuse this trick** for
  any large archive whose metadata is the only part that matters.
- **AGP, Gradle and CMake CANNOT be tested here.** There is no NDK in this
  container and the local `cmake` is 3.28, so CMake 4's semantics cannot be
  exercised. The one thing that could be checked was checked: our
  `cmake_minimum_required(VERSION 3.18.1)` is **above** CMake 4's floor of 3.5, so
  the headline CMake-4 breaking change does not apply to us.
- **If a build goes red, read WHICH STEP failed before backing anything out.** The
  four unverifiable bumps fail in four distinguishable places -- the sdkmanager
  install, Gradle's own startup, the CMake configure, or the native compile -- so
  one run names the culprit. Do not revert the whole set on a single red.

### The Actions versions could NOT be checked, and were therefore NOT touched
`actions/checkout@v4`, `setup-java@v4`, `upload-artifact@v4`,
`android-actions/setup-android@v3`, `gradle/actions/setup-gradle@v3`,
`softprops/action-gh-release@v2` and `reactivecircus/android-emulator-runner@v2`
are all still on their old pins. **This session's GitHub API is scoped to
`bariyasachin96/omni` only**, so every other repository answers *"GitHub access to
this repository is not ..."* -- that is a policy restriction, not something to
route around, and guessing a tag number would be exactly the guesswork rule 6
forbids. Ask for them and they can be bumped from a session that can read those
tags, or the owner can name the versions.

### Navigation Compose is STILL not adopted, and the reason is unchanged
The owner's "integrate whatever library is needed" does not resolve the objection
written up above it, because that objection is not about age: `navigation-compose`
2.10.0 has **zero** accessibility handling (grepped, not assumed), and this app's
per-screen window title is what announces the screen to a blind user. A NavHost
removes the window change and therefore the announcement. It remains the owner's
call and it needs one word; nothing about "use the latest" makes a silent screen
the right outcome.

## FOUR LIBRARIES RESEARCHED AT THE SOURCE, THREE NOT ADOPTED (owner, 2026-09-09)
*"Jetpack navigation components sahi tarike se use kariye ... ab to Google Maven
open ho gaya hai to aap research bhi kar sakte hain proper. Agar mujhe to nahin
pata hai aapko hi pata hoga is app ko jarurat padati hai ya nahin ... lifecycle
... hilt library ... AndroidX startup library."*

The owner delegated the judgement, so each one was read from its OWN artifact off
Google Maven rather than from memory or a blog. **Three are wrong for this app and
one was already present.** The reasons are below so nobody re-opens them on a hunch.

### 1. Navigation Compose -- NOT adopted, and the reason is the owner's ears
`navigation-compose:2.10.0` sources were downloaded and grepped. The result is one
line long and it decides the question:

    grep -niE "semantics|paneTitle|announce|accessib|liveRegion|contentDescription"
      -> ZERO hits across the whole library

NavHost is `AnimatedContent` swapping composables **inside one window**. It has no
accessibility handling of any kind.

**That is exactly what this app currently relies on.** Every screen is its own
Activity with `android:label` in the manifest -- "About", "Languages", "Mode
settings", "Voice setup" -- and a screen reader speaks a window's title when the
window appears. **That announcement IS how a blind user knows which screen they
landed on**, and this file already records two rounds of bugs getting it to fire
exactly once (the `focusOnOpen` removal and the two `setTitle` calls in
`onCreate`). Migrate to a NavHost and there is no new window, so **there is no
announcement at all** -- the owner would open Languages and be told nothing.

It could be rebuilt with `Modifier.semantics { paneTitle = ... }` per destination
(the app already does this once, on the main pager). But that is unproven for this
app, cannot be tested in this container, and lands on the path the owner walks
every few seconds. Twice this year a change that was correct about the mechanism
was wrong about the outcome on exactly that path.

**And it buys this app nothing.** No deep links (there are none and none are
wanted), no shared-element transitions (the owner is blind and the app
deliberately has no decorative motion), no nested graphs, no ViewModel scoping --
there are no ViewModels. Activities already survive configuration change and
already give predictive back for free via `enableOnBackInvokedCallback`.

**If the owner wants it anyway it is doable** -- one `paneTitle` per destination
plus an `AccessibilityChecksTest` case for each, so the announcement is proven on
the emulator rather than hoped for. Say the word; it is not being done on my own
judgement in either direction.

### 2. Lifecycle -- already correct, and it found the one real bug of this pass
`lifecycle-runtime-ktx:2.11.0` is declared and **is the current stable** (2.12.0
is alpha). Nothing to change there.

What the lifecycle read DID find is a genuine resource leak, in two places:

    MainActivity.testTts     = TextToSpeech(this, null, "com.sachinbaria.easyvoice")
    VoiceSetupActivity.testTts = TextToSpeech(this, null, "com.sachinbaria.easyvoice")

`TextToSpeech` holds a binding until `shutdown()` is called. **Neither was ever
shut down**, and nothing declares `android:configChanges`, so every rotate, fold,
resize and theme change destroys the Activity and leaks the connection plus the
Context it was built with.

**Only ONE of them was fixed, and the split is rule 5.**
- **`MainActivity` WAS left leaking on purpose, and the owner overrode that on
  2026-09-09** -- *"han yah jo MainActivity wala hai vah bhi fix kar dena"*. It is
  fixed now: `onDestroy` shuts the client down, and `newTestClient()` shuts down
  the previous one before replacing it, because the scan can finish more than
  once in one Activity. **DELIBERATE DEPARTURE**, on the owner's word.
  The reason it needed that word: AutoTTS's `NewSettingsActivity` creates two
  clients (`this.F` at :397 and `c3.n.g` at :473) and its whole `onDestroy` is
  `K.removeCallbacksAndMessages(null); super.onDestroy();` -- it shuts down
  neither, ours was that byte for byte, and rule 5's forbidden-justification list
  names "prevents a leak" explicitly.
- **`VoiceSetupActivity` IS fixed**, because it has no AutoTTS counterpart at all.
  AutoTTS has one settings Activity with one client; this screen exists only
  because the Voices tab became its own Activity in the 2026-08-13 Configuration
  departure, and the owner opens it **once per language**, so ours leaks several
  times per sitting where AutoTTS's leaks once. The client is ours, so releasing
  it is not a decision about AutoTTS's behaviour. It had no `onDestroy` at all.

**State across configuration change was checked too and is deliberately fine.**
There is no `rememberSaveable` anywhere and that is correct rather than an
oversight: almost every `remember { mutableStateOf(...) }` is seeded from the
**statics** (`EasyVoiceTtsService.*`), which are process-scoped and survive the
Activity, so a rotation re-reads the right value. The genuinely UI-only state that
does reset is the selected tab and the Languages search box -- both AutoTTS resets
too, and neither has been reported.

### 3. Hilt -- NOT adopted, and it would fight an enforced invariant
`hilt-android:2.60.1`. There is nothing here for it to inject:
- **there is no `Application` class at all** (checked: zero matches, and the
  manifest declares none), so `@HiltAndroidApp` would mean adding one purely to
  host a framework;
- **every piece of state is deliberately static.** That is the owner's own
  instruction -- *"sab kuchh static rakho ... preferences wala sahi nahin rahta"*
  -- and it is not a style preference: **`invariants.sh` #4b FAILS THE BUILD** if a
  screen reads a setting from preferences instead of the static. `LangStore`,
  `EasyVoiceLogger`, `EngineFinder` are `object`s; `SharedPrefsManager` is a thin
  per-screen wrapper. Hilt's whole value is replacing exactly that with injected
  scopes;
- it needs KSP or kapt, so every build gets an annotation-processing round;
- it adds to the APK, against a recorded "APK size kam kar do";
- and its usual payoff, swapping fakes in unit tests, does not apply -- the tests
  here are instrumented ATF checks driving the real screens on an emulator.

So it costs build time, size and an argument with an invariant, and returns
nothing this app can use.

### 4. AndroidX Startup -- ALREADY IN THE APK, and nothing of ours belongs in it
`androidx.startup:startup-runtime:1.1.1` is **already on the classpath**, pulled in
transitively by `emoji2`, `lifecycle-process` and `profileinstaller`. Its
`InitializationProvider` ContentProvider therefore already runs at every process
start. Adding the dependency would change nothing.

The question is only whether to write an `Initializer`, and there is nothing to
put in one:
- there is no app-wide initialisation. Every entry point loads lazily and on
  purpose -- `LangStore.ensureLoaded(this)` per Activity, `loadAllSettings()` in
  the service -- and **INVARIANTS #17 enforces** that any Activity which persists
  also loads first;
- the one thing that looks like a candidate, seeding `EasyVoiceLogger` in both
  `MainActivity.onCreate` and the service's `onCreate`, is a port of `c3.p`, which
  AutoTTS seeds lazily through `p.f(context)`. Moving it into a process-start
  initializer changes WHEN it is seeded, which is rule 5 territory and not a UI
  question;
- and the app's first priority is that the TTS service starts fast --
  *"latency bilkul aani hi nahin chahie"* -- so adding work to every process
  start, including the one a screen reader triggers, is the wrong direction.

### The dependency audit that came with it: everything current but one, and that one stays
Every declared coordinate was checked against its `maven-metadata.xml`:

    activity-compose 1.13.0        current      core-ktx 1.19.0            current
    material3.adaptive 1.3.0       current      lifecycle-runtime-ktx 2.11.0 current
    compose-bom 2026.08.00         current      kotlinx-coroutines 1.11.0   current
    ui-test-junit4-accessibility 1.12.0 current test:runner 1.7.0          current
    test.ext:junit 1.3.0           current
    core-splashscreen 1.0.1        <-- 1.2.0 exists, and 1.0.1 STAYS

**`core-splashscreen` WAS the only one behind, and the owner then reversed the
decision below in the very next message -- it is on 1.2.0 now. Read the
"EVERYTHING IS ON THE LATEST STABLE" section above; what follows is the
measurement, which is still accurate, and NOT the conclusion.** The public API
of 1.0.1 and 1.2.0 is **identical** (`javap` over both aars gives the same
members), the class lists match but for one inner lambda, and 1.2.0 adds a
runtime dependency on **`androidx.appcompat:appcompat-resources:1.7.0`**, a
library this project did not otherwise have. That is the price of being
current and the owner has taken it.

## THE LOCAL CHECK NOW RESOLVES androidx, AND IT WENT FROM 1,254 ERRORS TO 0 (owner, 2026-09-09)
*"ab Maine network access full de diya hai dekh lijiye ab."* They did, and this
is what it bought. **Measured from this session, not recalled:**

    dl.google.com        302   <- was "CONNECT tunnel refused"
    maven.google.com     301
    repo1.maven.org      200

and a real fetch, because a 302 on the root proves nothing: `material3-1.4.0.pom`
200/3,667 B, `compose-bom-2026.08.00.pom` 200/41,126 B, `gradle-9.3.2.pom`
200/9,034 B. The docs say the change takes effect on a NEW session and the
running one keeps its policy; **this container picked it up anyway**, so it was
used rather than deferred.

**THE HOLE THIS CLOSES IS THE ONE THIS FILE HAS COMPLAINED ABOUT FOR WEEKS.**
`kotlin-typecheck.sh` reported ~1,254 errors and the whole apparatus around it --
the baseline diff, the "our-own-name" counter, "do not chase these" written into
six separate sections -- existed to work around the fact that it could not
resolve a single androidx symbol. It now reports **0**, and the count is real.

    before   ~1,254 errors, none of them meaningful, Compose unchecked
    after         0 errors, and a Compose mistake fails locally

**And it got FASTER, which was not the point but is worth knowing.**
`tools/check-all.sh` now runs in **55 seconds** where the note in this file said
two minutes -- kotlinc no longer has to produce and format 1,254 error messages.
So the better check is also the cheaper one; there is no reason to skip it.

### Four pieces, each measured
| piece | what it fixed |
|---|---|
| **android.jar is API 37** -- the app's own `compileSdk`, unpacked from `platform-37.0_r02.zip` off `dl.google.com` | `Voice`, `AudioAttributes`, `Settings$Global`, `PackageInfoFlags`, `getLongVersionCode`, `generateViewId` all resolve. Every "known noise signature" in this file is gone with them. |
| **`tools/fetch-deps.py`** -- 110 artifacts resolved from `app/build.gradle.kts` | every androidx / Compose / Material3 call site |
| **`-jvm-target 17`** matching `compileOptions` | **218 of the first 245 errors**: kotlinc defaults to 1.8 and answers every androidx inline function with "cannot inline bytecode built with JVM target 11" |
| **`tools/check/genr.py`** -- generates R from `res/` the way AGP does | the last 26, all `unresolved reference 'R'`, plus one inference cascade |

### The Compose compiler plugin is on, and it earns its place in one test
`kotlin-compose-compiler-plugin:2.4.10`, the same version `build.gradle.kts`
applies. Without it this is legal to kotlinc and illegal to Compose:

    fun NotComposable() { Text("hi") }
    without the plugin   0 errors
    with the plugin      functions which invoke @Composable functions must be
                         marked with the @Composable annotation

**USE THE PLAIN ARTIFACT, NEVER `-embeddable`.** The embeddable one is shaded
against `org.jetbrains.kotlin.com.intellij`, which the kotlinc CLI's preloader
classloader does not provide -- it dies with `ClassNotFoundException:
org.jetbrains.kotlin.com.intellij.psi.PsiElement` before compiling anything.

### PROVEN TO FIRE, four negative tests, because a quiet checker is the worst outcome
    drop @OptIn(ExperimentalMaterial3Api::class)   3 errors  <- IS build 827
    R.drawable.ic_settings -> ic_settingz          1 error
    Text("Settings") -> Text(42)                   1 error
    @Composable called from an ordinary function   2 errors
    unmodified tree                                0 errors

The first is the exact failure that broke build 827, reproduced locally with the
same three `e:` lines. The second is new coverage: `xmlcheck.py` resolves
references made from XML and **nothing checked the ones made from Kotlin**, so a
misspelled `R.drawable.*` used to be caught only by AAPT in CI.

### THE `own()` HEURISTIC IS GONE -- IT FIRED A FALSE FAILURE, AND THAT IS THE LESSON
It counted unresolved references to our own names, on the reasoning that a file
which fails to resolve cascades into them. **That reasoning stopped being true
the moment android.jar became real and R was generated**: our own names now
resolve even without androidx, the count reads a legitimate 0, and the guard
built on it announced *"the compiler's wording has changed again"* and exited 1.
A tripwire whose premise has been repaired underneath it does not go quiet -- it
lies. Replaced by two things that are not heuristics:
- **kotlinc really compiled the package** -- assert the class-file count, so an
  empty error list cannot mean "it never saw the sources";
- **an error really would be reported and really would be caught by the grep** --
  compile a deliberate `fun deliberatelyWrong(): Int = "not an Int"` and require
  it to fail. This is what the K1/K2 wording break of 2026-08-27 needed and never
  had.

### Two modes, and REDUCED never fails
**FULL** is the above. **REDUCED** is what a container on the *Trusted* network
level gets: `dl.google.com` refused, so API 15 from Maven Central and no androidx
at all, ~1,112 errors. It prints the diff and **deliberately never exits 1**,
because one added androidx import produces a handful of errors that say nothing
about whether the code is right, and a check people learn to ignore is worse than
no check. `bootstrap.sh` degrades to it silently and says which mode it is in on
every run. **A proxy denial is still not to be routed around with a mirror.**

### Two traps inside `fetch-deps.py`, both found by the jars they silently dropped
- **`[1.12.0]` is a version, not a list.** androidx poms pin with Maven's
  hard-requirement syntax. Read literally it resolves nothing, and that took
  `compose.runtime`, `ui-graphics`, `ui-text` and `ui-unit` -- **the core of
  Compose** -- straight off the classpath while the run still reported success.
- **`androidx.compose.ui:ui` has no jar and that is correct.** It is
  `packaging=pom`, a shim that exists to depend on `ui-android`, where the classes
  are. The resolver reads `<packaging>` and skips those silently.

It parses the roots and the BOM **out of `app/build.gradle.kts` itself**, so it
cannot drift from what the app declares -- a hand-kept jar list would go stale the
first time a dependency is added and say nothing. Version conflicts are settled by
highest-wins; Maven uses nearest-wins, so this can differ, and for a type-check
classpath the newer API surface is the safe direction.

### `set -o pipefail` broke the new self-checks TWICE, in two different ways
Both were silent or misleading failures of a checker that was working, which is
the exact failure mode this whole section exists to prevent. Recorded because a
third one is likely:
- **`grep -q` SIGPIPEs the producer.** The self-test ran
  `kotlinc ... 2>&1 | grep -q ": error: "`. `grep -q` exits on the first match,
  kotlinc takes SIGPIPE, and under `pipefail` the pipeline reports 141 -- so the
  self-test reported "kotlinc is not reporting errors" while kotlinc was printing
  exactly the error asked for. Write to a file and test `-s`, which is what
  `errs()` already did and why `errs()` never had this bug.
- **`find` on a missing directory kills the script with no message.**
  `classes=$(find "$WORK/out" ... | wc -l)` -- in REDUCED mode compilation
  produces no output directory at all, `find` exits non-zero, `pipefail` carries
  it out of the command substitution and `set -e` ends the run between two
  `echo`s. The mode "failed" with a blank line. Wrap it: `$( { find ... || true; } | wc -l )`.

**And the assertion itself was wrong for one mode.** "kotlinc really compiled the
package" cannot hold in REDUCED, where androidx is unresolvable and producing no
classes is correct behaviour. It is FULL-only now. The error-reporting self-test
runs in both, because it is about the compiler and the grep rather than about
this app's dependencies.

### A process trap worth more than any of them
The both-modes verification run failed with `line 126: es: command not found`.
Nothing was wrong with the script. **bash reads a script incrementally, and I
edited it while it was running**, so execution resumed at a byte offset that now
landed mid-token. If a shell script fails with a nonsense fragment as a command
name, check whether it was edited mid-run before debugging a single line of it.

**The Gradle side needed no change and never did.** `google()` IS Google Maven and
was already declared in all three places it can be -- `pluginManagement`,
`dependencyResolutionManagement` (with `repositoriesMode.set(FAIL_ON_PROJECT_REPOS)`)
and `buildscript` -- which is why CI has always resolved AGP, Kotlin, the Compose
BOM and the rest and published an APK. What was blocked was this container's
egress, and only that. **Nothing about what the app builds, ships or does has
changed by any of this**; the change is entirely in what can be caught before a
push instead of thirteen minutes into a CI run.

## "1 of 3" WAS BEING SAID TWICE, AND THE SECOND ONE WAS OURS (owner, 2026-09-09)
*"bahut sari jagah per one of three, two of three ... mere khyal se yah thoda
double hai ... jo already TalkBack announce karti chijen hain vah chijen aap
rakhni hi nahin hai."* Right, and the doubled one was the tab strip.

**THE RULE THE OWNER STATED, and it now has a mechanical test:** before adding
any name, state or position, check whether the delegate already writes it onto
the FOCUSED node. If it does, ours is a second voice saying the same thing.

**THE DOUBLE: `MainActivity`'s tab name carried `", N of M"`.** The app has three
tabs, which is exactly the "one of three, two of three" the owner heard. Proven
from androidx's own source rather than argued:
- `PrimaryTabRow` applies **`Modifier.selectableGroup()`** (`TabRow.kt:401`);
- every `Tab` sets **`Selected`** with `role = Role.Tab` (`Tab.kt:177`);
- `setCollectionInfo` derives a `CollectionInfo` from a `SelectableGroup` whose
  children carry `Selected`, and `setCollectionItemInfo` derives THIS tab's index
  by counting its selected siblings (`CollectionInfo.android.kt`).

So the delegate announces "1 of 3" by itself, and it lands on the real node
rather than a fake child, so a reader that walks no fake children gets it too.
Our suffix was a second copy. The name is now the title alone.

**THE STALE JUSTIFICATION IS THE LESSON HERE.** The comment at that line defended
the suffix with the owner's own device test of 2026-08-13 -- and that test was
real. It is simply not evidence any more: the app was **Views and `TabLayout`**
then. `PrimaryTabRow`, the Compose migration and `evControl` all arrived
afterwards, and the mechanism changed without anyone revisiting the note that
rested on it. **A device result is evidence about the code that was running when
it was taken.** Re-date it before quoting it.

**A SECOND FINDING, smaller: a half-declared collection.** The Configuration
three-dot menu's two items carried `CollectionItemInfo(0/1)` while **nothing
published the matching `CollectionInfo`** -- unlike the language dropdown in
`VoiceScreen`, which declares both. `setCollectionItemInfo` writes the developer
property with no cross-check, so a reader was handed a position out of a
collection whose size it was never told, on a two-line action menu. Both
`listItem` arguments are gone. Do not "complete" it with a `collectionInfo`
Column instead -- the ask was less position noise, not more.

### Every other "N of M" in the app was checked and NONE of them is ours to remove
- **the mode radios and the three reading groups** -- `LabeledRadioGroup` and
  `ModesScreen` wrap their rows in `selectableGroup()`, so the "1 of 4" is
  derived by the delegate from the group. **We add nothing there.** That is the
  library announcing itself, which is what the owner asked for.
- **the Languages rows and the Configuration rows** -- `collectionItemInfo` per
  row is ours and must stay: **Compose sets it on no lazy item by itself**, and
  it is what makes a row announce as a list item instead of a button (owner,
  2026-09-04). The `LazyColumn` supplies the container half.
- **the language dropdown in `VoiceScreen`** -- `collectionInfo` on the Column
  plus `collectionItemInfo` per item, a matched pair, because a menu's content
  is not a lazy list and Compose publishes neither.
- **"Language 1 of 3" on Voice setup** is a VISIBLE line, not a duplicate.
  Nothing else tells you which language of how many the Previous/Next pair is
  moving through -- there is no collection on that screen at all. It stays.
- **the slider's `stateDescription = "100 of 500"`** is a REPLACEMENT, not a
  double: `getInfoStateDescriptionOrNull` reads ours first and only falls back to
  `template_percent` **when it is null**. Keeping it matters -- Speed runs 10..500
  where 100 is the engine's own rate, so "20 per cent" would be actively wrong.
  (`template_percent` is the string the owner spotted in the APK; it is
  androidx's fallback for exactly this, and it is why it ships.)
- **the slider's `-`/`+` Toast** is not a position announcement. Those buttons
  are their own focus stop, so nothing re-reads the slider when one is pressed.

### Re-verified in the same pass, so do NOT re-open
- **the dropdown anchor's `stateDescription` / `contentDescription` are NOT a
  double.** `ExposedDropdownMenu.kt` applies both **only** under
  `if (anchorType == SecondaryEditable)`; ours is `PrimaryNotEditable`, so the
  library sets neither and our two lines are the only source. Checked in
  androidx-main as well as the pinned api file -- it has not changed.
- **`Selected` does not double with "Selected".** For a non-Tab node the delegate
  sets `info.isChecked` AND a `stateDescription` of "Selected"/"Not selected",
  and androidx's own comment says why: TalkBack would otherwise say "checked".
  The stateDescription is what TalkBack speaks, once.
- **a Switch's "On"/"Off"** comes from `ToggleableState` + `Role.Switch` in the
  same function, guarded by `stateDescription == null`. We pass `toggle` and no
  `state`, so the library's own words are used.
- **A LATENT androidx BUG, worth knowing but not ours to trip.**
  `setCollectionItemInfo` has **no `return`** after the developer branch, while
  `setCollectionInfo` does. So a node carrying its own `collectionItemInfo`
  *inside a `selectableGroup`* gets the info written twice and the group-derived
  index wins. Nothing in this app does that -- our radio rows pass no `listItem`
  and our list rows have no selectable-group parent -- and it must stay that way.

**Sizes, switches, checkboxes and radio buttons: the emulator job is the answer,
not a reading.** `AccessibilityChecksTest` runs Google's Accessibility Test
Framework over **29 screen states in BOTH colour schemes** on every CI run, and
its preset includes the touch-target and contrast checks. That job **fails the
build**, so the 48dp minimum and every contrast pair are measured on the real
app every time rather than argued here.

## THE THEME IS MATERIAL 3's OWN AND IT FOLLOWS THE SYSTEM (owner, 2026-09-08)
*"sare buttons ke colour ... sab kuchh accessibility ke hisab se sahi hai na ...
material accessibility guideline mein kya kahta hai, kaisi theme rakhni chahie
... library se hi import karna hai, extra khud likhne ki jarurat nahin ... system
dark hai to app mein bhi dark, system light hai to light."*

**Two things changed and both are removals.** The app had ONE hand-built dark
scheme with fourteen colours picked by hand, and it stayed dark whatever the
phone was set to. It now takes `lightColorScheme()` and `darkColorScheme()`
**unmodified** and picks between them with `isSystemInDarkTheme()`.

**WHY UNMODIFIED IS THE ACCESSIBLE ANSWER, MEASURED RATHER THAN ASSUMED.**
Material 3 builds every scheme from tonal palettes, and the accessibility of a
colour PAIR is a property of the TONE GAP, not the hue: a role and its `on` role
are placed far enough apart that the pair passes by construction. Both baseline
schemes were resolved from androidx's own `ColorLightTokens`, `ColorDarkTokens`
and `PaletteTokens` and every pair this app draws was put through the WCAG
formula:

| pair | LIGHT | DARK |
|---|---|---|
| body text on the page | 16.23 | 14.35 |
| text on a surface | 16.23 | 14.35 |
| secondary text | 8.88 | 10.91 |
| filled button label | 6.44 | 7.71 |
| accent / outlined button label on the page | 6.12 | 10.91 |
| section header text | 13.32 | 7.23 |
| app bar title on its bar | 13.32 | 7.23 |
| control outline | 4.33 | 5.87 |
| error text | 6.21 | 10.89 |
| text on a menu | 14.85 | 12.57 |

against floors of 4.5 for text and 3.0 for a UI component. **Nothing is close.**
Hand-picking a replacement could only make one of those worse, and it would now
have to be done TWICE.

**FOUR PAIRS READ LOW AND ALL FOUR ARE CONTAINER FILLS, NOT TEXT** -- the section
header bar (1.23 light / 1.99 dark against the page), the divider (1.62 / 1.99),
and the selected chip and switch track (1.23 / 2.00). **They are low in Google's
own baseline, in both schemes**, so "fixing" them means overriding the library
with numbers of ours -- the move this project has had to undo before. None of
them carries information by colour alone: the selected filter chip draws a
**check icon**, a Switch is read by thumb position and its unchecked track is
outlined with `outline` (4.33 / 5.87), and the divider and the header bar are
decoration with 13.32 / 7.23 text on them. And Google's own **Accessibility Test
Framework -- the engine the CI job runs -- has `TextContrastCheck` and
`ImageContrastCheck` and no check for a fill against the page at all** (read from
`AccessibilityCheckPreset.java`, which lists all fourteen).

**The two component overrides that remain are role PAIRINGS, not colours, and
both were re-measured.** The FAB is `primary` / `onPrimary` rather than
Material's default `primaryContainer` / `onPrimaryContainer`, which gives its
shape 6.12 / 10.91 against the page where the default gives 1.23 / 1.99 -- right
for the screen's primary action, and it is why the "invisible FAB" of the
Compose migration cannot come back. The top app bar is `primaryContainer` with
`titleContentColor = onPrimaryContainer`, i.e. the pair, at 13.32 / 7.23.

**DYNAMIC COLOUR WAS RESEARCHED AND DELIBERATELY NOT ADOPTED.**
`dynamicLightColorScheme` / `dynamicDarkColorScheme` **are** in the pinned
material3 1.4.0 (`api/1.4.0-beta01.txt`, both `@RequiresApi(S)`), and the tone
gaps survive a wallpaper-derived palette, so it would not be unsafe. It would
make the app's colours different on every device, which means the accessibility
job would be measuring whatever the emulator's wallpaper produced instead of what
the app ships. A fixed baseline is what makes that job's result mean anything.
Turn it on if the owner asks; do not slip it in.

**There is NO contrast-level API to adopt.** Android 14's system contrast setting
and M3's high-contrast schemes are **not** in material3 1.4.0 -- `grep -i contrast`
over that api file returns nothing. Do not invent one.

### `enableEdgeToEdge()` now takes NO arguments, and the note that argued against that is REVERSED
The section below ("Both `SystemBarStyle`s are stated explicitly, and the default
would have been a real bug") was correct **for an app that ignored the system**
and is now exactly wrong. `SystemBarStyle.dark(...)` pins LIGHT bar icons; over a
light window the clock and the signal icons disappear. The bare
`enableEdgeToEdge()` is right, and it is not a shortcut -- its defaults, read
from `EdgeToEdge.kt`, are `auto(TRANSPARENT, TRANSPARENT)` for the status bar and
`auto(DefaultLightScrim, DefaultDarkScrim)` for the navigation bar, so the scrims
are androidx's own recommended values instead of two of ours, and they are used
only on API 28 and below.

**The two detectors cannot disagree, and that is what makes it safe:**

    SystemBarStyle.auto  (resources.configuration.uiMode and UI_MODE_NIGHT_MASK) == UI_MODE_NIGHT_YES
    isSystemInDarkTheme  (LocalConfiguration.current.uiMode and UI_MODE_NIGHT_MASK) == UI_MODE_NIGHT_YES

the same predicate on the same field, so the bar icons and the app's colours are
decided by one signal.

**`SystemBarStyle` IS deprecated in androidx-main and is NOT deprecated in
activity 1.13.0**, which this build pins -- checked in that version's api file.
That is the same trap `TabRow` and `ExposedDropdownMenuBox` already sprang here.
**Do not migrate to `WindowCompat.enableEdgeToEdge` on the strength of
androidx-main.**

### The window before Compose draws is split by the night qualifier
`values/styles.xml` is now the LIGHT theme (parent
`@android:style/Theme.Material.Light.NoActionBar`, `windowLightStatusBar` and
`windowLightNavigationBar` **true**) and `values-night/styles.xml` the dark one
(parent `Theme.Material.NoActionBar`, both false). Both framework style names
were confirmed in AOSP's own `core/res/res/values/themes_material.xml` rather
than recalled. `windowLightNavigationBar` also closes a gap the theme always had
-- it was never stated, so that bar's icons were unspecified.

Only `AppTheme` is repeated. `AppTheme.NoActionBar` declares
`parent="@style/AppTheme"`, a resource reference that resolves per
configuration, and `Theme.EasyVoice.Splash` reads `@color/ev_background`, which
does the same -- so the two styles defined once serve both modes and cannot
drift. **`ev_background` is the library's value, not a choice**: `#FEF7FF` is
`ColorLightTokens.Background` = `PaletteTokens.Neutral98` and `#141218` is
`ColorDarkTokens.Background` = `Neutral6`. Keeping them equal to the scheme is
what makes splash-to-Compose a change of content rather than a flash of colour.

### Every screen is now checked in BOTH schemes
`EasyVoiceTheme(darkTheme: Boolean = isSystemInDarkTheme(), content)` -- the
signature Compose's own templates use -- exists so a test can state the scheme
instead of inheriting the emulator's. An emulator image is in exactly one mode,
so leaving it to the device would have meant one of the two schemes never being
rendered under ATF with nothing saying which: the same hole the reading mode and
the Languages list layout each turned out to have.

`setContent` can only be called once per test, so the switch is a state object
the composition reads (`darkScheme`); flipping it recomposes the same tree into
the other scheme and every remembered value -- a typed query, an open menu --
survives, so the interaction tests keep what they set up. `sweepSchemes()` runs
the ATF checks in light and then in dark, and every test goes through it.

**One earlier section is superseded by this one.** "Colour roles we never
declared" argued for replacing `outlineVariant` with `#727880` and
`secondaryContainer` with `#42707F`. Those numbers are gone with the hand-built
palette; the reasoning above is what replaces it. The *contrast tables* in the
older sections describe the OLD palette and are a record, not current fact.

**Blocked while doing this:** `www.w3.org` answers 403 through the egress proxy,
so WCAG's own Understanding pages could not be read here. The floors used are the
ones already recorded in this file, and ATF's source -- which is reachable and is
what CI actually runs -- was read instead.

## THE ACCESSIBILITY JOB NOW COVERS STATES, NOT JUST SCREENS (owner request, 2026-09-04)
*"Sabhi screen per accessibility job apply karo ... to aapko acche se pata
chalega aur jahan per bhi problem aaye vahan per ekadam properly source ke
through fix karna."* Every screen already had a test; what none of them had was
its **other states**. 16 tests to **25**, and the first finding was in the test
harness itself.

**THE SEED WAS NON-DETERMINISTIC, AND IT MAY HAVE BEEN CHECKING THE WRONG
SCREEN.** `prefs.getReadingMode()` reads `EasyVoiceTtsService.modeInt`, whose
default is **0 = "none"**, and `LangStore.ensureLoaded` may then set it from
`auto_mode` -- which is 3 when Google TTS is on the emulator image and 0 when it
is not. So the mode was whatever the device and the previous test left behind.
That matters because **`LanguagesScreen` answers "none" and "dual" with a
one-line "not available" message instead of the list**: the 137-row list, its
search field, its filter chip and its three buttons could have been going
unchecked with nothing saying so. The seed now states `modeInt = 4` (mix -- the
mode the owner runs, which has a language list and shows the Add language
button) and every Advanced flag explicitly.

**The nine states that had never been rendered**, each because a view only exists
after an action or in another branch:

| test | the view nothing had drawn |
|---|---|
| `mainScreenAddLanguageButton` | **the FAB.** It is drawn only at `currentPage == 1` and `mainScreenSettled` starts on page 0, so the one control that once shipped INVISIBLE (Material3 fills an ExtendedFAB with `primaryContainer`, 1.28:1 here) had never been measured |
| `advancedTabEverythingOn` | every switch CHECKED, and the Group size dropdown ENABLED. The four checked/unchecked thumb-and-track ratios in this file were calculator work, never measured |
| `advancedTabPunctuationLocked` | the one DISABLED control (`punctuationModeInt == 3`) |
| `languagesListFiltered` | the chip SELECTED -- its fill is its only boundary (`FlatSelectedOutlineWidth = 0.dp`, transparent border) at a hand-computed 3.44:1 |
| `languagesListSearching` | the **Clear search** button, which exists only once text is typed |
| `languagesListNotAvailable` | the "none"/"dual" branch, where that one line IS the whole screen |
| `configurationTabEmpty` | the first-run empty state |
| `voiceSetupNoVoices` | a language the scan found no voice for |
| `voiceSetupNoLanguage` | no entry at that index at all |

**`ktcheck` now reads `app/src/androidTest` too**, and that was a gap of its own:
the instrumented tests compile ONLY in CI's emulator job, so an unbalanced brace
or a missing import there costs a thirteen-minute run to discover. It is a
structure check and needs no classpath, so it is free. `evpaths.android_test_dir()`
returns `None` when the directory is absent, so a tree without tests skips it
rather than failing. Negative-tested both ways: a deliberate `fun broken( {`
appended to the test file is reported at its real line and the clean file
passes.

**THE SECOND PASS FOUND THE STATES THE FIRST ONE COULD NOT SEE (25 to 29).**
Reading every screen's branches against the test list turned up four views no
test had ever drawn, and one of them was invisible for the same reason the
reading mode was:

**THE LANGUAGES LIST HAS TWO LAYOUTS AND THE DEVICE PICKED WHICH ONE RAN.**
`LanguagesScreen` groups the device REGION's languages above the rest, and
`grouped` is true only when `regionIdx` and `otherIdx` are both non-empty --
where `regionLangs` is built from voices whose `locale.country` equals
`Locale.getDefault().country`. On the emulator's en_US image the GROUPED branch
renders and the flat one never does; on an image with no country it is the
other way round. So one of the two has always gone unchecked, and nothing said
which. `Locale.setDefault(Locale("en", "US"))` is now stated in `seed()` beside
`modeInt`, `languagesListUngrouped` states the other, and each test ASSERTS the
branch it got rather than trusting the image. An `@After` restores the process
locale.

**Grouped is also the branch with the accessibility machinery in it**, which is
what makes leaving it unrendered expensive: two `SectionHeader`s live INSIDE the
`LazyColumn` -- the one thing this document's own rule forbids -- and it is
allowed there only because the list overrides `collectionInfo` with the real row
count and each row's `collectionItemInfo` index runs continuously ACROSS both
groups. If any of that is wrong a reader counts the headings as rows and every
announced position is off by two.

The other two are the empty-result messages, which exist precisely so a blind
user can tell an empty filter from a frozen screen: `languagesListNoMatch` (a
search matching nothing) and `languagesListFilteredNoMatch`. The second string
had no way of being rendered at all -- in mix mode the required languages are
always ticked, so the "My languages" filter alone can never empty the list;
filter PLUS a search that matches nothing can.

**Checked and already covered, so do not add them again:** `voiceSetup` passes
`total = 3` at index 0 and `voiceSetupNoVoices` index 3 of 4, so the Previous/Next
row is rendered with EACH button disabled in turn; every one of the nine screen
composables, `RequiredEnginesDialog` included, has a test.

**A trap this pass hit, worth keeping.** `assertExists` and `assertDoesNotExist`
are MEMBER functions of `SemanticsNodeInteraction`, not top-level extensions like
`onNodeWithText` -- importing them is an unresolved reference and would have
failed the compile in CI. `ktimports` cannot see that, because it does not know
androidx. **Before importing a Compose test symbol, check whether it is a member
or an extension.**

**The rule this establishes for new UI:** a screen's test is not done when the
screen renders. Ask what the screen looks like after a tap, with the switch the
other way, with the list empty, and in the mode the branch above it takes -- and
write one test per view, not per screen.

## I DIAGNOSED THE CONFIGURATION ROW WRONG, AND THE CORRECTION IS THE LESSON (2026-09-04)
The owner reported on build 834 that the three-dot action button beside each
language was unreachable. I reverted the whole screen to `c04fc01` and wrote up
`collectionItemInfo` as the cause. **Both halves of that were wrong**, and the
owner corrected it themselves: *"meri galti thi ki maine action button wale ke
liye ulta sidha bol diya, vah sahi kaam kar raha hai."* The screen is restored to
build 834's version (`bd797b4`).

**Two independent proofs that `collectionItemInfo` is innocent, so this is never
re-litigated:**

1. **Build 834's `accessibility` job was GREEN**, both jobs, all sixteen tests.
   `AccessibilityChecksTest.configurationRowMenuOpen` finds and clicks
   "More actions for English (eng)" **in the merged tree** -- which is exactly
   the thing I claimed had become unreachable.
2. **The delegate's own focus rule, read rather than assumed:**

       private fun isScreenReaderFocusable(node, resources, isInMergingHiddenSubtree) {
           if (node.isHidden || isInMergingHiddenSubtree) return false
           // If the node explicitly merges its descendants, we map it directly to
           // the merging algorithm on the accessibility side.
           if (node.unmergedConfig.isMergingSemanticsOfDescendants) return true
           ...

   An `IconButton` merges its own descendants, so it is its own focus stop **no
   matter what its parent row carries**, and `collectionItemInfo` is not
   consulted anywhere in that function. `setCollectionItemInfo` likewise writes
   only `info.setCollectionItemInfo(...)` on that one node and touches nothing
   about children.

**What DID break it is still true and still the rule.** `evControl`
(= `clearAndSetSemantics`) on that row dropped its whole subtree from the
accessibility tree, which is what hid the button; builds 832 and 833 failed that
same test on exactly it. **Never put `evControl` on a node that contains an
interactive child.** A plain `semantics {}` block adds without clearing, and that
is what the row uses.

**THE REAL MISTAKE, and it is a method mistake rather than a code one.** I had a
device report and a plausible mechanism, and I shipped the mechanism as the
diagnosis without checking the one piece of evidence that could refute it -- the
`accessibility` job for the very build being reported on, which was still running
and which came back green. **When a device report and a CI result disagree, get
the CI result before writing the fix**, and when a report contradicts a test that
exercises the exact same interaction, say so and ask rather than reverting good
work. Reverting cost a correct change and a build.

## evControl MUST NOT WRAP A NODE WITH AN INTERACTIVE CHILD (caught by CI, 2026-09-04)
Build 832's `build` job passed and published the APK; its **`accessibility` job
failed**, on exactly one of sixteen tests:

    configurationRowMenuOpen FAILED
    could not find any node that satisfies:
        ContentDescription = 'More actions for English (eng)'
    However, the unmerged tree contains '1' node that matches.

**That is a real defect, not a test artefact, and the wording of the failure is
its whole diagnosis.** `evControl` is `clearAndSetSemantics`, and clearing a node
drops its **entire subtree** from the accessibility tree -- an empty
`replacedChildren` is precisely what that means. The Configuration row's
`trailingContent` is a real three-dot `IconButton`, so wrapping the row made
**"More actions for &lt;language&gt;" unreachable for a screen reader, and Delete
configuration and Disable language with it**. The node still existed in the
UNMERGED tree, which is why the test could see it there and not in the merged one.

**THE RULE: never put `evControl` on a node that CONTAINS an interactive child.**
On every other control the subtree is a label and an icon, and losing it is the
point. Where the subtree holds something the user must reach, use a plain
`semantics {}` block, which adds without clearing -- that is what the
Configuration row does now, and it is the one row in the app that must not use
`evControl`.

**A child passed `onCheckedChange = null` / `onClick = null` is NOT interactive**,
which is the whole point of the Material row pattern, so `SettingSwitch`'s Switch,
`LanguageCheckRow`'s Checkbox and the mode rows' RadioButton are all safe. The
mode row's "Settings" button is safe for a different reason: it is a **sibling**
of the cleared Row, not inside it. Every `evControl` site was re-audited against
that test and only the Configuration row failed it.

**Two things worth keeping about how this was found.** The `accessibility` job is
the only check in this project that runs the real app, and it is the third time it
has earned its place -- **read its failure before assuming the APK is fine**,
because the `build` job passing means only that the code compiled. And the owner
would not have noticed quickly: the three-dot menu is not on the path they use
every minute, so this would have sat broken.

## THE ROLE COVERAGE TABLE: every control type, and who announces it (2026-09-04)
Owner: *"user jab button per ungali rakhe ya tab per ya radio button ya checkbox
ya switch ya kahin per bhi ungali rakhe ... ya swiping kare ... to use pata
chalna chahie ki yah radio button hai, yah tab hai, yah button hai, yah dropdown
list hai ... jo library mein available hai bas vahi fix karni hai."*

**Nothing here is a role string of ours.** Every name below is written by
androidx's own delegate, from the library's own `Role` enum and its own string
resources. `evControl` supplies no wording at all -- it only clears the merged
children that were stopping the delegate from putting the role on the node the
reader is actually focused on. Explore-by-touch and swipe both land on that same
node, which is why one fix answers both.

| control | role | what the reader is given | who writes it |
|---|---|---|---|
| every button, the FAB, slider - / + | `Role.Button` | `android.widget.Button` | delegate, `Role.toLegacyClassName()` |
| the two tabs | `Role.Tab` | `roleDescription` "Tab" + `isSelected` | delegate, `R.string.tab` |
| mode radios, the three reading groups | `Role.RadioButton` | `android.widget.RadioButton` + "Selected"/"Not selected" | delegate, `R.string.selected` |
| language rows, the My-languages chip | `Role.Checkbox` | `android.widget.CheckBox` + checked state | delegate |
| the nine Advanced switches | `Role.Switch` | `roleDescription` "Switch" + "On"/"Off" | delegate, `R.string.switch_role` / `state_on` / `state_off` |
| every dropdown anchor | `Role.DropdownList` | `android.widget.Spinner` + Expanded/Collapsed | delegate |
| Configuration rows, dropdown menu items | none, by design | `collectionItemInfo` -> "item N of M" | delegate, from CollectionItemInfo |
| Speed / Volume / Pitch | none needed | `android.widget.SeekBar` | Material3 Slider, **ungated** |
| the three-dot and clear-search buttons | `IconButton` | `android.widget.Button` | delegate, gate passes on its own |

**Two rows are deliberately NOT wrapped and must stay that way.** A `Slider` sets
its class name from `ProgressBarRangeInfo` with **no gate**, so it already reaches
every reader, and wrapping it would cost `ValueSlider`'s `setProgress` -- the
thing that makes one screen-reader swipe move exactly 5. An `IconButton`'s
`Icon(contentDescription = null)` adds no semantics modifier at all, so the button
has no semantics children, the gate passes by itself and the class name is already
on the focused node.

**There is no `Role.ListItem` in Compose**, so a list row is named the way the
platform names one: the container publishes `CollectionInfo` (a `LazyColumn` does
this itself) and the row publishes `CollectionItemInfo`. That is the library's own
answer, and it is why the Configuration rows carry no role -- a role there would
make them buttons again.

## THE REAL FIX FOR ROLES IS SHIPPED: evControl (owner, 2026-09-04)
*"Jo asali hal hai vah complete kar hi do."* Done. The shape written up the day
before as "the owner's call" is now the app's only way of describing a control,
and the two things that had been bolted on instead -- `accessibilityClassName`
and a hand-repeated `contentDescription` at every call site -- are gone.

**`Modifier.evControl(name, role, enabled, state, toggle, isSelected, listItem,
action)`** in `ComposeTheme.kt`. It is `clearAndSetSemantics` with the control's
whole accessible identity declared inside it, and that single step closes the
gap the owner has reported twice:

    if (semanticsNode.isFake || semanticsNode.replacedChildren.isEmpty()) {
        if (role == Role.Tab)         info.roleDescription = "Tab"
        else if (role == Role.Switch) info.roleDescription = "Switch"
        else                          info.className = role.toLegacyClassName()
    }

A cleared node has **no** `replacedChildren` -- that is the documented contract
of the property ("node marked as clearAndSetSemantics will not have children",
`SemanticsNode.kt`) -- so the gate PASSES and the role lands on the real,
focused node. `emitFakeNodes` cannot fire either: it is guarded by
`unmergedConfig.isMergingSemanticsOfDescendants`, and a cleared config does not
merge. **One node carries the role, so the "button button" doubling of
2026-09-03 is now structurally impossible**, not merely avoided by discipline.

**ORDER IS LOAD-BEARING, and it is the one way to get this wrong.**
`LayoutNode.calculateSemanticsConfiguration` walks `nodes.tailToHead` and a
clearing node does `config = SemanticsConfiguration()` -- a RESET of everything
collected so far. So the clearing modifier wins only if it is visited LAST,
which means it must be the **head-most** semantics node, i.e. **first in the
chain we write**. Two shapes follow from that and both are in the code:
- passed as a component's `modifier` (`EvButton`, `Tab`, `FilterChip`,
  `ExtendedFloatingActionButton`, `DropdownMenuItem`) it is already head-ward of
  everything the component appends, so `modifier.evControl(...)` is correct;
- chained with one of OUR own semantics modifiers (`toggleable`, `selectable`,
  `menuAnchor`) it must come FIRST: `Modifier.evControl(...).toggleable(...)`.
  Written the other way round the component's own semantics are applied on top
  of the reset and the fake child is back.

**Why it is safe, and this is the part that had to be right.**
`clearAndSetSemantics` touches SEMANTICS ONLY: the component's `clickable` /
`toggleable` pointer input is untouched, so a finger still activates the real
Material control with its ripple and its state. For a screen reader the
activation path is `ACTION_CLICK`, and `action` is what declares it --
`onClick { action(); true }` puts `SemanticsActions.OnClick` in the cleared
config and the delegate turns that into `info.addAction(ACTION_CLICK)`. **The
old bug this file warned about was `onClick(label, action = null)`** -- a label
with no action, which replaced the real one with nothing and once made the
Configuration rows unopenable. `action` is a parameter here, so that shape
cannot be written by accident.

**State stays the library's**, never a string we invent: `toggle` +
`Role.Switch` makes the delegate say "On"/"Off" from its own
`R.string.state_on`/`state_off`; `isSelected` on anything that is not a Tab
makes it say "Selected"/"Not selected"; and a **selected** Tab or RadioButton is
deliberately left un-clickable, because the delegate drops ACTION_CLICK for
exactly those two roles when selected. `enabled = false` adds `disabled()`,
which is what `semanticsNode.enabled()` reads before it will add the click
action at all.

**`EvButton` is now the only button in the app.** One Material3
`Button`/`OutlinedButton`, one place that decides the accessible name, the role,
the disabled state and the leading icon -- which is what the owner asked for
("us type ke buttons laga dene chahie taki har screen reader achhe se read
kare"). Eleven call sites that each repeated `.semantics { contentDescription =
... }` and silenced their own label with `clearAndSetSemantics` are gone.
`outlined = true` is the Material emphasis ladder, so a two-action row states
which action it is for: Apply filled / Cancel outlined, Next filled / Previous
outlined, Test filled / Default outlined.

**THE TAB ROLE IS FIXED TOO, which the class-name approach could never do.**
`Role.Tab` has no legacy class name at all -- the delegate answers it with
`roleDescription` -- so there was nothing for `accessibilityClassName` to carry,
and `android.app.ActionBar$Tab` was tried on device and not recognised. Clearing
the node is what opens the gate, and then the LIBRARY writes its own "Tab" onto
the node in focus. `isSelected` comes with it, so a reader also says which tab
is current.

**What is deliberately NOT wrapped, because the library already puts it on the
focused node:**
- **`IconButton`** -- `Icon(contentDescription = null)` adds no semantics
  modifier at all, so the button has no semantics children, the gate passes by
  itself and `info.className = "android.widget.Button"` is already right;
- **`Slider`** -- `info.className = "android.widget.SeekBar"` is set from
  `ProgressBarRangeInfo` with **no gate**, and `ValueSlider`'s `setProgress` is
  what makes a screen-reader swipe move exactly 5. Wrapping it would cost that.

## The dropdown opens at the language you already chose (owner, 2026-09-04)
*"AutoTTS mein preferred languages ka jo dropdown list hai ... jab dropdown list
open karte hain to jo language select kari hui hai vahan se hi shuru hota hai.
Hamare mein aisa nahin hai, pahle language se hi aa jata hai."*

Correct, and on a 137-language menu it means scrolling past everything to find
out what is set, every single time. `ExposedDropdownMenu` takes a `scrollState`
(checked in the pinned material3 `api/1.4.0-beta01.txt`), so `LabeledDropdown`
holds one and scrolls it to the selected row when the menu opens.

**The offset is MEASURED, not computed.** A language label can wrap to two
lines, so counting a fixed row height would drift further wrong the further down
the list the answer is. `Modifier.onGloballyPositioned` on the selected row
reports where it really is, and `positionInParent()` is taken inside the content
`Column`, so it does not move when the menu scrolls and there is no feedback
loop.

**No delay and no frame-counting**, which matters because the owner has banned
timing constants twice. Layout has not happened when the menu first composes, so
the effect is keyed on the measurement as well as on `expanded`: the position
arrives a frame later, the key changes, and the scroll runs then.

## The screen no longer introduces itself twice (owner, 2026-09-04)
*"Jo bhi activity ham open karte hain ... pahle announce karta hai ... Mode
settings double double announce kyon ho raha hai."* Two separate causes, both
ours, both removed.

**1. `focusOnOpen` was reading the heading a second time.** It gave the first
heading of a stand-alone screen `Modifier.focusRequester().focusable()` and
requested Compose input focus in a `LaunchedEffect`. That works -- the delegate
sends `TYPE_VIEW_FOCUSED` when `SemanticsProperties.Focused` turns true, which
is the event every reader follows -- and **that is exactly the problem**: a
screen reader has already placed its initial focus on the first element of a new
window, which is that same heading. So it was read once by the reader's own
initial focus and again by ours, a frame later.

It was added on 2026-09-03 for a symptom that turned out to be something else
entirely: the heading was drawn UNDERNEATH the status bar, because the app went
edge-to-edge at targetSdk 35 and consumed no insets. That is fixed in
`EasyVoiceTheme` with `windowInsetsPadding(WindowInsets.safeDrawing)`, so there
is nothing left for a focus request to rescue. Removing it also takes the
heading back out of keyboard and Switch Access focus order, where it never
belonged. **Do not put it back without a report that the heading is genuinely
unreachable again, and check the insets first.**

**2. A SECOND window title was being set during startup.**
`ModeSettingsActivity` called `setTitle(spec.second)` in `onCreate` and
`VoiceSetupActivity` called `applyTitle()` there too. The window already has a
title from the manifest, and a screen reader speaks a window's title when the
window appears -- so changing it during startup fired another
window-state-changed event and the screen introduced itself twice, with two
different names. Both entry calls are gone. Nothing is lost: the specific name
is the screen's first heading, "<Mode> settings" and "<language> voices", which
is where the reader lands.

**`VoiceSetupActivity.applyTitle()` STAYS for Previous/Next**, and only there.
On that path the window is not changing, so nothing else would say which
language you have moved to and this is the whole announcement.

**One thing is left and it is the owner's wording call, not a defect I can
settle alone:** on the Languages and About screens the manifest label and the
first heading are the same word ("Languages", "About"), so the window
announcement and the heading still say it twice. Making them differ means
changing either a visible heading or the name the screen shows in the recents
list, and both are wording the owner has chosen before.

## THE POPUP-TITLE OVERRIDE WAS SHIPPED AND REVERTED THE SAME DAY (2026-09-04)
**Do not write it again.** Every Compose `Popup` titles its own Android window
from `androidx.compose.ui`'s `R.string.default_popup_window_title`
(`AndroidPopup.android.kt`, `createLayoutParams`: *"accessibilityTitle is not
exposed as a public API therefore we set popup window title which is used as a
fallback by a11y services"*), and the library's value is the words **"Pop-Up
Window"**. A screen reader speaks a window's title when the window appears, so
opening a dropdown said our "Expanded" and then "Pop-Up Window".

The owner asked for that second announcement to go, and I answered it by
overriding the resource in `app/src/main/res/values/strings.xml` with an **empty**
string. AAPT2 does merge the application's value over the library's, so the
override worked exactly as designed -- **and that is the bug.** An empty title
does not remove the announcement, it removes the NAME, and the reader then falls
back to describing the window itself. The owner heard it immediately:

*"sab panel, uske bad kuchh activity, uske bad kuchh package name ka kuchh aisa
kuchh bolna shuru ho jata hai."*

"Sub panel" is the window type (`TYPE_APPLICATION_SUB_PANEL`) followed by the
activity and the package -- the platform's own debug name for an untitled window.
**A window with no title is worse than a window with a dull one**, which is
precisely why androidx put a string there in the first place.

Reverted. The library's own wording ships, and the owner accepted it in the same
message: *"compose mein to already hota hai na ... bhale vah to bolta hi rahata
hai, to aapko yah extra fix karne ki jarurat hi nahin hai."* `strings.xml` now
carries only `app_name` plus a comment saying not to try this again.

**The lesson, and it is the same one as the `onStop` release and "button
button".** A change that is correct about the mechanism can still be wrong about
the outcome, and the way to tell is to ask what the system does with the state you
are creating -- here, "what does a reader say about a window with no name?" --
rather than only whether the mechanism does what the docs promise. Three of my
regressions this session have that identical shape.

**The standing rule the owner stated with it:** *"Jo library mein available hai
bas vahi fix karni hai."* Do not override a library resource, and do not add a
semantics property the library already supplies, to remove something the library
deliberately says.

## The Configuration language rows are LIST ITEMS now, not buttons (owner, 2026-09-04)
*"language list items ... announced specifically as 'list items', not buttons."*

They were buttons because **I made them buttons the day before**. The row carried
`accessibilityClassName = "android.widget.Button"`, added so that a reader other
than TalkBack would say *something* about the control; it did, and the something
was wrong. A row in a list of languages is a list item, and the only reason it
was a button is that a class name was the tool I had in my hand.

**What names a list row is its place in a collection, not a widget class.** The
`LazyColumn` already publishes its own half -- `LazyLayoutSemanticState` sets
`CollectionInfo(rowCount = totalItemsCount, columnCount = 1)` -- and what was
missing is the per-row half, because **Compose sets `collectionItemInfo` on no
lazy item by itself**. The row now declares
`collectionItemInfo = CollectionItemInfo(index, 1, 0, 1)`, so the platform
reports a list and the row's index in it, and that lands on the **focused** node
rather than depending on a service walking Compose's fake children. The
Languages screen's checkbox rows (`LanguageCheckRow`) were already written this
way, so both language lists in the app now describe themselves identically.

`Modifier.clickable(onClickLabel = ...)` still deliberately leaves `role` null. A
Role here would make Compose emit a fake role child and the row would be called a
button again by the back door.

**`EvRoleClass` is GONE, and with it the last `accessibilityClassName` in the
app.** That row was its only use. `ComposeTheme.kt` keeps the findings as a
comment; the section below is the record and is still accurate except that
nothing sets a class name any more.

**What is still not solved, stated plainly rather than papered over.** A control
that Material gives a Role AND that has a text child -- every `Button`,
`OutlinedButton`, `Tab`, `FilterChip`, `DropdownMenuItem` and our
`toggleable`/`selectable` rows -- still announces its role only through Compose's
fake child node, which TalkBack walks and a reader that inspects only the focused
node does not. Three things were checked again and none of them opens:
- **an `IconButton` already works everywhere**, and the reason is worth keeping:
  `Icon(contentDescription = null)` adds no semantics modifier at all, so the
  button has **no semantics children**, `replacedChildren` is empty, the
  delegate's gate passes and `info.className = "android.widget.Button"` lands on
  the real node. One source, every reader.
- **a text label always creates a semantics node**, `clearAndSetSemantics {}`
  included, so a labelled button can never pass that gate. Proven on the owner's
  own device rather than argued: adding a class name beside the fake node is what
  produced "button button".
- **`Role.Tab` sets `roleDescription` and no class name at all**, so a tab has
  nothing to reach a non-TalkBack reader with, and there is no `roleDescription`
  semantics API to set by hand (`SemanticsPropertiesAndroid` has exactly three
  members in the pinned api file).

**The one shape that would fix it is written down and NOT shipped.** A `Box`
around the control carrying `clearAndSetSemantics { contentDescription; role;
onClick { ... } }` empties `replacedChildren`, so the role lands on the focused
node once -- and the config being reset is the Box's own, so the objection
recorded below (a clearing modifier passed to a component wipes the component's
semantics) does not apply. It also re-declares the click action for **every
button in the app**, cannot be tested in this container, and if it is wrong a
blind user cannot press anything. That is the owner's call, not a change to slip
in -- and it is the third time this session that an untested change on a path the
owner uses every second has been the thing that broke.

## The ROLE and the non-TalkBack reader: what works, what cannot (2026-09-03)
Owner: *"TalkBack mein to button aur tab bol raha hai, but aur screen reader mein
vah button aur tab bol hi nahin raha ... sirf bolta hai jo likha hai."* The NAME
arrives, the ROLE does not. **The first fix for this was wrong and the owner
caught it the same day** -- *"button button do baar TalkBack announce kar raha
hai, drop down bhi do baar"*. This section is the corrected record.

### Why the role does not reach the focused node
The delegate applies the role only under

    if (semanticsNode.isFake || semanticsNode.replacedChildren.isEmpty()) {
        if (role == Role.Tab)         info.roleDescription = "Tab"
        else if (role == Role.Switch) info.roleDescription = "Switch"
        else info.className = role.toLegacyClassName()
    }

Every interactive control here is a merging node WITH children and the delegate
walks the UNMERGED tree, so `replacedChildren` is never empty. The role goes to a
**fake child node** (`SemanticsNode.emitFakeNodes`), and that fake node is handed
to the service as **its own virtual node** -- `SemanticsOwner`'s
`addFakeNode(...)` writes it straight into the map the delegate serves. TalkBack
walks those children; a reader that inspects only the focused node does not.

### The fix that was WRONG: className on a node that already has a Role
`accessibilityClassName` is androidx's one ungated hook and it DOES reach the
focused node -- confirmed on device, the owner's second reader started announcing
buttons and the dropdown. **But on a node that also has a Role it puts the role in
TWO places**, the real node and the fake child, and TalkBack read both. That is
"button button", and the dropdown twice. My regression, from the commit before.

### THE RULE
- **A node WITH a Role already announces it, through the fake child. Do NOT add
  `accessibilityClassName` there -- it will double.**
- **A node WITHOUT a Role emits no fake child**, so `accessibilityClassName` is
  the single source: safe, and the only way the role reaches the second reader.

Today that is **exactly one control**: the Configuration list row, whose
`Modifier.clickable(onClickLabel = ...)` leaves `role` null. `EvRoleClass` has one
entry and one use for that reason. Everything else -- Button, IconButton, Tab,
FilterChip, FAB, DropdownMenuItem, and our own `toggleable`/`selectable` rows --
carries a Role and must not get a class name.

### What CANNOT be done today, checked rather than assumed
- **There is no `roleDescription` semantics API.** In the version the BOM pins,
  `SemanticsPropertiesAndroid` has exactly three members -- `AccessibilityClassName`,
  `CredentialRequest` (`@RequiresApi(34)`) and `TestTagsAsResourceId`
  (`compose/ui/ui/api/1.12.0-beta01.txt`). So a **TAB**, which Compose announces
  with `roleDescription = "Tab"` and no class name at all, has **no supported way
  to reach the focused node**. `android.app.ActionBar$Tab` was tried and the
  owner's second reader does not recognise it -- it is not one of the classes a
  generic reader maps. **The tab role on a non-TalkBack reader is an open gap in
  Compose, not something this app can close.**
- **The fake child cannot be suppressed.** `emitFakeNodes` fires whenever the node
  has a Role, merges descendants and has children, and Compose has no API to unset
  a Role a Material component already set. Overwriting it with an inert Role would
  work mechanically and is a hack -- it also breaks `isSelected` for Tab and the
  localised "on"/"off" the delegate derives from `Role.Switch`.
- **`clearAndSetSemantics` is not the way in.** It really does make
  `replacedChildren` empty and open the gate, but
  `LayoutNode.calculateSemanticsConfiguration` walks `tailToHead` and a clearing
  node does `config = SemanticsConfiguration()` -- a RESET. Our modifier is at the
  head and applied last, so it would wipe the component's own `onClick`, `role`
  and disabled state. That is the bug that once made the Configuration rows
  unopenable.
- **The Slider needed nothing** and is the proof the model is right:
  `info.className = "android.widget.SeekBar"` is set from `ProgressBarRangeInfo` +
  `SetProgress` with **no gate**, so it already reaches every reader.

**If this is ever to be solved properly, the shape is: build the control from
`Surface(onClick = ...)`, which sets NO Role (checked -- zero `Role.` in
Material3's `Surface.kt`), and give it `accessibilityClassName` as the single
source.** That is a real option and it rewrites every button in the app, so it is
the owner's call, not a change to make quietly.

## The dropdown is Material's own component now (owner request, 2026-09-03)
*"aapne dropdown list wala apne jaanbujhkar nahin liya hai, usko le lijiye ...
kyunki double-double baar TalkBack expand-collapse do baar announce kar raha hai
... properly library ke through hi karvaiye ... apne haath se kuchh bhi nahin."*

**The double announcement was mine, from the previous commit.** The
`expand {}` / `collapse {}` actions added that morning sat on top of the existing
`stateDescription = "Expanded"/"Collapsed"`, so TalkBack read the state and then
offered the action for it. Both are gone with the migration.

`LabeledDropdown` is `ExposedDropdownMenuBox` + `Modifier.menuAnchor(
ExposedDropdownMenuAnchorType.PrimaryNotEditable, enabled)` +
`ExposedDropdownMenu`, under `@OptIn(ExperimentalMaterial3Api::class)`.

**THAT OptIn IS REQUIRED, AND LEAVING IT OUT BROKE BUILD 827.** The first version
of this section claimed "neither is `@ExperimentalMaterial3Api` any more", because
androidx-main really has dropped the annotation from all three. **That was the
wrong file to read**, and it is the trap this document already records for
`TabRow`: the BOM pins **material3 1.4.0**, and `api/1.4.0-beta01.txt` says

    @ExperimentalMaterial3Api public abstract sealed class ExposedDropdownMenuBoxScope
    @ExperimentalMaterial3Api @Composable public static void ExposedDropdownMenuBox(...)

so `ExposedDropdownMenuBox`, and `menuAnchor` and `ExposedDropdownMenu` through
that scope, all still carry it. `ExperimentalMaterial3Api` is
`RequiresOptIn.Level.ERROR`, so the compile fails outright rather than warning --
three `e:` lines and `compileReleaseKotlin FAILED`, in both the build and the
accessibility job. (`ExposedDropdownMenuAnchorType` is NOT annotated; it is a
plain value class.) **ALWAYS check the api/*.txt of the version the BOM pins,
never androidx-main.**

What the library owns, instead of this file: `role = Role.DropdownList` and the
accessibility click action, opening on touch in the Initial pointer pass,
Enter/space/arrow keys, `BackHandler(enabled = expanded)`, focus,
`exposedDropdownSize`, and a `scrollState` on the menu.

**`onClick = { }` on the anchor is deliberate.** `Modifier.expandable` consumes
the gesture in the Initial pass and toggles the menu itself, so a real `onClick`
would toggle a second time and the menu would open and shut in one tap.

**Two semantics stay, and they are the two the library does NOT set for this
anchor type** -- checked in `ExposedDropdownMenu.kt`, where `Modifier.expandable`
applies `stateDescription` and `contentDescription` only on the
`SecondaryEditable` branch: `contentDescription`, because this node merges its
children and so carries no name of its own, and `stateDescription`, so
expanded/collapsed is still spoken. Dropping those would be a regression, not
purity.

## The two headings on Mode settings are gone (owner request, 2026-09-03)
*"Preferred languages / Numbers, punctuation and emojis -- yah dono heading ko
hata do."* Both were added on 2026-08-27 at the owner's request and both are now
removed at the owner's request; the earlier entry in this file argues for them
and is superseded. The three reading groups keep their own headings
(`LabeledRadioGroup`'s `title`), which is what made the filled bar above them a
second heading level for the same content, and the two preferred-language
dropdowns are already named in full so the bar only repeated them.

## The androidx / Compose library sweep (owner request, 2026-09-03)
*"Jetpack compose aur Android X ki library jahan use ho sakti hai vahan per usko
use karo ... jahan se aapne jo chijen hath se likhi hui hai aur yah library se ho
sakti hai to usko research karke properly fully library integration karo ...
Android accessibility ke liye bhi properly Androidx library chhan maro."*

Every androidx API below was read from androidx's own source or `api/current.txt`
before it was used, and the two things that were NOT adopted were measured
against the same sources. Both halves are recorded, because "we looked and the
library adds nothing here" is an answer that has to survive being asked again.

### What moved to the library

| was hand-written | now | why it is better, not just shorter |
|---|---|---|
| `Bitmap.createBitmap` + `Canvas` + `setBounds` + `draw`, for the app-bar icon | **`Drawable.toBitmap()`** (core-ktx) | it RESTORES the drawable's bounds afterwards, and returns a `BitmapDrawable`'s own bitmap when the size already matches -- which is the API 24-25 launcher icon, where ours allocated and redrew for nothing |
| two hand-built `ACTION_SEND` intents + `createChooser` (Export, Share logs) | **`ShareCompat.IntentBuilder`** | it is what builds the `ClipData` the URI grant is really derived from (`migrateExtraStreamToClipData`: `setClipData`, then `addFlags(FLAG_GRANT_READ_URI_PERMISSION)`) |
| `getSystemService(POWER_SERVICE) as PowerManager` | **`ContextCompat.getSystemService(ctx, PowerManager::class.java)`** | typed, so a device that answers null is a null rather than a `ClassCastException` |
| `checkSelfPermission(POST_NOTIFICATIONS)` | **`ContextCompat.checkSelfPermission`** | the library form; the `SDK_INT >= 33` guard beside it stays, doing a different job |
| `if (SDK_INT >= 28) longVersionCode else versionCode` on the About screen | **`PackageInfoCompat.getLongVersionCode`** | identical body, with the API-28 call isolated in a nested class |
| `Uri.parse(...)` x3 | **`String.toUri()`** (core-ktx) | |
| `context.getString(R.string.app_name)` inside a composable | **`stringResource(...)`** | the composable-correct read |
| `animationsEnabled(context)` reading `Settings.Global.ANIMATOR_DURATION_SCALE` | **`MotionDurationScale` from the composition's coroutine context** | see below -- this one is a behaviour improvement |
| `SWIPE_THRESHOLD_PX = 150f` | **`48.dp` + `LocalDensity`** | see below -- this one was a real bug |
| the Languages search field had no leading icon | **Material `search` glyph**, fetched verbatim from `google/material-design-icons` | the one place in the app where an icon is load-bearing rather than decoration |
| the dropdown button advertised no expandable action | **`expand {}` / `collapse {}`** semantics | |

**The animation-scale read is the one that actually changes behaviour.**
`WindowRecomposer.android.kt` already reads exactly the setting we were reading
by hand -- and unlike a one-shot read it keeps WATCHING it:
`Settings.Global.getUriFor(ANIMATOR_DURATION_SCALE)` plus a `ContentObserver`,
collected into `MotionDurationScaleImpl._scaleFactor`, which is a
`mutableFloatStateOf`. That `MotionDurationScale` goes into the Recomposer's own
context (`Recomposer(contextWithClockAndMotionScale)`), which is what
`rememberCoroutineScope()` hands back, so reading it in composition SUBSCRIBES:
turn "Remove animations" on while the scan screen is open and the spinner goes at
once. The try/catch around it is the documented contract, not caution -- the impl
throws `error("MotionDurationScale scale factor requested before recomposer loop
start")` if asked too early.
**Hiding the spinner is still deliberately more than the library does**, and that
was checked rather than assumed: `InfiniteTransition` handles a scale of 0 by
suspending (`if (durationScale == 0f)`) and waiting for it to come back, so
`CircularProgressIndicator` would FREEZE rather than spin. A frozen ring says
nothing to anyone, and the headline plus the polite live region carry the whole
message. Do not "restore" the spinner on the grounds that Compose handles it.

**The swipe threshold was a genuine device-dependent bug.** `Modifier.draggable`
reports RAW PIXELS, and `150f` is a different physical distance on every phone:
about 50dp on xhdpi, **100dp on hdpi**, 37dp on xxhdpi. The same flick changed the
tab on one device and not on another, and the cheapest screens needed the longest
swipe. It is `48.dp` now -- Material's own minimum touch target, comfortably past
the ~8dp slop `draggable` has already absorbed -- converted with `LocalDensity` at
the point of use. **Never write a raw-pixel distance constant again; state it in
dp and convert.**

### What was researched and deliberately NOT adopted

**1. `androidx.compose.material:material-icons-core` / `-extended`. Keep the
vector drawables.** The 22 icons in `res/drawable/` are Google's own paths, copied
verbatim from `google/material-design-icons`, and eleven of them have an
`Icons.Filled` counterpart. Adopting them would still be a step backwards:
material3 does **not** depend on the icons artifact in production -- its
`build.gradle` names `androidx.compose.material:material-icons-core:1.7.5` only
under `androidDeviceTest`, while every real dependency is 1.12.0 or
`project(":...")` -- so it is a NEW dependency, not one already on the classpath,
and it is generated Kotlin `ImageVector` builders rather than XML. The one thing
it would give free, RTL mirroring on the two arrows, our XML already declares with
`android:autoMirrored="true"`. Nothing is gained and a dependency is added.
(`Icons.kt` and the module's `api/current.txt` are no longer at any path under
`compose/material/` in `androidx-main`, so the icon list could not be read at the
source; the material3 build file above is what the decision rests on.)

**2. `ExposedDropdownMenuBox` + `Modifier.menuAnchor`. Keep `LabeledDropdown`.**
This looks like the library component for our dropdown and it is not, and the
source says so plainly. For a `PrimaryNotEditable` anchor, `Modifier.expandable`
sets only `role = Role.DropdownList` and an `onClick`; the `stateDescription =
expandedDescription / collapsedDescription` pair is applied **only** to
`SecondaryEditable`. So migrating would DELETE the expanded/collapsed state our
button announces today. Its `pointerInput` in the Initial pass also fights a
`Button`'s own `clickable`, and the box is built around a text field we do not
have. What was taken from that source instead is the pair of semantics actions
below.

**3. `Modifier.semantics { expand/collapse }` -- taken, though the library
component does not use it.** The API is androidx's, and the delegate turns it into
`AccessibilityNodeInfoCompat.ACTION_EXPAND` / `ACTION_COLLAPSE`
(`AndroidComposeViewAccessibilityDelegateCompat` lines 1117-1125 and 1772-1777).
A tap already opens the menu, so this changes nothing for a TalkBack double-tap;
what it adds is a NAMED action, so Voice Access can be told "expand" and Switch
Access and TalkBack's Actions menu list it. Only the action that can run is
offered, and neither is offered while the control is disabled -- Material3's own
`menuAnchor(enabled = false)` skips its whole expandable modifier for the same
reason.

**4. The service's own `versionCode()` keeps its inline SDK branch.** `About` is a
screen with no AutoTTS counterpart, so the library form is free there; the
service's `onCreate` version log is AutoTTS-mirrored and rule 5 governs it. Do not
"finish the job" by changing the service one too.

**5. Storage, detection, the logger and `IsoCodes` were not touched at all.**
`SharedPrefsManager`'s `commit()`, `LangStore`, `EasyVoiceLogger` and the ISO
tables are proven-equal AutoTTS ports; DataStore and `LocaleListCompat` are the
androidx answers and both would break a proof. Out of scope by rule 5, not by
oversight.

**New local-check noise, all of it the blocked-Google-Maven cascade.**
`kotlin-typecheck.sh` now also reports `unresolved reference` for `toUri`,
`ContextCompat`, `ShareCompat`, `PackageInfoCompat`, `MotionDurationScale`,
`rememberCoroutineScope`, `scaleFactor`, `LocalDensity`, `stringResource`,
`expand` and `collapse` -- every one an androidx symbol behind `dl.google.com`.
One is a cascade rather than a symbol: `swipeThresholdPx` is derived from
`LocalDensity`, so it has an error type and kotlinc reports
`'operator' modifier is required on 'fun String.compareTo(...)'` for the two
comparisons that use it. **Do not chase these.** The counter that matters,
"our-own-name unresolved refs", stayed at 13.

## The two audio switches, traced through AOSP (owner request, 2026-09-02)
*"accessibility stream … aur ek audio attributes … dono properly research karke
complete karo … modern phone ke hisab se."* Traced end to end through AOSP rather
than reasoned about, and it found a switch that had never worked.

**How audio attributes actually reach the speaking engine.** Four hops, each read
from source:
1. The screen reader calls `TextToSpeech.setAudioAttributes()`, which puts an
   `AudioAttributes` parcelable into ITS params as `KEY_PARAM_AUDIO_ATTRIBUTES`
   (`TextToSpeech.java:1522`).
2. That bundle arrives here as `request.params`, and `onSynthesizeText` forwards a
   copy of it to the downstream engine's `speak()`.
3. `TextToSpeech.getParams()` merges it with the downstream client's own params:
   `Bundle bundle = new Bundle(mParams); bundle.putAll(params);`
4. The downstream `TextToSpeechService.AudioOutputParams.createFromParamsBundle`
   reads `KEY_PARAM_AUDIO_ATTRIBUTES`, or -- only if it is absent -- builds
   attributes from `KEY_PARAM_STREAM` defaulting to `Engine.DEFAULT_STREAM`
   (`STREAM_MUSIC`) with `CONTENT_TYPE_SPEECH`.

**THE BUG, at step 3.** `mParams` is the BASE and the forwarded bundle
**overwrites** it. `setAudioAttributes` writes into `mParams`. So
**"Force to use audio accessibility stream" was defeated by the caller's own
attributes** -- and a screen reader sets them, so that is the normal case. The
switch set `USAGE_ASSISTANCE_ACCESSIBILITY`, TalkBack's attributes landed on top,
and the downstream engine never saw ours. It was silently a no-op for anyone whose
client supplies attributes, which is why turning it on appeared to change nothing.

**The fix** is one condition: forcing the accessibility stream now also clears
`audioAttributes` / `streamType` out of the forwarded bundle, which is exactly
what the strip switch already did. The two share the line for opposite reasons --
**strip** so the engine falls back to `STREAM_MUSIC` + `CONTENT_TYPE_SPEECH`,
**force** so our `USAGE_ASSISTANCE_ACCESSIBILITY` survives the merge.

**Verified, so do not re-check:** the magic numbers are right --
`AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY = 11` (line 186) and
`CONTENT_TYPE_SPEECH = 1` (line 92) in AOSP. They are numbers only because the
API-15 check jar has no `AudioAttributes` class at all, so the named constants
cannot be resolved locally; the values are correct and `minSdk` is 24.

**Considered and NOT added:** `setSpatializationBehavior(SPATIALIZATION_BEHAVIOR_NEVER)`
(API 32). Spatialization defaults to `AUTO`, and the spatializer will not process
a 16 kHz mono speech stream anyway, so it would be a speculative attribute on a
path that cannot be tested here. Do not add it without a device showing a problem.

### The switch was re-read on 2026-09-03 and it was still broken in TWO more places
Owner: *"jo uses accessibility services use karta hai na TTS mein ... uses 11 ...
uske bare mein bhi ek bar padh kar sahi karo ... ho sakta hai hamare mein kuchh
galat ho."* They were right twice. AOSP was read again rather than recalled --
`TextToSpeech.java` 1522 (`setAudioAttributes`) and 2024 (`getParams`), and
`TextToSpeechService.java` 738 (`AudioOutputParams.createFromParamsBundle`). The
merge fix above is confirmed correct; both new defects are the same root cause,
which the merge write-up never states: **`mParams` is STICKY, and
`wrapper.audioAttrSet` describes a `TextToSpeech` OBJECT, not a setting.**

**1. A restore left the flag lying.** `RestoreInitListener` replaces `tts` with a
brand new `TextToSpeech`, and attributes live in that object's `mParams`, so the
old client's are gone -- but AutoTTS never clears `k0.h` (noexc:2130 only ever
sets it true, like :2052 and :2438), and neither did we. If the force switch was
OFF at the moment of a restore, turning it back ON afterwards did **nothing for
the life of the process**: the speak path's `!wrapper.audioAttrSet` guard skipped
the install, the forwarded bundle had its own attributes removed by the very same
switch, and the engine fell through to `STREAM_MUSIC`. `wrapper.audioAttrSet =
false` now runs before the status check in the restore listener, so it always
describes the client actually in `tts`. (`initAllEngines` is clean -- it
`clear()`s the pool and builds fresh wrappers, so that path always started false.)

**2. Turning the switch OFF could not undo it.** There is no way to take
attributes back out of a client: `setAudioAttributes(null)` answers `ERROR` and
leaves `mParams` untouched, and `mParams` lives as long as the `TextToSpeech`
object. So an engine ever spoken to with force ON keeps
`USAGE_ASSISTANCE_ACCESSIBILITY` in `mParams`, and `getParams()` hands it
downstream whenever the merged bundle carries none of its own -- either because
the **strip** switch just removed the caller's, or because the caller never set
any. The user switches it off and still hears accessibility routing.

Overwriting the key is the only way to beat `mParams` in that merge, so the speak
path now puts back **exactly what AOSP would have built had the key been absent**:
`setLegacyStreamType(KEY_PARAM_STREAM, default Engine.DEFAULT_STREAM =
STREAM_MUSIC = 3).setContentType(CONTENT_TYPE_SPEECH = 1)`, which is
`createFromParamsBundle`'s own fallback, transcribed from lines 746-755. Guarded
by `!isForceAccessibility && wrapper.audioAttrSet && !params.containsKey(...)`,
so it is inert unless that wrapper really is carrying our attributes and nothing
else is going to overwrite them anyway.

Both are **DELIBERATE DEPARTURES** on the same footing as the merge fix: AutoTTS
carries both defects. Verified in the same read and NOT changed: `requestAudioFocus`
is `l0()` byte for byte (`AUDIOFOCUS_GAIN` = 1, usage 11, content type 1, one
request in `onCreate`, abandoned in `onDestroy`), and `k0.f`/`k0.g` (`localeSet` /
`listenerSet`) are left un-cleared on restore in both apps -- they gate logging and
re-entry, not audio routing.

## The last two clocks are gone -- what the research actually said (2026-09-02)
The owner rejected every timing constant: *"koi timing wala system mat rakho yaar,
yah to ek latency ka karan ban jata hai."* Both remaining ones were researched
against AOSP; **one had to go and one had to stay**, and the difference matters.

### The 3-second restore rate limit: REMOVED
`k0.h()`'s `elapsed > 3000ms` is a rate limit on **recovery**, and it was the one
place in the file where a delay was genuinely felt: an engine that dies within
three seconds of being restored is refused, and **nothing schedules a retry** --
it simply stays dead until some later failure happens to trigger another attempt.

What it guarded is already guarded without a clock. `restoringIndex != -1` rejects
a second restore while one is in flight, and that flag is cleared by
`RestoreInitListener`, which **always** runs: every failure path in AOSP's
`TextToSpeech.initTts` ends in `dispatchOnInit(ERROR)` (the requested engine is not
installed, the bind fails, no engine can be reached), so the listener cannot be
skipped. A restore therefore costs a bind plus an init before another can begin,
and the loop can never be tight. The `k < 10` cap stays as the runaway guard, and
`onStart` zeroes the streak -- an event, not an interval.

### The keep-alive `wait(100)`: KEPT, and here is why it must be
It looks like the same kind of constant and it is not. `k0`/`t0` feeds 32 bytes of
silence per round, and the AOSP call it feeds **already blocks by itself**:

    // Might block on mItem.this, if there are too many buffers waiting
    // to be consumed.
    item.put(bufferCopy);            // PlaybackSynthesisCallback.audioAvailable

and `SynthesisPlaybackQueueItem.put` waits on `mNotFull` whenever more than
**`MAX_UNCONSUMED_AUDIO_MS = 500`** of audio is unconsumed, waking on stop as well.
So the backpressure is real -- but it only bites once 500 ms is buffered. **32
bytes at 16 kHz 16-bit mono is 1 ms of audio.** Removing the `wait(100)` would not
make the loop event-paced; it would make it spin about **a thousand times a second**
to keep half a second of silence queued, burning CPU and battery for nothing. With
the wait it pokes ten times a second and never fills the queue at all.

**And it adds no latency**, which is the actual question: the loop is inside
`synchronized(syncLock)`, and every stop path does
`synchronized(syncLock) { isStopped = true; syncLock.notifyAll() }`, so it is woken
immediately rather than after the remainder of the 100 ms. It also runs **only when
keep-alive is switched on**, which is off by default, and never on the speaking
path. Leaving AutoTTS's own pacing alone here is the correct answer; replacing it
would be the change that costs performance.

## Accessibility swept again against the CURRENT APIs (owner request, 2026-09-02)
*"accessibility attributes … usko bhi sahi karna hai sab jagah se properly … jo
latest devices aur latest technology hai uske hisab se research karke."* Done by
reading the current sources, not from memory, and it found two real gaps rather
than a list of things to admire.

**What was actually checked, and where the list came from.** Android 15 and 16's
behaviour-changes pages carry exactly one accessibility item between them -- the
`announceForAccessibility` deprecation, which this app closed on 2026-08-13 -- so
the platform side is current. For Compose the authority is androidx's own
`SemanticsProperties.kt`, fetched rather than recalled: **101 semantics keys and
83 `SemanticsPropertyReceiver` setters**. Every one was compared against what the
app uses (`contentDescription`, `stateDescription`, `heading`, `paneTitle`,
`liveRegion`, `collectionInfo`, `collectionItemInfo`, `selectableGroup`, `role`,
`selected`, `toggleableState`, `clearAndSetSemantics`, `onClickLabel`,
`hideFromAccessibility`). The rest are either set for us by the Material
component (`disabled`, `dialog`, `popup`, `isEditable`, `progressBarRangeInfo`),
belong to text input we do not have (`imeAction`, `insertTextAtCursor`,
`textSubstitution`, `maxTextLength`), or are `isTraversalGroup` /
`traversalIndex`, which are deliberately unused -- see below.

**Gap 1: `MainScreen` had no accessibility test.** Six of the seven screens were
covered by `AccessibilityChecksTest`; the one that was not is the app's front
door -- the startup scan, the app bar, the tab strip and the selected page. It is
covered now in **both** states, which share no views at all: `mainScreenScanning`
and `mainScreenSettled`. `appIcon` is passed as null on purpose -- the real one
comes from `PackageManager` and its `Image` carries
`contentDescription = null` because the name is written beside it, so null
exercises the same branch without needing a bitmap. That job runs Google's
Accessibility Test Framework on a real emulator and **fails the build**, so this
is the part that keeps working without anyone re-reading the screen.

**Gap 2: the last `RedundantDescriptionCheck` warning is closed.** The Languages
filter chip said **"Show selected"** while a `FilterChip` also publishes
`selected`, so TalkBack announced the state twice. It had been carried as an
accepted warning because WCAG 2.5.3 Label in Name forbids fixing it by editing
the accessible name alone -- the visible text has to change with it. Both changed
together to **"My languages"**, which also says what the filter leaves on screen
where "Show selected" never did. **The `grep -v "Show selected"` carve-out is out
of `tools/check/invariants.sh`**, negative-tested both ways, so the rule now has
no exception and a future regression cannot slip through it.

**Verified clean in the same sweep, so do NOT re-audit:** every
`clickable`/`toggleable`/`selectable`/`IconButton` in the app has an accessible
name within its own block; no two accessible names in one file collide
(`DuplicateSpeakableTextCheck`); no name contains a role word or a state word any
more; disabled controls really are disabled rather than only greyed --
`SettingSwitch` passes `enabled` to `toggleable` and `LabeledDropdown` passes it
to the `OutlinedButton`, which is what puts the `Disabled` semantics on the node.

**Deliberately NOT done, and it needs the owner's decision.** The tab strip is in
`Scaffold`'s `bottomBar`, so it is the LAST thing in reading order and a user
must swipe past a whole page -- up to 137 language rows -- to reach it.
`isTraversalGroup` + `traversalIndex` could move it to the front. That changes how
the owner traverses the app every day, and both `LazyColumn`s publish
`collectionInfo`, so container navigation already offers a way out of a long list.
Ask before changing it.

## Three owner overrides on 2026-09-02, all DELIBERATE DEPARTURES from AutoTTS
Asked for directly. Do not "restore" any of them to AutoTTS's behaviour.

### 1. "Disable advanced language detection" now arrives OFF
Owner: *"already by default off hona chahie, hamare mein on rahata hai."*
AutoTTS ships it **ON** -- `c3/n.java:636` is
`getBoolean("disable_advanced_detection", true)` -- so this is an override, not a
parity bug being corrected.

**What the flag gates, read from the native window detector rather than the name.**
With it ON, `detectLanguageFull` takes the detector's first reliable answer and
stops: no check that the language is one the user enabled, and no script-family
fallback. With it OFF, the answer must be in the enabled set, and if it is not,
`a.e(cp, n.f)` resolves the window by its script instead. **ON is the cruder
path** and can route a span to a language the user never ticked.

**Changing the default alone does nothing on an existing install**, and that is
the part worth remembering: `persistAll` writes this key on every `onPause`, so
any device that has opened the app already has `true` stored and never consults a
default again. Hence `LangStore.applyAdvancedDetectionDefault`, a one-time
migration behind its own marker key
(`disable_advanced_detection_default_off_applied`). It flips the stored value
once and never touches it again, so the owner can still switch it back on and it
stays on. It is called from **both** load paths -- `LangStore.loadFlags` and the
service's `loadAllSettings`, which reads through `SharedPrefsManager` and does not
go through `loadFlags` -- and the marker makes the second call a no-op.

### 2. Engine death unblocks the wait -- BY EVENT, never by a clock
Owner: *"kabhi kabhar beech mein vah band ho jata hai … vah stop na ho jaye."*

`onSynthesizeText` ends by parking **the screen reader's synthesis thread** on
`syncLock` until the utterance listener sets `isStopped` or `isFlushed`.
`AutoTtsService:2165` is a bare `while (!p.get() && !q.get()) o.wait();` and ours
was the same. If a target engine accepts a `speak()` and then never calls back,
that thread parks forever -- the screen reader has one synthesis thread, so from
that moment the whole device stops speaking and only killing the engine brings it
back.

**THERE IS NO TIMEOUT, AND THERE MUST NEVER BE ONE.** A first attempt used a
10-second quiet watchdog and the owner rejected it outright, correctly:
*"koi timeout kuchh nahin rakhna hai … koi second nahin, koi millisecond bhi
nahin … yah to jugaad kar diya."* A clock cannot tell "this engine is dead" from
"this paragraph is long", so any number is a guess that either cuts off real
speech or leaves the hang in place. **If a future session is tempted to add a
timeout here, that is the wrong shape; read the next paragraph instead.**

**Why an event is sufficient -- read from AOSP, not assumed:**
- `TextToSpeechService` dispatches `onDone`, `onError` or `onStop` for **every**
  speech item it processes, and `dispatchOnError(ERROR_SERVICE)` even for items it
  refuses. A live engine always calls back, so silence is never "still working".
- The one path with no callback is the engine's **process going away**.
  `TextToSpeech.Connection.onServiceDisconnected` merely sets `mService = null`
  and tells the app nothing -- its `dispatchOnInit(ERROR)` fires only when a
  connect was still in flight -- which is exactly why this hung.
- But **we hold our own binding to every engine already**: `bindEngineKeepAlive`
  is called for each one as the pool is built, not only in keep-alive mode. Android
  calls `onServiceDisconnected` / `onBindingDied` on it the moment that process
  dies. The signal was already arriving; nothing was listening.

So `speakingPkg` names the engine currently holding the utterance, set at the
`speak()` site, and `onEngineProcessGone(pkg)` -- called from both connection
callbacks -- ends the wait only when the dead engine is that one. It costs a field
write and a string compare, adds **no latency of any kind**, and fires sooner than
any timeout could have.

### 3. The restore streak is ended by an EVENT too
`k0.h()` is `k == 0 || (elapsed > 3000ms && k < 10)` and `k0.i()` only ever
increments `k`; **nothing in AutoTTS resets it.** After ten restores an engine is
unrecoverable for the life of the process -- and this service is `START_STICKY`
and can run for days. It dies an eleventh time and is never brought back.

The first attempt reset the counter after a minute of health. That is the same
jugaad in a smaller costume, so it is gone. **`onStart` zeroes
`wrapper.restoreCount`** instead: the engine actually spoke, which is what ends a
failure streak. How long ago it last failed says nothing on its own. AutoTTS's cap
and its 3-second rate limit are untouched.

**The only two time values left in the service are AutoTTS's own** -- that 3000 ms
rate limit, and the `wait(100)` inside the keep-alive loop (`k0`/`t0`), which runs
only when keep-alive is switched on. There is no constant of ours anywhere on the
speaking path.

**None of the owner's logs contains any of these three failures** -- zero
`restoreTts`, zero `Engine process died`, zero `onDestroy` across all seven logs
sent so far. They were found by reading the wait and the restore guard, not from a
log, which is why the watchdog is written to be impossible to trigger during
healthy speech rather than tuned against a trace.

## The verify harnesses could pass on a STALE binary (found and fixed 2026-09-02)
`tools/verify/cld3span/run.sh` and `tools/verify/latency/run.sh` compile through a
`compile()` helper that ends in `echo "$obj"`, so the function returned **0 however
g++ fared**, and the link then picked up the object file from the last good build.
A broken core printed a wall of compile errors and the harness still reported every
case passing. It cost a full debugging cycle on the day it was found: the CLD3 fix
looked like it had no effect. Both scripts now `rm -f` the object first and `exit 1`
on a compile failure, negative-tested by appending a syntax error to the core and
confirming the run goes red. **Any new harness must do the same.**

## The launcher icon is the owner's artwork (2026-09-02)
Supplied as a square JPG with a white margin around a rounded-square badge.
`tools/icon/make_icons.py` regenerates the whole set from `tools/icon/source.jpg`; three
decisions are baked into it rather than done by hand:

1. **The white margin is cropped** -- it is part of the picture, not the icon.
2. **The badge is INSET to 68%, not full bleed.** An adaptive icon is 108dp and the smallest
   real launcher mask shows only the centre 72dp. This artwork's side bubbles ("Hello",
   "नमस्ते") and their sound-wave arcs sit close to the badge edge, so full bleed would cut
   them off on any circular launcher.
3. **The background is a bilinear gradient sampled from inside the badge's own rounded
   corners**, so the inset badge does not float on a colour that is not in the art.

Layout afterwards: `drawable-nodpi/ic_launcher_art_{bg,fg}.png` feed
`mipmap-anydpi-v26/ic_launcher{,_round}.xml`; `mipmap-{m,h,xh,xxh,xxx}dpi/ic_launcher{,_round}.png`
serve API 24-25, which cannot parse `<adaptive-icon>`, and are FULL BLEED because legacy icons
are not masked. The old `drawable/ic_launcher_{background,foreground}.xml` and the two
`mipmap-anydpi/` vectors are gone. **`drawable/ic_launcher_monochrome.xml` is KEPT** -- it is
the themed-icon silhouette (Android 13+), a speech bubble, which still suits the app; a
bitmap monochrome would be worse.

**`xmlcheck.py` had to be widened for this, and it was a real gap.** It read only
`res/drawable/`, so `@drawable/ic_launcher_art_bg` in `res/drawable-nodpi/` was reported
MISSING when it was there. A drawable resolves across every `drawable*/` and `mipmap*/`
folder and any extension. Negative-tested both ways: it still reports a genuinely absent
drawable, and passes the real one.

## The app-opening animation is the launcher icon, and it holds nothing up (2026-09-02)
Asked for with the artwork: *"include the proper app opening animation using this
icon"*. `androidx.core:core-splashscreen` + one theme, `Theme.EasyVoice.Splash` in
`values/styles.xml`, named by **MainActivity only** — the sub-screens keep
`AppTheme.NoActionBar`, so there is no splash when navigating inside the app.

Three decisions worth keeping:
1. **The icon is `@mipmap/ic_launcher`, the ADAPTIVE icon, not a new asset.** The
   platform gives an adaptive splash icon a 240dp canvas and shows the inner 160dp
   after masking — the same two-thirds rule the launcher mask uses, which is what
   `tools/icon/make_icons.py`'s 68% inset was computed for. 68% of 240dp is 163dp,
   so the badge lands on the visible circle instead of being cropped. On API 24-25,
   which cannot parse `mipmap-anydpi-v26`, the same reference resolves to the
   full-bleed legacy PNG, which is right there too. **Do not add a splash-specific
   drawable** — the splash IS the launcher icon, and one asset cannot drift from
   the other.
2. **`windowSplashScreenBackground` is `@color/ev_background`**, the same `#121212`
   as `windowBackground` and the Compose surface, so the handover is a change of
   content rather than a flash of colour.
3. **Nothing holds it open.** There is no `setKeepOnScreenCondition` and no
   `setOnExitAnimationListener`. The owner is blind: parking the startup scan
   behind a picture would delay TalkBack for seconds and show them nothing. The
   splash lasts exactly as long as the first frame takes to draw.
   `installSplashScreen()` runs **before** `super.onCreate`, which is where the
   window theme is read.

From API 31 the platform shows a splash for every app whether we ask or not, built
from the launcher icon and `windowBackground`; the library is what gives API 24-30
the same thing and lets one theme describe it everywhere.

**The version could not be verified here.** `dl.google.com` answers 403 through the
egress proxy, so `core-splashscreen`'s version list is unreadable from this
container and `kotlin-typecheck.sh` reports `unresolved reference
'installSplashScreen'` as ordinary androidx noise. `1.0.1` is the long-standing
stable; CI is what checks it resolves. See the section below for how the owner can
unblock that host.

## "Google Maven is blocked" is ONE HOST, and the owner can unblock it (diagnosed 2026-09-01)
**SUPERSEDED 2026-09-09 -- the owner set network access to Full and it is not
blocked any more.** Kept as the record of how it was diagnosed and of what the
fix was, because the same reasoning applies to any host the policy refuses. The
measurements below describe the *Trusted* level and are still accurate for it.

Repeated everywhere in this file as a flat fact. It is narrower than that, and it is fixable
from the environment settings — measured, not assumed:

| host | result |
|---|---|
| `maven.google.com` | reachable, **HTTP 301** — it is only a redirector |
| `dl.google.com` | **CONNECT tunnel failed, 403** — where the artifacts actually live |
| `repo.maven.apache.org`, `repo1.maven.org` | reachable |
| `plugins.gradle.org`, `services.gradle.org`, `gradle.org` | reachable |

So **one host** is the whole blockage. The cloud environment's *Trusted* network level has a
"JVM package managers" group — `maven.org`, `repo1.maven.org`, `repo.maven.apache.org`,
`gradle.org`, `services.gradle.org`, `plugins.gradle.org` — and **no Google Maven host at
all**. That is why `android.jar` comes from Maven Central and every androidx symbol is
unresolvable.

**The fix, which is the owner's to make** (`code.claude.com/docs/en/cloud-environments`):
on `claude.ai/code`, the cloud icon above the message box opens the environment selector —
there is no settings URL — then the settings icon on the environment, **Network access →
Custom**, and in **Allowed domains**:

    dl.google.com
    maven.google.com

with **"Also include default list of common package managers" TICKED**, or Maven Central,
GitHub and the rest are lost. It takes effect on a **new** session; the running one keeps the
policy it started with.

**Do not route around it.** `/root/.ccr/README.md` is explicit: a 403 from the proxy is an
egress-policy denial, *"Do not retry or route around it — report the blocked host."* A
third-party mirror of Google Maven would defeat the owner's own setting; ask instead.

**What it would buy.** `kotlin-typecheck.sh` would resolve androidx, Compose and Material3,
so the ~1,240-error baseline mostly disappears and a real Compose mistake is caught locally
instead of in CI — which is the single biggest hole in the local checks. It would also let a
coordinate like `androidx.compose.material3.adaptive:adaptive:1.3.0` be verified before it is
pushed, rather than trusting the release notes.

## Adaptive layout brought to the current standard (user request, 2026-09-01)
*"Puri application sabhi screen per chalani hai … use screen ke according adjust ho jana
chahie … bilkul naya standard."* Read for this, and the reading is the point:
`develop/ui/compose/layouts/adaptive/use-window-size-classes`,
`.../support-different-display-sizes`, `.../canonical-layouts`, the five Compose
accessibility pages, **and androidx's own API files** — which is where two of the three
findings came from, because the doc pages are behind the libraries.

**The library was missing.** `androidx.compose.material3.adaptive:adaptive:1.3.0` (latest
stable, 12 Aug 2026) is not in the Compose BOM and carries its own version. Only the
`adaptive` artifact is declared; `adaptive-layout` and `adaptive-navigation` are the pane
scaffolds and we have no two-pane layout.

**Three things were behind, all now current — details and the traps in INVARIANTS #23/#24:**
1. **`currentWindowAdaptiveInfo(supportLargeAndXLargeWidth = true)` is DEPRECATED.** The doc
   page still shows it; `api/current.txt` says V2 replaced it in 1.3.0-alpha10. We use
   `currentWindowAdaptiveInfoV2()`.
2. **`TabRow` is deprecated in material3 1.4.0** — the version BOM `2026.08.00` pins, checked
   against `api/1.4.0-beta01.txt`, not androidx-main. The app's tab strip is `PrimaryTabRow`
   now. Every other component we call is current in 1.4.0; the other "deprecated" overloads
   in that file are binary-compat shims hidden from Kotlin source. **Do not migrate those.**
3. **Two hard-coded dp numbers did not adapt.** The 840dp content cap is now
   `WIDTH_DP_EXPANDED_LOWER_BOUND` and applies only at/above that breakpoint, so a compact or
   medium window fills. The Languages header's 280dp cap is **most of a landscape phone** —
   compact height is under 480dp — so on a short window it is 140dp.

**The top app bar is hidden when the window is short**, which is Google's own worked example
for compact height (*"Decide whether to show the top app bar based on window size class"*).
It held only the icon and the app name, no actions, and a landscape phone lost a fifth of its
height to it. The screen is still announced: `paneTitle` is on the pager, not the bar.

**NOT done, and it needs the owner's decision: the canonical large-screen layouts.** A
navigation rail at medium+ instead of tabs, or a two-pane list-detail for
Configuration → Voice setup, is what the guidance recommends for an expanded window. Both
change how the screen reader traverses the app, which is the thing the owner uses every day,
so neither was done unilaterally.

## Full UI audit against Google's guidelines (user request, 2026-08-13)
*"pura user interface mein kahin per bhi Google ke khilaf kuch ho to usko sahi kar dijiyega"*.

**Contrast — computed, not eyeballed.** Every palette pair was run through the WCAG relative
luminance formula. All active pairs pass: body text on background **18.7:1**, on surface
16.5:1, secondary text 14.6:1, white on the section header 14.6:1, button label on fill
7.2:1, accent on background 10.3:1, bright outline 11.0:1, checked thumb on track 7.2:1,
unchecked thumb on track 8.1:1 — against floors of 4.5 (text) and 3.0 (UI components).
Four pairs land below their floor and **all four are exempt**: the disabled button label
(2.9), disabled text (3.9) and the disabled switch thumb (2.9) are inactive components, and
WCAG 1.4.3 states *"Text … that are part of an inactive user interface component … have no
contrast requirement"*; `surface` vs `background` (1.1) is the spinner popup's own fill,
which no criterion requires to be distinguishable — the text on it is 16.5:1 and the popup
carries elevation. The hardcoded green `#4CAF50` on "Installed" is 6.7:1, and the state is
carried by the words "Installed"/"Not installed", not by colour alone.

**Fixed in this pass:**
- **`android:supportsRtl="true"` was missing.** It defaults to false, so the layout never
  mirrored for Arabic, Urdu or Hebrew users — languages this very app reads. Now declared.
- **Two RTL-unsafe spots** in the required-engines dialog: `rightMargin`/`leftMargin` on the
  Apply/Cancel buttons became `marginEnd`/`marginStart`, and
  `notInstalledLabel.setPadding(0, 0, 16, 0)` became `setPaddingRelative`.
- **Raw pixels instead of dp** throughout that dialog (`48/32/16`). AutoTTS's `c3.u` uses raw
  px too (lines 99/104/141/157), so our port was faithful — but px is density-dependent and
  the units guidance is dp, so under the UI carve-out it is now `dialogDp(…)`. `dialogDp` is
  a **class member**, not a local of `buildContent()`, because `renderRows()` needs it as
  well — the kotlinc+android.jar check caught that as a genuine `unresolved reference`.
- **The app-bar icon duplicated the app name.** It carried
  `contentDescription = app_name` while the `TextView` beside it shows the same string, so
  TalkBack said "Easy Voice" twice. It is decorative, so it is now `contentDescription = null`
  plus `IMPORTANT_FOR_ACCESSIBILITY_NO`.

**Second, deeper pass (same day, user: *"aur bhi bahut sari aisi jagah hogi … completely"*):**
- **No section header was an accessibility heading.** Google: *"Indicate headings to allow
  users to navigate between them."* The app has 13 header instances — "Modes", "Mode
  Settings" (×4), "Voices" (×2), "Languages", "Licenses" and the eight Advanced sections —
  built by six header factories, and only the wizard's step heading was marked. Without this
  a TalkBack user has to swipe through every control instead of jumping section to section.
  All six factories now call `ViewCompat.setAccessibilityHeading(this, true)` on the header
  `TextView` (the leaf TalkBack focuses, not the coloured bar). The white-on-header
  `setTextColor(0xffffffff)` + `CENTER_VERTICAL` pair is what identifies a header uniquely —
  a blanket replace on `CENTER_VERTICAL` alone would have wrongly caught the locale-spans
  switch.
- **Tab position was announced twice.** Material's `TabLayout` already publishes collection
  info, which TalkBack renders as "Tab 1 of 2", and we appended `", tab N of M"` on top in
  two places. The suffix is gone; the tab title alone is the label.
- **The three sliders had no name.** `SeekBar` carried only `stateDescription`, so landing on
  one announced "100 of 500, seek control" with no clue whether it was Speed, Volume or
  Pitch. Each now has `contentDescription = labelString`. (The `-`/`+` buttons already said
  "Decrease speed" / "Increase speed".)

**Verified clean in that pass, so do not re-audit blindly:** every `Spinner` has an adjacent
label `TextView`; every `setOnClickListener` sits on a `Button`; no code sets `ellipsize`,
`singleLine` or `maxLines` (only `ev_spinner_item.xml` does, which is the conventional
closed-spinner behaviour and does not hide anything from TalkBack, since the node keeps the
full text); every activity has a title, either `android:label` or a runtime `title`; the
language-list rows are uniquely labelled by language name.

**Checked and deliberately left alone:**
- the `SeekBar`'s `ACCESSIBILITY_LIVE_REGION_POLITE`. The Android 16 page names
  `setAccessibilityLiveRegion` as *the* API for a critical UI change and only warns to use it
  sparingly; a slider's value is exactly that case, and `stateDescription` (API 30+) alone
  would leave API 24-29 without the announcement. Do not remove it.
- `"Requried TTS Engines"` — the typo is **AutoTTS's own string** (`c3.u:102`), not ours, and
  is not a guideline breach. Left per rule 5; change it only if the user asks.
- text sizes are all `setTextAppearance(android.R.style.TextAppearance_*)` or
  `setTextSize(float)`, both `sp`, so they follow the user's font-size setting; no view uses
  a fixed height that could clip when the font scale grows.

## Material components: icons and button emphasis (user request, 2026-08-13)
*"material icon se hote hain vah bhi humne nahi diye hain … jahan per jaruri hote hain"*.
Sources read: `raw.githubusercontent.com/material-components/material-components-android/
master/docs/components/CommonButton.md`, and the extended-FAB description on
`developer.android.com`.

- **Button emphasis order is a real spec**, quoted: *"There are five button styles, in order
  of emphasis: 1. Elevated button 2. Filled button 3. Filled tonal button 4. Outlined button
  5. Text button."* Every `Button` in the app was filled, so a two-action screen expressed no
  hierarchy. `AppPalette.SECONDARY_BUTTON` is the tag for the **outlined** variant —
  transparent fill, 1dp `outlineBright` stroke, `primary` label — handled in
  `applyAccessibleTheme`'s `Button` branch. Contrast holds: label 10.3:1, stroke 11.0:1,
  both above their floors. Used on the wizard's **Back**, so **Next/Finish** is the only
  filled (higher-emphasis) action on that screen.
- **Icon placement is specified**, quoted: *"Icons visually communicate the button's action
  and help draw attention. They should be placed on the leading side of the button, before
  the label text."* So the wizard's icons use
  `setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, 0, 0)` — the **relative** form,
  which mirrors in RTL — never the left/right form.
- **The extended FAB is *defined* as icon + text** ("Extended floating action buttons are
  distinguished by an icon and a text"), and ours was text only. It now carries `ic_add`.
- Three new vector drawables with standard Material paths: `ic_add`, `ic_arrow_back`,
  `ic_arrow_forward`. **Both arrows are `android:autoMirrored="true"`** — directional icons
  must flip in RTL, which matters now that `supportsRtl` is on.
- Icon tint is set per button with `TextViewCompat.setCompoundDrawableTintList`, because the
  filled and outlined buttons have different label colours; a single static `android:tint` in
  the vector could only match one of them.
- **Icons are now on every action button that has a standard Material icon** (user,
  2026-08-13: *"jo cheez ke liye hota hai already icon bana hota hai vah"*). All path data is
  fetched from **Google's own `google/material-design-icons` repo**
  (`src/<category>/<name>/materialicons/24px.svg`) and pasted verbatim — no hand-drawn paths.
  17 buttons: Setup wizard `auto_fix_high`, TTS Settings `record_voice_over`, Disable battery
  optimization `battery_alert`, Import `file_download`, Export `file_upload`, Share logs
  `share`, Clear logs `delete`, Configuration settings `tune`, per-mode Settings `settings`,
  Test `play_arrow`, Default `restore`, dialog Install `get_app` / Apply `check` /
  Cancel `close`, the FAB `add`, and the wizard's Back/Next arrows.
- One helper does all of it: **`setLeadingIcon(button, iconRes)`** in `Theming.kt` — leading
  placement, the **relative** compound-drawable form so it mirrors in RTL, 8dp padding, and a
  tint chosen from the button's own emphasis variant (`SECONDARY_BUTTON` → `primary`,
  otherwise `onPrimary`). `fullWidthButton` gained an `iconRes` parameter defaulting to 0.
- **Deliberately left without icons:** the Languages screen's "Select all" / "Clear all" /
  "Show selected" — three `WRAP_CONTENT` buttons with two-line labels sharing one row; adding
  24dp + 8dp to each would overflow a compact (<600dp) width. The slider `-`/`+` buttons keep
  their glyph labels, which already act as the icon and carry
  "Decrease …"/"Increase …" content descriptions.
- Icons never touch the accessible name: every one of these buttons keeps its visible text as
  the label, and compound drawables are not announced.
- `GradientDrawable.setCornerRadius(...)` is called as a method, not via the `cornerRadius`
  property: `javap` shows the API-15 check jar has only the setter, and the getter that the
  Kotlin property needs arrived in API 24 — exactly our `minSdk`, so the method form removes
  the edge case entirely.

## Colour and navigation, checked against the rules (user request, 2026-08-13)

**Colour — every pair computed, and the "not by colour alone" rule walked.**
Beyond the earlier table, the components added since were measured too: tab text selected
**9.1:1** and unselected **16.5:1** on the app-bar surface, the tab indicator **9.1:1** (floor
3.0 as a UI component), the outlined button's label **10.3:1** and its stroke **11.0:1**.
Every state is carried by something other than colour as well: the selected tab has
TabLayout's indicator underline, a switch has thumb position, a radio has its dot, a disabled
button is announced as disabled by TalkBack, and "Installed"/"Not installed" is words. The
palette is blue/cyan on dark grey, so no red-green pair carries meaning anywhere.

**A regression of my own, found and fixed.** Giving the outlined button
`view.background = GradientDrawable` replaced the default background and therefore **removed
its ripple**, leaving no pressed or focused feedback — WCAG 2.4.7 wants the focus state
visible. `outlinedButtonBackground` now returns a `RippleDrawable(colorControlHighlight,
shape, mask)`, so press and focus are visible again. **Never assign a bare `Drawable` to a
button background here; wrap it.**

**Navigation.** Quoted from the navigation principles: *"Within your app's task, the Up and
Back buttons behave identically"*, and *"If a user is at the app's start destination, then
the Up button does not appear, because the Up button never exits the app."* Every sub-screen
(Languages, Configuration settings, Voice setup, Mode settings, the wizard) is reachable only
from inside the app, never by deep link, so **system Back already is Up** and a separate Up
affordance is not required — that is why the `NoActionBar` screens have none.
Verified alongside it: `MainActivity` is the launcher and the fixed start destination; the
manifest declares **no** `launchMode`, `noHistory`, `taskAffinity` or `clearTaskOnLaunch`, so
the back stack is an ordinary stack; every internal `startActivity` passes no flags and simply
pushes; the only `FLAG_ACTIVITY_NEW_TASK` uses target **external** apps (Play Store, system
TTS settings, share chooser) plus the deliberate post-import restart, which is correct there.
Tab swiping is lateral navigation, so Back not traversing it is correct.
**Predictive back**: we intercept back nowhere, and the docs say apps using default back
navigation need no code, so the manifest now simply declares
`android:enableOnBackInvokedCallback="true"` to opt into the system animations.
Source: `developer.android.com/guide/navigation/principles`,
`.../guide/navigation/custom-back/predictive-back-gesture`.

## TalkBack pass over the whole UI (user request, 2026-08-13)
Google's pre-launch report groups accessibility findings into four buckets — **touch target
size, low contrast, content labelling, implementation** (e.g. "traversal order that doesn't
match logical arrangement"). Touch targets and contrast were closed earlier; this pass was
labelling and implementation, screen by screen.

**Fixed — and the first two are the very first thing a blind user meets:**
- **The startup scan said nothing.** `currentEngineText` is rewritten as each engine is found,
  but it was not a live region, so TalkBack read "Please wait while Easy Voice scans …" once
  and then went silent for the whole scan. Android 16 names `setAccessibilityLiveRegion` as
  the API for a **critical UI change**; it is now `ACCESSIBILITY_LIVE_REGION_POLITE`, which
  queues rather than interrupts.
- **Finishing the scan announced nothing** either — `progressBox` went `GONE` and the tabs
  `VISIBLE` in silence. That is the documented "significant UI change" case, so `tabPager`
  now carries `ViewCompat.setAccessibilityPaneTitle(…, "Easy Voice settings")` and TalkBack
  announces it as the pane appears.
- **The indeterminate `ProgressBar` was a focus stop that said nothing.** It is decorative —
  the text above and below it carries the meaning — so it is now
  `IMPORTANT_FOR_ACCESSIBILITY_NO`.

**Considered and deliberately rejected, so it is not "fixed" later by mistake:**
- **`labelFor` / `contentDescription` on the spinners.** A `contentDescription` on a `Spinner`
  *replaces* the node text, so TalkBack would announce the label and **not the selected
  value** — strictly worse. `ViewCompat.setLabelFor` avoids that but makes the label be read
  twice (once as its own focus stop, once with the spinner). Every spinner already has an
  adjacent label `TextView`, which is the conventional Android pattern and reads correctly.
  Leave it alone.
- **Reordering the radio / Settings button / description triple.** Traversal is radio →
  "<Mode> settings" button → description, because the button shares the radio's row. That
  matches the *visual* arrangement, which is what the implementation check actually asks for,
  so `accessibilityTraversalAfter` would be solving a non-problem.

**Re-verified in this pass:** no label contains its own role word (a `contentDescription` of
"… settings" never says "button", so TalkBack does not say "button button"); `"Select\nall"`
and friends read as normal words; no focusable view is unlabelled; header containers are not
focusable, only the header `TextView` inside them is.

## Which control belongs where (user request, 2026-08-13)
Sources: Material Components Android `docs/components/Switch.md` and `Checkbox.md`.
- **Switch** — *"Toggle a single item on or off"*, *"Immediately activate or deactivate
  something"*, *"The effects of a switch should start immediately, without needing to save"*,
  *"best used to adjust settings and other standalone options"*.
- **Checkbox** — *"Checkboxes let users select one or more items from a list, or turn an item
  on or off."*

Audited every selection control against that:

| Control | Where | Verdict |
|---|---|---|
| 9 Advanced switches | standalone settings, effect immediate | **Switch — correct** |
| "Use locale spans" | standalone setting | **Switch — correct** |
| "Dedicated engines" | standalone setting | **Switch — correct** |
| Mode radios | pick one of five | **RadioButton in a `RadioGroup` — correct** |
| Language / voice / variant / mode-int spinners | pick one of many | **Dropdown — correct** |
| Speed / Volume / Pitch | continuous value | **SeekBar — correct** |
| "Add language" | screen's primary action | **Extended FAB — correct** |
| Language list rows | **select one or more items from a list** | **Checkbox — corrected 2026-08-13** |

**The language list is the one place the 2026-08-12 "all checkboxes → switches" sweep went too
far.** By the quotes above a list multi-select is the checkbox case, while switches are for
*standalone* options. Raised with the user, who agreed (*"han kar do checkboxes"*), so
`rowBoxes` is `ArrayList<android.widget.CheckBox>` again and the rows are
`android.widget.CheckBox`. Everything else stays a `MaterialSwitch` — those really are
standalone settings. `applyAccessibleTheme`'s `CompoundButton` branch already styles
checkboxes, and `setRowChecked`/`suppressRowEvents` are type-agnostic, so nothing else moved.

**Real defect found in the same pass:** `addLocaleSpanRow` added its switch with
`LayoutParams(MATCH_PARENT, MATCH_PARENT)` — a `MATCH_PARENT` *height* inside a vertical
`LinearLayout`, where every other switch row in the app uses `WRAP_CONTENT`. Fixed.

## Animation (user request, 2026-08-13) — the answer was "respect the setting", not "add motion"
Audited first: **the app writes no animation code at all.** No `Animator`, no
`overridePendingTransition`, no `TransitionManager`, no interpolators, and `styles.xml`
overrides no window or activity transition. So app open/close, the `ViewPager2` page scroll,
the `TabLayout` indicator, `MaterialSwitch` thumb travel and every ripple are **framework
animations**, which the platform already scales by the user's window/transition/animator
scales. Predictive back is opted in, and from Android 15 those system animations show for
apps that did so — which is us.

That leaves exactly one animation we own: the **indeterminate `ProgressBar`** on the startup
scan. Android's accessibility settings carry **Colour and motion → "Remove animations"**, for
users with motion sickness, photosensitivity or seizure triggers, and it works *"on supported
apps"*. So `animationsEnabled(context)` reads
`Settings.Global.ANIMATOR_DURATION_SCALE != 0f` (wrapped in try/catch, defaulting to true)
and the spinner is `GONE` when the user has removed animations. Nothing is lost: the
"Please wait …" text and the per-engine progress line are still there, and that line is a
polite live region, so a TalkBack user is better informed than the spinner ever made them.

**Do not "improve" this by adding decorative transitions.** Adding motion would work directly
against the setting this section is about, and it buys a blind user nothing.
`Settings.Global` is API 17, so the local kotlinc check reports
`unresolved reference: Global` — verified with `javap` that the API-15 jar has only
`Settings$System`, `Settings$Secure` and `Settings$NameValueTable`; `minSdk` is 24.

## Three TalkBack regressions the user caught (2026-08-13) — two were mine
- **Tabs stopped announcing their position.** I had removed the `", tab N of M"` suffix on the
  belief that Material's `TabLayout` supplies collection info that TalkBack renders itself. On
  device it does not — the user heard nothing at all afterwards. The position is back, but as
  `"<title>, N of M"` **without the word "tab"**, because the service appends the role: the
  original string said "tab" twice precisely because it contained the word.
  **Lesson: do not delete an announcement on the theory that the framework supplies it —
  the user's device is the authority.**
- **The wizard never announced its step.** `ViewCompat.setAccessibilityPaneTitle` only fires
  when the pane's **visibility changes** — the very note in the research that set it up — and
  `stepBody` stays visible while only its children are swapped, so no event was ever sent.
  Replaced with `setTitle(...)`, the other API the Android 16 page lists for a significant UI
  change, which does fire a window-state-changed event. `tabPager`'s pane title is **kept**,
  because that one really does go `GONE` → `VISIBLE` and therefore does fire.
  Use `setTitle(text.toString())`, not `title = …`: the property form failed the kotlinc
  check with "val cannot be reassigned" / an impossible smart cast.
- **Coming back from a sub-screen dumped focus at the top.** `MainActivity.onResume` rebuilds
  the Modes tab and `ConfigurationActivity.onResume` rebuilds its list, so the control that
  opened the screen no longer exists and TalkBack falls back to the first element. Both now
  remember what launched the screen — `pendingFocusMode` in `TabViews.kt`, `pendingFocusRow`
  in `ConfigurationActivity` — and hand accessibility focus back to the rebuilt control with
  `ViewCompat.performAccessibilityAction(view, ACTION_ACCESSIBILITY_FOCUS, null)`, posted so
  it runs after layout. The flag is cleared as it is consumed, so focus is only restored on
  the return trip and never steals focus later.

## Accessibility rule: `announceForAccessibility` is BANNED (researched 2026-08-13)
The user asked for the guidelines to be read properly rather than recalled. Google's
**Android 16 behaviour-changes page deprecates accessibility announcements** — both
`View.announceForAccessibility()` and dispatching `TYPE_ANNOUNCEMENT` events — because they
"create inconsistent user experiences for TalkBack and Android's screen reader" users. The
documented replacements, by case:
- **significant UI / window change** → `Activity.setTitle()` and
  `View.setAccessibilityPaneTitle()` (`ViewCompat.setAccessibilityPaneTitle`, which is
  backwards compatible and spoken by TalkBack from API 19 — our `minSdk` is 24);
- **critical UI change** → `setAccessibilityLiveRegion()`, and the docs say use it
  *sparingly*, since it fires on every update;
- **errors** → `CONTENT_CHANGE_TYPE_ERROR` / `setError()`.

Applied: the wizard's per-step announce became
`ViewCompat.setAccessibilityPaneTitle(stepBody, <step heading>)` — a content swap inside one
window is exactly the pane case — and the mode-settings toggle's announce was deleted
outright, because `applyExpandState` already sets `ViewCompat.setStateDescription`, which is
the documented carrier for expanded/collapsed and avoids double-speaking.
**There is now no `announceForAccessibility` anywhere in the app; do not reintroduce one.**
Sources: `developer.android.com/about/versions/16/behavior-changes-all`,
`developer.android.com/guide/topics/ui/accessibility/principles`.

## Settings live in STATICS, never re-read from prefs at runtime (audited 2026-08-13)
AutoTTS loads every setting into a static once (`c3.n.p`/`n.r` fill `AutoTtsService.G/H/O/P/
S/…`), the settings UI writes those statics directly, and the synthesis path reads **only**
the statics — `Z()` resolves its fallback with `this.Q(G)`/`this.M(G)`, `M()` and `Q()` walk
the in-memory `c3.n.c`, and `onSynthesizeText` re-reads nothing from `SharedPreferences`.
Prefs are a persistence layer, not a runtime source.

We had drifted from that in three places, all fixed:
- `onLoadLanguage` read `auto_mode_language` from prefs → now the `autoLang` static;
- the dual branch of the chunk loop read `dual_mode_language` from prefs → now `dualLang`;
- `onSynthesizeText` did `scannedLangsIso3 = prefs.getScannedLangs()` **per utterance**, and
  `scannedLangsIso3` was never read anywhere — dead. The call's only remaining effect was the
  one-time legacy-key migration, which now runs once in `loadAllSettings()`.

**Why it mattered:** prefs hold what was last *persisted*; the statics hold what the user has
just *chosen*. They only converge when `persistAll` runs (onPause / the wizard's Finish). So
choosing Hindi as the dual language inside the wizard updated the static but not the stored
key, and the service kept routing with the previously stored language — the user heard
Gujarati. Any future "the UI says X but it speaks Y" bug should be checked against this rule
first.

`loadModeLangsOnce()` is guarded by `if (autoLang.isNotEmpty()) return` and `loadAllSettings()`
runs only from `onCreate`, so the statics are never silently reloaded over a live edit. Keep it
that way.

**A fourth offender, found and removed 2026-08-25:** the `[EasyVoice:...]` bypass path called
`prefs.getLocaleForLangPkg(...)` when the prefix carried no locale. AutoTTS's branch is
`if (!engine.isEmpty() || !locale.isEmpty()) f0(engine, j0(locale), variant, false);` — the
parsed fields and nothing else, an empty engine meaning "keep the last one" inside `loadVoice`
and `j0("")` being `Locale("")`. Ours also ran the load for **every** bypassed utterance rather
than only a forced one. Unreachable (`speakTest` always sends a real package and locale), but
it was a pref read on the **Test button**, where prefs and statics differ by definition.
**Swept afterwards: the only `prefs.` calls left on the synthesis path are `prefs.toIso3`,
which is a pure conversion and reads nothing.** The accessor itself outlived that fix as dead
code and was deleted on 2026-08-26, along with `SharedPrefsManager.isGoogleTtsInstalled`,
which had been dead since `getReadingMode()` moved to the statics — the Google-TTS presence
test AutoTTS's `c3.n.o` actually performs lives in `LangStore.loadMode`.

**The two non-`EasyVoiceTtsService` flags, checked 2026-08-13 when the user asked whether they
could be statics too:**
- **Logging** already is one. `EasyVoiceLogger.loggingEnabled` is a `@Volatile` in-memory flag,
  the Advanced switch reads it (not prefs) and writes both it and the pref with `apply()`. That
  is byte-for-byte AutoTTS's `c3.p`: field `d`, seeded in the constructor from
  `getBoolean("logging_enabled", false)`, read by `g()`, written by `j()` which also `apply()`s.
  The immediate `apply()` here is correct and must NOT be moved into `persistAll` — AutoTTS
  persists this one eagerly, unlike the settings that wait for `n.v()`.
  **Gap found and fixed:** AutoTTS seeds it from a *lazily created* singleton (`p.f(context)`),
  so whichever of the UI or the service touches it first seeds it. Ours seeded only in the
  service's `onCreate`, so opening the app before the TTS service ever started showed the
  "Enable logging" switch OFF while the pref said ON. `MainActivity.onCreate` now seeds it too,
  next to the `LangStore.load*` calls.
- **`setup_done` — GONE with the setup wizard (2026-08-18).** Its only reader and writer were
  the wizard and the first-run launch in `MainActivity`, so `isSetupDone()`/`setSetupDone()`
  were removed with it. Nothing reads the key any more. (It used to be argued for as a
  persistent one-shot marker that must survive process death, which a static cannot do — that
  reasoning stands, but there is no longer anything to mark.)

## Jetpack Compose migration (user decision, 2026-08-13) — IN PROGRESS, screen by screen
The user chose to move the **whole UI** to Compose, strictly per Google's accessibility rules.
I advised against it once; they decided, so this is the plan of record.

**Why Compose is genuinely better here, from the docs (not opinion):** Material components
apply the **48dp** minimum touch target themselves (only when the component is interactive —
`onCheckedChange` non-null); `clickable`/`toggleable` **merge child semantics** so an icon +
text button is one node, which our View code does not do at all today; and `heading()`,
`paneTitle`, `liveRegion`, `customActions`, `stateDescription` are first-class modifiers.

**The one real cost, and it is environmental, not Compose's fault:** Google Maven is blocked
by the proxy, so the Compose compiler plugin and every `androidx.compose` artifact are
unresolvable locally. `android.jar` comes from Maven Central, which is why the View code can
still be type-checked; **there is no equivalent for Compose.** CI builds fine (it has network).
So every Compose mistake reaches a real build before anything catches it. That is exactly why
this migration is **incremental, one screen per build**, never a big-bang rewrite.

**Toolchain, verified against Google's compose-kotlin compatibility table, not guessed:**
Kotlin `1.9.22` → Compose Compiler **`1.5.10`**; BOM `2024.02.00`; `activity-compose:1.8.2`;
`compose.ui`, `compose.ui:ui-graphics`, `material3`. **`material-icons-extended` is
deliberately NOT added** — it is large, and we already ship the authentic Google icon paths as
vector drawables, which Compose reads with `painterResource(R.drawable.…)`.

**Order:** `ConfigurationActivity` first (smallest real screen), then the other activities,
with `MainActivity`/`TabViews` last because they are the most intertwined.

**THE MIGRATION IS FINISHED (verified 2026-08-26).** Every screen is Compose: there is no
`ComposeView`, no `AndroidView`, no `setContentView` and no View-era theming helper left in
the tree — `applyAccessibleTheme`, `applyPageTheme`, `applyResponsiveWidth`, `evSwitch`,
`fullWidthButton`, `setLeadingIcon` and `AppPalette` are all gone, and `Theming.kt` is now
`ComposeTheme.kt`. Every activity calls `setContent`. Sections below that describe those
helpers are a record of the View era; read them for the *decision*, not for the file name.

**Interop pattern for a tab (historical).** While the migration was in flight,
`buildAdvancedTabView` still returned a `View` that was a `ComposeView` hosting
`AdvancedScreen`, so a tab could be ported without touching the pager. Use the same shape for
the Modes tab.

**`punctuationInFlowBox` is gone with the Advanced View code.** It was a file-level `var` the
Modes tab poked to disable that one switch when the punctuation mode is "Specific language".
`AdvancedScreen` derives `enabled` from `EasyVoiceTtsService.punctuationModeInt != 3` instead,
so the behaviour survives without the cross-screen global. `applySpecificVisibility` used to
carry a leftover `punctuationInFlowBox?.isEnabled` no-op; **both are gone** — the Modes tab
was ported and the View code went with it. Neither name exists in the tree any more.

**~~`blocks.py` is now the ONLY safe way to edit a `write_source` block.~~ OBSOLETE
since 2026-08-26 — the source is checked in and you edit it directly.** Kept as a
record of why: a generated block ended either `"}\n")` or `"}\n"` + a lone `)` line, and
slicing with a hard-coded terminator silently swallowed whole files when the style did
not match. That is exactly how `LanguagesActivity.kt` once disappeared, caught only
because `ktimports` then reported its class as unimported. That entire class of accident
is gone with the generator.

**The wizard's settings step still hosts a View** through `AndroidView { buildModesTabView(…) }`,
because `TabViews` is not ported yet. That interop stays until it is.

**Bug the first device test caught — read this before writing any Compose surface.**
Material3's `ExtendedFloatingActionButton` fills with **`primaryContainer`**, not `primary`.
In this palette `primaryContainer` is the dark header blue, which is **1.28:1** on the
background — the FAB was effectively invisible. The View version tinted it with `primary`
(10.3:1) and laboured the label `onPrimary` (7.2:1). **Always state `containerColor` /
`contentColor` explicitly on Material3 components rather than trusting a default to land on
the colour role you meant.** The user also reported the FAB announcing no label, so it now
carries an explicit `Modifier.semantics { contentDescription = … }` alongside its `text` slot.

**Accessible checkbox row pattern** (used in `LanguagesScreen`, keep it for every future row):
`Row(Modifier.toggleable(value, role = Role.Checkbox, onValueChange = …))` with
`Checkbox(onCheckedChange = null)` inside. That merges the row into one node, so TalkBack
reads "<language>, checkbox, checked" once, and Material supplies the 48dp target.

**Checker patches for Compose, each negative-tested:**
- `ktresolve.py` skipped identifiers followed by `(`, so a **generic call** like
  `mutableStateListOf<Boolean>()` looked like a bare unresolved name. It now skips `name<T>(`.
- `ktimports.py` knows **receiver-scope composables** (`ExposedDropdownMenu`) that are called
  on a scope and never imported.
- `ktimports.py` also flags **SCOPE-ONLY imports**: `weight`, `align`, `menuAnchor` and
  friends are `RowScope`/`ColumnScope` members, so `import …layout.weight` is an unresolved
  reference that no *missing*-import check could ever see. I wrote exactly that bug in the
  wizard; the new guard catches it.

**Checker patches this needed** (both negative-tested afterwards):
- `ktimports.py` now adds **module-wide capitalised top-level `fun` names** to the known set —
  every `@Composable` is a capitalised function, so without this each one is a false positive.
- `ktresolve.py`'s parameter patterns now allow an **annotated type** (`content: @Composable
  () -> Unit`); the leading `@` made it miss the parameter and report it as unresolved.

**~~`build.gradle.kts` lives in a raw YAML block, not an escaped Python string.~~
OBSOLETE since 2026-08-26** — it is `app/build.gradle.kts`, an ordinary file.

## A merged node carries NO name for non-TalkBack screen readers (2026-08-19)
The user tried a screen reader other than TalkBack: swiping the dropdown list announced
"button, button, button" with no item labels. TalkBack was fine. The cause is in Compose's
own `AndroidComposeViewAccessibilityDelegateCompat`:

```kotlin
if (!node.unmergedConfig.isMergingSemanticsOfDescendants || node.replacedChildren.isEmpty()) {
    info.contentDescription = node.unmergedConfig.getOrNull(ContentDescription)?.firstOrNull()
}
info.text = getInfoText(node)      // reads node.UNMERGED config
```

A `DropdownMenuItem` / `Button` / `clickable` row **merges** its children and **has** children,
so BOTH branches skip it: the focused node gets neither `text` nor `contentDescription`. The
label lives on the **fake child nodes** Compose emits. TalkBack walks those; a reader that only
inspects the focused node finds nothing and announces the bare role.

**Why `replacedChildren` is never empty here — read from the source, do not re-derive.**
`SemanticsOwner.getAllUncoveredSemanticsNodesToIntObjectMap` starts from
`unmergedRootSemanticsNode`, so the delegate walks the **unmerged** tree, i.e.
`mergingEnabled = false`. `SemanticsNode.getChildren` only short-circuits to
`findOneLayerOfMergingSemanticsNodes()` when its *gated* `isMergingSemanticsOfDescendants`
(`mergingEnabled && config.isMergingSemanticsOfDescendants`) is true — which it is not in that
tree — so it falls through to `unmergedChildren()`, and
`LayoutNode.fillOneLayerOfSemanticsWrappers` adds **every** child layout node that
`has(Nodes.Semantics)`. A `Text` marked `clearAndSetSemantics { }` still has a semantics node,
so it still counts. **`clearAndSetSemantics` on the child does NOT make the parent's
`contentDescription` land on the parent node**; the earlier note here claimed it did and was
wrong.

**What the fix actually does, and the on-device proof.** Setting `contentDescription` on the
merging node makes Compose emit the "contentDescription clobbering" **fake first child**
carrying it (`SemanticsNode.emitFakeNodes`). Google's **Accessibility Scanner**, run by the user
on 2026-08-19, read that description back verbatim from a dropdown item
(*"This item's content description, \"English (eng), Selected\", contains the state
\"selected\""*), which proves the label really is exposed to a plain
`AccessibilityNodeInfo` consumer. So the pattern is:
- `Modifier.semantics { contentDescription = <label> }` on the clickable node — this is what
  puts the name in the tree;
- `Text(..., modifier = Modifier.clearAndSetSemantics { })` on the visible label — this is
  **only** to stop the name being announced twice, not to empty `replacedChildren`;
- `contentDescription = null` on any decorative icon.

**Never put state in the name.** That was the scanner's one reproducible finding. State goes in
real semantics — `selected`, the `ToggleableState` that `toggleable`/`selectable` supply, or
`stateDescription`. The dropdown item's `", Selected"` suffix is gone; it now sets
`selected = index == selectedIndex`. (`SemanticsProperties.Selected` maps to `info.isChecked`
unless the role is `Tab`, and it suppresses `ACTION_CLICK` **only** for `Role.RadioButton` /
`Role.Tab` — our menu items declare no role, so activation is untouched.)

**The label belongs to the control, not beside it (corrected 2026-08-19).** The rule here used to
say "put only the VALUE on a control whose label is a separate Text beside it, never
'label, value'", because the label was its own leaf node and would be announced twice. That
produced a worse bug, which Google's `DuplicateSpeakableTextCheck` calls out as a WARNING —
*two clickable views with the same speakable text*: on mode settings, "Select language for
reading numbers / punctuations / emojis" all default to `"Auto language"`, so three controls
announced identically, and the Latin / non-Latin preferred languages are both `"English (eng)"`
by default, making five. The same held for `ValueSlider`, whose Slider is already named "Speed"
while a Text above it said "Speed" again.

So `LabeledDropdown` now names the button `"<label>, <value>"` and silences the visible label
`Text` with `clearAndSetSemantics { }`; `ValueSlider` does the same with its label. The text
stays on screen — only its semantics go. Use `clearAndSetSemantics`, **not**
`hideFromAccessibility()`: that API's own KDoc says *"If looking for a way to clear semantics of
small items from the UI tree completely because they are redundant with semantics of their
parent, consider [clearAndSetSemantics] instead"* — `hideFromAccessibility()` is for **occluded**
content. (The Compose accessibility doc page's summary table reads the other way round; the KDoc
is the authority.)

**Applied to every merged clickable in the app (2026-08-19)** — 25 controls: the 9 Advanced
switches and `ActionButton`, Import/Export/Share logs/Clear logs, the Configuration language
rows, the Languages checkbox rows + Select all/Clear all/"Show selected" chip, the dialog's
Install/Apply/Cancel, the FAB, the 3 tabs, the mode radio rows and their Settings button, the
dropdown trigger and items, the slider −/+, Test and Default. Keep the pattern on anything new.

**"Unexposed Text" from the scanner is flaky — do not chase it.** Three scans of the *same* open
dropdown produced "No suggestions", "No suggestions", and 17 × *"Unexposed Text … Ensure this
item's accessibility label includes its visible text"*. The check is OCR-timing based; judge it
by whether the label is set, not by one report.

## NEVER put a lazy list inside a DropdownMenu (crash, 2026-08-18)
`DropdownMenu` sizes itself to its widest item, i.e. it asks its content for an **intrinsic
width**. A `LazyColumn` is a `SubcomposeLayout` and cannot answer that:

    IllegalStateException: Asking for intrinsic measurements of SubcomposeLayout layouts is
    not supported... such as lazy lists, BoxWithConstraints, TabRow

The exception suggests "adding a size modifier ... to fast return the queried intrinsic
measurement". **That was tried — `width(280.dp)` on the list — and the app crashed again in
the same place.** So the mitigation the log prints does not save this combination; the lazy
list simply cannot live in a menu. Do not reintroduce it, and do not trust that hint here.

The menu therefore holds ordinary `DropdownMenuItem`s. Because a `LazyColumn` would have
supplied them automatically, `collectionInfo` / `collectionItemInfo` are instead declared by
hand on a plain `Column` inside the menu (a `Column` is not a `SubcomposeLayout`, so it
answers intrinsics fine) — that is what lets TalkBack say "item 5 of 137" while swiping a
130-language list.

The app's other lazy lists are fine where they are: `ConfigurationScreen` and
`LanguagesScreen` sit inside plain `Box`/`widthIn` parents, and `TabRow` sits in `Scaffold`'s
`bottomBar`, none of which query intrinsics.

## Why the checks are what they are (2026-08-12; the procedure moved to `tools/` on 2026-08-26)
**Run `tools/check-all.sh`** — see the top of this file. What follows is the reasoning
behind it, which is still exactly right and is the reason none of these steps may be
skipped. The old procedure ("extract the generator, `ast.parse` it, generate into a
tree…") is gone with the generator; everything below about *why* is not.
- kotlinc **with a real `android.jar` on the classpath**, and the errors **diffed against the
  same run on the last commit that built green**. Script: `tools/check/kotlin-typecheck.sh <good-ref>`.
- Without `android.jar` every `android.*` type is unresolved, so kotlinc silently type-checks
  **nothing** at call sites. That is exactly how `MainActivity`'s
  `buildModesTabView(container.context, prefs) { testTts }` reached CI: adding a trailing
  `settingsOnlyForMode: String?` parameter made Kotlin bind that **trailing lambda** to the new
  last parameter instead of `testTtsProvider`. Negative-tested both ways — invisible without the
  jar, caught immediately with it.
- `android.jar` comes from **Maven Central** (`com/google/android/android/4.1.1.4`); it is API 15.
  **Google Maven is blocked by the proxy**, so androidx/material are unavailable. The resulting
  noise is constant and cancels out in the baseline diff. Two known-noise signatures, both
  already present for known-good files, so do not chase them:
  - a `ComponentActivity` subclass → `unresolved reference: androidx/ComponentActivity`, then
    `finish`/`resources`/`packageManager`/`setContentView`/`onCreate`/`onPause` unresolved and
    `type mismatch: inferred type is <Activity> but Context was expected`;
  - `setTextAppearance(int)` is API 23 → `no value passed for parameter 'p1'` +
    `type mismatch: inferred type is Int but Context! was expected`;
  - `View.generateViewId()` is API 17 → `unresolved reference: generateViewId` (verified
    absent from the jar with `javap`);
  - `PackageManager.PackageInfoFlags` is **API 33** → `unresolved reference 'PackageInfoFlags'`,
    at the two sites that mirror `c3.a0.a`'s overload switch. Give the result an
    **explicit `PackageInfo` type** or the error type cascades into every member read
    below it — that is four extra noise lines instead of one;
  - `PackageInfo.getLongVersionCode()` is **API 28** → `unresolved reference 'longVersionCode'`.
    Verified with `javap` over the check jar: it declares only `public int versionCode`.
    Guarded by `Build.VERSION.SDK_INT >= 28` at both call sites;
  - **`android.speech.tts.Voice` and `TextToSpeech.getVoices()` are API 21** →
    `unresolved reference 'Voice'` / `'voices'`. Verified by unzipping the check jar:
    **zero** `android/speech/tts/Voice` entries and **zero** voice methods on
    `TextToSpeech`. `minSdk` is 24, so this is fine. It inflates the
    "our-own-name unresolved refs" COUNT, which is a guard meant to make you look --
    look, confirm the NEW error *texts* list is empty, then commit, and the count
    self-resolves because the baseline is HEAD;
  - `clipToPadding = false` needs the **getter** `getClipToPadding()`, which is API 21 —
    `javap` shows the API-15 jar has only `setClipToPadding(boolean)`, so Kotlin cannot form
    the property → `unresolved reference: clipToPadding`. Fine at `compileSdk 34`/`minSdk 24`;
  - anything from **`com.google.android.material`** (`MaterialSwitch`,
    `ExtendedFloatingActionButton`) → `unresolved reference: google` plus a cascade on its
    members (`text`, `variable expected`), because Google Maven is blocked. The baseline
    already carries nine of these for `MainActivity`/`Theming`;
  - a SAM lambda passed to an **androidx** method (e.g. `ViewCompat.addAccessibilityAction`)
    → `cannot infer a type for this parameter`, because the functional interface itself is
    unresolved. The baseline already carries this for `EasyVoiceTtsService`,
    `LanguagesVoicesViews`, `MainActivity` and `TabViews`.
- Judge the run by the **NEW error texts** the diff prints, not by the total count.

## Number / punctuation / emoji "Specific language" — VERIFIED EXACT (2026-08-18)
Checked against CFR, not assumed, after the user asked whether the specific option matches.
Do NOT re-derive this; it is done.

**Where AutoTTS decides.** `onSynthesizeText` dispatches on the reading mode `AutoTtsService.S`:
line 2032 guards `S != 1` (dual), 2178 guards `S != 4` (mix), 2392 guards `S != 5`
(multilingual). Anything between those lines belongs to that mode.

**Mix branch, lines 2207-2262.** For each segment the type is tested with `d0.n` (number),
`d0.o` (punctuation), `d0.l` (emoji), then the matching mode int decides the language:
```java
var7_25 = AutoTtsService.I;              // K for punctuation, M for emoji
if (mode != 0 && mode != 1) {
    if (mode != 2) {
        if (mode == 3) Q.add(new e0(text, AutoTtsService.J));   // L / N
        break;                                                   // >3: nothing is added
    } else Q.add(new e0(text, AutoTtsService.P));
    break;
}
Q.add(new e0(text, AutoTtsService.O));
```
So **0 or 1 -> O (mix latin), 2 -> P (mix non-latin), 3 -> the specific language, anything
else -> the segment is dropped.** Ours is `languageForSegmentKind`, which returns
latinFallback / nonLatinFallback / specific / null, and the caller adds the chunk only when
non-null — the same four outcomes.

**Dual branch, lines 2060-2157.** Types dispatch to: 1 -> `"eng"`, 2 -> `H` (dual language),
3 -> `J`, 4 -> `L`, 5 -> `N`. Ours matches exactly.

**A false alarm worth recording so it is not raised again.** Line 2356 maps the FIRST segment
of `AutoTtsService.Q` to a preflight language with `1 -> O, 2 -> P, 3 -> J, 4 -> L, 5 -> N,
else -> the already-resolved language`. That looks like it contradicts our
`1 -> "eng", 2 -> dualLang`, but 2356 sits between 2178 and 2392, so it is the **mix** branch,
while ours is inside `if (modeInt == 1)` — the **dual** branch. Different branches, no bug.

**CFR is genuinely broken in this region** (`lbl432:`, `// 3 sources`, `break block140..172`),
so the structure was recovered from the mode-dispatch line numbers and the `break blockNNN`
targets rather than from indentation. Smali was not needed.

**Advanced tab defaults, all verified against `c3/n.java` q() and the persist:** strip_audio_attr
false, force_accessibility_stream false, keep_alive_mode false, show_notification false,
disable_advanced_detection **true**, quick_character_reading false, punctuation_with_sentence
**true**, smart_number_reading false; and `number/punc/emoji_specific_language` each fall back to
`n.e(Locale.getDefault())` when empty. Ours matches all of it.

## How to Trigger Build
```
mcp__github__actions_run_trigger → run_workflow
owner: bariyasachin96, repo: omni
workflow_id: 262884892, ref: claude/yaml-file-nk3czh
```

## Full Diff List (117 differences — fresh deep analysis)
- `.claude/autotts_vs_easyvoice_full_diff.txt` — complete numbered list (DIFF-1 to DIFF-117)
  - HIGH: 21 items, MEDIUM: 41 items, LOW: 53 items
  - Generated by 10-parallel-agent workflow on 2026-06-24

## TWO REGRESSIONS I INTRODUCED, and the rules that stop them recurring (2026-08-21)
The user reported that the reading flow had changed in **every** mode. Both causes were
mine, from the 5.7.7.26 work. Neither was caught by any checker, because both are runtime
behaviour, not compilation.

### 1. Language hints must NOT be pushed per utterance
Chasing `s0()` I made `refreshEnabledLangs()` — which `onSynthesizeText` runs for **every
utterance** — push `setLanguageHints` as well as `setDetectSets`. **AutoTTS never does
that.** Every one of its `s0()` calls sits immediately after the language list is loaded or
rebuilt: `AutoTtsService.e0()`, and the eleven settings-screen sites in `c3/k.java`. There
is no `s0()` anywhere in `onSynthesizeText`.

Why it was audible: the hints steer CLD2 (`CLDHints`) and CLD3 (`cld3DetectRaw` filters its
top-3 by the same list), so they decide which languages the detector may name.
`LangStore.languages` is a shared static that the **settings screens rebuild, and not always
whole** — `voiceLanguageLabels(ctx, 1)` builds `dualLangList`, which is exactly two entries,
and the other modes use `rebuildFromScan(onlyEnabled = true)`. Re-deriving hints from it on
every utterance meant one visit to the Configuration tab left the detector hinting at two
languages for the rest of the process.

**The rule: `pushLanguageSets()` IS `s0()` — call it only where the list was just loaded or
rebuilt. The per-utterance call is `pushDetectSetsOnly()`.** That per-utterance call has no
AutoTTS counterpart at all; it exists because their detector reads `c3.n.c`/`c3.n.f` live
from Java while ours lives in C++ and must be told. The detect sets are the live list, so
refreshing them per utterance is right; the hints are not.

### 2. Lock-order inversion — `languages` → `this` vs `this` → `languages`
Built in two innocent-looking steps: `cbce1a5` made the `LangStore` accessors
`synchronized(languages)` (mirroring `c3.n`), then `59d30cb` wrapped
`reloadLanguagesIfMissing` in `synchronized(languages)` **around** a `synchronized(this)`.

    reloadLanguagesIfMissing()   languages -> this      (loadLanguages)
    onLoadLanguage()             this -> languages      (localeFor/engineFor/variantFor)

`onSynthesizeText` runs on the synthesis thread; `onLoadLanguage` is a
`TextToSpeechService` override Android also calls on **binder threads**. Classic ABBA: when
it hits, speech stops with no error and nothing in the log.

AutoTTS cannot have this — its `P()` holds only the list monitor and `e0()` re-enters the
**same** one. Our `synchronized(this)` is the extra lock. Fixed by reading the guard under
the list monitor and running the reload outside it, which is the shape `loadAllSettings`
already uses.

**The rule: never hold `LangStore.languages` while taking any other lock.** Verified by a
scan of every `synchronized(LangStore.languages)` block for a nested `synchronized(this)` —
none remain.

## The speak loop read UNFILTERED (2026-08-21) — and AutoTTS's four dead branches
`onDone`'s next-chunk step had only ever been skimmed. Read in full this time, along with
`f0` (loadVoice) and `R`/`S`/`V`. **Everything matched; no behaviour was missing.** What the
read did produce is the reason our code looks thinner than AutoTTS's in two places, which is
worth keeping so nobody "restores" the difference.

**`R`/`S`/`V` — again, the names mislead. Read the fields:**
`R(lang)` → `f.e` = **pitch**, `S(lang)` → `f.c` = **speed**, `V(lang)` → `f.d` = **volume**.
The speak step then does `rate = requestRate/100 * S(lang)/100`,
`pitch = requestPitch/100 * R(lang)/100`, `volume = requestVolume * V(lang)/100`. Ours
matches, and so does the bundle handling: copy `requestParams`, remove
`pitch`/`rate`/`language`/`country`/`variant`/`voiceName`/`utteranceId`, additionally remove
`streamType`/`audioAttributes` when strip-audio-attributes is on, and put `volume` only when
it is non-zero. `setUsage(11)` + `setContentType(1)` is the force-accessibility path, applied
once per engine.

**The dual next-chunk error codes are exactly ours:** type 1 → `endSynthesis #2`, types
2/3/4/5 → `#3`, and the auto/Google path → `#4`. Checked against the decompile, not assumed.

### AutoTTS dead code — FOUR pieces now. Do not port any of them.
1. **`d0`'s `n3 == 1` and `n3 == 2` branches.** `onIsLanguageAvailable` returns only `0` or
   `-2`, so only `n3 == 0` runs.
2. **`c3.k.K2(...)`** returns `true` on every path, so `if (!K2(x)) continue` never skips.
3. **`onDone`'s mix/multilingual re-detect**, and
4. **its type fallback** (`1→P 2→Q 3→K 4→M 5→O`), both after the `Q(lang)` engine check.

3 and 4 are dead for the same reason, and it is worth stating precisely. `c3.e0` has two
constructors and only one sets a type:

    e0(String s, int n)    { a = s; b = n;  c = "";  }
    e0(String s, String t) { a = s; b = -1; c = t;   }

**Every** chunk AutoTTS puts in `R` for mix and multilingual uses the **second** — the
locale-span objects out of `e0.g`, `new e0(text, K/M/O)`, and `new e0(run.c, lang)` alike. So
`R.get(0).a()` is **always −1** there: none of the cases 1..5 can match and the language is
used unchanged, which is what ours does directly. The same −1 kills the re-detect, because
`.b()` is a non-empty language string for every one of those chunks, so neither `isEmpty()`
nor `equals("unknown")` can fire.

That is why `LangStore.engineFor(nextLang, modeInt)` in our mix/multilingual next-chunk step
**discards its result on purpose** — it mirrors `Q(lang)` whose only consumer is the dead
fallback. The call now carries that explanation inline.

**`loadVoice` = `f0`, verified line for line:** dedicated-and-not-google delegates to
`loadVoiceDedicated`; an empty package means "keep the last one", otherwise it becomes the
last one; the package is matched with `-` and `_` stripped and the engine must be in state 2;
an empty variant with a stored voice name goes to `loadVoiceOriginal`; and the
"Do nothing!" short-circuit fires when the current voice's iso3 language matches **and**
(its iso3 country matches **or** the requested country is empty) **and** the voice name
equals the variant.

## The whole service algorithm audited against 5.7.7.26 (2026-08-21)
Not a version diff this time — **AutoTTS's algorithm as it stands, method by method,
against ours.** All **66** methods of `AutoTtsService` were inventoried and mapped. Every
one has a counterpart except the three licence methods (`K`, `Y`, `n0`), which are the
deliberate carve-out. **No missing algorithm was found.**

**The 5.7.7.26 helper letters, derived by reading the return expressions — the obvious
guess is WRONG, so use this table:**

| method | returns | ours |
|---|---|---|
| `Q(lang)` | engine package, `"com.google.android.tts"` when mode 3 | `LangStore.engineFor` |
| **`T(lang)`** | **`f.h` = the VARIANT** | `LangStore.variantFor` |
| **`U(lang)`** | **`f.g` = the LOCALE TAG** | `LangStore.localeFor` |
| `R`/`S`/`V(lang)` | speed / volume / pitch | `speedFor` / `volumeFor` / `pitchFor` |
| `o0(Locale)` | engine package for a locale, **three passes** | `findEngineForLocale` |
| `d0(l,c,v)` | the body of `onLoadLanguage` | `onLoadLanguage` |
| `k0`/`t0` | the keep-alive silence loop | inline in `onSynthesizeText` |
| `O(cb,n)` | "endSynthesis #n" + `done()` | `startAndFinish` |
| `P()` | reload guard | `reloadLanguagesIfMissing` |
| `s0()` | push language sets | `pushLanguageSets` |

`T` and `U` both skip an entry whose **`f.f`** (engine) is empty or `"disable"`, or that is
disabled — note the gate is `f.f`, not the `f.j` package list.

**Verified equal, so do NOT re-derive:**
- **`onLoadLanguage`**: locale = `U(lang)`, engine = `Q(lang)`, variant = the passed one or
  `T(lang)`; if the engine is empty both fall back to the **auto-mode language**. Then parse
  the locale tag, and if its iso3 matches, load that voice and update the last engine;
  otherwise fall back to `Locale(lang)` with `o0(...)`. Ours is line-for-line this.
- **`d0`'s `n3 == 1` and `n3 == 2` blocks are DEAD.** `onIsLanguageAvailable` returns only
  `0` or `-2` (`contains ? 0 : -2`), so only the `n3 == 0` path can ever run. Do not port
  the country/variant comparisons in the other two — they are unreachable.
- **`o0` has three passes**: lang+country+variant, then lang+country, then lang alone; each
  guarded by `parts.size != 2 && != 3` and returning `""` if the locale will not parse.
  `findEngineForLocale` is a byte-for-byte port.
- **Keep-alive**: `l0 = new byte[32]`, `callback.start(16000, 2, 1)`, feed in
  `getMaxBufferSize()` chunks, stop when `audioAvailable != SUCCESS`, `wait(100)` between
  rounds. Ours matches including the buffer size.
- **The TTS API surface is identical**: `onGetLanguage` returns one element, the device
  iso3; `onGetVoices` builds `Voice(name, Locale(name), 400, 100, false, HashSet())` from
  `n.i(null, true)`; `onIsValidVoiceName` is `contains ? 0 : -1`; `onIsLanguageAvailable` is
  `contains ? 0 : -2`; `onGetDefaultVoiceNameFor` just returns the language code;
  `onLoadVoice` stores the name, parses it and defers to `onLoadLanguage`.

## Voices and Languages tabs audited (2026-08-21) — NO gap, do not re-audit
`fragment_voices.xml` and `fragment_languages.xml` are **byte-identical** between 5.7.7.18
and 5.7.7.26. In fact the whole resource tree differs in exactly four places, and all four
are already ported:

    layout/fragment_advanced.xml    the Group size row and the Information section
    values/ids.xml                  +app_build_number  +app_version  +smart_number_reading_group
    values/strings.xml              +app_build +app_information +app_version
                                    +smart_number_reading_group_size, and
                                    smart_number_reading_description reworded
    values/public.xml               the id/string numbering that follows from those

**So there is no 5.7.7.26 UI feature we do not have.** That closes the question.

The two tab builders were then extracted from `c3/k.java` in both versions and
structurally diffed. **The Voices builder differs in exactly three ways** — the
`synchronized (c3.n.c)` wrapper, an early-return restructure of the mode-0 branch (same
behaviour), and the Test `try`/`catch`. **The Languages builder in two** — the same
`synchronized` wrapper, and `q0 = false` at the end (the "Show selected" filter resets on
rebuild; ours starts fresh every time the Activity is created, so it already matches).

**Verified equal to AutoTTS, so do NOT re-derive:**
- **Slider maxima**: Speed `setMax(500)`, Volume `setMax(100)`, Pitch `setMax(200)` — ours
  are 500 / 100 / 200, and the floor of 10 matches `P1()`.
- **Default button** = `c3()`: sets speed, volume and pitch all to 100.
- **Dedicated engines** is enabled exactly when `T != 0 && T != 3`, i.e. disabled in none
  and google — ours is `readingMode != "none" && readingMode != "google"`.
- **The Voices language list**: dual/none → `n.h()`; auto/mix/multilingual → `n.i(null,
  false)`; google → `n.i("com.google.android.tts", false)`. `n.i` skips disabled. Ours is
  `voiceLanguageLabels`, same three branches.
- **The variant list** (`b3()`) puts the saved variant first and then
  `Arrays.sort(arr, 1, n4 - 1)` — which sorts `[1, n4-1)` and therefore **leaves the last
  entry unsorted**. Ours carries the identical off-by-one on purpose.
- **`Z2()`** builds `[AutoTTS:pkg:locale:variant]` + sample, or the "Sorry. Sample text for
  language X is missing." line — ours is `speakTest`, same shape.
- **Languages list source**: `n.l(pkg)` labels, `n.j(pkg)` codes, `n.k(pkg)` checked, with
  `pkg = "com.google.android.tts"` unless the mode is 2/4/5. Ours matches, including the
  google filter.
- **Select all**: ticks the FILTERED view but clears `disabled` on the WHOLE list, then
  `n.y()`. **Clear all**: unticks the filtered view, disables everything, re-enables and
  re-ticks the required languages, then `n.y()`. Ours matches both, quirk included.
- **A required language cannot be unticked** — the row is forced back on. Ours does the
  same in `onRowToggled`.
- `c3.k.K2(...)` **always returns true** on every path, so `if (!K2(x)) continue` never
  skips anything. Do not try to reproduce it as a real test.

## The 5.7.7.18 → 5.7.7.26 sweep is COMPLETE (2026-08-21) — do not redo it
5.7.7.18 was re-decompiled with the **same** CFR flags as 5.7.7.26 (standard for the tree,
`--ignoreexceptionsalways` for the four classes the standard flags cannot do) and **every**
`.java` in `com/vnspeak/autotts` and `c3` was compared with identifiers, literals, block
labels and casts normalised away, so only real structure and real string literals survive.
Script: `tools/autotts/cmp_versions.py`.

**Result: 14 files differ at all, and only these five carry a behaviour change.**

| file | change | state |
|---|---|---|
| `c3/d0.java` | digit grouping, clock-time guard, `:` | ported |
| `c3/n.java` | `synchronized` accessors, group-size pref | ported |
| `c3/k.java` | Group size spinner, Information section, **Test try/catch** | ported |
| `clsCLD2.java` | normaliser `a()`/`b()`, aggregate `f()` | ported |
| `AutoTtsService` | **new `P()`**, `"Languge"` → `"Language"` at 7 of 9 sites | ported |

**Everything else is CFR noise and must not be re-investigated:** `c3/d`, `c3/e`, `c3/e0`,
`c3/g0`, `c3/l0`, `c3/p`, `a.java`, `CheckVoiceData`, `NewSettingsActivity` differ only in
how CFR named locals, declared them, or placed casts. `c3/e.java` was checked harder because
it holds the ISO tables — both versions carry the **same 40** `{"xx","yyy"}` pairs and the
same `put()` pairs, compared as sorted sets.

**The last two, ported here:**
1. **`AutoTtsService.P()`** — first thing in `onSynthesizeText`, after the opening log:
   `synchronized (c) { if (!w || c.isEmpty()) { log("languages missing at point of use -
   reloading"); e0(); } }`, where `w` is set at the end of `e0()`. Ours is
   `reloadLanguagesIfMissing()` with a `languagesLoaded` flag; it calls `pushLanguageSets()`
   because `e0()` ends with `s0()`. Before this we loaded once in `onCreate` and never looked
   again, so a service that started before the scan had written anything kept an empty list
   for its whole life.
2. **The Test button gained a try/catch.** 5.7.7.18 was `onClick { Y2(); }`; 5.7.7.26 is
   `try { Z2(); } catch (Exception) { Toast "Test unknown error" }`. `speakTest` reaches into
   a `TextToSpeech` that may already be dead, and the settings screen used to go down with it.

## The native detector was read AGAIN, instruction by instruction (2026-08-28)
The owner asked for a complete sweep of anything AutoTTS has that we do not, detection
first and in the finest detail. `getLanguageSpans` (**0x65392c**), its span emitter
(**0x653e90**), `setLanguageHints` (**0x653588**), `getLanguage` (**0x6523c8**) and both JNI
wrappers were disassembled and compared line by line. Most of it matched — the script
ladder, the 26-entry jump table and all nineteen fixed languages, the 1024-byte cap and its
continuation back-off, `kMaxSpans` = 128, the merge test, the cap-stretch, the clamp in the
wrapper, the CLDHints layout at both sites, and the 48 `{script, language}` pairs, which were
decoded from **0x62f924** and matched entry for entry against `kScriptLangPairs`.

**Five things did not, and all five are now fixed. They are written up in
`docs/INVARIANTS.md` #20 with the instruction listings; do NOT re-derive them.**

1. **Script 0 falls back to the LATIN language, not to `"un"`.** A run of digits,
   punctuation, spaces or emoji is named after the first enabled Latin language whenever any
   hint is set. This is the one that decides the voice of every bare number.
2. **The CLD2 answer filter tests FOUR candidates** — the summary, then `language3[0]`,
   `[1]`, `[2]`. Rank 0 is not a repeat of the summary: `CalcSummaryLang` returns a different
   language on its English and FIGS boilerplate rules and `UNKNOWN_LANGUAGE` when the top
   language covers under 26%.
3. **`setLanguageHints` skips a code outside 1..7 characters** rather than truncating it, and
   stops at 64. The CLD3 hint list is now built from the same accepted codes.
4. **An ASCII letter means Latin; anything else means "keep the current script."** Ours had
   the ternary inverted. Reachable through overlong UTF-8, which JNI produces for U+0000.
5. **`c3.n.f` is ONE `HashSet` for the life of the process.** `clear()` never shrinks the
   table, and that order decides which 64 codes survive the cap in 3.

**`N` and `O` are two DIFFERENT end-synthesis helpers, and the map only ever named `O`.**
`N(cb, n)` starts the callback if it has not started and finishes it if it has not finished —
no log, no stop flag — and is what `onSynthesizeText` calls (numbers 1, 2, 4, 5, 7, 9, 10, 12,
13). `O(cb, n)` logs `"endSynthesis #n"`, sets the stopped flag and notifies, and calls
`done()` **only if the callback has already started**; it is what the utterance listener
calls. `startAndFinish` is `N`; the listener sites inline `O`. Checked site by site.

**A literal-by-literal diff of every AutoTTS class against ours** (`AutoTtsService`,
`clsCLD2`, `c3.n`, `c3.d0`, `c3.k`, `c3.u`, `c3.v`, `c3.g0`, `c3.p`, `c3.d`, `c3.b0`,
`c3.f0`, `c3.a0`, `c3.w`, `c3.f`, `c3.m`) found the remaining gaps, all log-only, all now
matched: `s0`'s three lines, `onCreate`'s version name and code, `"Load voice original"`,
the `"<want> vs <have>"` locale line, `"Check voice 1"`, `"Keep-live activated"`, and the
`stopAllTts` / `onStop` orderings. **`"Current engine: "` names the wrapper about to speak**
(`f.get(d).e()`), not a resolved preferred package — resolving one meant a whole
`getEngine4Language` block in the log for every chunk that AutoTTS never emits.
`c3.f0`'s sample-text table was compared key by key: **184 iso3 entries, identical**. Its
other 156 entries are keyed by **iso2** and are unreachable — both callers pass an iso3.
**That last clause said they were "deliberately not carried" and it was FALSE until
2026-09-16** — the key sets were identical at all 340. They are dropped now; see
"THE SAMPLE TEXT" below.

## The DETECTOR lives in `libcld2.so`, and it was read there (2026-08-25)
The user reported it from the device: **mix mode, non-Latin preferred language Hindi, and
numbers were being spoken in Hindi.** Correct report. The cause was not in any `.java` file —
`clsCLD2`'s three natives are the whole story, so `lib/arm64-v8a/libcld2.so` was disassembled.
**Three findings, all now ported. Do NOT re-derive them; re-read this section instead.**

**Extract and disassemble like this:**

    unzip -o AutoTTS_5.7.7.26.apk 'lib/arm64-v8a/*'
    llvm-objdump -T lib/arm64-v8a/libcld2.so | grep -i "getLanguage\|Java_"
    llvm-objdump -d --start-address=0x65392c --stop-address=0x653e90 lib/arm64-v8a/libcld2.so

The four functions that matter: `getLanguageSpans` **0x65392c**, its span emitter **0x653e90**,
`setLanguageHints` **0x653588**, `getLanguage` **0x6523c8**.

### 1. Script 0 is its own case: `"un"` and `latin = TRUE` — THE number-in-Hindi bug
`getLanguageSpans` dispatches on the script through a **26-entry jump table at 0x62f8f0**
(`cmp w3, #0x19 / b.hi` sends anything above 25 straight to CLD2). Decoding all 26 entries:

| script | target |
|---|---|
| 0 | 0x653ef0 — **its own case** |
| 1–6 | 0x653fbc — the CLD2 detect path |
| 7 | `"el"` |
| 8–25 | the eighteen fixed languages, **in our exact `SCRIPT_FIXED_LANG` order** |

and script 0's case is

    653ef0: mov  w20, #0x1        ; latin = TRUE
    653ef8: adrp x19, <"un">      ; language = "un"
    653f08: b.lt 0x6544c0         ; ONE PAST the cset below
    6544b8: cmp  w3, #0x1
    6544bc: cset w20, eq          ; latin = (script == 1)

so it never runs CLD2 **and never runs that cset**. `w20` really is the latin field — the
append compares it with `ldur w8, [x23, #-0x8]`, the fourth member of the 24-byte span struct
whose other three are offset, bytes and the language pointer.

A run made only of **digits, ASCII punctuation, spaces or emoji** classifies as script 0,
because the ASCII branch only sets a script for A–Z/a–z and the code-point classifier answers
"keep the current script" for everything else. The caller resolves such a span with
`run.b ? P : Q`, so **AutoTTS speaks a bare number, a bare punctuation run and a bare emoji
with the preferred LATIN language.** Ours detected it, got "un" anyway, and left latin false —
sending every one of them to the preferred NON-Latin language. That is every standalone number
a screen reader announces: a battery level, a list position, a time, a percentage.

Script 0 can only be the **single final span** of a text in which nothing was classified: the
two mid-text emits fire on `curScript >= 2` and on `curScript != 0 && stringClass != curScript`,
and neither can pass 0. Dual mode is unaffected (`d0.t`'s type picks the language, no detection).

### 2. `setLanguageHints` builds TWO per-script tables, and CLD2 is steered with them
`clsCLD2.i(n.f)` → `nativeSetLanguageHints` is all the Java side does with the list. The native
side stores the codes lowercased, at most 64, **and then derives**:

    653758: adr x25, 0x6984c0        ; scriptLanguageHint[40]
    653760: adr x26, 0x698560        ; scriptLanguageFallback[40]
    653778: stp q1, q1, [x25]        ; both filled with 26 = UNKNOWN_LANGUAGE
    6537f0: adr x8, 0x62f924         ; 48 {script, Language} pairs
    65386c: hint[script] = lang ; count[script]++ ;
            if (fallback[script] == 26) fallback[script] = lang
    653898: any slot whose count != 1 -> hint back to 26

So the per-script **language hint** survives only where **exactly one** enabled language uses
that script; the **fallback** is the first enabled language that does, in table order. The 48
pairs cover the six scripts CLD2 is asked about — Latin, Cyrillic, Arabic, Devanagari, CJK,
Bengali — and are transcribed verbatim into `kScriptLangPairs`.

`getLanguageSpans` then calls CLD2 with **no content-language hint at all**:

    65400c: stp xzr, xzr, [sp,#0x30]      ; content_language_hint = NULL, tld = NULL
    653fec: mov w10, #0x17                ; encoding_hint = 23 = UNKNOWN_ENCODING
    654030: ldr w9, [0x6984c0+script*4]   ; language_hint = the per-script one
    654070: bl ExtDetectLanguageSummary(..., true, &hints, 0x4000, ...)

and **filters** the answer: `lang3[0]`'s code if it is one of the hints (0x654098); else
`lang3[1]` when it is a real language and `percent3[1] >= 1` (0x6542ac); else `lang3[2]` on the
same terms (0x654380); else `scriptLanguageFallback[script]` when that is not UNKNOWN
(0x654430); else `lang3[0]`'s code after all (0x654498).

Ours had passed the comma list as `content_language_hint` and kept the top answer — a
different selection, and the two disagree exactly on short or mixed runs.

### 3. `getLanguage` (the auto/Google window detect) differs in three smaller ways

    6523f0: ldr d0, [x11, #0xf20]     ; the 8 bytes are {0, 26}
    6523f8: add x10, x10, #0x80a      ; tld_hint = "", not NULL
    652404: ldrb w20, [x8]            ; is_plain_text = CLD2::FLAGS_plain
    652408: stp xzr, x10, [sp,#0x28]  ; content_language_hint = NULL

no content hint, an **empty** tld hint, **encoding_hint 0** (`ISO_8859_1`, not
`UNKNOWN_ENCODING`), and `is_plain_text` from **`CLD2::FLAGS_plain`** — a flag defined only in
CLD2's own test file, that nothing in the app ever sets, so **false**. It keeps `lang3[0]` when
the result is reliable and answers `"UNKNOWN"` otherwise, which we already did.

### 4. CLD3 must be level with CLD2 SITE BY SITE, not globally (2026-08-25)
The rule for the CLD3 row is "wherever CLD2 makes a detection, the switch must be able to put
CLD3 there instead". Once CLD2's real hinting was in, that had to be rebalanced **in both
directions**, because the two native sites are not the same:

| site | CLD2 | CLD3 |
|---|---|---|
| `getLanguageSpans` | per-script language hint, then filter the answer against the enabled list, then the per-script fallback | top-3 filtered by the same list, **then the same per-script fallback** |
| `getLanguage` | **no hints and no filter** — `lang3[0]` when reliable, else UNKNOWN; `clsCLD2.d` does the `n.n()` test and the script-family fallback | `FindLanguage()`, kept when reliable, else UNKNOWN — **no filter** |

So `cld3DetectRaw` takes a **`useHints`** flag: `true` at the span site, `false` at the window
site. Filtering at the window site took the decision away from `clsCLD2.d` and made the two
detectors answer differently for the same text; missing the per-script fallback at the span
site made CLD3 return a language the user has not enabled, which the engine check then sent to
`P`/`Q`. Both are voice changes, not cosmetics. **Do not "simplify" the flag away.**

**The third thing that table implies, and which was MISSING until 2026-08-27: reliability.**
Both arms of `detectWindowLang` answer `"UNKNOWN"` when the detector is unsure. The span site
passed **`nullptr`** for `cld3DetectRaw`'s `reliableOut` and used the answer regardless. Found
from a device log: with CLD3 on, the Latin name `"MEET Choudhary "` was spoken by the **Hindi**
voice, while CLD2 read the same utterance in English — identical chunking, only span 0's
language differed. CLD3 answers `hi` there with `is_reliable = 0`, `p = 0.495`; its own top-3
loop rejects that candidate for exactly that reason, and then the fallthrough to
`FindLanguage()` returned it anyway. Hindi being enabled, `isHinted` accepted it and the
per-script fallback never ran. The span site now asks for the flag and treats unreliable as
`"un"`, so the fallback resolves the span to the language its script implies. Proof and
negative test: **`tools/verify/cld3span/run.sh`**, which links the real core against CLD2 and
CLD3 and starts a JVM for a genuine `JNIEnv`. Recorded as INVARIANTS #16.

**The fourth thing, and it is now DONE too (2026-08-27): the answer must belong to the span's
own script.** CLD2 gets that free — its per-script hint goes **into** the detector — while the
CLD3 arm can only reject afterwards, against a flat enabled list that knows nothing about
script. So a reliable `sr` or `ja` won a Latin span merely because Serbian or Japanese was
enabled. `scriptOfLanguageCode` looks the answer up in the same 48 `kScriptLangPairs` and the
span site rejects it only when the table places it under a **different** script; **`-1` means
"not listed" and is ACCEPTED**, because those 48 pairs are not a full classification (Latin
lists 24 languages and no Catalan; CJK has no Korean at all), so "absent" must never mean
"wrong".

Measured over 536 Latin strings from the reported log plus the app's own literals, first with
the reliability fix alone and then with both: `{eng,guj,hin}` 0 → **0**, `{en,ru,uk,bg}` 1 → **0**,
`{en,ja}` 4 → **0**, `{en,zh,ja,ko}` 4 → **0**, `{en,sr}` 19 → **0**, `{en,ja,sr,ru,zh}` 23 → **0**.
The other direction was checked as well — 18 non-Latin lines across seven enabled sets, 0
disagreements — so rejecting wrong-script answers did not start rejecting right ones. The
reporter's own set was already 0 because CLD3 never reliably answers bare `hi`/`gu` for Latin
text (it answers `hi-Latn`, which `isRomanisedTag` drops); it was closed anyway because the
enabled-language list is something the user changes. Both halves are covered by
`tools/verify/cld3span/run.sh` and INVARIANTS #16, each negative-tested.

**Verified equal in the same read, so do NOT re-audit:** the ASCII branch
(`and w8, w9, #0x5f`, `sub #0x41`, `cmp #0x19`, `b.hi` — non-letters change nothing);
`latin = (script == 1)` for every script other than 0; the 1024-byte detect cap and its
continuation-byte back-off; `kMaxSpans` = **128** (`mov w3, #0x80` in `nativeGetLanguages`);
the merge-with-previous test (contiguous **and** same latin **and** same language) and the
cap-stretch; and `SCRIPT_FIXED_LANG`, which matches the jump table's scripts 7–25 exactly.
The `"XXKNOWN"` early return in `nativeGetLanguages` is the licence gate — carve-out, not ported.

## EVERY language-list rebuild must push the sets (2026-08-25)
AutoTTS keeps one invariant with no exception: wherever the list is rebuilt, `s0()` runs in
the **same** block.

    synchronized (c3.n.c) { c.clear(); c.addAll(c3.n.g(...)); AutoTtsService.s0(); }

All eleven sites: `c3/k.java` **252, 300, 346, 370, 410, 1299, 1482, 1844, 1853**,
`AutoTtsService.e0()` at **898**, `NewSettingsActivity` at **483**. `s0()` recomputes `c3.n.f`
from the **live** list — every entry that is not disabled and whose engine is neither empty nor
`"disable"`, mapped through `c3.e.b` — and hands it to `clsCLD2.i` → `nativeSetLanguageHints`,
which is what builds the two per-script tables the native detector steers by. **A rebuild that
does not push leaves the detector hinting at the previous list.**

Two of ours did not, and both are now fixed:
- **`EngineFinder.finalizeScan`** — the startup scan, whose counterpart is
  `NewSettingsActivity:483`. Before this, the detector kept whatever the list held *before* the
  scan; on a first run, nothing at all.
- **`LanguagesActivity`** — rebuilds with `onlyEnabled = false` on open, exactly what
  `c3/k.java:1299` does before its `s0()`.

The other two (`ModesScreen.rebuildLanguagesFor`, `LanguagesVoicesViews.refreshModeLanguages`)
already did. **Any new rebuild site must call `EasyVoiceTtsService.pushLanguageSets()`** — the
full `s0`, not `pushDetectSetsOnly`, which stays the per-utterance call.

A mere **toggle** does not push: AutoTTS's select-all / clear-all / row tap change `f.i` and
call `n.y()` (persist) only, with no `s0()`. Ours matches; do not "fix" that either.

**`c3.n.g` itself was read against `rebuildFromScan` in the same pass and matches statement for
statement** — the mode-3 Google package filter, dedup by **display name**, the `_volume`/
`_pitch`/`_speed` defaults of 100 and `_variant` of `"*Default"`, the `iso3` → `engine#locale`
split on `#` needing at least 2 parts, the required-language re-enable and its conditional
`n.y()`, the `onlyEnabled` gate, the repeat-name branch adding the package to the entry with
the matching **iso3**, and the sort by `Collator` over the NFD-normalised, `\p{M}`-stripped
display name. The one deliberate difference is the `_disabled` default (ours `true`, theirs
`false`), which is the 2026-08-19 user request.

## The script-family fallback is PROVEN equal to `a.java` (2026-08-25)
`a.e(cp, n.f)` is what `clsCLD2.d` falls back to when the detector's answer is not an enabled
language, so it decides the voice for auto and Google mode more often than the detector does.
It was checked by **measurement**, like the segmenter: `com/vnspeak/autotts/a.java` was lifted
into `tools/verify/scriptfamily/java/ScriptFam.java` and swept against our `familyLangForCpFiltered` /
`familyForCp` over **all 1,114,112 code points**, for **45 enabled-language sets** — one per
script family, the full Latin set, fifteen hand-picked mixtures and thirty random realistic
ones. Both the resolved language and the **unfiltered family, primary plus members in
iteration order**, come out identical everywhere.

    tools/verify/scriptfamily/run.sh          # both sweeps, one command

**THE HARNESS TRAP, and it invalidated the first run: `HashSet` iterates differently on
Android than on the JDK the harness runs.** Android's libcore keeps the classic
OpenJDK 8–17 constructor

    public HashSet(Collection<? extends E> c) {
        map = new HashMap<>(Math.max((int)(c.size()/.75f) + 1, 16));
        addAll(c); }

while **JDK 19 replaced it** with `HashMap.newHashMap(c.size())`, i.e. `ceil(size/0.75)`. For a
**12-element** family that is capacity 17 → table **32** on Android but 16 on JDK 19+, and the
two orders differ:

    Devanagari, table 32 (Android):  hi,new,mr,kok,bh,bho,awa,sa,mai,ne,raj,hne
    Devanagari, table 16 (JDK 21):   hi,new,mai,mr,kok,bh,ne,bho,awa,raj,sa,hne

Only the two 12-member families — Devanagari and the digit family — are affected, and the
order is exactly what `a.f` and `clsCLD2.d` walk to pick a language, so it is not cosmetic.
**Our C++ was right and the harness was wrong**: `ScriptFam.java` now routes every
`new HashSet<>(Arrays.asList(...))` through an `androidSet()` helper that restores the Android
form. **Any future Java harness that compares collection ORDER must do the same.**

**Verified equal in the same sweep, so do NOT re-derive:** `a.b`/`a.d`'s code-point ranges and
their order; every family in `a.a()` — primary, members and script name; `a.c`'s eighteen
`bl…` script-presence flags and the order it tests them in; `a.f`'s "return unchanged when the
primary and every member are enabled, otherwise keep what is enabled, and take the original
primary if it survived or else the first kept member in HashSet order"; and `a.e`'s
`set == null || set.isEmpty() ? d(cp) : c(cp, set)` gate, which our
`enabled.empty() ? familyLangForCp(...) : familyLangForCpFiltered(...)` mirrors.

**One difference exists and is unreachable.** For the punctuation, symbol, maths and emoji
ranges AutoTTS returns the `"zz"` family (`t`, `w.get("emoji")`, `w.get("math")`) and lets the
caller filter it, while ours answers `""` directly. They differ only if `"zz"` is itself an
enabled language — and `n.f` is built from `IsoCodes.toIso2(entry.iso3)` over scanned
languages, so it can never contain `"zz"`; `n.n("zz")` is false as well. Every one of the 45
realistic sets agrees; only a hand-made `{"xx","zz"}` set separates them.

**`c3.e` (the ISO map) was read line for line against `IsoCodes.kt` in the same pass** — same
two tables, same `Locale.getISOLanguages()` seeding, same order of the five fix-up passes
(iso2→terminological, bibliographic→iso2, the heb/ind/yid puts, the Chinese variants, the
no-iso2 codes), and `e.a`/`e.b`/`e.c` match `normalizeTag`/`toIso2`/`toIso3` statement for
statement.

## The segmenter is PROVEN equal to `d0.t` — 163,296 cases (2026-08-25)
The reading flow was checked by **measurement**, not by reading. `c3/d0.java`'s `t()` was
lifted out of the 5.7.7.26 decompile into a standalone Java program in
`tools/verify/segmenter/java/` — the whole class, with only `n.e`, the `AutoTtsService` statics and
`clsCLD2.a/b` stubbed — and the same inputs were run through it and through our
`buildMixChunks` (`tools/verify/segmenter/cpp/`), chunk list against chunk list.

**Rebuild it like this** (both harnesses read the same TSV on stdin and print
`type:'text' | type:'text'`, so `diff` is the whole test):

    tools/verify/segmenter/run.sh             # generates the cases, builds both, diffs
    TSV columns: mode numMode puncMode emojiMode inFlow smart group dualLang mixNonLat deviceIso3 hints text

CFR's output does **not** compile; five methods had to be re-transcribed by hand because CFR
reuses one local for two types (`a`, `e`, `f`, `g`, `r`) and `t()`/`clsCLD2.b` need their
declarations widened to `Object`. Every departure is listed in `tools/verify/segmenter/java/README.md`.

**The battery**: 189 texts × 16 number/punctuation/emoji mode triples × 6 flag sets
(punctuation in flow on and off, smart numbers off and on at group 1/2/3) × dual, mixed and
multilingual × 3 device/dual/non-Latin configurations × 7 hint lists. Texts cover Latin,
Devanagari, Arabic, Chinese and Cyrillic; ASCII, Devanagari, Arabic-Indic and full-width
digits; phone shapes, clock times, decimals, thousands separators, currency; emoji including
ZWJ sequences, skin tones, keycaps and flag pairs; the danda; bidi controls; maths-bold,
script, circled, superscript and full-width letters; every Java whitespace class from U+001C
to U+3000 in leading, medial and trailing position; and smart-number keywords in English,
Hindi, Urdu, Persian, Russian, Chinese, Japanese, Korean and Thai.

**So the whole of `d0` is now verified, not argued**: `b`/`c`/`d` (the punctuation, emoji and
number splits), `e` + `p` (keyword matching and the CJK/Thai boundary exemption), `f`/`g` (the
24- and 48-character context windows), `h`/`i`/`k` (neighbour typing), `j` (segment typing),
`l`/`m`/`n`/`o` (the four predicates), `q` (bidi strip), `r` (phone shape), `s` (digit
grouping) and `t` itself — plus `clsCLD2.b`'s normaliser and both merge passes.

**ONE input disagreed, and it was a real bug.** `d0.k`'s two scans return the first type that
is not 3, 4 or 5 — and **type 0, all whitespace, IS such a type**. `k()` reads that 0 as
"nothing found", falls through to the forward scan, meets the same 0 and answers 0 again, so
the segment takes the **neutral** type. Ours treated 0 as "keep looking" and walked past it.

    " 123 Hello", dual mode, device language == the dual language
        AutoTTS   0:' ' | 2:'123 ' | 1:'Hello'
        ours      0:' ' | 1:'123 Hello'

Type 0 survives the first merge **only at index 0**, because every later whitespace segment is
absorbed by the run before it. Index 0 can be whitespace because `trim()` strips nothing above
U+0020: a leading **U+00A0, U+2007, U+202F or U+FEFF** is still there when the collapse turns
it into a space. `surroundingType` is now a one-for-one port of `d0.i` / `d0.h` / `d0.k`.

**`n7` is NOT the licence argument — it is the neutral type.** `t(text, n3, n4, n5, n6, n7)`
tests `n6 == -1 || n7 == -1` and then **overwrites both**: `n6 = AutoTtsService.T` and
`n7 = 2`, dropped to 1 unless (mode 1 and device iso3 == `I`, the dual language) or (mode 4/5
and device iso3 == `Q`, the mix non-Latin language). Anywhere below that line, `n7` means
1 or 2. An earlier note here read it as `j0` = 0; that was wrong.

**Three more differences came out of reading the callers beside it, all fixed:**
- `detectLanguageAggregate` totals into a plain `HashMap`, as `clsCLD2.f` does. Both
  best-so-far scans replace only on a strict `>`, so an exact tie is settled by whichever
  entry `entrySet()` yields first — HashMap's bucket order, not insertion order. Kotlin's
  `HashMap` **is** `java.util.HashMap`, so the same keys inserted in the same order now
  iterate in AutoTTS's sequence. Do not "improve" this to a `LinkedHashMap`.
- the mix and multilingual branches no longer skip a detected run with empty text; AutoTTS
  adds every element `clsCLD2.e` returns, and the skip was unreachable anyway.
- **a `U+001E` in the text silently lost the rest of the utterance.** `processDirect` packs
  the chunks as `type \x1F kind \x1F lang \x1F text` with records joined by `\x1E`.
  U+001C–U+001F are `Character.isWhitespace`, but AutoTTS's collapse is `replaceAll("\\s+",
  " ")` and Java's `\s` is only `[ \t\n\x0B\f\r]` — so a U+001E survives the collapse there
  and here alike, and then split one record in two, leaving a half with three fields that the
  Kotlin dropped. `packField` / `decodeChunkText` escape the three characters now.

**Verified equal in the same pass, so do NOT re-audit:** the mix and multilingual span gate;
the type 3/4/5 → specific-language mapping; `languageForDetectedRun` against `c3.e.c` →
`run.b ? P : Q` → engine check → `P`/`Q`; the auto/Google chain `clsCLD2.d` →
`clsCLD2.f` → `c3.e.c` → `H`; dual's type table (1→`eng`, 2→`I`, 3→`K`, 4→`M`, 5→`O`, and
**type 0 → "eng" with no language load at all**, first chunk and next chunk alike);
`splitByLocaleSpans` against `e0.g` down to `getSpans(0, len - 1)` and the `end + 1` step;
and the mix first-chunk preflight, whose re-detect and two type fallbacks are dead because
every chunk there carries a language and a type of −1.

**`parts[1]` (the `kind` field) is dead payload** since `languageForSegmentKind` was removed.
The Kotlin branches on `parts[0]`, the type `d0.t` resolved. Left in the wire format on
purpose; do not start reading it again.

**The smart-number keyword set is cached FOR THE LIFE OF THE PROCESS, deliberately.**
`d0.j` is a `static volatile HashSet` assigned in exactly two places — `null` in the static
initialiser and the built set in `a()` — and **nothing in the whole app ever clears it**. So
AutoTTS builds the keyword list from whatever `c3.n.f` held at the first utterance with smart
numbers on, and keeps it. Our `smartNumberCacheValid` does the same. Changing the enabled
languages afterwards does not change the keyword list, in AutoTTS or here; that is not a bug
to fix. (There used to be a `smartNumberCachedHints` beside it, written once and never read —
a leftover from a design where a hint change invalidated the cache. Neither AutoTTS nor we
invalidate, so it was doing nothing; deleted 2026-08-26.)

## Per-mode DETECTION audited against 5.7.7.26 (2026-08-21)
`onSynthesizeText` was decompiled from **both** 5.7.7.18 and 5.7.7.26 with identical CFR
flags (`--ignoreexceptionsalways`) and compared after normalising the static letter shift.
The call profile is the same in both:

    c3.e.c(  4→4     clsCLD2.d(  2→2     d0.t(  3→3     e0.g(  3→3     onLoadLanguage(  9→9
    clsCLD2.f(  0→1   ← the only added call, already ported

so **the per-mode detection shape did not change in 5.7.7.26.** Only the log typo did:
`"Languge is not supported"` → `"Language is not supported"` — but only at **seven of
its nine sites**. The **auto/Google** branch (noexc line 1677) and the **mix** branch (1962)
still carry the typo in 5.7.7.26; the five dual sites, multilingual and the final path are
spelled correctly. Ours matches site by site. An earlier note here said the typo was simply
fixed, and a pass that "corrects" both remaining sites is a regression.

**How `d0.t` really works — this is the part that was misunderstood.** It takes the three
mode ints and **resolves them itself**, re-typing each number/punctuation/emoji segment:

| mode int | what `d0.t` does to the segment type |
|---|---|
| 3 "Specific language" | leaves it 3 / 4 / 5 |
| 0 "Auto language" | `d0.k(types, i, 0)` — nearest non-3/4/5 neighbour, **backwards first, then forwards**, else 0 |
| 1 "Primary" / 2 "Secondary" | sets the type to 1 or 2 |

Segments are then **merged by type**, and that merge is the whole point of modes 1 and 2:
the number joins the Latin run or the non-Latin run and is detected *together with it*.
The caller branches on the resolved type alone — `3 → K`, `4 → M`, `5 → O`, and **0, 1 and
2 all go to `clsCLD2.e`**.

**The gap that was fixed.** `buildMixChunks` already mirrors all of that, `surroundingType`
already is `d0.k`, and the chunk already carries the resolved language. But the Kotlin
branched on `kind` — which the C++ **re-derives** from the merged text with
`wholeSegmentKind` — and then applied the mode ints a *second* time in
`languageForSegmentKind`. `parts[0]` (resolved type) and `parts[2]` (resolved language)
were parsed and never read.

Applying the mode int twice is not a no-op. A lone number with `numberMode == 1`: AutoTTS
re-types it to 1 and detects it, and a pure-digit run has no cased letters so
`getLanguageSpans` leaves `curScript` at 0 and the span returns **`latin = false`**, so
`run.b ? P : Q` picks **Q**. Ours skipped detection and mapped mode 1 to the **Latin**
fallback **P**. Different voice, same text.

Mix and multilingual now branch on `parts[0]` and use `parts[2]`, exactly as AutoTTS does.
`languageForSegmentKind` is gone — it had no other callers.

**Verified already correct, do NOT re-audit:**
- **dual** already read `parts[0]`/`parts[2]` and never detects — which matches: AutoTTS's
  dual branch contains no `clsCLD2.e` at all, only a first-segment preflight
  (`1 → "eng"`, `2 → I`, `3 → K`, `4 → M`, `5 → O`).
- **mix vs multilingual differ on the locale-span gate, and ours matches both.** Mix: if the
  span's own language has no engine it falls back to **`H` (auto language)** and is still
  spoken as one span. Multilingual: an unknown/empty/engine-less language sends the span to
  **detection instead**, and the span's language is never overwritten.
- the detected-run fallback is `c3.e.c(run.a)`, then `run.b ? P : Q` when that is null, then
  `run.b ? P : Q` **again** if the engine is empty or `"Disable"` — ours is
  `languageForDetectedRun`, same three steps.

## The Modes tab, audited A to Z against 5.7.7.26 (2026-08-21)
`fragment_modes.xml` is **byte-identical** between 5.7.7.18 and 5.7.7.26, so the tab
itself did not change in the new release; this was a full parity audit, not a port.
Chain read: the layout, `c3/k.java`'s `onRadioButtonClicked`, `X2()`, `O1()`, `c3/w.a`,
`AutoTtsService.s0`/`e0`, and every id resolved through `public.xml`.

**THE VISIBILITY TABLE — write it down, it is not symmetric:**

| mode | Auto | Dual | Mixed | Multi | Reading | Common (locale spans) |
|---|---|---|---|---|---|---|
| none (0) | gone | gone | gone | gone | gone | gone |
| dual (1) | gone | **VIS** | gone | gone | **VIS** | **VIS** |
| auto (2) | **VIS** | gone | gone | gone | **GONE** | **VIS** |
| google (3) | **VIS** | gone | gone | gone | *never assigned* | *never assigned* |
| mix (4) | gone | gone | **VIS** | gone | **VIS** | **VIS** |
| multilingual (5) | gone | gone | gone | **VIS** | **VIS** | **VIS** |

**Auto hides the number/punctuation/emoji section** — that is deliberate in AutoTTS and
we already had it right. **Google assigns neither**, so on a freshly built tab both keep
the layout's `gone`; a per-mode screen like ours is always a fresh open, so that is the
behaviour to match.

**Verified identical, do NOT re-audit:** every spinner writes the right static
(`r0`→`H`, `s0`→`I`, `w0`/`y0`→**`P`**, `x0`/`z0`→**`Q`** — mix and multilingual really do
share one pair of statics, `t0`/`u0`/`v0`→`J`/`L`/`N`, `A0`/`B0`/`C0`→`K`/`M`/`O`); the
specific-language spinner shows only at mode 3; the four mode-int options are exactly
"Auto language" / "Primary language" / "Secondary language" / "Specific language"; the
language adapter is `n.l(pkg)`, which filters by engine package and **not** by disabled,
which is what `languageLabelsFor` does; `loadMode`'s `auto_mode` default of 3 falling
back to 0 when Google TTS is absent is byte-for-byte `c3.n.o`; and `setReadingMode`
writes the **static**, as `AutoTtsService.T = n` does.

**The Google radio is `android:visibility="gone"` in the layout and `setVisibility` is
never called on it anywhere** — AutoTTS never shows it either, only `setEnabled`. So our
skipping that row was already correct.

**Three gaps found and fixed:**
1. **`s0()` was not running on a UI rebuild.** AutoTTS calls `AutoTtsService.s0()` from
   **eleven** places — every radio, `X2`, `Y2`, and the service's `e0` — and `s0` pushes
   **both** the enabled set and `clsCLD2.i(n.f)` = `setLanguageHints`. Ours pushed hints
   only in `onCreate`; `refreshEnabledLangs` recomputed per utterance but called
   `setDetectSets` alone, so after a mode switch the native detector still held the hints
   from process start. Now `EasyVoiceTtsService.pushLanguageSets()` is the single
   companion implementation of `s0`, sends both, and is called from every rebuild site.
2. **Google mode showed the locale-spans switch.** `CommonSettings` is gone for mode 3.
3. **Google mode's settings were unreachable.** We skip the Google row, so no Settings
   button was drawn beside it — and an imported `auto_mode = 3` left the preferred-language
   spinner with no way in, while AutoTTS still shows it (its `AutoModeSettings` IS visible
   for mode 3). This was first answered by drawing the row while google was the mode in
   force. **That is REVERTED (2026-08-27, owner request): the row is never drawn.** The
   setting is not stranded, because `shownMode()` resolves a stored `"google"` to `"auto"` on
   open and writes it back, so google simply stops being the mode instead of becoming an
   unreachable one. See the UI-departures list, item 4.

**One AutoTTS bug copied on purpose:** in google mode the adapter is
`n.l("com.google.android.tts")` (filtered) while the selection index is `n.f(H)` — an
index into the **unfiltered** list — and `O1` writes back `c.get(position).b` the same
way. Ours has the identical off-by-filter. Do not "fix" it alone.

## 5.7.7.26 detection changes — ALL FOUR PORTED (2026-08-21)
The remaining items from `v5.7.7.26/ANALYSIS_5.7.7.26_delta.md`. Chain read in CFR
first: `clsCLD2.a/b/e/f`, `AutoTtsService.onSynthesizeText`'s auto branch (noexc
tree), `c3/d0.t`, `c3/n`'s accessors, plus the arm64 of `getLanguageSpans`.

1. **The Unicode normaliser is EXACT, and that was proved, not eyeballed.**
   `clsCLD2.a(int)` was extracted from the CFR source, compiled with `javac`, swept
   over all **1,114,112** code points, and the **1,062** mappings it produces were
   diffed against the same sweep of our `normalizeFancyCodepoint`. Identical — and
   re-checked a second time after the function was spliced into the real file.
   The transcription is mechanical; the only edit was adding `break;` to nine
   trailing `case N:` labels, which Java allows to be empty and C++ does not.
   **If that function ever needs touching, redo that sweep — do not hand-check it.**
   `isFancyTrigger` is `clsCLD2.b`'s scan moved from UTF-16 chars to code points:
   `n3 == 55349` and `n3 == 55356` are the lead surrogates `0xD835`/`0xD83C`, so
   they become U+1D400–U+1D7FF and U+1F000–U+1F3FF. Trail surrogates
   (0xDC00–0xDFFF) match none of the other ranges, so the two forms agree.
   Applied in the three places AutoTTS applies it: `buildMixChunks` between the
   whitespace collapse and the bidi strip (= `d0.q(clsCLD2.b(...))`), and in
   `detectLanguageRuns` / `detectLanguageAggregate` on the Kotlin side.
   **Order matters in `clsCLD2.e`: fold FIRST, then the quick-character length
   test** — a lone maths-bold letter is two UTF-16 units, so the raw text would
   never satisfy `length == 1`. Ours used to test the raw text; fixed.

2. **`detectLanguageAggregate` = `clsCLD2.f`**, in Kotlin because it is Java in
   AutoTTS too — a plain aggregation over the existing `nativeGetLanguages`. Sums
   UTF-16 text length per `lang|isLatin` key and takes the biggest, tracking **two**
   candidates so a real language beats `un` even when `un` covers more text.
   Short-circuits, in order: empty, quick-character on the folded string, fewer
   than 3 entries, exactly one triple.
   **Used in auto/Google mode only**, as the third step: span language →
   `detectLanguage` → `detectLanguageAggregate`. The `"Cld2: "` log prints the
   final answer, as AutoTTS's does.

3. **The Devanagari danda is neutral.** `classifyScript` gained
   `if ((codePoint & 0x1FFFFE) == 0x964) return -1;` after the Arabic tests and
   before the Indic block lookup. Read off the arm64, not guessed: the inserted
   `and w10, w8, #0x1ffffe / cmp w10, #0x964 / b.eq 0x653b88` branches to
   **`mov w27, w3`** — the same target `cmp w8, #0xc0 / b.lo` uses, i.e. "take the
   current script". The mask makes one compare cover U+0964 and U+0965 (verified:
   those are the only two code points that match).

4. **`LangStore`'s accessors are `synchronized(languages)`** — `c3.n` guards eleven
   methods (`f g h i j k l n w x y`), all reads and persists. AutoTTS does **not**
   guard the writes, which live outside `c3.n`; that asymmetry is copied, not
   corrected. `engineFor` already had it. Monitors are reentrant, so nesting is free.

Verified end to end: 𝐇𝐞𝐥𝐥𝐨→Hello, 𝓗𝓲→Hi, Ｔｅｓｔ→Test, ℂℕℤ→CNZ, ①②ⓐ→12a, ¹²³→123,
plain ASCII and Hindi returned untouched by the fast path.

## The Advanced tab is now AutoTTS 5.7.7.26, complete (2026-08-21)
Asked for directly: the whole Advanced tab behaviour of the new AutoTTS, exactly.
Chain read in CFR before any edit, per rule 8: `fragment_advanced.xml`, `c3/k.java`'s
`U2()` (the whole tab build), `O1` (spinner select), `P2`/`R2`/`S2`/`N2`/`G2`,
`c3/n.java` load+persist, `c3/g0.java` (export), `c3/p.java` (logger), `c3/d0.java`
(`m`/`r`/`s`), and every id resolved through `public.xml` rather than guessed.

**What was missing and is now in:**
- **Group size.** `smart_number_reading_group_size`, int, default 1, static
  `EasyVoiceTtsService.smartNumberGroupSize` (= `AutoTtsService.f0`). Dropdown with
  exactly `1`/`2`/`3`, selection is `f0 - 1`, pick writes `position + 1`, and it is
  **disabled while Smart number reading is off** — `c3.k` does that twice, at build
  (`D0.setEnabled(e0)`) and from the switch's own listener. `LabeledDropdown` gained
  an `enabled` parameter for it. Persisted in `persistAll`, not eagerly, because
  `O1` only writes the static.
- **`respaceDigits` groups.** Was a space between every pair of adjacent digits;
  now `if (run > 0 && run % size == 0) space; run++` with `else run = 0`, mirroring
  `d0.s()`. **At size 1 the output is byte-identical to before**, which is why the
  default is 1. Verified with a standalone harness, not by eye.
- **A clock time is never spelled out.** `looksLikeClockTime` is `d0.b` used with
  `matches()`: `[0-9]{1,2}:[0-9]{2}(:[0-9]{2})?`, checked immediately after the empty
  test at the top of `isPhoneShaped` (= `d0.r`). Written as a scan; the leading run is
  **counted, not capped at 2**, because the regex backtracks — `123:45` must be
  rejected, and capping would accept it.
- **`:` rejects in `hasEnoughDigits`** (= `d0.m`), joining `,` `.` `%` `$`.
- **Information section** — "Build number:" and "Version:" at the bottom of the tab,
  the same two facts `c3.k:1187-1188` shows. AutoTTS hard-codes its own literals; ours
  come from `PackageManager` (`longVersionCode` on API 28+, else the deprecated
  `versionCode`). **`versionCode` is now `EV_BUILD_NUMBER`**, set from
  `github.run_number` on the Gradle step, because a frozen `versionCode = 1` would make
  "Build number" say the same thing forever.

**Verified already correct, so do not re-audit:** every one of the eight switches maps
to the right static; `show_notification` requests POST_NOTIFICATIONS when switched on
(`S2()`); punctuation-in-flow is disabled exactly when `punctuationModeInt == 3`
(`c3.k:833-843` sets `E0.setEnabled` from the punctuation spinner); TTS Settings,
battery, import, export, logging, share and clear logs all match; and every visible
label is byte-for-byte AutoTTS's string — "Text-to-Speech Settings", "TTS Settings",
"Advanced Synthesis Options", "Keep-alive Mode", "Keep alive", "Persistence Options",
"Language Detection Options", "Import/Export Configuration", "Import", "Export",
"Logging", "Enable logging", "Share logs", "Clear logs", "Smart number reading",
"Group size", "Information", "Version:", "Build number:".

**One AutoTTS bug deliberately NOT copied:** `fragment_advanced.xml` puts
`quick_character_reading_description` under the `punctuation_with_sentence` checkbox,
in 5.7.7.18 and 5.7.7.26 alike. Ours shows the punctuation description. Our prose is
our own anyway under the 2026-08-20 rewrite.

**Still NOT ported, and out of scope for this task** (they are detection, not the
Advanced tab): `clsCLD2.a/b`'s fancy-Unicode normaliser, the new `clsCLD2.f`
most-text-wins fallback detector, `c3.n`'s `synchronized` list accessors, and the
native Devanagari-danda span break. All four are written up in
`autotts_reference/v5.7.7.26/ANALYSIS_5.7.7.26_delta.md`.

**~~`blocks.py` gained `replace_raw_block`.~~ Obsolete with the generator.** The C++ lives in a `r"""..."""` block, which
`find_block` cannot see — it only understands the escaped one-line-per-source-line
style. The new helper re-adds the 14-space YAML block indent on write and was
round-trip tested (replace the block with the file generated from it, assert the YAML
is byte-identical) before being used.

## AutoTTS 5.7.7.26 also decompiled and kept (2026-08-21)
A newer AutoTTS release was supplied and lives in **`autotts_reference/v5.7.7.26/`**,
beside the 5.7.7.18 tree rather than replacing it, because our code is verified against
5.7.7.18 and every path below points at it. Read
**`autotts_reference/v5.7.7.26/ANALYSIS_5.7.7.26_delta.md`** — it is the full 5.7.7.18 →
5.7.7.26 diff with the code quoted, and it carries the new name map.

Three things from it that matter before touching anything:
- **The `AutoTtsService` static letters shifted by one AGAIN** (`G`→`H` … `d0`→`e0`,
  `e0`→`g0`), and there is a genuinely new one, **`f0` = smart number group size**. The
  `c3.*` class names did NOT move this time (`c3.n`, `c3.k`, `c3.d0` are still those).
- **`clsCLD2`'s methods were renamed and two were inserted at the front** — `a(int)` and
  `b(String)` are the new Unicode normaliser, and the old `a`/`b`/`c`/`d`/`e`/`f` are now
  `c`/`d`/`e`/`g`/`h`/`i`. A new `f(...)` is the aggregate detector.
- **Rule 7's CFR fallback does not work on 5.7.7.26.** `--forcetopsortnopull false --aexagg
  true` still fails on `onSynthesizeText` there; the only flag that decompiles it is
  **`--ignoreexceptionsalways true`**, which is why `v5.7.7.26/decompiled_java_noexc/`
  exists. That tree **discards exception blocks** — read logic from it, never quote it as
  evidence about what AutoTTS catches. Full flag matrix in `v5.7.7.26/README.md`.

The five real behaviour changes are listed in the analysis: digit grouping with a new
`smart_number_reading_group_size` pref, a clock-time guard in the phone-number test, `:`
added to the numeric character set, Unicode fancy-letter normalisation before detection,
and a new most-text-wins fallback detector in auto/Google mode. The native `.so` changed in
exactly one place (Devanagari danda ends a script span); `.rodata` is byte-identical.

## AutoTTS Reference Files (updated to **5.7.7.18**, 2026-08-07)
**DURABLE (committed, never delete)**: `autotts_reference/` in repo root —
`decompiled_java/` (full CFR decompile, 1656 .java), `decompiled_res/` (full apktool:
strings/colors/styles/dimens/…, all layouts, AndroidManifest.xml), `AutoTTS_5.7.7.18.apk`
(ground truth, versionCode 90000245), `README.md` (exact dex2jar+CFR+apktool regen commands).
The old 5.7.7.10 reference was fully removed. This survives container/scratchpad resets.

### ⚠️ 5.7.7.18 obfuscated-name map (names CHANGED from 5.7.7.10)
Almost every `c3.*` class shifted by **one letter**. The *pref keys* are unchanged, and
**five new ones** were added (`number_specific_language`, `punc_specific_language`,
`emoji_specific_language`, `punctuation_with_sentence`, `smart_number_reading`).
`com/vnspeak/autotts/a.java` is byte-identical to 5.7.7.10.

| Concept | 5.7.7.10 | **5.7.7.18** |
|---|---|---|
| Settings store class | `c3.m` | **`c3.n`** |
| Settings fragment (all tabs) | `c3.j` | **`c3.k`** |
| Number/punct/emoji segmenter | `c3.y` (`y.g`, 227 ln) | **`c3.d0` (`d0.t`, 649 ln)** |
| One segment (text + type) | `c3.z` | **`c3.e0`** |
| Required-engines dialog / engine-name map | `c3.t` / `c3.u` | **`c3.u` / `c3.v`** |
| Language check (in store list AND not-disabled) | `m.o(lang)` | **`n.n(lang)`** |
| Enabled ISO set / scan list / iso3 helper | `m.f` / `m.c` / `m.f(Locale)` | **`n.f` / `n.c` / `n.e(Locale)`** |
| Detection main / first-cp | `clsCLD2.b` / `clsCLD2.a` | same |
| codepoint→script / script family / fallback map | `a.b` / `a.e(cp, m.f)` / `a.w` | `a.b` / **`a.e(cp, n.f)`** / `a.w` |
| **CLD2 language hints (NEW)** | (n/a) | **`clsCLD2.f(Set)` → `nativeSetLanguageHints(String[])`** |
| disable-advanced-detection flag | `AutoTtsService.W` | **`AutoTtsService.a0`** |
| single-char UNKNOWN gate (quick char read) | `AutoTtsService.X` | **`AutoTtsService.b0`** |
| strip-audio-attr / force-accessibility / keep-alive / notification | `S`-era letters | **`W` / `X` / `Y` / `Z`** |
| **punctuation-in-flow (NEW, default true)** | (n/a) | **`AutoTtsService.c0`** |
| **smart number reading (NEW, default false)** | (n/a) | **`AutoTtsService.d0`** |
| number / punct / emoji mode ints | `H` / `I` / `g0` | **`I` / `K` / `M`** |
| **number / punct / emoji specific language (NEW)** | (n/a) | **`J` / `L` / `N`** |
| dual / mixed-latin / mixed-non-latin language | `G` / `K` / `L` | **`H` / `O` / `P`** |
| reading mode int | `AutoTtsService.O` | **`AutoTtsService.S`** |
| licence/signature gate (**do NOT port** — carve-out) | `y.g` args 4-5 | **`AutoTtsService.h0` / `m0`, `c3.l0`** |

### Java Source (decompiled_java/)
- `com/vnspeak/autotts/AutoTtsService.java` — main TTS service (synthesis logic, static flags)
- `com/vnspeak/autotts/clsCLD2.java` — CLD2 detection (`b()` detect, `a()` first-cp, `e()` unknown-char, `c()` mix-chunk list)
- `com/vnspeak/autotts/a.java` — script/lang mapping (`a.b(int)`, `a.e(cp,set)`, `a.w` map)
- `com/vnspeak/autotts/NewSettingsActivity.java` — settings UI (tabs/spinners/sliders)
- `c3/m.java` — settings store + engine check (`m.o()`, `m.f` Set, `m.p`/`m.r` loaders)

### Resources (autotts_res/)
- `autotts_res/res/xml/tts_engine.xml` — TTS engine declaration (settingsActivity)
- `autotts_res/res/layout/` — UI layouts
- `autotts_res/res/xml/` — XML configs
- **Note**: `values/strings.xml` ab poori decode ho gayi hai — `autotts_reference/decompiled_res/res/values/strings.xml` (app_name, auto_mode_*, autotts_* sab)

## Completed Fixes (all in branch, build verified)
| Commit | Fix |
|--------|-----|
| `d55a46b` | MISSING-C: type-based disabled-engine fallback |
| `c6fc8e8` | `isUnknownChar()` exact AutoTTS clsCLD2.c() match |
| `d195364` | Fix #1/#2/#4: emoji latRange, non-Latin type, CLD2 windowing |
| `0b91941` | Fix #3: smartLangFallback → type-based in Mix mode |
| `431b694` | Remove stripMarkdownHtml, MISSING-B, per-char emoji routing |
| `80ac1ce` | Emoji routing: segment-level emojiFall |
| `32a8486` | Phase 4 whitespace detection — full Java isWhitespace set |
| `f80216c` | getScriptLang() SCRIPT_BLOCKS mirror |
| `83b7a80` | getScriptLang() exact Blocks.txt match |
| `d6cb130` | getScriptLang() exact port of AutoTTS `a.b(int)` |
| `10794af` | Script fallback: first codepoint only + script family fallbacks (a.w map) |

## Pending / Known Remaining Differences
1. **~~emojiFall~~ — RESOLVED (verified 2026-07-17)**: emoji handling ab AutoTTS ke
   barabar hai. AutoTTS pattern `d` (c3/w.java:25-32) khud `c3.c.a()` (emoji regex)
   append karta hai → emoji `latRange` pattern `d` mein MATCH hote hain → Latin segment
   → `w.c()` type **1** (Latin) deta hai (v.a/w.e/w.d nahi matchte). Hamara C++
   (buildMixChunks: emoji Latin buffer mein, type 1; `emojiFall` dead-code `(void)`)
   isse exact match karta hai. Purana note (emoji type-2) galat tha.

2. **Mix mode flow — VERIFIED A-to-Z (2026-07-17)**: N gating (x.g khud N check),
   N=true LocaleSpan split → H()/w.g, N=false whole-text w.g, per-chunk clsCLD2.b +
   type fallback, emoji type-1 — sab AutoTTS ke barabar. Koi divergence nahi.

## Key Architecture
- **Naming (2026-07-12)**: service ke obfuscated AutoTTS mirror-names descriptive kiye gaye — modeInt(L), dualLang(D), localeSpansFlag(N), stripAudioAttrFlag(P), forceAccessibilityFlag(Q), numberModeInt(E), puncModeInt(F), emojiModeInt(G), dedicatedEnginesFlag(O), voiceList(T), engineList(M), chunkQueue(J), chunkCounter(K), utteranceIdStr(X), initializingTts(U), enginePool(f), engineIndex(d_), lastEnginePkg(c), reqParams/reqVolume/reqRate/reqPitch(i/j/k/l), loadVoice(V), loadVoiceOriginal(W), loadVoiceDedicated(X_eng), findEngineForLocale(c0), isLangRoutable(ko), isLangRoutableRaw(koRaw), localeIso3(kfLocale), isKnownIso2(khMappable). Har declaration par AutoTTS mapping comment hai.
- 3 modes: "auto", "mix", "dual"
- CLD2 native library for language detection
- `getScriptLang(cp)` — port of AutoTTS `a.b(int)` — codepoint → language
- `getScriptLangFallbacks(primary)` — port of AutoTTS `a.w` map — fallback list
- `isLangRoutable(lang)`/`isEngineAvailable(lang)` — mirrors AutoTTS `k.o(lang)`

## Key AutoTTS Concepts (5.7.7.10 names; 5.7.7.1 in parens)
- `clsCLD2.b()` — main detection, calls `a.e(cp, m.f)` (was `k.f`) for script fallback
- `a.e(cp, m.f)` — returns script family object (filtered by user's enabled langs)
- `a_result.b()` — primary lang of script family; `a_result.a()` — fallback lang set
- `m.f` (was `k.f`) — Set of user-enabled ISO lang codes
- `m.o(lang)` (was `k.o(lang)`) — **iso2/iso3 is present in `m.c` AND `!e.i`. It does NOT look
  at the engine at all.** `m.c` comes from `language_N`, i.e. every scanned language. The
  engine test is a different method, `AutoTtsService.M(lang)`, and the two are used in
  different places — see `ANALYSIS_5.7.7.10_mix.md` §30.
- `AutoTtsService.W` (was `S`) — disable-advanced-detection flag; `AutoTtsService.X` — single-char UNKNOWN gate

## Google's Accessibility Test Framework is the spec (read 2026-08-19)
`support.google.com` is blocked by this container's egress proxy, so the "Learn more" links in a
Scanner report (e.g. `?p=unexposed_text`) cannot be fetched here. The **implementation** behind
every one of those pages is open source and reachable:
`raw.githubusercontent.com/google/Accessibility-Test-Framework-for-Android/master/src/main/java/
com/google/android/apps/common/testing/accessibility/framework/…`. Read the check class, not a
summary. `AccessibilityCheckPreset.java` lists all 14.

What matters for this app:
- **`SpeakableTextPresentCheck`** is the only ERROR-level one (topic 7158690). It has never fired
  on us — every focusable element already has a name.
- **`RedundantDescriptionCheck`** (topic 6378990) matches, case-insensitively and on word
  boundaries, `button`/`checkbox` (type), `checked`/`unchecked`/`selected`/`unselected` (state),
  `click`/`swipe`/`tap` (action) **inside a contentDescription**. Keep state out of names.
  *Known accepted warning:* the Languages screen's **"Show selected"** chip contains "selected" as
  part of its visible label, and WCAG 2.5.3 Label in Name requires the accessible name to contain
  the visible label. Renaming the chip is the only way to silence it — a UI wording decision, so
  ask the user first.
- **`UnexposedTextCheck` is `@Beta`, javadoc "This check is under development"**, and entirely
  OCR-driven (`CONFIDENCE_FILTER_THRESHOLD = 0.5f`, Levenshtein ≤ 2, best-match view by
  intersection-over-union). Three scans of the *same* open dropdown gave "No suggestions",
  "No suggestions", and 17 flagged rows. **Do not chase its results**; judge by whether the label
  is set. Its real rule: an element's speakable text must contain its visible text, in the same
  order, and a list row's contentDescription must cover all the text visible in that row.
- **`DuplicateSpeakableTextCheck`** (topic 7102513) — two views with the same speakable text is a
  WARNING when either is clickable. This is what the label-in-the-control change above fixes.
- **`EditableContentDescCheck`** (topic 6378120) — an editable text field must **not** have a
  contentDescription. The Languages search field therefore stays as it is; never add one.
- `ViewHierarchyElementUtils.getSpeakableTextForElement` is ATF's model of what a screen reader
  says, and it states plainly: *"Content descriptions override everything else — including
  children."*

**Compose's own docs confirm the merged-node diagnosis**: *"Unmerged Tree: keeps all nodes intact
— used by accessibility services — allows services to apply their own merging."* Compose assumes
the service merges. TalkBack does; the reader the user tried does not.

**A doc snippet that is a trap.** `developer.android.com/develop/ui/compose/accessibility/
api-defaults` shows `Modifier.semantics { onClick(label = "…", action = { true }) }` for
relabelling a nested clickable. That **replaces** the accessibility click action with a no-op —
it is exactly what once made the Configuration language rows unopenable under TalkBack. Relabel
with `Modifier.clickable(onClickLabel = …)` instead.

**Automated option, not yet set up:** Compose 1.8+ ships `ui-test-junit4-accessibility` with
`enableAccessibilityChecks()`, which runs these same ATF checks from an instrumented test. It
needs an emulator in CI.

## The APK must always land on the Releases page (fixed 2026-08-19)
`workflow_dispatch` declared an input `publish_release: {type: boolean, default: true}` and the
release step was gated on it. **A dispatch through the API does not reliably apply that default**
— run 730 skipped "Publish APK to GitHub Release" and run 731 did not, from identical calls, so
builds 697-730 published no release at all and the only thing left to download on the run page
was `r8-mapping-<n>`, which is what the user ended up with instead of an APK.

The input is gone and both the release and the backup artifact are unconditional. The asset is
copied to **`EasyVoice-<run_number>.apk`** first, so it is distinguishable by name from the
mapping and does not collide in the Downloads folder. `mapping.txt` stays a private artifact —
it undoes the obfuscation and must never be attached to a release.

## Full Compose accessibility guideline pass (2026-08-19)
All seven pages under `developer.android.com/develop/ui/compose/accessibility/` were read
(index, api-defaults, semantics, merging-clearing, traversal, scalable-content, inspect-debug,
testing), plus `guide/topics/ui/accessibility/{principles,apps}`. What that changed, each item
verified against androidx source rather than a doc summary:

1. **Colour roles we never declared.** `darkColorScheme()` fills the rest from the M3 baseline,
   and two of those are actually drawn and failed WCAG 1.4.11's 3:1 floor for non-text UI:
   - `outlineVariant` `#49454F` — `TabRow`'s default `divider = { HorizontalDivider() }`
     (TabRow.kt) and `DividerDefaults.color = DividerTokens.Color = OutlineVariant`, i.e. the
     line between the tab bar and the page, at **1.76:1** on surface. It is also
     `FilterChipTokens.FlatUnselectedOutlineColor`, so an unselected chip's whole boundary.
     Now `#727880` = 3.70:1.
   - `secondaryContainer` `#4A4458` — `FilterChipTokens.FlatSelectedContainerColor`, the selected
     chip's fill, **2.02:1** on the page, and `FlatSelectedOutlineWidth = 0.0.dp` with
     `selectedBorderColor = Color.Transparent`, so the fill is the only boundary a selected chip
     has. Now `#42707F` = 3.44:1 with a white label at 5.45:1.
   `surfaceContainer` / `surfaceContainerHigh` (menu and dialog fills) follow our own surface —
   their low ratio against the page needs no fixing, a popup over a scrim has no contrast
   requirement against what it covers, but the baseline values are purple-tinted.
   Every pair in the palette is computed in `scratchpad`, not eyeballed; the four that read as
   failures are the two above plus the unchecked switch track and the menu fill, and those two
   are covered by `uncheckedBorderColor = outline` (11.0:1) and the scrim respectively.

2. **Text has to survive the font scale** ("test across all scales, 0.75x-3.5x").
   - **Material3's `AlertDialog` does not scroll its text slot** — `AlertDialog.kt` gives it
     `Modifier.weight(weight = 1f, fill = false)` and nothing else — so the required-engines list
     clipped. It now scrolls. There is no nested-scroll conflict *because* M3 adds none.
   - The startup scan screen had no scroll at all. `fillMaxSize().verticalScroll()` keeps
     `Arrangement.Center` working: `verticalScroll` only relaxes `maxHeight`, so `minHeight` still
     forces the column to fill the viewport and it grows only when the text is genuinely taller.
   - The Languages header is capped at `heightIn(max = 280.dp)` and scrolls inside itself, so it
     can never starve the list. Natural height is ~235dp, so at the default scale nothing changes.

3. **A LazyColumn's `collectionInfo` counts everything it holds.**
   `LazyLayoutSemanticState.kt`: `CollectionInfo(rowCount = totalItemsCount, columnCount = 1)`.
   The Languages list therefore reported **141 items** (137 languages + header + note + button row
   + search field) and every row's index was off by four; Configuration was off by one. The
   non-row content moved out of both lists into a fixed header above them — which also keeps
   search and Select all reachable without scrolling back through 130 rows.
   **Never put a header, a paragraph or a control inside a LazyColumn that represents a list.**

4. Configuration gained a `SectionHeader`, so every tab now has at least one heading to jump to.

Checked and already correct, so do not re-audit: traversal order (every screen is a single
vertical column, so the default reading order matches the visual one — `isTraversalGroup` /
`traversalIndex` are not needed); `liveRegion` used twice only, as the docs ask; the Languages
search field carries **no** `contentDescription`, which `EditableContentDescCheck` requires; no
duplicate literal accessible name remains anywhere (swept automatically).

## Languages start CLEARED, and the voice screen hides what needs a voice (user, 2026-08-19)
Two deliberate departures, both asked for directly.

1. **`rebuildFromScan` reads `iso3 + "_disabled"` with a default of `true`.** AutoTTS defaults it
   to `false`, so every scanned language arrived enabled and the Languages screen opened with all
   ~137 boxes ticked. The user does not want that: *"default language bhale hi selected rahe,
   baaki language clear rehni chahiye"*. Nothing else was needed, because the very next line
   already existed:
   `if (entry.disabled && required.contains(iso3)) { entry.disabled = false; changed = true }`
   and `requiredLangs` returns the mode's own languages — `autoLang` for auto/google,
   `dualLang` + `"eng"` for dual, `mixLatin` + `mixNonLatin` for mix/multilingual — so the default
   language stays ticked and nothing else does.
   **Deliberately NOT flipped:** `dualLangList` (it builds only `"eng"` and the dual language,
   both always required, and it has no required-language fix-up, so a `true` default there would
   leave dual mode with nothing routable) and `load()` (it parses the persisted `language_N` list,
   whose entries have been written at least once).
   The default only applies where the key has never been written, so an install that already has
   choices keeps them; **"Clear all" produces the same state on demand** and already re-ticks the
   required languages.

2. **`VoiceScreen` shows Test, the three sliders and Default only when a voice is selected.**
   `voiceRows.firstOrNull() == null` is exactly "no TTS selected" — either the language has no
   voices at all, or the `"*Disabled"` row sits at the front — and it is the same test
   `speakTest` and `variantsFor` already use. The variant picker was already gated on it; the rest
   were not, so they sat on the screen doing nothing. An explanatory line replaces them, so the
   screen is never left with nothing to perceive.

## The tab strip is a Box + draggable, NOT a pager — do not "restore" the pager (2026-08-19)
Two rounds of getting this wrong; the record matters.

**What the user reported, exactly.** From a language row in Configuration, swiping backward with a
screen reader landed on **Main Settings**; from the last language row, swiping forward landed on
**Advanced**. Separately, the deliberate **two-finger swipe** must keep changing tabs — TalkBack
forwards a two-finger gesture through as ordinary touch, so it is a real gesture, not an accident.

**Why `HorizontalPager` cannot do both.** Its scroll semantics come from `lazyLayoutSemantics`, and
the Compose a11y delegate deliberately makes every scroll container auto-scrollable for TalkBack:

```kotlin
// Talkback defines SCROLLABLE_ROLE_FILTER_FOR_DIRECTION_NAVIGATION, so we need to
// assign a role for auto scroll to work. Node with collectionInfo resolved by
// Talkback to ROLE_LIST and supports autoscroll too
if (!semanticsNode.hasCollectionInfo()) { info.className = "android.widget.HorizontalScrollView" }
```

Either branch puts the node in TalkBack's `FILTER_AUTO_SCROLL`
(`ROLE_DROP_DOWN_LIST`/`ROLE_LIST`/`ROLE_GRID`/`ROLE_SCROLL_VIEW`/`ROLE_HORIZONTAL_SCROLL_VIEW`),
the set TalkBack scrolls by itself when linear navigation runs off the end. The only switch that
removes that action, **`userScrollEnabled`, removes `pageLeft`/`pageRight` and the touch gesture
with it** — `Pager.kt`'s `pagerSemantics` is gated on it and its KDoc says the flag covers
"scrolling via the user gestures **or** accessibility actions". That was the first attempt and it
cost the two-finger swipe.

**What it is now.** A plain `Box` rendering only the selected page, with `currentPage` as ordinary
state that the `TabRow` drives. A `Box` publishes no scroll semantics, so there is nothing for
TalkBack to scroll and each page is a hard boundary. `Modifier.draggable` supplies the swipe: it
adds **no** semantics of its own (unlike `Modifier.scrollable`), it is stable API, and it still
sees the two-finger gesture. The delta is accumulated and acted on once in `onDragStopped` against
`SWIPE_THRESHOLD_PX`, so one flick moves exactly one tab — the bug the old hand-written
`detectHorizontalDragGestures` had.

**Accepted costs, stated so they are not "fixed" later:** the tab strip is no longer a TalkBack
`ROLE_PAGER` and therefore no longer one of its containers, and there is no slide animation between
tabs. Container navigation still works where it matters — the Languages and Configuration
`LazyColumn`s publish `collectionInfo`, so they are `ROLE_LIST` containers, which is what lets a
user escape 137 language rows.

**For reference, TalkBack's own rules** (`google/talkback`, `AccessibilityNodeInfoUtils.java` and
`Role.java`): `FILTER_CONTAINER` accepts `CONTAINER_ROLES` (`LIST`, `GRID`, `PAGER`, `SCROLL_VIEW`,
`HORIZONTAL_SCROLL_VIEW`, `WEB_VIEW`) **or** a non-empty `getContainerTitle()`; and `ROLE_PAGER` is
derived from the node supporting `ACTION_PAGE_UP/DOWN/LEFT/RIGHT`, not from any class name.
Compose has no semantics property for `containerTitle` at all.

2. **The Mode settings heading names the mode** — "Dual languages settings" rather than the
   generic "Mode Settings". The window title already carried the mode name, but that is announced
   once on entry and easily missed, so nothing on the screen said which mode you were editing.

## The UI prose is OURS now — do not restore AutoTTS's wording (user request, 2026-08-20)
The user asked for every string that could carry copyright to be pulled out and rewritten from
what the code actually does — short, ours, no risk. Done, and measured rather than asserted:
**483 words of verbatim AutoTTS text down to 101.**

**What was rewritten (26 strings):** all five mode descriptions, the Languages and Voices screen
intros, the two "not available" lines, the scan message, the import error (both call sites), and
every Advanced-tab description — TTS settings, the accessibility-stream pair, keep-alive,
notification, battery, advanced detection, quick character read, punctuation in flow, smart
numbers, import/export and logging. Also **`"Requried TTS Engines"` → `"Required TTS engines"`**:
AutoTTS's own typo was the single most identifying string in the app, and an identical spelling
mistake is the classic fingerprint of copying. Rule 5's "keep AutoTTS's typo" no longer applies —
the user asked for exactly this.

Each replacement was written from **our** behaviour, not by paraphrasing AutoTTS's sentence. The
keep-alive line says "feeds silence between phrases" because that is literally what the 32-byte
`ByteArray(32)` loop does.

**What was deliberately kept (23 strings, all ≤6 words, none a sentence):** the plain functional
control labels — "Select preferred language:", "Preferred language for Latin text", "Select
language for reading numbers:", "Choose a voice for language", "Disable battery optimization",
"Show persistent notification", "Advanced Synthesis Options", "Language Detection Options",
"Import/Export Configuration", "Read punctuation in flow with text", "Force to use audio
accessibility stream", "Supports multilingual text with locale spans", "Remove audio attributes
from synthesis request.", "Multilingual mode (experimental)" and the rest of that family. Two
reasons, both deliberate: they are the plainest way to name the function, so any app writing them
independently lands on the same words and a claim over them is weak; and the user navigates by
them every day, so changing them costs real muscle memory for nothing. **Do not "finish the job"
by rewriting these** without the user asking.

Mode NAMES are also unchanged — "Dual languages", "Auto language detect", "Google TTS", "Mixed
mode", "Multilingual mode (experimental)".

This is a UI-only change under the carve-out: no logic, service, detection or storage behaviour
moved, and `EasyVoiceLogger` messages and log tags were not touched.

### Second pass: the wording had to sound like a person (user request, 2026-08-20)
*"bahut Sare paragraph Aise Hain Jo AI generated lag rahe hain — Jaise symbols bhi a rahe hain …
meaning aap Sahi rakhiye … bilkul Human Development ki tarah"*. The shortening pass got the
meaning right but the prose read machine-made. 32 strings reworded, **meaning unchanged** — this
pass touched wording only, and every replacement was checked against the meaning audit from the
previous turn.

What was actually wrong, and is now banned:
- **Em dashes and ellipsis characters.** `—` appeared in the Oppo/OnePlus/Realme line and in
  the Languages intro; `…` in `"Search languages…"`, `"Scan for tts engines…"` and
  `"Finding the voices installed on your device…"`. **No `—`, `…` or `…` anywhere in a
  user-facing string** — they read as a symbol to a screen reader and they are the giveaway the
  user spotted.
- **Clipped parallel fragments.** `"On, punctuation is read inside the sentence. Off, on its own."`
  → `"Reads punctuation as part of the sentence. Turn it off and punctuation is read on its own."`
  `"Check the voices themselves yourself."` →
  `"You still have to make sure the individual voices are there."`
- **`Off = CLD2 (default).`** — an equals sign is not prose.
- **Two lines starting with the same word on the same screen.** The scan headline and the scan
  progress line both began "Finding…"; the progress line is now "Checking your TTS engines".

One AutoTTS line was rewritten here that the copyright pass had missed: the battery toast
`"Find Auto TTS & all third-party tts engines and select 'Unrestricted'"` (`c3/k.java:1025`) was
still carried over with only the app name swapped. It is now
`"Set Easy Voice and each of your TTS engines to Unrestricted"`.

The 23 short AutoTTS labels and toasts stay as they are — they were written by a person, so this
pass had nothing to fix in them.
