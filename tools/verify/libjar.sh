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
