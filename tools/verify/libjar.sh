# Sourced by the harnesses that compile app code calling a library (owner,
# 2026-11-19: the app uses androidx.collection's LruCache and Okio's utf8Size
# where it had hand-written code). Fetches the library's JVM jar once, at the
# version gradle/libs.versions.toml declares, into tools/.cache, and prints the
# path -- so a harness runs the same library the APK ships.
#   libjar <catalog key> <repository> <group path> <artifact>
#
# AND IT CHECKS THE JAR IS THE PUBLISHED ARTIFACT (2026-12-29). Until today the only test was "the file is
# not empty", so a jar that an interrupted fetch had truncated, that a cache had carried over from a
# different version's build, or that something other than the repository had served, went onto a harness
# classpath silently. That is worth more than it looks: on 2026-12-29 the piper harness compared our
# chunked decode against Piper's own whole-model decode and read 4.74e-06 on one run and 0.000566 on
# another, with the models, the ids, the sample counts and the chunk plan all identical or pinned. One
# candidate for a difference like that is the runtime the comparison links against - and nothing in the
# harness or in CI could have said whether the ONNX Runtime jar was the one Maven publishes, because no
# checksum was ever read. So the repository's own published checksum is fetched beside the jar, checked
# against the bytes, and kept in a sidecar file so every later use re-checks the cached jar locally.
#
# sha256 when the repository publishes one (dl.google.com does), otherwise sha1 (repo1.maven.org publishes
# sha1 and md5 only, for every artifact this file fetches). A repository that publishes neither is refused
# rather than trusted: EV_LIBJAR_UNVERIFIED=1 accepts it and says so out loud.
# THE DIGEST OF A FILE, by the algorithm named in the sidecar.
_libjar_digest() {
  case $2 in
    sha256) sha256sum "$1" | cut -d' ' -f1 ;;
    sha1) sha1sum "$1" | cut -d' ' -f1 ;;
    *) return 1 ;;
  esac
}

# THE PUBLISHED CHECKSUM, as "<algo> <hex>" in $2: sha256 if the repository has one, else sha1, else fail.
_libjar_published() {
  local url=$1 out=$2 algo d tmp
  tmp="$out.tmp.$$"
  for algo in sha256 sha1; do
    if curl -sfL --retry 3 --retry-delay 2 --retry-connrefused --connect-timeout 20 -m 60 -o "$tmp" "$url.$algo"; then
      d=$(tr -d ' \t\r\n' < "$tmp" | tr 'A-F' 'a-f')
      case $algo in
        sha256) [ "${#d}" -eq 64 ] && { printf '%s %s\n' "$algo" "$d" > "$out"; rm -f "$tmp"; return 0; } ;;
        sha1) [ "${#d}" -eq 40 ] && { printf '%s %s\n' "$algo" "$d" > "$out"; rm -f "$tmp"; return 0; } ;;
      esac
      rm -f "$tmp"
    fi
  done
  rm -f "$tmp"
  return 1
}

# ONE JAR AGAINST ITS PUBLISHED CHECKSUM. <file> <jar url> <sidecar> <what>
_libjar_verify() {
  local file=$1 url=$2 side=$3 what=$4 algo want got
  if [ -s "$side" ]; then
    read -r algo want < "$side"
  elif _libjar_published "$url" "$side"; then
    # THE SIDECAR HAS JUST BEEN WRITTEN, SO READ IT BACK (2026-12-29). _libjar_published writes the file and
    # does not set this function's variables; without this read, a jar with no sidecar yet - which is every jar
    # on a cold cache - reached the comparison below with algo and want unset, and under `set -u` that is an
    # unbound variable rather than an empty one. Found by running the harness-inputs prefetch, which uses
    # set -euo pipefail, in a clean worktree: "line 62: algo: unbound variable". The tests that missed it ran
    # without set -u, which is why the first call for every jar looked fine.
    read -r algo want < "$side"
  else
    if [ "${EV_LIBJAR_UNVERIFIED:-0}" = 1 ]; then
      echo "libjar: $what publishes no sha256 and no sha1 - accepted UNVERIFIED because EV_LIBJAR_UNVERIFIED=1" >&2
      return 0
    fi
    echo "libjar: $what publishes no sha256 and no sha1 ($url.sha256, $url.sha1), so there is nothing to check the jar against; refusing it. Set EV_LIBJAR_UNVERIFIED=1 to accept it unverified." >&2
    return 1
  fi
  got=$(_libjar_digest "$file" "$algo")
  if [ "$got" != "$want" ]; then
    echo "libjar: $what is NOT the published artifact: $algo of the file is $got, the repository publishes $want ($url)." >&2
    rm -f "$side"
    # 2, NOT 1: the bytes are wrong, which the caller may be able to fix by fetching the jar again. 1 stays "there
    # is nothing to check against", which no amount of refetching will change.
    return 2
  fi
  return 0
}

