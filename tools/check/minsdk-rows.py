#!/usr/bin/env python3
"""Match minsdk-api's hits against rows keyed by FILE and SYMBOL, never by line.

WHY THE LINE HAD TO GO (2026-12-29). A row used to read `EasyVoiceTtsService.kt:2903:S`. It was written at
2820, renumbered to 2903 when a commit inserted 91 lines above it, and stale again within the hour when the
app changed underneath it. Three times in one day a line number in a text file went out from under this check,
and each time the red was about the row rather than about the code. A line number is a fact a commit can
invalidate without anyone noticing; a symbol is not.

WHAT A ROW IS NOW

    File.kt:Symbol   # guard: <text that must appear on the hit line or one line either side>
    File.kt:Symbol   # const: <why this symbol needs no guard at run time>

The guard text is the guard itself, not a description of it: `SDK_INT < TIRAMISU`, `SDK_INT < S`. It is
checked at the hit, so a row still records that someone read the code and still refuses to cover a new,
unguarded use of the same symbol elsewhere in the same file. `const:` is for `static final` values the
compiler inlines - there is no field lookup at run time - and the reason says which value and why.

WHAT IT REPORTS
  NOT ALLOWLISTED  a hit no row covers (no row for the symbol, or the row's guard text is not at the hit)
  STALE            a row whose file+symbol no longer appears in the hits at all
  GONE             a row whose guard text appears nowhere in the file any more
Any of them is a failure: a row is the record that a person looked, and a record that no longer describes
this tree is worse than no record.

  minsdk-rows.py <source-dir> <hits-file> <allowlist>
  minsdk-rows.py --selftest
"""
import os
import re
import sys

ROW = re.compile(r"^\s*([A-Za-z0-9_]+\.[a-z]+):([A-Za-z0-9_]+)\s*(?:#\s*(.*))?$")


def rows_from(path):
    out = []
    for n, line in enumerate(open(path, encoding="utf-8", errors="replace"), 1):
        if line.lstrip().startswith("#") or not line.strip():
            continue
        m = ROW.match(line.rstrip("\n"))
        if not m:
            continue
        f, sym, comment = m.group(1), m.group(2), (m.group(3) or "")
        kind, text = None, ""
        g = re.search(r"\bguard:\s*(.+?)(?:\s*\|\s*|$)", comment)
        c = re.search(r"\bconst:\s*(.+?)(?:\s*\|\s*|$)", comment)
        if g:
            kind, text = "guard", g.group(1).strip()
        elif c:
            kind, text = "const", c.group(1).strip()
        out.append({"line": n, "file": f, "symbol": sym, "kind": kind, "text": text, "raw": line.strip()})
    return out


def hits_from(path):
    out = []
    for line in open(path, encoding="utf-8", errors="replace"):
        line = line.strip()
        if not line:
            continue
        f, ln, sym = line.rsplit(":", 2)
        out.append({"file": f, "line": int(ln), "symbol": sym})
    return out


def source_lines(src, name):
    p = os.path.join(src, name)
    if not os.path.isfile(p):
        return None
    return open(p, encoding="utf-8", errors="replace").read().splitlines()


def covers(row, hit, src):
    if row["kind"] is None:
        return False
    if row["kind"] == "const":
        return True
    lines = source_lines(src, hit["file"])
    if lines is None:
        return False
    # ON THE HIT LINE, NOT NEAR IT. A two-line window let a guard on the line above cover an unguarded use of the same
    # symbol on the next line, which the selftest caught: `if (SDK_INT < TIRAMISU) g()` followed by `h(TIRAMISU)` read
    # as one guarded hit. If the guard is genuinely on the line above, the row names the text that IS on the hit line
    # (the call that needs the guard), and the reason says where the guard sits.
    if hit["line"] - 1 >= len(lines):
        return False
    return row["text"] in lines[hit["line"] - 1]


