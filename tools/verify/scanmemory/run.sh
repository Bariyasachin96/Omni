#!/usr/bin/env bash
# THE LAST SCAN, SAVED AND READ BACK (owner, 2026-11-19: "Ram mein le jaane
# layak"). Compiles the REAL ScanMemory.kt the way the app compiles it - with the
# kotlinx-serialization compiler plugin, against the json and core jars, both at the
# versions the catalog names (it was org.json until 2026-12-25, and the fetch for that
# jar went with it: a download nothing reads is the same as a check nothing runs) - and
# checks: every locale the JVM knows, the shapes TTS engines
# use (three-letter codes, voice-name variants, scripts) and random names come
# back equal; a second encode gives the same text (an unchanged result is not
# written again); anything this build did not write decodes to null and never
# throws.
#   run.sh [cases]   EV_NEG=noscript|noctor|nocatch breaks it on purpose (must FAIL)
set -euo pipefail
N=${1:-20000}
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-scanmemory${EV_NEG:+-$EV_NEG}
# THE SERIALIZATION PLUGIN AND ITS RUNTIME, AT THE VERSIONS THE BUILD USES (2026-12-25): ScanMemory
# is written by kotlinx-serialization now, so the harness must compile it the way the app does -
# with the compiler plugin, and against the json and core jars. Kotlin's version comes from the
# catalog, so the plugin cannot drift from the compiler that runs it.
KVER=$(sed -n 's/^kotlin *= *"\([^"]*\)".*/\1/p' "$ROOT/gradle/libs.versions.toml")
SVER=$(sed -n 's/^kotlinxSerialization *= *"\([^"]*\)".*/\1/p' "$ROOT/gradle/libs.versions.toml")
[ -n "$KVER" ] && [ -n "$SVER" ] || { echo "could not read kotlin/kotlinxSerialization from the catalog"; exit 1; }
PLUGIN=$ROOT/tools/.cache/kotlin-serialization-compiler-plugin-embeddable-$KVER.jar
SERJSON=$ROOT/tools/.cache/kotlinx-serialization-json-jvm-$SVER.jar
SERCORE=$ROOT/tools/.cache/kotlinx-serialization-core-jvm-$SVER.jar
for spec in "$PLUGIN|org/jetbrains/kotlin/kotlin-serialization-compiler-plugin-embeddable/$KVER/kotlin-serialization-compiler-plugin-embeddable-$KVER.jar" \
            "$SERJSON|org/jetbrains/kotlinx/kotlinx-serialization-json-jvm/$SVER/kotlinx-serialization-json-jvm-$SVER.jar" \
            "$SERCORE|org/jetbrains/kotlinx/kotlinx-serialization-core-jvm/$SVER/kotlinx-serialization-core-jvm-$SVER.jar"; do
  f=${spec%%|*}; rel=${spec#*|}
  [ -s "$f" ] || curl -sfL --retry 3 --retry-delay 2 --retry-connrefused --connect-timeout 20 -m 300 -o "$f" "https://repo1.maven.org/maven2/$rel" || { echo "could not fetch $(basename "$f")"; exit 1; }
done
rm -rf "$WORK"; mkdir -p "$WORK"
grep -v '^package ' "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/ScanMemory.kt" > "$WORK/M.kt"
case "${EV_NEG:-}" in
  noscript) sed -i 's/listOf(value.language, value.script, value.country, value.variant)/listOf(value.language, "", value.country, value.variant)/' "$WORK/M.kt"
            grep -q 'value.language, "", value.country' "$WORK/M.kt" || { echo "negative noscript changed nothing"; exit 1; } ;;
  noctor)   sed -i 's/            localeOf(language, country, variant)/            throw IllegalStateException("no constructor")/' "$WORK/M.kt" ;;
  nocatch)  sed -i 's/    } catch (_: Exception) { null }/    } finally { }/' "$WORK/M.kt" ;;
  "") ;;
  *) echo "unknown EV_NEG"; exit 1 ;;
esac
if [ -n "${EV_NEG:-}" ] && cmp -s "$WORK/M.kt" <(grep -v '^package ' "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/ScanMemory.kt"); then
  echo "EV_NEG=$EV_NEG changed nothing"; exit 1
fi
cat "$WORK/M.kt" "$HERE/Driver.kt" > "$WORK/Check.kt"
"$KOTLINC" -nowarn -Xplugin="$PLUGIN" -cp "$SERJSON:$SERCORE" "$WORK/Check.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v -e '^warning' -e '^Picked up' || true
[ -f "$WORK/check.jar" ] || { echo "did not compile"; exit 1; }
# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

java -cp "$WORK/check.jar:$SERJSON:$SERCORE" CheckKt "$N" 2>&1 | grep -v -e JAVA_TOOL -e '^Picked up'
