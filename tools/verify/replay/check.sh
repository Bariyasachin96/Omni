#!/usr/bin/env bash
# THE REPLAY: the eleven span functions, answered from the corpus, no CLD2.
#
#   tools/verify/replay/check.sh              every window
#   tools/verify/replay/check.sh nameRunAlone one window, by name
#   EV_COMPILE_ONLY=1 tools/verify/replay/check.sh   build, then stop
#
# WHAT THIS PROVES. record.sh recorded what CLD2 answered, and what the eleven
# span functions answered, for 1,728 cases. This builds the same core with the
# CLD2 boundary replaced by the corpus -- replay_shim_stub.cpp, with no libcld2
# linked at all -- runs the same 1,728 cases in the same order, and compares
# every one of the 57,024 function records.
#
# If they match, two things are true at once: the corpus holds every answer the
# span walk needs, and the stub is a faithful stand-in for the detector. That is
# exactly the condition a Kotlin port needs, because the port can then be run
# against recorded answers instead of against CLD2.
#
# The header is checked first: the corpus names the CLD2 commit and hashes every
# CLD2 source it was recorded from, and this refuses a corpus that was recorded
# from a different CLD2 than the tree it is being replayed in.
#
# A MISS IS A FAILURE. A lookup the corpus cannot answer is counted and named,
# never defaulted: a replay that invents UNKNOWN_LANGUAGE for a hole would look
# green while proving nothing.
set -euo pipefail

HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
CPP="$ROOT/app/src/main/cpp"
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-replay
CORPUS="$HERE/corpus/replay.corpus"
WINDOW=${1:-}
JH=${JAVA_HOME:-$(dirname "$(dirname "$(readlink -f "$(command -v javac 2>/dev/null || echo /tmp/jdk/bin/javac)")")")}

[ -d "$CPP/cld2_src/internal" ] || { echo "clone CLD2 into app/src/main/cpp/cld2_src first"; exit 2; }
[ -f "$CORPUS" ] || { echo "no corpus: run tools/verify/replay/record.sh first"; exit 2; }

mkdir -p "$WORK/obj"

# ---- the header must describe THIS tree -----------------------------------
if [ -z "${EV_SKIP_HEADER:-}" ]; then
  want=$(mktemp); got=$(mktemp)
  grep '^@' "$CORPUS" | grep -v '^@lang\|^@cases\|^@calls' > "$want"
  {
    echo "@format	1"
    echo "@cld2-commit	$(git -C "$CPP/cld2_src" rev-parse HEAD)"
    for f in $(cd "$CPP/cld2_src" && ls public/*.h internal/*.cc | sort); do
      echo "@cld2-source	$f	$(sha256sum "$CPP/cld2_src/$f" | cut -d' ' -f1)"
    done
    echo "@app-commit	$(git -C "$ROOT" rev-parse HEAD)"
  } > "$got"
  # app-commit and recorder are allowed to differ (the harness itself moves);
  # the CLD2 identity is not.
  if ! diff <(grep '@cld2' "$want") <(grep '@cld2' "$got") >/dev/null; then
    echo "FAILED: this corpus was recorded from a different CLD2 than the tree has"
    diff <(grep '@cld2' "$want") <(grep '@cld2' "$got") | head -5
    rm -f "$want" "$got"; exit 1
  fi
  rm -f "$want" "$got"
  echo "header  CLD2 $(git -C "$CPP/cld2_src" rev-parse --short HEAD), $(grep -c '^@cld2-source' "$CORPUS") sources hashed"
fi

# ---- build the stub arm ---------------------------------------------------
INC="-I$JH/include -I$JH/include/linux -I$ROOT/tools/pgo -I$CPP/cld2_src/public -I$CPP/cld2_src/internal -I$CPP -I$HERE"
CXXFLAGS=${EV_CXXFLAGS:--O1}

FAILED=0
compile() {
  local src=$1; shift
  local obj="$WORK/obj/$(echo "$src$*" | md5sum | cut -c1-16).o"
  if [ ! -f "$obj" ] || [ "$src" -nt "$obj" ]; then
    rm -f "$obj"
    g++ -c $CXXFLAGS -std=c++17 -w -Wno-narrowing $INC "$@" -o "$obj" "$src" \
      || { echo "compile failed: $src" >&2; FAILED=1; return 1; }
  fi
  echo "$obj"
}

# EV_CORE lets gate.sh point this at a deliberately broken copy; the default is
# the app's own core, which is what every real run uses.
CORE=${EV_CORE:-$CPP/tts_engine_core.cpp}
python3 "$HERE/mkcopy.py" "$CORE" "$HERE/expose.inc" "$WORK/core_stub.cpp"
objs="$(compile "$WORK/core_stub.cpp") $(compile "$HERE/replay_shim_stub.cpp") $(compile "$HERE/check.cpp")"
# NOTHING FROM libcld2 IS LINKED HERE, and that is the point of the build: the
# link below names the three objects above and nothing else.
[ "$FAILED" = 0 ] || { echo "build failed"; exit 1; }
g++ -o "$WORK/replay_check" $objs -lpthread

[ "${EV_COMPILE_ONLY:-0}" = 1 ] && { echo "compile only: built $WORK/replay_check"; exit 0; }

echo "replay  $(grep -c '^case	' "$CORPUS") cases, $(grep -c '^call	' "$CORPUS") recorded answers"
exec "$WORK/replay_check" "$CORPUS" ${WINDOW:+"$WINDOW"}
