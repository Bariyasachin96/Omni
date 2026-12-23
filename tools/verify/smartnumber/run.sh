#!/usr/bin/env bash
# Prove the smart-number keyword cache follows the enabled languages (J-48).
#
#   tools/verify/smartnumber/run.sh
#
# WHAT IS PROVEN. The keyword list that makes a number "phone shaped" is derived
# from the enabled-language hints. Until 2026-12-23 it was cached behind a single
# bool and never rebuilt, so a language enabled after the first number was read
# contributed no keywords until the process restarted. The cache is now keyed on
# the hint string it was built from (app/src/main/cpp/smart_number_keywords.h).
#
# The harness runs the same assertions twice: against a copy of the OLD shape,
# which must fail, and against the shape the app now uses, which must pass. A run
# where the old one passes is a harness that stopped testing the defect, and it
# fails here.
#
# Needs: g++ with C++17. No network, no Android, no CLD2, no javac - the header
# carries no dependency on any of them, which is why this proof can run anywhere.
set -euo pipefail

HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-smartnumber
mkdir -p "$WORK"

BIN="$WORK/cache_test"
# -I the production directory, so the harness compiles THE header the app uses
# rather than a copy of it.
g++ -std=c++17 -O1 -pthread -Wall -Wextra -Werror \
    -I "$ROOT/app/src/main/cpp" \
    "$HERE/cache_test.cpp" -o "$BIN"
# THE COMPILE GATE STOPS HERE (tools/check builds every harness with this set).
# Without it the gate would run the whole contract -- both shapes, the reader and
# writer threads -- and a contract failure would read as a compile failure.
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

"$BIN"
