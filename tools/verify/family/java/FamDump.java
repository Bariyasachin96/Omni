import java.io.*;
import java.util.*;

// The family a.java answers for each code point: primary, then its members in
// the iteration order the reference itself uses. This is the table's source.
public class FamDump {
    public static void main(String[] argv) throws Exception {
        PrintStream ps = new PrintStream(new BufferedOutputStream(
            new FileOutputStream(FileDescriptor.out), 1 << 20), false, "UTF-8");
        for (int cp = 0; cp <= 0x10FFFF; cp++) {
            ScriptFam.a fam = ScriptFam.e(cp, null);
            StringBuilder sb = new StringBuilder();
            sb.append(Integer.toHexString(cp)).append(' ');
            if (fam == null) { sb.append("null|"); }
            else {
                String p = fam.b();
                sb.append(p == null ? "null" : p).append('|');
                boolean first = true;
                for (Object o : fam.a()) { if (!first) sb.append(','); sb.append((String) o); first = false; }
            }
            ps.println(sb);
        }
        ps.flush();
    }
}
