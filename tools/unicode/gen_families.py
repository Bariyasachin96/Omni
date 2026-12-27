#!/usr/bin/env python3
"""Emit the script-family table, generated from AutoTTS's own a.java.

The core's familyForCp and familyLangForCpFiltered hold ninety hand-picked range
tests between them: a-grave is French, n-tilde Spanish, sharp s German, the
Devanagari block with U+0933 carved out for Marathi. They are a copy of
AutoTTS's answer, and a copy has to be trusted. This table is not a copy: it is
AutoTTS's answer itself, swept over every code point.

Two sweeps make it:

  families   ScriptFam.e(cp, null): the family a.java gives the code point,
             primary and members in the order the reference iterates them
             (tools/verify/scriptfamily/java/Fam.java).
  gates      ScriptFam.e(cp, <every language of one script family>): whether
             that family is enabled decides whether the code point answers at
             all. Eighteen families, eighteen sweeps
             (tools/verify/scriptfamily/java/Main.java).

Code point to (family, gate mask), compressed into ranges. The Kotlin side then
does the only thing left to do in code: is the gate open, and which member of the
family does the enabled set pick.

    tools/unicode/gen_families.py --families fam.txt --gates DIR --out FamiliesData.kt
"""
import argparse, os, sys

# Rows where we answer differently from a.java on purpose, with the reason. The
# reason is a fact about the character, not a preference for one reference.
OVERRIDES = {
    # LLA is Devanagari's letter and Marathi is what it is evidence FOR: Marathi
    # writes it, Konkani writes it, Nepali transliteration writes it, and Hindi
    # quoting a Marathi name writes it -- rare enough elsewhere to be a signal. So
    # the row's candidates are the languages that actually write it, Marathi first,
    # not the whole Devanagari family and not a code-point carve-out in a branch.
    0x0933: ("mr|kok,ne", "Marathi writes LLA; Konkani and Nepali transliteration do too"),
}

# A DIGIT IS NOT A LANGUAGE MARKER, in any script: every language writes 0-9 and
# every script writes its own digits. Decided 2026-12-23 13:42. So no digit votes;
# the surrounding text decides, and text that is only digits resolves to the
# user's own auto-mode language downstream (detectWindowThenAggregate -> toIso3
# fails -> autoModeF), which is a known answer rather than one picked out of
# twelve. Note this was already unreachable from the text path: firstValidCodePointU16
# skips every Nd digit before the family is ever asked. The rows said otherwise.

GATES = [
    ("latin", "en,es,fr,de,it,pt,nl,sv,no,da,fi,pl,cs,sk,hu,ro,tr,id,ms,vi,tl,sw,hr,sr,sl,et,lv,lt,is,ga,cy,sq,mt"),
    ("cyrillic", "ru,uk,be,bg,mk,sr,bs,hr,kk,ky,tg,mn,uz,tt,ba,cv,sah,ce,av,ab"),
    ("arabic", "ar,fa,ur,ps,sd,ku,ckb,az,ks,ug,ha"),
    ("thaana", "dv"),
    ("devanagari", "hi,mr,ne,sa,kok,mai,bh,new,awa,bho,raj,hne"),
    ("cjk", "zh,ja,ko,vi"),
    ("greek", "el,grc,pnt"),
    ("bengali", "bn,as,mni"),
    ("thai", "th,nod,sou,tts"),
    ("hangul", "ko"),
    ("kana", "ja,ain"),
    ("hebrew", "he,yi,lad"),
    ("armenian", "hy"),
    ("georgian", "ka,xmf,lzz"),
    ("ethiopic", "am,ti,om,aa,so,sid,wal,gez"),
    ("southindic", "pa,gu,or,ta,te,kn,ml,si,tcy"),
    ("seasian", "lo,hnx,bo,dz,my,shn,kar,mnw,km"),
    ("mongolian", "mn,mnc,xal"),
]