def judge(src, hits_path, allow_path):
    hits = hits_from(hits_path)
    rows = rows_from(allow_path)
    problems = []
    for h in hits:
        ok = [r for r in rows if r["file"] == h["file"] and r["symbol"] == h["symbol"]]
        if not ok:
            problems.append("NOT ALLOWLISTED  %s:%d:%s" % (h["file"], h["line"], h["symbol"]))
            continue
        if not any(covers(r, h, src) for r in ok):
            row = ok[0]
            why = ("its guard text %r is not on that line or one either side" % row["text"]
                   if row["kind"] == "guard" else "the row names no guard and no const reason")
            problems.append("NOT ALLOWLISTED  %s:%d:%s -- the row %s: %s" %
                            (h["file"], h["line"], h["symbol"], row["kind"] or "is unreadable", why))
    hit_pairs = {(h["file"], h["symbol"]) for h in hits}
    for r in rows:
        if (r["file"], r["symbol"]) not in hit_pairs:
            problems.append("STALE            %s:%s matches no hit in this tree -- renumber it to the symbol's "
                            "current guard, or delete it if the code is gone" % (r["file"], r["symbol"]))
            continue
        if r["kind"] == "guard":
            lines = source_lines(src, r["file"]) or []
            if r["text"] and not any(r["text"] in l for l in lines):
                problems.append("GONE             %s:%s -- its guard text %r is nowhere in the file"
                                % (r["file"], r["symbol"], r["text"]))
    return problems, len(hits), len(rows)


def selftest():
    import tempfile
    rc = 0
    with tempfile.TemporaryDirectory() as tmp:
        src = os.path.join(tmp, "src"); os.makedirs(src)
        srcfile = os.path.join(src, "A.kt")
        hits = os.path.join(tmp, "hits.txt")
        allow = os.path.join(tmp, "allow.txt")

        def case(name, source, hitlines, rowlines, expect):
            open(srcfile, "w").write(source)
            open(hits, "w").write(hitlines)
            open(allow, "w").write(rowlines)
            problems, _, _ = judge(src, hits, allow)
            kinds = [p.split()[0] for p in problems]
            if kinds != expect:
                print("  FAIL  %s: expected %s, got %s" % (name, expect, problems))
                return 1
            return 0

        body = "fun f() {\n    if (Build.VERSION.SDK_INT < TIRAMISU) g()\n}\n"
        rc |= case("a guarded hit with its guard text is allowed",
                   body, "A.kt:2:TIRAMISU\n", "A.kt:TIRAMISU  # guard: SDK_INT < TIRAMISU\n", [])
        rc |= case("a hit with no row is caught",
                   body, "A.kt:2:TIRAMISU\n", "", ["NOT"])
        rc |= case("a row whose guard text is not at the hit is caught",
                   body, "A.kt:2:TIRAMISU\n", "A.kt:TIRAMISU  # guard: SDK_INT >= TIRAMISU\n", ["NOT", "GONE"])
        rc |= case("a const row covers a hit with no guard",
                   body, "A.kt:2:TIRAMISU\n", "A.kt:TIRAMISU  # const: static final int (33), inlined\n", [])
        rc |= case("a row matching no hit is stale",
                   body, "A.kt:2:TIRAMISU\n", "A.kt:TIRAMISU  # guard: SDK_INT < TIRAMISU\nA.kt:S  # const: x\n", ["STALE"])
        rc |= case("a row whose guard text is gone from the file is caught",
                   body, "A.kt:2:TIRAMISU\n", "A.kt:TIRAMISU  # guard: SDK_INT < NOTHING_LIKE_IT\n", ["NOT", "GONE"])
        rc |= case("two hits of one symbol, one guarded and one not, are judged separately",
                   "fun f() {\n    if (Build.VERSION.SDK_INT < TIRAMISU) g()\n    h(TIRAMISU)\n}\n",
                   "A.kt:2:TIRAMISU\nA.kt:3:TIRAMISU\n", "A.kt:TIRAMISU  # guard: SDK_INT < TIRAMISU\n", ["NOT"])
    if rc == 0:
        print("  ok    the selftest: a guarded hit passes, an uncovered hit, a wrong guard text, a stale row, a "
              "vanished guard and a second unguarded use of the same symbol are each caught, and a const row needs "
              "no guard")
    return rc


def main():
    if "--selftest" in sys.argv:
        sys.exit(selftest())
    if len(sys.argv) != 4:
        print("usage: minsdk-rows.py <source-dir> <hits-file> <allowlist>", file=sys.stderr)
        sys.exit(2)
    problems, nhits, nrows = judge(sys.argv[1], sys.argv[2], sys.argv[3])
    if problems:
        for p in problems:
            print("  " + p)
        print("minsdk-rows: %d hit(s) against %d row(s) -- %d problem(s)" % (nhits, nrows, len(problems)))
        sys.exit(1)
    print("minsdk-rows: %d hit(s) against %d row(s), every one covered by a row that names its guard"
          % (nhits, nrows))


if __name__ == "__main__":
    main()
