#!/usr/bin/env bash
# THE CHECK'S OWN CONTROL (2026-12-24, CI health). A diff-time check that has never been seen to fail
# is not a check, so this builds a throwaway repository, breaks it in the way the check exists for,
# and requires the check to say so - then requires it to pass on the fixed tree and on a deletion
# that was never a branch body. Run by .github/workflows/absorbed-statements.yml before the real check.
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
CHECK="$HERE/absorbed.py"
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT
cd "$WORK"
git init -q .
git config user.email ci@local
git config user.name ci

fails=0
say() { printf '%s\n' "$*"; }

# A tree with a bodyless header whose body is a log call, and a statement under it that is NOT in the branch.
cat > A.kt <<'KT'
fun a(x: Int) {
    if (x != 0)
        EasyVoiceLogger.error(TAG, "reload failed")
    espeakVoiceSet = null
}
fun b() {
    if (flag) {
        EasyVoiceLogger.error(TAG, "inside a block")
    }
    other()
}
KT
git add -A && git commit -qm base
BASE=$(git rev-parse HEAD)

# 1. THE DAMAGE: the log call deleted, the header left behind. The check must fail.
cat > A.kt <<'KT'
fun a(x: Int) {
    if (x != 0)
    espeakVoiceSet = null
}
fun b() {
    if (flag) {
    }
    other()
}
KT
git commit -aqm absorbed
HEAD1=$(git rev-parse HEAD)
if python3 "$CHECK" "$BASE" "$HEAD1" >out.txt 2>&1; then
  say "SELFTEST FAIL: the check passed on a deletion that moved a statement into a branch"
  cat out.txt; fails=$((fails+1))
else
  grep -q 'ABSORBED' out.txt || { say "SELFTEST FAIL: it failed but named no site"; cat out.txt; fails=$((fails+1)); }
  grep -q 'espeakVoiceSet = null' out.txt || { say "SELFTEST FAIL: it did not name the absorbed statement"; cat out.txt; fails=$((fails+1)); }
fi

# 2. THE FIX: the header goes with the body. The check must pass.
git checkout -q "$BASE" -- A.kt
cat > A.kt <<'KT'
fun a(x: Int) {
    espeakVoiceSet = null
}
fun b() {
    if (flag) {
    }
    other()
}
KT
git commit -aqm fixed
HEAD2=$(git rev-parse HEAD)
if ! python3 "$CHECK" "$BASE" "$HEAD2" >out.txt 2>&1; then
  say "SELFTEST FAIL: the check failed on a tree where the header went with the body"; cat out.txt; fails=$((fails+1))
fi

# 3. A DELETION INSIDE A BRACED BLOCK is not this defect and must not be flagged.
git checkout -q "$BASE" -- A.kt
cat > A.kt <<'KT'
fun a(x: Int) {
    if (x != 0) {
    }
    espeakVoiceSet = null
}
fun b() {
    if (flag) {
    }
    other()
}
KT
git commit -aqm braced
HEAD3=$(git rev-parse HEAD)
if ! python3 "$CHECK" "$BASE" "$HEAD3" >out.txt 2>&1; then
  say "SELFTEST FAIL: a deletion inside a braced block was reported as an absorbed statement"
  cat out.txt; fails=$((fails+1))
fi

# 4. THE HEADER AND ITS LOG ON ONE LINE, the shape a hand sweep missed on 2026-12-24.
git checkout -q "$BASE" -- A.kt
cat > A.kt <<'KT'
fun a(x: Int) {
    if (x != 0)
        EasyVoiceLogger.error(TAG, "reload failed")
    espeakVoiceSet = null
}
fun b() {
    if (flag) {
        EasyVoiceLogger.error(TAG, "inside a block")
    }
    other()
}
fun c(voices: List<V>) {
    for (v in voices) EasyVoiceLogger.debug(TAG) { " -" + v }
    list.addAll(voices)
}
KT
git commit -aqm oneline-header-base
BASE2=$(git rev-parse HEAD)
cat > A.kt <<'KT'
fun a(x: Int) {
    if (x != 0)
        EasyVoiceLogger.error(TAG, "reload failed")
    espeakVoiceSet = null
}
fun b() {
    if (flag) {
        EasyVoiceLogger.error(TAG, "inside a block")
    }
    other()
}
fun c(voices: List<V>) {
    for (v in voices) 
    list.addAll(voices)
}
KT
git commit -aqm oneline-header
HEAD4=$(git rev-parse HEAD)
if python3 "$CHECK" "$BASE2" "$HEAD4" >out.txt 2>&1; then
  say "SELFTEST FAIL: the header-and-log-on-one-line shape was not caught"; cat out.txt; fails=$((fails+1))
else
  grep -q 'list.addAll(voices)' out.txt || { say "SELFTEST FAIL: it failed but did not name the absorbed statement for that shape"; cat out.txt; fails=$((fails+1)); }
fi

if [ "$fails" -ne 0 ]; then
  say "absorbed selftest: $fails FAILED"
  exit 1
fi
say "absorbed selftest: all four shapes behave (1 caught, 2 and 3 clean, 4 caught)"
