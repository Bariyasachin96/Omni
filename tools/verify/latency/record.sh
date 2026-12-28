#!/usr/bin/env bash
# THE REFERENCE FOR tools/verify/latency, RECORDED WHILE THE C++ STILL EXISTS (2026-12-26).
#
#   bash tools/verify/latency/record.sh                  record, twice, and compare
#   EV_COMPILE_ONLY=1 bash tools/verify/latency/record.sh  build, then stop
#
# IT CANNOT RUN ANY MORE, AND IT IS KEPT ON PURPOSE (2026-12-28). tts_engine_core.cpp is deleted, so the
# guard below exits with "no $CORE: the core is gone, so this reference can no longer be recorded". The
# script stays because the reference it produced is live evidence in a workstream that is still open: it is
# how a reader learns what those numbers were recorded from and what a re-record would have needed. A guard
# that explains itself is worth more here than a deletion.
#
# WHY THIS EXISTS. The harness times OUR KOTLIN and compares it against a file. That
# file is what the C++ core answered for the same texts, and it can only be taken while
# tts_engine_core.cpp is still in the tree -- which is exactly what oldnew/record.sh
# does for oldnew's corpus, and for the same reason.
#
# WHAT IS NOT RECORDED, because it is not comparable: the C++ TIMINGS. The old table in
# run.sh's header (2026-09-01) is history with its box and its date on it, and the new
# numbers are Kotlin on a desktop JVM. What this file records is the WORK: the chunk
# list, each chunk's fold and spans, and the whole record array -- so the two numbers
# are numbers for the same work, and the harness proves that on every run instead of
# asking the reader to assume it.
#
# THE CORPUS IS REPRODUCIBLE OR IT IS NOT A CORPUS. This records twice, from the same
# build, and compares the two row files byte for byte. "recorded twice, byte-identical"
# is the only success this script reports, and nothing is written until the counts add
# up: 8 texts, three sections each (S, D, O), and every section's field count equal to
# the number of field lines that follow it.
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
CPP="$ROOT/app/src/main/cpp"
CORE="$CPP/tts_engine_core.cpp"
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-latency/record
OUT="$HERE/reference/latency.record.gz"
MANIFEST="$HERE/reference/MANIFEST"

