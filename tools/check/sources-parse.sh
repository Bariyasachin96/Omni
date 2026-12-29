#!/usr/bin/env bash
# EVERY SOURCE THE REPO SHIPS MUST AT LEAST PARSE, WHATEVER LANGUAGE IT IS WRITTEN IN (2026-12-29).
#
# The Kotlin side has had structural checks for months - ktcheck, ktresolve, ktimports, brace - and the XML side
# has xmlcheck. The repo's own tools had nothing: a syntax error in a Python checker or a shell script was found by
# whoever next ran it, which for a check that only runs on a runner means a red seventeen minutes later, naming a
# step rather than a file. This is the cheapest possible check of that gap: does it parse.
#
#   tools/check/sources-parse.sh              every tracked .py compiles, every tracked .sh parses
#   tools/check/sources-parse.sh --selftest   plant one broken file of each kind and require each to be caught
#
# WHAT IT DOES NOT DO, said plainly: it does not run anything, so a script that parses and then does the wrong thing
# is exactly as green here as a correct one. Parsing is the floor, not the check. And its subject is the files git
# would ship - tracked plus untracked-but-not-ignored - so a venv or a cache under tools/.cache, 3,300 Python files
# of other people's code, is not in it.
set -uo pipefail
ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)
cd "$ROOT"

py_fail=0
sh_fail=0

check_python() {  # <file>...
  local out rc
  out=$(python3 - "$@" <<'PY'
import sys
bad = 0
for path in sys.argv[1:]:
    try:
        src = open(path, encoding="utf-8", errors="surrogateescape").read()
    except OSError as e:
        print("  FAIL  %s: %s" % (path, e))
        bad += 1
        continue
    try:
        compile(src, path, "exec")
    except SyntaxError as e:
        print("  FAIL  %s:%s: %s" % (path, e.lineno, e.msg))
        bad += 1
print(bad)
PY
)
  rc=$?
  printf '%s\n' "$out" | sed '$d'
  if [ "$rc" -ne 0 ]; then
    echo "  FAIL  the python compile could not run at all (exit $rc)"
    return 1
  fi
  [ "$(printf '%s\n' "$out" | tail -1)" = 0 ]
}

check_shell() {  # <file>...
  local f bad=0 err
  for f in "$@"; do
    if ! err=$(bash -n "$f" 2>&1); then
      echo "  FAIL  $f: $(printf '%s\n' "$err" | head -2 | tr '\n' ' ')"
      bad=$((bad + 1))
    fi
  done
  [ "$bad" -eq 0 ]
}

SELFTEST_WORK=""
selftest() {
  local work rc=0
  work=$(mktemp -d)
  SELFTEST_WORK=$work
  trap 'rm -rf "${SELFTEST_WORK:-}"' EXIT
  printf 'def f(:\n    pass\n' > "$work/broken.py"
  printf 'def ok():\n    return 1\n' > "$work/fine.py"
  printf 'if [ -z "$x" ]; then echo hi\n' > "$work/broken.sh"
  printf '#!/usr/bin/env bash\nset -e\necho hi\n' > "$work/fine.sh"
  check_python "$work/broken.py" > "$work/out1" 2>&1 && { echo "  FAIL  a Python file with a syntax error was accepted"; rc=1; }
  check_python "$work/fine.py" > "$work/out2" 2>&1 || { echo "  FAIL  a Python file that parses was rejected"; rc=1; }
  check_shell "$work/broken.sh" > "$work/out3" 2>&1 && { echo "  FAIL  a shell script with a syntax error was accepted"; rc=1; }
  check_shell "$work/fine.sh" > "$work/out4" 2>&1 || { echo "  FAIL  a shell script that parses was rejected"; rc=1; }
  [ "$rc" -eq 0 ] && echo "  ok    the selftest: a broken Python file and a broken shell script are both caught, and a clean pair of each passes"
  return $rc
}

if [ "${1:-}" = "--selftest" ]; then
  selftest || exit 1
  exit 0
fi

if ! git rev-parse --git-dir >/dev/null 2>&1; then
  echo "  FAIL  this is not a git checkout, so the tracked file list cannot be read - and a check that cannot run is not a pass"
  exit 1
fi
# TRACKED AND NEW, NEVER IGNORED (2026-12-29). Tracked alone missed the case this check exists for: a file written
# this minute and not yet committed. --others --exclude-standard adds the untracked ones while still keeping
# tools/.cache - 3,300 files of other people's Python - out of the subject.
mapfile -t PY_FILES < <(git ls-files --cached --others --exclude-standard '*.py')
mapfile -t SH_FILES < <(git ls-files --cached --others --exclude-standard '*.sh')
[ "${#PY_FILES[@]}" -gt 0 ] || { echo "  FAIL  no tracked Python files found: the file list is wrong, not the tree"; exit 1; }
[ "${#SH_FILES[@]}" -gt 0 ] || { echo "  FAIL  no tracked shell scripts found: the file list is wrong, not the tree"; exit 1; }

echo "== python: ${#PY_FILES[@]} tracked file(s) must compile"
check_python "${PY_FILES[@]}" || py_fail=1
echo "== shell: ${#SH_FILES[@]} tracked script(s) must parse (bash -n)"
check_shell "${SH_FILES[@]}" || sh_fail=1

if [ "$py_fail" -eq 0 ] && [ "$sh_fail" -eq 0 ]; then
  echo "sources-parse: ${#PY_FILES[@]} Python file(s) compile, ${#SH_FILES[@]} shell script(s) parse"
  exit 0
fi
echo "sources-parse: FAILED - a source the repo ships does not parse (python $py_fail, shell $sh_fail)"
exit 1
