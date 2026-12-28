#!/usr/bin/env bash
# THE NAMED LISTS ARE PROVED BEFORE THE PUSH, BY THE COMPILE THAT PROVES THEM IN CI (2026-12-27).
#
# Every harness that lifts app code names the app files it compiles -- deliberately, because the lift is meant to be a
# MINIMAL subject and not the app. The cost of naming them is that a file the subject starts calling has to be added by
# hand, and nothing says so until harness-compile.yml says "the chunker did not compile" twenty-two minutes later,
# naming the subject rather than the harness's short list. That happened on 2026-12-27: Segmenter.kt started asking
# DecisionSets, speechtext's list did not carry it, and the message that arrived named the wrong thing.
#
# So this runs THE SAME COMPILE, locally, on the harnesses whose lists the change actually touched. Not a static
# analysis: a harness STUBS the app symbols it does not lift (piper stands in for spoken, EasyVoiceTtsService,
# EngineFinder, PiperVoices...), so a reference from a listed file to an unlisted app file is NORMAL and correct about
# sixty times on this tree. The compiler is the only thing that knows the difference between a stub and a hole.
#
#   tools/check/lift-compile.sh                 the app files in the last commit, plus staged, unstaged and untracked
#   tools/check/lift-compile.sh --since REF     the files changed against a base ref, for a pre-push run
#   tools/check/lift-compile.sh --dry-run       which harnesses it would compile, and nothing else
#   tools/check/lift-compile.sh --harness piper compile that harness whether or not its list changed
#   tools/check/lift-compile.sh --allow-skip    record a no-base checkout as a SKIP and say so; without this a
#                                               checkout it cannot compare FAILS, which is what CI needs
#
# WHAT IT COSTS: a named-list harness compiles in about five seconds, so the whole set is a minute or so when nothing
# changed (it compiles nothing), and a handful of harnesses on an ordinary app change. speechtext is the exception --
# it builds the eSpeak NG reference before its EV_COMPILE_ONLY check, so it is slow wherever it appears, and that is a
# property of that harness rather than of this script.
#
# A HARNESS THAT GOES RED HERE IS REPORTED BY NAME WITH THE COMPILER'S OWN LINES, so the fix reads as "add X to
# tools/verify/<name>/run.sh" rather than as a broken subject.
set -uo pipefail

ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)
cd "$ROOT" || exit 2

SINCE=""
DRY=0
ALLOW_SKIP=0
ONLY=()
while [ $# -gt 0 ]; do
  case "$1" in
    --since) SINCE="${2:-}"; shift 2 ;;
    --dry-run) DRY=1; shift ;;
    --harness) ONLY+=("${2:-}"); shift 2 ;;
    --allow-skip) ALLOW_SKIP=1; shift ;;
    *) echo "lift-compile: unknown argument '$1'" >&2; exit 2 ;;
  esac
done

APP_REL=app/src/main/java/com/sachinbaria/easyvoice
APP="$ROOT/$APP_REL"

# NO BASE IS NOT "NOTHING CHANGED" (2026-12-29). With no git history, or a --since that does not resolve, every
# `git diff` below fails quietly (2>/dev/null), the change list comes back empty, and this script reported "no app
# file changed, so no harness's list can be short -- nothing to compile" and exited 0. That is the same shape as a
# skip that exits 0: a green for a run that compared nothing. In CI the checkout has history, so a no-base case
# there is a fault in the job rather than a condition to pass on. --allow-skip is the local escape hatch, and it
# says in the log that it tolerated it. Do not soften this back into a warning: the whole point is that the green
# has to mean the comparison happened.
no_base=""
if [ -n "$SINCE" ]; then
  git rev-parse --verify --quiet "$SINCE^{commit}" >/dev/null || no_base="--since $SINCE is not a commit in this checkout"
else
  git rev-parse --verify --quiet HEAD >/dev/null || no_base="this checkout has no commit to compare against (no git history)"
fi
if [ -n "$no_base" ]; then
  if [ "$ALLOW_SKIP" = 1 ]; then
    echo "lift-compile: NO BASE TO COMPARE, NOT A PASS (tolerated by --allow-skip) -- $no_base"
    exit 0
  fi
  echo "lift-compile: FAILED -- no base to compare: $no_base"
  echo "  Nothing was compared, so nothing is known about any harness's list. In CI the checkout has history;"
  echo "  a no-base case there is a fault in the job. Locally, --allow-skip records it as a skip and says so."
  exit 1
fi

