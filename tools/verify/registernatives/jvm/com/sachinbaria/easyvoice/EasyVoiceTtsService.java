// A stand-in with the real natives' declarations (Kotlin's @JvmStatic external
// funs are static natives on this class). See run.sh.
//
// ONE, NOT FIVE (2026-12-28). The four setters left the service's companion when the app stopped publishing to
// the core - EngineSettings holds those settings and the port reads them - so the table no longer registers them
// and this file no longer declares or calls them. Their C++ bodies stay exported for the harnesses that link
// them by name, exactly as processDirect's does; they are simply not part of the app's JNI surface any more.
//
// FIVE, NOT EIGHT (2026-12-25). The app reads through PortDirect in Kotlin now, so 26b349c5 took
// processDirect, nativeFoldAndDetect and detectWindowOrSpans out of the service's companion and the
// C++ stopped binding them - this file calls what the class declares and the table registers, or the
// JVM phase asks for a method that no longer exists and reports UnsatisfiedLinkError as if the
// registration were broken. The three bodies stay exported for the eight harnesses that link them by
// name; they are simply no longer part of the app's JNI surface.
package com.sachinbaria.easyvoice;
public class EasyVoiceTtsService {
    static native void nativeRewarmTables();
    public static void main(String[] a) {
        System.load(a[0]);
        nativeRewarmTables();
        System.out.println("bound by RegisterNatives: the one declared native returned "
                + "(nativeRewarmTables) - an unbound one throws UnsatisfiedLinkError here");
    }
}
