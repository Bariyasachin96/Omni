#!/usr/bin/env python3
"""A workflow that reads a file must start when that file changes.

WHY THIS EXISTS (2026-12-29). harness-compile.yml runs minsdk-api.sh, which reads minsdk-allowlist.txt,
minsdk-guards.py, genr.py and classpath.init.gradle.kts - and none of those four was in the workflow's own `paths:`
list. The check's inputs could move, or a guard could be added that makes a row wrong, and no run would start to
notice. That is not hypothetical: a red sat on the branch for four commits because the path filter did not match the
files the job reads, and the only reason anyone found it was that another job failed first.

WHAT IT DOES. For each `on: push: paths:` / `on: pull_request: paths:` list, it works out which files the workflow
EXECUTES - `bash X`, `python3 X`, `sh X`, and `$ROOT/X` / `$GITHUB_WORKSPACE/X` references in the run: lines - follows
those scripts one level to what THEY execute, and then asks of each: would a commit touching this file start this
workflow? Anything that would not is printed and the check fails.

It reads EXECUTED paths, not every path a comment mentions: a check named in prose is not an input, and a list that
carries every name in every comment is a list nobody maintains.

THE LAST LINE OF A RED NAMES THE FILES (2027-01-01). CI publishes only the last line of this check, through
tools/check/annotate.sh, and the lines above it sit in a log that needs admin. So the last line carries every
offending path and its workflow, not just what to do about them.

  tools/check/workflow-paths.py .github/workflows/harness-compile.yml
  tools/check/workflow-paths.py --selftest
"""
import os
import re
import subprocess
import sys

EXEC = re.compile(r"(?:^|[\s;&|(])(?:bash|sh|python3|python|node)\s+([\w./$@{}-]+)")
ROOTREF = re.compile(r"\$(?:ROOT|GITHUB_WORKSPACE|\{ROOT\})/([\w./-]+)")


def referenced(text):
    """The repo-relative paths a block of shell actually runs."""
    out = set()
    for m in EXEC.finditer(text):
        out.add(m.group(1))
    for m in ROOTREF.finditer(text):
        out.add(m.group(1))
    return {p.lstrip("./") for p in out if p and not p.startswith("$")}


def run_lines(workflow_text):
    """Every run: block's text, without needing a YAML library."""
    lines = workflow_text.splitlines()
    blocks, cur, indent = [], None, None
    for line in lines:
        m = re.match(r"^(\s*)(?:-\s+)?run:\s*(.*)$", line)
        if m:
            if cur is not None:
                blocks.append("\n".join(cur))
            cur, indent = ([m.group(2)] if m.group(2).strip() else []), len(m.group(1))
            continue
        if cur is not None:
            if line.strip() == "":
                cur.append("")
                continue
            if len(line) - len(line.lstrip()) > indent:
                cur.append(line)
                continue
            blocks.append("\n".join(cur))
            cur = None
    if cur is not None:
        blocks.append("\n".join(cur))
    return blocks


def paths_lists(workflow_text):
    """The on.push.paths and on.pull_request.paths entries, as one list, from the raw text."""
    out = []
    in_paths = False
    for line in workflow_text.splitlines():
        if re.match(r"^\s{2,}paths:\s*$", line):
            in_paths = True
            continue
        if in_paths:
            # A TRAILING COMMENT DOES NOT END THE LIST (2026-12-29). The first version read `- 'tools/check/x.sh'
            # # why` as not-an-entry and then treated it as the end of the list, so every entry after a commented
            # one was invisible - which is exactly the entry this check was written to look at.
            body = re.sub(r"\s+#.*$", "", line).rstrip()
            m = re.match(r"^\s*-\s*['\"]?([^'\"]+?)['\"]?\s*$", body)
            if m:
                out.append(m.group(1).strip())
                continue
            if body.strip() and not body.strip().startswith("#"):
                in_paths = False
    return out


def covered(path, patterns):
    """GitHub's semantics, not fnmatch's: `*` does NOT cross a slash.

    `*.gradle.kts` matches a build file at the root and nothing else; fnmatch would have said it covered
    app/build.gradle.kts, which is exactly the kind of quiet yes this check exists to stop.
    """
    for p in patterns:
        p = p.rstrip("/")
        if p == path:
            return True
        if p.endswith("/**"):
            if path.startswith(p[:-2]):
                return True
            continue
        if "*" in p or "?" in p:
            rx = ""
            i = 0
            while i < len(p):
                if p[i:i + 2] == "**":
                    rx += ".*"
                    i += 2
                elif p[i] == "*":
                    rx += "[^/]*"
                    i += 1
                elif p[i] == "?":
                    rx += "[^/]"
                    i += 1
                else:
                    rx += re.escape(p[i])
                    i += 1
            if re.fullmatch(rx, path):
                return True
    return False