# THE CHANGED APP FILES, as basenames. Untracked files count: a new app file that a listed file starts calling is
# exactly the case this exists for, and `git diff` alone does not see it.
changed=$(
  {
    if [ -n "$SINCE" ]; then
      git diff --name-only "$SINCE"...HEAD 2>/dev/null || git diff --name-only "$SINCE" 2>/dev/null
    else
      git diff --name-only HEAD 2>/dev/null
      git diff --name-only --cached 2>/dev/null
      git ls-files --others --exclude-standard 2>/dev/null
      # THE LAST COMMIT COUNTS TOO. A person who commits and then runs check-all is the ordinary case, and `git diff
      # HEAD` sees nothing at that moment -- the gate would report "no app file changed" about the commit it was
      # written to guard. One commit back is the window that matters: the push that is about to happen.
      git show --name-only --pretty=format: HEAD 2>/dev/null
    fi
  } | grep -E "^$APP_REL/[^/]+\.kt$" | sed 's|.*/||; s|\.kt$||' | sort -u
)

# THE FILES A HARNESS NAMES. Three shapes are in the tree and all three are read: "$APP/Name.kt" anywhere on a line,
# ${APP}/Name.kt, and the for-loop shape (`for f in A B C; do ... "$APP/$f.kt"`) that speechtext uses. A harness that
# copies the whole directory instead (chars, unicode) names no list and is not this check's business -- it compiles
# whatever the app has, so it cannot be short of a file.
named_files() {
  local runsh="$1" names
  names=$(
    { grep -oE '\$\{?APP\}?/[A-Za-z0-9_]+\.kt' "$runsh" | sed 's|.*/||; s|\.kt$||'
      awk '
        /for[ \t]+[A-Za-z_][A-Za-z0-9_]*[ \t]+in[ \t]+/ {
          line=$0
          sub(/.*for[ \t]+[A-Za-z_][A-Za-z0-9_]*[ \t]+in[ \t]+/, "", line)
          sub(/[ \t]*;.*/, "", line)
          n=split(line, a, /[ \t]+/)
          for (i=1;i<=n;i++) if (a[i] ~ /^[A-Za-z0-9_]+$/) print a[i]
        }' "$runsh"
    } | sort -u
  )
  # the for-loop shape only counts when the loop body really builds "$APP/$f.kt", otherwise the names are unrelated
  if ! grep -qE '\$APP/\$[A-Za-z_][A-Za-z0-9_]*\.kt' "$runsh"; then
    names=$(grep -oE '\$\{?APP\}?/[A-Za-z0-9_]+\.kt' "$runsh" | sed 's|.*/||; s|\.kt$||' | sort -u)
  fi
  printf '%s\n' "$names" | grep -v '^$' || true
}

pick=()
for runsh in tools/verify/*/run.sh; do
  h=$(basename "$(dirname "$runsh")")
  if [ ${#ONLY[@]} -gt 0 ]; then
    for o in "${ONLY[@]}"; do [ "$o" = "$h" ] && pick+=("$h"); done
    continue
  fi
  [ -n "$changed" ] || continue
  names=$(named_files "$runsh")
  [ -n "$names" ] || continue
  hit=""
  for n in $names; do
    printf '%s\n' "$changed" | grep -qx "$n" && { hit="$n"; break; }
  done
  [ -n "$hit" ] && pick+=("$h")
done

if [ ${#pick[@]} -eq 0 ]; then
  if [ -z "$changed" ]; then
    echo "lift-compile: no app file changed, so no harness's list can be short -- nothing to compile"
  else
    echo "lift-compile: $(printf '%s\n' "$changed" | wc -l | tr -d ' ') app file(s) changed and no harness that names app files lifts one of them"
  fi
  exit 0
fi

echo "lift-compile: $(printf '%s\n' "${pick[@]}" | wc -l | tr -d ' ') harness(es) lift a changed app file: ${pick[*]}"
[ "$DRY" = 1 ] && exit 0

red=0
for h in "${pick[@]}"; do
  runsh="tools/verify/$h/run.sh"
  start=$(date +%s)
  out=$(EV_COMPILE_ONLY=1 timeout "${EV_LIFT_TIMEOUT:-900}" bash "$runsh" 2>&1)
  rc=$?
  took=$(( $(date +%s) - start ))
  if [ "$rc" -eq 0 ]; then
    echo "lift-compile: $h compiled (${took}s)"
  else
    red=$((red + 1))
    echo "lift-compile: $h DID NOT COMPILE (${took}s) -- its list in $runsh is short of a file the subject now uses, or the subject is broken:"
    lines=$(printf '%s\n' "$out" | grep -E 'error:|unresolved reference|not compile|cannot' | head -8)
    if [ -n "$lines" ]; then
      printf '%s\n' "$lines" | sed 's/^/    /'
    else
      printf '%s\n' "$out" | tail -5 | sed 's/^/    /'
    fi
  fi
done

if [ "$red" -gt 0 ]; then
  echo "lift-compile: $red harness(es) red -- add the file the compiler names to that harness's list, in the same commit"
  exit 1
fi
echo "lift-compile: all $(printf '%s\n' "${pick[@]}" | wc -l | tr -d ' ') compiled"
