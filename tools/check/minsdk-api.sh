#!/usr/bin/env bash
# Compile the whole app against minSdk's OWN android.jar and report every
# android.* symbol that does not exist there.
#
# WHY THIS EXISTS, and it is not theoretical. On 2026-09-10 this check found two
# NoClassDefFoundErrors that nothing else in the project could see:
#
#   AudioFocusRequest    API 26, called BARE from the service's onCreate --
#                        every Android 7 phone lost its voice on startup
#   NotificationChannel  API 26, called whenever "Show persistent notification"
#                        was on
#
# Neither is a compile error normally, because the real build compiles against
# API 37 -- the compileSdk -- where both resolve fine. Neither is caught by a
# try/catch either: a missing class is an Error, not an Exception. The classpath
# comes from Gradle itself (tools/bootstrap.sh writes androidx-classpath.txt
# through tools/check/classpath.init.gradle.kts).
#
# HOW IT IS JUDGED. Every hit here is a call ABOVE minSdk, which is fine when it
# sits behind a Build.VERSION.SDK_INT guard and fatal when it does not -- and no
# compiler can tell those apart. So each one is reviewed once by a person and
# written into minsdk-allowlist.txt with the guard that makes it safe. A hit
# that is NOT on that list fails the run, which is exactly the moment to add a
# guard. A stale entry only warns, because deleting code should not fail a run.
set -u

# A SKIP IS NOT A PASS (2026-12-29). Five conditions in this script used to print SKIPPED and exit 0: no egress, no
# platform package for this API level, the download failed, no android.jar, no kotlinc. Every one of them means the
# check did not run, and exit 0 made that indistinguishable from "the tree is well formed" -- in a workflow it would
# wear a green badge for a run that measured nothing. A precondition it cannot meet now FAILS by default, because
# the job this is wired into (app-compile) installs the SDK and the JDK, so a skip there is a fault in the job
# rather than in the environment. `--allow-skip` is the local escape hatch and it says in the log that it tolerated
# the skip, so a local run can still record an unbootstrapped box without reporting it as a pass.
ALLOW_SKIP=0
for arg in "$@"; do
  case "$arg" in
    --allow-skip) ALLOW_SKIP=1 ;;
    *) echo "minsdk-api: unknown argument '$arg'" >&2; exit 2 ;;
  esac
done
skip() {
  if [ "$ALLOW_SKIP" = 1 ]; then
    echo "minsdk-api  SKIPPED, NOT A PASS (tolerated by --allow-skip) -- $1"
    exit 0
  fi
  echo "minsdk-api  FAILED -- it could not run: $1"
  echo "  A skip is not a pass: this check measured nothing about the tree. In app-compile the SDK and the JDK"
  echo "  are installed, so this is a fault in the job. Locally, --allow-skip records it as a skip and says so."
  exit 1
}

# THE COMPILER'S OWN WORDS ARE THE EVIDENCE (2026-12-29). Everything this script keeps is a filtered projection of
# kotlinc's output, and the raw file lived in a scratch directory that is gone by the time a runner's log is read: a
# 388-line job log with the word "error:" in it zero times, and every question about that run had to be answered by
# inference instead. So when the check fails, or when the compile printed anything it did not recognise, the raw lines
# are printed here. Nothing about the judgement changes; what changes is that the run can be read.
show_compiler_output() {
  local n; n=$(wc -l < "$WORK/err.txt" 2>/dev/null || echo 0)
  echo "  kotlinc printed $n error line(s); the first 60 are below, and the whole file is $WORK/err.txt"
  head -60 "$WORK/err.txt" 2>/dev/null | sed 's/^/    /'
  [ "$n" -gt 60 ] && echo "    ... and $((n - 60)) more"
  return 0
}

ROOT=$(cd "$(dirname "$0")/../.." && pwd)
CACHE="$ROOT/tools/.cache"
SRC="$ROOT/app/src/main/java/com/sachinbaria/easyvoice"
ALLOW="$ROOT/tools/check/minsdk-allowlist.txt"
WORK=${TMPDIR:-/tmp}/ev-minsdk

MIN=$(grep -oE '^\s*minSdk\s*=\s*[0-9]+' "$ROOT/app/build.gradle.kts" | grep -oE '[0-9]+$')
[ -n "$MIN" ] || { echo "could not read minSdk from app/build.gradle.kts"; exit 2; }
JAR="$CACHE/android-$MIN.jar"

