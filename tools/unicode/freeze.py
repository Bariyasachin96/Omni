#!/usr/bin/env python3
"""Freeze the two C sources the Kotlin tables are generated from.

FIVE OF THE KOTLIN TABLES ARE EMITTED FROM TWO C FILES THAT ARE BEING DELETED:

    UnicodeData.kt   <- unicode_tables.h
    SharedTables.kt  <- unicode_tables.h
    FixedSlots.kt    <- tts_engine_core.cpp  and  unicode_tables.h
    HintTables.kt    <- tts_engine_core.cpp  (and CLD2's own generated_language.h)
    UnicodeTables.kt <- the UCD itself, by gen_tables.py, which also writes the header

So the C files have to stop being the generators' INPUT before they can stop
being compiled, and long before they can be deleted. This copies exactly what
the generators read into tools/unicode/data/:

    data/unicode_tables.h   a byte copy of app/src/main/cpp/unicode_tables.h
    data/core_tables.txt    the two arrays emit_fixed_slots.py and
                            emit_script_hints.py parse, verbatim, with the
                            declaration lines they are matched on

NOT A SECOND SOURCE OF TRUTH. tools/check/frozen-inputs.sh compares both copies
with the C files and fails if they ever disagree, naming this script as the fix.
When the C files are gone that check says so instead, and the copies become the
only copies.

    tools/unicode/freeze.py          refresh both copies
"""
import os
import re
import sys

ROOT = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", ".."))
CPP = os.path.join(ROOT, "app", "src", "main", "cpp")
DATA = os.path.join(ROOT, "tools", "unicode", "data")

HEADER_SRC = os.path.join(CPP, "unicode_tables.h")
CORE_SRC = os.path.join(CPP, "tts_engine_core.cpp")
HEADER_OUT = os.path.join(DATA, "unicode_tables.h")
CORE_OUT = os.path.join(DATA, "core_tables.txt")

# The two declarations the generators match on. Each pattern is anchored to the
# declaration, so a rename in the core is a failure here rather than a table
# that silently stops being regenerable.
FIXED = re.compile(r"static const char\* const SCRIPT_FIXED_LANG\[19\] = \{.*?\};", re.S)
PAIRS = re.compile(r"static const struct \{ int script; CLD2::Language lang; \} kScriptLangPairs\[48\] = \{.*?\};", re.S)

CORE_HEAD = """\
// THE TWO ARRAYS THE KOTLIN TABLES ARE GENERATED FROM, frozen (2026-12-28).
//
// Copied verbatim out of app/src/main/cpp/tts_engine_core.cpp by
// tools/unicode/freeze.py, because that file is being deleted and two
// generators still read these two arrays:
//
//   SCRIPT_FIXED_LANG[19]   emit_fixed_slots.py  -> FixedSlots.kt (scripts 7..25)
//   kScriptLangPairs[48]    emit_script_hints.py -> HintTables.kt
//
// This file is not compiled and nothing includes it. It is data: the text the
// generators match on, kept so the tables stay regenerable after the core is
// gone. tools/check/frozen-inputs.sh fails if it stops matching the core while
// the core still exists.
//
// Refresh it with tools/unicode/freeze.py, never by hand.
"""


def fail(msg):
    sys.exit("freeze: " + msg)


def main():
    if not os.path.exists(CORE_SRC):
        fail("%s is gone, so there is nothing to freeze from" % CORE_SRC)
    if not os.path.exists(HEADER_SRC):
        fail("%s is gone, so there is nothing to freeze from" % HEADER_SRC)

    core = open(CORE_SRC, encoding="utf-8").read()
    fixed = FIXED.search(core)
    pairs = PAIRS.search(core)
    if not fixed:
        fail("SCRIPT_FIXED_LANG[19] not found in %s" % CORE_SRC)
    if not pairs:
        fail("kScriptLangPairs[48] not found in %s" % CORE_SRC)

    header = open(HEADER_SRC, encoding="utf-8").read()

    os.makedirs(DATA, exist_ok=True)
    open(HEADER_OUT, "w", encoding="utf-8").write(header)
    open(CORE_OUT, "w", encoding="utf-8").write(
        CORE_HEAD + "\n" + fixed.group(0) + "\n\n" + pairs.group(0) + "\n")

    print("froze unicode_tables.h  -> %s (%d bytes)" % (HEADER_OUT, len(header)))
    print("froze the two arrays    -> %s" % CORE_OUT)
    print("prove it with tools/check/frozen-inputs.sh")


if __name__ == "__main__":
    main()
