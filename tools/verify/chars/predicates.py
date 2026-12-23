#!/usr/bin/env python3
"""The generated predicate tables, against the UCD, range for range.

Reads the ranges the Kotlin segmenter reads (UnicodeData.kt, itself emitted from
the generated header) and compares each with the set the UCD defines:

  punctSpace      General_Category P* or Zs   -- punctuation and the spaces between words
  noSpaceScript   every character of a script written without spaces (a script
                  counts when more than half of its letters are Line_Break
                  SA/ID/CJ/H2/H3/JL/JV/JT)

A mismatch prints the first code points that differ, so a drift names itself.

    tools/verify/chars/predicates.py --repo .
"""
import argparse, os, re, sys

UCD = "tools/unicode/ucd"


def rows(path, field):
    out = []
    for line in open(path, encoding="utf-8"):
        line = line.split("#")[0].strip()
        if not line:
            continue
        f = [x.strip() for x in line.split(";")]
        rng = f[0]
        a, b = rng.split("..") if ".." in rng else (rng, rng)
        out.append((int(a, 16), int(b, 16), f[field]))
    out.sort()
    return out


def expand(rs):
    s = set()
    for lo, hi, _ in rs:
        s.update(range(lo, hi + 1))
    return s


def table(repo, name):
    src = open(os.path.join(repo, "app/src/main/java/com/sachinbaria/easyvoice/UnicodeData.kt"),
               encoding="utf-8").read()
    m = re.search(r"\b" + name.upper() + r'_D = "([^"]+)"', src)
    if not m:
        sys.exit("table not found: " + name)
    v = [int(x) for x in m.group(1).split(",")]
    s = set()
    for i in range(0, len(v), 2):
        s.update(range(v[i], v[i + 1] + 1))
    return s


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--repo", default=".")
    a = ap.parse_args()
    ucd = os.path.join(a.repo, UCD)
    # DerivedGeneralCategory.txt, not UnicodeData.txt: the latter collapses large
    # blocks into "<..., First>" / "<..., Last>" lines, so a range read from it
    # would miss every CJK, Hangul, Tangut and Seal code point.
    gc = {}
    for lo, hi, v in rows(os.path.join(ucd, "DerivedGeneralCategory.txt"), 1):
        for c in range(lo, hi + 1):
            gc[c] = v
    script = {}
    for lo, hi, v in rows(os.path.join(ucd, "Scripts.txt"), 1):
        for c in range(lo, hi + 1):
            script[c] = v

    punct = {c for c, v in gc.items() if v.startswith("P") or v == "Zs"}
    lb = {}
    for lo, hi, v in rows(os.path.join(ucd, "LineBreak.txt"), 1):
        for c in range(lo, hi + 1):
            lb[c] = v
    ns_lb = {"SA", "ID", "CJ", "H2", "H3", "JL", "JV", "JT"}
    letters, nospace = {}, {}
    for c, v in gc.items():
        if not v.startswith("L"):
            continue
        s = script.get(c)
        if s is None:
            continue
        letters[s] = letters.get(s, 0) + 1
        if lb.get(c) in ns_lb:
            nospace[s] = nospace.get(s, 0) + 1
    ns_scripts = {s for s in letters if letters[s] >= 20 and nospace.get(s, 0) * 2 > letters[s]}
    nospace_script = {c for c, s in script.items() if s in ns_scripts}

    bad = 0
    for name, want in (("punctSpace", punct), ("noSpaceScript", nospace_script)):
        got = table(a.repo, name)
        if got == want:
            print("%-14s %7d code points, %d ranges  OK" % (name, len(want), len(got)))
            continue
        bad += 1
        miss = sorted(want - got)[:8]
        extra = sorted(got - want)[:8]
        print("%-14s MISMATCH: %d missing, %d extra" % (name, len(want - got), len(got - want)))
        if miss:
            print("   missing: " + " ".join("U+%04X" % c for c in miss))
        if extra:
            print("   extra:   " + " ".join("U+%04X" % c for c in extra))
    print("no-space scripts: " + ", ".join(sorted(ns_scripts)))
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main())
