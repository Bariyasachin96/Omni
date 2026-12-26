// THE REFERENCE. Java's own answers -- the JDK's Character and Character.UnicodeScript -- against
// the dump of OUR Kotlin on stdin (kotlin/Dump.kt, read through run.sh).
//
// This file is the side that must not move. It reads text, it never links the app, and it cannot
// see Segmenter, SegmenterRules or UnicodeTables: a comparison between our Kotlin and our Kotlin
// would print the same green and prove nothing, which is the failure this shape rules out.
//
// THE PIN IS AN ARGUMENT, not a constant: run.sh passes tools/verify/unicode2/reference.txt, which
// records the Unicode version our tables are generated from, the JDK this verdict was established
// against, and how many code points that JDK knows. A dump whose declared version is not the pinned
// one, or a JDK whose Unicode data is OLDER than the pin, is not the comparison this harness claims:
// both FAIL here rather than pass on a weaker reference.
//
// WHAT IS COUNTED AS A DIFFERENCE. A code point the JDK's Unicode has not assigned yet cannot be
// compared -- our tables are newer by construction -- so it is counted apart ("unknown") and does
// not fail the run. Everything else must agree exactly.
//
// Output: the differing code points by name, then one HARNESS VERDICT line.

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

public class Check {

    static String hex(String s) {
        StringBuilder b = new StringBuilder();
        s.codePoints().forEach(c -> { if (b.length() > 0) b.append(' '); b.append(Integer.toHexString(c).toUpperCase()); });
        return b.toString();
    }

    static String unhex(String h) {
        StringBuilder b = new StringBuilder();
        if (h.isEmpty()) return "";
        for (String x : h.split(" ")) b.appendCodePoint(Integer.parseInt(x, 16));
        return b.toString();
    }

    // The JDK's own grouping of scripts, which is what UnicodeTables.scriptOf must reproduce: Han,
    // kana, Hangul and Bopomofo are one group, and Common, Inherited and Unknown answer "no script".
    static String group(Character.UnicodeScript s) {
        switch (s) {
            case COMMON: case INHERITED: case UNKNOWN: return null;
            case HIRAGANA: case KATAKANA: case HANGUL: case BOPOMOFO: return "HAN";
            default: return s.name();
        }
    }

