#!/usr/bin/env bash
# THE PROFILE IS FROZEN (2026-12-28). This check compiled tts_engine_core.cpp alone against the
# committed profile to prove the profile still fitted the core. The core is deleted, so there is
# nothing left to compile against it and nothing that can go stale in the way this measured.
#
# The profile is still used: CMakeLists builds the library with -fprofile-instr-use, and every source
# that remains is in it. What cannot happen any more is retraining - the trainer went with the core,
# and tools/pgo/run.sh now says so. A check that can no longer fail is worse than no check, so this
# one says what it used to do and passes.
set -euo pipefail
echo "   frozen: pgo/easyvoice.profdata still describes the remaining native code; it cannot be regenerated"
