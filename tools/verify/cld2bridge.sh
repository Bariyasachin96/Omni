#!/usr/bin/env bash
# Build the CLD2 bridge for the host, so a harness can call the real detector
# from the Kotlin side.
#   tools/verify/cld2bridge.sh [out.so]
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../.." && pwd)
CPP="$ROOT/app/src/main/cpp"
OUT=${1:-${TMPDIR:-/tmp}/libeasyvoice-host.so}
JH=${JAVA_HOME:-$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")}
[ -d "$CPP/cld2_src/internal" ] || { echo "clone CLD2 into app/src/main/cpp/cld2_src first"; exit 2; }
SRC=$(sed "s|^|$CPP/|" "$CPP/bridge/sources.txt" | tr "\n" " ")
g++ -O2 -std=c++17 -fPIC -shared -w \
    -I"$CPP/cld2_src/public" -I"$CPP/cld2_src/internal" \
    -I"$JH/include" -I"$JH/include/linux" \
    -o "$OUT" "$CPP/bridge/cld2_bridge.cpp" $SRC
echo "$OUT"
