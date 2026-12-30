#!/usr/bin/env python3
"""Which harnesses lift which app source file, as a list that is checked.

WHY THIS EXISTS (2026-12-31). Adding one call to EasyVoiceTtsService.kt broke
three harnesses in a night (speakpipe twice, enginefinder once), and each break
was found by CI thirteen minutes later rather than by the person cutting the
change. A harness lifts a copy of an app file and compiles it against its own
stand-ins; a call the app adds inside a lifted function has no stand-in, so the
harness stops compiling - and the harness that stops compiling is not the file
the author edited, so nothing in front of them says so.

The cheap guard is a list: for every harness, the app source files it lifts.
The list is derived from the harnesses themselves (tools/verify/*/run.sh, and
the gen.py arguments inside them), never typed from memory, and checked here so
it cannot drift. A harness that starts lifting a file the list does not name is
a failure, and so is a row that names a lift nothing makes any more.

    tools/ci/liftlist.py                  check the list against the tree
    tools/ci/liftlist.py --selftest       prove the check can fail, both ways
    tools/ci/liftlist.py --for FILE       which harnesses lift FILE
    tools/ci/liftlist.py --changed BASE   which harnesses lift anything changed since BASE

WHAT IS IN SCOPE, SAID RATHER THAN IMPLIED: Kotlin and Java sources under
app/src/main/java. Native sources, assets and manifests are lifted by some
harnesses too (allscripts and cld2tables build the real CLD2 bridge), and they
are NOT in this list; a change there is a rebuild question, not a stand-in
question, and pretending this list covers it would make it wrong.
"""

import argparse
import os
import re
import subprocess
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
VERIFY = os.path.join(ROOT, "tools", "verify")
DEFAULT_LIST = os.path.join(ROOT, "tools", "ci", "harness-lifts.tsv")

APP_SRC = "app/src/main/java"
APP_PKG = "app/src/main/java/com/sachinbaria/easyvoice"
# The shapes a run.sh names a lifted file in: the full repo path, or a variable
# that was itself set to the app's package directory ($APP, $SRC, ...) followed
# by the file name. The variable is read from the harness, never assumed: $HERE
# and $WORK name the harness's own Check.kt and Driver.kt, which are not app
# files and must not appear here as lifts.
FULL = re.compile(r"app/src/main/java/com/sachinbaria/easyvoice/([A-Za-z0-9_]+\.(?:kt|java))")
VAR_DEF = re.compile(
    r"^\s*(?:export\s+)?([A-Za-z_][A-Za-z0-9_]*)=\"?\$?\{?ROOT\}?/?" + re.escape(APP_PKG)
)


def harness_dirs():
    return sorted(
        d for d in os.listdir(VERIFY) if os.path.isfile(os.path.join(VERIFY, d, "run.sh"))
    )


