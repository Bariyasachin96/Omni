#!/usr/bin/env bash
# THE INSTALL PATH THE PHONE RUNS, AND THE TREE IT WRITES (2026-12-23).
#
# The data proof (tools/verify/espeaktree.sh) unpacks the shipped archives with its OWN
# xz and zipfile calls, so it proves the archives and the app's compile, not PiperEngine's
# Kotlin install: a change there that wrote a different tree would be seen by nothing.
# This harness lifts that code out of PiperEngine.kt and runs it against a real assets
# directory, then checks the tree it wrote:
#
#   * every entry of the core archive is at the same path with the archive's SHA-256 and
#     size, the four tables are where eSpeak looks for them, and the version stamp holds
#     the asset's version;
#   * a language's file and its dictionary sources land where eSpeak looks (the language
#     file in the data directory, the sources in dictsource/), each with the catalogue's
#     SHA-256 and size, and the language then reads as ready;
#   * a second install of the same language fetches nothing;
#   * a stale version stamp unpacks the tables again and rewrites the stamp.
#
#   run.sh                 the tree's own assets (app/espeak/assets/piper)
#   EV_NEG=wrongpath|skipfile|staleversion|dirwipe|nosourcecheck   break the install on purpose; each must FAIL
#   nosourcecheck removes the SOURCES_GONE check that stands between a source taken after the fetch and the ENOENT
#   (2026-12-24). It cannot reproduce the ENOENT itself - this harness's compiler is a stand-in - only the assertion
#   going red when the check is gone.
#   dirwipe puts the directory-wide sources.deleteRecursively() back in place of deleteOwnSources(dir, one), which is
#   the defect the scoped delete fixed: "the other language's source is still there after a failed fetch" must go red.
#
# WHAT IT DOES NOT PROVE, said here rather than implied: the dictionary compile (the
# native compiler is espeaktree.sh's proof, docs/INVARIANTS.md 59), the network itself
# (the fetch is replaced by a local copy, so the install's own checks are what run), and nothing
# about the marker's move beyond the JVM's own: publish() has no platform gate left to substitute -
# minSdk is 26 and the renameTo fallback is gone from the app - so the move this harness runs is the
# app's own code, unsubstituted, on whatever Files.move the runner's JDK provides.
set -uo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
NEG=${EV_NEG:-}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-espeakunpack${NEG:+-$NEG}
SVC=$ROOT/app/src/main/java/com/sachinbaria/easyvoice/PiperEngine.kt
# THE ASSETS ROOT, NOT THE DIRECTORY INSIDE IT (2026-12-24). PiperEngine asks for "piper/espeak-ng-core.zip.xz"
# (CORE_ASSET, PiperEngine.kt:536), i.e. relative to app/espeak/assets - and this passed app/espeak/assets/piper as
# the root, so with the REAL assets present the harness asked for piper/piper/<name> and died with
# FileNotFoundException before its first assertion. With the real assets ABSENT it built a synthetic fixture rooted
# correctly and PASSED. So its green was the fake-data path and its red was the real-data path, and the red was read
# as a crash. It had never once run against the data the app actually ships.
ASSETS=$ROOT/app/espeak/assets
rm -rf "$WORK"; mkdir -p "$WORK"

# THE FIXTURE. With the real assets present (CI builds them first) the harness reads them;
# without them it builds a small one of the same shape, so the harness can be run on a
# laptop - and says which of the two it used, because a synthetic tree proves the code and
# not the data.
if [ -s "$ASSETS/piper/espeak-ng-core.zip.xz" ] && [ -s "$ASSETS/piper/espeak-languages.txt.xz" ] \
   && [ -s "$ASSETS/piper/espeak-ng-data.version" ]; then
  USE_ASSETS=$ASSETS
  # the files the catalogue's F lines name, as eSpeak NG's repository holds them
  USE_SOURCES=$ROOT/app/src/main/cpp/espeak_src
  WHICH_ASSETS="the tree's own"
  echo "assets: the tree's own ($ASSETS/piper)"
else
  USE_ASSETS=$WORK/fixture
  USE_SOURCES=$WORK/fixture/sources
  WHICH_ASSETS="a SYNTHETIC fixture"
  echo "assets: a SYNTHETIC fixture (the tree has none -- run tools/ci/espeak.sh for the real ones)"
  python3 - "$USE_ASSETS" <<'PY'
