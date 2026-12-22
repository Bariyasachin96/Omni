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
# 3. Hands the built data to tools/ci/espeak-data.py, which writes what the APK
#    carries and what a voice download fetches (owner, 2026-12-22: "नहीं नहीं नहीं,
#    डेटा हमें ऐप में नहीं रखना है"):
#      app/espeak/assets/piper/espeak-ng-core.zip.xz     the tables every language
#          shares (phondata, phontab, phonindex, intonations, phondata-manifest)
#          and the voice variants -- 304,080 bytes, a stored zip compressed whole
#          with xz, unpacked once on the phone (PiperEngine.unpackCore). They are
#          eSpeak NG's own build products, absent from its repository, and eSpeak
#          cannot start without them: the one part that cannot leave the APK.
#      app/espeak/assets/piper/espeak-languages.txt.xz   the catalogue: per language
#          its language file, its dictionary, that dictionary's SHA-256 and size as
#          this build compiled it, and per downloadable file its path in eSpeak
#          NG's repository with its SHA-256 and size (24,960 bytes, 146 languages).
#      app/espeak/assets/piper/espeak-ng-data.version    the eSpeak NG commit.
#    The rest of the data -- 143 language files and 118 dictionaries as their
#    sources, 4,398,932 bytes of the 4,703,012 the whole archive took -- is no
#    longer in the APK: a voice download fetches its language's files from
#    eSpeak NG's own repository at this commit, checks each against the catalogue,
#    and compiles the dictionary on the phone (PiperEngine.ensureLanguage).
#    English's dictionary comes with every language: eSpeak switches language per
#    clause when that language's dictionary is present, so without it an English
#    word inside a Hindi sentence is dropped (measured; docs/INVARIANTS.md).
#
# What this script proves before anything ships (espeak-data.py, both fatal):
#   * every dictionary compiled from eSpeak NG's REPOSITORY sources -- the bytes
#     the phone downloads -- is this build's dictionary, byte for byte (118 of 118);
#   * every language, given only the core, its own language file, its dictionary
#     and English's, speaks: 146 of 146, and the 40 with a sentence in
#     app/src/main/assets/piper/test_sentences.tsv speak exactly what the full
#     data speaks.
#
# Reproducible: files in a fixed order with one fixed timestamp, and xz run on
# one thread with fixed options, so the same commit always gives the same bytes.
# Used by all three CI jobs and by tools/bootstrap.sh. Every network step has its
# own timeout and three tries.
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
COMMIT=724808c5a83f9ef95fdd0db886ba7ba537ff224a
SRC="$ROOT/app/src/main/cpp/espeak_src"
OUT="$ROOT/app/espeak/assets/piper"
CORE="$OUT/espeak-ng-core.zip.xz"
CATALOG="$OUT/espeak-languages.txt.xz"
# How the data is packed, beside the eSpeak commit: a change to either builds it
# again. Kept OUTSIDE the assets folder, so the APK never carries it, and apart
# from espeak-ng-data.version, which the app reads to know when to unpack again.
RECIPE="core: tables and voices by size then name, xz preset=9e,dict=8MiB,lc=4,pb=0; catalogue: L lines by code, F lines by path"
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

# The whole-data archives of the builds before 2026-12-22 must not ship beside the
# core one.
rm -f "$OUT/espeak-ng-data.zip" "$OUT/espeak-ng-data.zip.xz"
if [ -f "$CORE" ] && [ -f "$CATALOG" ] && [ "$(cat "$OUT/espeak-ng-data.version" 2>/dev/null)" = "$COMMIT" ] \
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
EV_TEST_SENTENCES="$ROOT/app/src/main/assets/piper/test_sentences.tsv" \
  python3 -I "$ROOT/tools/ci/espeak-data.py" "$BUILD" "$SRC" "$OUT" "$COMMIT"
echo "$COMMIT" > "$OUT/espeak-ng-data.version"
echo "$RECIPE" > "$RECIPE_FILE"
ls -l "$CORE" "$CATALOG" "$OUT/espeak-ng-data.version"
