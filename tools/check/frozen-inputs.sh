#!/usr/bin/env bash
# The frozen copies still match the C sources they were taken from (2026-12-28).
#
#   tools/check/frozen-inputs.sh
#
# Five of the Kotlin tables are generated from two C files: UnicodeData.kt and
# SharedTables.kt from unicode_tables.h, FixedSlots.kt and HintTables.kt from
# tts_engine_core.cpp. Those files are being deleted, so the generators read
# frozen copies under tools/unicode/data/, taken by tools/unicode/freeze.py.
#
# While the C files still exist, this proves the copies have not drifted from
# them: an edit to SCRIPT_FIXED_LANG in the core that nobody froze would leave
# the Kotlin generated from a stale array, and nothing else would see it. Once
# the C files are gone it says so and passes, because the copies are then the
# only copies and there is nothing left to drift from.
#
# The regexes are freeze.py's own, imported rather than copied: two patterns for
# the same declaration would drift exactly the way this check exists to catch.
set -euo pipefail
ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)
cd "$ROOT"

python3 - <<'PY'
import os
import sys

sys.path.insert(0, os.path.join("tools", "unicode"))
import freeze

problems = []

if os.path.exists(freeze.HEADER_SRC):
    src = open(freeze.HEADER_SRC, encoding="utf-8").read()
    got = open(freeze.HEADER_OUT, encoding="utf-8").read()
    if src != got:
        problems.append("data/unicode_tables.h is not app/src/main/cpp/unicode_tables.h any more")
    else:
        print("ok    the frozen header matches app/src/main/cpp/unicode_tables.h")
else:
    print("      app/src/main/cpp/unicode_tables.h is gone: the frozen copy is canonical")

if os.path.exists(freeze.CORE_SRC):
    core = open(freeze.CORE_SRC, encoding="utf-8").read()
    frozen = open(freeze.CORE_OUT, encoding="utf-8").read()
    for name, pat in (("SCRIPT_FIXED_LANG[19]", freeze.FIXED),
                      ("kScriptLangPairs[48]", freeze.PAIRS)):
        m = pat.search(core)
        if not m:
            problems.append("%s is not in tts_engine_core.cpp any more" % name)
        elif m.group(0) not in frozen:
            problems.append("data/core_tables.txt carries a %s that the core does not" % name)
    if not problems:
        print("ok    the frozen arrays match app/src/main/cpp/tts_engine_core.cpp")
else:
    print("      app/src/main/cpp/tts_engine_core.cpp is gone: the frozen copy is canonical")

if problems:
    for p in problems:
        print("FAIL  " + p)
    print("      fix: tools/unicode/freeze.py")
    sys.exit(1)

print("frozen-inputs: the generators' inputs are frozen and in step")
PY
