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
# annotation that says exactly that, because a silent failure is its own finding. A command that has ALREADY emitted an
# ::error:: of its own is left alone: one failure, one annotation, and the one that names the verdict wins. The exit
# status is the command's.
#
# AND IT SAYS WHEN IT STARTED. Capturing the output to annotate it means the step prints nothing until the command
# finishes, and a twelve-minute check then reads as a hung one - which is what happened to minsdk-api tonight. So the
# run is bracketed in a log group with one line saying it began. The trade is stated: this wrapper buys a readable
# verdict with live progress, and the group is what makes that trade visible rather than confusing.
#
# WHAT IT DOES NOT DO: it does not judge, retry or reformat anything, and it cannot make a check that passes say
# anything - a green step gains no annotation from this. It is a megaphone, not a check, and it has its own selftest
# so the megaphone is known to work in all three cases.
set -uo pipefail

run_annotated() {  # <name> <command...>
  local name=$1; shift
  local out rc last
  # A WRAPPED CHECK MUST LOOK ALIVE WHILE IT RUNS (2026-12-29). Capturing the output to annotate it made the step
  # silent for its whole life: harness compile's minsdk step showed three lines and no output for twelve minutes and a
  # reader concluded it had hung. It had not. So the run is bracketed in a log group with one line saying it started -
  # and that line says what the silence means, because the next person will read the same silence.
  echo "::group::$name"
  echo "$name: running - its output is printed when it finishes, so silence here is a check that started, not a hang"
  out=$("$@" 2>&1); rc=$?
  printf '%s\n' "$out"
  echo "::endgroup::"
  [ "$rc" -eq 0 ] && return 0
  # A WRAPPER MUST NOT SPEAK OVER THE CHECK IT WRAPS (2026-12-29). This was written to make a silent failure speak;
  # by 0129 the checks had learned to speak for themselves, and run 52534012168 shows the result: two annotations for
  # one failure, the check's own ("EasyVoiceTtsService.kt:509:R matches no hit in this tree...") and this one repeating
  # it inside "minsdk-api failed (exit 1): ::error::...". One failure, one annotation, and the one that names the
  # verdict wins.
  if printf '%s\n' "$out" | grep -q '^::error::'; then
    return "$rc"
  fi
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
  # 5. a command that already emitted its own ::error:: must not get a second one, and its own must survive.
  out=$(bash "$0" speaks bash -c 'echo "::error::speaks: the actual verdict"; echo a trailing explanation line; exit 5') || true
  [ "$(printf '%s\n' "$out" | grep -c '::error::')" -eq 1 ] || { echo "  FAIL  a check that annotated itself got a second annotation: $out"; rc=1; }
  case $out in *"::error::speaks: the actual verdict"*) ;; *) echo "  FAIL  the check's own annotation did not survive: $out"; rc=1 ;; esac
  case $out in *"::error::speaks failed (exit 5)"*) echo "  FAIL  the wrapper spoke over the check"; rc=1 ;; esac
  # 5. the wrapper says it started, so a long check is not read as a hang.
  out=$(bash "$0" started bash -c 'echo done; exit 0') || true
  case $out in *"started: running"*) ;; *) echo "  FAIL  the wrapper did not say it had started: $out"; rc=1 ;; esac
  case $out in *"::group::started"*) ;; *) echo "  FAIL  the run was not bracketed in a log group: $out"; rc=1 ;; esac
  case $out in *"::endgroup::"*) ;; *) echo "  FAIL  the log group was never closed: $out"; rc=1 ;; esac
  # 4. the exit status must be the command's own, not the wrapper's.
  bash "$0" status bash -c 'exit 7' >/dev/null 2>&1; [ $? -eq 7 ] || { echo "  FAIL  the exit status was not the command's own"; rc=1; }
  [ "$rc" -eq 0 ] && echo "  ok    the selftest: success is silent, a failure is annotated with its own line once, a silent failure is annotated as such, a check that annotates itself is not annotated again, the run is announced and grouped, and the exit status is the command's"
  return $rc
}

if [ "${1:-}" = "--selftest" ]; then
  selftest || exit 1
  exit 0
fi
[ $# -ge 2 ] || { echo "usage: annotate.sh <name> <command...>" >&2; exit 2; }
run_annotated "$@"
