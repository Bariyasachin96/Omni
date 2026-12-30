#!/usr/bin/env python3
"""A PLANT THAT CAN NO LONGER ATTACH IS NOT A PLANT (2026-12-30).

WHY THIS EXISTS. 41 plants in tools/verify are written as the search side of a replace() or a grep -q: a whole line
of app source. When that line moves, the replace matches nothing, the harness's negative path proceeds as if the
plant were in place, and no job says a word. Only one harness's negative path is run by any workflow --
build.yml:216 runs EV_NEG=one for streamclock -- so for the other forty a moved app line is silent. That is the same
shape as the two false greens this lane spent 2026-12-30 unpicking.

WHAT THIS CHECKS. Not that a plant fires: that needs the harness's negative path built and run (EV_NEG=<name>), which
is a build per harness. This checks the cheap half, in seconds: that every plant can still ATTACH -- the app line it
replaces, or greps for, is still in the app file it was written against. A moved line is the failure that actually
happens when the app moves under the harnesses, and it is the one nothing was watching.

  tools/check/plants.py                 check every registered plant against the app tree
  tools/check/plants.py --write         regenerate tools/check/plants.txt from the tree
  tools/check/plants.py --root DIR      check another tree
  tools/check/plants.py --selftest      prove this check's OWN red path, in the tree it runs in

WHY A SELFTEST AND NOT A THROWAWAY BRANCH (2026-12-30). A gate that has only ever been green is not a gate, and this
one had two greens and no red. Proving the red by pushing a broken branch would start harness-compile as well (its
`paths:` includes app/** and tools/verify/**), which is twenty-five minutes of runner time to prove ten seconds of
check. So the red path is proven here instead, on every run: --selftest copies the app sources and the harness sources
into a temp tree, moves one registered plant's app line, and requires the check to name it; then adds a plant that is
not in the registry and requires the check to name that too. If either comes back green, the selftest fails the job.

TWO FAILURES, BOTH BY NAME. A plant whose line is gone prints PLANT STALE with the harness file and line, the app file
it expected, and the exact text it expected to find. A plant that exists in a harness but not in the registry prints
PLANT NOT REGISTERED with the same detail -- so a new plant cannot arrive without the registry, and the registry cannot
quietly shrink.

SCOPE. Python harness sources and the python heredocs inside shell harnesses; a literal shorter than 25 characters is
structural (a rename, a `private ` strip), not a plant, and is not registered. Plants written in .kt harness sources
are not scanned here.
"""
import ast
import os
import re
import sys

MIN = 25
REGISTRY = "tools/check/plants.txt"
APP = "app/src/main"
SKIP = ("__pycache__", "/cache/", ".git")


def app_texts(root):
    out = {}
    for base, dirs, files in os.walk(os.path.join(root, APP)):
        dirs[:] = [d for d in dirs if d not in ("__pycache__",)]
        for f in files:
            if f.endswith(".kt"):
                p = os.path.join(base, f)
                try:
                    out[os.path.relpath(p, root)] = open(p, encoding="utf-8", errors="ignore").read()
                except OSError:
                    pass
    return out


def heredocs(path):
    """(offset, text) for each `<<'PY'`-style heredoc in a shell script, offset = lines before the body."""
    lines = open(path, encoding="utf-8", errors="ignore").read().splitlines()
    out, i = [], 0
    while i < len(lines):
        l = lines[i]
        if "<<'" in l or ("<<PY" in l):
            tag = l.split("<<", 1)[1].strip().lstrip("'").split("'")[0].strip()
            if tag:
                j = i + 1
                body = []
                while j < len(lines) and lines[j].strip() != tag:
                    body.append(lines[j])
                    j += 1
                out.append((i + 1, "\n".join(body)))
                i = j
        i += 1
    return out


def chunks(path):
    if path.endswith(".py"):
        return [(0, open(path, encoding="utf-8", errors="ignore").read())]
    return heredocs(path)


