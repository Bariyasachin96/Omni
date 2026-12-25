#!/usr/bin/env python3
"""Compare two probe outputs line by line. A processDirect line (P = mix with
detection, Q = dual) is split into records -- each record starts with its field
count -- and, with mask on, field 1 of every record (the kind) is set aside and
only counted. Everything else must be identical."""
import sys
import itertools
# Read line by line: the two outputs are hundreds of MB, and a broken core
# can make one far longer than the other.
oldf = open(sys.argv[1], encoding="utf-8", errors="surrogateescape")
newf = open(sys.argv[2], encoding="utf-8", errors="surrogateescape")
mask = sys.argv[3] == "1"
def records(fields):
    out = []; i = 0
    while i < len(fields):
        n = int(fields[i]); out.append(fields[i + 1:i + 1 + n]); i += 1 + n
    return out
cases = recs = chunks_detected = kind_diff = bad = 0
for i, (o, n) in enumerate(itertools.zip_longest(oldf, newf, fillvalue=None)):
    if o is None or n is None:
        print(f"line count differs from line {i}"); bad += 1; break
    o = o.rstrip("\n"); n = n.rstrip("\n")
    if not o.startswith(("P\t", "Q\t")):
        if o.startswith(("A\t", "H\t")): cases += 1
        if o != n:
            bad += 1
            if bad <= 10: print(f"line {i} differs:\n  old {o[:300]}\n  new {n[:300]}")
        continue
    cases += 1
    of = o.split("\t")[2:]; nf = n.split("\t")[2:]
    if of == [""]: of = []
    if nf == [""]: nf = []
    try:
        orr = records(of); nr = records(nf)
    except Exception as e:
        bad += 1; print(f"line {i}: cannot parse records ({e})"); continue
    # processDirect sends a record's fold, and a span covering all of it, as ""
    # (2026-10-01): expanded back the way runsFromFlat reads them, on both
    # sides, so a "" in the wrong place still shows up as a difference.
    for r in orr + nr:
        if len(r) > 4:
            if r[4] == "": r[4] = r[3]
            for k in range(7, len(r), 3):
                if r[k] == "": r[k] = r[4]
    if mask:
        for a, b in zip(orr, nr):
            if len(a) >= 2 and len(b) >= 2 and a[1] != b[1]: kind_diff += 1
        orr = [r[:1] + r[2:] for r in orr]; nr = [r[:1] + r[2:] for r in nr]
    recs += len(nr); chunks_detected += sum(1 for r in nr if len(r) > (3 if mask else 4))
    if orr != nr:
        bad += 1
        if bad <= 10: print(f"line {i} differs:\n  old {orr}\n  new {nr}")
print(f"{cases} cases, {recs} records, {chunks_detected} detected records"
      + (f", kind field differed in {kind_diff} records (masked)" if mask else "")
      + f": {bad} differ")
# A GREEN THAT COMPARED NOTHING (2026-12-25). Every figure below counts what was COMPARED, so an empty probe output on both
# sides used to read as perfect agreement. That is the one green this harness must never give, so it is refused before any
# verdict is stated.
if cases == 0:
    print("CANNOT SEE: no case was compared, so two empty probe outputs would read as agreement")
    sys.exit(1)
# WHAT WAS COMPARED, IN FIGURES, AS THE LAST LINE (2026-12-25). The harness used to end on a count with no name, so a red
# run's annotation could not be quoted or held to a figure, and a green could not be told from a run that measured nothing.
# `detected` is the one that matters most: if the core stopped detecting, both arms would agree on nothing and every other
# figure here would look healthy.
print("HARNESS VERDICT: %s corebytes cases=%d records=%d detected=%d differ=%d kind=%d"
      % ("PASS" if not bad else "FAIL", cases, recs, chunks_detected, bad, kind_diff))
sys.exit(1 if bad else 0)
