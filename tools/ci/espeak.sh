#!/usr/bin/env bash
# eSpeak NG for the inbuilt Piper voices (owner, 2026-11-25). Piper's voices are
# trained on eSpeak NG's phonemes, so a Piper voice cannot speak without it.
#
# 1. Fetches eSpeak NG at ONE commit into app/src/main/cpp/espeak_src
#    (gitignored, like cld2_src). The commit is the one OHF-Voice/piper1-gpl's
#    own build pins for its Python package (CMakeLists.txt, "2026-Apr-06"), so
#    our phonemes are Piper's phonemes.
# 2. Builds eSpeak NG for THIS machine and compiles its data with it (the data
#    is built by running espeak-ng itself, which a cross build for Android
#    cannot do -- eSpeak's own android/jni/CMakeLists.txt does the same nested
#    host build).
# 3. Writes app/espeak/assets/piper/espeak-ng-data.zip.xz (gitignored), which
#    app/build.gradle.kts adds to the app's assets, stored: a zip whose entries
#    are STORED, compressed whole with xz (LZMA2), read on the phone with
#    ZipInputStream through XZ for Java's XZInputStream (owner, 2026-12-11:
#    "file size bhi kam ho"; the zopfli zip before it was 9,168,606 bytes).
#    THE DICTIONARIES ARE IN IT AS THEIR SOURCES (2026-12-16): 7,067,456 bytes
#    with the compiled dictionaries, 5,023,068 with their sources -- 2.04 MB less
#    in every APK. The phone compiles them once with eSpeak NG's own compiler
#    into the same 118 files byte for byte (PiperEngine.unpackEspeak; each
#    checked against the SHA-256 this build writes into the manifest), and
#    before the archive ships, this script compiles every dictionary from the
#    archive alone and compares (below). tools/verify/espeakcompile proves the
#    compiler gives the same bytes on bionic, 32- and 64-bit.
#    WHAT THE COMPILER NEVER READS IS LEFT OUT (2026-12-16, later): comments,
#    blank lines and the white space that ends a line, read in eSpeak's own
#    compiledict.c -- a rules line is cut at its first "//" (strstr) and ends at
#    '\n', '\r' or NUL alike; a list/listx/emoji line treats "//" as its end
#    unless a "(multi words)" group is open; white space before the end and a
#    line of only white space give nothing (copy_rule_string returns on "", the
#    list parser stays where it is). Kept AS THEY ARE: every rules line that
#    starts with "." (.L/.group/.replace -- compile_lettergroup reads PAST the
#    cut of ".L11 b d g m v l n r z j// voiced", Catalan's, into the comment, so
#    its letter group really holds "/" and "voiced"), every list line with a "("
#    or a "$" before its "//", and every line fgets would read in pieces (200
#    bytes for a list line, 500 for a rules line). 5,023,984 -> 4,703,012 bytes;
#    the check below proves every dictionary is still the build's, byte for byte.
#
# Reproducible: files in a fixed order with one fixed timestamp, and xz run on
# one thread with fixed options, so the same commit always gives the same bytes.
# The order: the other files by size, then name; the manifest; then the
# dictionaries' sources, the largest dictionary first, each dictionary's files
# together (rules, list, listx, emoji) -- measured 2026-12-16, the smallest
# order a phone can compile as it reads (all files by size alone packs 20 KB
# smaller, but then the phone must hold every source before compiling any).
# lc=4 and pb=0 (the literal coder reads more of the byte before, and no 4-byte
# alignment) were measured on the compiled data (2026-12-11) and still win. The
# dictionary stays 8 MiB, which the decoder holds while it unpacks, once: 16 or
# 32 MiB save 4 to 7 KB more.
# Used by all three CI jobs and by tools/bootstrap.sh. Every network step has its own timeout and three
# tries.
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
COMMIT=724808c5a83f9ef95fdd0db886ba7ba537ff224a
SRC="$ROOT/app/src/main/cpp/espeak_src"
OUT="$ROOT/app/espeak/assets/piper"
ZIP="$OUT/espeak-ng-data.zip.xz"
# How the data is packed, beside the eSpeak commit: a change to either builds it
# again. Kept OUTSIDE the assets folder, so the APK never carries it, and apart
# from espeak-ng-data.version, which the app reads to know when to unpack again
# (the files are the same whatever the packing, so a phone need not).
RECIPE="stored zip: other files by size, manifest, dictionary sources (rules list listx emoji) without what the compiler never reads, largest first; xz preset=9e,dict=8MiB,lc=4,pb=0"
RECIPE_FILE="$ROOT/app/espeak/espeak-ng-data.recipe"

