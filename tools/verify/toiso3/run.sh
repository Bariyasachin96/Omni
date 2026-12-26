#!/usr/bin/env bash
# iso3OfCode (IsoCodes.kt) remembers its answers (owner, 2026-10-01). Lifts the
# real function, its uncached body and localeOf, and checks, over every ISO
# code, every two-letter string, odd inputs and random strings, from four
# threads at once:
#   * the cached answer against the uncached one, and
#   * both against the function it replaced -- SharedPrefsManager.toIso3 of
#     REF (default 7d8649e, the last commit that had that class), so moving it
#     out of the old class changed no answer, and
#   * localeOf's two methods against each other -- Locale.of, which a phone on
#     Android 16+ uses, and the constructor older phones use -- over every
#     language, country and variant shape the app meets: the same Locale.
# The Android version is a stub here (Sdk.INT), so both branches of the REAL
# localeOf run on this JVM.
#   EV_NEG=fold     the new function forgets to fold "hak" to "zho" (must be caught)
#   EV_NEG=locale   the Android 16 branch upper-cases the variant (must be caught)
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
SRC=$ROOT/app/src/main/java/com/sachinbaria/easyvoice
REF=${1:-7d8649e}
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-toiso3
. "$HERE/../libjar.sh"; COLL=$(lib_collection)  # iso3OfCode's LruCache
rm -rf "$WORK"; mkdir -p "$WORK"
git -C "$ROOT" show "$REF:app/src/main/java/com/sachinbaria/easyvoice/SharedPrefsManager.kt" > "$WORK/old.kt"
python3 - "$SRC" "$WORK/old.kt" "$WORK/Check.kt" "$HERE/Driver.kt" "${EV_NEG:-}" <<'PY'
import re, sys
src, old, out, drv, neg = sys.argv[1:6]
iso = open(src + "/IsoCodes.kt", encoding="utf-8").read()
if neg == "fold":
    a = '"cmn", "lzh", "gan", "hak" -> "zho"'; assert a in iso; iso = iso.replace(a, '"cmn", "lzh", "gan" -> "zho"')
elif neg == "locale":
    a = 'Locale.of(language, country, variant)'; assert a in iso; iso = iso.replace(a, 'Locale.of(language, country, variant.uppercase())')
elif neg: sys.exit("unknown EV_NEG " + neg)
# Locale.of IS JAVA 19+, AND THIS HARNESS RUNS ON THE JVM (2026-12-23, CI health). Same reasoning as
# chunkiso3: the app reaches Locale.of only on SDK 36+, the lifted code is compiled and RUN against the JDK's
# Locale, and the gate says JDK 17 - where Locale.of does not exist. android.jar cannot be the target because
# it cannot run. Locale.of is the documented equivalent of the constructor, so the call is routed through a
# shim with the same signature, named so it is not mistaken for the app's own call. The "locale" negative above
# still changes the ARGUMENT it is given, so that case still differs from the app.
assert "Locale.of(" in iso
iso = iso.replace("Locale.of(", "jvmLocale(")
a = "android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.BAKLAVA"
assert a in iso; iso = iso.replace(a, "Sdk.INT >= 36")
k = iso.index("fun localeOf(")
# THE FOLD IS A MEMBER OF object IsoCodes NOW (2026-12-25), because the four call sites qualify it as
# IsoCodes.foldChinese and a top-level function cannot be reached that way. The lift below starts at
# `fun localeOf(`, which sits OUTSIDE the object, so the member is pulled out by name and re-emitted
# here as a top-level function - the driver calls it unqualified, as the four old copies did, and a
# lift that silently stopped carrying it would leave the fold table passing over nothing.
_f = re.search(r"^[ \t]*fun foldChinese\(.*$", iso, re.M)
assert _f, "IsoCodes.kt has no foldChinese to lift"
fold = _f.group(0).strip()
# ...and the one caller inside the lifted slice names the object, which is not lifted either, so the
# qualifier comes off in the copy. Two lines, both mechanical: nothing about what is compared changes.
tail = iso[k:].replace("IsoCodes.foldChinese(", "foldChinese(")
sp = open(old, encoding="utf-8").read()
i = sp.index("    companion object {"); j = sp.index("\n    }\n", i) + 7
open(out, "w", encoding="utf-8").write(
    "import java.util.Locale\nobject Sdk { @Volatile var INT = 36 }\n"
    "fun jvmLocale(language: String, country: String, variant: String): Locale = Locale(language, country, variant)\n"
    + tail + "\n" + fold + "\nclass Old {\n" + sp[i:j] + "}\n" + open(drv, encoding="utf-8").read())
PY
"$KOTLINC" -nowarn -jvm-target 17 -cp "$COLL" "$WORK/Check.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v '^warning' || true
[ -f "$WORK/check.jar" ] || { echo "did not compile"; exit 1; }
# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

# `|| true`: the driver exits non-zero when it has found a difference, which is exactly what a
# negative run is supposed to produce; the gate below reads its output, not its status.
out=$(java -cp "$WORK/check.jar:$COLL" CheckKt 2>&1 | grep -v JAVA_TOOL || true)
printf '%s\n' "$out"
# THE FOLD TABLE IS A GATE (2026-12-25): the four hand-written copies outside IsoCodes.kt
# were folded into iso3OfCode, so "the old form and the new answer agree" must be printed.
# THE CUT IS GATED TOO (2026-12-26). iso3OfCode now cuts a tag at its first '-' / '_' the way the core's
# toIso3 did, so its answers differ from the old class's on exactly those inputs and on nothing else. The
# driver counts the two separately; this gate requires the second count to be zero AND the first to be
# non-zero - so removing the cut is a red, and widening it is a red. Before this, the harness printed
# "155856 DIFFER" and still said ALL PASS, because it only ever looked at the fold line: a gate that
# cannot see its own subject.
if printf '%s\n' "$out" | grep -q "FOLD IDENTICAL"; then ok=1; else ok=0; fi
cut=$(printf '%s\n' "$out" | sed -n 's/^the cut: \([0-9][0-9]*\) calls where.*$/\1/p' | head -1)
if printf '%s\n' "$out" | grep -q "old class: IDENTICAL" && [ -n "$cut" ] && [ "$cut" -gt 0 ]; then ok=1; else ok=0; fi
if [ -n "${EV_NEG:-}" ]; then
  if [ "$ok" = 0 ]; then echo "EV_NEG=$EV_NEG breaks it as it should"; exit 0; fi
  echo "EV_NEG=$EV_NEG PASSED -- the harness does not see this"; exit 1
fi
[ "$ok" = 1 ] || { echo "FAILED: the fold table differs, or the cut is not there / has grown (see the two lines above: 'old class:' and 'the cut:')"; exit 1; }
echo "ALL PASS"
