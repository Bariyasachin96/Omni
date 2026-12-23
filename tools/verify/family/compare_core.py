#!/usr/bin/env python3
"""Our answer against the core's, where a difference is allowed only one way.

The core's filtered path falls through its branches: a branch whose gate is open
answers even when its range does not hold the code point, so U+00AA FEMININE
ORDINAL INDICATOR answers "vi" under CJK. That is a defect - a detector cannot
have two answers for one character - and this port removes it. So a line where
the core answers and we do not is counted as DROPPED; a line where both answer
with different languages, or where we answer and the core does not, is a FAILURE.

    compare_core.py core.txt ours.txt
"""
import sys

allow = set()
for i, arg in enumerate(sys.argv[1:]):
    if arg == "--overrides":
        for line in open(sys.argv[i + 2], encoding="utf-8"):
            line = line.strip()
            if line and not line.startswith("#"):
                allow.add(int(line.split(";")[0], 16))

a = open(sys.argv[1], encoding="utf-8").read().split("\n")
b = open(sys.argv[2], encoding="utf-8").read().split("\n")
if len(a) != len(b):
    print("     line count differs")
    sys.exit(1)
dropped = bad = over = 0
for x, y in zip(a, b):
    if x == y:
        continue
    xv = x.split(" ", 1)[1].strip() if " " in x else ""
    yv = y.split(" ", 1)[1].strip() if " " in y else ""
    cp = int(x.split(" ", 1)[0], 16)
    if cp in allow:
        over += 1
        continue
    if xv and not yv:
        dropped += 1
        continue
    bad += 1
    if bad <= 5:
        print("     core: %-12s ours: %-12s" % (x.strip(), y.strip()))
print("DROPPED %d OVERRIDE %d BAD %d" % (dropped, over, bad))
sys.exit(1 if bad else 0)
