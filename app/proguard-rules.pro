# ---------------------------------------------------------- shrinking
# R8 full mode is on, and gradle.properties now SAYS so rather than
# relying on the AGP default. Let R8 widen access so it can inline and
# merge across class boundaries.
-allowaccessmodification
# Move every surviving class into the root package: shorter descriptors.
-repackageclasses ''

# --------------------------------------------------- crash reports
# Keep the line table so a stack trace still carries line numbers, but
# rename the source file to a constant so real paths never ship.
# mapping.txt is kept as a private CI artifact - not in the APK, not in
# the release - so only we can retrace a trace.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# ------------------------------------------------------------ keeps
# JNI resolves by symbol name (Java_com_sachinbaria_easyvoice_EasyVoiceTtsService_*),
# so these native methods must keep theirs. They are @JvmStatic members of the
# service's companion, which puts them on EasyVoiceTtsService itself -- there is
# deliberately no NativeEngine class any more (owner, 2026-09-09), because a
# class holding native methods cannot be renamed or merged away and so always
# showed up in a decompile. Nothing else in the app is reached by name: the only
# two reflection sites read framework names (TextToSpeech.mCurrentEngine,
# android resource ids).
#
# The service itself is already kept by the manifest, so this rule is only about
# the METHOD names.
-keepclassmembers class com.sachinbaria.easyvoice.EasyVoiceTtsService {
    native <methods>;
}

# --------------------------------------------------- Kotlin null checks
# Every public Kotlin function with a non-null parameter compiles to a
# leading Intrinsics.checkNotNullParameter(...) -- a call plus the
# parameter-name string constant, in EVERY such method in the app. They
# exist to turn "Java handed Kotlin a null" into a clear exception at the
# boundary, and R8 does not drop them on its own even in full mode.
#
# They are removable HERE because nothing can hand this app a null through
# a non-null parameter:
#   * the framework entry points all declare their parameters NULLABLE
#     (onSynthesizeText(request: SynthesisRequest?, callback: SynthesisCallback?),
#     onLoadLanguage(langCode: String?, ...)), so no check is generated for
#     them in the first place;
#   * the JNI boundary is the other place a null could arrive, and every
#     entry point in tts_engine_core.cpp returns NewStringUTF/NewObjectArray
#     and can never return null -- and every Kotlin call into it is inside a
#     try/catch anyway.
# What it costs: a null arriving from somewhere unforeseen would NPE further
# in rather than at the parameter. That is the whole trade.
-assumenosideeffects class kotlin.jvm.internal.Intrinsics {
    static void checkNotNullParameter(java.lang.Object, java.lang.String);
    static void checkNotNullExpressionValue(java.lang.Object, java.lang.String);
    static void checkExpressionValueIsNotNull(java.lang.Object, java.lang.String);
    static void checkParameterIsNotNull(java.lang.Object, java.lang.String);
    static void checkNotNull(java.lang.Object, java.lang.String);
}

# ------------------------------------- android.util.Log is NOT stripped
# The obvious next line would be -assumenosideeffects on android.util.Log,
# and it is WRONG here. Measured before deciding: the app calls it at five
# sites, but EasyVoiceLogger calls it too -- Log.e/Log.w for logcat AND
# Log.getStackTraceString, which is what puts a stack trace INTO
# easy_voice.log, the file the owner shares when reporting a bug. Stripping
# it would delete that trace from the log file, and would save nothing worth
# having: the message strings are built by our own code and handed to
# EasyVoiceLogger, so they stay in the APK either way. Do not add it.

# ------------------------------------- Log.v / Log.d / Log.i calls go (2026-11-06)
# R8's own option, read in R8 9.5.29 (ProguardConfigurationParser accepts
# -maximumremovedandroidloglevel <int>; LogMethodOptimizer does the work):
# every android.util.Log call at VERBOSE(2), DEBUG(3) or INFO(4) becomes the
# constant 0, and Log.isLoggable(tag, level <= 4) becomes false, so the strings
# built only for them go as well. This is NOT the rule warned about above:
# WARN, ERROR and getStackTraceString stay, so EasyVoiceLogger (it calls only
# Log.e and Log.w) and easy_voice.log are untouched. Measured on the release
# dex: 12 of the libraries' 18 debug/info calls went (every Log.d, and Log.i
# with tag and message). The 6 that pass a Throwable stay: LogMethodOptimizer
# matches only the (tag, msg) overload of each level.
-maximumremovedandroidloglevel 4

# THE INBUILT PIPER VOICES (owner, 2026-11-25).
# libeasyvoicepiper.so's JNI names are resolved by name, like the core's.
-keepclassmembers class com.sachinbaria.easyvoice.PiperNative {
    native <methods>;
}
# ONNX Runtime's Java API is driven from its own native code: libonnxruntime4j_jni
# looks its classes, constructors and fields up by name (FindClass/GetMethodID),
# and the aar's consumer rules keep only its telemetry classes. Without this R8
# full mode renames them and the first inference throws NoSuchMethodError.
#
# EXCEPT ITS TELEMETRY (2026-12-15): ai.onnxruntime.telemetry.* (1DS's HttpClient,
# its requests, connectivity and power receivers) and TelemetryInitializer, the
# provider that alone creates them -- and that the manifest removes. Nothing else
# reaches them: libonnxruntime4j_jni names none of them (its strings, read in
# the 1.32.0 aar), and libonnxruntime.so only exports their natives, bound when
# Java calls them, with no FindClass of them; CI's ONNX Runtime is built without
# telemetry at all. So they were dead code kept by name in every APK. The aar's
# own rules for them are ignored in build.gradle.kts (keepRules.ignoreFrom).
# Ten classes go (-8,500 dex bytes, -4.4 KB per APK, measured). HttpClient itself
# and two classes in its native methods' descriptors stay: ONNX Runtime marks it
# androidx's @Keep, and androidx.annotation's own rule (app-wide) keeps it --
# R8's -whyareyoukeeping says so.
-keep class !ai.onnxruntime.telemetry.**, !ai.onnxruntime.TelemetryInitializer, ai.onnxruntime.** { *; }

# JNA, WHICH PHONON CALLS ITS C LIBRARY THROUGH (2026-12-31). R8 full mode renames the interface and the callback class
# that JNA looks up BY NAME from native code, and the release build then fails when it loads the library - upstream's
# Android README says exactly this and ships these two lines (xn-ptts android/README.md). java.awt is referenced by JNA's
# desktop classes, which this app never touches; without the warning suppression R8 fails the build on the missing ones.
-keep class com.sun.jna.** { *; }
-keep class * implements com.sun.jna.** { *; }
# A STRUCTURE IS NOT "implements com.sun.jna" - IT EXTENDS Structure (2027-01-01, the audit's third finding, and it is
# release-only: debug and the emulator harnesses never run R8). PhononTTS.Result extends com.sun.jna.Structure, which
# neither rule above matches, and the names JNA needs live only in the @Structure.FieldOrder string, which R8 does not
# rewrite. Under R8 full mode the struct's fields could be renamed or its class shrunk away, and the first line of every
# speak would fail - silently, in the build he actually runs.
-keep class com.sachinbaria.easyvoice.PhononTTS$Result { *; }
-dontwarn java.awt.**
