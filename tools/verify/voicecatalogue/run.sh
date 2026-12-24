#!/usr/bin/env bash
# THE APP'S VOICE CATALOGUE, AGAINST THE REPOSITORY IT POINTS AT (2026-12-23).
# The catalogue is one asset shipped in the APK and every entry in it is a
# download for every user who picks that voice: an entry pointing at a file that
# is not there, or one whose size or hash is not the file's, is a broken download
# on a phone with no way to see why.
#
#   check.py   every entry against huggingface.co/sachinbaria/easyvoice -- the
#              files' own sizes and sha256 -- and nine deliberate faults that
#              must all be caught.
#   parse.sh   the app's own parser (lifted out of PiperVoices.kt and compiled)
#              reading the asset: 193 entries, 185 offered, each downloadable and
#              previewable, and four broken catalogues it must refuse.
#
# make.py beside them is what WRITES the asset from fp16-manifest.json; this
# script does not regenerate it (that needs 193 configs and rhasspy's catalogue
# for the voices' names, and a name is not what breaks a download). Run
#   python3 tools/verify/voicecatalogue/make.py --check
# when the catalogue itself changes.
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)

# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh). The
# python side is compiled here; the Kotlin side is parse.sh's own build.
if [ "${EV_COMPILE_ONLY:-0}" = 1 ]; then
  PYTHONPYCACHEPREFIX=${TMPDIR:-/tmp}/ev-verify-voicecatalogue-cache \
    python3 -m py_compile "$HERE/check.py" "$HERE/make.py" "$HERE/break.py"
  EV_COMPILE_ONLY=1 bash "$HERE/parse.sh"
  exit 0
fi

# The hub's client: the harness's own dependency, installed if it is missing
# (piperfiles fetches its jar the same way).
python3 -c 'import huggingface_hub' 2>/dev/null ||
  python3 -m pip install --quiet -r "$HERE/requirements.txt"

# A RED THAT SAYS NOTHING IS THE SAME DEFECT AS A CHECK THAT MEASURES NOTHING (2026-12-24). The run on 2d62266
# failed on a Kotlin compile error and the only thing a person saw was "Process completed with exit code 1": the
# reason was in the log, and the job log needs a token to read. So both steps below are captured, printed in full,
# and on failure one ::error:: line carries the line that says why - the first line that names a cause, and when
# none does, the last non-blank line, which is where a compiler or a traceback puts it.
run_step() {  # <name> <command...>
  local name=$1; shift
  local out
  if out=$("$@" 2>&1); then printf '%s\n' "$out"; return 0; fi
  printf '%s\n' "$out"
  local why
  why=$(printf '%s\n' "$out" | grep -m1 -E 'error:|Error:|FAIL|did not compile|Traceback|not caught|was not caught' || true)
  [ -n "$why" ] || why=$(printf '%s\n' "$out" | grep -v '^[[:space:]]*$' | tail -1)
  [ -n "$why" ] || why="(no line of its output said why)"
  if [ -n "${GITHUB_ACTIONS:-}" ]; then echo "::error title=voice catalogue: $name failed::$why"; fi
  echo "FAILED: $name: $why" >&2
  exit 1
}
run_step "the catalogue against the repository" python3 "$HERE/check.py"
run_step "the app's parser on the asset" bash "$HERE/parse.sh"
