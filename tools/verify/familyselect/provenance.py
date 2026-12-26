#!/usr/bin/env python3
"""Prove the recorded reference is still AutoTTS's answer, wherever AutoTTS has one.

The Kotlin half of this harness is compared against reference/selection.txt and
reference/filtered.txt, committed files. A committed file that nobody re-derives
is a claim, not a reference -- it can drift from the source it says it came from
and every later run would still print green. So this runs first, every run:

  ok3 shape       reference/selection.txt must be EXACTLY what the pinned a.java
                  answers, line for line. It is: the file and the live sweep are
                  the same 300 lines.
  filtered shape  per code point, the record must agree with a.java wherever
                  a.java answers, and may answer only where a.java is silent:

                    both answer, same          expected
                    both answer, different     a CONTRADICTION -- the record is
                                               not AutoTTS's answer (must be 0)
                    a.java answers, record ""  a DROPPED answer (must be 0)
                    a.java "", record answers  the Script-property class: counted
                                               and pinned per set in reference/PIN
                    both ""                    expected

The Script class is the one thing AutoTTS cannot be the reference for: those are
the rows the app adds from the character's Script property (docs/FAMILY_DECISIONS.md,
"script" reason class). Their number is pinned, so the class cannot grow, shrink
or move between sets without this saying so.

Exit 0 when the record is what it claims to be; 1 with the first offending lines
when it is not. It never skips: a missing file is a failure.
"""
import os
import sys

SET_NAMES = ["latin", "cyrillic", "arabic", "thaana", "devanagari", "cjk", "greek",
             "bengali", "thai", "hangul", "kana", "hebrew", "armenian", "georgian",
             "ethiopic", "southindic", "seasian", "mongolian"]


def read_runs(path):
    """[(set, [(lo, hi, answer)])] in file order; answer '' for '-'."""
    out = []
    with open(path, encoding="utf-8") as f:
        for line in f:
            line = line.rstrip("\n")
            if line.startswith("#set\t"):
                out.append((line.split("\t")[1], []))
            elif line:
                field = line.split("\t")
                if len(field) < 3:
                    continue
                out[-1][1].append((int(field[0], 16), int(field[1], 16),
                                   "" if field[2] == "-" else field[2]))
    return out


def pin(path):
    values = {}
    with open(path, encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if not line or line.startswith("#"):
                continue
            field = line.split()
            if len(field) >= 2:
                values[field[0]] = field[1]
    return values


def walk(live, record):
    """Compare two run tables code point by code point. Returns (counts, first)."""
    counts = {"same": 0, "contradiction": 0, "dropped": 0, "script": 0, "silent": 0}
    first = {"contradiction": None, "dropped": None}
    i = j = 0
    while i < len(live) and j < len(record):
        a_lo, a_hi, a_ans = live[i]
        r_lo, r_hi, r_ans = record[j]
        lo, hi = max(a_lo, r_lo), min(a_hi, r_hi)
        if lo <= hi:
            n = hi - lo + 1
            if a_ans and r_ans and a_ans == r_ans:
                counts["same"] += n
            elif a_ans and r_ans:
                counts["contradiction"] += n
                if first["contradiction"] is None:
                    first["contradiction"] = "U+%X AutoTTS says [%s], the record says [%s]" % (lo, a_ans, r_ans)
            elif a_ans and not r_ans:
                counts["dropped"] += n
                if first["dropped"] is None:
                    first["dropped"] = "U+%X AutoTTS says [%s], the record says nothing" % (lo, a_ans)
            elif r_ans and not a_ans:
                counts["script"] += n
            else:
                counts["silent"] += n
        if a_hi < r_hi:
            i += 1
        elif r_hi < a_hi:
            j += 1
        else:
            i += 1
            j += 1
    return counts, first


def main(argv):
    recorded_dir, live_dir, pin_path = argv[1], argv[2], argv[3]
    bad = 0

    pinned = pin(pin_path)

    # ---- the ok3 shape: the record IS a.java's answer, byte for byte ----------
    recorded = os.path.join(recorded_dir, "selection.txt")
    live = os.path.join(live_dir, "selection.txt")
    for path in (recorded, live):
        if not os.path.isfile(path):
            print("FAIL  record            %s is missing; the ok3 shape was not compared" % path)
            return 1
    with open(recorded, "rb") as f:
        want = f.read().split(b"\n")
    with open(live, "rb") as f:
        got = f.read().split(b"\n")
    if want != got:
        differ = sum(1 for x, y in zip(want, got) if x != y) + abs(len(want) - len(got))
        print("FAIL  record ok3        %s is not what AutoTTS answers: %d line(s) differ" % (recorded, differ))
        for x, y in zip(want, got):
            if x != y:
                print("       recorded %r" % x[:120])
                print("       AutoTTS  %r" % y[:120])
                break
        bad += differ
    else:
        print("ok    record ok3        %d lines, identical to AutoTTS's own answers" % (len(want) - 1))

    # ---- the filtered shape: agree wherever AutoTTS answers -------------------
    recorded = os.path.join(recorded_dir, "filtered.txt")
    live = os.path.join(live_dir, "filtered.txt")
    for path in (recorded, live):
        if not os.path.isfile(path):
            print("FAIL  record            %s is missing; the filtered shape was not compared" % path)
            return 1
    rec = read_runs(recorded)
    liv = read_runs(live)
    if [s for s, _ in rec] != [s for s, _ in liv]:
        print("FAIL  record filtered   the two dumps do not hold the same sets in the same order")
        return 1

    script_total = 0
    want_total = int(pinned.get("script_rows", "-1"))
    for name, (set_name, rec_runs), (_, liv_runs) in zip(SET_NAMES, rec, liv):
        counts, first = walk(liv_runs, rec_runs)
        want_script = int(pinned.get("script_rows." + name, "-1"))
        script_total += counts["script"]
        broken = counts["contradiction"] or counts["dropped"]
        drifted = counts["script"] != want_script
        if broken or drifted:
            bad += counts["contradiction"] + counts["dropped"] + abs(counts["script"] - want_script)
        print("%-5s record %-11s %8d AutoTTS answers agree, %6d Script answers (pinned %d)%s"
              % ("FAIL" if (broken or drifted) else "ok", name, counts["same"],
                 counts["script"], want_script,
                 "" if want_script == counts["script"] else "  <-- THE CLASS MOVED"))
        if broken:
            print("      %d contradiction(s), %d dropped answer(s); first: %s %s"
                  % (counts["contradiction"], counts["dropped"],
                     first["contradiction"] or "", first["dropped"] or ""))

    if script_total != want_total:
        bad += abs(script_total - want_total)
        print("FAIL  record            the Script class is %d code points over the eighteen sets, pinned at %d"
              % (script_total, want_total))
    if bad:
        print("     the recorded reference is not AutoTTS's answer where AutoTTS has one; "
              "it has drifted, or the pin is stale")
        return 1
    print("ok    record            AutoTTS's own answers everywhere AutoTTS answers, "
          "and %d Script answers where it is silent (pinned)" % script_total)
    return 0


if __name__ == "__main__":
    if len(sys.argv) != 4:
        sys.exit(__doc__)
    sys.exit(main(sys.argv))
