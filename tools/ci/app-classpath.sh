#!/usr/bin/env bash
# THE APP'S REAL CLASSPATH, STAGED WHERE A JOB WITHOUT THE ANDROID SDK CAN USE IT (2026-12-27).
#
# tools/check/classpath.init.gradle.kts asks Gradle for :app's debugCompileClasspath and writes every resolved jar to a
# file. That file names ABSOLUTE paths inside the Gradle caches, and for the AARs among them the paths are the classes
# jars AGP unpacked into caches/<version>/transforms/<hash>/classes.jar -- files that exist only on the machine that ran
# Gradle. A harness job has no Gradle and no SDK, so the file copied there verbatim would name jars that are not on it.
#
# So it is STAGED. Every resolved jar is copied into tools/.cache/app-cp/, the classpath file is rewritten to name those
# copies, and the copies travel to the harness jobs in a cache of their own. The fingerprint written beside them
# (tools/.cache/androidx-classpath.key, the same three files tools/bootstrap.sh and tools/check/minsdk-api.sh already
# fingerprint) is what makes a set written for other library versions unusable rather than quietly wrong: an AGP or
# catalog bump leaves the old jars on disk and only the fingerprint can tell.
#
#   tools/ci/app-classpath.sh stage <file Gradle wrote>   copy the jars in, write the classpath and its fingerprint
#   tools/ci/app-classpath.sh check                       can this checkout use it? one line, exit 0 when it can
#   tools/ci/app-classpath.sh value                       print the classpath when check passes, nothing when it does not
#
# CHECK IS DELIBERATELY STRICT: a set that names even one jar this machine does not have is not used at all. A partial
# classpath resolves some symbols and not others, so it reads as a broken harness rather than as a missing jar, and the
# person then debugs the subject instead of the classpath. Same reason it refuses a set with no fingerprint: "every jar
# is here" is not the same claim as "these are the jars this tree resolves".
#
# THE FAILURE IS LOUD ON PURPOSE. The harness scripts run `check` and, when it fails, say so in a CI annotation, because
# on that run a harness that goes red may be missing a dependency rather than wrong -- and a job that silently compiled
# against only the jars each harness names would be the very defect this machinery exists to delete, wearing a
# different coat.
set -uo pipefail

ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)
CACHE="$ROOT/tools/.cache"
CP_FILE="$CACHE/androidx-classpath.txt"
KEY_FILE="$CACHE/androidx-classpath.key"
STAGE="$CACHE/app-cp"

# The dependency set, defined once: the catalog, the wrapper and the app's build file. bootstrap.sh and minsdk-api.sh
# write and read the same fingerprint, so all four agree on what "stale" means.
cp_key() {
  cat "$ROOT/gradle/libs.versions.toml" "$ROOT/gradle/wrapper/gradle-wrapper.properties" \
      "$ROOT/app/build.gradle.kts" | sha256sum | cut -c1-64
}

# One line, always ending with what it means for the run. In CI it is an annotation so it lands in the run's summary
# where a person actually looks.
say() {
  if [ -n "${GITHUB_ACTIONS:-}" ]; then echo "::warning::app classpath: $*"; else echo "app classpath: $*"; fi
}
ok() { echo "app classpath: $*"; }

case "${1:-check}" in
  stage)
    src="${2:-}"
    [ -s "$src" ] || { echo "app-classpath: no resolved classpath at '${src}' -- nothing staged" >&2; exit 2; }
    rm -rf "$STAGE" "$CP_FILE" "$KEY_FILE"
    mkdir -p "$STAGE"
    : > "$CP_FILE.tmp"
    n=0
    bytes=0
    while IFS= read -r jar; do
      [ -n "$jar" ] || continue
      if [ ! -f "$jar" ]; then
        rm -rf "$STAGE" "$CP_FILE" "$KEY_FILE" "$CP_FILE.tmp"
        echo "app-classpath: Gradle named '$jar' and it is not a file -- nothing staged" >&2
        exit 1
      fi
      n=$((n + 1))
      # A FLAT NUMBER, NOT THE ORIGINAL NAME: every AAR's classes jar is called classes.jar, so the real names collide
      # dozens of times over. The number is stable for a given resolution order, which is all anything here needs.
      dest="$STAGE/$(printf '%03d' "$n").jar"
      cp "$jar" "$dest" || { rm -rf "$STAGE" "$CP_FILE" "$KEY_FILE" "$CP_FILE.tmp"; echo "app-classpath: could not copy '$jar'" >&2; exit 1; }
      [ -s "$dest" ] || { rm -rf "$STAGE" "$CP_FILE" "$KEY_FILE" "$CP_FILE.tmp"; echo "app-classpath: '$dest' came out empty" >&2; exit 1; }
      bytes=$((bytes + $(wc -c < "$dest")))
      printf '%s\n' "$dest" >> "$CP_FILE.tmp"
    done < "$src"
    if [ "$n" -eq 0 ]; then
      rm -rf "$STAGE" "$CP_FILE" "$KEY_FILE" "$CP_FILE.tmp"
      echo "app-classpath: '${src}' named no jars -- nothing staged" >&2
      exit 1
    fi
    mv -f "$CP_FILE.tmp" "$CP_FILE"
    cp_key > "$KEY_FILE"
    echo "app classpath: staged $n jar(s), $((bytes / 1024 / 1024)) MB in tools/.cache/app-cp (fingerprint $(cat "$KEY_FILE"))"
    ;;

  check)
    [ -s "$CP_FILE" ] || {
      say "tools/.cache/androidx-classpath.txt is not here (nothing has staged one in this checkout), so each harness compiles against only the jars it names"
      exit 1; }
    got=$(cat "$KEY_FILE" 2>/dev/null || true)
    [ -n "$got" ] || {
      say "tools/.cache/androidx-classpath.txt has no fingerprint beside it, so there is no way to tell which dependency set wrote it; it is not used and each harness compiles against only the jars it names"
      exit 1; }
    want=$(cp_key)
    if [ "$got" != "$want" ]; then
      say "the staged classpath was written for a different dependency set (fingerprint $got, this tree $want -- a catalog, wrapper or app/build.gradle.kts change), so it is stale and not used; each harness compiles against only the jars it names"
      exit 1
    fi
    total=0
    missing=0
    first=""
    while IFS= read -r jar; do
      [ -n "$jar" ] || continue
      total=$((total + 1))
      if [ ! -f "$jar" ]; then
        missing=$((missing + 1))
        [ -n "$first" ] || first="$jar"
      fi
    done < "$CP_FILE"
    if [ "$total" -eq 0 ]; then
      say "tools/.cache/androidx-classpath.txt lists no jars, so it is not used and each harness compiles against only the jars it names"
      exit 1
    fi
    if [ "$missing" -gt 0 ]; then
      say "$missing of the $total jar(s) it names are not on this machine (first: $first), so none of it is used and each harness compiles against only the jars it names"
      exit 1
    fi
    ok "$total jar(s) staged from Gradle, fingerprint $got, prepended to every harness's own"
    ;;

  value)
    if bash "$ROOT/tools/ci/app-classpath.sh" check > /dev/null 2>&1; then
      tr '\n' ':' < "$CP_FILE"
    fi
    ;;

  *)
    echo "usage: tools/ci/app-classpath.sh [stage <resolved-file> | check | value]" >&2
    exit 2
    ;;
esac
