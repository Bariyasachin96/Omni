#!/usr/bin/env python3
"""Compare JapaneseFrontend.kt's phonemes with Piper's, sentence by sentence.

    python3 compare.py <out.tsv from Driver.kt> <expected.tsv from record.py>
"""
import sys


def rows(path):
    out = {}
    for line in open(path, encoding="utf-8"):
        line = line.rstrip("\n")
        if not line or line.startswith("#"):
            continue
        parts = line.split("\t")
        out[parts[0]] = parts[1]
    return out


def main():
    got, want = rows(sys.argv[1]), rows(sys.argv[2])
    faults, checks = [], 0
    for index in sorted(want, key=int):
        checks += 1
        if index not in got:
            faults.append("sentence %s produced no row" % index)
            continue
        if got[index] != want[index]:
            faults.append("sentence %s: ours %r, Piper %r" % (index, got[index], want[index]))
        if not got[index]:
            faults.append("sentence %s has no phonemes" % index)
    for fault in faults:
        print("FAIL " + fault)
    print("HARNESS VERDICT: %s japanese sentences=%d checks=%d fails=%d"
          % ("PASS" if not faults else "FAIL", len(want), checks, len(faults)))
    return 0 if not faults else 1


if __name__ == "__main__":
    sys.exit(main())
