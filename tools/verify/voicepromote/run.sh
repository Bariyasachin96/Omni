#!/bin/sh
# Runs Driver.kt against the real VoiceStaging.kt. Needs a JDK and kotlinc on
# PATH; nothing here touches Android, and nothing here needs a device.
set -e
here=$(cd "$(dirname "$0")" && pwd)
app="$here/../../.."
src="$app/app/src/main/java/com/sachinbaria/easyvoice"
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
# THE COMPILER THIS REPOSITORY INSTALLS, NOT WHATEVER IS ON PATH (2026-12-24). Every other harness asks
# tools/.cache/kotlinc first (tools/bootstrap.sh --harness-tools puts it there); this one called a bare `kotlinc`,
# which a runner does not have, so it would have failed to build for a reason that is not the app.
KOTLINC=${KOTLINC:-$app/tools/.cache/kotlinc/bin/kotlinc}
[ -x "$KOTLINC" ] || { echo "voicepromote: kotlinc missing ($KOTLINC) -- run tools/bootstrap.sh --harness-tools"; exit 2; }
"$KOTLINC" -nowarn -include-runtime -d "$out/voicepromote.jar" "$src/VoiceStaging.kt" "$here/Driver.kt"
# COMPILE ONLY: BUILD AND STOP (tools/ci/harness-compile.sh). This script arrived with the downloader patch (99) without
# a guard, so the compile gate RAN it instead of building it - the gate's own check said so on 2026-12-24 ("no
# EV_COMPILE_ONLY guard, so the gate would RUN it"). A harness that ignores the flag turns a compile gate into a run.
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0
java -jar "$out/voicepromote.jar"
