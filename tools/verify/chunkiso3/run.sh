#!/usr/bin/env bash
# TextChunk.iso3() (owner, 2026-10-06) remembers iso3OfCode(lang) per chunk.
# Lifts the REAL TextChunk and IsoCodes.kt's iso3OfCode machinery and checks
# iso3() against the uncached conversion while chunks are read again and
# again, have their language reassigned, and are shared between threads.
#   EV_NEG=nokey   the memo ignores a reassigned language (must be caught)
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
SRC=$ROOT/app/src/main/java/com/sachinbaria/easyvoice
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-chunkiso3
. "$HERE/../libjar.sh"; COLL=$(lib_collection)  # iso3OfCode's LruCache
rm -rf "$WORK"; mkdir -p "$WORK"
python3 - "$SRC" "$WORK/Check.kt" "$HERE/Driver.kt" "${EV_NEG:-}" <<'PY'
import sys
src, out, drv, neg = sys.argv[1:5]
svc = open(src + "/EasyVoiceTtsService.kt", encoding="utf-8").read()
i = svc.index("data class TextChunk("); j = svc.index("\n}\n", i) + 3
chunk = svc[i:j]
if neg == "nokey":
    a = "if (memo != null && memo.first == l) return memo.second"
    assert a in chunk; chunk = chunk.replace(a, "if (memo != null) return memo.second")
elif neg: sys.exit("unknown EV_NEG " + neg)
iso = open(src + "/IsoCodes.kt", encoding="utf-8").read()
# The Android version is a stub here: localeOf takes the Android 16 branch.
a = "android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.BAKLAVA"
assert a in iso; iso = iso.replace(a, "Sdk.INT >= 36")
# Locale.of IS JAVA 19+, AND THIS HARNESS RUNS ON THE JVM (2026-12-23, CI health). The app reaches Locale.of
# only on SDK 36+, but the lifted code is COMPILED AND RUN here against the JDK's Locale, and the gate says it
# needs JDK 17 - where Locale.of does not exist, so the whole harness would not compile on any machine older
# than CI's. Compiling against android.jar is not the answer: it cannot RUN (every method in it throws), and
# this harness's whole job is to run. Locale.of is the documented equivalent of the constructor, so the lifted
# line is routed through a shim with the same signature and the same behaviour, named so nobody mistakes it
# for the app's call.
assert "Locale.of(language, country, variant)" in iso
iso = iso.replace("Locale.of(language, country, variant)", "jvmLocale(language, country, variant)")
n = iso.index("fun localeOf(")
SHIM = ("import java.util.Locale\nobject Sdk { @Volatile var INT = 36 }\n"
        "fun jvmLocale(language: String, country: String, variant: String): Locale = Locale(language, country, variant)\n")
# THE OBJECT THE LIFTED CODE NAMES (2026-12-25, run 51662627143). This slices IsoCodes.kt from fun localeOf( to the end,
# which deliberately drops the `object IsoCodes {` wrapper so the functions are top-level here. That held while nothing
# referred to the object by name; since foldChinese moved inside it, the lifted TextChunk calls IsoCodes.foldChinese(...)
# and there was no IsoCodes in this file at all - "Check.kt:38:12: unresolved reference 'IsoCodes'". So the one member the
# lifted code names is carried in an object of the same name, as the app writes it, and the slice is left alone.
import re as _re
_fold = _re.search(r"(?m)^    fun foldChinese\(.*$", iso)
assert _fold, "IsoCodes.foldChinese is gone from the app - this harness must be told what replaced it"
ISO_OBJECT = "object IsoCodes {\n" + _fold.group(0) + "\n}\n"
open(out, "w", encoding="utf-8").write(SHIM + ISO_OBJECT + chunk +
    iso[n:] + "\n" + open(drv, encoding="utf-8").read())
PY
"$KOTLINC" -nowarn -jvm-target 17 -cp "$COLL" "$WORK/Check.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v '^warning' || true
[ -f "$WORK/check.jar" ] || { echo "did not compile"; exit 1; }
# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

java -cp "$WORK/check.jar:$COLL" CheckKt 2>&1 | grep -v JAVA_TOOL
