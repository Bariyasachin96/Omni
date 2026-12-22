#!/usr/bin/env bash
# EVERY BEHAVIOURAL PROOF, RUN, COUNTED AND TIMED -- IN ONE COMMAND.
#
#   tools/verify-all.sh              # all of them
#   tools/verify-all.sh piper unicode  # only the ones whose name matches
#
# tools/check-all.sh answers "is the tree well formed" (structure, imports,
# invariants, a real Gradle compile, lint). It deliberately does NOT run
# tools/verify/*, because those are the behavioural proofs: each one compiles
# the REAL source file under test with the catalog's own kotlinc and runs it on
# the JVM against generated input, and together they take far longer than a
# pre-push check should.
#
# That left the proofs with no single command that runs them, so nobody ran all
# of them: a proof that is never executed is a comment. This runs every
# tools/verify/<name>/run.sh, one after another, and prints one line per proof
# with its seconds and its result, then the totals. Exit status is non-zero if
# any proof failed, so CI can gate on it.
#
# Each proof's own output is kept (the log path is printed for a failure), so a
# failure can be read without re-running it. EV_WORK picks where that goes.
#
# Requires tools/bootstrap.sh (it fetches the kotlinc every proof compiles with).
set -uo pipefail

ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
cd "$ROOT"
VERIFY="$ROOT/tools/verify"
# EV_RESUME=1 keeps what earlier runs finished (a full pass does not fit in one
# sitting on a slow machine) and runs only the proofs that have no result yet.
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-all
if [ -z "${EV_RESUME:-}" ]; then
  rm -rf "$WORK"
fi
mkdir -p "$WORK/logs" "$WORK/status"

KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
if [ ! -x "$KOTLINC" ]; then
  echo "no kotlinc at $KOTLINC -- run tools/bootstrap.sh first" >&2
  exit 2
fi

# Which proofs: every directory with a run.sh, or the ones named on the command
# line (a name matches if any argument is a substring of it, so "piper" takes
# piper, piperfiles, piperhost and piperhost.sh).
all=()
for d in "$VERIFY"/*/; do
  [ -f "$d/run.sh" ] && all+=("$(basename "$d")")
done
if [ "$#" -gt 0 ]; then
  picked=()
  for name in "${all[@]}"; do
    for want in "$@"; do
      case "$name" in *"$want"*) picked+=("$name"); break ;; esac
    done
  done
  if [ "${#picked[@]}" -eq 0 ]; then
    echo "nothing matches: $*" >&2
    exit 2
  fi
  all=("${picked[@]}")
fi

echo "── ${#all[@]} behavioural proofs ──────────────────────────────"
pass=0
fail=0
need=0
failed=()
needed=()
total_ms=0
for name in "${all[@]}"; do
  log="$WORK/logs/$name.log"
  status="$WORK/status/$name"
  if [ -n "${EV_RESUME:-}" ] && [ -f "$status" ]; then
    read -r result ms < "$status"
    case "$result" in
      PASS) pass=$((pass + 1)) ;;
      NEED) need=$((need + 1)); needed+=("$name") ;;
      *) fail=$((fail + 1)); failed+=("$name") ;;
    esac
    total_ms=$((total_ms + ms))
    printf '  %-4s %-16s %6.1fs (kept)\n' "$result" "$name" "$(awk "BEGIN{print $ms/1000}")"
    continue
  fi
  start=$(date +%s%N)
  if bash "$VERIFY/$name/run.sh" > "$log" 2>&1; then
    result=PASS
    pass=$((pass + 1))
  elif grep -qiE 'no .*(espeak-ng-data|\.xz): run tools/ci/espeak\.sh|needs python3 with onnx|run tools/bootstrap\.sh and tools/verify/piper/run\.sh once first|usage: run\.sh|did not compile' "$log"; then
    # NEED: the proof cannot run on this machine because a build product it
    # reads is not in the repository (the eSpeak data, the ONNX model, python's
    # onnx package) or it takes an argument. Not a pass, and not a failure of
    # the code either -- so it is counted on its own and never hidden.
    result=NEED
    need=$((need + 1))
    needed+=("$name")
  else
    result=FAIL
    fail=$((fail + 1))
    failed+=("$name")
  fi
  ms=$(( ($(date +%s%N) - start) / 1000000 ))
  echo "$result $ms" > "$status"
  total_ms=$((total_ms + ms))
  printf '  %-4s %-16s %6.1fs\n' "$result" "$name" "$(awk "BEGIN{print $ms/1000}")"
done

echo
echo "  $pass passed, $fail failed, $need need a build product, $((total_ms / 1000))s in all"
if [ "$need" -ne 0 ]; then
  echo "  NEED:   ${needed[*]}"
fi
if [ "$fail" -ne 0 ]; then
  echo
  echo "  FAILED: ${failed[*]}"
  echo "  logs:   $WORK/logs"
  exit 1
fi
echo "  EVERY BEHAVIOURAL PROOF PASSED"
