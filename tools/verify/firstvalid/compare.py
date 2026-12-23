#!/usr/bin/env python3
"""The Kotlin against the core, with the one deliberate difference named.

The core tests the UTF-16 unit, so for a character above U+FFFF it tests a
surrogate - which is never a digit - and answers the character itself. An astral
digit (Osmanya, the extended Indic digits, the mathematical ones) is therefore not
skipped there. Ours decodes first and skips every Nd digit, which is what the
function is for: a digit is not evidence of a script. Every such difference is
counted; any other difference fails.

    compare.py cases.txt core.out ours.out
"""
import os
import sys

UCD = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", "unicode", "ucd")


def astral_digits():
    out = set()
    for line in open(os.path.join(UCD, "DerivedGeneralCategory.txt"), encoding="utf-8"):
        line = line.split("#")[0].strip()
        if not line:
            continue
        f = [x.strip() for x in line.split(";")]
        if f[1] != "Nd":
            continue
        rng = f[0]
        lo, hi = rng.split("..") if ".." in rng else (rng, rng)
        out.update(range(int(lo, 16), int(hi, 16) + 1))
    return out


cases = [l for l in open(sys.argv[1], encoding="utf-8").read().split("\n")]
a = open(sys.argv[2], encoding="utf-8").read().split("\n")
b = open(sys.argv[3], encoding="utf-8").read().split("\n")
digits = astral_digits()
over = bad = 0
for c, x, y in zip(cases, a, b):
    if x == y or not c:
        continue
    cp = ord(c[0])
    if cp > 0xFFFF and cp in digits and y == "61":
        over += 1
        continue
    bad += 1
    if bad <= 5:
        print("     case %r core=%s ours=%s" % (c, x, y))
print("OVERRIDE %d BAD %d" % (over, bad))
sys.exit(1 if bad else 0)
