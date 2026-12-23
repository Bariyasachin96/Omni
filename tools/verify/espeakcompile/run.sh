#!/usr/bin/env bash
# THE eSPEAK NG DICTIONARIES, COMPILED AS THE PHONE COMPILES THEM (2026-12-16).
# The APK carries the dictionaries' SOURCES (2.04 MB less than the compiled
# files) and the phone compiles them once, with eSpeak NG's own compiler
# (piper_bridge.c espeakCompile, PiperEngine.unpackEspeak). This proves the
# phone's files are the build's, byte for byte, where the phone's code runs:
#
#   the REAL piper_bridge.c + eSpeak NG, from the app's own CMakeLists.txt source
#   list, flags and bionic config.h, built with the NDK's own clang as STATIC
#   ANDROID executables (bionic libc), which run on this Linux kernel as they are:
#     x86_64                     bionic, 64-bit
#     x86_64 -funsigned-char     arm64's char: ARM's char is unsigned, x86's signed
#     i686   -funsigned-char     armeabi-v7a's: 32-bit and unsigned char
#   and the same code for this machine (glibc) under valgrind, which reports any
#   byte written that was never set (allocator garbage would differ per phone).
#
# Each runs ONE process -- espeakInit once, then espeakCompile for every
# dictionary of the manifest in its order -- over the asset's own tables and
# sources (unpacked by Python's zipfile, not the app), and every dictionary must
# match the manifest's SHA-256 and size, which tools/ci/espeak.sh took from
# eSpeak's own CMake build. With EV_REFERENCE=<dir> (an espeak-ng-data tree from
# the builds before, which shipped compiled dictionaries) the whole tree must be
# that tree, file for file.
#   EV_NEG=noemoji   the emoji sources left out (must FAIL)
#   EV_NEG=addword   one word added to the English list (must FAIL)
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
CPP=$ROOT/app/src/main/cpp
ESRC=$CPP/espeak_src
ASSET=$ROOT/app/espeak/assets/piper/espeak-ng-data.zip.xz
[ -s "$ASSET" ] || { echo "no $ASSET: run tools/ci/espeak.sh"; exit 2; }
NDK=$(ls -d "$ROOT"/tools/.cache/android-sdk/ndk/* 2>/dev/null | sort | tail -1)
[ -n "$NDK" ] || { echo "no NDK under tools/.cache (run tools/bootstrap.sh and one gradle native build)"; exit 2; }
CLANG="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/clang"
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-espeakcompile${EV_NEG:+-$EV_NEG}
rm -rf "$WORK"; mkdir -p "$WORK/cfg-bionic" "$WORK/cfg-glibc"

# eSpeak NG as the app builds it: its source list, definitions and options, and
# the config.h the app's CMake writes for bionic (glibc's has no <sys/endian.h>).
python3 -I - "$CPP/CMakeLists.txt" "$ESRC" "$WORK" <<'EOF'
import re, sys
cm, esrc, work = open(sys.argv[1]).read(), sys.argv[2], sys.argv[3]
block = cm[cm.index("add_library(espeakng STATIC"):]
block = block[:block.index("\n)")]
sources = [l.strip().replace("${ESPEAK_LIB_DIR}", esrc + "/src/libespeak-ng").replace("${ESPEAK_UCD_DIR}", esrc + "/src/ucd-tools/src")
           for l in block.splitlines() if l.strip().endswith(".c")]
if len(sources) < 30: sys.exit("run.sh: could not read eSpeak's source list")
open(work + "/sources", "w").write("\n".join(sources) + "\n")
config = re.search(r'file\(CONFIGURE OUTPUT \$\{ESPEAK_CONFIG_DIR\}/config.h CONTENT\n"(.*?)"\)', cm, re.S).group(1).replace('\\"', '"')
open(work + "/cfg-bionic/config.h", "w").write(config)
open(work + "/cfg-glibc/config.h", "w").write(config.replace("HAVE_SYS_ENDIAN_H 1", "HAVE_SYS_ENDIAN_H 0"))
defs = re.search(r'target_compile_definitions\(espeakng PRIVATE\n(.*?)\)', cm, re.S).group(1).split()
opts = re.search(r'target_compile_options\(espeakng PRIVATE\n(.*?)\)', cm, re.S).group(1).split()
# CMake's "NAME=\"value\"" is the define NAME="value"; bash passes each word as
# it is, quotes included.
defs = ["-D" + (d[1:-1].replace('\\"', '"') if d.startswith('"') else d) for d in defs]
open(work + "/flags", "w").write(" ".join(defs + opts) + "\n")
# The files built for size (2026-12-17): their own -O level after the target's,
# as CMake puts a source's COMPILE_OPTIONS last.
m = re.search(r'set\(ESPEAK_SIZE_FIRST\n(.*?)\)', cm, re.S)
size_first = [l.strip().split("/")[-1] for l in m.group(1).splitlines() if l.strip().endswith(".c")] if m else []
props = re.search(r'set_source_files_properties\(\$\{ESPEAK_SIZE_FIRST\} PROPERTIES COMPILE_OPTIONS "([^"]*)"\)', cm)
open(work + "/sizefirst", "w").write(" ".join(size_first) + "\n")
open(work + "/sizeflags", "w").write((props.group(1) if props else "") + "\n")
links = re.search(r'target_link_options\(easyvoicepiper PRIVATE\n(.*?)\)', cm, re.S).group(1)
lto = [w.strip('"') for w in links.split() if w.strip('"') in ("-flto", "-Wl,--icf=safe")]
open(work + "/linkflags", "w").write(" ".join(lto) + "\n")
EOF
FLAGS=$(cat "$WORK/flags")
SIZEFIRST=$(cat "$WORK/sizefirst"); SIZEFLAGS=$(cat "$WORK/sizeflags"); LINKFLAGS=$(cat "$WORK/linkflags")
echo "eSpeak NG as the app builds it: $(wc -l < "$WORK/sources") sources, $FLAGS"
echo "  built for size ($SIZEFLAGS after those): $SIZEFIRST; linked with: $LINKFLAGS"

# The asset, read by Python's zipfile: the tables, the manifest, the sources.
xz -dc "$ASSET" > "$WORK/stored.zip"
python3 -I -c 'import sys, zipfile; zipfile.ZipFile(sys.argv[1]).extractall(sys.argv[2])' "$WORK/stored.zip" "$WORK/tree"
SRCDIR="$WORK/tree/dictsource"
MANIFEST="$SRCDIR/manifest"
[ -s "$MANIFEST" ] || { echo "the asset has no dictsource/manifest"; exit 1; }
case "${EV_NEG:-}" in
  noemoji) rm -f "$SRCDIR"/*_emoji ;;
  addword) printf '\nzzqqxx\tz'"'"'Ik\n' >> "$SRCDIR/en_list" ;;
  "") ;;
  *) echo "unknown EV_NEG"; exit 1 ;;
esac

check() {  # <label> <data-parent>
  python3 -I - "$1" "$2" "$MANIFEST" "${EV_REFERENCE:-}" <<'EOF'
import hashlib, os, sys
label, parent, manifest, reference = sys.argv[1:5]
data = os.path.join(parent, "espeak-ng-data")
bad = []
n = 0
for line in open(manifest):
    f = line.split()
    if not f: continue
    n += 1
    p = os.path.join(data, f[0] + "_dict")
    raw = open(p, "rb").read() if os.path.isfile(p) else None
    if raw is None: bad.append(f[0] + " missing")
    elif len(raw) != int(f[2]) or hashlib.sha256(raw).hexdigest() != f[1]: bad.append(f[0] + " differs")
same = ""
if reference:
    def tree(d):
        return {os.path.relpath(os.path.join(a, x), d): hashlib.sha256(open(os.path.join(a, x), "rb").read()).hexdigest()
                for a, _, fs in os.walk(d) for x in fs}
    got, want = tree(data), tree(os.path.join(reference, "espeak-ng-data") if os.path.isdir(os.path.join(reference, "espeak-ng-data")) else reference)
    diff = [k for k in set(got) | set(want) if got.get(k) != want.get(k)]
    same = "; against the builds before: %d of %d files the same" % (len(want) - len(diff), len(want))
    bad += ["tree: " + k for k in sorted(diff)[:5]]
print("%-30s %d dictionaries, %d not as built%s" % (label, n, len([b for b in bad if not b.startswith("tree")]), same))
for b in bad[:8]: print("    " + b)
sys.exit(1 if bad else 0)
EOF
}

fail=0
run_one() {  # <label> <driver> [valgrind]
  local label=$1 drv=$2 run="$WORK/run-$1"
  mkdir -p "$run"
  cp -r "$WORK/tree/espeak-ng-data" "$run/"
  if [ "${3:-}" = valgrind ]; then
    valgrind --error-exitcode=9 -q "$drv" "$run" "$SRCDIR/" "$MANIFEST" > "$run.out" 2> "$run.err" || { echo "$label: the driver failed ($?)"; tail -20 "$run.err"; fail=1; return; }
    echo "$label: valgrind reports $(grep -c 'uninitialised\|Invalid' "$run.err" || true) errors; $(cat "$run.out")"
  else
    "$drv" "$run" "$SRCDIR/" "$MANIFEST" > "$run.out" 2> "$run.err" || { echo "$label: the driver failed ($?)"; tail -5 "$run.err"; fail=1; return; }
    echo "$label: $(cat "$run.out")"
  fi
  check "$label" "$run" || fail=1
}

INC="-I$ESRC/src/include -I$ESRC/src/include/compat -I$ESRC/src/ucd-tools/src/include"
for v in "x86_64:" "x86_64:-funsigned-char" "i686:-funsigned-char"; do
  arch=${v%%:*}; extra=${v#*:}; label="bionic-$arch${extra:+-unsigned-char}"
  # Each file as CMake compiles it: the target's flags, then a size-first file's
  # own -O level; the bridge with its own target's flags; linked as the app's
  # library is (full LTO, identical-code folding).
  objdir="$WORK/obj-$label"; mkdir -p "$objdir"; objs=()
  for src in $(cat "$WORK/sources") "$CPP/piper_bridge.c" "$HERE/driver.c"; do
    base=$(basename "$src"); own=""
    case " $SIZEFIRST " in *" $base "*) own=$SIZEFLAGS ;; esac
    case "$base" in piper_bridge.c|driver.c) own="-Oz" ;; esac
    # shellcheck disable=SC2086
    "$CLANG" --target="$arch-linux-android24" $FLAGS $extra $own -I"$WORK/cfg-bionic" $INC -c "$src" -o "$objdir/${base%.c}.o" & objs+=("$objdir/${base%.c}.o")
  done
  wait
  # shellcheck disable=SC2086
  "$CLANG" --target="$arch-linux-android24" -static $LINKFLAGS -Wl,--gc-sections "${objs[@]}" -o "$WORK/$label" -lm || { echo "could not build $label"; exit 1; }
  run_one "$label" "$WORK/$label"
done
# COMPILE ONLY: build the three bionic executables and stop
# (tools/ci/harness-compile.sh). The guard sits after the clang build and before the
# first run_one, so the gate still compiles everything it is meant to and a
# dictionary mismatch is never read as a compile failure.
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

if command -v valgrind > /dev/null; then
  JH=${JAVA_HOME:-$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")}
  # shellcheck disable=SC2086
  gcc -O1 -g -fwrapv -w -DLIBESPEAK_NG_EXPORT=1 -DN_PATH_HOME=512 '-DPATH_ESPEAK_DATA="/nonexistent"' -I"$WORK/cfg-glibc" $INC \
    -I"$JH/include" -I"$JH/include/linux" $(cat "$WORK/sources") "$CPP/piper_bridge.c" "$HERE/driver.c" -o "$WORK/glibc-valgrind" -lm -lpthread
  run_one glibc-valgrind "$WORK/glibc-valgrind" valgrind
else
  echo "valgrind is not installed: the uninitialised-byte check is skipped"
fi
[ "$fail" = 0 ] && echo "ALL PASS" || { echo "FAILED"; exit 1; }
