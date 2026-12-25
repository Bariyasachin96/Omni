#!/usr/bin/env bash
# THE SETTERS' GATE (2026-12-25).
#
# Two halves. The first is here: the fake JNI's throw slot, proven on its own,
# because every one of the four setters can REFUSE a call and a harness that
# cannot observe a refusal cannot tell a port that throws from a port that
# silently accepts. The second -- the four setters' state, core against port --
# comes next; it needs the core built with fakejni, which needs the CLD2 sources
# in the link, and it is not in this file yet.
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-setters
JAVA_HOME=${JAVA_HOME:-/workspace/jdk}
rm -rf "$WORK"; mkdir -p "$WORK"

echo "1/1  the fake JNI's throw slot (g++)"
g++ -std=c++17 -O1 -I"$ROOT/tools/pgo" -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/linux" \
    -o "$WORK/throwcheck" "$HERE/cpp/throwcheck.cpp"
"$WORK/throwcheck"