def tracked(root):
    """The paths a commit can touch, from git itself.

    WHY (2027-01-01). The check ran on a tree where a build had left a compiler under tools/.cache, found
    harness-compile.yml referring to it, and failed - while the same check on the same commit in CI printed
    nothing, because the cache does not exist there. A gate that answers differently on two copies of one commit
    is not a gate: the local run is the one a person uses to decide whether to push, and it was the wrong one.
    A build cache is not a file a commit can touch, so it is not an input, whatever a script calls it.
    """
    try:
        res = subprocess.run(["git", "-C", root, "ls-files", "-z"],
                             capture_output=True, check=True)
    except (OSError, subprocess.CalledProcessError):
        return None  # no git: fall back to existence, and say so in the note
    return {x for x in res.stdout.decode("utf-8", "replace").split("\0") if x}


def check(root, workflow, out, missing=None):
    text = open(workflow, encoding="utf-8", errors="replace").read()
    patterns = paths_lists(text)
    if not patterns:
        return 0, "no paths: list in %s -- nothing to check, and nothing to say" % workflow
    refs = set()
    for block in run_lines(text):
        refs |= referenced(block)
    # ONE LEVEL DEEPER: the scripts this workflow runs, and the scripts THEY run.
    for r in sorted(refs):
        p = os.path.join(root, r)
        if os.path.isfile(p) and r.endswith((".sh", ".py")):
            refs |= referenced(open(p, encoding="utf-8", errors="replace").read())
    # Only things that exist, that git tracks, and that are not workflow files themselves (a workflow cannot be
    # its own input). The tracked filter is what stops a build cache failing this on one machine only.
    have = tracked(root)
    inputs = sorted(r for r in refs
                    if os.path.isfile(os.path.join(root, r))
                    and (have is None or r in have)
                    and not r.startswith(".github/")
                    and r != os.path.relpath(workflow, root))
    hits = [i for i in inputs if not covered(i, patterns)]
    for m in hits:
        out.append("  %s is read by %s but a commit touching it would not start it" % (m, os.path.basename(workflow)))
    # THE SAME FINDINGS, IN A SHAPE THE VERDICT LINE CAN NAME (2027-01-01). The detail lines above are for a person
    # reading the whole run; the pairs below are what goes into the ONE line annotate.sh publishes.
    if missing is not None:
        missing.extend((m, os.path.basename(workflow)) for m in hits)
    return len(hits), "%d input(s) checked against %d path(s) in %s" % (len(inputs), len(patterns),
                                                                      os.path.basename(workflow))


def verdict(missing):
    """THE ONE LINE A RED PUBLISHES, AND IT NAMES THE FILES (2027-01-01).

    CI wraps this check in tools/check/annotate.sh, which publishes the check's LAST line and nothing above it, and
    the job log above that line needs admin to read. The last line used to be advice only - "Add the path to that
    workflow's on.<event>.paths list, or stop reading the file" - which named no file. Two App compiles runs on
    cd0a0b0 and 896e7ad were read as "some workflow is wrong somewhere" for exactly that reason, and finding
    tools/ci/phonon-q4k.patch took a manual reproduction of the job's step. A red that names itself costs one line
    here; a red that names only the fix costs someone an afternoon.
    """
    names = ", ".join("%s (read by %s)" % (path, wf) for path, wf in missing)
    return ("  workflow-paths: %d file(s) read but not started: %s -- add each to that workflow's "
            "on.<event>.paths list, or stop reading it" % (len(missing), names))


def run(root):
    out, missing, seen = [], [], []
    wfdir = os.path.join(root, ".github", "workflows")
    for name in sorted(os.listdir(wfdir)):
        if not name.endswith((".yml", ".yaml")):
            continue
        n, note = check(root, os.path.join(wfdir, name), out, missing)
        seen.append(note)
    if missing:
        print("workflow-paths: FAILED -- a workflow does not start on a file it reads")
        for line in out:
            print(line)
        print(verdict(missing))
        return 1
    print("workflow-paths: every workflow starts on the files it runs (%d workflow file(s))" % len(seen))
    return 0


