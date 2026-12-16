// A stand-in with the real natives' declarations (PiperNative's @JvmStatic
// external funs are static natives on that class). See run.sh.
package com.sachinbaria.easyvoice;
import java.nio.charset.StandardCharsets;
public class PiperNative {
    static native int espeakInit(byte[] dir);
    static native int espeakVoice(byte[] name);
    static native byte[] espeakPhonemes(byte[] text);
    static native int espeakCompile(byte[] dir, byte[] name);
    public static void main(String[] a) {
        System.load(a[0]);
        int init = espeakInit(a[1].getBytes(StandardCharsets.UTF_8));
        int voice = espeakVoice("en-us".getBytes(StandardCharsets.UTF_8));
        byte[] p = espeakPhonemes("Hello world.".getBytes(StandardCharsets.UTF_8));
        String ph = p == null ? "null" : new String(p, StandardCharsets.UTF_8).replace('\u001F', '|').replace('\u001E', '/');
        // espeakCompile reached through its registration: no sources in that
        // folder, so eSpeak NG's compiler answers an error (-5) and writes nothing.
        int compile = espeakCompile("/nonexistent/".getBytes(StandardCharsets.UTF_8), "en".getBytes(StandardCharsets.UTF_8));
        System.out.println("Piper bound by RegisterNatives: init " + init + ", voice " + voice + ", phonemes " + ph + ", compile without sources " + compile);
        if (init != 0 || voice != 0 || p == null || p.length == 0 || compile != -5) System.exit(1);
    }
}