def plants_in(path):
    """Every (line, literal) that is the search side of a replace, or the left of an `in` assert."""
    found = []
    for off, text in chunks(path):
        try:
            tree = ast.parse("\n" * off + text)
        except SyntaxError:
            continue
        for node in ast.walk(tree):
            lit = None
            if isinstance(node, ast.Call) and isinstance(node.func, ast.Attribute) and node.func.attr == "replace":
                if node.args and isinstance(node.args[0], ast.Constant) and isinstance(node.args[0].value, str):
                    lit = node.args[0].value
            elif isinstance(node, ast.Assert) and isinstance(node.test, ast.Compare):
                for op, cmp_ in zip(node.test.ops, node.test.comparators):
                    if isinstance(op, ast.In) and isinstance(cmp_, ast.Constant) and isinstance(cmp_.value, str):
                        lit = cmp_.value
            if lit and len(lit) >= MIN and not lit.startswith("$"):
                found.append((node.lineno, lit))
    return found


def harness_files(root):
    out = []
    for base, dirs, files in os.walk(os.path.join(root, "tools/verify")):
        dirs[:] = [d for d in dirs if d not in ("__pycache__", "cache", "cld2_src")]
        for f in files:
            if f.endswith((".py", ".sh")):
                out.append(os.path.relpath(os.path.join(base, f), root))
    return sorted(out)


def discover(root, apps):
    """[(harness, line, [app files containing it], literal)] for plants that can attach today."""
    out = []
    for h in harness_files(root):
        for line, lit in plants_in(os.path.join(root, h)):
            where = sorted(p for p, t in apps.items() if lit in t)
            if where:
                out.append((h, line, where, lit))
    return out


def esc(s):
    return s.replace("\\", "\\\\").replace("\n", "\\n").replace("\t", "\\t").replace("\r", "\\r")


def unesc(s):
    out, i = [], 0
    while i < len(s):
        c = s[i]
        if c == "\\" and i + 1 < len(s):
            n = s[i + 1]
            out.append({"n": "\n", "t": "\t", "r": "\r", "\\": "\\"}.get(n, n))
            i += 2
        else:
            out.append(c)
            i += 1
    return "".join(out)


def neg_name(root, harness, line):
    """The EV_NEG case a plant site sits under, so the message names the plant and not only its address."""
    try:
        lines = open(os.path.join(root, harness), encoding="utf-8", errors="ignore").read().splitlines()
    except OSError:
        return ""
    for l in reversed(lines[:max(0, line)]):
        m = re.search(r'(?i)(?:EV_)?NEG\s*==\s*"([^"]+)"', l) or re.search(r'^\s*"([A-Za-z0-9_-]+)"\s*:\s*\(', l)
        if m:
            return m.group(1)
    return ""


def case(root, harness, line):
    n = neg_name(root, harness, line)
    return " [EV_NEG=" + n + "]" if n else ""


def more(lit):
    n = len([l for l in lit.splitlines() if l.strip()])
    return "" if n <= 1 else " (+%d more lines)" % (n - 1)


def first_line(lit):
    for l in lit.splitlines():
        if l.strip():
            return l.strip()
    return lit