jdk_ok() { [ -n "${1:-}" ] && [ -x "$1/bin/java" ] && [ -f "$1/include/jni.h" ] && ls "$1"/lib/server/libjvm.so >/dev/null 2>&1; }
JH=${JAVA_HOME:-}
if ! jdk_ok "$JH"; then JH=""; for c in /workspace/jdk2* /workspace/jdk* "$ROOT/tools/.cache/jdk2" "$ROOT/tools/.cache/jdk" /usr/lib/jvm/*; do jdk_ok "$c" && { JH=$c; break; }; done; fi
[ -n "$JH" ] || { echo "no JDK with jni.h and libjvm.so found: the core's entry points need a JVM" >&2; exit 2; }
[ -f "$CORE" ] || { echo "no $CORE: the core is gone, so this reference can no longer be recorded. The file it wrote is $OUT and it is what the harness reads." >&2; exit 2; }
[ -d "$CPP/cld2_src/internal" ] || { echo "clone CLD2 into app/src/main/cpp/cld2_src first (tools/ci/clone-cld2.sh)" >&2; exit 2; }
[ -f "$HERE/texts.txt" ] || { echo "no $HERE/texts.txt" >&2; exit 2; }
mkdir -p "$WORK/obj" "$(dirname "$OUT")"

INC="-I$JH/include -I$JH/include/linux -I$CPP/cld2_src/public -I$CPP/cld2_src/internal -I$CPP"
compile() {  # compile <source> -- cached on mtime, and a compile error stops the recording
  local src=$1
  local obj="$WORK/obj/$(echo "$src" | md5sum | cut -c1-16).o"
  if [ ! -f "$obj" ] || [ "$src" -nt "$obj" ]; then
    rm -f "$obj"
    g++ -c ${EV_CXXFLAGS:--O2} -std=c++17 -w -Wno-narrowing $INC -o "$obj" "$src" \
      || { echo "compile failed: $src" >&2; exit 1; }
  fi
  echo "$obj"
}

echo "1/5  the native core and CLD2 (g++)"
objs=""
for f in $(python3 "$ROOT/tools/verify/latency/sources.py" "$CPP"); do
  [ -f "$f" ] || { echo "the source list names a file that is not here: $f" >&2; exit 2; }
  objs="$objs $(compile "$f")"
done
g++ -c ${EV_CXXFLAGS:--O2} -std=c++17 -w $INC -o "$WORK/obj/record.o" "$HERE/record.cpp"
g++ -o "$WORK/record" "$WORK/obj/record.o" $objs \
    -L"$JH/lib/server" -ljvm -lpthread -Wl,-rpath,"$JH/lib/server"
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && { echo "compile only: built $WORK/record"; exit 0; }

echo "2/5  record, twice"
"$WORK/record" "$HERE/texts.txt" > "$WORK/rows-1.txt"
"$WORK/record" "$HERE/texts.txt" > "$WORK/rows-2.txt"
if ! cmp -s "$WORK/rows-1.txt" "$WORK/rows-2.txt"; then
  echo "THE TWO RECORDINGS DIFFER: a recording that changes between runs pins nothing" >&2
  diff "$WORK/rows-1.txt" "$WORK/rows-2.txt" | head -8 >&2
  exit 1
fi
ROWS="$WORK/rows-1.txt"

echo "3/5  the counts have to add up"
python3 - "$ROWS" <<'PY' || exit 1
import sys
rows = open(sys.argv[1], encoding="utf-8", errors="surrogateescape").read().split("\n")
if rows and rows[-1] == "": rows.pop()
texts = 0; sections = 0; fields = 0; i = 0; bad = 0
want = {"S": 0, "D": 0, "O": 0}
while i < len(rows):
    line = rows[i]
    f = line.split("\t")
    if f[0] == "T":
        texts += 1; i += 1; continue
    if f[0] not in want:
        print("FAIL  a row that is neither T, S, D nor O: [%s]" % line[:60]); bad += 1; break
    n = int(f[2]); sections += 1; want[f[0]] += 1
    body = rows[i + 1:i + 1 + n]
    if len(body) != n:
        print("FAIL  %s %s says %d fields and %d follow" % (f[0], f[1], n, len(body))); bad += 1; break
    fields += n; i += 1 + n
if bad: sys.exit(1)
if texts != 8: print("FAIL  %d texts, the harness times 8" % texts); sys.exit(1)
if sections != 24: print("FAIL  %d sections, expected 8 texts x 3 (S, D, O)" % sections); sys.exit(1)
if min(want.values()) == 0: print("FAIL  a section kind recorded nothing: %s" % want); sys.exit(1)
print("     %d texts, %d sections (S=%d D=%d O=%d), %d fields" % (texts, sections, want["S"], want["D"], want["O"], fields))
PY

echo "4/5  write $OUT"
raw="$WORK/latency.record"
{
  echo "@format	1"
  echo "@arm	tree-core - the C++ core in this tree at the app commit below, through its own JNI entry points"
  echo "@subject	the Kotlin port: PortDirect.records (detect off, then on) and PortDirect.foldAndSpans per chunk"
  echo "@app-commit	$(git -C "$ROOT" rev-parse HEAD)"
  echo "@core	tts_engine_core.cpp	$(sha256sum "$CORE" | cut -d' ' -f1)"
  echo "@cld2-commit	$(git -C "$CPP/cld2_src" rev-parse HEAD)"
  # THE SOURCES THAT WERE ACTUALLY COMPILED, not every file CLD2's clone carries: the
  # clone holds offline tools and alternate tables the app never builds, and a pin over
  # them says nothing about this recording. The public headers are here because they are
  # what those sources are compiled against.
  # A PIN THAT COULD NOT BE TAKEN STOPS THE RECORDING (2026-12-26): the first cut of
  # this loop stripped the wrong prefix, sha256sum answered "No such file", the command
  # substitution gave an empty string, and the file was written with 26 empty pins and
  # a success line. An empty pin is worse than none - it looks like a pin.
  pin() {
    local h
    h=$(sha256sum "$CPP/cld2_src/$1" | cut -d' ' -f1)
    [ -n "$h" ] || { echo "record: no sha256 for $1, so the pin would be empty" >&2; exit 1; }
    echo "@cld2-source	$1	$h"
  }
  for f in $(python3 "$ROOT/tools/verify/latency/sources.py" "$CPP" | grep 'cld2_src/' | sed "s|^$CPP/cld2_src/||" | sort) \
           $(cd "$CPP/cld2_src" && ls public/*.h | sort); do
    pin "$f"
  done
  echo "@texts	$(sha256sum "$HERE/texts.txt" | cut -d' ' -f1)"
  echo "@recorder	record.sh	$(sha256sum "$HERE/record.sh" | cut -d' ' -f1)"
  echo "@recorder	record.cpp	$(sha256sum "$HERE/record.cpp" | cut -d' ' -f1)"
  echo "@settings	reading eng guj mix eng eng eng eng / 0 0 0 1 0 1 1 1 <detect> 0"
  echo "@settings	hints en gu hi mr; detectOk eng guj hin mar; enabled en gu hi mr; iso map 16 pairs (record.cpp)"
  echo "@sequence	per text: S (detect off), D (foldAndDetect per chunk), O (detect on); a warm-up pass first, discarded"
  cat "$ROWS"
} > "$raw"
gzip -n -9 -c "$raw" > "$OUT"
{
  echo "# THE LATENCY HARNESS'S REFERENCE: WHAT THE TREE'S C++ CORE ANSWERED, AND WHAT IS IN IT."
  echo "# Regenerate with tools/verify/latency/record.sh while the core still exists; do not edit."
  echo "# The .gz is a gzip of this header, then the core's own lines, one field per line."
  echo "arm	tree-core (the C++ core in this tree at the app commit below, through its own JNI entry points)"
  echo "subject	the Kotlin port: PortDirect.records and PortDirect.foldAndSpans"
  echo "app-commit	$(git -C "$ROOT" rev-parse HEAD)"
  echo "core	tts_engine_core.cpp	$(sha256sum "$CORE" | cut -d' ' -f1)"
  echo "cld2-commit	$(git -C "$CPP/cld2_src" rev-parse HEAD)"
  echo "texts	$(sha256sum "$HERE/texts.txt" | cut -d' ' -f1)"
  echo "recorder	record.sh $(sha256sum "$HERE/record.sh" | cut -d' ' -f1) record.cpp $(sha256sum "$HERE/record.cpp" | cut -d' ' -f1)"
  echo "settings	reading eng guj mix / 0 0 0 1 0 1 1 1 <detect> 0; hints en gu hi mr; detectOk eng guj hin mar; iso map 16 pairs"
  echo "sequence	per text: S (detect off), D (foldAndDetect per chunk), O (detect on); one warm-up pass first, discarded"
  echo "lines	$(wc -l < "$ROWS")"
  echo "raw-bytes	$(wc -c < "$raw")"
  echo "gz-bytes	$(wc -c < "$OUT")"
  echo "rows-sha256	$(sha256sum "$ROWS" | cut -d' ' -f1)"
  echo "gz-sha256	$(sha256sum "$OUT" | cut -d' ' -f1)"
  echo "recorded-twice	byte-identical"
} > "$MANIFEST"
echo "5/5  recorded twice, byte-identical: $OUT ($(wc -c < "$OUT") bytes gzipped, $(wc -c < "$raw") raw)"
