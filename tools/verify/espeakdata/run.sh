#!/usr/bin/env bash
# THE eSPEAK NG DATA AS IT SHIPS (2026-12-11: a stored zip compressed with xz,
# 9.2 -> 7.2 MB). Runs the app's REAL unpack (PiperEngine.ensureEspeak, lifted by
# gen.py) over the asset tools/ci/espeak.sh wrote, with XZ for Java at the
# catalog's version, and compares every file with an independent reading (the
# xz command and Python's zipfile) -- or with EV_REFERENCE=<dir>, a tree unpacked
# from the zip of the builds before. A damaged copy must be refused.
#   run.sh        EV_NEG=noxz breaks the lifted reader (must FAIL)
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-espeakdata${EV_NEG:+-$EV_NEG}
ASSET=$ROOT/app/espeak/assets/piper/espeak-ng-data.zip.xz
[ -s "$ASSET" ] || { echo "no $ASSET: run tools/ci/espeak.sh"; exit 1; }
source "$ROOT/tools/verify/libjar.sh"
XZ=$(libjar xz https://repo1.maven.org/maven2 org/tukaani xz)
rm -rf "$WORK"; mkdir -p "$WORK"
python3 "$HERE/gen.py" "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/PiperEngine.kt" "$WORK/Unpack.kt"
case "${EV_NEG:-}" in
  noxz) sed -i 's/ZipInputStream(XZInputStream(java.io.FileInputStream(asset).buffered()).buffered(1 shl 16))/ZipInputStream(java.io.FileInputStream(asset).buffered())/' "$WORK/Unpack.kt"
        grep -q 'ZipInputStream(java.io.FileInputStream(asset).buffered())' "$WORK/Unpack.kt" || { echo "EV_NEG=noxz changed nothing"; exit 1; } ;;
  "") ;;
  *) echo "unknown EV_NEG"; exit 1 ;;
esac
REF=${EV_REFERENCE:-}
if [ -z "$REF" ]; then
  REF=$WORK/reference
  xz -dc "$ASSET" > "$WORK/stored.zip"
  python3 -I -c 'import sys, zipfile; z = zipfile.ZipFile(sys.argv[1]); assert all(i.compress_type == zipfile.ZIP_STORED for i in z.infolist()), "an entry is not stored"; z.extractall(sys.argv[2])' "$WORK/stored.zip" "$REF"
fi
cp "$HERE/Driver.kt" "$WORK/Driver.kt"
"$KOTLINC" -nowarn -cp "$XZ" "$WORK/Unpack.kt" "$WORK/Driver.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v -e '^warning' -e '^Picked up' || true
[ -f "$WORK/check.jar" ] || { echo "did not compile"; exit 1; }
java -cp "$WORK/check.jar:$XZ" DriverKt "$ASSET" "$REF" "$WORK" 2>&1 | grep -v -e JAVA_TOOL -e '^Picked up'
