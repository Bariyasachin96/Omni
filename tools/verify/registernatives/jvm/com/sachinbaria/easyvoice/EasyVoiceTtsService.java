// A stand-in with the real natives' declarations (Kotlin's @JvmStatic external
// funs are static natives on this class). See run.sh.
//
// FIVE, NOT EIGHT (2026-12-25). The app reads through PortDirect in Kotlin now, so 26b349c5 took
// processDirect, nativeFoldAndDetect and detectWindowOrSpans out of the service's companion and the
// C++ stopped binding them - this file calls what the class declares and the table registers, or the
// JVM phase asks for a method that no longer exists and reports UnsatisfiedLinkError as if the
// registration were broken. The three bodies stay exported for the eight harnesses that link them by
// name; they are simply no longer part of the app's JNI surface.
package com.sachinbaria.easyvoice;
public class EasyVoiceTtsService {
    static native void setReadingSettings(String[] codes, int[] values);
    static native void setIsoMap(String[] iso2, String[] iso3);
    static native void setLanguageHints(String[] langs);
    static native void setDetectSets(String[] detectOkIso3, String[] enabledLangs);
    static native void nativeRewarmTables();
    public static void main(String[] a) {
        System.load(a[0]);
        setLanguageHints(new String[]{"en", "hi"});
        setDetectSets(new String[]{"eng", "hin"}, new String[]{"en", "hi"});
        setIsoMap(new String[]{"en", "hi"}, new String[]{"eng", "hin"});
        setReadingSettings(new String[]{"eng", "hin", "mix", "", "", "", "eng"}, new int[]{0, 0, 0, 1, 0, 1, 1, 0, 1, 0});
        nativeRewarmTables();
        System.out.println("bound by RegisterNatives: all five declared natives returned "
                + "(setLanguageHints, setDetectSets, setIsoMap, setReadingSettings, nativeRewarmTables)"
                + " - an unbound one throws UnsatisfiedLinkError here");
    }
}