def selftest(root):
    """Copy the tree's sources somewhere harmless, break two things, and require the check to name both."""
    import shutil
    import subprocess
    import tempfile

    tmp = tempfile.mkdtemp(prefix="plants-selftest-")
    try:
        for base, dirs, files in os.walk(os.path.join(root, APP)):
            dirs[:] = [d for d in dirs if d not in ("__pycache__", "cld2_src")]
            for f in files:
                if f.endswith(".kt"):
                    src = os.path.join(base, f)
                    dst = os.path.join(tmp, os.path.relpath(src, root))
                    os.makedirs(os.path.dirname(dst), exist_ok=True)
                    shutil.copyfile(src, dst)
        for base, dirs, files in os.walk(os.path.join(root, "tools/verify")):
            dirs[:] = [d for d in dirs if d not in ("__pycache__", "cache", "cld2_src")]
            for f in files:
                if f.endswith((".py", ".sh")):
                    src = os.path.join(base, f)
                    dst = os.path.join(tmp, os.path.relpath(src, root))
                    os.makedirs(os.path.dirname(dst), exist_ok=True)
                    shutil.copyfile(src, dst)
        os.makedirs(os.path.join(tmp, "tools/check"), exist_ok=True)
        shutil.copyfile(os.path.join(root, REGISTRY), os.path.join(tmp, REGISTRY))

        reg = [l.rstrip("\n").split("\t") for l in open(os.path.join(tmp, REGISTRY), encoding="utf-8")
               if l.strip() and not l.startswith("#")]
        reg = [r for r in reg if len(r) == 4]
        # A PLANT WHOSE LINE MOVED, IN A FILE THAT HOLDS IT ONCE, so the break cannot be masked by a twin.
        victim = None
        for h, line, where, lit in reg:
            lit = unesc(lit)
            for p in where.split("|"):
                full = os.path.join(tmp, p)
                if os.path.exists(full) and open(full, encoding="utf-8", errors="ignore").read().count(lit) == 1:
                    victim = (h, int(line), p, lit)
                    break
            if victim:
                break
        if not victim:
            print("PLANT SELFTEST: FAIL no registered plant could be broken in the copy -- the selftest measured nothing")
            return 1
        h, line, p, lit = victim
        full = os.path.join(tmp, p)
        text = open(full, encoding="utf-8", errors="ignore").read()
        moved = lit.replace("(", "( ", 1) if "(" in lit else "    " + lit
        open(full, "w", encoding="utf-8").write(text.replace(lit, moved, 1))

        def run():
            r = subprocess.run([sys.executable, os.path.join(root, "tools/check/plants.py"), "--root", tmp],
                               capture_output=True, text=True)
            return r.returncode, r.stdout + r.stderr

        rc, out = run()
        if rc == 0 or "PLANT STALE" not in out or "%s:%d" % (h, line) not in out:
            print("PLANT SELFTEST: FAIL a moved app line did not go red by name")
            print(out[-1200:])
            return 1
        print("PLANT SELFTEST: a moved line is red and named -- %s:%d" % (h, line))

        # A PLANT THAT IS NOT IN THE REGISTRY, appended to a python harness the registry already knows. The literal has
        # to be one that is still in the copy (the one above was just moved) and one this harness does not already
        # carry, or discovery sees no new pair and the selftest would be measuring nothing.
        known = {(e[0], unesc(e[3])) for e in reg}
        py = next((e[0] for e in reg if e[0].endswith(".py")), None)
        other = next((unesc(e[3]) for e in reg
                      if e[0] != py and (py, unesc(e[3])) not in known
                      and all(os.path.exists(os.path.join(tmp, q)) and unesc(e[3]) in
                              open(os.path.join(tmp, q), encoding="utf-8", errors="ignore").read()
                              for q in e[2].split("|"))), None)
        if not py or not other:
            print("PLANT SELFTEST: FAIL no python harness and free literal to plant into -- the selftest measured nothing")
            return 1
        target = os.path.join(tmp, py)
        with open(target, "a", encoding="utf-8") as fh:
            fh.write("\n# plants selftest: a plant that nobody registered\n_selftest_plant = 1\n"
                     "_selftest_plant = %r.replace(%r, '')\n" % (other, other))
        rc, out = run()
        if rc == 0 or "PLANT NOT REGISTERED" not in out:
            print("PLANT SELFTEST: FAIL an unregistered plant did not go red by name")
            print(out[-1200:])
            return 1
        print("PLANT SELFTEST: an unregistered plant is red and named")
        print("PLANT SELFTEST: PASS both red paths fire in the tree this job runs in")
        return 0
    finally:
        shutil.rmtree(tmp, ignore_errors=True)