if [ ! -f "$JAR" ]; then
  # The package name is read off Google's own repository index, never guessed --
  # platform-24_r02.zip is not derivable from the API level alone.
  mkdir -p "$WORK"
  curl -sSf -m 180 -o "$WORK/repo.xml" \
    https://dl.google.com/android/repository/repository2-3.xml 2>/dev/null || {
      skip "dl.google.com is unreachable, so the API $MIN platform cannot be fetched"; }
  ZIP=$(python3 - "$WORK/repo.xml" "$MIN" <<'PY'
import re,sys
s=open(sys.argv[1],encoding='utf-8',errors='replace').read()
m=re.search(r'<remotePackage path="platforms;android-%s".*?</remotePackage>'%sys.argv[2],s,re.S)
print(re.search(r'<url>([^<]+)</url>',m.group(0)).group(1) if m else '')
PY
)
  [ -n "$ZIP" ] || skip "Google's repository index has no platform package for android-$MIN"
  curl -sSf -m 600 -o "$WORK/p.zip" "https://dl.google.com/android/repository/$ZIP" || {
      skip "the platform package $ZIP could not be downloaded"; }
  # Into a scratch dir, never straight into $CACHE: the extracted file is called
  # android.jar and must not be mistaken for anything else there.
  rm -rf "$WORK/x" && mkdir -p "$WORK/x"
  unzip -q -o -j "$WORK/p.zip" "*/android.jar" -d "$WORK/x" && mv "$WORK/x/android.jar" "$JAR"
fi
[ -f "$JAR" ] || skip "the platform package for android-$MIN carries no android.jar"

KOTLINC="$CACHE/kotlinc/bin/kotlinc"
[ -x "$KOTLINC" ] || skip "no kotlinc at $KOTLINC -- run tools/bootstrap.sh"
# WHICH KOTLINC, AND WHETHER IT CAN RUN AT ALL (2026-12-29). The compile below pipes kotlinc into `grep ": error:"`,
# so the status of that pipeline is grep's: a kotlinc that never starts - no java on PATH, a crash, an OOM kill -
# writes no lines, leaves err.txt empty, and the script goes on to report "0 symbol(s) above it" and "every one sits
# behind a reviewed SDK_INT guard" and exits 0. Nothing compiled, nothing measured, green: the same defect as the five
# skips, one layer down. So the compiler is asked for its version first. That both proves it runs and puts the
# compiler's identity in the log, which is the thing a person reading this a year from now will want. A kotlinc that
# cannot answer is a precondition like any other: skip(), which fails by default and is tolerated only by --allow-skip.
KOTLINC_VERSION=$("$KOTLINC" -version 2>&1 | head -n 2)
case "$KOTLINC_VERSION" in
  *kotlinc*) echo "minsdk-api  $KOTLINC_VERSION" ;;
  *) skip "kotlinc at $KOTLINC could not run: ${KOTLINC_VERSION:-it printed nothing}" ;;
esac
CP="$JAR"
# A STALE CLASSPATH LOOKS LIKE 400 UNGUARDED CALLS (2026-11-06). The file lists
# Gradle's transformed jars (caches/<v>/transforms/<hash>/...); an AGP update
# (9.5.0 -> 9.5.1) or Gradle's cache cleanup moves them, and every androidx
# symbol then reads as "above API $MIN". When any jar it names is gone it is
# written again, by the same Gradle task tools/bootstrap.sh runs.
# THE JARS CAN ALL STILL BE THERE AND STILL BE THE WRONG ONES (2026-11-20). A
# version bump (Compose BOM 2026.09.00 -> 2026.11.01, Gradle 9.9.1 -> 9.9.2)
# leaves the old transformed jars on disk, so "every jar exists" held while the
# file named material3 1.4.0 -- where ExposedDropdownMenu is a scope member, not
# the top-level function 1.5.0 has -- and the new import read as "above API 24".
# So the file is also stale when the inputs that decide the graph changed: the
# version catalog, the wrapper and the app's build file, fingerprinted in
# androidx-classpath.key (bootstrap.sh writes the same fingerprint).
cp_key() { cat "$ROOT/gradle/libs.versions.toml" "$ROOT/gradle/wrapper/gradle-wrapper.properties" \
               "$ROOT/app/build.gradle.kts" | sha256sum | cut -c1-64; }
cp_stale() { [ "$(cat "$CACHE/androidx-classpath.key" 2>/dev/null)" = "$(cp_key)" ] || return 0
             while read -r f; do [ -f "$f" ] || return 0; done < "$1"; return 1; }