have_commit() { [ -f "$SRC/CMakeLists.txt" ] && [ "$(git -C "$SRC" rev-parse HEAD 2>/dev/null)" = "$COMMIT" ]; }

if ! have_commit; then
  n=0
  until [ "$n" -ge 3 ]; do
    rm -rf "$SRC"
    if git init -q "$SRC" && git -C "$SRC" remote add origin https://github.com/espeak-ng/espeak-ng.git &&
       timeout 300 git -C "$SRC" fetch -q --depth 1 origin "$COMMIT" && git -C "$SRC" checkout -q FETCH_HEAD; then
      break
    fi
    n=$((n + 1)); echo "eSpeak NG fetch attempt $n failed, trying again"; sleep $((n * 5))
  done
  have_commit || { echo "::error::could not fetch eSpeak NG $COMMIT"; exit 1; }
fi

# The zlib or zopfli zip of the builds before 2026-12-11 must not ship beside it.
rm -f "$OUT/espeak-ng-data.zip"
if [ -f "$ZIP" ] && [ "$(cat "$OUT/espeak-ng-data.version" 2>/dev/null)" = "$COMMIT" ] \
   && [ "$(cat "$RECIPE_FILE" 2>/dev/null)" = "$RECIPE" ]; then
  echo "eSpeak NG data for $COMMIT is already built"
  exit 0
fi

BUILD=$(mktemp -d)
trap 'rm -rf "$BUILD"' EXIT
# The data is compiled by the host build of espeak-ng; nothing optional is
# needed for that, and every option that would fetch or link something more is
# off. SONIC_LIB/SONIC_INC are set so eSpeak's deps.cmake does not FetchContent
# libsonic from GitHub (it does that whenever it finds none, even with
# USE_LIBSONIC off).
cmake -S "$SRC" -B "$BUILD" -DCMAKE_BUILD_TYPE=Release \
  -DUSE_ASYNC=OFF -DUSE_MBROLA=OFF -DUSE_LIBSONIC=OFF -DUSE_LIBPCAUDIO=OFF \
  -DUSE_KLATT=OFF -DUSE_SPEECHPLAYER=OFF -DEXTRA_cmn=ON -DEXTRA_ru=ON \
  -DENABLE_TESTS=OFF -DSONIC_LIB=unused -DSONIC_INC=unused > "$BUILD/configure.log" 2>&1 ||
  { cat "$BUILD/configure.log"; echo "::error::eSpeak NG configure failed"; exit 1; }
cmake --build "$BUILD" --target data -j "$(nproc 2>/dev/null || echo 2)" > "$BUILD/build.log" 2>&1 ||
  { tail -40 "$BUILD/build.log"; echo "::error::eSpeak NG data build failed"; exit 1; }
[ -f "$BUILD/espeak-ng-data/phondata" ] || { echo "::error::eSpeak NG built no phondata"; exit 1; }

command -v xz > /dev/null || { echo "::error::xz (xz-utils) is missing"; exit 1; }
mkdir -p "$OUT"
# The archive: the tables, voices and language files as they are; then a
# manifest; then each dictionary's SOURCES, exactly the files eSpeak's own
# cmake/data.cmake copied into $BUILD/dictsource to compile it (rules, list,
# listx, emoji). The phone compiles them (PiperEngine.unpackEspeak).
python3 -I - "$BUILD" "$BUILD/espeak-ng-data.zip" <<'EOF'
import hashlib, os, sys, zipfile
build, dest = sys.argv[1], sys.argv[2]
data = os.path.join(build, "espeak-ng-data")
src = os.path.join(build, "dictsource")
others, dicts = [], []
for dirpath, dirnames, filenames in os.walk(data):
    dirnames.sort()
    for f in sorted(filenames):
        rel = os.path.relpath(os.path.join(dirpath, f), build)
        (dicts if f.endswith("_dict") and dirpath == data else others).append(rel)
# The other files first, by size, then name (2026-12-11: the order that packs
# smallest).
others.sort(key=lambda n: (os.path.getsize(os.path.join(build, n)), n))
# A source without what eSpeak's compiler never reads (the header says what and
# why). Nothing is guessed here: the check after the archive is built compiles
# every dictionary from these bytes and compares it with the build's.
WS = bytes(range(1, 33))            # eSpeak's isspace2() (common.c): 1..32
def compiler_reads(raw, kind):
    lines = raw.split(b"\n")
    tail = lines.pop()               # bytes after the last newline, kept
    room = 500 if kind == "rules" else 200   # fgets(buf, 500) / fgets(buf, 200)
    out = []
    for line in lines:
        cut = line.find(b"//")
        if (len(line) + 1 >= room
                or (kind == "rules" and (line[:1] == b"." or line[:2] == b"\r."))
                or (kind != "rules" and cut >= 0 and (b"(" in line[:cut] or b"$" in line[:cut]))):
            out.append(line + b"\n")
            continue
        head = (line if cut < 0 else line[:cut]).rstrip(WS)
        if head:
            out.append(head + b"\n")
    if tail:
        out.append(tail)
    return b"".join(out)
