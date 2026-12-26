import java.util.*;

// THE REFERENCE, AND IT IS NOT OURS: AutoTTS 5.7.7.18's own language tables and
// its own c3.e, transcribed statement for statement from the shipped APK's
// decompilation. The class this comes from is
//
//     autotts_reference/decompiled_java/c3/e.java        (CFR 0.152)
//
// and run.sh refuses to run unless that file still hashes to the value recorded
// in reference.sha256, pin.py has re-read it and found every literal and every
// statement below still in it, and codes.txt is the CLD2 table the sweep is
// pinned to. So this file cannot drift from the reference, and the reference
// cannot be swapped for something that agrees with us.
//
// WHAT IT IS FOR. c3.e is what AutoTTS asks when it turns a detected code into
// the language name it looks up in its voice list: e.a cuts the tag at the first
// '-' or '_', e.c maps the tag to an ISO 639-2 code or refuses it (null), and
// e.b is the reverse direction the same table serves. The Kotlin the app ships
// for exactly this is IsoCodes.normalizeTag / IsoCodes.toIso3 / IsoCodes.toIso2
// (docs/AUTOTTS_MAP.md maps the three by name), and the harness compiles the
// REAL IsoCodes.kt and compares it against THIS, code by code, over every code
// CLD2's full build can return.
//
// ONE THING IS NOT TRANSCRIBED AS PRINTED. c3/e.java's static block carries CFR's
// "Loose catch block": the catch clause of the original try was printed BELOW the
// loop it belonged to, which is a compile error ('catch' without 'try'). The
// clause is put back where it belongs, around the build, which is what the
// decompiled comment says it was. Nothing else differs, and the case it guards --
// a Locale whose ISO3 language is missing -- does not arise on the JDK the
// harness runs (188 of 188 ISO languages answer; see run.sh's own note).
public final class AutoTtsCodes {

    // e.c: bibliographic ISO 639-2 -> terminological
    static final String[][] C = {
        {"alb", "sqi"}, {"arm", "hye"}, {"baq", "eus"}, {"bur", "mya"}, {"chi", "zho"},
        {"cze", "ces"}, {"dut", "nld"}, {"fre", "fra"}, {"geo", "kat"}, {"ger", "deu"},
        {"gre", "ell"}, {"ice", "isl"}, {"mac", "mkd"}, {"mao", "mri"}, {"may", "msa"},
        {"per", "fas"}, {"rum", "ron"}, {"slo", "slk"}, {"tib", "bod"}, {"wel", "cym"}
    };
    // e.d: ISO 639-1 -> terminological
    static final String[][] D = {
        {"sq", "sqi"}, {"hy", "hye"}, {"eu", "eus"}, {"my", "mya"}, {"zh", "zho"},
        {"cs", "ces"}, {"nl", "nld"}, {"fr", "fra"}, {"ka", "kat"}, {"de", "deu"},
        {"el", "ell"}, {"is", "isl"}, {"mk", "mkd"}, {"mi", "mri"}, {"ms", "msa"},
        {"fa", "fas"}, {"ro", "ron"}, {"sk", "slk"}, {"bo", "bod"}, {"cy", "cym"}
    };
    // e.e: the Chinese variants that answer "zh" to an engine
    static final String[] E = {"cmn", "lzh", "gan", "hak", "wuu", "hsn", "cjy", "nan", "mnp"};
    // e.f: languages with no ISO 639-1 code, known by themselves
    static final String[] F = {"fil", "ceb", "haw", "hmn", "war", "nso", "syr", "chr", "lus", "sco"};

    static final Map<String, String> A;   // e.a: iso2 -> iso3
    static final Map<String, String> B;   // e.b: iso3 -> iso2

    static {
        Map<String, String> iso2to3 = new HashMap<>(256);
        Map<String, String> iso3to2 = new HashMap<>(320);
        try {
            for (String iso2 : Locale.getISOLanguages()) {
                String iso3 = new Locale(iso2).getISO3Language();
                if (iso3 == null || iso3.isEmpty()) continue;
                iso2to3.put(iso2, iso3);
                if (!iso3to2.containsKey(iso3)) iso3to2.put(iso3, iso2);
            }
            for (String[] p : D) { iso2to3.put(p[0], p[1]); iso3to2.put(p[1], p[0]); }
            for (String[] p : C) {
                String iso2 = iso3to2.get(p[1]);
                if (iso2 == null) continue;
                iso3to2.put(p[0], iso2);
            }
            iso2to3.put("iw", "heb"); iso2to3.put("he", "heb");
            iso2to3.put("in", "ind"); iso2to3.put("id", "ind");
            iso2to3.put("ji", "yid"); iso2to3.put("yi", "yid");
            iso3to2.put("heb", "he"); iso3to2.put("ind", "id"); iso3to2.put("yid", "yi");
            for (String v : E) iso3to2.put(v, "zh");
            iso3to2.put("zho", "zh");
            iso3to2.put("yue", "yue");
            for (String code : F) { iso3to2.put(code, code); iso2to3.put(code, code); }
            A = Collections.unmodifiableMap(iso2to3);
            B = Collections.unmodifiableMap(iso3to2);
        } catch (Exception ex) {
            // A HALF-BUILT REFERENCE MUST NOT BE COMPARED AGAINST. e.java swallows
            // this; a harness that swallowed it would compare against null maps and
            // report differences that are its own.
            throw new IllegalStateException("AutoTTS's table build threw", ex);
        }
    }

    private AutoTtsCodes() {}

    // e.a: the tag cut at the first '-' or '_', trimmed and lowercased; null when
    // there is nothing left.
    public static String a(String tag) {
        if (tag == null) return null;
        tag = tag.trim();
        if (tag.isEmpty()) return null;
        int cut = tag.length();
        for (int i = 0; i < tag.length(); i++) {
            char ch = tag.charAt(i);
            if (ch == '-' || ch == '_') { cut = i; break; }
        }
        return tag.substring(0, cut).toLowerCase(Locale.ROOT);
    }

    // e.b: a tag as an ISO 639-1 code, or null.
    public static String b(String tag) {
        tag = a(tag);
        if (tag == null) return null;
        String hit = B.get(tag);
        if (hit != null) return hit;
        if (tag.length() == 2 && A.containsKey(tag)) return tag;
        return null;
    }

    // e.c: a tag as an ISO 639-2 code, or null when AutoTTS cannot name it.
    public static String c(String tag) {
        tag = a(tag);
        if (tag == null) return null;
        String hit = A.get(tag);
        if (hit != null) return hit;
        if (tag.length() == 3) {
            String iso2 = B.get(tag);
            if (iso2 != null) {
                String back = A.get(iso2);
                return back != null ? back : tag;
            }
        }
        return null;
    }
}
