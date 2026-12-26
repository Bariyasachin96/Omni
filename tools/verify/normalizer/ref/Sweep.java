// The reference side of tools/verify/normalizer: AutoTTS's own normaliser, every code point.
//
// Ref.java is lifted out of AutoTTS's decompiled source by slice_ref.py on each run; this asks it
// the same question our Driver.kt asks FancyFold, in the same shape -- "<from hex> <to hex>" for each
// code point it changes -- so the comparison is a diff of two answers to one question.
public final class Sweep {
    public static void main(String[] args) {
        StringBuilder out = new StringBuilder();
        for (int cp = 0; cp <= 0x10FFFF; cp++) {
            int mapped = Ref.a(cp);
            if (mapped == cp) continue;
            out.append(Integer.toHexString(cp)).append(' ').append(Integer.toHexString(mapped)).append('\n');
            if (out.length() > (1 << 20)) { System.out.print(out); out.setLength(0); }
        }
        System.out.print(out);
    }
}
