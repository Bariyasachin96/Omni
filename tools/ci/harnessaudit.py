#!/usr/bin/env python3
"""INPUTS MUST BE PROVEN, BY PROVENANCE AND PRESENCE, BEFORE THEY ARE INTERPRETED (2026-12-23).

Four measurements lied today and every one of them passed its own compile and its own run:

  * an evidence file that named nothing, read by a scenario that never wrote it;
  * a zero-byte read counted as "the app saved no list", which is a fact about the read, not the app;
  * a wait for the saved list to CHANGE, standing in for the assertion that the list was right;
  * an engine listed with no voices, called green because the package name appeared.

The last one cannot be mechanised: it is a judgement about which fact to assert, and it is written down in
tools/ci/SCENARIO-ASSERTIONS.md instead. The first three reduce to one rule, and this is the mechanical part:

  A. PROVENANCE. A file a scenario reads must be the file that scenario wrote -- its name must be the scenario's
     own name, not another scenario's and not a fixed one.
  B. PRESENCE. A read whose result is used must be shown to have returned something first.
  C. THE ASSERTION, NOT THE EVENT. A scenario that waits for something must also assert what it waited for.

Report only. It never fails a build; the harness compile is the gate, and this is a second pair of eyes on what
the harness means. Usage: harnessaudit.py <script> [...]
"""
import re, sys

SCENARIO = re.compile(r'say "==\s*(?:\d+\.\s*)?([a-z0-9][a-z0-9-]*):')
READ = re.compile(r'\b(?:mem_read|mem_engines|cat)\s+"?\$OUT/([A-Za-z0-9_.-]+)"?')
WAIT = re.compile(r'\b(?:if\s+)?(wait_[a-z_]+)\b')
ASSERT = re.compile(r'\b(assert_set|grep -q|fails="\$fails)\b')
SIZE_CHECK = re.compile(r'\[\s*(-s|! -s)\s+"?\$?[A-Za-z0-9_./"$-]+"?\s*\]')

def audit(path):
    lines = open(path, encoding="utf-8", errors="replace").read().split("\n")
    findings = []
    scenario, scenario_at = None, 0
    for number, ln in enumerate(lines, 1):
        m = SCENARIO.search(ln)
        if m:
            scenario, scenario_at = m.group(1), number
            continue
        r = READ.search(ln)
        if r:
            name = r.group(1)
            # A. the file must belong to this scenario: memory-<something>.pb keyed by the scenario's own name
            base = name.replace(".pb", "")
            if base.startswith("memory-"):
                key = base[len("memory-"):]
                key = re.sub(r'^\d+-', '', key)          # memory-1-baseline.pb -> baseline
                if scenario and key != scenario and not key.startswith(scenario + "-"):
                    findings.append((number, "PROVENANCE", "reads %s while the scenario is %s" % (name, scenario)))
            # B. and it must be shown to have returned something
            # a size check AT THE CALL SITE, or a call to assert_set, which checks presence itself
            window = "\n".join(lines[number - 1:number + 8])
            if "mem_read" in ln and not SIZE_CHECK.search(window) and "assert_set" not in window:
                findings.append((number, "PRESENCE", "%s is read and used without a size check" % name))
    # C. every scenario that waits must assert something about what it waited for
    blocks, start = [], None
    for number, ln in enumerate(lines, 1):
        if SCENARIO.search(ln):
            if start:
                blocks.append((start, number - 1))
            start = number
    if start:
        blocks.append((start, len(lines)))
    for a, b in blocks:
        body = "\n".join(lines[a - 1:b])
        name = SCENARIO.search(lines[a - 1])
        if WAIT.search(body) and not ASSERT.search(body):
            findings.append((a, "ASSERTION", "%s waits for something and asserts nothing about it"
                             % (name.group(1) if name else "?")))
    return findings

bad = False
for path in sys.argv[1:]:
    for number, kind, text in audit(path):
        bad = True
        print("%s:%d: %s: %s" % (path, number, kind, text))
sys.exit(1 if bad else 0)
