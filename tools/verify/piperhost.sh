#!/usr/bin/env bash
# The Piper bridge (app/src/main/cpp/piper_bridge.c) and eSpeak NG built for THIS
# machine from the app's own CMakeLists.txt source list, kept in
# tools/.cache/piper-host and rebuilt when the eSpeak commit, the bridge,
# CMakeLists.txt or the compile driver change:
#   obj/*.o           eSpeak NG's objects (tools/verify/registernatives links them)
#   libpiperhost.so   the bridge + eSpeak NG, for a JVM (tools/verify/piper, espeakdata)
#   compile-dicts     tools/verify/espeakdicts.c on that library: the app's own
#                     dictionary compile, for tools/verify/espeaktree.sh. (It lived in
#                     tools/verify/espeakcompile until that harness was retired on
#                     2026-12-23; the driver itself is still needed, so it moved here
#                     as a shared file rather than going with the harness.)
# Prints the directory. (Moved here from tools/verify/piper/run.sh, 2026-12-16.)
set -euo pipefail
ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)
CACHE="$ROOT/tools/.cache/piper-host"
CPP="$ROOT/app/src/main/cpp"
ESRC="$CPP/espeak_src"
DRIVER="$ROOT/tools/verify/espeakdicts.c"
bash "$ROOT/tools/ci/espeak.sh" > /dev/null
STAMP="$(git -C "$ESRC" rev-parse HEAD) $(sha256sum "$CPP/piper_bridge.c" "$CPP/CMakeLists.txt" "$DRIVER" | sha256sum | cut -c1-16)"
if [ ! -s "$CACHE/libpiperhost.so" ] || [ ! -x "$CACHE/compile-dicts" ] || [ "$(cat "$CACHE/stamp" 2>/dev/null)" != "$STAMP" ]; then
  rm -rf "$CACHE/obj"
  mkdir -p "$CACHE/obj" "$CACHE/cfg"
  # glibc: <endian.h>, not bionic's <sys/endian.h>.
  printf '#define HAVE_MKSTEMP 1\n#define HAVE_NBTOOL_CONFIG_H 0\n#define HAVE_DECL_OPTRESET 0\n#define HAVE_SYS_ENDIAN_H 0\n#define HAVE_ISWBLANK 1\n#define USE_ASYNC 0\n#define USE_KLATT 0\n#define USE_LIBPCAUDIO 0\n#define USE_LIBSONIC 0\n#define USE_MBROLA 0\n#define USE_SPEECHPLAYER 0\n#define PACKAGE_VERSION "1.52.0.1"\n' > "$CACHE/cfg/config.h"
  sed -n '/add_library(espeakng STATIC/,/^)/p' "$CPP/CMakeLists.txt" | grep '\.c$' |
    sed -e "s|\${ESPEAK_LIB_DIR}|$ESRC/src/libespeak-ng|" -e "s|\${ESPEAK_UCD_DIR}|$ESRC/src/ucd-tools/src|" -e 's/^ *//' > "$CACHE/sources"
  [ "$(wc -l < "$CACHE/sources")" -ge 30 ] || { echo "piperhost.sh: could not read eSpeak's source list from CMakeLists.txt" >&2; exit 1; }
  JINC="$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")/include"
  xargs -P "$(nproc)" -I{} sh -c 'gcc -c -O2 -fPIC -fwrapv -w -DLIBESPEAK_NG_EXPORT=1 -DN_PATH_HOME=512 -DPATH_ESPEAK_DATA="\"/nonexistent\"" \
      -I"$0/cfg" -I"$1/src/include" -I"$1/src/include/compat" -I"$1/src/ucd-tools/src/include" "{}" -o "$0/obj/$(basename "{}" .c).o"' \
      "$CACHE" "$ESRC" < "$CACHE/sources"
  gcc -shared -fPIC -O2 -DLIBESPEAK_NG_EXPORT=1 -I"$JINC" -I"$JINC/linux" -I"$ESRC/src/include" \
      "$CPP/piper_bridge.c" "$CACHE"/obj/*.o -o "$CACHE/libpiperhost.so" -lm -lpthread
  gcc -O2 -w -I"$JINC" -I"$JINC/linux" "$DRIVER" -o "$CACHE/compile-dicts" -L"$CACHE" -lpiperhost -Wl,-rpath,"$CACHE"
  echo "$STAMP" > "$CACHE/stamp"
fi
echo "$CACHE"
