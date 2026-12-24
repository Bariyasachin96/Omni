#!/usr/bin/env bash
# No harness builds in another harness's work directory, and none runs another one without giving it its own.
#
#   tools/check/harness-workdirs.sh
#
# WHY THIS EXISTS (2026-12-24, harness compile run 51610413773). The gate went red on a harness that did not
# build, and the line was the linker, not the compiler:
#
#     tools/verify/oldnew/run.sh: /usr/bin/x86_64-linux-gnu-ld.bfd: cannot find /tmp/ev-verify-oldnew/obj/<hash>.o
#
# Nothing had deleted that object on purpose. tools/verify/readers read its core answers out of
# /tmp/ev-verify-oldnew -- oldnew's work directory -- and, when they were not there, built them by running
# oldnew itself. The gate builds harnesses in parallel, so two oldnew builds shared one directory, and each
# object is made by `rm -f "$obj"; g++ -c -o "$obj"`: one run's rm landed between the other's compile and link.
# A harness owns its own work directory. This checks that, by name, for every run.sh in the tree.
set -uo pipefail
ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)
cd "$ROOT" || exit 2

# A GLOB THAT MATCHES NOTHING MUST NOT PASS (the first draft of this file had the root one level short, globbed
# nothing, printed its ok line and exited 0 - a check that measured nothing, which is the defect this rig exists
# to remove). So the count is asserted before anything is read.
shopt -s nullglob
scripts=(tools/verify/*/run.sh)
[ "${#scripts[@]}" -ge 50 ] || { echo "FAIL found ${#scripts[@]} harness run.sh files under tools/verify - the root is wrong or the tree is not there"; exit 1; }
bad=0
for r in "${scripts[@]}"; do
  self=$(basename "$(dirname "$r")")
  # 1. Every work directory it names must be its own. A comment naming one is not a build in it (this file's own
  #    first draft failed on its own explanation), so comments are skipped here as they are below.
  while IFS= read -r hit; do
    [ -n "$hit" ] || continue
    body=${hit#*:}
    case "$body" in \#*) continue ;; esac
    for name in $(printf '%s\n' "$body" | grep -oE 'ev-verify-[a-z0-9]+' | sed 's/^ev-verify-//' | sort -u); do
      [ "$name" = "$self" ] && continue
      echo "FAIL $r names another harness's work directory: ev-verify-$name"
      bad=1
    done
  done < <(grep -nE 'ev-verify-[a-z0-9]+' "$r")
  # 2. A harness it runs must be given its own EV_WORK on the same line, or it lands in a shared one.
  while IFS= read -r hit; do
    [ -n "$hit" ] || continue
    body=${hit#*:}
    case "$body" in \#*) continue ;; esac
    # Only a line that RUNS it: the others are the "run that harness once first" messages, which name a path and
    # execute nothing. A run is bash/sh/source; a message is echo.
    printf '%s\n' "$body" | grep -qE '(^|[^a-z])(bash|source) ' || continue
    printf '%s\n' "$body" | grep -qE 'EV_[A-Z_]*WORK=' && continue
    echo "FAIL $r runs another harness without its own EV_WORK: ${body# }"
    bad=1
  done < <(grep -nE 'tools/verify/[a-z0-9]+/run\.sh' "$r" | grep -v "tools/verify/$self/run\.sh")
done

if [ "$bad" = 0 ]; then
  echo "harness work directories: every harness owns its own, and gives another one when it runs it"
else
  exit 1
fi
