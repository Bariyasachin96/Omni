#!/usr/bin/env python3
"""The fold touches presentation forms, never a character that carries sound.

Reads the two tables the fold actually uses -- FancyFold.MAP (AutoTTS 5.7.7.26's
clsCLD2.a, transcribed by emit_fold.py) and UnicodeData.fold (the styling
compatibility forms from gen_tables.py) -- and reports, for every code point on
the left of a mapping, its general category and its script.

A pass is: 0 combining marks (M*), and 0 characters in any script that has its
own named character table. Those are the characters whose identity is a
decision -- a matra, a vowel sign, an anusvara, a nukta, a virama -- and the
fold must not touch them, because turning one into another would be rewriting a
character to force a pronunciation.

    tools/verify/foldcheck/check.py --repo .
"""
import argparse, os, re, sys

SCRIPTS = ["Devanagari", "Bengali", "Gurmukhi", "Gujarati", "Oriya", "Tamil", "Telugu",
           "Kannada", "Malayalam", "Sinhala", "Arabic", "Hebrew", "Thai", "Lao",
           "Khmer", "Myanmar", "Tibetan"]


def load_ucd(ucd):
    cat = {}
    for line in open(os.path.join(ucd, "UnicodeData.txt"), encoding="utf-8"):
        f = line.split(";")
        cat[int(f[0], 16)] = f[2]
    script = []
    for line in open(os.path.join(ucd, "Scripts.txt"), encoding="utf-8"):
        line = line.split("#")[0].strip()
        if not line:
            continue
        rng, name = [x.strip() for x in line.split(";")]
        a, b = rng.split("..") if ".." in rng else (rng, rng)
        script.append((int(a, 16), int(b, 16), name))
    script.sort()
    return cat, script


def script_of(script, cp):
    for a, b, name in script:
        if a <= cp <= b:
            return name
        if a > cp:
            break
    return "Unknown"


def table(repo, path, name):
    src = open(os.path.join(repo, path), encoding="utf-8").read()
    m = re.search(name + r' = "([^"]+)"', src)
    if not m:
        sys.exit("could not find %s in %s" % (name, path))
    return [int(x) for x in m.group(1).split(",")]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--repo", default=".")
    a = ap.parse_args()
    ucd = os.path.join(a.repo, "tools/unicode/ucd")
    cat, script = load_ucd(ucd)

    kt = "app/src/main/java/com/sachinbaria/easyvoice"
    autotts = table(a.repo, kt + "/FancyFold.kt", "MAP_D")
    left_autotts = [autotts[i] for i in range(0, len(autotts), 2)]
    fold = table(a.repo, kt + "/UnicodeData.kt", "FOLD_D")
    left_unicode = [fold[i] for i in range(0, len(fold), 3)]

    bad = 0
    for label, cps in (("FancyFold (AutoTTS)", left_autotts), ("UnicodeData.fold", left_unicode)):
        marks = [c for c in cps if cat.get(c, "Cn").startswith("M")]
        named = [c for c in cps if script_of(script, c) in SCRIPTS]
        scripts = sorted({script_of(script, c) for c in cps})
        print("%-22s %4d mappings  combining marks %d  in a named script %d  scripts %s"
              % (label, len(cps), len(marks), len(named), ",".join(scripts)))
        for c in marks + named:
            print("    U+%04X %s %s" % (c, cat.get(c, "Cn"), script_of(script, c)))
        bad += len(marks) + len(named)
    if bad:
        print("FAIL: %d character(s) with sound on the left of the fold" % bad)
        return 1
    print("PASS: the fold moves presentation forms only")
    return 0


if __name__ == "__main__":
    sys.exit(main())
