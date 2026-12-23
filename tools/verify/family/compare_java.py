#!/usr/bin/env python3
"""Ours against a.java, with the deliberate overrides allowed and counted.

a.java is a check, not an oracle. A line where it answers and we differ fails,
unless the code point is one of ours that answers differently on purpose, with
its reason recorded in tools/unicode/gen_families.py; those are counted as
OVERRIDE. A line where a.java is silent and we answer is counted as ADDED (the
Script property, or an override).

    compare_java.py a.java.txt ours.txt [--allow 0933 ...]
"""
import sys

args = [a for a in sys.argv[1:] if not a.startswith("--")]
allow = set()
for i, a in enumerate(sys.argv[1:]):
    if a == "--overrides":
        for line in open(sys.argv[i + 2], encoding="utf-8"):
            line = line.strip()
            if line and not line.startswith("#"):
                allow.add(int(line.split(";")[0], 16))
        break

a = open(args[0], encoding="utf-8").read().split("\n")
b = open(args[1], encoding="utf-8").read().split("\n")
if len(a) != len(b):
    print("     line count differs")
    sys.exit(1)
added = over = bad = 0
for x, y in zip(a, b):
    if x == y:
        continue
    cp = int(x.split(" ", 1)[0], 16)
    xv = x.split(" ", 1)[1].strip() if " " in x else ""
    yv = y.split(" ", 1)[1].strip() if " " in y else ""
    if cp in allow:
        over += 1
        continue
    if not xv and yv:
        added += 1
        continue
    bad += 1
    if bad <= 5:
        print("     a.java: %-12s ours: %-12s" % (x.strip(), y.strip()))
print("ADDED %d OVERRIDE %d BAD %d" % (added, over, bad))
sys.exit(1 if bad else 0)
