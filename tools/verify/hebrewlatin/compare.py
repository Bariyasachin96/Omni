#!/usr/bin/env python3
"""WHAT THE HEBREW VOICE'S LATIN RUNS MUST SOUND LIKE (2026-12-27).

    compare.py texts.tsv out.tsv

out.tsv is Driver.kt's: one row per case per stream, with the phoneme count, the symbols the voice's id map
does not have, and the sound the real model made. This reads the AUDIO columns, not the branch that was taken:

  1. NO SYMBOL IS DROPPED: every stream's unknown count is 0. ids() skips an unknown symbol in silence, so a
     phoneme outside the map is a word with a hole in it.
  2. A HEBREW TEXT IS UNCHANGED: for a case with no Latin word, the new stream is the old one, phoneme for
     phoneme and sample for sample. Today's fix must not move a Hebrew sentence by a byte.
  3. A LATIN WORD IS SPOKEN: the new stream has sound after the Hebrew side ends -- at least 50 ms of it, at an
     RMS above the floor below -- and it has more phonemes than the Hebrew side alone. For a text that is
     nothing but Latin, the old stream had no phonemes at all and the new one is audible, which is the
     "English string under a Hebrew voice" case, the one that used to be total silence.
  4. THE FLOOR IS NOT SILENCE: on this voice, measured 2026-12-27, a Hebrew sentence is about 0.013 RMS, the
     Latin word alone 0.020, and the sound after the Hebrew side 0.0035 to 0.0106. The floor is 0.002, below
     the quietest of those and far above float noise, so only sound crosses it.
"""
import sys

FLOOR = 0.002
MIN_TAIL_SECONDS = 0.05
SAMPLE_RATE = 22050


def main() -> int:
    texts_path, out_path = sys.argv[1], sys.argv[2]
    kind = {}
    with open(texts_path, encoding="utf-8") as f:
        next(f)
        for line in f:
            line = line.rstrip("\n")
            if not line.strip():
                continue
            name, k, _ = line.split("\t")
            kind[name] = k

    rows = {}
    with open(out_path, encoding="utf-8") as f:
        header = f.readline().rstrip("\n").split("\t")
        col = {name: i for i, name in enumerate(header)}
        for line in f:
            line = line.rstrip("\n")
            if not line.strip():
                continue
            cells = line.split("\t")
            rows[(cells[col["name"]], cells[col["stream"]])] = cells

    fails = []
    checked = 0
    for name, k in kind.items():
        old = rows.get((name, "old"))
        new = rows.get((name, "new"))
        if old is None or new is None:
            fails.append("FAIL " + name + ": no row for one of its streams")
            continue
        for row, which in ((old, "old"), (new, "new")):
            unknown = int(row[col["unknown"]])
            if unknown != 0:
                fails.append("FAIL " + name + " (" + which + "): " + str(unknown) +
                             " phonemes are not in the voice's id map")
        old_ph = int(old[col["phonemes"]])
        old_samples = int(old[col["samples"]])
        new_ph = int(new[col["phonemes"]])
        new_samples = int(new[col["samples"]])
        new_rms = float(new[col["rms"]])
        base_ph = int(new[col["baseSamples"]])  # the Hebrew side's own sound, in samples
        tail_samples = int(new[col["tailSamples"]])
        tail_rms = float(new[col["tailRms"]])
        if k == "hebrew":
            if old_ph != new_ph or old_samples != new_samples:
                fails.append("FAIL " + name + ": a text with no Latin word changed (" + str(old_ph) + "/" +
                             str(old_samples) + " -> " + str(new_ph) + "/" + str(new_samples) + ")")
        else:
            if new_ph <= old_ph:
                fails.append("FAIL " + name + ": the Latin run added no phonemes (" + str(old_ph) + " -> " +
                             str(new_ph) + ")")
            if k == "latin":
                if old_ph != 0:
                    fails.append("FAIL " + name + ": a Latin-only text produced phonemes before the fix (" +
                                 str(old_ph) + ")")
                if new_samples == 0 or new_rms < FLOOR:
                    fails.append("FAIL " + name + ": the Latin word is not audible (" + str(new_samples) +
                                 " samples, rms " + str(new_rms) + ")")
            if k == "mixed":
                minimum = int(MIN_TAIL_SECONDS * SAMPLE_RATE)
                if tail_samples < minimum:
                    fails.append("FAIL " + name + ": only " + str(tail_samples) + " samples of sound after the " +
                                 "Hebrew side, fewer than " + str(minimum))
                if tail_rms < FLOOR:
                    fails.append("FAIL " + name + ": the sound after the Hebrew side is silence (rms " +
                                 str(tail_rms) + ")")
                if new_samples <= base_ph:
                    fails.append("FAIL " + name + ": the whole stream is no longer than the Hebrew side alone (" +
                                 str(new_samples) + " against " + str(base_ph) + ")")
        checked += 1

    if fails:
        for one in fails:
            print(one)
        print("HARNESS VERDICT: FAIL hebrewlatin cases=" + str(checked) + " fails=" + str(len(fails)))
        return 1
    print("HARNESS VERDICT: PASS hebrewlatin cases=" + str(checked) + " fails=0, every Latin run audible, " +
          "every Hebrew case unchanged, no phoneme outside the id map")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
