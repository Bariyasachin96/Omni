#!/usr/bin/env bash
# THE INPUTS THE HARNESSES BUILD FROM, IN ONE PLACE (2026-12-24).
#
# Two jobs in harness-compile.yml build and run the harnesses: `compile` builds all of them, `run` executes the
# set. They need the same environment - the harnesses' tools, the CLD2 sources the native core compiles, eSpeak
# NG's data, and modelfmt's own documented python requirement - and until today only `compile` had the second and
# third of those, because `run` executed two harnesses and neither wanted them. The moment `run` executed the
# whole layer, allscripts was the only red in it and it was NOT RUN: "clone CLD2 into app/src/main/cpp/cld2_src
# first". A setup step that exists in one job and not the other is how one job knows something the other does not.
#
# So there is one script and both jobs call it. The next input anyone adds goes here, once.
set -euo pipefail
ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)
cd "$ROOT" || exit 2

bash tools/bootstrap.sh --harness-tools
# The CLD2 sources the native core compiles, and eSpeak NG's data: both come from the scripts the build uses, so a
# runner ends in the same state as a developer who has run tools/bootstrap.sh.
bash tools/ci/clone-cld2.sh
bash tools/ci/espeak.sh
# modelfmt reads a Piper voice with onnx; that is the harness's own documented requirement, not something invented
# here (tools/verify/modelfmt/requirements.txt).
python3 -m pip install --quiet -r tools/verify/modelfmt/requirements.txt
