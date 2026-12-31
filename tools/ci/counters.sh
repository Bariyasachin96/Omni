#!/usr/bin/env bash
# A COUNTER THAT IS DECLARED, PRINTED AND NEVER INCREMENTED IS WORSE THAN A MISSING CHECK (2026-12-31, 0218).
#
# Two of them lived in tools/verify/phoneroute/Sim.kt until 0217: `else if (...) uncounted` and `else if (...) taken`,
# each written as the counter's own name with no `++`. Both printed a plausible zero on every run this tree has ever
# produced, and both were quoted in this workstream as evidence - "on an OEM that does not count the silent track 0",
# "taken by a newer ask from another app 0" - when neither had ever counted anything. Neither a compiler nor a text rule
# caught them, because the code is legal and reads as data. This is the rule for that shape.
#
#   bash tools/ci/counters.sh              check every harness
#   bash tools/ci/counters.sh --selftest   prove the check can fail, on a planted counter
#
# IT RUNS BESIDE standins.sh IN THE COMPILE JOB: it needs python3 and no build, so it stops the job before kotlinc
# rather than after twenty minutes of it.
#
# WHAT IT ASSERTS: a `var NAME = 0` in tools/verify is a counter, and a counter must be assigned somewhere other than
# its own declaration. A name that is only printed is a constant wearing a counter's clothes.
#
# WHAT IT CANNOT SEE, STATED RATHER THAN IMPLIED - a check that overstates its coverage is the thing it exists to
# catch:
#   - counters declared `val`, as `0.0`, or as AtomicInteger/longArray slots;
#   - a counter incremented inside a helper (`bump(x)`) or through reflection;
#   - a counter that IS assigned but always to zero (it passes here and is just as dead);
#   - Python and shell counters under tools/verify (check.py, run.sh) - this reads Kotlin only.
# So "no counter is unassigned" means "no counter of this shape", not "no dead figure anywhere".
#
# A RETIRED COUNTER SHOULD LEAVE ITS SENTENCE BEHIND (2026-12-31, main's rule). This check only found audiofocus's
# three because the names were still in the file: `stale`, `notresumed`, `notresaid` were the harness's own header
# words, so the promise they stood for could still be read. A counter deleted at birth takes its invariant with it and
# leaves nothing to notice - the promise is gone and the tree looks the same. So retiring one is done by deleting the
# increment and keeping the sentence that says what it was for, with the date and the reason, exactly as 0165 kept the
# coverage sentences when it moved a name.
#
# AND THE SWEEP CAUGHT ITSELF FIRST, which is the reason the selftest exists. The first version of this scan reported a
# clean tree, phoneroute included, because its "is it ever assigned" test matched `var uncounted = 0` - the declaration
# - as the assignment. A detector that counts a declaration as a use reports a clean tree and means nothing, and it was
# only noticed because the answer was already known at one file. A sweep that finds nothing on a tree you know is dirty
# is a broken sweep, not a clean tree.
set -uo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../.." && pwd)
exec python3 - "$ROOT" "${1:-}" <<'PY'
import glob, os, re, sys, tempfile

root, mode = sys.argv[1], sys.argv[2]

def strip_strings(t):
    return re.sub(r'"(?:[^"\\]|\\.)*"', '""', t)

def scan(base):
    findings, checked, files = [], 0, 0
    for path in sorted(glob.glob(os.path.join(base, 'tools', 'verify', '*', '*.kt'))):
        raw = open(path, encoding='utf-8', errors='replace').read()
        txt = strip_strings(raw)
        decls = {}
        for m in re.finditer(r'\bvar\s+([A-Za-z_][A-Za-z0-9_]*)\s*(?::\s*[\w<>?]+)?\s*=\s*0L?\b', txt):
            decls.setdefault(m.group(1), txt[:m.start()].count('\n') + 1)
        if not decls:
            continue
        files += 1
        # WHAT IS PRINTED IS THE POINT (2026-12-31): a field that is initialised and never changed is a MODEL, not a
        # figure - endsynth's fake engine carries `var state = 0` and that is the state it models. What this check is
        # for is a name that reaches the reader AS A NUMBER. So a name is a counter here only if it appears inside a
        # string in a print/println: `println("RESULT stale=" + stale)` is a figure; `var state = 0` in a fake is not.
        printed = set()
        for m in re.finditer(r'print(?:ln)?\(\s*((?:"(?:[^"\\]|\\.)*"|[^)])*)\)', raw):
            body = m.group(1)
            for sm in re.finditer(r'"(?:[^"\\]|\\.)*"', body):
                for nm in re.finditer(r'[A-Za-z_][A-Za-z0-9_]*', sm.group(0)):
                    printed.add(nm.group(0))
        for name, line in decls.items():
            if name not in printed:
                continue
            checked += 1
            assigned = False
            for m in re.finditer(r'\b' + name + r'\b\s*(\+\+|--|\+=|-=|=)(?!=)', txt):
                if re.search(r'var\s+$', txt[max(0, m.start() - 6):m.start()]):
                    continue
                assigned = True
                break
            if not assigned and re.search(r'(\+\+|--)\s*' + name + r'\b', txt):
                assigned = True
            if not assigned:
                findings.append((path.replace(base + os.sep, ''), line, name))
    return findings, checked, files

if mode == '--selftest':
    with tempfile.TemporaryDirectory() as d:
        os.makedirs(os.path.join(d, 'tools', 'verify', 'planted'))
        open(os.path.join(d, 'tools', 'verify', 'planted', 'Driver.kt'), 'w').write(
            'fun main() {\n'
            '    var planted = 0\n'
            '    if (true) planted\n'
            '    println("planted=$planted")\n'
            '}\n')
        found, _, _ = scan(d)
        if not found:
            print("counters selftest: THE PLANT WAS NOT CAUGHT - this check cannot fail, so it measures nothing")
            sys.exit(3)
        print("counters selftest: the planted counter was caught by name - " + found[0][0] + ":" + str(found[0][1]) + " " + found[0][2])
        sys.exit(0)

findings, checked, files = scan(root)
for path, line, name in findings:
    print("counters: DEAD COUNTER " + path + ":" + str(line) + " declares `var " + name + " = 0` and never assigns it"
          " - it prints a constant, and a constant that looks like a figure is how a zero becomes evidence")
print("counters: " + str(checked) + " printed counter(s) in " + str(files) + " Kotlin file(s) under tools/verify, "
      + str(len(findings)) + " never assigned")
if checked == 0:
    print("counters: THE CHECK FOUND NOTHING TO CHECK - not a pass: either the harnesses stopped declaring counters")
    print("  (retire this check deliberately) or this script no longer matches them.")
    sys.exit(3)
if findings:
    print("counters: " + str(len(findings)) + " counter(s) are declared and never assigned. Increment it, or delete it")
    print("  and stop printing it as a figure.")
    sys.exit(1)
print("counters: every declared counter is assigned somewhere, so every figure it prints was counted.")
PY
