plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    // The serialization compiler plugin, added for ScanMemory's own encoding: org.json
    // was the right choice while Android carried it and the format was hand-written,
    // and it stops being one the moment the classes are the format. Applied here, on
    // its own commit, because this is the one change in the queue that touches the
    // build rather than a file -- and a build change is understood when it compiles,
    // not when it is written.
    alias(libs.plugins.kotlin.serialization)
    // Consumes the profile :baselineprofile generates on a device; see that
    // module. Generation is never part of an ordinary build: CI's
    // baseline-profile job runs :app:generateBaselineProfile on its emulator
    // and the build job drops the result into src/main/generated/baselineProfiles.
    alias(libs.plugins.androidx.baselineprofile)
}
// ANNOUNCEMENTS (owner, 2026-12-16): Google's google-services plugin turns the
// owner's Firebase file, app/google-services.json, into the resources Firebase
// starts from (google_app_id, gcm_defaultSenderId, project_id ...). Applied only
// when the file is there: without it the plugin stops the build, and the app is
// simply built without announcements (Announcements.configured is false, the
// switch is not drawn, nothing of Firebase runs). The file is not secret --
// Firebase's own documentation says it ships inside every app.
if (file("google-services.json").exists()) apply(plugin = "com.google.gms.google-services")
android {
    namespace = "com.sachinbaria.easyvoice"
    compileSdk = 37
    // The newest minor SDK, 37.2 (owner, 2026-11-05: "Jiska bhi Kuchh update
    // aaya hai to update kar dena"). A minor SDK only ADDS APIs to compile
    // against; it changes no behaviour -- that is targetSdk, which stays 37 --
    // and nothing here calls a 37.2 API. The platform package is android-37.2;
    // tools/ci/install-sdk.sh and tools/bootstrap.sh read both numbers from here.
    compileSdkMinor = 2
    ndkVersion = libs.versions.ndk.get()
    // The catalog's build-tools (37.0.0, the newest). Without this line AGP took
    // its own default, 36.0.0 -- measured in the lint model's bootClasspath
    // (build-tools/36.0.0/core-lambda-stubs.jar) -- while CI installed 37.0.0
    // for nothing, and the catalog said the APK was built with it.
    buildToolsVersion = libs.versions.buildTools.get()
    defaultConfig {
        applicationId = "com.sachinbaria.easyvoice"
        // minSdk IS 26, ANDROID 8.0 (owner, 2026-12-29: "हम Android 8 के लिए कर देते हैं,
        // फ्लोर हमारा Android 8 रहेगा" and "Android 7 के लिए जितना भी implementation किया था,
        // वह सब हटा देना"). The libraries would still allow 24 -- ONNX Runtime, firebase-messaging,
        // androidx.core, Compose and datastore all declare 24 -- so 26 is a choice, not a merger
        // result, and it is the level where java.time, the modern audio focus request and the
        // low-latency audio track are all in the framework rather than behind a guard or a
        // desugared library. docs/android-floor.md records what that deleted.
        minSdk = 26
        // 37 = Android 17. Checked against its behaviour changes before moving,
        // because targetSdk is an opt-in to all of them, and three could have
        // bitten this app:
        //   * native libraries loaded with System.load() must now be read-only
        //     or throw UnsatisfiedLinkError. We use System.loadLibrary(), which
        //     loads from the APK's own read-only lib directory. Unaffected.
        //   * "static final" fields can no longer be modified by reflection.
        //     Our single reflection is TextToSpeech's mCurrentEngine, an
        //     INSTANCE field, read not written, inside a try/catch that falls
        //     back to the expected package. Unaffected, and it degrades if the
        //     non-SDK restrictions ever block it.
        //   * the opt-out from orientation and resizability restrictions on
        //     large screens is gone. We never declared screenOrientation or
        //     resizeableActivity, so there was no opt-out to lose.
        targetSdk = 37
        // The Advanced tab's Information section shows these two, the way
        // AutoTTS's does. A frozen versionCode = 1 would make "Build number"
        // say the same thing for every build and tell the user nothing, so
        // it comes from the workflow's run number; EV_BUILD_NUMBER is set on
        // the Gradle step and falls back to 1 for a local build.
        versionCode = (System.getenv("EV_BUILD_NUMBER") ?: "1").toInt()
        // 1.3 (owner, 2026-12-10: "varjan jo hai tu se three kar dena theek
        // hai 1.3 kar dena"); 1.2 since 2026-12-03 ("final release ... Play
        // Store per update karne wala hun"). It changes only on the owner's word.
        versionName = "1.3"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        externalNativeBuild {
            cmake {
                // EVERY NATIVE SIZE FLAG, MEASURED AND PROVEN (owner, 2026-09-09:
                // "extremely rules laga do ... full full extremely"). This REPLACES the
                // earlier pass, which rejected -Oz and -fno-exceptions on reasoning that
                // measurement has now refuted -- read the CLAUDE.md section before
                // reverting any of them.
                //
                // Measured by compiling the exact source list CMakeLists names, with a
                // base that already carries `--pack-dyn-relocs=android`, because clang's
                // own driver adds that below API 28 (Linux.cpp:288) and minSdk is 26 --
                // so the numbers below are what a real Android build actually gains:
                //
                //   no exceptions/rtti/unwind + inlines-hidden   -42,864   gz -17,419
                //   + --icf=safe                                 -45,760   gz -17,492
                //   + -flto=thin                                 -58,896   gz -19,832
                //   + -Oz instead of -Os                         -75,528   gz -26,463
                //
                // FULL LTO, NOT THIN (owner, 2026-11-06: "compiler ki hidden settings
                // ... file size kam"). NDK 30.0.16248370 (clang 21, r574158c) is the
                // newest stable NDK and CMake 4.1.2 the newest CMake, read off Google's
                // repository2-3.xml that day. Each setting was built with the exact
                // CMake compile and link lines (scratch harness), stripped .so bytes:
                //                                        arm64-v8a  armeabi-v7a
                //   ThinLTO (was)                        6,569,408    6,479,252
                //   full LTO (-flto)                       -26,304      -16,588
                //   + lld -O2 (string tail merging)         -1,888       -1,264
                //   MLGO size inliner, ThinLTO only         -3,488       -1,904
                //   ThinLTO import-instr-limit=5            -2,336
                //   --icf=all (unsafe for function addresses)  -800       -256
                //   machine outliner=always, -fno-ident,
                //   _LIBCPP_DISABLE_EXTERN_TEMPLATE,
                //   -fvirtual-function-elimination              0
                // Full LTO sees every source as one module: less code (.text -14 KB)
                // and fewer pointer tables (.data.rel.ro -5 KB). MLGO (the ML inliner
                // AOSP and Chromium use, selector arm32-size/arm64-mixed) and the
                // import limit only act on ThinLTO, and full LTO beats both. The rest
                // is CLD2's tables (.rodata 6.3 MB), which no code flag touches. Proof
                // the answers did not move: tools/pgo/run.sh on these flags.
                //
                // and the APK ships two ABIs compressed, so about 53 KB of download.
                //
                // -fno-exceptions -fno-rtti IS BEHAVIOUR-NEUTRAL HERE, not a trade:
                // there is not one try, catch, throw, dynamic_cast or typeid in our core
                // OR in CLD2. Nothing can be caught that was not already going to
                // terminate. -fno-unwind-tables follows from that; it drops 18 KB of
                // .eh_frame metadata that nothing unwinds.
                //
                // -Oz and -flto=thin DO change codegen, so they were proven rather than
                // argued -- all three behaviour harnesses were re-run under these exact
                // flags (EV_CXXFLAGS, added for this) and are IDENTICAL: segmenter over
                // 163,296 cases, normaliser over 1,114,112 code points, script family
                // over 15 sets x 1,114,112. Latency is unchanged within noise (the
                // 3,520-char ceiling reads 1.11 ms against 1.16 ms), because the hot
                // path is table lookups rather than code. All seven JNI entry points
                // still resolve -- `nm -D --defined-only` finds 7 of 7 on the most
                // aggressive build, which is the one way this could fail at runtime.
                cppFlags += listOf(
                    "-std=c++17", "-Wno-narrowing", "-Oz", "-g0",
                    "-fvisibility=hidden", "-fvisibility-inlines-hidden",
                    "-ffunction-sections", "-fdata-sections",
                    "-fno-exceptions", "-fno-rtti",
                    "-fno-unwind-tables", "-fno-asynchronous-unwind-tables",
                    "-flto",
                )
                // THE FLAGS ABOVE WERE NEVER IN EFFECT UNTIL 2026-09-24. AGP builds
                // the release library as CMake's RelWithDebInfo, and CMake puts
                // CMAKE_CXX_FLAGS_RELWITHDEBINFO ("-O2 -g -DNDEBUG") AFTER
                // CMAKE_CXX_FLAGS on every compile line, so the last -O and -g won:
                // the shipped library was -O2 with debug info, not -Oz -g0. Read
                // off the real compile_commands.json, not assumed. The per-config
                // flags are now only -DNDEBUG, which keeps what was there (asserts
                // off) and lets the flags above decide the optimisation.
                arguments += listOf(
                    "-DANDROID_STL=c++_static",
                    "-DCMAKE_CXX_FLAGS_RELWITHDEBINFO=-DNDEBUG",
                    "-DCMAKE_C_FLAGS_RELWITHDEBINFO=-DNDEBUG",
                    "-DCMAKE_CXX_FLAGS_RELEASE=-DNDEBUG",
                    "-DCMAKE_C_FLAGS_RELEASE=-DNDEBUG",
                )
            }
        }
        // THE SHIPPED ABIs, AND OPTIONALLY A HOST ONE FOR THE EMULATOR (2026-12-22).
        // armeabi-v7a and arm64-v8a are what every APK carries, always. x86_64 is
        // added only when a job asks for it (-PevEmulatorAbis=x86_64, used by
        // .github/workflows/piper-compat.yml): the emulator jobs in build.yml run
        // x86_64, and with the arm-only ABIs the engine's own libraries are not in
        // the APK there at all -- so those jobs test the app with no native engine
        // in it, and an Android 7 break in the engine would never be seen. The
        // property changes nothing for a release build, which never passes it.
        ndk {
            abiFilters.addAll(listOf("armeabi-v7a", "arm64-v8a"))
            val hostAbis = (project.findProperty("evEmulatorAbis") as String?)
                ?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()
            abiFilters.addAll(hostAbis)
        }
        // THE LATENCY HARNESS'S OWN ABI (2026-12-22). tools/verify/ttslatency runs
        // the REAL Piper engine on an emulator, and CI's emulators are x86_64:
        // without this ABI the test APK installs with no native library and the
        // numbers would describe some other engine. Opt-in only (-PevLatencyX86),
        // so no build that ships anything is affected -- the release step never
        // passes it and the APK stays the two arm ABIs.
        if (project.hasProperty("evLatencyX86")) ndk { abiFilters.add("x86_64") }
    }
    // ONE ABI PER DOWNLOAD (owner, 2026-09-09: "complete full CLD2 rahe aur file
    // size bhi kam ho jayegi"). This is the change that answers that, and it is
    // the only one that does -- the research is written up in CLAUDE.md and in
    // CMakeLists.txt, and it comes down to one measured fact: the library is 95%
    // CLD2 lookup TABLES, the tables are near-random so they barely compress
    // (the APK's own deflate gets 6,165,933 -> 4,653,696 and xz -9e manages only
    // 4,106,444), and the APK ships the whole thing TWICE, once per ABI.
    //
    // So the duplicate copy is the size, and splitting removes it without
    // dropping one language, one device or one byte of the detector. A phone
    // installs the APK for its own ABI:
    //
    //     universal (today)   11,410,305 bytes   build 859, from the API
    //     arm64-v8a only      about 6.7 MB       what a modern phone needs
    //     armeabi-v7a only    about 6.7 MB       32-bit phones
    //
    // CLD2's OWN CLD2_DYNAMIC_MODE was researched as the alternative -- it mmaps
    // the tables from a data file instead of linking them in, so one 6.17 MB
    // asset would serve both ABIs. It solves the SAME duplicate, so the two do
    // not add up, and it lands on a WORSE number (an uncompressed asset has to
    // be stored uncompressed to be mmapped, giving about 8.4 MB) while adding a
    // failure mode where a missing asset leaves the app detecting nothing at
    // all. Not taken. Do not re-propose it without a reason the split cannot
    // serve.
    //
    // isUniversalApk keeps the every-ABI build, and the workflow still publishes
    // it under the name it has always had, so nothing the owner already
    // downloads changes; the two smaller files are added beside it.
    //
    // GATED ON A PROPERTY, and that is deliberate: the accessibility job builds
    // the debug and androidTest variants and drives them on an emulator, and
    // splits apply to every variant. Only the release step passes -PevAbiSplit,
    // so the job that is hardest to debug builds exactly what it built on the
    // last green run.
    if (project.hasProperty("evAbiSplit")) {
        splits {
            abi {
                isEnable = true
                reset()
                include("armeabi-v7a", "arm64-v8a")
                isUniversalApk = true
            }
        }
    }
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt"); version = libs.versions.cmake.get() } }
    // THE eSPEAK NG DATA THE INBUILT PIPER VOICES NEED (owner, 2026-11-25; split in
    // two 2026-12-22, owner: "नहीं नहीं नहीं, डेटा हमें ऐप में नहीं रखना है"):
    // espeak/assets/piper/espeak-ng-core.zip.xz and espeak-languages.txt.xz, written
    // by tools/ci/espeak-data.py (CI runs it in all three jobs, before Gradle) and
    // gitignored. The core is the tables every language shares; a language's own
    // files are downloaded with the voice that needs them. Both are xz already, so
    // the APK stores them as they are (noCompress): deflating them again saves
    // nothing and costs a pass of inflate at every read.
    sourceSets.getByName("main").assets.srcDir("espeak/assets")

    // THE EMULATOR GETS A PHONON LIBRARY AND NOTHING ELSE DOES (2027-01-01).
    // libptts_ffi.so ships for arm64-v8a and armeabi-v7a. CI's emulators are x86_64, so on every emulator job
    // Phonon is absent from the APK -- correct behaviour (the app says "Phonon is not available"), but it means
    // nothing in CI can ever ask whether a quality tier actually synthesises. The x86_64 library is the same
    // build as the arm64 one (run 53034702792, sha256 b2d6c849...), and it is 9,593,328 bytes, which is the whole
    // reason it does not go in the shipping APK: the owner's size rule is about the file he downloads, not about
    // what a runner needs.
    //
    // So it lives in its own source directory and is added ONLY when a job asks for the emulator ABI, the same
    // opt-in shape as -PevEmulatorAbis itself. No release step passes that property, and
    // tools/check/phonon-abis.sh reads the published APKs and the bundle to prove no x86_64 entry reached them.
    if (project.hasProperty("evEmulatorAbis")) {
        sourceSets.getByName("main").jniLibs.srcDir("src/emulatorX86/jniLibs")
    }
    androidResources { noCompress += "xz" }
    signingConfigs {
        // The owner's release key (2026-10-14), restored from build.yml into
        // easyvoice-release.keystore (gitignored): a JKS file, which AGP's
        // default PKCS12 store type reads too (the JDK's keystore.type.compat).
        create("release") {
            storeFile = rootProject.file("easyvoice-release.keystore")
            storePassword = System.getenv("KEYSTORE_PASSWORD") ?: "sachin96"
            keyAlias = System.getenv("KEY_ALIAS") ?: "sachin"
            keyPassword = System.getenv("KEY_PASSWORD") ?: "sachin96"
            // EVERY SIGNATURE SCHEME (owner, 2026-10-14: "sirf V2 signature aata
            // hai ... V1 V2 V3 V4 jitna bhi hai"). AGP signs only v2 when minSdk
            // is 24 or more (v1 is skipped as unneeded, v3 is off by default);
            // stated, each one is made. v1 = JAR signing, v2/v3 inside the APK,
            // v4 = a separate <apk>.idsig file (ADB incremental install), which
            // CI publishes beside each APK. v3.1 exists only for key rotation.
            enableV1Signing = true
            enableV2Signing = true
            enableV3Signing = true
            enableV4Signing = true
        }
    }
    // A RELEASE APK MUST CARRY ITS REAL BUILD NUMBER (2026-12-23). versionCode above
    // falls back to 1 when EV_BUILD_NUMBER is absent, which is right for a local
    // debug build and wrong for anything published: a release APK claiming
    // versionCode 1 cannot install over a build already on the phone. The workflow
    // sets the variable on both release steps (build.yml:282, :299), so this turns
    // a job that lost it into a failure here instead of an APK nobody can install.
    // The same shape as the eSpeak check at the end of this file: a task-time
    // check, so a debug build, a unit test or lint never asks for it.
    tasks.matching { it.name == "assembleRelease" || it.name == "bundleRelease" }.configureEach {
        doFirst {
            check(!System.getenv("EV_BUILD_NUMBER").isNullOrEmpty()) {
                "EV_BUILD_NUMBER is not set: a release build needs its real versionCode " +
                    "(the fallback is 1, which cannot install over a published build)"
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // ONNX Runtime's aar keeps only its telemetry classes (five -keep
            // lines, its whole proguard.txt); they are dead here (the manifest
            // removes TelemetryInitializer, the one thing that creates them), and
            // proguard-rules.pro keeps the rest of its Java API. See there.
            optimization { keepRules { ignoreFrom("com.microsoft.onnxruntime:onnxruntime-android") } }
            signingConfig = signingConfigs.getByName("release")
            // DEX LAYOUT FROM A STARTUP PROFILE (owner, 2026-10-07): R8 puts the
            // classes in src/main/baselineProfiles/startup-prof.txt first in
            // classes.dex, so a cold start of the TTS service reads a few
            // contiguous pages. The switch is AGP 9.4's own property (read out of
            // its jar: ApplicationTaskManager's r8DexStartupOptimizationEnabled).
            experimentalProperties["android.experimental.r8.dex-startup-optimization"] = true
        }
        debug { isMinifyEnabled = false }
    }
    // NO CORE-LIBRARY DESUGARING (owner, 2026-11-06: "APK ki size aur kam"). It
    // was on from 2026-10-07 for one thing, java.time in the logger, and cost a
    // whole 175 KB dex (72 KB of the APK). The logger uses the platform's ICU
    // (API 24, below minSdk) now, and lint's NewApi (warningsAsErrors) fails the
    // build if anything above API 26 is used without a guard.
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    // buildConfig: the About screen reads BuildConfig.VERSION_NAME instead of
    // asking PackageManager for the app's own version at run time.
    buildFeatures { compose = true; buildConfig = true }
    // NATIVE LIBRARIES THE CURRENT WAY, NOT THE LEGACY ONE (owner, 2026-10-08:
    // "kuchh bhi purana nahin rakhna"). `jniLibs.useLegacyPackaging = true` --
    // AGP's own name for it -- compressed the library inside the APK and had
    // Android EXTRACT it to the phone's storage on install, so the phone kept it
    // twice. AGP's default for minSdk 23+ stores it uncompressed and 16 KB
    // aligned and Android maps it straight out of the APK: the app takes about
    // the library's size less space on the phone (it is 95% CLD2 tables, so
    // that is several MB), installs without unpacking, and Google Play can serve
    // it the same way from the bundle. The cost is a larger APK FILE when it is
    // downloaded outside Play, measured and stated in CLAUDE.md.
    // tools/check/native-pagesize.sh checks the 16 KB placement in the APK.
    // THE GITHUB APKs COMPRESS THEM AGAIN (owner's goal, 2026-12-11: "application
    // ki jo size hai vah bahut jyada ... file size bhi kam ho"). Since ONNX
    // Runtime came in, the libraries are most of the file: measured on the arm64
    // APK, 43.2 MB of libraries (official ONNX Runtime) deflate to 18.7 MB, so
    // the downloaded APK is 24.5 MB smaller -- about 14 MB with CI's smaller
    // ONNX Runtime. Android unpacks them on install (about 12 MB more on the
    // phone); what runs, and how fast, is the same. ONLY for the APKs the
    // release step builds (-PevAbiSplit, below): the Play bundle is built
    // without it, stores them uncompressed, and Play compresses its own
    // downloads. Back to the old balance: delete the useLegacyPackaging line.
    // THREE FILES NOTHING READS (owner, 2026-11-06), each checked first:
    //   DebugProbesKt.bin   kotlinx.coroutines' own README: "not required for the
    //                       coroutines to operate normally and is only used by the
    //                       debugger. To exclude it at no loss of functionality ..."
    //   *.kotlin_builtins   read only by kotlin-reflect, which the app does not
    //                       have; the dex names no such file (12 KB)
    //   libdatastore_shared_counter.so   DataStore's counter for MULTI-process
    //                       stores; R8 removes SharedCounter (single-process
    //                       preferencesDataStore), so nothing loads it (10 KB per
    //                       ABI, stored uncompressed). tools/check/native-exports.sh
    //                       fails the APK if the dex ever names it again.
    // FILES NOBODY READS (2026-12-22). Every string in classes.dex and
    // classes2.dex was read out of the shipped APK (build 1069) and each name
    // below searched for in that set: not one of them appears anywhere in the
    // dex, so no code in this app can open them -- and the framework reads only
    // META-INF's signature files, META-INF/services/*, the dex, the resource
    // table and the manifest. They arrive with the aars and exist for
    // build-time metadata:
    //   *.proto at the root            Firebase's transport event schemas (the
    //                                  generated classes carry the field
    //                                  numbers; these are reference copies)
    //   *.properties at the root       Play services' and Firebase's aar
    //                                  metadata (their versions, for the build)
    //   META-INF/*.version             each AndroidX aar's version stamp
    //   META-INF/com/android/build/... AGP's own build metadata
    //   META-INF/version-control-info.textproto   the build's git commit
    // The CONTENT is almost free; the ENTRY is not. Measured on that APK: the
    // zip costs 148 bytes per entry on average (local header, central
    // directory, name), so a 6-byte .version file occupies 154 bytes of APK,
    // and the v1 signature lists every entry again in MANIFEST.MF and in
    // SACHIN.SF (about 107 bytes each). 88 entries go here, and they are the
    // whole of what this removes -- no class, resource, asset or library.
    packaging {
        resources {
            excludes.add("**/libc++_shared.so")
            excludes.add("DebugProbesKt.bin")
            excludes.add("**/*.kotlin_builtins")
            // Firebase's transport schemas
            excludes.add("client_analytics.proto")
            excludes.add("messaging_event.proto")
            excludes.add("messaging_event_extension.proto")
            // Play services' and Firebase's aar metadata
            excludes.add("firebase-measurement-connector.properties")
            excludes.add("firebase-iid-interop.properties")
            excludes.add("play-services-base.properties")
            excludes.add("play-services-basement.properties")
            excludes.add("play-services-cloud-messaging.properties")
            excludes.add("play-services-stats.properties")
            excludes.add("play-services-tasks.properties")
            // AndroidX's version stamps, and AGP's own build metadata. The
            // pattern is one directory deep on purpose: META-INF/services/*
            // and META-INF/androidx/**/LICENSE.txt are NOT matched, and the
            // signature files are written after this step runs.
            excludes.add("META-INF/*.version")
            excludes.add("META-INF/com/android/build/gradle/app-metadata.properties")
            excludes.add("META-INF/version-control-info.textproto")
            // THE LICENCE FILES (owner, 2026-12-22: "vo licence ki 10 file hata
            // do yaar. kuchh zaroori nahin hai"). Ten of them: nine
            // META-INF/androidx/**/LICENSE.txt (8 of the Apache 2.0 text, 10,175
            // bytes each, and datastore-preferences-external-protobuf's 1,434)
            // plus META-INF/LICENSE-1DS, Microsoft's licence for the 1DS
            // telemetry that CI's ONNX Runtime is built without. Nothing in the
            // app reads them: the dex names no such file, and the licence screen
            // was removed on 2026-09-23 at his word, so these files are the only
            // copy of the Apache text left in the APK. Removing them is his
            // decision, taken with that stated: a redistribution normally has to
            // carry the licence, and after this the APK carries none.
            // Measured on build 1090's APK: 31,979 bytes of content, 1,878 bytes
            // of zip headers, and about 680 bytes off MANIFEST.MF and .SF.
            excludes.add("META-INF/**/LICENSE.txt")
            excludes.add("META-INF/LICENSE-1DS")
        }
        jniLibs {
            excludes.add("**/libdatastore_shared_counter.so")
            useLegacyPackaging = project.hasProperty("evAbiSplit")
        }
    }
    // ANDROID LINT IS A GATE (owner, 2026-10-08: "library ke rule ke hisab se").
    // Lint is Android's own rule book plus the checks each AndroidX library ships
    // inside its aar -- Compose's NonObservableLocale, androidx.test's
    // UseSdkSuppress, and the rest. The tree stands at "No issues found": every
    // exception is suppressed AT ITS LINE with the reason beside it, never here.
    // warningsAsErrors keeps it there -- a new warning fails lintDebug, which
    // tools/check-all.sh and CI's accessibility job both run. (lintVital, the
    // fatal-only pass inside assembleRelease, is not affected.)
    // No textReport/textOutput: AGP 9.4.1 deprecates both ("Lint reports are
    // now always generated"); the text report is app/build/reports/
    // lint-results-debug.txt, which the CI step prints when lint fails.
    lint {
        warningsAsErrors = true
        abortOnError = true
        // VERSION CURRENCY IS NOT A RULE, AND NO BUMP CAN SATISFY IT (2026-12-22).
        // Three of lint's checks only ever say "a newer release exists":
        // GradleDependency (a catalog library), NewerVersionAvailable (a dependency
        // with a published update) and AndroidGradlePluginVersion (the Gradle
        // wrapper). Under warningsAsErrors each one is an ERROR, so an upstream
        // release turns the job red without one line of this app changing: 23 of
        // the 24 red runs in this repository were this check and nothing else --
        // Gradle 9.9.3 -> 9.9.4, xz 1.12 -> 1.13, androidx.core 1.19.1 -> 1.20.0 and
        // androidx.activity 1.13.0 -> 1.13.1. The owner's rule is that no dependency
        // version moves to make CI green, so the nag stops failing the build
        // instead. Every check that looks at the CODE -- Android's own rules and
        // every AndroidX library's -- stays an error.
        //
        // THIS LIST IS THE SAME ONE sender/build.gradle.kts CARRIES (J-31,
        // 2026-12-23). The two modules are linted by the same `lintDebug` task and
        // fail or pass together, so a list in one and not the other means the other
        // module is the one that goes red on an upstream release. Until there is a
        // convention plugin or a root `subprojects { }` block to hold it once, the
        // two copies must be kept identical, and that sentence is the reason.
        disable.addAll(listOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion"))
    }
    // THE JVM TESTS RUN ANDROID'S OWN CLASSES (2026-12-22). Robolectric is the
    // harness that makes that possible, and it needs this module's resources on
    // the unit-test classpath: without the flag its Android runtime starts with
    // none, and a test that reads a string, a dimension or a theme fails before
    // it runs. It changes nothing about the APK -- unit tests are not packaged.
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}
// THE KOTLIN COMPILER (2026-09-24, 2026-10-08). Any compiler warning in app or
// androidTest code fails the build itself -- the code stands at zero warnings,
// so this changes nothing today and stops the next one. The JVM target is NOT
// set here: with AGP 9's built-in Kotlin it is compileOptions.targetCompatibility
// by definition ("you don't need to set kotlin.compilerOptions.jvmTarget",
// developer.android.com/build/migrate-to-built-in-kotlin), so the two cannot
// drift and stating it a second time would only be a second place to forget.
kotlin {
    compilerOptions {
        allWarningsAsErrors.set(true)
    }
}
// THE OTHER HALF OF THE SAME FAILURE: com.google.guava:listenablefuture.
//
// The app has it at 1.0 (androidx.core and profileinstaller both depend on it),
// so AGP's consistent resolution pins the androidTest classpath to
// `strictly 1.0`. But the Accessibility Test Framework 4.1.1 drags in
// guava 31.0.1-android, whose listenablefuture is the EMPTY marker
// 9999.0-empty-to-avoid-conflict-with-guava -- it exists precisely so that the
// standalone jar is dropped when the real guava is present. `strictly 1.0` can
// never accept 9999.0, so the two requirements are unsatisfiable together.
//
// Excluding the module from the androidTest configurations removes every
// dependency edge to it there, and a Gradle constraint only constrains a module
// that is otherwise in the graph -- so the pin becomes inert. Nothing is lost at
// runtime: guava itself carries com.google.common.util.concurrent.ListenableFuture,
// which is the whole reason the empty marker exists.
//
// The APP's own classpath is untouched -- it keeps listenablefuture 1.0, which is
// where the class comes from there. This is androidTest only, so the release APK
// the owner installs cannot be affected by it.
configurations.configureEach {
    if (name.contains("AndroidTest")) {
        exclude(group = "com.google.guava", module = "listenablefuture")
    }
}

// mergeIntoMain: one generated profile for every release-like variant, written
// to src/main/generated/baselineProfiles (startup-prof.txt there feeds the dex
// layout beside the hand-written one in src/main/baselineProfiles).
baselineProfile {
    mergeIntoMain = true
    automaticGenerationDuringBuild = false
}
dependencies {
    baselineProfile(project(":baselineprofile"))
    // androidx.core: NotificationCompat, ServiceCompat, ShareCompat, ContextCompat,
    // FileProvider, BundleCompat, HandlerCompat, and the Kotlin extensions
    // (getSystemService<T>(), toUri, toBitmap, toSpannable, getSpans). Those
    // extensions live in `core` itself now: core-ktx 1.20.0, declared here until
    // 2026-11-25, is an EMPTY jar (0 classes) whose only dependency is core
    // 1.20.0, so `core` is the library the code actually calls.
    implementation(libs.androidx.core)
    // pinyin4j (BSD): the reading of each Chinese character for the pinyin voices
    // (Pinyin.kt). No model, no network: a 324 KB table of readings.
    implementation(libs.belerweb.pinyin4j)
    // lifecycle-common: Lifecycle, LifecycleOwner, DefaultLifecycleObserver
    // (EngineFinder, the App voice configuration tab). It replaces
    // lifecycle-runtime-ktx (2026-11-25), which is empty since lifecycle moved
    // its Kotlin extensions into lifecycle-runtime, and nothing here calls
    // lifecycle-runtime itself (activity and Compose still bring it in).
    implementation(libs.androidx.lifecycle.common)
    // ProcessLifecycleOwner: "is any of the app's screens showing?" for the whole
    // process. The service's background engine scan waits for the screens to
    // close (the Languages screen's rows must not move under it). It was already
    // in the APK -- emoji2 pulls it in at runtime and androidx.startup's
    // InitializationProvider starts it -- and is declared now that the app calls it.
    implementation(libs.androidx.lifecycle.process)
    // LIBRARY PIECES INSTEAD OF HAND-WRITTEN ONES (owner, 2026-11-19: "humko
    // manual code likhane ki jarurat nahin hai ... jo bhi ekadam latest tarika
    // hai"). Each was already in the APK through another library and is
    // declared now that the app calls it:
    //  * lifecycle-runtime-compose: LifecycleEventEffect, the per-app tab's
    //    "came back to the screen" check (Compose UI and activity-compose bring
    //    it in);
    //  * collection: LruCache, the bounded caches of language codes and voice
    //    locales (Compose brings it in; it was a constraint only);
    //  * okio: String.utf8Size(), the logger's byte count for its size cap
    //    (DataStore 1.3.0 reads and writes its file with Okio 3.17.0).
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.collection)
    implementation(libs.squareup.okio)
    // The inbuilt Piper voices' inference (owner, 2026-11-25). Its aar also brings
    // a telemetry ContentProvider and ACCESS_NETWORK_STATE; the manifest removes
    // both (tools:node="remove") -- see the comment there.
    implementation(libs.onnxruntime.android)
    // The eSpeak NG data's decoder (PiperEngine.ensureEspeak): the data ships as
    // a stored zip compressed with xz, 2.0 MB smaller than a zip (2026-12-11).
    implementation(libs.tukaani.xz)
    // PHONON'S C LIBRARY, CALLED THROUGH JNA (2026-12-31). The aar, not the jar: it is the artifact that carries
    // libjnidispatch.so for every ABI, and the plain jar has the classes and none of the native side. Upstream's own
    // Android binding is this shape (xn-ptts android/README.md), and its R8 rules are in proguard-rules.pro.
    implementation(libs.jna) { artifact { type = "aar" } }
    implementation(libs.kotlinx.coroutines.android)
    // Announcements from the developer: Firebase Cloud Messaging (Announcements.kt,
    // AnnouncementService.kt). The BoM sets the Firebase versions together.
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.messaging)
    implementation(libs.firebase.common)
    implementation(libs.play.services.tasks)
    implementation(libs.kotlinx.coroutines.play.services)
    implementation(libs.androidx.activity.compose)
    // USED DIRECTLY, DECLARED DIRECTLY (owner, 2026-11-25: "missing dependency ...
    // complete kar dijiye"). Each of these is called by name in the app's own
    // sources but reached the build only through another library (found by
    // mapping every class the compiled app references, and every name the
    // sources import, to the artifact that holds it). Same versions the graph
    // already resolved -- the Compose ones through the BOM -- except
    // annotation, raised 1.10.0 -> 1.11.0, its latest stable:
    //  * activity: ComponentActivity, enableEdgeToEdge, the Activity Result API;
    //  * annotation: @RequiresApi;
    //  * datastore-core / datastore-preferences-core: DataStore,
    //    ReplaceFileCorruptionHandler, Preferences and its keys and edit();
    //  * window-core: WindowSizeClass (a constraint only until now);
    //  * kotlinx-coroutines-core: Dispatchers.IO, flows, launch, withContext
    //    (coroutines-android stays: it supplies the Dispatchers.Main that
    //    lifecycle and Compose run their coroutines on);
    //  * Compose runtime, runtime-saveable, foundation-layout, ui-text, ui-unit:
    //    remember / mutableStateOf, rememberSaveable, Row / Column / padding,
    //    TextStyle / drawText, dp / sp.
    implementation(libs.androidx.activity)
    implementation(libs.androidx.annotation)
    implementation(libs.androidx.datastore.core)
    implementation(libs.androidx.datastore.preferences.core)
    implementation(libs.androidx.window.core)
    implementation(libs.kotlinx.coroutines.core)
    // The app-opening splash. From API 31 the platform shows one for every app
    // whether we ask or not, built from the launcher icon and windowBackground;
    // this library backports the same thing to API 23 and gives one theme that
    // describes it on every level the app installs on (minSdk 26).
    //
    // 1.2.0, the latest stable (owner, 2026-09-09: "sab kuchh latest version
    // hi hona chahie"). This REVERSES the note that stood here, which argued for
    // staying on 1.0.1 -- do not restore that reasoning.
    //
    // What the upgrade costs, measured rather than guessed, so the decision is
    // recorded honestly: the public API is IDENTICAL (`javap` over both aars
    // lists the same members on SplashScreen), the class lists match but for one
    // inner lambda, and 1.2.0 adds a RUNTIME dependency on
    // androidx.appcompat:appcompat-resources:1.7.0 -- a 64 KB aar, and the first
    // AppCompat artifact in this project. That is the whole price, and the owner
    // has taken it knowingly in exchange for being current.
    implementation(libs.androidx.core.splashscreen)
    // Settings storage (owner, 2026-10-07): Jetpack DataStore, used directly --
    // the store is declared at the top of LangStore.kt.
    implementation(libs.androidx.datastore.preferences)
    // App Startup: runs SettingsPreload (LangStore.kt) as the process starts.
    // It was already in the APK (emoji2, lifecycle-process, profileinstaller
    // use it) and is declared now that the app implements an Initializer.
    implementation(libs.androidx.startup.runtime)
    // Installs the ART profile (app/src/main/baseline-prof.txt plus the libraries'
    // own) on sideloaded installs too, where Play's cloud profiles never arrive --
    // which is how this app is installed. It was already in the graph through
    // Compose; declared so the profile does not depend on that.
    implementation(libs.androidx.profileinstaller)
    // ALIGNS THE APP WITH THE androidTest CLASSPATH -- one of the two halves of
    // the accessibility job's old dependency failure. The app used to resolve
    // concurrent-futures 1.1.0 (via profileinstaller) while androidx.test:core
    // 1.7.0 pulls concurrent-futures-ktx 1.2.0 -> concurrent-futures 1.2.0, and
    // AGP's consistent resolution pins the test classpath to whatever the app
    // resolved, as `strictly`. Declaring it here makes that pin a version the
    // test graph can accept.
    //
    // 1.3.0 NOW, the latest stable (owner, 2026-09-23: "baki aur bhi chijen jo
    // hogi vah bhi update kar do"). The test graph asks for 1.2.0 as a plain
    // `requires`, which 1.3.0 satisfies; 1.3.0's own module constrains
    // concurrent-futures-ktx to 1.3.0, so the test side moves with it. Its
    // runtime needs are annotation 1.8.1, listenablefuture 1.0 and jspecify --
    // nothing the app does not already carry.
    implementation(libs.androidx.concurrent.futures)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.runtime)
    implementation(libs.androidx.compose.runtime.saveable)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.text)
    implementation(libs.androidx.compose.ui.unit)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.foundation.layout)
    implementation(libs.androidx.compose.material3)
    // Window size classes. This is the library the adaptive guidance is written
    // against -- currentWindowAdaptiveInfoV2() and the WindowSizeClass
    // breakpoints -- and it is NOT in the Compose BOM, which is why it carries
    // its own version. 1.3.0 is the latest stable (12 August 2026), from the
    // compose-material3-adaptive release notes.
    //
    // Only the `adaptive` artifact: adaptive-layout and adaptive-navigation are
    // the pane scaffolds, and we deliberately have no two-pane layout.
    implementation(libs.androidx.compose.material3.adaptive)

    // kotlinx-serialization-json, as a DEPENDENCY and not a constraint (2026-12-25).
    // The core artifact's line above sits inside the constraints block below - a version
    // constraint, which pins a version but puts nothing on the classpath. Copying that shape
    // for json is what made ScanMemory.kt:12 "Unresolved reference 'Json'" while its
    // Decoder/Encoder imports resolved: core arrived transitively from something else and
    // json arrived from nowhere. A constraint is the right place for a version and the wrong
    // place for a library, and the difference only shows up at the first import.
    implementation(libs.kotlinx.serialization.json)

    // THE LIBRARIES NOTHING HERE DECLARES, RAISED TO THEIR LATEST STABLE (owner,
    // 2026-09-23: "baki aur bhi chijen jo hogi vah bhi update kar do ... properly
    // research karke update"). Every direct dependency above was already current;
    // these are the ones Compose, activity, core and splashscreen pull in, and
    // Gradle had settled them on whatever the oldest requester asked for.
    //
    // The list is what build 903's own APK carries -- read from its META-INF
    // *.version files, not guessed from the graph -- compared with each
    // artifact's maven-metadata.xml. For every one of them the new release's
    // own Gradle module and AAR manifest were read before it went in:
    //   * minSdk is 23 or lower for all of them (ours is 26);
    //   * nothing they require is newer than what the app already resolves
    //     (Compose runtime 1.11.x, lifecycle 2.9.x, coroutines 1.9.0, Kotlin
    //     stdlib 2.3.20 at most -- we are on 1.12.1 / 2.11.0 / 1.11.0 / 2.4.20);
    //   * graphics-path is the one with a native library, and 1.1.0's
    //     libandroidx.graphics.path.so is 16 KB aligned on every ABI.
    //
    // CONSTRAINTS, NOT DEPENDENCIES: a constraint only raises a module that is
    // already in the graph and never adds one, so nothing new reaches the APK.
    // And since AGP pins the androidTest classpath to what the app resolves,
    // raising the app to the newest stable is also what keeps a test library
    // from ever asking for more than the app has.
    //
    // androidx.tracing IS ON 2.x, A MAJOR VERSION, AND THAT WAS CHECKED BEFORE
    // IT WENT IN (owner, 2026-09-23: "jo nahin kiya hai vah bhi update kar hi
    // lo"). A major version may break the 1.x callers inside startup-runtime and
    // androidx.test, so the two jars were compared with javap: androidx.tracing.
    // Trace and TraceKt in 2.0.2 carry every 1.3.0 member unchanged (plus a
    // setCounter(String, long) and a TAG), so those callers still link. Its
    // aar says minSdk 23; it needs annotation 1.10.0, collection 1.6.0 and
    // coroutines 1.9.0, all at or below what the app resolves.
    // Where one member of a family is named (savedstate, navigationevent,
    // window, vectordrawable), the library's own constraints bring the rest of
    // the family to the same version.
    constraints {
        // core-ktx is no longer a dependency (see androidx.core above), but
        // activity and activity-compose 1.13.1 still ask for core-ktx 1.18.0 --
        // the last version WITH code: 135 classes, the same Kotlin extensions
        // core 1.20.0 now carries. Without this the compile classpath took that
        // 1.18.0 (the runtime one stayed on the empty 1.20.0), i.e. two copies
        // of the extensions at compile time. Measured 2026-11-25.
        implementation(libs.androidx.core.ktx)
        implementation(libs.androidx.annotation.experimental)
        implementation(libs.androidx.appcompat.resources)
        implementation(libs.androidx.autofill)
        implementation(libs.androidx.customview.poolingcontainer)
        implementation(libs.androidx.emoji2)
        implementation(libs.androidx.graphics.path)
        implementation(libs.androidx.navigationevent)
        implementation(libs.androidx.navigationevent.compose)
        implementation(libs.androidx.savedstate)
        implementation(libs.androidx.savedstate.compose)
        implementation(libs.androidx.savedstate.ktx)
        implementation(libs.androidx.tracing)
        implementation(libs.androidx.vectordrawable)
        implementation(libs.androidx.vectordrawable.animated)
        implementation(libs.androidx.versionedparcelable)
        implementation(libs.androidx.window)
        implementation(libs.kotlinx.serialization.core)
        implementation(libs.jspecify)
        implementation(libs.errorprone.annotations)
        implementation(libs.androidx.fragment)
    }

    // Accessibility checks, run against the real screens on a real emulator.
    // enableAccessibilityChecks() drives Google's Accessibility Test Framework
    // -- the same engine behind Accessibility Scanner -- so the four things
    // this project has been checking BY HAND for months become a test: missing
    // labels, colour contrast, touch target size, and traversal order.
    //
    // It needs API 34 and is a no-op under Robolectric, which is why the
    // workflow runs it on an emulator rather than as a unit test.
    //
    // ui-test-junit4-accessibility USED TO CARRY ITS OWN VERSION and no longer
    // needs to. The note here said "if a future BOM starts managing it, drop the
    // version", and BOM 2026.09.00 does -- read out of the BOM's own pom, which
    // lists ui-test-junit4-accessibility at 1.12.1 beside ui and ui-android.
    // So the whole androidx.compose.ui line is managed from one place again,
    // which is the point of a BOM and the thing a hand-pinned artifact quietly
    // breaks the first time the BOM moves.
    //
    // THE BOM ITSELF WENT 2026.08.00 -> 2026.09.00, and it is a patch move
    // rather than a feature one: compose.ui and compose.foundation go 1.12.0 ->
    // 1.12.1 and material3 STAYS at 1.4.0. That last part is what makes it safe
    // here -- every component this app argues with in CLAUDE.md
    // (ExposedDropdownMenuBox and its OptIn, PrimaryTabRow, FilterChip, Slider's
    // sliderSemantics) is material3, and material3 does not move.
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.compose.ui.test.junit4.accessibility)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    // UNIT TESTS (2026-12-22): JUnit 4, which Gradle's built-in
    // testDebugUnitTest/testReleaseUnitTest run. The version lives in the catalog.
    testImplementation(libs.junit)
    // Robolectric: Android's own classes on the desktop JVM. Test-only, so 0
    // bytes of APK; it is what lets the proofs that need a Context, a file or a
    // framework class live in app/src/test instead of being written, run and
    // deleted by hand every session (see CLAUDE.md's "temporary, NOT committed").
    testImplementation(libs.robolectric)
    // Supplies the empty activity createAndroidComposeRule<ComponentActivity>()
    // launches; debug-only, so it never reaches the release APK.
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}