if [ -s "$CACHE/androidx-classpath.txt" ] && cp_stale "$CACHE/androidx-classpath.txt"; then
  echo "minsdk-api  androidx classpath is stale -- asking Gradle again"
  (cd "$ROOT" && ANDROID_HOME="$CACHE/android-sdk" ./gradlew --no-daemon -q --no-configuration-cache \
      -I tools/check/classpath.init.gradle.kts -PevOut="$CACHE/androidx-classpath.txt" :app:evClasspath) >/dev/null 2>&1 ||
    { echo "minsdk-api  FAILED -- the classpath could not be rebuilt; run tools/bootstrap.sh"; exit 1; }
  cp_key > "$CACHE/androidx-classpath.key"
  cp_stale "$CACHE/androidx-classpath.txt" && { echo "minsdk-api  FAILED -- the rebuilt classpath still names missing jars"; exit 1; }
fi
[ -s "$CACHE/androidx-classpath.txt" ] &&
  CP="$JAR:$(tr '\n' ':' < "$CACHE/androidx-classpath.txt" | sed 's/:*$//')"
PLUGIN=""; [ -f "$CACHE/compose-plugin.jar" ] && PLUGIN="-Xplugin=$CACHE/compose-plugin.jar"
# THE SERIALIZATION PLUGIN TOO (2026-12-29). The app calls X.serializer() by name in three places (PiperJson.kt:170,
# PiperVoices.kt:249, ScanMemory.kt:43), and that method is GENERATED by this plugin. Without it the compiler reports
# "unresolved reference 'serializer'", which this check counted as an API above minSdk - a false positive with no
# Android API in it at all. It ships inside the kotlinc distribution beside compose-compiler-plugin.jar, so there is
# nothing to download and no cache to go stale. Proved with the real kotlinc on a fixture calling Wire.serializer():
# without the plugin "Ser2.kt:8:53: error: unresolved reference 'serializer'", with it clean.
SER_PLUGIN="$CACHE/kotlinc/lib/kotlin-serialization-compiler-plugin.jar"
[ -f "$SER_PLUGIN" ] && PLUGIN="$PLUGIN -Xplugin=$SER_PLUGIN"

rm -rf "$WORK/src" "$WORK/out"; mkdir -p "$WORK/src"
cp "$SRC"/*.kt "$WORK/src/"
# R.kt, NOT the directory. It read "$WORK/src" until 2026-09-15, and genr.py's
# only argument is the DESTINATION FILE -- so open(dest,'w') raised
# IsADirectoryError, the 2>/dev/null swallowed it, and NO R.kt was ever written.
# This check therefore compiled all 74 sources with no R class at all: 45 kotlinc
# errors instead of 18, 26 of them "unresolved reference 'R'" that the grep below
# filters out BY NAME, which is exactly why nobody noticed.
#
# The filtered ones were never the risk. The cascade was: an unresolved R gives
# every expression containing it an error type, and kotlinc then stops reporting
# real diagnostics inside it -- one such casualty is visible today
# (MainActivity.kt:408 "cannot infer type for type parameter 'T'"). An above-minSdk
# call sitting inside an R-bearing expression would be swallowed the same way, and
# swallowing those is the one thing this check exists to prevent.
#
# The `|| exit` is the other half. A checker whose setup can fail silently is not a
# checker -- that lesson is written three times over in CLAUDE.md -- so the R.kt is
# now required to exist rather than hoped for.
python3 "$ROOT/tools/check/genr.py" "$WORK/src/R.kt" >/dev/null 2>&1
[ -s "$WORK/src/R.kt" ] || { echo "minsdk-api  FAILED -- genr.py wrote no R.kt"; exit 1; }
# BuildConfig is generated by AGP too (buildFeatures.buildConfig), in the app's
# namespace. Without it every BuildConfig read is an unresolved reference that
# this check would report as a missing platform symbol. The values are the
# build file's own; only the names matter for resolution.
NS=$(grep -oE '^\s*namespace\s*=\s*"[^"]+"' "$ROOT/app/build.gradle.kts" | grep -oE '"[^"]+"' | tr -d '"')
[ -n "$NS" ] || { echo "minsdk-api  FAILED -- could not read namespace from app/build.gradle.kts"; exit 1; }
cat > "$WORK/src/BuildConfig.kt" <<BC
package $NS
object BuildConfig {
    const val DEBUG = false
    const val APPLICATION_ID = "$NS"
    const val BUILD_TYPE = "release"
    const val VERSION_CODE = 1
    const val VERSION_NAME = "check"
}
BC
"$KOTLINC" -cp "$CP" -jvm-target 17 $PLUGIN "$WORK/src"/*.kt -nowarn -d "$WORK/out" 2>&1 \
  | grep ": error:" > "$WORK/err.txt"

# One line per (file, symbol). R is generated locally and never an android API.
# THE LINE NUMBER IS KEPT, BECAUSE A GUARD IS READ FROM THE SOURCE (2026-12-29). This used to reduce each hit to
# File.kt:Symbol, which threw away the one thing that says whether the call can run: the line it is on. kotlinc
# reports a call whether or not it is guarded, so the first CI run of this check produced fourteen hits, eight of them
# behind a guard the source shows plainly - on the same line, on the line the call continues from, behind an early
# return in the enclosing function, or under an @RequiresApi on it. Fourteen allowlist lines would have recorded the
# matcher's blindness as reviewed judgement. minsdk-guards.py reads those guards; what it cannot judge it prints
# rather than dropping.
grep -oE "[A-Za-z]+\.kt:[0-9]+:[0-9]+: error: unresolved reference '[A-Za-z_]+'" "$WORK/err.txt" \
  | sed -E "s|.*/||; s|:([0-9]+):[0-9]+: error: unresolved reference .|:\1:|; s|'$||" \
  | grep -v ":R:" | grep -v ":[0-9]*:R$" | sort -u > "$WORK/hits_raw.txt"
