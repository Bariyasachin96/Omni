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
# OKIO, BECAUSE THE APP FILE THIS HARNESS COMPILES NOW IMPORTS IT (2026-12-27, harness compile run 52150375602 on
# a6626f5). VoiceStaging.kt checks a promoted voice's bytes with okio's ByteString ("import
# okio.ByteString.Companion.toByteString"), and the Gradle build gets okio from app/build.gradle.kts. This harness
# builds its classpath by hand, so the run job said "voicepromote: DID NOT RUN ... unresolved reference 'okio'" while
# App compiles was green on the same sha - two compiles of one file, one of them missing a dependency the app
# declares. Same version and artifact as tools/verify/piper/run.sh: the app's own 3.18.2
# (gradle/libs.versions.toml), and okio-jvm, not the multiplatform metadata jar that carries no classes.
CACHE="$app/tools/.cache"
OKIO="$CACHE/okio-jvm-3.18.2.jar"
if [ ! -s "$OKIO" ]; then
  curl -sfL --retry 3 --retry-delay 2 --retry-connrefused --connect-timeout 20 -m 300 -o "$OKIO" https://repo1.maven.org/maven2/com/squareup/okio/okio-jvm/3.18.2/okio-jvm-3.18.2.jar \
    || { rm -f "$OKIO"; echo "voicepromote: could not fetch okio-jvm 3.18.2"; exit 1; }
fi
"$KOTLINC" -nowarn -include-runtime -cp "${EV_APP_CP:-}$OKIO" -d "$out/voicepromote.jar" "$src/VoiceStaging.kt" "$here/Driver.kt"
# COMPILE ONLY: BUILD AND STOP (tools/ci/harness-compile.sh). This script arrived with the downloader patch (99) without
# a guard, so the compile gate RAN it instead of building it - the gate's own check said so on 2026-12-24 ("no
# EV_COMPILE_ONLY guard, so the gate would RUN it"). A harness that ignores the flag turns a compile gate into a run.
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0
# OKIO AT RUN TIME TOO, NOT ONLY AT COMPILE TIME (2026-12-27). -include-runtime bundles the Kotlin stdlib and
# nothing else, so `java -jar` built from this classpath dies on its first promoted voice with
# "java.lang.ClassNotFoundException: okio.ByteString" from VoiceStaging.promote - a green build and a red run, the
# same two-compiles shape as above. Measured both ways before writing this: compile-only green, then that exception.
java -cp "$out/voicepromote.jar:$OKIO" com.sachinbaria.easyvoice.DriverKt
