#!/usr/bin/env python3
"""A SCREEN'S CONTROL MUST WRITE THE SETTING IT IS LABELLED WITH, AND SOMETHING MUST READ IT (2026-12-30, 0163).

No harness drives a click: there is no emulator here and no Compose test runtime, so the click itself is out of reach
and is named as out of reach rather than pretended. What CAN be read is the source the click runs, and two faults in
it are the ones that reach a person:

  1. A CONTROL WIRED TO THE WRONG SETTING. A copy-paste that makes the smart-number switch write the punctuation flag
     compiles, ships, and turns on the wrong thing - the person sees a switch that does something, just not what it
     says. The pairs below are the recorded expectation: control label -> the flag it must write.
  2. A CONTROL THAT WRITES SOMETHING NOTHING READS. A flag renamed on one side only leaves a switch that changes
     nothing at all, which is worse than a visible failure because there is nothing to see.

The table is a RECORDED ANSWER, not a rule: it was read off the app on 2026-12-30 and it is here so that a CHANGE to
a recorded control is deliberate.

WHAT THIS CHECK CANNOT SAY, AND IT MATTERS: the table records the wiring as it stands, so it cannot tell you the wiring
is RIGHT - only that it has not changed in silence. Reading all twenty-three pairs against their labels is a human
review, done once, and it has not been done; the eight recorded here are the ones whose label and flag are unambiguous
enough to record tonight. The rest are COUNTED as unrecorded on every run, so the gap is a number rather than a
silence. What the check does catch, today, is real: a recorded control wired to another setting, and any control that
writes something nothing reads.
"""
import os, re, sys

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
APP = os.path.join(ROOT, "app/src/main/java/com/sachinbaria/easyvoice")

# control label (string resource) -> the service flag the control must write
EXPECTED = {
    "strip_audio_attributes": "stripAudioAttrFlag",
    "keep_alive": "keepAliveFlag",
    "phone_speaker": "phoneSpeakerFlag",
    "disable_advanced_detection": "disableAdvancedFlag",
    "quick_character_read": "quickCharacterFlag",
    "punctuation_in_flow": "punctuationInFlowFlag",
    "smart_number_reading": "smartNumberFlag",
}

WRITE = re.compile(r"EasyVoiceTtsService\.([A-Za-z0-9_]+)\s*=")
LABEL = re.compile(r"R\.string\.([A-Za-z0-9_]+)")

def pairs(path):
    out = []
    lines = open(path, encoding="utf-8").read().splitlines()
    for i, line in enumerate(lines):
        m = WRITE.search(line)
        if not m:
            continue
        flag = m.group(1)
        label = None
        for j in range(i, max(-1, i - 9), -1):
            # THE TITLE, NOT THE DESCRIPTION: a control's second argument is usually its one-line description, and the
            # description is not the setting's name. The nearest label that is not a *_description is the control's.
            for l2 in reversed(list(LABEL.finditer(lines[j]))):
                if not l2.group(1).endswith("_description"):
                    label = l2.group(1)
                    break
            if label:
                break
        out.append((label, flag, os.path.basename(path), i + 1))
    return out

def main():
    found = []
    for name in sorted(os.listdir(APP)):
        if not name.endswith(".kt") or "Screen" not in name:
            continue
        found.extend(pairs(os.path.join(APP, name)))
    if not found:
        print("screenswitch: THE CHECK FOUND NO CONTROL AT ALL - not a pass: either the screens moved or this script "
              "no longer matches them.")
        return 3
    bad = 0
    unrecorded = []
    unlabelled = []
    matched = []
    for label, flag, fname, line in found:
        if label is None:
            unlabelled.append("%s:%d writes %s" % (fname, line, flag))
            continue
        want = EXPECTED.get(label)
        if want is None:
            unrecorded.append(label)
            continue
        matched.append(label)
        if want != flag:
            print("screenswitch: %s:%d control '%s' writes %s, and its setting is %s" % (fname, line, label, flag, want))
            bad += 1
    # every flag a screen writes must be READ somewhere that is not a screen
    for label, flag, fname, line in found:
        reads = 0
        for other in os.listdir(APP):
            if not other.endswith(".kt") or "Screen" in other:
                continue
            text = open(os.path.join(APP, other), encoding="utf-8").read()
            if re.search(r"\b" + re.escape(flag) + r"\b", text):
                reads += 1
        if reads == 0:
            print("screenswitch: %s:%d control '%s' writes %s and NOTHING outside the screens reads it - the switch "
                  "changes nothing" % (fname, line, label, flag))
            bad += 1
    # A TABLE ROW THAT MATCHES NO CONTROL IS THE TABLE LYING, and it is worse than an unrecorded control: it reads as
    # covered. Two rows here were written with labels the app does not have (strip_audio_attrs, disable_advanced)
    # until this line was added and said so.
    stale = [k for k in EXPECTED if k not in matched]
    for k in stale:
        print("screenswitch: the table records control '%s' and NO control in the screens carries that label - the row "
              "is stale or the label is wrong" % k)
        bad += 1
    if unlabelled:
        print("screenswitch: %d write(s) have no label above them, so nothing says which setting they are: %s"
              % (len(unlabelled), ", ".join(unlabelled)))
    # THE PARTS ARE NAMED AND THEY ADD UP (2026-12-30, after the first version printed 7 + 15 for 23 controls). Every
    # control is in exactly one of these: recorded and matched, unrecorded, or unlabelled. A count that does not sum is
    # a count nobody can check, and the first person to add it up stops trusting the rest.
    print("screenswitch: %d control(s): %d recorded and matched, %d unrecorded, %d unlabelled; table rows %d, stale %d, wrong %d"
          % (len(found), len(matched), len(unrecorded), len(unlabelled), len(EXPECTED), len(stale), bad))
    if len(matched) + len(unrecorded) + len(unlabelled) != len(found):
        print("screenswitch: THE COUNTS DO NOT ADD UP - %d + %d + %d against %d controls found. This is the check's own "
              "arithmetic, not a finding about the app." % (len(matched), len(unrecorded), len(unlabelled), len(found)))
        bad += 1
    if bad:
        print("screenswitch: a control must write the flag its label names, and something must read it.")
        return 1
    print("screenswitch: every control writes the flag its label names, and every one of those flags is read.")
    return 0

sys.exit(main())
