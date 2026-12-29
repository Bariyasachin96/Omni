#!/usr/bin/env python3
"""WHAT A ROUTED LATIN RUN MUST SOUND LIKE (2026-12-28).

    compare.py cases.tsv out.tsv

out.tsv is Driver.kt's: one row per case per stream, with the phoneme count, the symbols neither voice's id map has,
the sound the real model made, and a hash of that sound. This reads the AUDIO columns, not the branch that was taken:

  1. NO SYMBOL IS DROPPED: every stream's unknown count is 0. ids() skips a symbol it does not know in silence, so a
     phoneme outside the map is a word with a hole in it -- and this is what a merged-into-the-Chinese-voice answer
     would look like (the pinyin id map has no English IPA), which is why EV_NEG=mergeipa must go red here.
  2. THE WORD WAS ABSENT: for a case with a Latin word, the old stream's sound is the sound of the same text with
     the word removed, sample for sample and hash for hash. That is the fault, measured on audio: the word was not
     mispronounced, it was not there.
  3. THE WORD IS SPOKEN: the routed piece has at least 50 ms of sound at an RMS above the floor, the new stream is
     longer than the old one, and the Chinese side still carries exactly the phonemes the Chinese-only text does
     (zhPhonemes against the base stream's count), so nothing of the Chinese was lost or reordered on the way.
  4. A TEXT WITH NO LATIN IS UNTOUCHED: one piece, and the same sound as before the fix, hash for hash. The pass
     must not cost a chunk boundary or a second voice where there was nothing to route.
  5. THE SEARCH IS THE USER'S LIST: where a case's first candidate is a voice that drops Latin (zh-search, whose list
     starts with zho), the routed piece must land on the next one -- eng -- and not on the first.
"""
import sys

FLOOR = 0.002
MIN_ROUTED_SECONDS = 0.05
SAMPLE_RATE = 22050


def main() -> int:
    cases_path, out_path = sys.argv[1], sys.argv[2]
    cases = {}
    with open(cases_path, encoding="utf-8") as f:
        next(f)
        for line in f:
            line = line.rstrip("\n")
            if not line.strip():
                continue
            name, kind, _, _, candidates = line.split("\t")
            cases[name] = (kind, candidates.split(","))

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
    for name, (kind, candidates) in cases.items():
        old = rows.get((name, "old"))
        base = rows.get((name, "base"))
        new = rows.get((name, "new"))
        if old is None or base is None or new is None:
            fails.append("FAIL " + name + ": no row for one of its streams")
            continue
        for row, which in ((old, "old"), (base, "base"), (new, "new")):
            if int(row[col["unknown"]]) != 0:
                fails.append("FAIL " + name + " (" + which + "): " + row[col["unknown"]] +
                             " phonemes are not in the voice's id map")
        old_samples = int(old[col["samples"]])
        new_samples = int(new[col["samples"]])
        base_ph = int(base[col["phonemes"]])
        pieces = int(new[col["pieces"]])
        route = new[col["route"]]
        latin_samples = int(new[col["latinSamples"]])
        latin_rms = float(new[col["latinRms"]])
        zh_ph = int(new[col["zhPhonemes"]])
        if kind == "plain":
            if pieces != 1:
                fails.append("FAIL " + name + ": a text with no Latin run was cut into " + str(pieces) + " pieces")
            if new[col["hash"]] != old[col["hash"]] or new_samples != old_samples:
                fails.append("FAIL " + name + ": a text with no Latin run changed (" + str(old_samples) + " -> " +
                             str(new_samples) + " samples)")
        else:
            if old[col["hash"]] != base[col["hash"]] or old_samples != int(base[col["samples"]]):
                fails.append("FAIL " + name + ": the old stream is not the text without the Latin word (" +
                             str(old_samples) + " samples against " + base[col["samples"]] + "), so the word was " +
                             "not absent and this harness is measuring the wrong fault")
            # A text that is NOTHING but the Latin run is one piece after the route -- the whole of it, spoken by
            # the voice that can say it. Anything else must have been cut at the run.
            if kind == "latin":
                if pieces != 1:
                    fails.append("FAIL " + name + ": a Latin-only text came out in " + str(pieces) + " pieces")
            elif pieces < 2:
                fails.append("FAIL " + name + ": the Latin run was not routed (one piece, " + route + ")")
            minimum = int(MIN_ROUTED_SECONDS * SAMPLE_RATE)
            if latin_samples < minimum:
                fails.append("FAIL " + name + ": only " + str(latin_samples) + " samples of sound for the Latin run, " +
                             "fewer than " + str(minimum))
            if latin_rms < FLOOR:
                fails.append("FAIL " + name + ": the Latin run is silence (rms " + str(latin_rms) + ")")
            if new_samples <= old_samples:
                fails.append("FAIL " + name + ": the routed stream is no longer than the old one (" +
                             str(new_samples) + " against " + str(old_samples) + ")")
            if zh_ph != base_ph:
                fails.append("FAIL " + name + ": the Chinese side carries " + str(zh_ph) + " phonemes where the " +
                             "Chinese-only text has " + str(base_ph))
            if route != "eng":
                fails.append("FAIL " + name + ": the Latin run was routed to '" + route + "', not eng")
            if candidates and candidates[0] == "zho" and route == "zho":
                fails.append("FAIL " + name + ": the route stopped at the first candidate, whose voice drops Latin")
        checked += 1

    if fails:
        for one in fails:
            print(one)
        print("HARNESS VERDICT: FAIL scriptroute cases=" + str(checked) + " fails=" + str(len(fails)))
        return 1
    print("HARNESS VERDICT: PASS scriptroute cases=" + str(checked) + " fails=0, every Latin run spoken by the " +
          "voice that can say it, every Chinese text unchanged, no phoneme outside an id map")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
