#!/usr/bin/env python3
"""The pinned values in DetectorChecks.kt, re-derived from their records.

A constant with a comment naming a record is a second truth unless something
compares it to that record. This does: the two hinted scores and the window
answer come from tools/verify/replay/corpus/replay.corpus case 1173, and the
family answer from tools/verify/familyselect/reference/selection.txt set "de".
"""
import re, sys, os

root = sys.argv[1]
kt = open(os.path.join(root, "app/src/main/java/com/sachinbaria/easyvoice/DetectorChecks.kt"), encoding="utf-8").read()
def const(name):
    m = re.search(r'const val %s = "?([^"\n]+)"?' % name, kt)
    if not m: sys.exit("pins: %s is not in DetectorChecks.kt" % name)
    return m.group(1)

corpus = open(os.path.join(root, "tools/verify/replay/corpus/replay.corpus"), encoding="utf-8", errors="surrogateescape").read().split("\n")
case, hints = None, None
scores, window, text = {}, None, None
for line in corpus:
    f = line.split("\t")
    if f[0] == "case":
        case = f[1]
        if case == "1173": text = f[3] if len(f) > 3 else None
    elif case == "1173" and f[0] == "fn":
        if f[1] in ("cld2HintedScore/hi", "cld2HintedScore/mr"): scores[f[1].split("/")[1]] = float(f[2])
        if f[1] == "detectWindowed/log":
            m = re.search(r"rawOut='([^|']*)\|", f[2])
            if m: window = m.group(1)

bad = 0
want_text = const("HINT_TEXT")
if text != want_text: print("FAIL  the case 1173 text is [%s], the constant is [%s]" % (text, want_text)); bad += 1
if float(const("HINT_HI")) != scores.get("hi"): print("FAIL  HINT_HI is %s, the record says %s" % (const("HINT_HI"), scores.get("hi"))); bad += 1
if float(const("HINT_MR")) != scores.get("mr"): print("FAIL  HINT_MR is %s, the record says %s" % (const("HINT_MR"), scores.get("mr"))); bad += 1
if const("WINDOW_TEXT") != want_text: print("FAIL  WINDOW_TEXT differs from the recorded case text"); bad += 1
if window != const("WINDOW_WANT"): print("FAIL  WINDOW_WANT is [%s], the record says [%s]" % (const("WINDOW_WANT"), window)); bad += 1

ref = open(os.path.join(root, "tools/verify/familyselect/reference/selection.txt"), encoding="utf-8").read().split("\n")
setname, fam = None, None
for line in ref:
    if line.startswith("#set\t"): setname = line.split("\t")[1]
    elif setname == "de" and "\t" in line:
        key, ans = line.split("\t")
        if key.startswith("en|") and fam is None: fam = ans
if fam != const("FAMILY_WANT"): print("FAIL  FAMILY_WANT is [%s], the reference says [%s]" % (const("FAMILY_WANT"), fam)); bad += 1

if bad: sys.exit("pins: %d constant(s) have drifted from their records" % bad)
print("ok    pins                6 constants, each equal to its record (corpus case 1173, familyselect set de)")