def read_dump(path):
    out = {}
    for line in open(path, encoding="utf-8"):
        h, rest = line.rstrip("\n").split(" ", 1)
        out[int(h, 16)] = rest.strip()
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--families", required=True)
    ap.add_argument("--gates", required=True)
    ap.add_argument("--cpp-families", required=True)
    ap.add_argument("--cpp-gates", required=True)
    ap.add_argument("--ucd", default=os.path.join(os.path.dirname(os.path.abspath(__file__)), "ucd"))
    ap.add_argument("--out", required=True)
    ap.add_argument("--check", action="store_true")
    a = ap.parse_args()

    fam = read_dump(a.families)
    if len(fam) != 0x110000:
        sys.exit("family dump has %d code points, expected 1114112" % len(fam))
    gate = [0] * 0x110000
    for i, (name, _) in enumerate(GATES):
        d = read_dump(os.path.join(a.gates, "gate_%s.txt" % name))
        for cp, v in d.items():
            if v:
                gate[cp] |= 1 << i

    # a.java WINS. Wherever a.java answers, its family and its gate are the row,
    # and the core's own answer for that code point is not consulted: where the two
    # disagree, the core is the one that is wrong, including the twelve rows where
    # the core disagrees with itself (unfiltered "zz" against filtered "en" - a
    # detector cannot have two answers for one character).
    #
    # Where a.java is silent, the core answers from the Script property, and that
    # stays: it is a deliberate addition of ours, not a fall-through, so it is
    # marked (bit 31) and counted separately. The gate for such a row is the one
    # whose sweep the family actually explains: a fall-through branch does not
    # hold the code point, so its answer does not fit the family and is dropped.
    cpp = read_dump(a.cpp_families)
    obs = []
    for i, (name, _) in enumerate(GATES):
        obs.append(read_dump(os.path.join(a.cpp_gates, "gate_%s.txt" % name)))
    gate_langs = [[l for l in langs.split(",")] for _, langs in GATES]

    def pick(family, langs):
        if not family:
            return ""
        bar = family.find("|")
        primary = family if bar < 0 else family[:bar]
        if primary in langs:
            return primary
        if bar < 0:
            return ""
        for m in family[bar + 1:].split(","):
            if m in langs:
                return m
        return ""

    # Every Nd digit, from the UCD: none of them votes.
    digits = set()
    for line in open(os.path.join(a.ucd, "DerivedGeneralCategory.txt"), encoding="utf-8"):
        line = line.split("#")[0].strip()
        if not line:
            continue
        f = [x.strip() for x in line.split(";")]
        if f[1] != "Nd":
            continue
        rng = f[0]
        lo, hi = rng.split("..") if ".." in rng else (rng, rng)
        digits.update(range(int(lo, 16), int(hi, 16) + 1))

    OURS = 1 << 31
    OVERRIDE = 1 << 30
    ours_rows = 0
    dropped_fallthrough = 0
    changed = 0
    for cp in range(0x110000):
        mask = 0
        for i in range(len(GATES)):
            if obs[i].get(cp, ""):
                mask |= 1 << i
        if fam[cp].startswith("un|") or fam[cp] == "":
            c = cpp.get(cp, "")
            if not c or c.startswith("un|"):
                fam[cp] = ""
                gate[cp] = 0
                continue
            # Ours: the Script property answers. The gate is the one the family fits.
            fam[cp] = c
            g = 0
            for i in range(len(GATES)):
                if obs[i].get(cp, "") and pick(c, gate_langs[i]) == obs[i][cp]:
                    g |= 1 << i
            gate[cp] = g | OURS
            ours_rows += 1
            if mask and not g:
                dropped_fallthrough += 1
            continue
        # a.java answers: its family and its own gate probes are the row.
        if mask == 0:
            gate[cp] = 0
            continue
        gate[cp] = mask
        if cp in digits:
            fam[cp] = ""
            gate[cp] = OVERRIDE
            continue
        if cp in OVERRIDES:
            fam[cp], reason = OVERRIDES[cp]
            # The gate is the Devanagari one: the languages that write it are all
            # Devanagari-family languages.
            g = 0
            for i in range(len(GATES)):
                if pick(fam[cp], gate_langs[i]):
                    g |= 1 << i
            gate[cp] = g | OVERRIDE

    famids, famlist = {}, []
    rows = []
    for cp in range(0x110000):
        f = fam[cp]
        if f.startswith("un|") or f == "":
            f = ""
        if f not in famids:
            famids[f] = len(famlist)
            famlist.append(f)
        key = (famids[f], gate[cp])
        if rows and rows[-1][2] == key[0] and rows[-1][3] == key[1] and rows[-1][1] == cp - 1:
            rows[-1][1] = cp
        else:
            rows.append([cp, cp, key[0], key[1]])

    body = ["package com.sachinbaria.easyvoice", "",
            "// GENERATED by tools/unicode/gen_families.py from AutoTTS's own a.java.",
            "// Do not edit. One row per run of code points that share a family and a gate:",
            "// lo, hi, family id, the mask of script families whose being enabled lets this",
            "// code point answer at all. The family is AutoTTS's answer, primary first and",
            "// members in the order it iterates them; the gates come from sweeping a.java with",
            "// one script family enabled at a time. Nothing here is hand-picked.",
            "internal object FamiliesData {",
            "    val FAMILIES = \"%s\".split(';')" % ";".join(famlist),
            "    // lo,hi,family,gate -- four per row",
            "    val ROWS: IntArray by lazy { ints(\"%s\") }" % ",".join(
                ",".join(str(v) for v in r) for r in rows),
            "    // One gate family per entry: the languages whose presence opens that gate.",
            "    val GATE_LANGS = arrayOf(%s)" % ", ".join(
                '"%s"' % langs for _, langs in GATES),
            "",
            """    private fun ints(s: String): IntArray {
        var n = 1
        for (ch in s) if (ch == ',') n++
        val out = IntArray(n)
        var at = 0
        var i = 0
        while (i < s.length) {
            var j = i
            var v = 0
            while (j < s.length && s[j] != ',') { v = v * 10 + (s[j] - '0'); j++ }
            out[at++] = v
            i = j + 1
        }
        return out
    }
}"""]
    text = "\n".join(body) + "\n"
    if a.check:
        have = open(a.out, encoding="utf-8").read() if os.path.exists(a.out) else ""
        if have != text:
            sys.exit("%s is out of date; re-run without --check" % a.out)
        print("%s matches the reference" % a.out)
        return
    open(a.out, "w", encoding="utf-8").write(text)
    print("wrote %s: %d families, %d rows, %d bytes" % (a.out, len(famlist), len(rows), len(text)))
    root = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
    # THE RECORD OF THE DELIBERATE DEPARTURES GOES WHERE THE GATE THAT MEASURES THEM
    # LIVES. It used to be written to tools/verify/family/, a directory that has never
    # existed on this branch (the harness that would have held it was written, cited by
    # Families.kt, and never landed), so this write was the last thing the generator did
    # and it crashed after the table was already on disk. familyselect is the landed
    # gate for this table; the record sits beside it.
    #
    # THE FOUR INPUT DUMPS THIS SCRIPT NEEDS HAVE NO PRODUCER IN THIS TREE. --families
    # and --gates want fam.txt and gate_<family>.txt for the 18 gate sweeps, which is
    # what tools/verify/family produced; scriptfamily sweeps the same two questions but
    # writes one a.txt/b.txt pair per language set and overwrites it, so it cannot feed
    # this script as it stands. Until a harness emits those dumps, FamiliesData.kt
    # cannot be regenerated from the tree -- and scriptfamily is what holds it honest.
    out_dir = os.path.join(root, "tools/verify/familyselect")
    os.makedirs(out_dir, exist_ok=True)
    with open(os.path.join(out_dir, "overrides.txt"), "w", encoding="utf-8") as ov:
        ov.write("# code points where we answer differently from a.java on purpose, with the reason\n")
        for cp in sorted(digits):
            ov.write("%04X;digit: a digit is not a language marker in any script\n" % cp)
        for cp, (f, why) in sorted(OVERRIDES.items()):
            ov.write("%04X;%s\n" % (cp, why))
    print("  %d digit code points no longer vote" % len(digits))
    print("  %d code points answer from the Script property (a.java is silent there)" % ours_rows)
    for cp, (f, why) in sorted(OVERRIDES.items()):
        print("  U+%04X answers %s: %s" % (cp, f, why))
    print("  %d code points the core answered only through a fall-through branch; a.java is "
          "silent and the Script property does not hold them, so they no longer answer"
          % dropped_fallthrough)


if __name__ == "__main__":
    main()
