#!/usr/bin/env python3
"""Compare the app's Hebrew frontend with Piper's, and with the voice it feeds.

    python3 compare.py <out.tsv from Driver.kt> <expected.tsv from record.py>

Three things are checked, and each one is a different way the voice could be
silent or wrong:

  1. THE IPA IS PIPER'S, character for character, for every text that is not
     spelled (texts.COMPARED). Nakdimon's pointing and the rules' IPA are both
     compared, because the string is the output of both.
  2. EVERY PHONEME IS IN THE VOICE'S ID MAP. ids() skips a symbol it does not
     know, in silence: a phoneme outside the map is a word with a hole in it, and
     a hole does not look like a failure anywhere else.
  3. THE SPELLED TEXTS SPEAK THEIR NUMBER AND THEIR LATIN WORD (texts.EXPECT_CONTAINS,
     whose substrings come from Piper's frontend reading the word itself), so a
     frontend that drops a digit again fails here by name.
"""
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import texts  # noqa: E402


def rows(path):
    out = {}
    for line in open(path, encoding="utf-8"):
        line = line.rstrip("\n")
        if not line or line.startswith("#"):
            continue
        parts = line.split("\t")
        out[int(parts[0])] = parts
    return out


def main():
    got = rows(sys.argv[1])
    want = rows(sys.argv[2])
    checks = 0
    faults = []

    def want_that(what, ok, detail=""):
        nonlocal checks
        checks += 1
        if not ok:
            faults.append(what + ((": " + detail) if detail else ""))

    for index in range(texts.COMPARED):
        row = got.get(index)
        if row is None or len(row) < 6:
            faults.append("text %d produced no row" % index)
            checks += 1
            continue
        ipa, phonemes, unknown, ids = row[1], int(row[2]), int(row[3]), int(row[4])
        want_that("text %d's IPA is Piper's" % index, ipa == want[index][1],
                  "ours %r, Piper %r" % (ipa, want[index][1]))
        want_that("text %d has phonemes" % index, phonemes > 0, "%d" % phonemes)
        want_that("text %d's phonemes are all in the voice's id map" % index, unknown == 0,
                  "%d unknown" % unknown)
        want_that("text %d has ids for the model" % index, ids > 2, "%d" % ids)

    for index, needle in texts.EXPECT_CONTAINS.items():
        row = got.get(index)
        if row is None or len(row) < 6:
            faults.append("spelled text %d produced no row" % index)
            checks += 1
            continue
        ipa, phonemes, unknown = row[1], int(row[2]), int(row[3])
        want_that("spelled text %d speaks %r" % (index, needle), needle in ipa, ipa)
        want_that("spelled text %d has phonemes" % index, phonemes > 0, "%d" % phonemes)
        want_that("spelled text %d's phonemes are all in the id map" % index, unknown == 0,
                  "%d unknown" % unknown)

    for fault in faults:
        print("FAIL " + fault)
    print("HARNESS VERDICT: %s hebrew texts=%d compared=%d checks=%d fails=%d"
          % ("PASS" if not faults else "FAIL", len(texts.texts()), texts.COMPARED, checks, len(faults)))
    return 0 if not faults else 1


if __name__ == "__main__":
    sys.exit(main())
