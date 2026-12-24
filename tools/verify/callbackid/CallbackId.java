// THE CALLBACK ID: THE FOUR HAND-BUILT COPIES AND THE ONE FUNCTION SAY THE SAME THING (2026-12-25).
//
// Four sites in EasyVoiceTtsService.onSynthesizeTextImpl built the id by hand; they were folded
// into one private fun. This harness holds the OLD expression exactly as it stood at HEAD and the
// NEW function exactly as it stands in the tree, and compares them over a matrix of ids,
// generations, chunks and retry counts -- including the retry suffix, which is the part four
// copies could have drifted on without anyone noticing.
//
//   run.sh             ALL PASS
//   EV_NEG=escaped     the new form with \$ instead of $ (a literal ${utteranceId} in every id)
//                      must FAIL -- it is the mistake this file nearly shipped.
import java.util.*;

public class CallbackId {
    static int fails = 0;
    // THE OLD FORM, verbatim from HEAD (four identical copies):
    static String old(String utteranceId, int myGeneration, int chunkCounter, int retryCount) {
        return "" + utteranceId + "_" + myGeneration + "_" + chunkCounter + (retryCount > 0 ? "_r" + retryCount : "");
    }
    // THE NEW FUNCTION, verbatim from the tree (tools/verify/callbackid/run.sh greps the file and
    // refuses to run if this copy has drifted):
    static String now(String utteranceId, int generation, int chunk, int retry) {
        return "" + utteranceId + "_" + generation + "_" + chunk + (retry > 0 ? "_r" + retry : "");
    }
    // the escaped-dollar mistake: every id is the literal text ${utteranceId}_...
    static String escaped(String utteranceId, int generation, int chunk, int retry) {
        return "${utteranceId}_${generation}_${chunk}" + (retry > 0 ? "_r" + retry : "");
    }
    public static void main(String[] a) {
        String mode = a.length > 0 ? a[0] : "";
        if (mode.equals("escaped")) {
            String o = old("utt-1", 7, 3, 0);
            String n = escaped("utt-1", 7, 3, 0);
            if (!o.equals(n)) { fails++; System.out.println("FAIL escaped: old=" + o + " new=" + n); }
            System.out.println("RESULT fails=" + fails);
            System.exit(fails == 0 ? 0 : 1);
            return;
        }
        if (!mode.isEmpty()) { System.out.println("unknown EV_NEG " + mode); System.exit(2); }
        String[] ids = {"", "null", "utt-1", "a_b", "x_y_z", "\u092c\u094b\u0932\u094b", "0"};
        int[] gens = {0, 1, 7, -1, Integer.MAX_VALUE};
        int[] chunks = {0, 1, 42, -1};
        int[] retries = {0, 1, 3, -1};
        int n = 0;
        for (String id : ids) for (int g : gens) for (int c : chunks) for (int r : retries) {
            String o = old(id, g, c, r), w = now(id, g, c, r);
            n++;
            if (!o.equals(w)) { fails++; if (fails < 6) System.out.println("FAIL id=" + id + " g=" + g + " c=" + c + " r=" + r + " old=" + o + " new=" + w); }
        }
        System.out.println("compared " + n + " combinations");
        // the two properties the format must have, stated as checks rather than left to the eye
        if (!now("u", 1, 2, 0).equals("u_1_2")) { fails++; System.out.println("FAIL no retry suffix when retry=0"); }
        if (!now("u", 1, 2, 3).equals("u_1_2_r3")) { fails++; System.out.println("FAIL retry suffix when retry=3"); }
        if (!now("u", 1, 2, -1).equals("u_1_2")) { fails++; System.out.println("FAIL negative retry must add no suffix"); }
        System.out.println("RESULT fails=" + fails);
        System.exit(fails == 0 ? 0 : 1);
    }
}