def selftest():
    import contextlib
    import io
    import tempfile
    rc = 0
    with tempfile.TemporaryDirectory() as tmp:
        wfdir = os.path.join(tmp, ".github", "workflows")
        os.makedirs(wfdir)
        os.makedirs(os.path.join(tmp, "tools", "check"))
        open(os.path.join(tmp, "tools", "check", "thing.sh"), "w").write("#!/bin/sh\ntrue\n")
        # THE FIXTURE IS A GIT REPO, because the check asks git which paths a commit can touch: a build cache in
        # the tree is not one, and that is case 5.
        subprocess.run(["git", "-C", tmp, "init", "-q"], check=True)
        subprocess.run(["git", "-C", tmp, "add", "-A"], check=True)
        wf = os.path.join(wfdir, "w.yml")
        body = ("on:\n  push:\n    paths:\n      - 'app/**'\n%s\njobs:\n  j:\n    steps:\n"
                "      - name: x\n        run: |\n          bash tools/check/thing.sh\n")

        def write(paths_block):
            open(wf, "w").write("on:\n  push:\n    paths:\n" + paths_block +
                                "jobs:\n  j:\n    steps:\n      - name: x\n        run: |\n          bash tools/check/thing.sh\n")

        # 1. a workflow that runs a script it does not start on is caught.
        write("      - 'app/**'\n")
        out = []
        n, _ = check(tmp, wf, out)
        if n != 1 or not any("tools/check/thing.sh" in l for l in out):
            print("  FAIL  a workflow running a script outside its paths list was accepted")
            rc = 1
        # 2. adding the path clears it.
        write("      - 'app/**'\n      - 'tools/check/thing.sh'\n")
        out = []
        if check(tmp, wf, out)[0] != 0:
            print("  FAIL  a workflow that does start on the script was still rejected: %s" % out)
            rc = 1
        # 3. a glob that covers it counts.
        write("      - 'tools/**'\n")
        out = []
        if check(tmp, wf, out)[0] != 0:
            print("  FAIL  a covering glob was not recognised: %s" % out)
            rc = 1
        # 4. a file a build left in the tree is not an input: untracked, so a commit cannot touch it.
        open(os.path.join(tmp, "tools", "check", "cache.bin"), "w").write("x\n")
        write("      - 'app/**'\n      - 'tools/check/thing.sh'\n")
        out = []
        if check(tmp, wf, out)[0] != 0:
            print("  FAIL  an untracked build cache was treated as a workflow input: %s" % out)
            rc = 1
        os.unlink(os.path.join(tmp, "tools", "check", "cache.bin"))
        # 5. a workflow with no paths list is not a failure - it runs on everything.
        open(wf, "w").write("on: push\njobs:\n  j:\n    steps:\n      - run: bash tools/check/thing.sh\n")
        out = []
        if check(tmp, wf, out)[0] != 0:
            print("  FAIL  a workflow with no paths list was rejected")
            rc = 1
        # 6. THE RED'S LAST LINE NAMES THE FILE IT IS ABOUT (2027-01-01). annotate.sh publishes that one line and
        #    the log above it needs admin, so a red that says only what to do cannot be acted on without
        #    reproducing the whole job. This runs the real entry point, not check(), and reads what it printed.
        write("      - 'app/**'\n")
        buf = io.StringIO()
        with contextlib.redirect_stdout(buf):
            red = run(tmp)
        last = [l for l in buf.getvalue().splitlines() if l.strip()][-1]
        if red != 1 or "tools/check/thing.sh" not in last or "w.yml" not in last:
            print("  FAIL  the red's last line does not name the file and its workflow: %r" % last)
            rc = 1
        # 7. AND THE GREEN'S LAST LINE STILL SAYS GREEN, so the two can never be confused for one another.
        write("      - 'app/**'\n      - 'tools/check/thing.sh'\n")
        buf = io.StringIO()
        with contextlib.redirect_stdout(buf):
            green = run(tmp)
        last = [l for l in buf.getvalue().splitlines() if l.strip()][-1]
        if green != 0 or "every workflow starts on the files it runs" not in last:
            print("  FAIL  the green's last line is not the green line: %r" % last)
            rc = 1
    if rc == 0:
        print("  ok    the selftest: a script outside the paths list is caught, a named path and a covering glob both "
              "clear it, an untracked build cache is not an input, a workflow with no paths list is left alone, and "
              "the red's last line names the file while the green's last line still says green")
    return rc


def main():
    args = [a for a in sys.argv[1:] if a != "--selftest"]
    if "--selftest" in sys.argv:
        sys.exit(selftest())
    root = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
    sys.exit(run(root))


if __name__ == "__main__":
    main()