    static Map<String, String> pin(String path) throws IOException {
        Map<String, String> m = new HashMap<>();
        for (String line : new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(path)), StandardCharsets.UTF_8).split("\n")) {
            String t = line.trim();
            if (t.isEmpty() || t.startsWith("#")) continue;
            int at = t.indexOf('=');
            if (at > 0) m.put(t.substring(0, at).trim(), t.substring(at + 1).trim());
        }
        return m;
    }

    static void verdict(String pass, String counts) {
        System.out.println("HARNESS VERDICT: " + pass + " unicode2 " + counts);
    }

    public static void main(String[] a) throws Exception {
        String jdk = System.getProperty("java.version");
        if (a.length < 1) {
            System.out.println("unicode2: no reference pin given -- run.sh passes tools/verify/unicode2/reference.txt");
            verdict("FAIL", "reason=no-pin jdk=" + jdk);
            System.exit(1);
        }
        Map<String, String> pin;
        try {
            pin = pin(a[0]);
        } catch (IOException e) {
            System.out.println("unicode2: the reference pin " + a[0] + " cannot be read: " + e);
            verdict("FAIL", "reason=no-pin jdk=" + jdk);
            System.exit(1);
            return;
        }
        String pinUcd = pin.getOrDefault("ucd", "");
        String pinJdk = pin.getOrDefault("jdk", "");
        int pinAssigned = Integer.parseInt(pin.getOrDefault("jdk_assigned", "0"));
        Set<Integer> reassignedToHan = new HashSet<>();
        for (String x : pin.getOrDefault("reassigned_to_han", "").split(",")) {
            if (!x.trim().isEmpty()) reassignedToHan.add(Integer.parseInt(x.trim(), 16));
        }
        if (pinUcd.isEmpty() || pinAssigned == 0) {
            System.out.println("unicode2: the reference pin " + a[0] + " has no ucd= or jdk_assigned= -- it records nothing");
            verdict("FAIL", "reason=pin-incomplete jdk=" + jdk);
            System.exit(1);
        }

        BufferedReader r = new BufferedReader(new InputStreamReader(System.in, "UTF-8"));
        int n = 0, wsBad = 0, dBad = 0, dNew = 0, cBad = 0, cNew = 0, lBad = 0, lNew = 0;
        int sBad = 0, strings = 0, nospace = 0, scBad = 0, scNew = 0, scReassigned = 0;
        int jdkAssigned = 0;
        String declaredUcd = null;
        StringBuilder show = new StringBuilder();
        Map<Integer, String> idToJdk = new HashMap<>();
        String line;
        while ((line = r.readLine()) != null) {
            String[] f = line.split("\t", -1);
            if (f[0].equals("V")) {
                declaredUcd = f[1];
                if (!f[1].equals(f[2])) {
                    System.out.println("unicode2: the two Kotlin tables declare different Unicode versions (" + f[1] + ", " + f[2] + ")");
                    scBad++;
                }
                continue;
            }
            if (f[0].equals("S")) {
                strings++;
                String in = unhex(f[1]);
                String want = hex(in.toLowerCase(Locale.ROOT));
                if (!want.equals(f[2])) {
                    sBad++;
                    if (sBad <= 5) show.append("string ").append(f[1]).append(" jdk ").append(want).append(" ours ").append(f[2]).append('\n');
                }
                continue;
            }
            n++;
            int cp = Integer.parseInt(f[1], 16);
            Character.UnicodeScript script = Character.UnicodeScript.of(cp);
            boolean assigned = Character.getType(cp) != Character.UNASSIGNED;
            if (assigned) jdkAssigned++;

            // whitespace
            boolean ws = f[2].equals("1");
            if (ws != Character.isWhitespace(cp)) {
                wsBad++;
                if (wsBad <= 5) show.append("ws ").append(f[1]).append(" ours ").append(ws ? 1 : 0).append(" jdk ").append(Character.isWhitespace(cp) ? 1 : 0).append('\n');
            }

            // digits
            int dv = Integer.parseInt(f[3]);
            int jd = Character.isDigit(cp) ? Character.digit(cp, 10) : -1;
            if (dv != jd) {
                if (!assigned && jd == -1) dNew++;
                else { dBad++; if (dBad <= 5) show.append("digit ").append(f[1]).append(" ours ").append(dv).append(" jdk ").append(jd).append('\n'); }
            }

            // currency
            boolean cur = f[4].equals("1");
            boolean jcur = (cp >= 0x80 && Character.getType(cp) == Character.CURRENCY_SYMBOL) || (cp >= 0x20A0 && cp <= 0x20CF);
            if (cur != jcur) {
                if (!assigned) cNew++;
                else { cBad++; if (cBad <= 5) show.append("currency ").append(f[1]).append(" ours ").append(cur ? 1 : 0).append(" jdk ").append(jcur ? 1 : 0).append('\n'); }
            }

            // no-space letters: nothing in the JDK answers this, so it is reported and not gated
            if (f[5].equals("1")) nospace++;

            // lowercase: String.toLowerCase(Locale.ROOT) of the one code point
            String jl = hex(new String(Character.toChars(cp)).toLowerCase(Locale.ROOT));
            if (!jl.equals(f[7])) {
                // The JDK knows nothing of a code point (or of its case) assigned after its Unicode version.
                boolean jdkOlder = !assigned || (!Character.isUpperCase(cp) && !Character.isTitleCase(cp)
                        && !f[7].equals(f[1]) && Character.getType(cp) != Character.UPPERCASE_LETTER);
                if (jdkOlder) lNew++;
                else { lBad++; if (lBad <= 8) show.append("lower ").append(f[1]).append(" jdk ").append(jl).append(" ours ").append(f[7]).append('\n'); }
            }

            // script: our id against the JDK's own script, grouped; one id may never mean two scripts
            int ours = Integer.parseInt(f[6]);
            String jdkScript = group(script);
            if (!assigned) {
                if ((ours < 0) != (jdkScript == null)) scNew++;
                continue;
            }
            if (jdkScript == null) {
                if (ours >= 0) {
                    // Reassigned to Han after the JDK's Unicode version. Pinned BY NAME in reference.txt with its
                    // source (unicode.org's code-point tool reports Han for both); any OTHER code point in this
                    // bucket is a real disagreement and still fails.
                    if (reassignedToHan.contains(cp)) scReassigned++;
                    else { if (scBad < 5) show.append("script ").append(f[1]).append(" ours ").append(ours).append(" jdk none\n"); scBad++; }
                }
                continue;
            }
            if (ours < 0) { if (scBad < 5) show.append("script ").append(f[1]).append(" ours none jdk ").append(jdkScript).append('\n'); scBad++; continue; }
            String seen = idToJdk.putIfAbsent(ours, jdkScript);
            if (seen != null && !seen.equals(jdkScript)) {
                if (scBad < 5) show.append("script ").append(f[1]).append(" id ").append(ours).append(" is ").append(seen).append(" and ").append(jdkScript).append('\n');
                scBad++;
            }
        }

        // THE REFERENCE MUST BE THE ONE THE PIN NAMES, AND AT LEAST AS NEW. A JDK with older Unicode data
        // knows fewer code points, so more of the comparison falls into "unknown" and the harness would go
        // green having measured less -- which is a silent weakening, not a pass.
        boolean ucdOk = pinUcd.equals(declaredUcd);
        boolean jdkOk = jdkAssigned >= pinAssigned;
        // A DUMP THAT DID NOT ARRIVE IS NOT A PASS. Every count above is a count of differences, so a
        // subject that printed nothing would score zero on all of them and read green. The subject must
        // have answered for every code point there is, and for the strings on stdin.
        boolean wholeDump = n == 0x110000 - 0x800 && strings > 0;

        System.out.print(show);
        System.out.println("ours     : our Kotlin (Segmenter, SegmenterRules, UnicodeTables) at UCD " + declaredUcd
                + ", the pin says " + pinUcd);
        System.out.println("reference: this JDK's Character and UnicodeScript, " + jdk + " (" + System.getProperty("java.vm.version")
                + "), " + jdkAssigned + " code points assigned; the pin records " + pinJdk + " with " + pinAssigned);
        System.out.printf("%d code points; whitespace %d differ; digits %d differ (%d newer than the JDK); "
                        + "currency %d differ (%d newer); lowercase %d differ (%d newer); %d strings (final sigma, I-dot), %d differ; "
                        + "script %d differ (%d newer, %d reassigned to Han after the JDK); no-space letters %d; %d scripts%n",
                n, wsBad, dBad, dNew, cBad, cNew, lBad, lNew, strings, sBad, scBad, scNew, scReassigned, nospace, idToJdk.size());

        String counts = "codepoints=" + n + " ws=" + wsBad + " digits=" + dBad + " currency=" + cBad
                + " lower=" + lBad + " strings=" + sBad + " script=" + scBad
                + " jdk=" + jdk + " assigned=" + jdkAssigned + " unknown=" + (n - jdkAssigned)
                + " newer=" + (dNew + cNew + lNew + scNew) + " nospace=" + nospace;

        if (!wholeDump) {
            System.out.println("unicode2: THE SUBJECT'S DUMP IS NOT WHOLE -- " + n + " code points against the "
                    + (0x110000 - 0x800) + " that exist, and " + strings + " strings. A comparison of nothing reads green,"
                    + " so this is a FAIL: the Kotlin dump did not run, or died part-way.");
            verdict("FAIL", counts + " reason=dump-truncated");
            System.exit(1);
        }
        if (!ucdOk) {
            System.out.println("unicode2: our tables declare UCD " + declaredUcd + " and the pin says " + pinUcd
                    + " -- this dump is not the tables the reference was pinned against. Re-pin " + a[0] + " or regenerate.");
            verdict("FAIL", counts + " reason=ucd-mismatch");
            System.exit(1);
        }
        if (!jdkOk) {
            System.out.println("unicode2: THIS JDK'S UNICODE IS OLDER THAN THE PIN -- " + jdkAssigned + " code points assigned against "
                    + pinAssigned + " recorded for " + pinJdk + ". The comparison would be green having measured less, so it is a FAIL:"
                    + " run on a JDK at least as new as the pin, or re-record the pin with a measured verdict.");
            verdict("FAIL", counts + " reason=reference-older");
            System.exit(1);
        }
        boolean ok = wsBad == 0 && dBad == 0 && cBad == 0 && lBad == 0 && sBad == 0 && scBad == 0;
        verdict(ok ? "PASS" : "FAIL", counts);
        System.exit(ok ? 0 : 1);
    }
}
