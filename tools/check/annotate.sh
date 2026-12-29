#!/usr/bin/env bash
# A CHECK THAT FAILS MUST SAY SO WHERE IT CAN BE READ (2026-12-29).
#
# GitHub turns only ::error::, ::warning:: and ::notice:: into annotations. Every other line a step prints goes to the
# log, and a log needs a token nobody here has - so a check that exits 1 leaves the run page saying "Process completed
# with exit code 1" and nothing else. That is what cost an hour today: minsdk-api went red and its reason took a
# conversation to recover, and the same is true of thirteen other shell checks and every Python one.
#
#   tools/check/annotate.sh <name> <command...>
#
# Runs the command, prints its output exactly as it came - the log is unchanged - and when the command exits non-zero
# emits ONE ::error:: naming <name> and the last line it printed. A command that fails having printed nothing gets an
# annotation that says exactly that, because a silent failure is its own finding. The exit status is the command's.
#
# WHAT IT DOES NOT DO: it does not judge, retry or reformat anything, and it cannot make a check that passes say
# anything - a green step gains no annotation from this. It is a megaphone, not a check, and it has its own selftest
# so the megaphone is known to work in all three cases.
set -uo pipefail

run_annotated() {  # <name> <command...>
  local name=$1; shift
  local out rc last
  out=$("$@" 2>&1); rc=$?
  printf '%s\n' "$out"
  [ "$rc" -eq 0 ] && return 0
  last=$(printf '%s\n' "$out" | grep -v '^[[:space:]]*$' | tail -1 | tr -d '\r' | sed 's/^[[:space:]]*//')
  if [ -z "$last" ]; then
    echo "::error::$name failed (exit $rc) and printed nothing: that is the defect this wrapper exists for"
  else
    echo "::error::$name failed (exit $rc): $last"
  fi
  return "$rc"
}

selftest() {
  local rc=0 out
  # 1. a command that succeeds must gain no annotation at all.
  out=$(bash "$0" clean bash -c 'echo fine; exit 0') || true
  case $out in *::error::*) echo "  FAIL  a successful command was annotated"; rc=1 ;; esac
  # 2. a command that fails with a line must be annotated with THAT line, once.
  out=$(bash "$0" broken bash -c 'echo the reason it broke; exit 3') || true
  case $out in *"::error::broken failed (exit 3): the reason it broke"*) ;; *) echo "  FAIL  a failing command's own line did not reach the annotation: $out"; rc=1 ;; esac
  [ "$(printf '%s\n' "$out" | grep -c '::error::')" -eq 1 ] || { echo "  FAIL  more than one annotation for one failure"; rc=1; }
  # 3. a command that fails having printed nothing must still be annotated, and say so.
  out=$(bash "$0" silent bash -c 'exit 4') || true
  case $out in *"::error::silent failed (exit 4) and printed nothing"*) ;; *) echo "  FAIL  a silent failure produced no annotation: $out"; rc=1 ;; esac
  # 4. the exit status must be the command's own, not the wrapper's.
  bash "$0" status bash -c 'exit 7' >/dev/null 2>&1; [ $? -eq 7 ] || { echo "  FAIL  the exit status was not the command's own"; rc=1; }
  [ "$rc" -eq 0 ] && echo "  ok    the selftest: success is silent, a failure is annotated with its own line once, a silent failure is annotated as such, and the exit status is the command's"
  return $rc
}

if [ "${1:-}" = "--selftest" ]; then
  selftest || exit 1
  exit 0
fi
[ $# -ge 2 ] || { echo "usage: annotate.sh <name> <command...>" >&2; exit 2; }
run_annotated "$@"
