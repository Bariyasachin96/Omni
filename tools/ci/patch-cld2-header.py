#!/usr/bin/env python3
"""Put <cstdio> into the cloned CLD2's public header, or fail loudly.

public/compact_lang_det.h declares DumpResultChunkVector(FILE*, ...) and includes
no stdio header of its own. A translation unit that includes it before any stdio
header - every harness does - fails to parse from that line on, and every
declaration after it silently never arrives; the symptom is a "not a member of
CLD2" error at a call site hundreds of lines away, in a function the header does
declare. The core survives only because it includes <cstdio> at its own line 6.

Idempotent. Exits 0 when the include is present (already or just added), and 1
when the header no longer looks like the one this patch was written for - because
a silent no-op here is the same class of defect it is fixing.

    tools/ci/patch-cld2-header.py app/src/main/cpp/cld2_src/public/compact_lang_det.h
"""
import sys

MARKER = "// Author: dsites@google.com (Dick Sites)"
INCLUDE = "#include <cstdio>  // FILE* below, and no stdio header of our own"

path = sys.argv[1]
src = open(path, encoding="utf-8").read()
if "#include <cstdio>" in src:
    print("patch-cld2-header: already there")
    sys.exit(0)
if MARKER not in src:
    print("patch-cld2-header: the author marker is gone; the header changed upstream", file=sys.stderr)
    sys.exit(1)
src = src.replace(MARKER, MARKER + "\n\n" + INCLUDE, 1)
open(path, "w", encoding="utf-8").write(src)
if "#include <cstdio>" not in open(path, encoding="utf-8").read():
    print("patch-cld2-header: the write did not take", file=sys.stderr)
    sys.exit(1)
print("patch-cld2-header: <cstdio> added")
