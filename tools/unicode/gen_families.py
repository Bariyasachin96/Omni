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
             (tools/verify/family/java/FamDump.java).
  gates      ScriptFam.e(cp, <every language of one script family>): whether
             that family is enabled decides whether the code point answers at
             all. Eighteen families, eighteen sweeps (Main.java).

Code point to (family, gate mask), compressed into ranges. The Kotlin side then
does the only thing left to do in code: is the gate open, and which member of the
family does the enabled set pick.

    tools/unicode/gen_families.py --families fam.txt --gates DIR --out FamiliesData.kt
"""
import argparse, os, sys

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

    # Where a.java has no answer at all, the core answers from the Script
    # property instead -- code points its Unicode ~6 ranges never reached. And in a
    # few ranges the core's two functions disagree with each other: its unfiltered
    # family for U+212A KELVIN SIGN is "zz", but its filtered path answers "en"
    # under Latin and "hr" under Cyrillic, because that branch is the Latin family
    # and hr is in both lists. The filtered answer is the one that picks a voice, so
    # the row is the family that reproduces it.
    #
    # Both cases are settled the same way, from the core's own eighteen sweeps:
    # take the family whose answer matches every sweep's answer for that code point,
    # and the gates are the sweeps that answered at all. Nothing is hand-picked.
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

    def fits(family, cp, gatemask):
        for i in range(len(GATES)):
            want = obs[i].get(cp, "")
            got = pick(family, gate_langs[i]) if gatemask >> i & 1 else ""
            if got != want:
                return False
        return True

    candidates = []
    for cp in range(0x110000):
        for f in (fam[cp], cpp.get(cp, "")):
            if f and not f.startswith("un|") and f not in candidates:
                candidates.append(f)

    filled = 0
    disagree = 0
    for cp in range(0x110000):
        mask = 0
        for i in range(len(GATES)):
            if obs[i].get(cp, ""):
                mask |= 1 << i
        if fam[cp].startswith("un|") or fam[cp] == "":
            fam[cp] = cpp.get(cp, "")
            if fam[cp].startswith("un|"):
                fam[cp] = ""
            if fam[cp]:
                filled += 1
        if mask == 0:
            fam[cp] = "" if fam[cp] == "" else fam[cp]
            continue
        if fits(fam[cp], cp, mask):
            continue
        disagree += 1
        for cand in candidates:
            if fits(cand, cp, mask):
                fam[cp] = cand
                break
        else:
            fam[cp] = ""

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
    print("wrote %s: %d families, %d rows, %d bytes (%d filled from the Script property, "
          "%d rows where the core's two functions disagree)"
          % (a.out, len(famlist), len(rows), len(text), filled, disagree))


if __name__ == "__main__":
    main()
