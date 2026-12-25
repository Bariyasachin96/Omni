#!/usr/bin/env bash
# EVERY UNICODE SCRIPT THROUGH THE REAL DETECTOR, IN EVERY MODE (owner,
# 2026-10-16: "Unicode script mein kuchh chijen aisi hogi jo detect nahin hoti").
# One sample per script of the UCD the app is generated from goes through the
# core's real JNI entry points (main.cpp, around tools/pgo/fakejni.h) under the
# owner's set {hi, en, gu} and again with the script's own language enabled; the
# REAL IsoCodes then turns each answer into the language a voice is looked up by
# (Check.kt). Every script in use today (CLDR: UAX #31 Recommended or Limited_Use)
# must reach its CLDR language in mix and auto mode, and be non-Latin in dual.
#   run.sh             verdicts; exit 1 on any wrong script
#   EV_NEG=nofixed     the core without its fixed-slot languages  -> must FAIL
#   EV_NEG=noiso       IsoCodes without the script languages      -> must FAIL
#   EV_NEG=truncate    auto mode cutting the code to two letters  -> must FAIL
# Needs g++, a JDK, kotlinc (tools/bootstrap.sh) and the CLD2 clone.
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
CPP="$ROOT/app/src/main/cpp"
SRC="$ROOT/app/src/main/java/com/sachinbaria/easyvoice"
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-allscripts
JH=${JAVA_HOME:-$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")}
NEG=${EV_NEG:-}
[ -d "$CPP/cld2_src/internal" ] || { echo "clone CLD2 into app/src/main/cpp/cld2_src first"; exit 2; }
# The auto branch hands toIso3 the whole code (it drops a subtag itself).
if grep -q 'rawDetected.substring(0, 2)' "$SRC/EasyVoiceTtsService.kt"; then
  echo "FAILED: the auto branch cuts the detected code to two letters again"; exit 1; fi
INC="-I$JH/include -I$JH/include/linux -I$ROOT/tools/pgo -I$CPP/cld2_src/public -I$CPP/cld2_src/internal -I$CPP"
mkdir -p "$WORK/obj" "$WORK/neg"
compile() {
  local src=$1
  local obj="$WORK/obj/$(echo "$src" | md5sum | cut -c1-16).o"
  if [ ! -f "$obj" ] || [ "$src" -nt "$obj" ] || [ -n "$(find "$(dirname "$src")" -maxdepth 1 -name "*.h" -newer "$obj" -print -quit)" ]; then
    rm -f "$obj"
    g++ -c ${EV_CXXFLAGS:--O2} -std=c++17 -w -Wno-narrowing $INC -o "$obj" "$src" || { echo "compile failed: $src" >&2; exit 1; }
  fi
  echo "$obj"
}
core="$CPP/tts_engine_core.cpp"
if [ "$NEG" = nofixed ]; then
  python3 - "$core" "$WORK/neg/tts_engine_core.cpp" <<'PY'
import sys
s = open(sys.argv[1], encoding="utf-8").read()
# THE ANCHOR IS THE EXPRESSION, NOT THE ASSIGNMENT (2026-12-25). It was `lang = kUniFixedSlotLang[script - EV_FIXED_SLOT_FIRST];`,
# and the core now writes `return kUniFixedSlotLang[...];` - so the negative died on its own assert and proved nothing. The
# expression is what has to be there; whatever is done with its answer is the core's business.
a = "kUniFixedSlotLang[script - EV_FIXED_SLOT_FIRST]"
assert a in s, "EV_NEG=nofixed: the fixed-slot answer is not in tts_engine_core.cpp any more, so this negative is dead and must be re-pointed before it can prove anything"
out = s.replace(a, '"un"')
assert out != s
open(sys.argv[2], "w", encoding="utf-8").write(out)
PY
  cp "$CPP"/*.h "$WORK/neg/"; core="$WORK/neg/tts_engine_core.cpp"
fi
objs=""
for f in $(python3 "$ROOT/tools/verify/latency/sources.py" "$CPP"); do
  [ "$f" = "$CPP/tts_engine_core.cpp" ] && f=$core
  objs="$objs $(compile "$f")"; done
rm -f "$WORK/obj/main.o" "$WORK/probe"
g++ -c -O2 -std=c++17 -w $INC -o "$WORK/obj/main.o" "$HERE/main.cpp" || exit 1
g++ -o "$WORK/probe" "$WORK/obj/main.o" $objs -lpthread

# the Kotlin half: the real IsoCodes.kt and UnicodeTables.kt, as tools/verify/toiso3 lifts them
python3 - "$SRC" "$HERE/Check.kt" "$WORK/Check.kt" "$NEG" <<'PY'
import sys
src, drv, out, neg = sys.argv[1:5]
def body(name):
    t = open(src + "/" + name, encoding="utf-8").read()
    return t.split("\n", 1)[1] if t.startswith("package ") else t
iso = body("IsoCodes.kt")
a = "android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.BAKLAVA"
assert a in iso; iso = iso.replace(a, "true")
# Locale.of IS JAVA 19+, AND THIS HARNESS MUST COMPILE ON ANY JDK (2026-12-23).
# The SDK check above is replaced with `true`, so the BAKLAVA branch is exactly what
# this harness compiles - and `Locale.of` does not exist before Java 19, which is what
# stopped Check.kt compiling (Check.kt:345, unresolved reference). The three-argument
# constructor is the same call, not a stand-in: Java 19's own javadoc for Locale.of
# says it is equivalent to `new Locale(language, country, variant)`. So the branch is
# still the one under test, and it now compiles wherever the harness runs.
a = "Locale.of(language, country, variant)"
assert a in iso; iso = iso.replace(a, "Locale(language, country, variant)")
if neg == "noiso":
    a = "for (code in UnicodeTables.SCRIPT_LANGUAGES) {"
    assert a in iso; iso = iso.replace(a, "for (code in emptyArray<String>()) {")
text = body("UnicodeTables.kt") + "\n" + iso + "\n" + open(drv, encoding="utf-8").read()
imports = [l for l in text.split("\n") if l.startswith("import ")]
rest = [l for l in text.split("\n") if not l.startswith("import ")]
open(out, "w", encoding="utf-8").write("\n".join(sorted(set(imports)) + rest))
PY
rm -f "$WORK/check.jar"
# IsoCodes' caches are androidx.collection's LruCache (iso3OfCode since
# 2026-11-19, the Locale ISO3 cache since 2026-11-20): its JVM jar, at JVM 17
# because lruCache is inline and built for 11.
. "$ROOT/tools/verify/libjar.sh"; COLL=$(lib_collection)
"$KOTLINC" -nowarn -jvm-target 17 -cp "$COLL" "$WORK/Check.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v '^warning' || true
[ -f "$WORK/check.jar" ] || { echo "Check.kt did not compile"; exit 1; }

python3 -I "$HERE/texts.py" "$ROOT/tools/unicode/ucd" > "$WORK/scripts.tsv"
python3 -I "$HERE/langs.py" "$ROOT/tools/unicode/ucd" "$ROOT/tools/unicode/cldr" > "$WORK/langs.tsv"
# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

java -cp "$WORK/check.jar:$COLL" CheckKt prep "$WORK/langs.tsv" > "$WORK/own.tsv"
"$WORK/probe" "$WORK/scripts.tsv" "$WORK/own.tsv" > "$WORK/probe.txt"
[ -n "${EV_VERBOSE:-}" ] && cat "$WORK/probe.txt"
EV_NEG="$NEG" java -cp "$WORK/check.jar:$COLL" CheckKt check "$WORK/langs.tsv" "$WORK/probe.txt"