def main():
    root = "."
    write = "--write" in sys.argv
    if "--selftest" in sys.argv:
        return selftest(".")
    if "--root" in sys.argv:
        root = sys.argv[sys.argv.index("--root") + 1]
    apps = app_texts(root)
    if not apps:
        print("plants: no app sources under " + os.path.join(root, APP) + " -- refusing to report a pass")
        return 2
    now = discover(root, apps)
    reg_path = os.path.join(root, REGISTRY)

    if write:
        with open(reg_path, "w", encoding="utf-8") as fh:
            fh.write("# A plant's app line, as it stood when the registry was written (2026-12-30).\n")
            fh.write("# harness\tline\tapp files (|-separated)\tliteral, with \\n \\t \\\\ escaped\n")
            fh.write("# Generated by tools/check/plants.py --write. Checked by tools/check/plants.py.\n")
            for h, line, where, lit in now:
                fh.write("%s\t%d\t%s\t%s\n" % (h, line, "|".join(where), esc(lit)))
        print("plants: wrote %d entries to %s" % (len(now), REGISTRY))
        return 0

    if not os.path.exists(reg_path):
        print("plants: no registry at " + REGISTRY + " -- run tools/check/plants.py --write")
        return 2
    entries, bad = [], 0
    for raw in open(reg_path, encoding="utf-8"):
        if raw.startswith("#") or not raw.strip():
            continue
        parts = raw.rstrip("\n").split("\t")
        if len(parts) != 4:
            print("PLANT REGISTRY MALFORMED  %s: %r" % (REGISTRY, raw[:120]))
            bad += 1
            continue
        h, line, where, lit = parts[0], int(parts[1]), parts[2].split("|"), unesc(parts[3])
        entries.append((h, line, where, lit))

    # THE SIZE IS ASSERTED, NOT JUST PRINTED (2026-12-30). A registry that loses its entries would otherwise pass by
    # being empty, and this check would report a green that measured nothing.
    if len(entries) < 40:
        print("PLANT REGISTRY SHORT  %s holds %d entries, below the 40 it held on 2026-12-30 -- a plant was dropped, "
              "not fixed" % (REGISTRY, len(entries)))
        bad += 1

    # EVERY FILE THAT HELD THE LINE, NOT ONE OF THEM (2026-12-30). The first cut asked whether ANY recorded file still
    # held the literal, and the very first break-proof showed why that is not enough: a twin line in another file kept
    # the entry green while the file the harness actually replaces had moved. A plant is only safe when the text is
    # where it was, so a file that has lost it is named.
    for h, line, where, lit in entries:
        lost = [p for p in where if p not in apps or lit not in apps[p]]
        if not lost:
            continue
        bad += 1
        print("PLANT STALE  %s:%d%s  expected %s  to still contain: %s%s"
              % (h, line, case(root, h, line), " and ".join(lost), first_line(lit), more(lit)))

    known = {(h, lit) for h, _, _, lit in entries}
    for h, line, where, lit in now:
        if (h, lit) not in known:
            bad += 1
            print("PLANT NOT REGISTERED  %s:%d%s  plants into %s  but is not in %s: %s%s"
                  % (h, line, case(root, h, line), " or ".join(where), REGISTRY, first_line(lit), more(lit)))

    stale = sum(1 for h, line, where, lit in entries if any(p not in apps or lit not in apps[p] for p in where))
    fresh = sum(1 for h, line, where, lit in now if (h, lit) not in known)
    print("plants: %d registered, %d can still attach, %d stale, %d unregistered"
          % (len(entries), len(entries) - stale, stale, fresh))
    if bad:
        print("PLANT VERDICT: FAIL plants=%d stale=%d unregistered=%d" % (len(entries), stale, fresh))
        return 1
    print("PLANT VERDICT: PASS plants=%d stale=0" % len(entries))
    return 0


if __name__ == "__main__":
    sys.exit(main())
