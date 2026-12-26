package com.vnspeak.autotts;

// THE REFERENCE SIDE OF THE FAMILY SELECTION GATE: AutoTTS's own answer.
//
// This is not a re-implementation of anything. ScriptFam is AutoTTS's
// com/vnspeak/autotts/a.java, generated from the pinned decompile by
// tools/verify/familyselect/refgen.py, and this file only asks it two
// questions and prints the answers in the shape the Kotlin checkers read:
//
//   ok3 <set>       a.d(cp) -- the family when NOTHING is enabled -- walked for
//                   the code points whose language is in <set>. One line per
//                   distinct family, in order of first appearance over the
//                   sweep, because the answer depends only on the family.
//   filtered <set>  a.e(cp, <set>) -- the gated ladder the app runs whenever it
//                   has any language at all -- walked for the same set. Printed
//                   as RUNS of code points that answer the same thing, because
//                   the answer is not a function of the family: a.e dispatches
//                   on code-point ranges, so U+20 and U+212A share the family
//                   "zz|zz" and answer differently for the same set.
//
// THE WALK IS a.java's OWN. A family answers with its primary when the set
// holds it, else with the first member the family's Set iterates to that the
// set holds, else nothing -- which is what a.f does and what clsCLD2.d does
// with it. The iteration order is the family's own Set, so it is Android's
// HashSet order (refgen.py's androidSet), not the harness JVM's.
import java.util.*;

public class Dump {

    private static Set<String> setOf(String csv) {
        Set<String> s = new HashSet<String>();
        if (csv != null && !csv.isEmpty()) {
            for (String one : csv.split(",")) if (!one.isEmpty()) s.add(one);
        }
        return s;
    }

    private static String walk(ScriptFam.a fam, Set<String> allowed) {
        if (fam == null) return "";
        String primary = fam.b();
        if (primary != null && allowed.contains(primary)) return primary;
        for (Object m : fam.a()) if (m != null && allowed.contains((String) m)) return (String) m;
        return "";
    }

    private static String key(ScriptFam.a fam) {
        StringBuilder sb = new StringBuilder();
        sb.append(fam.b() == null ? "null" : fam.b()).append('|');
        boolean first = true;
        for (Object m : fam.a()) {
            if (!first) sb.append(',');
            sb.append((String) m);
            first = false;
        }
        return sb.toString();
    }

    private static void ok3(Set<String> okIso3) {
        Map<String, String> answers = new LinkedHashMap<String, String>();
        for (int cp = 0; cp <= 0x10FFFF; cp++) {
            ScriptFam.a fam = ScriptFam.d(cp);
            String k = key(fam);
            if (!answers.containsKey(k)) answers.put(k, walk(fam, okIso3));
        }
        for (Map.Entry<String, String> e : answers.entrySet()) {
            String a = e.getValue();
            System.out.println(e.getKey() + "\t" + (a.isEmpty() ? "-" : a));
        }
    }

    private static void filtered(Set<String> enabled) {
        String cur = null;
        int start = 0;
        for (int cp = 0; cp <= 0x10FFFF; cp++) {
            String a = walk(ScriptFam.e(cp, enabled.isEmpty() ? null : enabled), enabled);
            if (cp == 0) { cur = a; start = 0; }
            else if (!a.equals(cur)) {
                System.out.println(Integer.toHexString(start).toUpperCase() + "\t"
                        + Integer.toHexString(cp - 1).toUpperCase() + "\t" + (cur.isEmpty() ? "-" : cur));
                cur = a;
                start = cp;
            }
        }
        System.out.println(Integer.toHexString(start).toUpperCase() + "\t"
                + Integer.toHexString(0x10FFFF).toUpperCase() + "\t" + (cur.isEmpty() ? "-" : cur));
    }

    public static void main(String[] argv) throws Exception {
        java.io.PrintStream ps = new java.io.PrintStream(
                new java.io.BufferedOutputStream(new java.io.FileOutputStream(java.io.FileDescriptor.out), 1 << 20),
                false, "UTF-8");
        System.setOut(ps);
        String mode = argv[0];
        Set<String> set = setOf(argv.length > 1 ? argv[1] : "");
        if ("ok3".equals(mode)) ok3(set);
        else if ("filtered".equals(mode)) filtered(set);
        else throw new IllegalArgumentException("mode is ok3 or filtered, not " + mode);
        ps.flush();
    }
}
