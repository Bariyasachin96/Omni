#!/usr/bin/env bash
# Fetch the things the local checks need, into tools/.cache (gitignored).
#
#   (Gradle)       the project's own Gradle Wrapper (./gradlew) fetches the Gradle
#                  CI uses into ~/.gradle/wrapper, checked against the SHA-256
#                  gradle/wrapper/gradle-wrapper.properties pins
#   android-sdk/   command-line tools, the compileSdk platform and build-tools,
#                  so that Gradle and AGP can build the app here exactly as CI
#                  does. tools/check/gradle-compile.sh compiles the app and its
#                  instrumented tests with them.
#   kotlinc, compose-plugin.jar, androidx-classpath.txt
#                  what tools/check/minsdk-api.sh needs to compile the app
#                  against minSdk's own android.jar. The classpath is written BY
#                  GRADLE (tools/check/classpath.init.gradle.kts), so it is the
#                  one the app really resolves.
#
# THE HAND-BUILT IMITATION IS GONE (owner, 2026-09-23). This used to fetch an
# API 37 android.jar and resolve androidx with tools/fetch-deps.py, a resolver
# of our own, for tools/check/kotlin-typecheck.sh, a bare kotlinc run. The real
# build is reachable now, so the real build is what checks the code.
#
# dl.google.com and services.gradle.org must be reachable (the environment's
# network access must allow them). A 403 from the proxy is an egress-policy
# denial and is NOT to be routed around with a mirror; the Gradle check then
# says SKIPPED instead of passing.
#
# Everything else the checks use (python3, java 17+, g++) is expected on PATH.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
CACHE="$ROOT/tools/.cache"
# Every version is read from the file that already states it -- the version
# catalog, the app's build file -- so this cannot drift from what CI builds with.
catalog() { sed -n "s/^$1 *= *\"\([^\"]*\)\".*/\1/p" "$ROOT/gradle/libs.versions.toml" | head -1; }
KOTLIN_VERSION=$(catalog kotlin)
BUILD_TOOLS=$(catalog buildTools)
COMPILE_SDK=$(grep -oE '^\s*compileSdk\s*=\s*[0-9]+' "$ROOT/app/build.gradle.kts" | grep -oE '[0-9]+$')
COMPILE_SDK_MINOR=$(grep -oE '^\s*compileSdkMinor\s*=\s*[0-9]+' "$ROOT/app/build.gradle.kts" | grep -oE '[0-9]+$')
COMPILE_SDK_MINOR=${COMPILE_SDK_MINOR:-0}
[ -n "$KOTLIN_VERSION" ] && [ -n "$BUILD_TOOLS" ] && [ -n "$COMPILE_SDK" ] || { echo "could not read the versions"; exit 1; }
KOTLINC_URL="https://github.com/JetBrains/kotlin/releases/download/v${KOTLIN_VERSION}/kotlin-compiler-${KOTLIN_VERSION}.zip"

# THE NON-EMBEDDABLE PLUGIN, AND THE DIFFERENCE IS NOT cosmetic. The
# -embeddable artifact is shaded against org.jetbrains.kotlin.com.intellij, which
# the kotlinc CLI's preloader classloader does not provide: it dies with
# ClassNotFoundException: org.jetbrains.kotlin.com.intellij.psi.PsiElement before
# compiling anything. The plain artifact is the one the CLI can load. Its version
# tracks KOTLIN_VERSION, exactly as the Gradle plugin does in build.gradle.kts.
COMPOSE_PLUGIN_URL="https://repo1.maven.org/maven2/org/jetbrains/kotlin/kotlin-compose-compiler-plugin/${KOTLIN_VERSION}/kotlin-compose-compiler-plugin-${KOTLIN_VERSION}.jar"

mkdir -p "$CACHE"

