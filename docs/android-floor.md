# The oldest Android Easy Voice installs and runs on

**API 26, Android 8.0.** Chosen by the owner on 2026-12-29 — "हम Android 8 के लिए कर देते हैं,
फ्लोर हमारा Android 8 रहेगा" — and it is what `minSdk` says in `app/build.gradle.kts` and
`testttsengine/build.gradle.kts`. Android 7 was dropped in the same change: "Android 7 के लिए जितना भी
implementation किया था, वह सब हटा देना".

## Why 26

Not because a library forces it: the libraries would still allow 24 (the table below). 26 is the level
where the app stops carrying compatibility code for phones it no longer installs on, and where the
things it wants are in the framework rather than behind a guard or a desugared library:

* **`java.time`** is in the framework from 26. Below it the app needed core-library desugaring: a 175 KB
  dex of `j$.time` and 72 KB of the APK, for one timestamp line and one date check. That dependency and
  its build flag are gone.
* **`AudioFocusRequest`** is 26. Below it the app carried a second, deprecated request path that existed
  only for Android 7.
* **`AudioTrack.PERFORMANCE_MODE_LOW_LATENCY`** is 26. Below it the app asked for the low-latency track
  only on 26+, so on the phones now dropped it spoke without it. This is the one item on the list a
  listener could hear.
* **`android.icu.text.ListFormatter`** is 26, **`StorageManager.getAllocatableBytes`** is 26, and
  `NotificationChannel` and `AdaptiveIconDrawable` are 26 as types.

28 and 29 were considered and rejected on the same evidence: no API this app calls arrived at either,
and each one would have dropped another Android release for nothing.

## What 26 deleted

* The legacy audio focus request and abandon, their two `@Suppress("DEPRECATION")` entries and the
  allowlist row that carried them.
* The `names.joinToString(", ")` fallback under the language list formatter.
* The `usableSpace` guess before a download. The `try` stayed: `allocateBytes` can still throw on a
  phone with no `StorageManager`, and that answers **true** — the download is attempted and fails with
  its own message. Refusing on a guess is the worse outcome.
* The low-latency audio gate.
* `res/xml/network_security_config.xml`, its `res/raw/isrg_root_x1.pem` certificate and the manifest
  attribute. That pin existed for one reason: Android 7.0's trust store has no ISRG Root X1, so
  `raw.githubusercontent.com` could not be reached there and the eSpeak NG language never installed.
  7.1.1 and later already trust the chain, so at 26 the whole workaround goes — 2.5 KB of certificate
  and XML, and one less custom trust anchor.
* The five legacy launcher icon densities (`mipmap-hdpi` through `mipmap-xxxhdpi`). With minSdk 26 the
  adaptive icon in `mipmap-anydpi` is the only one any supported phone resolves, which is why the folder lost
  its `-v26` qualifier: at minSdk 26 it says nothing.

## The libraries, and why the floor cannot go lower than 24

Each artifact's own `AndroidManifest.xml` was read out of its aar on 2026-12-22
(`unzip -p <aar> AndroidManifest.xml`), not taken from documentation:

| artifact | version | `minSdkVersion` |
| --- | --- | --- |
| `com.microsoft.onnxruntime:onnxruntime-android` | 1.32.0 | **24** |
| `com.google.firebase:firebase-messaging` | 26.0.3 | **24** |
| `androidx.core:core` | 1.20.0 | **24** |
| `androidx.compose.ui:ui-android` | 1.13.1 | **24** |
| `androidx.datastore:datastore-preferences` | 1.3.0 | **24** |
| `androidx.activity:activity` | 1.13.1 | 23 |
| `androidx.core:core-splashscreen` | 1.2.0 | 21 |
| `androidx.profileinstaller:profileinstaller` | 1.4.1 | 21 |

The manifest merger takes the highest of these and refuses a lower `minSdk`, so 24 is the lowest this
app could declare while it ships ONNX Runtime — and ONNX Runtime is the engine of every inbuilt Piper
voice. That is why 26 is a choice and 24 was not.

