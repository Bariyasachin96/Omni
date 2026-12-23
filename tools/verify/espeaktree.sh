#!/usr/bin/env bash
# The eSpeak NG data as it is on the phone, for the harnesses that speak with it
# (tools/verify/piper, registernatives): <out>/espeak-ng-data -- the core asset's
# tables as they are, plus every language's files and compiled dictionary.
#
# BUILT FROM THE ASSETS THE APP SHIPS (2026-12-23). This used to unpack
# piper/espeak-ng-data.zip.xz, the whole-data archive the app retired when the data
# was split into a core archive plus per-language downloads; the two harnesses that
# read the old archive are gone and this helper read it too, so piper failed with
# "No such file or directory". It now does what the phone does: unpack the core,
# take each language's files from the catalogue (espeak-languages.txt.xz, whose F
# lines carry every file with its SHA-256 and size), and compile the dictionaries
# with the app's own compile (piper_bridge.c espeakCompile, built for this machine
# by piperhost.sh), checking each against the catalogue.
#   espeaktree.sh <out>
set -euo pipefail
ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)
OUT=${1:?usage: espeaktree.sh <out>}
ASSETS="$ROOT/app/espeak/assets/piper"
CORE="$ASSETS/espeak-ng-core.zip.xz"
CATALOG="$ASSETS/espeak-languages.txt.xz"
SRC="$ROOT/app/src/main/cpp/espeak_src"
[ -s "$CORE" ] && [ -s "$CATALOG" ] || { echo "no $CORE or $CATALOG: run tools/ci/espeak.sh"; exit 2; }
[ -d "$SRC/dictsource" ] || { echo "no $SRC/dictsource: run tools/ci/espeak.sh"; exit 2; }
HOST=$(bash "$ROOT/tools/verify/piperhost.sh")
rm -rf "$OUT"; mkdir -p "$OUT"
xz -dc "$CORE" > "$OUT/core.zip"
python3 -I -c 'import sys, zipfile; zipfile.ZipFile(sys.argv[1]).extractall(sys.argv[2])' "$OUT/core.zip" "$OUT"
rm -f "$OUT/core.zip"
xz -dc "$CATALOG" > "$OUT/languages.txt"
python3 -I - "$OUT" "$SRC" <<'EOF'
import hashlib, os, shutil, sys
out, src = sys.argv[1], sys.argv[2]
files, manifest, missing = {}, [], []
for line in open(os.path.join(out, "languages.txt")):
    f = line.split()
    if not f: continue
    if f[0] == "F":
        files[f[1]] = (f[2], int(f[3]))
    elif f[0] == "L" and f[3] != "-":
        # A LANGUAGE WITH NO DICTIONARY OF ITS OWN NAMES "-" (fo, for one): there is
        # nothing to compile and the manifest must not name it. And several languages
        # share one dictionary (cmn with cmn-Latn-pinyin, ru with ru-LV and ru-cl, yue
        # with yue-Latn-jyutping): the phone compiles it once, so the manifest names it
        # once - compiling it twice would rewrite the file the check then compares.
        entry = (f[3], f[4], int(f[5]))
        if entry not in manifest:
            manifest.append(entry)
# THE EXTRA LISTX FILES GO FLAT (2026-12-23): eSpeak's compile opens
# "<dictsource>/<dict>_listx", not "<dictsource>/extra/<dict>_listx" - the build's
# cmake puts them in extra/ and passes that directory in, while the phone downloads
# them and compiles with the flat name. Keeping the extra/ subdirectory here made the
# app's own compile miss them, and cmn, ru and yue came out at a fraction of the size
# the catalogue records (cmn 72,543 against 1,566,347) - which looked like a defect in
# the app and was this helper's path.
for path, (sha, size) in files.items():
    dest = os.path.join(out, path)
    if "/extra/" in path:
        dest = os.path.join(out, "dictsource", os.path.basename(path))
    os.makedirs(os.path.dirname(dest), exist_ok=True)
    if os.path.isfile(dest) and os.path.getsize(dest) == size:
        raw = open(dest, "rb").read()
        if hashlib.sha256(raw).hexdigest() == sha: continue
    shutil.copyfile(os.path.join(src, path), dest)
    raw = open(dest, "rb").read()
    if len(raw) != size or hashlib.sha256(raw).hexdigest() != sha:
        missing.append(path)
if missing: sys.exit("espeaktree.sh: not what the catalogue describes: " + " ".join(missing[:5]))
with open(os.path.join(out, "manifest"), "w") as m:
    for name, sha, size in manifest:
        m.write("%s %s %d\n" % (name, sha, size))
print("%d files, %d dictionaries" % (len(files), len(manifest)))
EOF
"$HOST/compile-dicts" "$OUT" "$OUT/dictsource/" "$OUT/manifest" > /dev/null
# Every compiled dictionary is checked against the catalogue byte for byte, as the
# build's own check does - cmn, ru and yue included, which is what proves the extra
# listx files reached the compile (see above).
python3 -I - "$OUT" <<'EOF'
import hashlib, os, sys
out = sys.argv[1]
bad = []
for line in open(os.path.join(out, "manifest")):
    f = line.split()
    if not f: continue
    p = os.path.join(out, "espeak-ng-data", f[0] + "_dict")
    raw = open(p, "rb").read() if os.path.isfile(p) else b""
    if len(raw) != int(f[2]) or hashlib.sha256(raw).hexdigest() != f[1]: bad.append(f[0])
if bad: sys.exit("espeaktree.sh: not as built: " + " ".join(bad))
EOF
rm -rf "$OUT/dictsource" "$OUT/languages.txt" "$OUT/manifest"
