#!/usr/bin/env python3
"""EVERY WORKFLOW MUST BE A VALID WORKFLOW, AND A DUPLICATE KEY IS NOT (2027-01-01).

    tools/check/workflow-yaml.py
    tools/check/workflow-yaml.py --selftest

GitHub refuses a workflow whose YAML repeats a top-level key, and it refuses it in the worst way: the run appears with
the FILE PATH as its name, no jobs at all, and a "failure" a reader has to open to understand. That happened to
.github/workflows/phonon-mirror.yml on the day it was written - a `name:` above the comments and a second `name:`
below them - and nothing in this tree would have caught it: workflow-shell.sh parses the shell INSIDE the file, and
workflow-paths.py reads the paths, so a file that is not a workflow at all passes both.

PyYAML keeps the last duplicate silently, so this loads every workflow with a loader that refuses one. It also asks for
the three keys a workflow needs to be a workflow at all: a name, a trigger, and jobs.
"""
import pathlib
import sys
import tempfile

import yaml

ROOT = pathlib.Path(__file__).resolve().parents[2]
WORKFLOWS = ROOT / ".github" / "workflows"


class NoDuplicates(yaml.SafeLoader):
    pass


def _no_duplicates(loader, node, deep=False):
    seen = set()
    for key_node, _ in node.value:
        key = loader.construct_object(key_node, deep=deep)
        if key in seen:
            raise yaml.YAMLError("duplicate key %r at line %d" % (key, key_node.start_mark.line + 1))
        seen.add(key)
    return yaml.SafeLoader.construct_mapping(loader, node, deep)


NoDuplicates.add_constructor(yaml.resolver.BaseResolver.DEFAULT_MAPPING_TAG, _no_duplicates)


def check(path):
    """Returns a list of problems with one workflow file."""
    problems = []
    try:
        doc = yaml.load(path.read_text(encoding="utf-8"), Loader=NoDuplicates)
    except yaml.YAMLError as ex:
        return [str(ex).replace("\n", " ")]
    if not isinstance(doc, dict):
        return ["not a mapping"]
    # `on:` IS A BOOLEAN TO YAML 1.1, so PyYAML hands back the key `True` and a check for the string "on" would fail
    # every workflow in this tree - proved by this file's own first run, which named all twenty.
    for key in ("name", "jobs"):
        if key not in doc:
            problems.append("no %r" % key)
    if "on" not in doc and True not in doc:
        problems.append("no 'on'")
    return problems


def main():
    if "--selftest" in sys.argv:
        bad = 0
        with tempfile.TemporaryDirectory() as d:
            dup = pathlib.Path(d) / "dup.yml"
            dup.write_text("name: a\non: push\nname: b\njobs: {}\n", encoding="utf-8")
            if not check(dup):
                print("selftest: a duplicate name was accepted")
                bad += 1
            good = pathlib.Path(d) / "good.yml"
            good.write_text("name: a\non: push\njobs: {}\n", encoding="utf-8")
            if check(good):
                print("selftest: a valid workflow was refused: " + ", ".join(check(good)))
                bad += 1
            nojobs = pathlib.Path(d) / "nojobs.yml"
            nojobs.write_text("name: a\non: push\n", encoding="utf-8")
            if not check(nojobs):
                print("selftest: a workflow with no jobs was accepted")
                bad += 1
        print("workflow-yaml selftest: " + ("PASS" if bad == 0 else "FAIL"))
        return 1 if bad else 0
    failed = 0
    files = sorted(WORKFLOWS.glob("*.yml")) + sorted(WORKFLOWS.glob("*.yaml"))
    for path in files:
        problems = check(path)
        if problems:
            failed += 1
            print("%s: %s" % (path.name, "; ".join(problems)))
    if failed:
        print("workflow-yaml: %d of %d workflow(s) are not valid workflows" % (failed, len(files)))
        return 1
    print("workflow-yaml: %d workflow(s), each a valid workflow with a name, a trigger and jobs" % len(files))
    return 0


if __name__ == "__main__":
    sys.exit(main())