import hashlib, lzma, os, sys, zipfile
out = sys.argv[1]
src = os.path.join(out, "sources")
os.makedirs(os.path.join(src, "dictsource"), exist_ok=True)
os.makedirs(os.path.join(src, "lang"), exist_ok=True)

def write(path, data):
    full = os.path.join(src, path)
    os.makedirs(os.path.dirname(full), exist_ok=True)
    open(full, "wb").write(data)
    return hashlib.sha256(data).hexdigest(), len(data)

files = {}
files["lang/hi"] = write("lang/hi", b"language hi\n")
files["dictsource/hi_list"] = write("dictsource/hi_list", b"hello\thi\n" * 40)
files["dictsource/hi_rules"] = write("dictsource/hi_rules", b".group hi\n" * 20)

os.makedirs(os.path.join(out, "piper"), exist_ok=True)
# the core: the four tables and one voice variant, zipped and xz'd as the build does
tables = {"espeak-ng-data/phondata": b"phondata" * 100, "espeak-ng-data/phontab": b"phontab" * 50,
          "espeak-ng-data/phonindex": b"phonindex" * 50, "espeak-ng-data/intonations": b"inton" * 40,
          "espeak-ng-data/voices/!v/f1": b"voice f1\n"}
zpath = os.path.join(out, "piper", "core.zip")
with zipfile.ZipFile(zpath, "w", zipfile.ZIP_STORED) as z:
    for name, data in tables.items():
        z.writestr(name, data)
raw = open(zpath, "rb").read()
open(os.path.join(out, "piper", "espeak-ng-core.zip.xz"), "wb").write(lzma.compress(raw, preset=9))
os.remove(zpath)

lines = ["L hi lang/hi - - 0 dictsource/hi_list,dictsource/hi_rules"]
for path, (sha, size) in sorted(files.items()):
    lines.append("F %s %s %d" % (path, sha, size))
catalog = ("\n".join(lines) + "\n").encode()
open(os.path.join(out, "piper", "espeak-languages.txt.xz"), "wb").write(lzma.compress(catalog, preset=9))
open(os.path.join(out, "piper", "espeak-ng-data.version"), "w").write("fixture-commit\n")
print("fixture: 1 language, %d files, %d tables" % (len(files), len(tables)))
PY
fi

python3 "$HERE/gen.py" "$SVC" "$HERE/Driver.kt" "$WORK/Check.kt" "$NEG" || exit 1
. "$ROOT/tools/verify/libjar.sh"
XZ=$(lib_xz) || { echo "could not fetch the xz jar"; exit 1; }
rm -f "$WORK/check.jar"
"$KOTLINC" -nowarn -cp "$XZ" "$WORK/Check.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v -e '^warning' -e '^Picked up' || true
[ -f "$WORK/check.jar" ] || { echo "did not compile"; exit 1; }
# A LIFT THAT NAMES SOMETHING NOTHING PROVIDES IS A RED HERE, NOT AT RUN TIME (2026-12-30). liftcheck.py reads the
# generated file and names a call that is a function in the app's own source but neither declared nor lifted - the shape
# that broke restore, persist and audiofocus on 2026-12-30 (an app change inside a lifted function, or a deleted object a
# lift still named). A report here is a failure; an empty answer is the pass. Proved on this harness both ways: silent on
# the lift as it stands, and it names the probe when one is planted (0162's message carries both runs).
set +e
LC=$(python3 "$ROOT/tools/ci/liftcheck.py" --app "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/PiperEngine.kt" --declares "$HERE/Driver.kt" "$WORK/Check.kt")
lcrc=$?
set -e
if [ "$lcrc" -ne 0 ] || [ -n "$LC" ]; then echo "$LC"; echo "espeakunpack: liftcheck - the lift names something nothing provides (see above)"; exit 1; fi

# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

java -cp "$WORK/check.jar:$XZ" CheckKt "$USE_ASSETS" "$USE_SOURCES" "$WORK/files" "$WHICH_ASSETS" 2>&1 | grep -v JAVA_TOOL
