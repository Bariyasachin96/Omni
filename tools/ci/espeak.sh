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
#    are STORED, compressed whole with xz (LZMA2). The app unpacks it into its
#    own files the first time a Piper voice speaks, with the same ZipInputStream
#    as before, reading through XZ for Java's XZInputStream (owner, 2026-12-11:
#    "file size bhi kam ho"): 9,168,606 bytes as the zopfli zip, 7,165,244 as
#    this -- 2.0 MB less in every APK, the same 373 files byte for byte.
#
# Reproducible: files in a fixed order with one fixed timestamp, and xz run on
# one thread with fixed options, so the same commit always gives the same bytes.
# The order is the other files, then the dictionaries, each group by size and
# then by name, so dictionaries of a size sit together; with lc=4 and pb=0 (the
# literal coder reads more of the byte before, and no 4-byte alignment) that is
# 97,780 bytes less than names in order at xz's defaults (2026-12-11, measured:
# lc=4 -27,696, pb=0 -22,460, both -49,816, plus the order -97,780 in all). The
# dictionary stays 8 MiB, which the decoder holds while it unpacks, once: one
# as large as the data (24 MiB) saves 33 KB more for 16 MiB more memory.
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
RECIPE="stored zip, other files then dictionaries by size; xz preset=9e,dict=8MiB,lc=4,pb=0"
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
python3 -I - "$BUILD" "$BUILD/espeak-ng-data.zip" <<'EOF'
import os, sys, zipfile
build, dest = sys.argv[1], sys.argv[2]
root = os.path.join(build, "espeak-ng-data")
names = []
for dirpath, dirnames, filenames in os.walk(root):
    dirnames.sort()
    for f in sorted(filenames):
        full = os.path.join(dirpath, f)
        names.append(os.path.relpath(full, build))
# The other files first, then the dictionaries; by size, then name.
names.sort(key=lambda n: (n.endswith("_dict"), os.path.getsize(os.path.join(build, n)), n))
with zipfile.ZipFile(dest, "w", zipfile.ZIP_STORED) as z:
    for name in names:
        info = zipfile.ZipInfo(name, date_time=(2026, 1, 1, 0, 0, 0))
        info.compress_type = zipfile.ZIP_STORED
        info.external_attr = 0o644 << 16
        with open(os.path.join(build, name), "rb") as fh:
            z.writestr(info, fh.read())
print("espeak-ng-data.zip: %d files, %d bytes stored" % (len(names), os.path.getsize(dest)))
EOF
xz -T1 -c --format=xz --check=crc64 --lzma2=preset=9e,dict=8MiB,lc=4,pb=0 "$BUILD/espeak-ng-data.zip" > "$ZIP.tmp"
mv "$ZIP.tmp" "$ZIP"
echo "espeak-ng-data.zip.xz: $(wc -c < "$ZIP") bytes"
echo "$COMMIT" > "$OUT/espeak-ng-data.version"
echo "$RECIPE" > "$RECIPE_FILE"