read_bytes = 0
sources = {}
used = set()
groups = []
for rel in dicts:
    name = os.path.basename(rel)[:-len("_dict")]
    files = [name + "_" + kind for kind in ("rules", "list", "listx", "emoji")
             if os.path.isfile(os.path.join(src, name + "_" + kind))]
    if name + "_rules" not in files or name + "_list" not in files:
        sys.exit("espeak.sh: no rules or list for the dictionary %s" % name)
    used.update(files)
    for f in files:
        with open(os.path.join(src, f), "rb") as fh:
            raw = fh.read()
        read_bytes += len(raw)
        sources[f] = compiler_reads(raw, f.rsplit("_", 1)[1])
    raw = open(os.path.join(build, rel), "rb").read()
    total = sum(len(sources[f]) for f in files)
    groups.append((name, hashlib.sha256(raw).hexdigest(), len(raw), files, total))
stray = sorted(set(os.listdir(src)) - used)
if stray:
    sys.exit("espeak.sh: dictionary sources that belong to no dictionary: %s" % " ".join(stray))
# The largest dictionary first, a dictionary's files together: 2026-12-16,
# measured, the smallest of the orders a phone can compile as it reads, and the
# phone then never holds more than one dictionary's sources besides what it has
# compiled (Russian's 24.7 MB, at the start).
groups.sort(key=lambda g: (-g[4], g[0]))
manifest = "".join("%s %s %d %s\n" % (n, h, size, " ".join(fs)) for n, h, size, fs, _ in groups)
with zipfile.ZipFile(dest, "w", zipfile.ZIP_STORED) as z:
    def put(name, raw):
        info = zipfile.ZipInfo(name, date_time=(2026, 1, 1, 0, 0, 0))
        info.compress_type = zipfile.ZIP_STORED
        info.external_attr = 0o644 << 16
        z.writestr(info, raw)
    for name in others:
        with open(os.path.join(build, name), "rb") as fh:
            put(name, fh.read())
    put("dictsource/manifest", manifest.encode("ascii"))
    for _, _, _, files, _ in groups:
        for f in files:
            put("dictsource/" + f, sources[f])
print("espeak-ng-data.zip: %d other files, %d dictionaries as %d source files (%d bytes, %d as written), %d bytes stored"
      % (len(others), len(groups), len(used), sum(map(len, sources.values())), read_bytes, os.path.getsize(dest)))
EOF
# The archive alone must make the same dictionaries: its tables in a fresh
# directory, each dictionary compiled from its sources there by this build's
# espeak-ng, as `--compile` does, checked against the manifest.
VERIFY="$BUILD/verify"
python3 -I -c 'import sys, zipfile; zipfile.ZipFile(sys.argv[1]).extractall(sys.argv[2])' "$BUILD/espeak-ng-data.zip" "$VERIFY"
while read -r name hash size _; do
  (cd "$VERIFY/dictsource" && ESPEAK_DATA_PATH="$VERIFY" "$BUILD/src/espeak-ng" --compile="$name" > /dev/null 2>&1) ||
    { echo "::error::eSpeak NG could not compile $name from the archive's sources"; exit 1; }
  got=$(sha256sum "$VERIFY/espeak-ng-data/${name}_dict" | cut -d' ' -f1)
  [ "$got" = "$hash" ] || { echo "::error::$name compiled from the archive differs from the build's"; exit 1; }
done < "$VERIFY/dictsource/manifest"
echo "every dictionary compiled from the archive's sources matches the build's"
xz -T1 -c --format=xz --check=crc64 --lzma2=preset=9e,dict=8MiB,lc=4,pb=0 "$BUILD/espeak-ng-data.zip" > "$ZIP.tmp"
mv "$ZIP.tmp" "$ZIP"
echo "espeak-ng-data.zip.xz: $(wc -c < "$ZIP") bytes"
echo "$COMMIT" > "$OUT/espeak-ng-data.version"
echo "$RECIPE" > "$RECIPE_FILE"