# FETCH, CHECK, PLACE. <url> <jar file> <sidecar> <what>. One attempt: a mismatch here is the repository's answer,
# so it fails rather than retrying itself.
_libjar_fetch() {
  local url=$1 f=$2 side=$3 what=$4 tmp
  tmp="$f.tmp.$$"
  curl -sfL --retry 3 --retry-delay 2 --retry-connrefused --connect-timeout 20 -m 300 -o "$tmp" "$url" \
    || { rm -f "$tmp"; echo "libjar: could not fetch $what" >&2; return 1; }
  [ -s "$tmp" ] || { rm -f "$tmp"; echo "libjar: fetched an empty $what" >&2; return 1; }
  _libjar_verify "$tmp" "$url" "$side" "$what" || { rm -f "$tmp"; return 1; }
  mv -f "$tmp" "$f" 2>/dev/null || { rm -f "$tmp"; echo "libjar: could not place $what" >&2; return 1; }
  [ -s "$f" ] || { echo "libjar: could not place $what" >&2; return 1; }
  return 0
}

libjar() {
  local key=$1 repo=$2 gpath=$3 art=$4 root v f side url rc
  root=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)
  v=$(sed -n "s/^$key *= *\"\([^\"]*\)\".*/\1/p" "$root/gradle/libs.versions.toml")
  [ -n "$v" ] || { echo "libjar: the catalog has no version '$key'" >&2; return 1; }
  f="$root/tools/.cache/$art-$v.jar"
  side="$f.checksum"
  url="$repo/$gpath/$art/$v/$art-$v.jar"
  # FETCHED BESIDE ITSELF AND RENAMED, SO TWO HARNESSES BUILDING AT ONCE CANNOT HALF-WRITE ONE JAR
  # (2026-12-23, CI health: tools/ci/harness-compile.sh now builds several harnesses in parallel). The
  # old form also reused a partial file, because it tested only that the file was non-empty.
  # THE DIRECTORY FIRST (2026-12-25). This fetched into tools/.cache without making it, so on a box where that directory does
  # not exist yet - a fresh clone, or any machine that caches the toolchain elsewhere and links it in later - the curl fails and
  # the harness says "libjar: could not fetch <artifact> <version>", naming the network when the problem is a missing
  # directory. Found on langview's ICU4J fetch, which had the same defect on its own line; this one is shared by every harness
  # that needs a library jar, so it is fixed here once.
  mkdir -p "$root/tools/.cache"
  if [ -s "$f" ]; then
    # THE CACHED JAR IS CHECKED TOO. The cache is exactly where a bad jar would sit and be reused by every
    # harness for the rest of the day, so "it is already here" is not a reason to skip the check.
    _libjar_verify "$f" "$url" "$side" "$art $v" && { echo "$f"; return 0; }
    rc=$?
    [ "$rc" -eq 2 ] || return 1
    # A CACHED JAR THAT IS NOT THE PUBLISHED ONE IS REPLACED, NOT FATAL (2026-12-29). One bad jar in a cache
    # entry - a half-restored cache, an entry that belonged to another artifact - otherwise reads as a permanent
    # red that names nothing, and the fix is to fetch the jar again. Once: if the fresh copy is wrong too, the
    # repository is the problem and looping would only make the failure slower.
    echo "libjar: the cached $art $v is not the published jar; fetching it again and checking the fresh copy" >&2
    rm -f "$f" "$side"
  fi
  _libjar_fetch "$url" "$f" "$side" "$art $v" || return 1
  echo "$f"
}
lib_collection() { libjar collection https://dl.google.com/android/maven2 androidx/collection collection-jvm; }
lib_okio() { libjar okio https://repo1.maven.org/maven2 com/squareup/okio okio-jvm; }
# ONNX Runtime's desktop jar (its classes are the Android aar's, ai.onnxruntime,
# with the native library for the desktop inside): the Piper harness runs the
# app's inference code on it (tools/verify/piper).
lib_ort() { libjar onnxruntime https://repo1.maven.org/maven2 com/microsoft/onnxruntime onnxruntime; }
lib_xz() { libjar xz https://repo1.maven.org/maven2 org/tukaani xz; }
# THE APP'S KOTLINX JSON LAYER, WHEN A LIFTED FILE CALLS IT (2026-12-28). The app moved its three Piper JSON files onto
# kotlinx-serialization, so a harness that lifts PiperEngine's Config or PiperVoices' parse now compiles code that says
# `json.audio.sampleRate` over a @Serializable class, or calls the `piperJson` instance the app declares in PiperJson.kt.
# That needs three things the harness classpath did not have: the two runtime jars, and the compiler plugin that
# GENERATES the serializers - without the plugin a @Serializable class compiles and then throws at its first use, which
# is the failure the app's own comment records. The plugin ships inside the kotlinc the harnesses already use, so its
# version is the catalog's Kotlin exactly, and the runtime jars come from the catalog's kotlinxSerialization, the -jvm
# artifacts: the plain ones are multiplatform metadata jars with no classes in them, the same trap as okio.
lib_serialization_core() { libjar kotlinxSerialization https://repo1.maven.org/maven2 org/jetbrains/kotlinx kotlinx-serialization-core-jvm; }
lib_serialization_json() { libjar kotlinxSerialization https://repo1.maven.org/maven2 org/jetbrains/kotlinx kotlinx-serialization-json-jvm; }
lib_serialization_plugin() {
  local root
  root=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)
  echo "$root/tools/.cache/kotlinc/lib/kotlinx-serialization-compiler-plugin.jar"
}
# ONE QUESTION, ASKED OF THE LIFTED FILE: does it call the app's JSON layer? A tree whose app still reads JSON with
# org.json answers no, and then every harness that asks leaves its classpath exactly as it was.
lib_uses_piperjson() { grep -qE 'piperJson|PiperConfigJson|PiperCatalogueEntry|PiperSplitJson' "$1"; }

# ICU4J, THE JAR BEHIND THE android.icu STAND-IN (2026-12-26). The harnesses compile
# app code that calls android.icu; tools/verify/androidstub/android/icu/ answers from
# this jar, so every harness that compiles such a file needs it on the classpath.
# ONE PLACE FOR THE VERSION: it is the release tools/ci/harness-inputs.sh prefetches
# and namesearch already measures against, so the stand-in and the gate cannot drift
# to two jars without this line changing.
# CHECKED LIKE EVERY OTHER JAR HERE (2026-12-29). This one has its own fetch rather than going through
# libjar - its version is not a catalog key - so it used to be the last jar in this file that was trusted
# because it arrived. It now goes through the same two functions libjar uses: a cached jar that is not the
# published one is replaced once and the fresh copy is checked before it is placed, and a repository with
# nothing to check against still fails.
lib_icu() {
  local root f side url rc
  root=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)
  f="$root/tools/.cache/icu4j-79.1.jar"
  side="$f.checksum"
  url=https://repo1.maven.org/maven2/com/ibm/icu/icu4j/79.1/icu4j-79.1.jar
  mkdir -p "$root/tools/.cache"
  if [ -s "$f" ]; then
    _libjar_verify "$f" "$url" "$side" "icu4j 79.1" && { echo "$f"; return 0; }
    rc=$?
    [ "$rc" -eq 2 ] || return 1
    echo "lib_icu: the cached ICU4J 79.1 is not the published jar; fetching it again and checking the fresh copy" >&2
    rm -f "$f" "$side"
  fi
  _libjar_fetch "$url" "$f" "$side" "icu4j 79.1" || return 1
  echo "$f"
}

# THE APP'S REAL CLASSPATH AS A FUNCTION, for a harness that wants it without going through EV_APP_CP: prints the
# Gradle-written file's entries as one classpath string, or nothing when Gradle has not written one. Read the comment
# on the block in tools/ci/harness-compile.sh for why the harnesses prefer this file over the jars they name.
app_classpath() {
  local root
  root=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)
  # tools/ci/app-classpath.sh owns the decision (present, written for this dependency set, every jar on this machine);
  # this is the same answer for a harness that wants it in a variable rather than through EV_APP_CP.
  bash "$root/tools/ci/app-classpath.sh" value 2> /dev/null
}