def derived():
    """{harness: set(source path)} from the harnesses' own run.sh, comments skipped.

    Comments are skipped because they talk about files a harness does not lift
    ("copies PiperText.kt, rewrites it" sits beside a run that lifts three other
    files); a comment naming a file would put a row in this list that no cut has
    to act on, and a list with rows nobody acts on stops being read.

    A name is kept only when it is a file that exists in the app tree. Without
    that, a variable holding the harness's own directory ($HERE/Driver.kt) reads
    as a lift of an app file, and the list fills with rows no change can ever
    make anyone act on.

    THREE SHAPES, because the tree uses three and a list that reads one of them
    is wrong about the other two: a full repo path on the line, a variable set
    to the app's package directory followed by the file name, and the for-loop
    (speechtext, segmenter, unicode2 copy their list in a loop, which the first
    two shapes do not see at all - that omission was found on 2026-12-31, after
    the list had already been checked in).
    """
    out = {}
    for h in harness_dirs():
        path = os.path.join(VERIFY, h, "run.sh")
        with open(path, encoding="utf-8", errors="replace") as fh:
            raw = fh.read().splitlines()
        lines = []
        joined = ""
        for line in raw:
            if line.rstrip().endswith("\\"):
                joined += line.rstrip()[:-1] + " "
                continue
            lines.append(joined + line)
            joined = ""
        if joined:
            lines.append(joined)
        code = [ln for ln in lines if not ln.lstrip().startswith("#")]
        srcs = set()
        pkg_vars = set()
        for line in code:
            m = VAR_DEF.match(line)
            if m:
                pkg_vars.add(m.group(1))
        var_re = None
        if pkg_vars:
            names = "|".join(sorted(pkg_vars))
            var_re = re.compile(r"\$\{?(?:%s)\}?/([A-Za-z0-9_]+\.(?:kt|java))" % names)
        for line in code:
            for m in FULL.finditer(line):
                srcs.add(m.group(1))
            if var_re is not None:
                for m in var_re.finditer(line):
                    srcs.add(m.group(1))
        for loop_var, names in for_loops("\n".join(code)):
            # The loop only counts when its body really copies "$APP/$f" - the
            # names of any other for-loop are unrelated to the app.
            if not re.search(r"\$\{?APP\}?/\$\{?%s\}?" % re.escape(loop_var), "\n".join(code)):
                continue
            for n in names:
                n = n[:-3] if n.endswith(".kt") else n
                if re.fullmatch(r"[A-Za-z0-9_]+", n):
                    srcs.add(n + ".kt")
        srcs = {
            "%s/com/sachinbaria/easyvoice/%s" % (APP_SRC, n)
            for n in srcs
            if os.path.isfile(os.path.join(ROOT, APP_PKG, n))
        }
        if srcs:
            out[h] = srcs
    return out


FOR = re.compile(
    r"\bfor\s+([A-Za-z_][A-Za-z0-9_]*)\s+in\s+([^;]*?)\s*;?\s*do\b", re.S
)


def for_loops(text):
    """[(loop var, [literal names])] for every `for v in A B C; do` in the text.

    A list that is itself a variable ($NEG_FILES) yields no names: it cannot be
    read from the harness, and inventing names for it would be a guess.
    """
    out = []
    for m in FOR.finditer(text):
        var, items = m.group(1), m.group(2).split()
        if any(i.startswith("$") for i in items):
            continue
        out.append((var, items))
    return out


def recorded(list_path):
    pairs = {}
    with open(list_path, encoding="utf-8") as fh:
        for lineno, line in enumerate(fh, 1):
            line = line.rstrip("\n")
            if not line.strip() or line.lstrip().startswith("#"):
                continue
            cols = line.split("\t")
            if len(cols) != 2:
                raise SystemExit(
                    "%s:%d: a row is harness<TAB>source and this one has %d column(s)"
                    % (list_path, lineno, len(cols))
                )
            pairs.setdefault(cols[0], set()).add(cols[1])
    return pairs


def compare(d, r):
    missing, stale = [], []
    for h in sorted(set(d) | set(r)):
        have, want = d.get(h, set()), r.get(h, set())
        for s in sorted(have - want):
            missing.append((h, s))
        for s in sorted(want - have):
            stale.append((h, s))
    return missing, stale


