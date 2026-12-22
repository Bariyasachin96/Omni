# The oldest Android Easy Voice installs and runs on

**API 24, Android 7.0.** Not a preference and not a target: it is the lowest
number the libraries the app is built on allow, and it is what `minSdk` says in
`app/build.gradle.kts`.

## Why 24 and not lower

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

The manifest merger takes the highest of these and refuses a lower `minSdk`, so
24 is the floor. Going lower means dropping one of the four 24s, and ONNX Runtime
is the engine of every inbuilt Piper voice: there is no version of this app below
24 that still speaks.

The other half is the loader the libraries need. They are built with packed
relocations (`DT_ANDROID_REL`, API 23+), and they are 16 KB-page aligned for the
Android 15/16 devices that have such pages while staying loadable on the 4 KB
pages an Android 7 phone has -- nothing in the build needs a page size newer than
4 KB, and the check below proves the same file works on both.

## What is checked, and where

The Java half has been checked since 2026-09-10 and needs nothing new here:

* **lint's `NewApi`**, as an error (`warningsAsErrors` in `app/build.gradle.kts`).
* **`tools/check/minsdk-api.sh`**: compiles the app against `android-24`'s own
  `android.jar` and fails on any `android.*` symbol that does not exist there,
  unless `tools/check/minsdk-allowlist.txt` records the `Build.VERSION.SDK_INT`
  guard that makes it safe. It found two real Android 7 crashes when it was
  written (`AudioFocusRequest`, `NotificationChannel`).

The native half had nothing, which is what `tools/check/native-compat.sh`
(2026-12-22) adds. For every `lib/*/*.so` in an APK it checks:

1. `.note.android.ident` `NT_VERSION` -- the API level the NDK linked the library
   for (`-DANDROID_PLATFORM`, which AGP sets from `minSdk`). Above 24 means
   `UnsatisfiedLinkError` on an Android 7 phone, at `System.loadLibrary`.
2. every `PT_LOAD`'s `p_align` is a power of two of at least 4096, and its file
   offset is congruent with its virtual address modulo 4096 -- the condition that
   lets ONE file load on a 4 KB-page Android 7 phone *and* a 16 KB-page Android 16
   one. `tools/check/native-pagesize.sh` covers the 16 KB side of the 64-bit ABIs;
   this is the 4 KB side, which is where the old phones are.
3. no `DT_RELR` / `DT_ANDROID_RELR` (relative relocation tables, API 30+).
   `DT_ANDROID_REL`, the packed relocations the build uses, is API 23+ and is
   expected.
4. no `DT_TEXTREL`.
5. every `DT_NEEDED` is a library the APK itself ships or one of the NDK's
   public system libraries -- a `NEEDED` on a platform-private library loads on
   the build machine's idea of Android and not on a phone.

The check proves itself too (`tools/check/native-compat.sh --selftest <apk>`):
one real library from the APK is patched three ways in a scratch copy -- its
API level raised to 28, its `liblog.so` NEEDED renamed to `libft2.so` (public,
but API 26), and its first `DT_NULL` turned into `DT_ANDROID_RELR` -- and the
check must reject all three and pass the untouched file. The renamed-library case
is the one that caught the first draft of this check: its allowlist was a flat
list of "public" libraries with no API levels in it, so a library that only
exists from API 26 was accepted on a minSdk-24 device.

Run against the published APKs of build 1066 (the last release before this
check existed), every library passes:

```
minSdk (app/build.gradle.kts): 24
  libandroidx.graphics.path.so   api=23 needed=libm.so,libdl.so,libc.so
  libeasyvoice.so                api=24 needed=liblog.so,libm.so,libdl.so,libc.so
  libeasyvoicepiper.so           api=24 needed=liblog.so,libm.so,libdl.so,libc.so
  libonnxruntime.so              api=24 needed=libdl.so,liblog.so,libm.so,libc.so
  libonnxruntime4j_jni.so        api=24 needed=libonnxruntime.so,libm.so,libdl.so,libc.so
native-compat: all 5 libraries load on API 24, on 4 KB and on 16 KB pages
```

## What is run, not just checked

`.github/workflows/piper-compat.yml` runs the engine on an **API 24 x86_64
emulator**, which no job did before: every emulator job in `build.yml` is API 34,
and the APK ships no x86_64 libraries, so those jobs never loaded the engine at
all. It builds the debug APK with `-PevEmulatorAbis=x86_64` (the host ABI is
added for that build only; the shipped ABIs are unchanged), checks every library
with `native-compat.sh`, then runs
`app/src/androidTest/java/com/sachinbaria/easyvoice/EngineCompatTest.kt`:

* `theDetectorLoadsAndRuns` -- `libeasyvoice.so` through its real JNI entry
  points (`setReadingSettings`, `setIsoMap`, `setLanguageHints`, `processDirect`
  on a mixed English/Hindi span, `nativeRewarmTables`);
* `thePiperBridgeLoads` -- `libeasyvoicepiper.so` and its JNI;
* `aPiperVoiceDownloadsAndSpeaks` -- a real voice from the catalogue
  (`en_US-amy-low`), its eSpeak NG data, ONNX Runtime inference and the sound
  player, ending in `onDone` rather than `onError`.
