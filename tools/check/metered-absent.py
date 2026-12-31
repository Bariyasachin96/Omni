#!/usr/bin/env python3
"""THE MOBILE-DATA GATE IS GONE, FROM BOTH ENGINES (owner, 2027-01-01, through main).

    tools/check/metered-absent.py
    tools/check/metered-absent.py --selftest

The owner's words: "Mobile data मतलब ऐसा रखो कि दोनों से ही download हो जाए, ठीक है. कोई ऐसा restriction नहीं रखना है
download में. चाहे Piper हो या Phonon हो, ऐसा कुछ भी नहीं रखना." So a download starts on whatever link the phone has:
no question, no marker file, no threshold, no waiting state.

WHY A STATIC CHECK AND NOT A HARNESS CASE. The behaviour that replaced the gate is an ABSENCE, not a branch: there is
nothing left to drive. The harness that stood here (tools/verify/downloadgate) drove the gate, and it was deleted with
its subject in the same change, because a check whose subject no longer exists passes for the wrong reason. What can
still go wrong is that the gate comes back - a merge, a revert, a well-meant "we should warn about data" - and that
is a fact about the source, so it is checked there. The selftest plants each name again and requires the check to go
red for it, so the check cannot pass by scanning nothing.

WHAT IS NOT IN THIS LIST: NET_CAPABILITY_NOT_METERED. The androidTest prints the runner's network capabilities and
whether they are metered; that is a log line about the device, not a gate, and it stays.
"""
import pathlib
import re
import subprocess
import sys
import tempfile

ROOT = pathlib.Path(__file__).resolve().parents[2]
# THE NAMES THE GATE WAS: its state, its threshold, its two answers, its marker and its three strings.
NAMES = [
    "meteredWaiting", "meteredFlow", "meteredAsked", "markMeteredAsked", "meteredNow",
    "METERED_ASK_BYTES", "downloadAnyway", "dismissMetered", "metered-asked",
    "piper_metered_title", "piper_metered_question", "piper_metered_continue",
]
SCAN = ["app/src/main/java", "app/src/main/res", "app/src/androidTest"]


def scan(roots):
    hits = []
    for root in roots:
        for path in sorted(pathlib.Path(root).rglob("*")):
            if not path.is_file() or path.suffix not in (".kt", ".xml", ".java"):
                continue
            text = path.read_text(encoding="utf-8", errors="replace")
            for name in NAMES:
                if re.search(re.escape(name), text):
                    hits.append(str(path) + ": " + name)
    return hits


def selftest():
    bad = 0
    for name in NAMES:
        with tempfile.TemporaryDirectory() as d:
            (pathlib.Path(d) / "Probe.kt").write_text("fun f() { " + name + " }\n", encoding="utf-8")
            if not scan([d]):
                print("selftest: the check did not see " + name + " when it was planted")
                bad += 1
    with tempfile.TemporaryDirectory() as d:
        (pathlib.Path(d) / "Clean.kt").write_text("fun f() = 1\n", encoding="utf-8")
        if scan([d]):
            print("selftest: the check saw a gate in a file with none")
            bad += 1
    print("metered-absent selftest: " + str(len(NAMES)) + " planted name(s), " + ("PASS" if bad == 0 else "FAIL"))
    return bad


def main():
    if "--selftest" in sys.argv:
        return 1 if selftest() else 0
    hits = scan([str(ROOT / p) for p in SCAN])
    if hits:
        print("metered-absent: the mobile-data gate is back (the owner removed it on 2027-01-01):")
        for h in hits:
            print("  " + h)
        return 1
    print("metered-absent: no gate in " + ", ".join(SCAN) + " (" + str(len(NAMES)) + " names checked)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
