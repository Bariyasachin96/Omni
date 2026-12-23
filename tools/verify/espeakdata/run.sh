#!/usr/bin/env bash
# THE eSPEAK NG DATA AS IT SHIPS, SET UP BY THE APP'S OWN CODE (2026-12-11: a
# stored zip compressed with xz; 2026-12-16: the dictionaries in it as their
# sources, compiled on the phone). Runs the REAL PiperEngine.unpackEspeak -- with
# the real PiperNative declarations and PiperVoices.hexDigest, lifted by gen.py --
# on the real piper_bridge.c and eSpeak NG built for this machine
# (tools/verify/piperhost.sh), over the asset tools/ci/espeak.sh wrote, with XZ
# for Java and Okio at the catalog's versions, and compares the tree it leaves
# with an independent reading: the tables by the xz command and Python's zipfile,
# the dictionaries by the manifest's SHA-256 -- or, with EV_REFERENCE=<dir> (an
# espeak-ng-data tree from the builds before, which shipped compiled
# dictionaries), with that tree, file for file. A damaged copy must be refused,
# and so must a dictionary source changed inside a valid archive.
#   EV_NEG=noxz         breaks the lifted reader (must FAIL)
#   EV_NEG=nocheck      the lifted code skips the manifest's hash (must FAIL)
#   EV_NEG=keepsources  the lifted code leaves the sources behind (must FAIL)
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-espeakdata${EV_NEG:+-$EV_NEG}
ASSET=$ROOT/app/espeak/assets/piper/espeak-ng-data.zip.xz
APP=$ROOT/app/src/main/java/com/sachinbaria/easyvoice
[ -s "$ASSET" ] || { echo "no $ASSET: run tools/ci/espeak.sh"; exit 1; }
source "$ROOT/tools/verify/libjar.sh"
XZ=$(libjar xz https://repo1.maven.org/maven2 org/tukaani xz)
OKIO=$(libjar okio https://repo1.maven.org/maven2 com/squareup/okio okio-jvm)
HOST=$(bash "$ROOT/tools/verify/piperhost.sh")
rm -rf "$WORK"; mkdir -p "$WORK"
python3 "$HERE/gen.py" "$APP/PiperEngine.kt" "$APP/PiperVoices.kt" "$WORK/Unpack.kt"
case "${EV_NEG:-}" in
  noxz) sed -i 's/ZipInputStream(XZInputStream(java.io.FileInputStream(asset).buffered()).buffered(1 shl 16))/ZipInputStream(java.io.FileInputStream(asset).buffered())/' "$WORK/Unpack.kt"
        grep -q 'ZipInputStream(java.io.FileInputStream(asset).buffered())' "$WORK/Unpack.kt" || { echo "EV_NEG=noxz changed nothing"; exit 1; } ;;
  nocheck) perl -0pi -e 's/if \(status != 0 \|\| made\.length\(\) != dictionary\.size \|\|\s*PiperVoices\.hexDigest\(made, MessageDigest\.getInstance\("SHA-256"\)\) != dictionary\.sha256\)/if (status != 0)/' "$WORK/Unpack.kt"
           grep -q 'if (status != 0)$' "$WORK/Unpack.kt" || { echo "EV_NEG=nocheck changed nothing"; exit 1; } ;;
  keepsources) perl -0pi -e 's/for \(file in dictionary\.files\) File\(sources, file\)\.delete\(\)//; s/sources\.deleteRecursively\(\)//' "$WORK/Unpack.kt"
               grep -q 'sources.deleteRecursively()' "$WORK/Unpack.kt" && { echo "EV_NEG=keepsources changed nothing"; exit 1; } ;;
  "") ;;
  *) echo "unknown EV_NEG"; exit 1 ;;
esac
# The independent reading of the asset, and the same archive with one word added
# to the English list (a valid archive: the zip and xz checks pass).
xz -dc "$ASSET" > "$WORK/stored.zip"
python3 -I - "$WORK/stored.zip" "$WORK/unpacked" "$WORK/changed.zip" <<'EOF'
import sys, zipfile
src, out, changed = sys.argv[1:4]
z = zipfile.ZipFile(src)
assert all(i.compress_type == zipfile.ZIP_STORED for i in z.infolist()), "an entry is not stored"
z.extractall(out)
with zipfile.ZipFile(changed, "w", zipfile.ZIP_STORED) as w:
    for i in z.infolist():
        raw = z.read(i)
        if i.filename == "dictsource/en_list": raw += b"\nzzqqxx\tz'Ik\n"
        w.writestr(i, raw)
EOF
xz -T1 -0 -c "$WORK/changed.zip" > "$WORK/changed.xz"
cp "$HERE/Driver.kt" "$WORK/Driver.kt"
"$KOTLINC" -nowarn -cp "$XZ:$OKIO" "$WORK/Unpack.kt" "$WORK/Driver.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v -e '^warning' -e '^Picked up' || true
[ -f "$WORK/check.jar" ] || { echo "did not compile"; exit 1; }
# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh). Without
# it the gate would unpack and verify the whole eSpeak tree, and a mismatch would
# read as a compile failure.
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

java -Dev.piperlib="$HOST/libpiperhost.so" -cp "$WORK/check.jar:$XZ:$OKIO" com.sachinbaria.easyvoice.DriverKt \
  "$ASSET" "$WORK/unpacked" "$WORK" "$WORK/changed.xz" ${EV_REFERENCE:+"$EV_REFERENCE"} 2>&1 | grep -v -e JAVA_TOOL -e '^Picked up'
