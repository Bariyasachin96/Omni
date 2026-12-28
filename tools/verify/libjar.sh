# Sourced by the harnesses that compile app code calling a library (owner,
# 2026-11-19: the app uses androidx.collection's LruCache and Okio's utf8Size
# where it had hand-written code). Fetches the library's JVM jar once, at the
# version gradle/libs.versions.toml declares, into tools/.cache, and prints the
# path -- so a harness runs the same library the APK ships.
#   libjar <catalog key> <repository> <group path> <artifact>
libjar() {
  local key=$1 repo=$2 gpath=$3 art=$4 root v f
  root=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)
  v=$(sed -n "s/^$key *= *\"\([^\"]*\)\".*/\1/p" "$root/gradle/libs.versions.toml")
  [ -n "$v" ] || { echo "libjar: the catalog has no version '$key'" >&2; return 1; }
  f="$root/tools/.cache/$art-$v.jar"
  # FETCHED BESIDE ITSELF AND RENAMED, SO TWO HARNESSES BUILDING AT ONCE CANNOT HALF-WRITE ONE JAR
  # (2026-12-23, CI health: tools/ci/harness-compile.sh now builds several harnesses in parallel). The
  # old form also reused a partial file, because it tested only that the file was non-empty.
  # THE DIRECTORY FIRST (2026-12-25). This fetched into tools/.cache without making it, so on a box where that directory does
  # not exist yet - a fresh clone, or any machine that caches the toolchain elsewhere and links it in later - the curl fails and
  # the harness says "libjar: could not fetch <artifact> <version>", naming the network when the problem is a missing
  # directory. Found on langview's ICU4J fetch, which had the same defect on its own line; this one is shared by every harness
  # that needs a library jar, so it is fixed here once.
  mkdir -p "$root/tools/.cache"
  if [ ! -s "$f" ]; then
    local tmp="$f.tmp.$$"
    curl -sfL --retry 3 --retry-delay 2 --retry-connrefused --connect-timeout 20 -m 300 -o "$tmp" "$repo/$gpath/$art/$v/$art-$v.jar" || { rm -f "$tmp"; echo "libjar: could not fetch $art $v" >&2; return 1; }
    [ -s "$tmp" ] || { rm -f "$tmp"; echo "libjar: fetched an empty $art $v" >&2; return 1; }
    mv -f "$tmp" "$f" 2>/dev/null || rm -f "$tmp"
    [ -s "$f" ] || { echo "libjar: could not place $art $v" >&2; return 1; }
  fi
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
lib_icu() {
  local root f
  root=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)
  f="$root/tools/.cache/icu4j-79.1.jar"
  mkdir -p "$root/tools/.cache"
  if [ ! -s "$f" ]; then
    curl -sfL --retry 3 --retry-delay 2 --retry-connrefused --connect-timeout 20 -m 300 \
      -o "$f.tmp.$$" https://repo1.maven.org/maven2/com/ibm/icu/icu4j/79.1/icu4j-79.1.jar \
      && mv -f "$f.tmp.$$" "$f" || { rm -f "$f.tmp.$$"; echo "lib_icu: could not fetch ICU4J 79.1" >&2; return 1; }
  fi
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
