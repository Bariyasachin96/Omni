#!/usr/bin/env bash
# PIPER'S VOICE FOLDERS (2026-12-11, the owner's whole-app sweep: "Kuchh Bhi bag
# Mile Kuchh Bhi gap"). A download the process died in left its folder -- the
# config and up to 60 MB of model, no voice.json -- listed nowhere and never
# removed. PiperVoices.deleteUnfinished (as the service starts) deletes every
# folder no voice will ever be read from, and never one being downloaded: the
# decision and the deletion are one step under filesLock, which a download takes
# to register itself before its first file. gen.py lifts the REAL code.
#   run.sh [cases] [races]
#   EV_NEG=nolock|noregcheck|nosplit|keepall breaks the lifted copy (must FAIL)
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-piperfiles${EV_NEG:+-$EV_NEG}
source "$ROOT/tools/verify/libjar.sh"
JSON=$ROOT/tools/.cache/android-json-0.0.20131108.vaadin1.jar
if [ ! -s "$JSON" ]; then
  curl -sfL --retry 3 --retry-delay 2 --retry-connrefused --connect-timeout 20 -m 300 -o "$JSON" https://repo1.maven.org/maven2/com/vaadin/external/google/android-json/0.0.20131108.vaadin1/android-json-0.0.20131108.vaadin1.jar \
    || { rm -f "$JSON"; echo "could not fetch AOSP's org.json"; exit 1; }
fi
CO=$(libjar coroutines https://repo1.maven.org/maven2 org/jetbrains/kotlinx kotlinx-coroutines-core-jvm)
rm -rf "$WORK"; mkdir -p "$WORK"
python3 "$HERE/gen.py" "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/PiperVoices.kt" "$WORK/PV.kt"
cp "$WORK/PV.kt" "$WORK/PV.orig"
case "${EV_NEG:-}" in
  nolock)     sed -i 's/            synchronized(filesLock) {/            run {/; s/return@synchronized/return@run/; s/^\( *\)val bytes = /\1Thread.sleep(1); val bytes = /' "$WORK/PV.kt" ;;
  noregcheck) sed -i 's/if (downloadsFlow.value.containsKey(key) || /if (/' "$WORK/PV.kt" ;;
  nosplit)    sed -i 's/(modelFile(ctx, key).isFile || splitInfo(ctx, key) != null)/modelFile(ctx, key).isFile/' "$WORK/PV.kt" ;;
  keepall)    sed -i 's/^\( *\)dir.deleteRecursively()$/\1Unit/' "$WORK/PV.kt" ;;
  "") ;;
  *) echo "unknown EV_NEG"; exit 1 ;;
esac
if [ -n "${EV_NEG:-}" ] && cmp -s "$WORK/PV.kt" "$WORK/PV.orig"; then echo "EV_NEG=$EV_NEG changed nothing"; exit 1; fi
cp "$HERE/Driver.kt" "$WORK/Driver.kt"
# THE APP'S KOTLINX JSON LAYER, WHEN THE LIFT CALLS IT (2026-12-28). Same block as piper's, and the same reason:
# PiperVoices reads its marker and split files through `piperJson` on the tree that moved to kotlinx-serialization. Empty
# on the org.json tree, so the classpath and the source list are unchanged there.
SERCP=""; SERARGS=""; SERFILE=""
if lib_uses_piperjson "$WORK/PV.kt"; then
  SERCP=$(lib_serialization_core):$(lib_serialization_json) || exit 1
  SERARGS="-Xplugin=$(lib_serialization_plugin)"
  sed '/^package /d' "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/PiperJson.kt" > "$WORK/PiperJson.kt"
  SERFILE="$WORK/PiperJson.kt"
fi
"$KOTLINC" -nowarn $SERARGS -cp "$JSON:$CO${SERCP:+:$SERCP}" "$WORK/PV.kt" "$WORK/Driver.kt" ${SERFILE:+"$SERFILE"} -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v -e '^warning' -e '^Picked up' || true
[ -f "$WORK/check.jar" ] || { echo "did not compile"; exit 1; }
# A LIFT THAT NAMES SOMETHING NOTHING PROVIDES IS A RED HERE, NOT AT RUN TIME (2026-12-30). liftcheck.py reads the
# generated file and names a call that is a function in the app's own source but neither declared nor lifted - the shape
# that broke restore, persist and audiofocus on 2026-12-30 (an app change inside a lifted function, or a deleted object a
# lift still named). A report here is a failure; an empty answer is the pass. Proved on this harness both ways: silent on
# the lift as it stands, and it names the probe when one is planted (0162's message carries both runs).
set +e
LC=$(python3 "$ROOT/tools/ci/liftcheck.py" --app "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/PiperJson.kt" --app "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/PiperVoices.kt" --declares "$HERE/Driver.kt" "$WORK/Driver.kt")
lcrc=$?
set -e
if [ "$lcrc" -ne 0 ] || [ -n "$LC" ]; then echo "$LC"; echo "piperfiles: liftcheck - the lift names something nothing provides (see above)"; exit 1; fi

# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

# AND AT RUN TIME (2026-12-28): -include-runtime bundles the Kotlin stdlib and nothing else, so a build that carries the
# serialization plugin still dies on its first JSON call with ClassNotFoundException: kotlinx.serialization.json.JsonBuilder
# unless the two runtime jars are on the java classpath as well. Measured both ways before writing this line.
java -cp "$WORK/check.jar:$JSON:$CO${SERCP:+:$SERCP}" -Djava.io.tmpdir="$WORK" DriverKt "${1:-4000}" "${2:-400}" 2>&1 | grep -v -e JAVA_TOOL -e '^Picked up'
