#!/usr/bin/env python3
"""Make the core copy the replay harnesses compile.

    mkcopy.py <tts_engine_core.cpp> <expose.inc> <out.cpp>

Two edits, and no others:

  * `#include "replay_shim.h"` after the CLD2 includes, so the copy sees the
    recorded boundary;
  * the CLD2 calls renamed to Replay:: -- the two detector calls always (if the
    core stops asking CLD2, this harness is recording the wrong boundary and
    stops rather than record a corpus nothing replays against), and the name
    lookups where the core uses them, so the stub build needs no libcld2 at all.

then expose.inc appended, which is the only new code: it calls the eleven span
functions where they are and prints what each one answered.
"""
import sys


def main(argv):
    if len(argv) != 4:
        sys.stderr.write(__doc__)
        return 2
    src, expose, out = argv[1:4]
    s = open(src, encoding="utf-8").read()
    anchor = '#include "compact_lang_det_impl.h"'
    if anchor not in s:
        sys.stderr.write("mkcopy: the core no longer includes compact_lang_det_impl.h\n")
        return 2
    s = s.replace(anchor, anchor + '\n#include "replay_shim.h"   // tools/verify/replay: the recorded CLD2 boundary', 1)
    for name in ("ExtDetectLanguageSummary", "DetectLanguageSummaryV2"):
        old = "CLD2::" + name + "("
        if old not in s:
            sys.stderr.write("mkcopy: the core no longer calls " + old + "\n")
            return 2
        s = s.replace(old, "Replay::" + name + "(")
    for name in ("LanguageCode", "LanguageFromCode"):
        s = s.replace("CLD2::" + name + "(", "Replay::" + name + "(")
    s += "\n\n" + open(expose, encoding="utf-8").read()
    open(out, "w", encoding="utf-8").write(s)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