// An APK without the eSpeak NG tables would install and then never speak a Piper
// voice, so assembling one fails instead. Only the asset-merging tasks check it:
// compiling Kotlin (tools/check/gradle-compile.sh) does not need the data.
// And the whole-data archives of the builds before 2026-12-22 must not ship beside
// the core one: tools/ci/espeak-data.py deletes them; this says so if they are back.
val espeakCoreZip = layout.projectDirectory.file("espeak/assets/piper/espeak-ng-core.zip.xz")
val espeakLanguages = layout.projectDirectory.file("espeak/assets/piper/espeak-languages.txt.xz")
val espeakWholeData = listOf(
    "espeak-ng-data.zip.xz",
    "espeak-ng-data.zip",
).map { layout.projectDirectory.file("espeak/assets/piper/" + it) }
tasks.matching { it.name.startsWith("merge") && it.name.endsWith("Assets") }.configureEach {
    val core = espeakCoreZip
    val catalog = espeakLanguages
    val old = espeakWholeData
    doFirst {
        check(core.asFile.isFile) { "the eSpeak NG tables are missing (" + core.asFile + "): run tools/ci/espeak.sh" }
        check(catalog.asFile.isFile) { "the eSpeak NG language catalogue is missing (" + catalog.asFile + "): run tools/ci/espeak.sh" }
        for (file in old) check(!file.asFile.exists()) {
            "the whole eSpeak NG data would ship again (" + file.asFile + "): run tools/ci/espeak.sh"
        }
    }
}
