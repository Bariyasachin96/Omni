// THE DRIVER FOR THE FOLD'S FIRST STEP, AND ONLY THE DRIVER (2026-12-26).
//
// The fold's first step is clsCLD2.a, AutoTTS's own ladder, which is not UCD data. The expectation
// for it is AutoTTS's decompiled source in this repo, and the a(int) text is lifted out of that file
// brace for brace on every run by tools/verify/normalizer/slice_ref.py into Ref.java - the same lift
// tools/verify/normalizer uses, so there is one reading of the reference in this tree and no second
// copy of the table to drift.
//
// This file exists because the harness has to CALL that lifted function over every code point and print
// what it answers. It contains no mapping of its own: every answer below comes from Ref.a, and a driver
// that carried a mapping would be a transcription by another name. It was the main() of the old
// Norm.java, kept verbatim in what it prints, because the reference tsv's format is what reference.py
// reads.
//
// Why not Norm.java any more: the normalizer harness re-pointed on 2026-12-26 and deleted its Java
// transcription, deliberately - "a re-point that leaves a transcription behind is half a re-point".
// This harness pinned that transcription as its reference, so on the tree after that commit it had no
// reference at all. It now reads the same decompile the normalizer reads, through the same lift.
public class FoldDriver {
    public static void main(String[] x) {
        StringBuilder sb = new StringBuilder();
        for (int cp = 0; cp <= 0x10FFFF; cp++) {
            int r = Ref.a(cp);
            if (r != cp) sb.append(Integer.toHexString(cp)).append(' ').append(Integer.toHexString(r)).append('\n');
        }
        System.out.print(sb);
    }
}
