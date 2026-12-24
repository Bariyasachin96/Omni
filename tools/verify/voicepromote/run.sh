#!/bin/sh
# Runs Driver.kt against the real VoiceStaging.kt. Needs a JDK and kotlinc on
# PATH; nothing here touches Android, and nothing here needs a device.
set -e
here=$(cd "$(dirname "$0")" && pwd)
app="$here/../../.."
src="$app/app/src/main/java/com/sachinbaria/easyvoice"
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
kotlinc -nowarn -include-runtime -d "$out/voicepromote.jar" "$src/VoiceStaging.kt" "$here/Driver.kt"
java -jar "$out/voicepromote.jar"
