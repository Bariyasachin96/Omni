#!/usr/bin/env bash
# EngineFinder.knownVoice (owner 2026-11-20: named voices from a map, one Voice
# per voice) against REF's walk (default HEAD): for random scan results --
# names in mixed case, repeated, non-ASCII -- and random asks, the same voice
# or none, and the same object again until the scan result is replaced.
# EV_NEG=exact|lastwins|stale break the new lookup and must FAIL.
set -euo pipefail
REF=${1:-6f96d7c}; N=${2:-20000}   # 6f96d7c: the last commit with the walk
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-knownvoice${EV_NEG:+-$EV_NEG}
rm -rf "$WORK"; mkdir -p "$WORK"
SRC=app/src/main/java/com/sachinbaria/easyvoice
git -C "$ROOT" show "$REF:$SRC/EngineFinder.kt" > "$WORK/OldEngineFinder.kt"
python3 - "$WORK/OldEngineFinder.kt" "$ROOT/$SRC/EngineFinder.kt" "$WORK" "${EV_NEG:-}" <<'PY'
import sys
old_src, new_src, work, neg = sys.argv[1:5]
def block(text, start):
    i = text.index(start); j = text.index("{", i); d = 0
    while True:
        c = text[j]
        if c == "{": d += 1
        elif c == "}":
            d -= 1
            if d == 0: return text[i:j+1]
        j += 1
def line(text, start):
    i = text.index(start); return text[i:text.index("\n", i)]
o = open(old_src, encoding="utf-8").read(); n = open(new_src, encoding="utf-8").read()
old_part = line(o, "@Volatile @JvmStatic var knownVoices") + "\n" + block(o, "@JvmStatic fun knownVoice(")
i = n.index("@Volatile private var voiceByName")
new_part = line(n, "@Volatile @JvmStatic var knownVoices") + "\n" + n[i:n.index("\n", n.index("@JvmStatic fun knownVoice(", i))] + "\n"
new_part = line(n, "@Volatile @JvmStatic var knownVoices") + "\n" + n[i:n.index("@JvmStatic fun knownVoice(", i)] + block(n, "@JvmStatic fun knownVoice(") + "\n"
orig = new_part
if neg == "exact": new_part = new_part.replace("java.util.TreeMap<String, android.speech.tts.Voice>(String.CASE_INSENSITIVE_ORDER)", "java.util.TreeMap<String, android.speech.tts.Voice>()")
elif neg == "lastwins": new_part = new_part.replace("if (!map.containsKey(saved.name)) map[saved.name] =", "map[saved.name] =")
elif neg == "stale": new_part = new_part.replace("voiceByName?.takeIf { it.first === known }", "voiceByName")
elif neg: sys.exit("unknown EV_NEG " + neg)
if neg and new_part == orig: sys.exit("EV_NEG=" + neg + " changed nothing")
# String.CASE_INSENSITIVE_ORDER as Android's libcore writes it (see scanmerge/run.sh).
new_part = new_part.replace("String.CASE_INSENSITIVE_ORDER", "AndroidCaseInsensitiveOrder")
ANDROID_ORDER = """
val AndroidCaseInsensitiveOrder: Comparator<String> = Comparator { s1, s2 ->
    val n1 = s1.length; val n2 = s2.length; val min = Math.min(n1, n2)
    var i = 0; var out = 0
    while (i < min) {
        var c1 = s1[i]; var c2 = s2[i]
        if (c1 != c2) {
            c1 = Character.toUpperCase(c1); c2 = Character.toUpperCase(c2)
            if (c1 != c2) {
                c1 = Character.toLowerCase(c1); c2 = Character.toLowerCase(c2)
                if (c1 != c2) { out = c1 - c2; break }
            }
        }
        i++
    }
    if (i < min) out else n1 - n2
}
"""
with open(work + "/Lifted.kt", "w", encoding="utf-8") as f:
    f.write(ANDROID_ORDER + "object Old {\n" + old_part + "\n}\nobject New {\n" + new_part + "\n}\n")
PY
cat > "$WORK/Voice.kt" <<'K'
package android.speech.tts
class Voice(val name: String, val locale: java.util.Locale, val quality: Int, val latency: Int, val isNetworkConnectionRequired: Boolean, val features: Set<String>)
K
cat "$WORK/Lifted.kt" "$HERE/Driver.kt" > "$WORK/Check.kt"
"$KOTLINC" -nowarn -jvm-target 17 "$WORK/Voice.kt" "$WORK/Check.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v -e '^warning' -e 'Picked up' || true
[ -f "$WORK/check.jar" ] || { echo "did not compile"; exit 1; }
# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

java -cp "$WORK/check.jar" CheckKt "$N" 2>&1 | grep -v -e JAVA_TOOL -e 'Picked up'