# Download with retries. Maven Central answers 429 under load -- that happened on
# the very first run of the Kotlin 2.4.20 bump -- and a one-shot curl turns a
# transient rate limit into a missing compiler plugin, silently, because the
# caller only sees the tail of a pipeline. Retry with a widening wait, and fail
# loudly if it never lands.
#
# A 403 is NOT retried: that is the egress policy answering, and the rule is to
# report the blocked host rather than hammer it.
fetch() {
  local url="$1" out="$2" n=0 code
  while [ $n -lt 5 ]; do
    code=$(curl -sSL --max-time 900 -w '%{http_code}' -o "$out" "$url" 2>/dev/null || echo 000)
    case "$code" in
      200) return 0 ;;
      403) echo "   $url -> 403 (egress policy; not retried)"; return 1 ;;
    esac
    n=$((n + 1))
    echo "   $url -> HTTP $code, retry $n of 5"
    sleep $((n * 5))
  done
  rm -f "$out"
  return 1
}


bootstrap_kotlinc() {
# ------------------------------------------------------------------- kotlinc
# The catalog's Kotlin, exactly: a kotlinc from an older catalog is replaced
# (its build.txt names its version).
if [ -x "$CACHE/kotlinc/bin/kotlinc" ] && [ "$(cut -d- -f1 "$CACHE/kotlinc/build.txt" 2>/dev/null)" = "$KOTLIN_VERSION" ]; then
  echo "kotlinc        $KOTLIN_VERSION already present"
else
  rm -rf "$CACHE/kotlinc"
  echo "kotlinc        downloading ${KOTLIN_VERSION}..."
  fetch "$KOTLINC_URL" "$CACHE/kotlin-compiler.zip" || { echo "kotlinc unavailable"; exit 1; }
  unzip -q -o "$CACHE/kotlin-compiler.zip" -d "$CACHE"
  rm -f "$CACHE/kotlin-compiler.zip"
  echo "kotlinc        ok"
fi
}

# THE HARNESSES' TOOLS, AND ONLY THOSE (2026-12-23). tools/ci/harness-compile.sh
# builds every tools/verify harness in CI, and a harness needs kotlinc and a JDK
# and nothing else: no Android SDK, no Gradle, no eSpeak. --harness-tools
# provisions that set from this same script, so the Kotlin version still comes
# from gradle/libs.versions.toml rather than from a second download step.
if [ "${1:-}" = "--harness-tools" ]; then
  bootstrap_kotlinc
  missing=""
  command -v java >/dev/null || missing="$missing java"
  command -v g++ >/dev/null || missing="$missing g++"
  command -v python3 >/dev/null || missing="$missing python3"
  [ -z "$missing" ] || { echo "missing on PATH:$missing" >&2; exit 1; }
  echo
  echo "Ready (harness tools only): kotlinc, java, g++, python3."
  exit 0
fi


# --------------------------------------------------------------------- gradle
# The wrapper downloads its own Gradle the first time and verifies it against
# distributionSha256Sum; asking it for its version is enough to do that here.
if (cd "$ROOT" && ./gradlew --no-daemon -q --version >/dev/null 2>&1); then
  echo "gradle         ok ($(sed -n 's|^distributionUrl=.*gradle-\([0-9.]*\)-bin\.zip$|\1|p' "$ROOT/gradle/wrapper/gradle-wrapper.properties"), the project's wrapper)"
else
  echo "gradle unavailable -- the wrapper could not fetch its distribution"; exit 1
fi

# ---------------------------------------------------------------- android sdk
SDK="$CACHE/android-sdk"
SDKMANAGER="$SDK/cmdline-tools/latest/bin/sdkmanager"
if [ ! -x "$SDKMANAGER" ]; then
  echo "sdk tools      downloading..."
  fetch https://dl.google.com/android/repository/repository2-3.xml "$CACHE/repo.xml" \
    || { echo "dl.google.com unreachable"; exit 1; }
  TOOLS_ZIP=$(grep -oE 'commandlinetools-linux-[0-9]+_latest\.zip' "$CACHE/repo.xml" | sort -V | tail -1)
  rm -f "$CACHE/repo.xml"
  fetch "https://dl.google.com/android/repository/$TOOLS_ZIP" "$CACHE/tools.zip" \
    || { echo "sdk tools unavailable"; exit 1; }
  mkdir -p "$SDK/cmdline-tools" && rm -rf "$SDK/cmdline-tools/latest" "$SDK/cmdline-tools/cmdline-tools"
  unzip -q -o "$CACHE/tools.zip" -d "$SDK/cmdline-tools" && rm -f "$CACHE/tools.zip"
  mv "$SDK/cmdline-tools/cmdline-tools" "$SDK/cmdline-tools/latest"
