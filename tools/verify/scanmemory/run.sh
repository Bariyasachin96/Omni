#!/usr/bin/env bash
# THE LAST SCAN, SAVED AND READ BACK (owner, 2026-11-19: "Ram mein le jaane
# layak"). Compiles the REAL ScanMemory.kt against AOSP's own org.json (the
# platform's JSON classes, repackaged for the JVM as com.vaadin.external.google:
# android-json) and checks: every locale the JVM knows, the shapes TTS engines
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
JSON=$ROOT/tools/.cache/android-json-0.0.20131108.vaadin1.jar
if [ ! -s "$JSON" ]; then
  curl -sfL --retry 3 --retry-delay 2 --retry-connrefused --connect-timeout 20 -m 300 -o "$JSON" https://repo1.maven.org/maven2/com/vaadin/external/google/android-json/0.0.20131108.vaadin1/android-json-0.0.20131108.vaadin1.jar \
    || { rm -f "$JSON"; echo "could not fetch AOSP's org.json"; exit 1; }
fi
rm -rf "$WORK"; mkdir -p "$WORK"
grep -v '^package ' "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/ScanMemory.kt" > "$WORK/M.kt"
case "${EV_NEG:-}" in
  noscript) sed -i 's/JSONArray().put(locale.language).put(locale.script)/JSONArray().put(locale.language).put("")/' "$WORK/M.kt" ;;
  noctor)   sed -i 's/            localeOf(language, country, variant)/            throw IllegalStateException("no constructor")/' "$WORK/M.kt" ;;
  nocatch)  sed -i 's/    } catch (_: Exception) { null }/    } finally { }/' "$WORK/M.kt" ;;
  "") ;;
  *) echo "unknown EV_NEG"; exit 1 ;;
esac
if [ -n "${EV_NEG:-}" ] && cmp -s "$WORK/M.kt" <(grep -v '^package ' "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/ScanMemory.kt"); then
  echo "EV_NEG=$EV_NEG changed nothing"; exit 1
fi
cat "$WORK/M.kt" "$HERE/Driver.kt" > "$WORK/Check.kt"
"$KOTLINC" -nowarn -cp "$JSON" "$WORK/Check.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v -e '^warning' -e '^Picked up' || true
[ -f "$WORK/check.jar" ] || { echo "did not compile"; exit 1; }
# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

java -cp "$WORK/check.jar:$JSON" CheckKt "$N" 2>&1 | grep -v -e JAVA_TOOL -e '^Picked up'
