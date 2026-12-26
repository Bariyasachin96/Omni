#!/usr/bin/env python3
"""AutoTTS's a.java against our Kotlin, line by line.

Both sides write one line per code point, "<hex> <answer>", so the two files line
up and a difference is always one code point. Four kinds of difference exist, and
only the last one is a failure:

  ADDED   a.java has no answer and we do. These are the rows the UCD's Script
          property gives a family a.java's Unicode ~6 ranges never reached
          (docs/FAMILY_DECISIONS.md, reason class "script"); a fact, not an
          inference, so they are counted. tools/verify/unicode checks the script
          assignment itself.
  NOVOTE  a.java votes and we do not, at a code point the decisions say carries no
          language: every Nd digit in every script (item 3) and the twelve
          unit/typographic symbols U+2126, U+212A, U+212B, U+2132, U+214E,
          U+FB00-FB06 (item 1).
  LLA     U+0933, whose candidate list is mr|kok,ne here and mr|mr,kok in a.java:
          Konkani and Nepali transliteration write the letter too (item 2).
  BAD     anything else. One BAD line fails the harness.

The decided sizes of NOVOTE and LLA over the unfiltered sweep are pinned in
run.sh, so a departure that grows is red rather than absorbed.

Prints "ADDED n NOVOTE n LLA n BAD n", then up to five BAD lines by code point.
Exit 0 only when BAD is 0 and the two files have the same number of lines.
"""
import sys
import unicodedata

SYMBOLS = {0x2126, 0x212A, 0x212B, 0x2132, 0x214E,
           0xFB00, 0xFB01, 0xFB02, 0xFB03, 0xFB04, 0xFB05, 0xFB06}


def answer(line):
    return line.split(" ", 1)[1] if " " in line else ""


def main():
    a = open(sys.argv[1], encoding="utf-8").read().split("\n")
    b = open(sys.argv[2], encoding="utf-8").read().split("\n")
    if len(a) != len(b):
        print("ADDED 0 NOVOTE 0 LLA 0 BAD 1")
        print("     line count differs: reference %d, ours %d" % (len(a), len(b)))
        return 1
    added = novote = lla = bad = 0
    detail = []
    for x, y in zip(a, b):
        if x == y:
            continue
        cp = int(x.split(" ", 1)[0], 16)
        xv = answer(x)
        if xv in ("", "un|un"):
            added += 1
        elif cp == 0x0933:
            lla += 1
        elif cp in SYMBOLS or unicodedata.category(chr(cp)) == "Nd":
            novote += 1
        else:
            bad += 1
            if len(detail) < 5:
                detail.append("U+%04X  a.java [%s]  ours [%s]" % (cp, xv, answer(y)))
    print("ADDED %d NOVOTE %d LLA %d BAD %d" % (added, novote, lla, bad))
    for line in detail:
        print("     " + line)
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main())
