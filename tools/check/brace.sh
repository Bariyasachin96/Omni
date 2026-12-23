#!/usr/bin/env bash
# BRACES CLOSE IN THE ORDER THEY OPEN (2026-12-23).
#
# WHAT THIS VERIFIES: that in every Kotlin file of the app, every `{` is closed by a
# `}` outside strings, characters, comments and raw strings, in the order they opened.
# WHAT IT DOES NOT VERIFY: anything else. Not a name, not a type, not an import, not a
# build. A green run here is a green brace check and never a green build - the build is
# still the only thing that answers that question.
#
# WHY IT EXISTS. A whole-file edit can leave a brace behind that closes a function
# early, and every harness that lifts a region of that file stays green, because the
# brace sits outside the lifted slice. That happened on 2026-12-23: the keep-alive
# patch deleted an `else` branch and kept the brace that closed it, onSynthesizeText
# ended one block early, the app did not compile at 6438, and four lifted harnesses
# had already said the file was fine. The commit that broke it is the negative case
# this check is tested against:
#   git show 3ccb8cdb:app/src/main/java/com/sachinbaria/easyvoice/EasyVoiceTtsService.kt
#     -> "line 7327 closes a block that was never opened"
# (3ccb8cdb is the commit on this branch that carried the stray brace. The patch that
# brought this check named the author's own hash for the same tree, which does not
# exist here, so it could not be run; this one can, and the line number is what it
# prints on this repository's file.)
#
#   tools/check/brace.sh            the repo's app/ and sender/ (what the gate runs)
#   tools/check/brace.sh DIR        every .kt under DIR (how the negative is run)
set -uo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../.." && pwd)
if [ $# -gt 0 ]; then SCAN=$1; else SCAN="$ROOT"; fi
python3 - "$SCAN" "$([ $# -gt 0 ] && echo one || echo app)" <<'EOF'
import os, sys

scan, mode = sys.argv[1], sys.argv[2]

def check(path):
    """(ok, why): a string-, char- and comment-aware brace scan. Nothing more."""
    s = open(path, encoding="utf-8").read()
    i, n, depth, line, stack = 0, len(s), 0, 1, []
    while i < n:
        c = s[i]
        if c == "\n":
            line += 1; i += 1; continue
        if c == "/" and i + 1 < n and s[i + 1] == "/":
            while i < n and s[i] != "\n": i += 1
            continue
        if c == "/" and i + 1 < n and s[i + 1] == "*":
            i += 2
            while i + 1 < n and not (s[i] == "*" and s[i + 1] == "/"):
                if s[i] == "\n": line += 1
                i += 1
            i += 2
            continue
        if c == '"' and i + 2 < n and s[i + 1] == '"' and s[i + 2] == '"':
            i += 3
            while i + 2 < n and not (s[i] == '"' and s[i + 1] == '"' and s[i + 2] == '"'):
                if s[i] == "\n": line += 1
                i += 1
            i += 3
            continue
        if c == '"':
            i += 1
            while i < n and s[i] != '"':
                if s[i] == "\\": i += 1
                elif s[i] == "\n": line += 1
                i += 1
            i += 1
            continue
        if c == "'":
            i += 1
            while i < n and s[i] != "'":
                if s[i] == "\\": i += 1
                i += 1
            i += 1
            continue
        if c == "{":
            depth += 1; stack.append(line)
        elif c == "}":
            depth -= 1
            if depth < 0:
                return False, "line %d closes a block that was never opened" % line
            stack.pop()
        i += 1
    if depth > 0:
        return False, "%d block(s) never closed; the last opened at line %s" % (
            depth, stack[-1] if stack else "?")
    return True, "balanced"

files = []
roots = [os.path.join(scan, d) for d in ("app", "sender")] if mode == "app" else [scan]
for root in roots:
    for d, _, fs in os.walk(root):
        for f in fs:
            if f.endswith(".kt"):
                files.append(os.path.join(d, f))
bad = 0
for p in sorted(files):
    ok, why = check(p)
    if not ok:
        bad += 1
        print("FAIL  %s: %s" % (p, why))
if bad:
    print("%d of %d Kotlin files do not close their blocks" % (bad, len(files)))
    sys.exit(1)
print("braces: %d Kotlin files close their blocks in order" % len(files))
EOF