fi
if [ -d "$SDK/platforms/android-$COMPILE_SDK.$COMPILE_SDK_MINOR" ] || { [ "$COMPILE_SDK_MINOR" = 0 ] && [ -d "$SDK/platforms/android-$COMPILE_SDK" ]; }; then
  echo "sdk packages   already present"
else
  yes 2>/dev/null | "$SDKMANAGER" --sdk_root="$SDK" --licenses >/dev/null 2>&1 || true
  # The platform package is `android-37.2` (compileSdkMinor) or `android-37.0` in
  # the current repository, and older ones used `android-37`; ask for the first
  # and fall back to the second.
  "$SDKMANAGER" --sdk_root="$SDK" "platforms;android-$COMPILE_SDK.$COMPILE_SDK_MINOR" "build-tools;$BUILD_TOOLS" >/dev/null 2>&1 \
    || "$SDKMANAGER" --sdk_root="$SDK" "platforms;android-$COMPILE_SDK" "build-tools;$BUILD_TOOLS" >/dev/null
  echo "sdk packages   ok (platform $COMPILE_SDK.$COMPILE_SDK_MINOR, build-tools $BUILD_TOOLS)"
fi


# kotlinc, on the default path as well: the harnesses and tools/check/minsdk-api.sh
# read it from here, and --harness-tools is a narrower way to ask for it, not the
# only one.
bootstrap_kotlinc

# ------------------------------------------------------ compose compiler plugin
if [ -f "$CACHE/compose-plugin.jar" ] && [ "$(cat "$CACHE/compose-plugin.version" 2>/dev/null)" = "$KOTLIN_VERSION" ]; then
  echo "compose plugin $KOTLIN_VERSION already present"
else
  echo "compose plugin downloading ${KOTLIN_VERSION}..."
  fetch "$COMPOSE_PLUGIN_URL" "$CACHE/compose-plugin.jar" || { rm -f "$CACHE/compose-plugin.jar"; echo "compose plugin unavailable"; exit 1; }
  echo "$KOTLIN_VERSION" > "$CACHE/compose-plugin.version"
  echo "compose plugin ok ($(wc -c < "$CACHE/compose-plugin.jar") bytes)"
fi

# --------------------------------------------------------- androidx classpath
# Written by Gradle, from the app's real debugCompileClasspath. Always rewritten,
# because it is cheap and a stale one is exactly the defect it replaced.
if (cd "$ROOT" && ANDROID_HOME="$SDK" ./gradlew --no-daemon -q --no-configuration-cache \
      -I tools/check/classpath.init.gradle.kts -PevOut="$CACHE/androidx-classpath.txt" :app:evClasspath) >/dev/null 2>&1; then
  # the fingerprint tools/check/minsdk-api.sh compares to tell a classpath made
  # for other library versions (its cp_key, the same three files)
  cat "$ROOT/gradle/libs.versions.toml" "$ROOT/gradle/wrapper/gradle-wrapper.properties" "$ROOT/app/build.gradle.kts" |
    sha256sum | cut -c1-64 > "$CACHE/androidx-classpath.key"
  echo "androidx cp    ok ($(wc -l < "$CACHE/androidx-classpath.txt") jars, from Gradle)"
else
  rm -f "$CACHE/androidx-classpath.txt"
  echo "androidx cp    Gradle could not resolve it -- rerun (Maven Central rate-limits)."
fi

# eSpeak NG's sources and the data the inbuilt Piper voices need (2026-11-25):
# CMake will not configure without the sources, and an APK is not assembled
# without the data (app/build.gradle.kts checks it).
if bash "$ROOT/tools/ci/espeak.sh" >/dev/null 2>&1; then
  echo "espeak-ng      ok (sources and data)"
else
  echo "espeak-ng      could not fetch or build it -- rerun tools/ci/espeak.sh"
fi

echo
echo "Ready. Run tools/check-all.sh"
