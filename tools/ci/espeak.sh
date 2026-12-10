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
# 3. Writes app/espeak/assets/piper/espeak-ng-data.zip (gitignored), which
#    app/build.gradle.kts adds to the app's assets. The app unpacks it into its
#    own files the first time a Piper voice speaks.
#
# The zip is reproducible: files in sorted order with one fixed timestamp, so
# the same commit always gives the same bytes. Used by all three CI jobs and by
# tools/bootstrap.sh. Every network step has its own timeout and three tries.
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
COMMIT=724808c5a83f9ef95fdd0db886ba7ba537ff224a
SRC="$ROOT/app/src/main/cpp/espeak_src"
OUT="$ROOT/app/espeak/assets/piper"
ZIP="$OUT/espeak-ng-data.zip"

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

if [ -f "$ZIP" ] && [ "$(cat "$OUT/espeak-ng-data.version" 2>/dev/null)" = "$COMMIT" ]; then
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

mkdir -p "$OUT"
python3 -I - "$BUILD" "$ZIP" <<'EOF'
import os, sys, zipfile
build, dest = sys.argv[1], sys.argv[2]
root = os.path.join(build, "espeak-ng-data")
names = []
for dirpath, dirnames, filenames in os.walk(root):
    dirnames.sort()
    for f in sorted(filenames):
        full = os.path.join(dirpath, f)
        names.append(os.path.relpath(full, build))
names.sort()
tmp = dest + ".tmp"
with zipfile.ZipFile(tmp, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as z:
    for name in names:
        info = zipfile.ZipInfo(name, date_time=(2026, 1, 1, 0, 0, 0))
        info.compress_type = zipfile.ZIP_DEFLATED
        info.external_attr = 0o644 << 16
        with open(os.path.join(build, name), "rb") as fh:
            z.writestr(info, fh.read(), compresslevel=9)
os.replace(tmp, dest)
print("espeak-ng-data.zip: %d files, %d bytes" % (len(names), os.path.getsize(dest)))
EOF
# THE RELEASE'S DATA, RECOMPRESSED WITH ZOPFLI (owner, 2026-12-10: "file size bhi
# kam ho"). EV_ESPEAK_ZOPFLI=1 (CI's build job) has AdvanceCOMP's advzip rewrite
# every entry with zopfli: the same deflate format java.util.zip reads (the app
# unpacks it with ZipInputStream), 4.6% smaller -- 9,613,713 -> 9,168,606 bytes,
# measured; every one of the 373 entries unpacked by ZipInputStream identical --
# and deterministic, so the zip stays reproducible. About a minute. Without
# advzip the zlib zip above is kept and the run says so: a build is never lost to it.
if [ "${EV_ESPEAK_ZOPFLI:-}" = 1 ]; then
  if command -v advzip > /dev/null; then
    advzip --recompress --shrink-insane --iter 15 "$ZIP"
  else
    echo "::warning::advzip is missing; the eSpeak NG data keeps zlib's compression (about 445 KB larger)"
  fi
fi
echo "$COMMIT" > "$OUT/espeak-ng-data.version"