python3 "$ROOT/tools/check/minsdk-guards.py" "$SRC" "$WORK/hits_raw.txt" > "$WORK/hits.txt" || {
  echo "minsdk-api  FAILED -- the guard filter did not run"; exit 1; }

# AN ERROR IT DOES NOT RECOGNISE IS NOT AN ABSENCE OF ERRORS (2026-12-29). Everything above keeps only
# "unresolved reference" lines. Every other error kotlinc prints -- a type it cannot infer, a class that is private in
# file, a syntax error, a file that did not parse -- was dropped on the floor, and a compile that failed for any of
# those reasons produced an empty hits file and the line "compiled against API $MIN, 0 symbol(s) above it". That is a
# green for a tree that did not compile, which is the same defect as the five skips and the kotlinc probe, one layer
# further down. The two known-benign shapes are exempt and named here: R and BuildConfig are generated into the
# scratch tree and their members are resolved by genr.py and the stub above, so an unresolved reference to them is
# expected when the generator and the tree disagree.
grep ": error:" "$WORK/err.txt" \
  | grep -v "unresolved reference '[A-Za-z_]*'" \
  | grep -vE "unresolved reference '(R|BuildConfig)'" > "$WORK/other_errors.txt" || true
if [ -s "$WORK/other_errors.txt" ]; then
  echo "minsdk-api  FAILED -- the tree did not compile, so this check cannot judge it:"
  echo "  $(wc -l < "$WORK/other_errors.txt") error line(s) that are not an unresolved reference above API $MIN, first:"
  head -3 "$WORK/other_errors.txt" | sed 's/^/    /'
  echo "  An error this check does not recognise is not the same as no error. Fix the compile first; this check says"
  echo "  nothing about minSdk until the tree builds."
  show_compiler_output
  exit 1
fi

echo "minsdk-api  compiled against API $MIN, $(wc -l < "$WORK/hits.txt") symbol(s) above it"
sed -E 's/[[:space:]]*#.*//; /^[[:space:]]*$/d' "$ALLOW" | sort -u > "$WORK/allow.txt"
NEW=$(comm -23 "$WORK/hits.txt" "$WORK/allow.txt")
STALE=$(comm -13 "$WORK/hits.txt" "$WORK/allow.txt")
[ -n "$STALE" ] && { echo "  stale allowlist entries (harmless, tidy when convenient):"; echo "$STALE" | sed 's/^/    /'; }
if [ -n "$NEW" ]; then
  echo "  NOT ALLOWLISTED -- these run above API $MIN with no reviewed guard:"
  echo "$NEW" | sed 's/^/    /'
  echo "  Each one is a NoClassDefFoundError or NoSuchMethodError on a real"
  echo "  device unless a Build.VERSION.SDK_INT guard keeps it from executing."
  echo "  Add the guard, then add the line to tools/check/minsdk-allowlist.txt."
  show_compiler_output
  exit 1
fi
echo "  every one sits behind a reviewed SDK_INT guard"
