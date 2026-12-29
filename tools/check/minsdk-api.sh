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
REPORT_ONLY=0
for arg in "$@"; do
  case "$arg" in
    --allow-skip) ALLOW_SKIP=1 ;;
    --report-only) REPORT_ONLY=1 ;;
    *) echo "minsdk-api: unknown argument '$arg'" >&2; exit 2 ;;
  esac
done
skip() {
  if [ "$ALLOW_SKIP" = 1 ]; then
    echo "minsdk-api  SKIPPED, NOT A PASS (tolerated by --allow-skip) -- $1"
    exit 0
  fi
  verdict "could not run: $1"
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
# THE ANNOTATION CARRIES THE VERDICT, NOT THE FIRST COMPLAINT (2026-12-29, harness compile at 3f48713). The first
# version of this printed kotlinc's first error line as the ::error::. On that run it said "AdvancedScreen.kt:215:62:
# unresolved reference 'TIRAMISU'" - a line whose own SDK_INT guard the filter reads and clears - while the check's real
# reason was a classpath it had refused and a platform jar older than compileSdk. An annotation that names a line the
# check accepted is worse than none: it sends the reader to the wrong file with confidence. So the ::error:: is printed
# LAST, by cause: the reason the check could not judge, else the first hit that was not allowlisted, else the first
# compiler error of a compile that failed. The compiler dump still follows, in full, after it.
verdict() { echo "::error::minsdk-api: $1"; }
show_compiler_output() {
  local n first; n=$(wc -l < "${1:-$WORK/err2.txt}" 2>/dev/null || echo 0)
  echo "  kotlinc printed $n error line(s); the first 60 are below, and the whole file is ${1:-$WORK/err2.txt}"
  head -60 "${1:-$WORK/err2.txt}" 2>/dev/null | sed 's/^/    /'
  [ "$n" -gt 60 ] && echo "    ... and $((n - 60)) more"
  # AND IN THE ANNOTATIONS (2026-12-29). This step exits 1 on a tree that does not compile, and the only thing the
  # annotations said was "Process completed with exit code 1": the compiler line was in a log nobody without a token
  # can read (harness compile, 4a0fd7c, where PiperVoices.kt:207 did not compile and the step named nothing). The
  # first error line goes out as an annotation, so the next red says what broke without anyone asking.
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
    { echo "minsdk-api  FAILED -- the classpath could not be rebuilt; run tools/bootstrap.sh"; echo "::error::minsdk-api  FAILED -- the classpath could not be rebuilt; run tools/bootstrap.sh"; exit 1; }
  cp_key > "$CACHE/androidx-classpath.key"
  cp_stale "$CACHE/androidx-classpath.txt" && { echo "minsdk-api  FAILED -- the rebuilt classpath still names missing jars"; echo "::error::minsdk-api  FAILED -- the rebuilt classpath still names missing jars"; exit 1; }
fi
# NO CLASSPATH IS NOT A JUDGEMENT ABOUT THE APP (2026-12-29). Without the app's own jars this compiles the sources
# against android.jar and nothing else, which fails for a hundred reasons that have nothing to do with minSdk - and the
# old code went on to report the first of them as the finding. On a cold cache (the first push after a dependency
# change) the App compiles job stages this file and the next push finds it; until then this check has nothing to say
# and says exactly that, rather than saying something wrong.
if [ ! -s "$CACHE/androidx-classpath.txt" ]; then
  skip "the app's classpath is not staged (tools/.cache/androidx-classpath.txt is missing), so the app cannot be compiled against API $MIN: nothing was judged about the tree. The App compiles job stages it (tools/ci/app-classpath.sh); the next push finds it."
fi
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
[ -s "$WORK/src/R.kt" ] || { echo "minsdk-api  FAILED -- genr.py wrote no R.kt"; echo "::error::minsdk-api  FAILED -- genr.py wrote no R.kt"; exit 1; }
# BuildConfig is generated by AGP too (buildFeatures.buildConfig), in the app's
# namespace. Without it every BuildConfig read is an unresolved reference that
# this check would report as a missing platform symbol. The values are the
# build file's own; only the names matter for resolution.
NS=$(grep -oE '^\s*namespace\s*=\s*"[^"]+"' "$ROOT/app/build.gradle.kts" | grep -oE '"[^"]+"' | tr -d '"')
[ -n "$NS" ] || { echo "minsdk-api  FAILED -- could not read namespace from app/build.gradle.kts"; echo "::error::minsdk-api  FAILED -- could not read namespace from app/build.gradle.kts"; exit 1; }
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
# TWO COMPILES, AND WHY (2026-12-29). One compile cannot answer two questions at once. Against API $MIN the compiler
# produces not only the above-minSdk references this check is about but also their CASCADES - a call whose overload
# does not exist at $MIN also reports "no value passed for p1", a receiver of a missing type also breaks the type
# inference of the expression around it - so a gate that fails on "any error it does not recognise" fires on a tree
# that is perfectly fine. Against the app's OWN platform there are no injected gaps, so that compile answers "does
# this tree build" with no cascade to confuse it, and once it does, every unresolved reference in the API-$MIN
# compile is a missing API-$MIN symbol BY CONSTRUCTION: the only difference between the two classpaths is the
# platform jar. That is the whole design - one question per compile, and no classification afterwards.
#
# The platform jar is staged by tools/ci/app-classpath.sh from the SDK in the job that has one (app-compile) and
# restored with the rest of the classpath; if it is not there this check cannot ask the first question, and it says so
# rather than assuming the answer.
compile_app() {  # $1 = classpath, $2 = where the error lines go, $3 = output dir
  "$KOTLINC" -cp "$1" -jvm-target 17 $PLUGIN "$WORK/src"/*.kt -nowarn -d "$WORK/$3" 2>&1 \
    | grep ": error:" > "$WORK/$2" || true
}

# THE COMPILESDK PLATFORM JAR, FETCHED IF IT IS NOT STAGED (2026-12-29). tools/ci/app-classpath.sh stages it from the
# SDK in the job that has one, and that is the fast path. But a check whose correctness depends on another job's cache
# goes red for reasons that are not the code - a cache saved before the staging existed, or a cache miss - and a step
# that is red for scheduling is a step people learn to ignore. So the staged jar is used when it is there and this
# check fetches the platform itself when it is not, which is exactly what it already does for the API-$MIN jar beside
# it: the same repository index, the same platform package, the same unzip. It owns its inputs; nothing about the
# judgement changes.
fetch_platform_jar() {  # $1 = API level, $2 = where to put android.jar. Sets FETCH_REASON when it fails.
  FETCH_REASON=""
  mkdir -p "$WORK" "$(dirname "$2")"
  curl -sSf -m 180 -o "$WORK/repo-platform.xml" \
    https://dl.google.com/android/repository/repository2-3.xml 2>/dev/null || {
      FETCH_REASON="dl.google.com is unreachable, so the compileSdk platform cannot be found"; return 1; }
  local zip
  zip=$(python3 - "$WORK/repo-platform.xml" "$1" <<'PYEOF'
import re, sys
s = open(sys.argv[1], encoding='utf-8', errors='replace').read()
api = sys.argv[2]
for path in ('platforms;android-%s' % api, 'platforms;android-%s.0' % api, 'platforms;android-%s' % api.split('.')[0]):
    m = re.search(r'<remotePackage path="%s".*?</remotePackage>' % re.escape(path), s, re.S)
    if m:
        u = re.search(r'<url>([^<]+)</url>', m.group(0))
        if u:
            print(u.group(1)); break
PYEOF
)
  [ -n "$zip" ] || { FETCH_REASON="Google's repository index has no platform package for android-$1"; return 1; }
  curl -sSf -m 600 -o "$WORK/platform.zip" "https://dl.google.com/android/repository/$zip" || {
    FETCH_REASON="the platform package $zip could not be downloaded"; return 1; }
  rm -rf "$WORK/platform-x" && mkdir -p "$WORK/platform-x"
  unzip -q -o -j "$WORK/platform.zip" "*/android.jar" -d "$WORK/platform-x" || {
    FETCH_REASON="the platform package $zip could not be unpacked"; return 1; }
  [ -s "$WORK/platform-x/android.jar" ] || { FETCH_REASON="the platform package $zip carries no android.jar"; return 1; }
  cp "$WORK/platform-x/android.jar" "$2" && [ -s "$2" ] || {
    FETCH_REASON="the platform jar could not be placed at $2"; return 1; }
}

# THE PLATFORM JAR IS KEYED BY THE API IT HOLDS (2026-12-29). It used to be app-cp/platform.jar, trusted whenever the
# file existed, and android-platform.txt recorded only its path - so a compileSdk change could not invalidate it, and a
# jar from an older platform went on being used. That is what produced "unresolved reference 'TIRAMISU'" on a tree that
# builds at compileSdk 37.2: the check was compiling against a platform older than API 33 and reporting it as a fault in
# the app. The API is now in the filename, so a different compileSdk cannot find the old jar at all.
CS=$(grep -oE '^\s*compileSdk\s*=\s*[0-9]+' "$ROOT/app/build.gradle.kts" | grep -oE '[0-9]+$')
CSM=$(grep -oE '^\s*compileSdkMinor\s*=\s*[0-9]+' "$ROOT/app/build.gradle.kts" | grep -oE '[0-9]+$')
[ -n "$CS" ] || skip "could not read compileSdk from app/build.gradle.kts"
PLATFORM_API="$CS${CSM:+.$CSM}"
PLATFORM_JAR="$CACHE/app-cp/platform-$PLATFORM_API.jar"
PLATFORM_FROM=$(cat "$CACHE/android-platform.txt" 2>/dev/null || true)
if [ ! -s "$PLATFORM_JAR" ]; then
  echo "minsdk-api  no compileSdk platform jar is staged; fetching platforms;android-$PLATFORM_API from dl.google.com"
  if fetch_platform_jar "$PLATFORM_API" "$PLATFORM_JAR"; then
    # THE FILE IS A PATH AND ONLY A PATH. Where it came from is a log line, printed here, so a reader of the file never
    # has to parse a sentence and the message that prints it never nests one sentence inside another.
    echo "  fetched platforms;android-$PLATFORM_API from dl.google.com into $PLATFORM_JAR"
    printf '%s %s\n' "$PLATFORM_API" "$PLATFORM_JAR" > "$CACHE/android-platform.txt" 2>/dev/null || true
  else
    skip "no compileSdk platform jar is staged at $PLATFORM_JAR and it could not be fetched: $FETCH_REASON"
  fi
fi
compile_app "$PLATFORM_JAR:$CP" err1.txt out1
BUILD_ERRORS=$(grep ": error:" "$WORK/err1.txt" | grep -vcE "unresolved reference '(R|BuildConfig)'" || true)
COMPILE1_FAILED=0
if [ "$BUILD_ERRORS" -gt 0 ]; then
  echo "minsdk-api  FAILED -- the scratch tree did not compile, so nothing below is a judgement about minSdk:"
  echo "  $BUILD_ERRORS error line(s) that are not an unresolved R or BuildConfig, first:"
  grep ": error:" "$WORK/err1.txt" | grep -vE "unresolved reference '(R|BuildConfig)'" | head -5 | sed 's/^/    /'
  echo "  The same tree builds under Gradle, so treat this as this check's setup until proven otherwise - it compiles"
  echo "  a flat copy of the sources with a synthetic R and a hand-written BuildConfig. Nothing is claimed about"
  echo "  API $MIN from a tree that did not build; the API-$MIN count is printed below as information only."
  COMPILE1_FAILED=1
elif [ -s "$WORK/err1.txt" ]; then
  echo "minsdk-api  the app compiles against its own platform (${PLATFORM_FROM:-$PLATFORM_JAR})"
  echo "  except for R and BuildConfig, which this check generates itself (genr.py and the stub below): its own stub,"
  echo "  not the app"
else
  echo "minsdk-api  the app compiles against its own platform (${PLATFORM_FROM:-$PLATFORM_JAR}), no errors"
fi

# One line per (file, symbol). R is generated locally and never an android API.
# THE LINE NUMBER IS KEPT, BECAUSE A GUARD IS READ FROM THE SOURCE (2026-12-29). This used to reduce each hit to
# File.kt:Symbol, which threw away the one thing that says whether the call can run: the line it is on. kotlinc
# reports a call whether or not it is guarded, so the first CI run of this check produced fourteen hits, eight of them
# behind a guard the source shows plainly - on the same line, on the line the call continues from, behind an early
# return in the enclosing function, or under an @RequiresApi on it. Fourteen allowlist lines would have recorded the
# matcher's blindness as reviewed judgement. minsdk-guards.py reads those guards; what it cannot judge it prints
# rather than dropping.
compile_app "$JAR:$CP" err2.txt out2
grep -oE "[A-Za-z]+\.kt:[0-9]+:[0-9]+: error: unresolved reference '[A-Za-z_]+'" "$WORK/err2.txt" \
  | sed -E "s|.*/||; s|:([0-9]+):[0-9]+: error: unresolved reference .|:\1:|; s|'$||" \
  | grep -vE ':(R|BuildConfig)$' | sort -u > "$WORK/hits_raw.txt"
python3 "$ROOT/tools/check/minsdk-guards.py" "$SRC" "$WORK/hits_raw.txt" > "$WORK/hits.txt" || {
  echo "minsdk-api  FAILED -- the guard filter did not run"; echo "::error::minsdk-api  FAILED -- the guard filter did not run"; exit 1; }

echo "minsdk-api  compiled against API $MIN, $(wc -l < "$WORK/hits.txt") symbol(s) above it"
sed -E 's/[[:space:]]*#.*//; /^[[:space:]]*$/d' "$ALLOW" | sort -u > "$WORK/allow.txt"
NEW=$(comm -23 "$WORK/hits.txt" "$WORK/allow.txt")
STALE=$(comm -13 "$WORK/hits.txt" "$WORK/allow.txt")
# A ROW THAT MATCHES NOTHING IS A RED (2026-12-29). "harmless, tidy when convenient" is how EasyVoiceTtsService.kt:2820
# sat in the list while the guard it described had moved to 2903: a commit inserted 91 lines, the row stopped matching,
# nothing said so, and the check failed on the line the row should have covered. The row is the record that a person
# looked at a guard, so a row that no longer names a real hit is a record that has gone out of date - and a line number
# in a text file is exactly the kind of fact a commit can invalidate without anyone noticing. The fix is one of two
# things and both are cheap: renumber the row, or delete it because the guard moved or went away.
if [ -n "$STALE" ]; then
  echo "  STALE ALLOWLIST ENTRIES -- rows that match no hit in this tree:"
  echo "$STALE" | sed 's/^/    /'
  echo "  A row is the record that someone read a guard. One that matches nothing is out of date: renumber it to the"
  echo "  line the hit is on now, or delete it if the guard moved into a shape the filter reads or the code is gone."
  STALE_VERDICT="$(echo "$STALE" | head -1) matches no hit in this tree: the row is out of date, so renumber or delete it"
  FAILED=1
fi
if [ -n "$NEW" ]; then
  echo "  NOT ALLOWLISTED -- these run above API $MIN with no reviewed guard:"
  echo "$NEW" | sed 's/^/    /'
  echo "  Each one is a NoClassDefFoundError or NoSuchMethodError on a real"
  echo "  device unless a Build.VERSION.SDK_INT guard keeps it from executing."
  echo "  Add the guard, then add the line to tools/check/minsdk-allowlist.txt."
  show_compiler_output
  VERDICT="$(echo "$NEW" | head -1) is not allowlisted: it is above API $MIN with no reviewed guard"
  FAILED=1
fi
# THE FIRST COMPILE'S VERDICT IS A VERDICT (2026-12-29). It was computed and then only printed: the exit at the bottom
# read FAILED alone, so a tree that did not build exited 0 as long as every API-24 hit was allowlisted - the same defect
# 0082 was written to close, one layer down and inverted. 0082 failed on a cascade it could not classify; this passed on
# a compile that plainly failed. The guard line below is silent when it is set, because "every one sits behind a
# reviewed SDK_INT guard" in the same output as "FAILED" is a contradiction, not a summary.
[ "${FAILED:-0}" = 0 ] && [ "${COMPILE1_FAILED:-0}" = 0 ] && echo "  every one sits behind a reviewed SDK_INT guard"
# THE FIRST COMPILE'S VERDICT, DELIVERED AFTER THE SECOND ONE'S INFORMATION (2026-12-29). The API-$MIN count above is
# printed either way because it is worth knowing; it is not a verdict when the tree did not build.
if [ "${COMPILE1_FAILED:-0}" = 1 ]; then
  echo "  and the first compile's own errors, which are why nothing above is a verdict:"
  show_compiler_output "$WORK/err1.txt"
fi
if [ "${FAILED:-0}" = 1 ] || [ "${COMPILE1_FAILED:-0}" = 1 ]; then
  # THE FLAG IS STILL HERE, BUT NOTHING PASSES IT (2026-12-29). --report-only existed for one reason: the allowlist
  # was in the old File.kt:Symbol shape while every hit has carried a line since minsdk-guards.py, so no row could
  # ever match and every hit read as unreviewed. 0058 re-reviewed the list into the line-carrying shape, so that
  # reason is gone; harness-compile.yml - the only call site - no longer passes the flag and takes this verdict.
  # The option stays for a caller that wants the verdict while it reviews a list, and it says in the log that it did
  # not gate. This is deliberately NOT continue-on-error in the workflow: that would tolerate a tree that did not
  # compile, and this does not. A first compile that failed still exits 1 here.
  if [ "${REPORT_ONLY:-0}" = 1 ] && [ "${COMPILE1_FAILED:-0}" = 0 ]; then
    echo "  REPORT ONLY -- --report-only was passed, so this run prints the verdict and does not gate."
    echo "  The list above is the verdict; nothing in it fails the job while the flag is set."
    exit 0
  fi
  # THE LAST LINE IS THE ONE annotate.sh CARRIES, so the verdict goes out here: after the report-only exit, because a
  # run that does not gate must not wear an ::error::, and last, because last is what is carried.
  if [ -n "${STALE_VERDICT:-}" ]; then
    verdict "$STALE_VERDICT"
  elif [ "${FAILED:-0}" = 1 ]; then
    verdict "${VERDICT:-a hit above API $MIN was not allowlisted}"
  else
    verdict "the app did not compile against API $MIN -- $(head -1 "$WORK/err1.txt" 2>/dev/null | sed 's/^[[:space:]]*//')"
  fi
  exit 1
fi
exit 0
