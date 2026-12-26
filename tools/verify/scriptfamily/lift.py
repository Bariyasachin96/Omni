#!/usr/bin/env python3
"""Lift AutoTTS's a.java out of the pinned decompile, and check the transcription.

    lift.py <pinned a.java> <java/ScriptFam.java> <out.java>

The reference this harness compares against is AutoTTS's own script-family table.
It reaches the harness in two files, and both are pinned by sha256 in
reference/PIN: the decompile (autotts_reference/, AutoTTS 5.7.7.26) and the
transcription the harness compiles (java/ScriptFam.java). The hash proves neither
has changed; this script proves the second still carries the first's DATA.

It does that by lifting a.java mechanically -- package dropped, outer class
renamed, every HashSet construction routed through androidSet() -- and then
comparing the two files' string literals, in order. a.java's table is nothing but
those literals (family primaries, members, the per-language keys), so an identical
sequence means the transcription's table is the decompile's table. The
transcription's own departures are code shape only: it names CFR's reused
temporaries in a.f() and a.g(), which is what makes the decompile compile.

THE HashSet LINE IS THE ONE THAT MATTERS. Android's libcore keeps the classic
constructor, capacity max((int)(size/.75f)+1, 16); JDK 19 replaced it with
HashMap.newHashMap(size), which gives a SMALLER table for 12 elements (16 instead
of 32) and therefore a different iteration order. a.f() and clsCLD2.d walk that
order to pick a voice, so comparing on the JDK's order would compare against the
wrong runtime. androidSet() restores the Android form wherever the harness runs.

Every anchor below is asserted: if the decompile is regenerated with a different
shape, this stops with a message instead of producing a reference nobody checked.
"""
import re
import sys

HELPER = """    // Android's libcore HashSet(Collection) is the classic OpenJDK 8..17 form:
    //     map = new HashMap<>(Math.max((int)(c.size()/.75f) + 1, 16));
    // JDK 19 replaced it with HashMap.newHashMap(c.size()), which gives a
    // SMALLER table for 12 elements (16 instead of 32) and therefore a
    // different iteration order. a.f() and clsCLD2.d walk that order, so the
    // Android form has to be restored explicitly or the comparison is against
    // the wrong runtime.
    static <T> HashSet<T> androidSet(java.util.List<T> c) {
        HashSet<T> s = new HashSet<T>(Math.max((int)(c.size() / .75f) + 1, 16));
        s.addAll(c);
        return s;
    }
"""

LITERAL = re.compile(r'"((?:[^"\\]|\\.)*)"')


def die(msg):
    sys.exit("lift.py: " + msg)


def main():
    if len(sys.argv) != 4:
        die("usage: lift.py <decompiled a.java> <java/ScriptFam.java> <out.java>")
    src, transcription, out = sys.argv[1], sys.argv[2], sys.argv[3]
    with open(src, encoding="utf-8") as fh:
        s = fh.read()

    def must(text):
        if text not in s:
            die("%r is not in %s any more, so this lift is dead and the reference "
                "must be re-read before it can be compared" % (text, src))

    must("package com.vnspeak.autotts;\n")
    s = s.replace("package com.vnspeak.autotts;\n", "", 1)
    must("public abstract class a {")
    s = s.replace("public abstract class a {", "public abstract class ScriptFam {", 1)
    must("com.vnspeak.autotts.a.")
    s = s.replace("com.vnspeak.autotts.a.", "ScriptFam.")
    must("new HashSet<String>(")
    s = s.replace("new HashSet<String>(", "androidSet(")
    must("\n    static {")
    s = s.replace("\n    static {", "\n" + HELPER + "\n    static {", 1)
    with open(out, "w", encoding="utf-8") as fh:
        fh.write(s)

    lifted = LITERAL.findall(s)
    held = LITERAL.findall(open(transcription, encoding="utf-8").read())
    if lifted != held:
        for i, (x, y) in enumerate(zip(lifted, held)):
            if x != y:
                die("%s carries %r where the decompile has %r (literal %d of %d): the "
                    "transcription is not AutoTTS's table any more"
                    % (transcription, y, x, i + 1, len(lifted)))
        die("%s carries %d literals where the decompile has %d"
            % (transcription, len(held), len(lifted)))


if __name__ == "__main__":
    main()