def selftest(d):
    """The check must fail on a dropped row and on an invented one, or it proves nothing.

    The derivation is tested too, on the four shapes that have each been wrong at
    least once: a full repo path (speakpipe, enginefinder), the for-loop
    (speechtext), and a name that appears only in a comment, which is NOT a lift
    (modelfmt mentions PiperVoices.kt and does not copy it).
    """
    ok = True

    def expect(harness, name, present):
        nonlocal ok
        path = "%s/com/sachinbaria/easyvoice/%s" % (APP_SRC, name)
        got = path in d.get(harness, set())
        if got != present:
            print(
                "SELFTEST FAIL: %s %s lift %s, and the derivation says %s"
                % (harness, "does not" if present else "does", name, "it does" if got else "it does not")
            )
            ok = False

    expect("speakpipe", "EasyVoiceTtsService.kt", True)
    expect("enginefinder", "EngineFinder.kt", True)
    expect("speechtext", "Segmenter.kt", True)      # the for-loop shape
    expect("unicode2", "UnicodeData.kt", True)      # the for-loop shape, names carrying .kt
    expect("modelfmt", "PiperVoices.kt", False)     # named in a comment only

    full = {h: set(v) for h, v in d.items()}
    h0 = sorted(full)[0]
    s0 = sorted(full[h0])[0]

    dropped = {h: set(v) for h, v in full.items()}
    dropped[h0].discard(s0)
    m, st = compare(full, dropped)
    if (h0, s0) not in m or st:
        print("SELFTEST FAIL: a dropped row was not reported as missing (%r)" % ((h0, s0),))
        ok = False

    invented = {h: set(v) for h, v in full.items()}
    invented.setdefault("no-such-harness", set()).add("%s/com/sachinbaria/easyvoice/NoSuch.kt" % APP_SRC)
    m, st = compare(full, invented)
    if not st or m:
        print("SELFTEST FAIL: an invented row was not reported as stale")
        ok = False

    if ok:
        print(
            "liftlist selftest: the derivation reads a full path, a package variable and a for-loop, ignores a "
            "comment, and the check reports a dropped row and an invented one "
            "(dropped %s/%s, invented no-such-harness/NoSuch.kt)" % (h0, s0.split("/")[-1])
        )
    return 0 if ok else 1


def changed_harnesses(d, base):
    try:
        out = subprocess.run(
            ["git", "-C", ROOT, "diff", "--name-only", base],
            check=True, capture_output=True, text=True,
        ).stdout
    except subprocess.CalledProcessError as exc:
        raise SystemExit("git diff against %s failed: %s" % (base, exc.stderr.strip()))
    files = [f for f in out.splitlines() if f.startswith(APP_SRC) and f.endswith((".kt", ".java"))]
    if not files:
        print("no app source changed since %s" % base)
        return 0
    for f in sorted(files):
        lifters = sorted(h for h, srcs in d.items() if f in srcs)
        if lifters:
            print("%s\n    %s" % (f, " ".join(lifters)))
        else:
            print("%s\n    (no harness lifts it)" % f)
    return 0


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--list", default=DEFAULT_LIST)
    ap.add_argument("--for", dest="for_file", metavar="FILE")
    ap.add_argument("--changed", metavar="BASE")
    ap.add_argument(
        "--basenames",
        metavar="NAME",
        nargs="+",
        help="app file basenames (with or without .kt); print the harnesses that lift any of them",
    )
    ap.add_argument("--selftest", action="store_true")
    args = ap.parse_args()

    d = derived()
    if not d:
        print("liftlist: derived no lifts at all from %s - the derivation is broken, not the tree" % VERIFY)
        return 1

    if args.selftest:
        return selftest(d)

    if args.for_file:
        target = args.for_file
        if not target.startswith(APP_SRC):
            target = "%s/com/sachinbaria/easyvoice/%s" % (APP_SRC, os.path.basename(target))
        lifters = sorted(h for h, srcs in d.items() if target in srcs)
        print("%s\n    %s" % (target, " ".join(lifters) if lifters else "(no harness lifts it)"))
        return 0

    if args.changed:
        return changed_harnesses(d, args.changed)

    if args.basenames:
        want = {n[:-3] if n.endswith(".kt") else n for n in args.basenames}
        for h in sorted(h for h, srcs in d.items() if any(s.split("/")[-1][:-3] in want for s in srcs)):
            print(h)
        return 0

    if not os.path.isfile(args.list):
        print("liftlist: no list at %s - it is part of the record, not optional" % args.list)
        return 1
    r = recorded(args.list)
    missing, stale = compare(d, r)
    if missing or stale:
        for h, s in missing:
            print("LIFTS A FILE THE LIST DOES NOT NAME  %s lifts %s" % (h, s))
        for h, s in stale:
            print("STALE ROW  %s is recorded as lifting %s and no longer does" % (h, s))
        print(
            "liftlist: %d unrecorded lift(s), %d stale row(s) - fix %s"
            % (len(missing), len(stale), os.path.relpath(args.list, ROOT))
        )
        return 1
    pairs = sum(len(v) for v in d.values())
    print(
        "harness lifts: %d harness(es), %d lift(s), every one recorded"
        % (len(d), pairs)
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
