# WHERE THE APK'S SIZE IS, AND WHICH LEVERS ARE LEFT (2026-12-23)

Written after the owner asked, for the second time, whether R8 could be pushed
further ("R8 की और भी और भी settings लग सकती हैं ... R8 में और भी hidden functions
होंगे। चेक करो।"). The short answer: R8 is at its limit, and the size is in the
native libraries, not in the dex. This file exists so the question does not have
to be measured again — read it before proposing any size work.

Every number below was read out of this repository's own files and its recorded
builds. Where a number is a project comment rather than a fresh measurement, it
says so.

## R8 is already at the aggressive setting

- `gradle.properties`: `android.enableR8.fullMode=true`, stated rather than
  inherited (AGP 9 defaults it true; the line is kept because
  `app/proguard-rules.pro` is written for full mode).
- `app/build.gradle.kts:264-266`: release has `isMinifyEnabled = true`,
  `isShrinkResources = true`, `proguard-android-optimize.txt` plus
  `proguard-rules.pro`. `:280` debug is unminified.
- `sender/build.gradle.kts:53-55`: the same two flags, and **no custom keep file**
  — the sender has nothing to keep.
- `app/build.gradle.kts:271`: ONNX Runtime's own consumer keep rules are ignored
  (`optimization { keepRules { ignoreFrom(...) } }`).
- `app/build.gradle.kts:278`: `android.experimental.r8.dex-startup-optimization`,
  so the dex is laid out from the startup profile.
- `app/proguard-rules.pro` holds six rules, each with its reason in the file:
  `-allowaccessmodification` + `-repackageclasses ''`, the two
  `-keepclassmembers ... native <methods>` rules (JNI resolves by symbol name),
  `-assumenosideeffects` on Kotlin's `Intrinsics` null checks, the line table,
  `-maximumremovedandroidloglevel 4`, and one broad rule keeping ONNX Runtime's
  Java API because `libonnxruntime4j_jni` looks its classes and members up by
  name.
- Reflection surface: exactly one site, `EngineFinder.kt:723`
  (`TextToSpeech.mCurrentEngine`, a framework field). No `getIdentifier`,
  no `Class.forName` anywhere. Nothing reads a resource by name.

Consequence: full mode, class merging, inlining, access modification, member
value propagation, argument removal and resource shrinking (with AGP 9's
optimized resource shrinking) are all on. There is no `-dontoptimize`,
`-dontobfuscate` or extra `-keepattributes` to remove. Enum unboxing is moot —
the app has essentially no enums.

## Lever 1 — the .so in the sideload APKs: ALREADY ON (2026-12-11)

`app/build.gradle.kts:396`: `useLegacyPackaging = project.hasProperty("evAbiSplit")`.

That property is exactly the flag the release step passes, so the three APKs on
the Releases page compress their native libraries and the Play bundle does not
(a bundle stores them uncompressed and 16 KB aligned, and Play compresses its own
downloads). Measured, on the arm64 APK: 43.2 MB of libraries deflate to 18.7 MB,
so the downloaded APK is 24.5 MB smaller with the official ONNX Runtime and about
14 MB smaller with CI's reduced one. The phone then unpacks them on install,
about 12 MB more, and keeps the library twice. What runs is the same bytes.

Owner's decision, 2026-12-11: "application ki jo size hai vah bahut jyada ... file
size bhi kam ho". To reverse it for a build, delete that one line.

## Lever 2 — the eSpeak dictionaries: NO LONGER IN THE APK (2026-12-22)

The old "-0.88 MB by shipping dictionaries only for the catalogue's languages"
lever described the whole-data archive. Since 2026-12-22 the APK carries only
`espeak-ng-core.zip.xz` (298,380 bytes: phondata, phontab, phonindex, intonations)
and `espeak-languages.txt.xz` (25,108 bytes, the catalogue). Every language file
and dictionary is downloaded with the voice that needs it and compiled on the
phone (`PiperEngine.ensureLanguage`), checked against the catalogue's SHA-256.

There is no dictionary left in the APK to remove. `tools/ci/espeak-data.py`
already proves what ships is enough: 118 of 118 dictionaries match their
repository sources, 146 of 146 languages speak.

## Lever 3 — CLD2's compact tables: THE ONLY SIZE LEVER LEFT, AND IT IS A CLIFF

`app/src/main/cpp/CMakeLists.txt` builds CLD2 with its FULL table set (the five
`0122`/`_32` files, `compile_full.sh`'s set). Measured object sizes, stated in
that file's own comment: compact tables 951,416 bytes, full tables 6,103,648 —
**-5,152,232 bytes raw per ABI**.

In the APK, where the `.so` is deflated (measured 6,541,216 -> 4.82 MB, a ratio
of 0.737): about **-3.8 MB per ABI APK**, about **-7.6 MB on the universal APK**.
In the Play bundle, which stores them uncompressed: about **-4.9 MB per ABI**.

What it costs — the voice-level answer, computed on 2026-12-23 from CLD2's own
evaluation files (`docs/evaluate_cld2_small_20140122.txt` and `_large_`, which
list every language each table set scores) against the 228 voices in
`app/src/main/assets/piper/voices.json`, with the languages the app decides by
Unicode script removed (`SCRIPT_FIXED_LANG`, `tts_engine_core.cpp:2527`, 19 of
them: el hy iw ka pa gu or ta te kn ml si th lo bo my km am ko):

**5 of the 228 voices, in 3 languages, lose automatic language detection:**

| language | voices |
|---|---|
| Kazakh | `kk_KZ-iseke-x_low`, `kk_KZ-issai-high`, `kk_KZ-raya-x_low` |
| Kurdish | `ku_TR-berfin_renas-medium` |
| Luxembourgish | `lb_LU-marylux-medium` |

They do not stop speaking: what goes is the router's automatic detection of their
language when no language is chosen. The voice still speaks when it is selected.
206 voices are untouched; 17 more sit behind the script ladder and are unaffected
even though their languages are missing from the compact tables (Gujarati 3,
Telugu 4, Malayalam 3, Tamil, Kannada, Oriya, Sinhalese, Georgian, Armenian);
Hebrew is script-decided too.

**There is no middle rung.** CLD2 ships two matched table sets and nothing between
them, and its own build scripts compile each as a set: the score table and the
CJK delta table are built to match their quad table, so mixing them is not a
supported build. Building a middle rung would mean changing CLD2's tables, which
is native work the owner has ruled out. So the choice is binary.

Note on the counts: the CMakeLists comment says 183 -> 82 languages. Parsing the
two evaluation files gives 162 and 71 (some rows do not match the name/code/script
shape). The direction and the conclusion are the same; the voice-level answer
above does not depend on which is right.

## What this leaves

R8's share of the APK's size is spent. Of an arm64 APK of about 37.8 MB (build
1044), `libeasyvoice.so` is 6.5 MB stored (77% of it CLD2's tables, code only
178 KB), ONNX Runtime about 13.7 MB compressed with the official build and about
7.4 MB with CI's, and the eSpeak core 298 KB. The dex is about 1.5 MB compressed.

Anything further is either CLD2 (above), a dependency version the owner's rule
forbids moving for CI's sake, or a lossy-icon decision.

## R8's own analyzer

AGP 9.5.3 carries the R8 Configuration Analyzer
(`android.experimental.r8.enableR8ConfigurationAnalyzer`, BooleanOption
`ENABLE_R8_CONFIGURATION_ANALYZER` in `gradle-9.5.3.jar`; the builder exposes
`r8ConfigurationAnalyzerReportOutput` / `...DataOutput`). It reads a release build
and reports the broadest keep rules with the optimisation each blocks. It is
read-only and changes no byte of the APK. Its one likely finding here is the
ONNX Runtime rule, whose narrowing needs two proofs before it can land: the
release dex keeps exactly the names `libonnxruntime4j_jni` looks up, and an ONNX
voice speaks on the emulator.
