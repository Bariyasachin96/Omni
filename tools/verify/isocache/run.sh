#!/usr/bin/env bash
# IsoCodes' Locale cache (cachedIso3Language / cachedIso3Country, owner
# 2026-11-20) against Locale's own getters: for every JVM locale, synthetic ones
# (three-letter and numeric regions, empty and unknown codes, scripts,
# variants, extensions) and random tags, asked again and again from 4 threads,
# the cache answers what the getter answers -- the same code, or a throw where
# the getter throws. The lifted code is the tree's. EV_NEG=nothrow|langkey
# break it and must FAIL.
set -euo pipefail
N=${1:-200000}
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
. "$ROOT/tools/verify/libjar.sh"
COLL=$(lib_collection)
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-isocache${EV_NEG:+-$EV_NEG}
rm -rf "$WORK"; mkdir -p "$WORK"
python3 - "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/IsoCodes.kt" "$WORK/Cache.kt" "${EV_NEG:-}" <<'PY'
import sys
src, out, neg = sys.argv[1:4]
s = open(src, encoding="utf-8").read()
block = s[s.index("private const val NO_CODE"):]
orig = block
if neg == "nothrow":
    block = block.replace('?: throw java.util.MissingResourceException("no 3-letter language code for " + language, "Locale", language)', '?: ""')
elif neg == "langkey":
    block = block.replace("fun Locale.cachedIso3Country(): String = (iso3CountryCache[this]", "fun Locale.cachedIso3Country(): String = (iso3CountryCache[Locale(\"\", country.take(1))]")
elif neg:
    sys.exit("unknown EV_NEG " + neg)
if neg and block == orig:
    sys.exit("EV_NEG=" + neg + " changed nothing")
open(out, "w", encoding="utf-8").write("import java.util.Locale\n" + block + "\n")
PY
cat "$WORK/Cache.kt" "$HERE/Driver.kt" > "$WORK/Check.kt"
"$KOTLINC" -nowarn -jvm-target 17 -cp "$COLL" "$WORK/Check.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v -e '^warning' -e 'Picked up' || true
[ -f "$WORK/check.jar" ] || { echo "did not compile"; exit 1; }
# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

java -cp "$WORK/check.jar:$COLL" CheckKt "$N" 2>&1 | grep -v -e JAVA_TOOL -e 'Picked up'
