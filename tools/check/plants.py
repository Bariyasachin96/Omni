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

SCOPE. Python harness sources, the python heredocs inside shell harnesses, and the `sed -i 's|A|B|'` plants that
eleven harnesses write instead (2026-12-30, the same day the sed half was found missing: endsynth's two controls are
sed, and so are piper's, sender's, streamsched's, piperfiles', scanyield's, scanmemory's, keybytes', registernatives',
unicode2's, icuwords' and chars'). A literal shorter than 25 characters is structural (a rename, a `private ` strip),
not a plant, and is not registered. Plants written in .kt harness sources are not scanned here.

A SED PLANT IS A REGEX, NOT A LINE, so the check reads the longest literal run inside the search side - the anchors,
capture groups and `.*` are dropped - and watches that. A sed whose literal run is nowhere in the tree is not
registered and is COUNTED OUT LOUD in the output instead, because a plant that plants into the harness's own lifted
copy cannot be watched this way and must not look watched.
"""
import ast
import os
import re
import sys

MIN = 25
# THE SIZE IS ASSERTED, NOT JUST PRINTED (2026-12-30). The count the registry held the day it was written; a registry
# that loses entries would otherwise pass by being empty. Raise it when --write adds plants; never lower it to go green.
MIN_ENTRIES = 151
REGISTRY = "tools/check/plants.txt"
# THE TREE A PLANT PLANTS INTO IS NOT ONLY app/ (2026-12-30): keybytes lifts sender/.../KeyBytes.kt and sender lifts
# sender/.../FcmSender.kt, so a check that read only app/src/main would have called their plants unwatchable when the
# line is simply in another source root.
APP = "app/src/main"
SOURCE_ROOTS = ("app/src/main", "sender/src/main", "testttsengine/src/main")
SKIP = ("__pycache__", "/cache/", ".git")


def app_texts(root):
    out = {}
    for rel in SOURCE_ROOTS:
        for base, dirs, files in os.walk(os.path.join(root, rel)):
            dirs[:] = [d for d in dirs if d not in ("__pycache__", "cld2_src")]
            for f in files:
                if f.endswith((".kt", ".cpp", ".c", ".h", ".hpp", ".java")):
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
    """Every (line, kind, literal) that is a plant's search side: a replace, an `in` assert, or a sed s|A|B|."""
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
                found.append((node.lineno, "py", lit))
    if path.endswith(".sh"):
        for line, n in sed_plants(path):
            found.append((line, "sed", n))
    return found


SEDCMD = re.compile(r"\bsed\s+(?:-E\s+)?-i\b")


def sed_commands(text):
    """(line, whole command) for each `sed -i`, with backslash continuations joined."""
    out = []
    for m in SEDCMD.finditer(text):
        i = m.end()
        while i < len(text):
            j = text.find("\n", i)
            if j < 0:
                j = len(text)
            if text[i:j].rstrip().endswith("\\"):
                i = j + 1
                continue
            out.append((text[:m.start()].count("\n") + 1, text[m.start():j]))
            break
    return out


def sed_search_sides(cmd):
    """The search side of every quoted s<delim>A<delim>B<delim> in one sed command."""
    out = []
    for m in re.finditer(r"""(['\"])s(.)""", cmd):
        d = m.group(2)
        if d.isalnum() or d in "\\ \t\n":
            continue
        i, buf = m.end(), []
        while i < len(cmd):
            c = cmd[i]
            if c == "\\" and i + 1 < len(cmd):
                buf.append(cmd[i:i + 2])
                i += 2
                continue
            if c == d:
                break
            buf.append(c)
            i += 1
        if i < len(cmd):
            out.append("".join(buf))
    return out


def sed_needle(expr):
    """The longest literal run in a sed search side: anchors, capture groups and regex constructs dropped."""
    t = re.sub(r"\\\( *\\\)", "", expr)          # a leading-whitespace group carries nothing
    t = re.sub(r"\\\(|\\\)", "", t)             # other groups: their contents stay
    t = re.sub(r"\\[0-9]", "", t)
    t = re.sub(r"^\^", "", t)
    t = re.sub(r"\$$", "", t)
    t = re.sub(r"\[[^\]]*\]", "\x00", t)
    t = re.sub(r"\.\*|\.\+|\\\+|\\\?|\\\{[^}]*\\\}", "\x00", t)
    t = re.sub(r"\\(.)", r"\1", t)
    parts = [x.strip() for x in re.split(r"\x00|\*|\?|\+", t)]
    return max(parts, key=len) if parts else ""


def sed_plants(path):
    text = open(path, encoding="utf-8", errors="ignore").read()
    out = []
    for line, cmd in sed_commands(text):
        for expr in sed_search_sides(cmd):
            n = sed_needle(expr)
            if len(n) >= MIN:
                out.append((line, n))
    return out


def harness_files(root):
    out = []
    for base, dirs, files in os.walk(os.path.join(root, "tools/verify")):
        dirs[:] = [d for d in dirs if d not in ("__pycache__", "cache", "cld2_src")]
        for f in files:
            if f.endswith((".py", ".sh")):
                out.append(os.path.relpath(os.path.join(base, f), root))
    return sorted(out)


def sed_unwatched(root, apps, registered):
    """Sed plants whose search side is nowhere in the tree: they plant into a lifted copy or a stand-in, so this check
    cannot watch them and must not let them look watched. A registered plant is never listed here - when its line
    moves it is a PLANT STALE, and printing it twice would read as two different faults."""
    out = []
    for h in harness_files(root):
        if not h.endswith(".sh"):
            continue
        for line, n in sed_plants(os.path.join(root, h)):
            if n in registered:
                continue
            if not any(n in t for t in apps.values()):
                out.append((h, line, n))
    return out


def discover(root, apps):
    """[(harness, line, [app files containing it], literal)] for plants that can attach today."""
    out = []
    for h in harness_files(root):
        for line, kind, lit in plants_in(os.path.join(root, h)):
            where = sorted(p for p, t in apps.items() if lit in t)
            if where:
                out.append((h, line, kind, where, lit))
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
    """Copy the tree's sources somewhere harmless, break one py plant and one sed plant, require both named."""
    import shutil
    import subprocess
    import tempfile

    tmp = tempfile.mkdtemp(prefix="plants-selftest-")
    try:
        for rel in SOURCE_ROOTS:
            for base, dirs, files in os.walk(os.path.join(root, rel)):
                dirs[:] = [d for d in dirs if d not in ("__pycache__", "cld2_src")]
                for f in files:
                    if f.endswith((".kt", ".cpp", ".c", ".h", ".hpp", ".java")):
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
        reg = [r for r in reg if len(r) == 5]

        def run():
            r = subprocess.run([sys.executable, os.path.join(root, "tools/check/plants.py"), "--root", tmp],
                               capture_output=True, text=True)
            return r.returncode, r.stdout + r.stderr

        # ONE PLANT OF EACH KIND WHOSE LINE IS HELD ONCE, so a twin cannot mask the break. Both halves matter: the sed
        # half was the one missing from the first cut of this check, so a selftest that only broke a python plant
        # would have called it green while eleven harnesses' sed plants went unwatched.
        victims = []
        for kind in ("py", "sed"):
            for h, line, k, where, lit in reg:
                if k != kind:
                    continue
                lit = unesc(lit)
                hit = None
                for p in where.split("|"):
                    full = os.path.join(tmp, p)
                    if os.path.exists(full) and open(full, encoding="utf-8", errors="ignore").read().count(lit) == 1:
                        hit = p
                        break
                if hit:
                    victims.append((h, int(line), kind, hit, lit))
                    break
        if len(victims) != 2:
            print("PLANT SELFTEST: FAIL could not break one plant of each kind in the copy -- the selftest measured nothing")
            return 1
        for h, line, kind, p, lit in victims:
            full = os.path.join(tmp, p)
            text = open(full, encoding="utf-8", errors="ignore").read()
            moved = lit.replace("(", "( ", 1) if "(" in lit else "    " + lit
            open(full, "w", encoding="utf-8").write(text.replace(lit, moved, 1))

        rc, out = run()
        if rc == 0:
            print("PLANT SELFTEST: FAIL two moved app lines did not go red")
            print(out[-1200:])
            return 1
        for h, line, kind, p, lit in victims:
            if "%s:%d" % (h, line) not in out or "PLANT STALE" not in out:
                print("PLANT SELFTEST: FAIL the %s plant at %s:%d was not named" % (kind, h, line))
                print(out[-1200:])
                return 1
            print("PLANT SELFTEST: a moved %s line is red and named -- %s:%d" % (kind, h, line))

        # A PLANT THAT IS NOT IN THE REGISTRY, appended to a python harness the registry already knows. The literal has
        # to be one that is still in the copy and one this harness does not already carry, or discovery sees no new
        # pair and this half would be measuring nothing.
        known = {(r[0], r[2], unesc(r[4])) for r in reg}
        # A .py HARNESS, NOT A .sh: an append to the end of a shell file lands outside its heredoc, where the parser
        # does not look - the first cut of this half did exactly that and reported the selftest broken.
        py = next((r[0] for r in reg if r[0].endswith(".py")), None)
        other = next((unesc(r[4]) for r in reg
                      if r[0] != py and (py, "py", unesc(r[4])) not in known
                      and all(os.path.exists(os.path.join(tmp, q)) and unesc(r[4]) in
                              open(os.path.join(tmp, q), encoding="utf-8", errors="ignore").read()
                              for q in r[3].split("|"))), None)
        if not py or not other:
            print("PLANT SELFTEST: FAIL no python harness and free literal to plant into -- the selftest measured nothing")
            return 1
        with open(os.path.join(tmp, py), "a", encoding="utf-8") as fh:
            fh.write("\n# plants selftest: a plant that nobody registered\n_selftest_plant = 1\n"
                     "_selftest_plant = %r.replace(%r, '')\n" % (other, other))
        rc, out = run()
        if rc == 0 or "PLANT NOT REGISTERED" not in out:
            print("PLANT SELFTEST: FAIL an unregistered plant did not go red by name")
            print(out[-1200:])
            return 1
        print("PLANT SELFTEST: an unregistered plant is red and named")
        print("PLANT SELFTEST: PASS both red paths fire, for both kinds of plant, in the tree this job runs in")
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
        print("plants: no sources under " + ", ".join(SOURCE_ROOTS) + " -- refusing to report a pass")
        return 2
    now = discover(root, apps)
    reg_path = os.path.join(root, REGISTRY)

    if write:
        with open(reg_path, "w", encoding="utf-8") as fh:
            fh.write("# A plant's app line, as it stood when the registry was written (2026-12-30).\n")
            fh.write("# harness\tline\tkind (py|sed)\tapp files (|-separated)\tliteral, with \\n \\t \\\\ escaped\n")
            fh.write("# Generated by tools/check/plants.py --write. Checked by tools/check/plants.py.\n")
            for h, line, kind, where, lit in now:
                fh.write("%s\t%d\t%s\t%s\t%s\n" % (h, line, kind, "|".join(where), esc(lit)))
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
        if len(parts) != 5:
            print("PLANT REGISTRY MALFORMED  %s: %r" % (REGISTRY, raw[:120]))
            bad += 1
            continue
        h, line, kind, where, lit = parts[0], int(parts[1]), parts[2], parts[3].split("|"), unesc(parts[4])
        entries.append((h, line, kind, where, lit))

    # THE SIZE IS ASSERTED, NOT JUST PRINTED (2026-12-30). A registry that loses its entries would otherwise pass by
    # being empty, and this check would report a green that measured nothing.
    if len(entries) < MIN_ENTRIES:
        print("PLANT REGISTRY SHORT  %s holds %d entries, below the %d it held on 2026-12-30 -- a plant was dropped, "
              "not fixed" % (REGISTRY, len(entries), MIN_ENTRIES))
        bad += 1

    # EVERY FILE THAT HELD THE LINE, NOT ONE OF THEM (2026-12-30). The first cut asked whether ANY recorded file still
    # held the literal, and the very first break-proof showed why that is not enough: a twin line in another file kept
    # the entry green while the file the harness actually replaces had moved. A plant is only safe when the text is
    # where it was, so a file that has lost it is named.
    for h, line, kind, where, lit in entries:
        lost = [p for p in where if p not in apps or lit not in apps[p]]
        if not lost:
            continue
        bad += 1
        print("PLANT STALE  %s:%d%s  (%s plant) expected %s  to still contain: %s%s"
              % (h, line, case(root, h, line), kind, " and ".join(lost), first_line(lit), more(lit)))

    known = {(h, kind, lit) for h, _, kind, _, lit in entries}
    for h, line, kind, where, lit in now:
        if (h, kind, lit) not in known:
            bad += 1
            print("PLANT NOT REGISTERED  %s:%d%s  (%s plant) plants into %s  but is not in %s: %s%s"
                  % (h, line, case(root, h, line), kind, " or ".join(where), REGISTRY, first_line(lit), more(lit)))

    stale = sum(1 for h, line, kind, where, lit in entries if any(p not in apps or lit not in apps[p] for p in where))
    fresh = sum(1 for h, line, kind, where, lit in now if (h, kind, lit) not in known)
    unwatched = sed_unwatched(root, apps, {lit for _, _, _, _, lit in entries})
    for h, line, n in unwatched:
        print("SED PLANT NOT WATCHED  %s:%d  its search side is not in the tree (it plants into a lifted copy or a "
              "stand-in): %s" % (h, line, first_line(n)))
    print("plants: %d registered, %d can still attach, %d stale, %d unregistered, %d sed plant(s) outside this check"
          % (len(entries), len(entries) - stale, stale, fresh, len(unwatched)))
    if bad:
        print("PLANT VERDICT: FAIL plants=%d stale=%d unregistered=%d outside=%d"
              % (len(entries), stale, fresh, len(unwatched)))
        return 1
    print("PLANT VERDICT: PASS plants=%d stale=0 outside=%d" % (len(entries), len(unwatched)))
    return 0


if __name__ == "__main__":
    sys.exit(main())