The other half is the loader the libraries need. They are built with packed relocations
(`DT_ANDROID_REL`, API 23+), and they are 16 KB-page aligned for the Android 15/16 devices that have
such pages while staying loadable on the 4 KB pages every Android 8 phone has. Nothing in the build
needs a page size newer than 4 KB, and the check below proves the same file works on both.

## What is checked, and where

The Java half:

* **lint's `NewApi`**, as an error (`warningsAsErrors` in `app/build.gradle.kts`). It is the gate that
  matters after a floor change: a call above 26 without a guard is a crash on a phone we still support.
* **`tools/check/minsdk-api.sh`**: compiles the app against `android-26`'s own `android.jar` and fails on
  any `android.*` symbol that does not exist there, unless `tools/check/minsdk-allowlist.txt` records the
  `Build.VERSION.SDK_INT` guard that makes it safe. It reads the number from `app/build.gradle.kts`, so
  it followed the floor change without an edit. It found two real Android 7 crashes when it was written
  (`AudioFocusRequest`, `NotificationChannel`), both of which the floor change has now deleted the need
  for.

The native half, `tools/check/native-compat.sh`. For every `lib/*/*.so` in an APK it checks:

1. `.note.android.ident` `NT_VERSION` — the API level the NDK linked the library for
   (`-DANDROID_PLATFORM`, which AGP sets from `minSdk`). Above 26 means `UnsatisfiedLinkError` on the
   oldest phone we support, at `System.loadLibrary`.
2. every `PT_LOAD`'s `p_align` is a power of two of at least 4096, and its file offset is congruent with
   its virtual address modulo 4096 — the condition that lets ONE file load on a 4 KB-page Android 8 phone
   *and* a 16 KB-page Android 16 one. `tools/check/native-pagesize.sh` covers the 16 KB side of the
   64-bit ABIs; this is the 4 KB side.
3. no `DT_RELR` / `DT_ANDROID_RELR` (relative relocation tables, API 30+). `DT_ANDROID_REL`, the packed
   relocations the build uses, is API 23+ and is expected.
4. no `DT_TEXTREL`.
5. every `DT_NEEDED` is a library the APK itself ships or one of the NDK's public system libraries — a
   `NEEDED` on a platform-private library loads on the build machine's idea of Android and not on a phone.

The check proves itself too (`tools/check/native-compat.sh --selftest <apk>`): one real library from the
APK is patched three ways in a scratch copy — its API level raised, its `liblog.so` NEEDED renamed to
`libft2.so` (public, but API 26), and its first `DT_NULL` turned into `DT_ANDROID_RELR` — and the check
must reject all three and pass the untouched file.

## What is run, not just checked

`.github/workflows/piper-compat.yml` runs the engine on an **API 26 x86_64 emulator**, which is the
app's own floor since 2026-12-29. It builds the debug APK with `-PevEmulatorAbis=x86_64` (the host ABI is
added for that build only; the shipped ABIs are unchanged), checks every library with
`native-compat.sh`, then runs `app/src/androidTest/java/com/sachinbaria/easyvoice/EngineCompatTest.kt`:

* `theDetectorLoadsAndRuns` — `libeasyvoice.so` through its real JNI entry points (`setReadingSettings`,
  `setIsoMap`, `setLanguageHints`, `processDirect` on a mixed English/Hindi span, `nativeRewarmTables`);
* `thePiperBridgeLoads` — `libeasyvoicepiper.so` and its JNI;
* `aPiperVoiceDownloadsAndSpeaks` — a real voice from the catalogue (`en_US-amy-low`), its eSpeak NG
  data, ONNX Runtime inference and the sound player, ending in `onDone` rather than `onError`.

## Where the old number still appears

`docs/CODE_NOTES.md` records, in the entries written between 2026-09 and 2026-12, decisions that were
taken when the floor was 24 — "API 26 against minSdk 24", "the legacy one (Android 7)", and so on. Those
entries are a log of what was decided at the time and are left as written; this document is the current
answer, and anything in the log that reads as a live claim about the floor is superseded here.
