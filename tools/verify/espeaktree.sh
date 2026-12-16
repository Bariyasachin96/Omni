#!/usr/bin/env bash
# The eSpeak NG data as it is on the phone, for the harnesses that speak with it
# (tools/verify/piper, registernatives): <out>/espeak-ng-data -- the asset's
# tables as they are, and every dictionary compiled from the asset's sources by
# the app's own compile (piper_bridge.c espeakCompile, built for this machine by
# piperhost.sh), each checked against the manifest's SHA-256 and size. Since
# 2026-12-16 the asset carries the dictionaries as their sources; this is what
# PiperEngine.unpackEspeak leaves on a phone (tools/verify/espeakdata runs that
# very code).
#   espeaktree.sh <out>
set -euo pipefail
ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)
OUT=${1:?usage: espeaktree.sh <out>}
ASSET="$ROOT/app/espeak/assets/piper/espeak-ng-data.zip.xz"
HOST=$(bash "$ROOT/tools/verify/piperhost.sh")
rm -rf "$OUT"; mkdir -p "$OUT"
xz -dc "$ASSET" > "$OUT/stored.zip"
python3 -I -c 'import sys, zipfile; zipfile.ZipFile(sys.argv[1]).extractall(sys.argv[2])' "$OUT/stored.zip" "$OUT"
rm -f "$OUT/stored.zip"
"$HOST/compile-dicts" "$OUT" "$OUT/dictsource/" "$OUT/dictsource/manifest" > /dev/null
python3 -I - "$OUT" <<'EOF'
import hashlib, os, sys
out = sys.argv[1]
bad = []
for line in open(os.path.join(out, "dictsource", "manifest")):
    f = line.split()
    if not f: continue
    p = os.path.join(out, "espeak-ng-data", f[0] + "_dict")
    raw = open(p, "rb").read() if os.path.isfile(p) else b""
    if len(raw) != int(f[2]) or hashlib.sha256(raw).hexdigest() != f[1]: bad.append(f[0])
if bad: sys.exit("espeaktree.sh: not as built: " + " ".join(bad))
EOF
rm -rf "$OUT/dictsource"
