#!/usr/bin/env bash
# zopfli-apks.sh <apk>...  -- the GitHub APKs, smaller by the same bytes.
#
# AGP writes the APK's deflated entries (the native libraries, which the GitHub
# APKs store deflated since 2026-12-11, and the dex) with ordinary zlib. The
# SDK's own zipalign -z rewrites exactly those entries with Zopfli: the same
# deflate format, fewer bytes, and the phone inflates the very same bytes.
# Read in AOSP's tools/zipalign (copyAndAlign / ZipFile::addRecompress): only an
# entry that is already compressed is recompressed, written back deflated with
# the source entry's CRC; a stored entry (resources.arsc, the eSpeak asset, the
# baseline profile) goes through the ordinary aligned copy, byte for byte.
#
# The rewrite drops the APK signing block, so each APK is signed again with the
# release key, every scheme as AGP signs it (v1 to v4), and its <apk>.idsig is
# the new one. Before an APK is replaced, every entry is checked: same names,
# same method, same bytes once inflated. Anything that fails keeps AGP's APK and
# .idsig as they were and says so -- a release is never lost to this step.
#
# Measured on the release APKs (official ONNX Runtime, 2026-12-16): armeabi-v7a
# 24,182,661 -> 23,739,335 bytes; arm64 saves about the same; universal about
# twice. The Play bundle is not touched: Play compresses its own downloads.
set -u
HERE=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$HERE/../.." && pwd)
BT=""
for c in "${ANDROID_HOME:-/nonexistent}"/build-tools/* "$ROOT"/tools/.cache/android-sdk/build-tools/*; do
  [ -x "$c/zipalign" ] && [ -x "$c/apksigner" ] && BT=$c
done
[ -n "$BT" ] || { echo "::warning::zipalign/apksigner not found -- the APKs ship as AGP built them"; exit 0; }
KS=${EV_KEYSTORE:-$ROOT/easyvoice-release.keystore}
[ -f "$KS" ] || { echo "::warning::no release keystore at $KS -- the APKs ship as AGP built them"; exit 0; }
export KEYSTORE_PASSWORD=${KEYSTORE_PASSWORD:-sachin96} KEY_PASSWORD=${KEY_PASSWORD:-sachin96}
ALIAS=${KEY_ALIAS:-sachin}

one() {
  local apk=$1 tmp="$1.zopfli" signed="$1.signed"
  rm -f "$tmp" "$signed" "$signed.idsig"
  "$BT/zipalign" -f -P 16 -z 4 "$apk" "$tmp" || { echo "::warning::zipalign -z failed on $apk -- kept as built"; rm -f "$tmp"; return 0; }
  python3 -I - "$apk" "$tmp" <<'PY' || { echo "::warning::$apk: the recompressed copy is not the same content -- kept as built"; rm -f "$tmp"; return 0; }
import sys, zipfile
a, b = zipfile.ZipFile(sys.argv[1]), zipfile.ZipFile(sys.argv[2])
ia = {i.filename: i for i in a.infolist()}
ib = {i.filename: i for i in b.infolist()}
assert ia.keys() == ib.keys(), "entries differ"
for n, i in ia.items():
    assert i.compress_type == ib[n].compress_type, n + ": method changed"
    assert a.read(n) == b.read(n), n + ": bytes changed"
PY
  "$BT/apksigner" sign --ks "$KS" --ks-key-alias "$ALIAS" --ks-pass env:KEYSTORE_PASSWORD --key-pass env:KEY_PASSWORD \
    --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true --v4-signing-enabled true \
    --out "$signed" "$tmp" || { echo "::warning::signing the recompressed $apk failed -- kept as built"; rm -f "$tmp" "$signed" "$signed.idsig"; return 0; }
  "$BT/apksigner" verify --min-sdk-version 23 "$signed" > /dev/null || { echo "::warning::the recompressed $apk does not verify -- kept as built"; rm -f "$tmp" "$signed" "$signed.idsig"; return 0; }
  local before after
  before=$(stat -c %s "$apk"); after=$(stat -c %s "$signed")
  mv -f "$signed" "$apk"
  [ -f "$signed.idsig" ] && mv -f "$signed.idsig" "$apk.idsig"
  rm -f "$tmp"
  echo "zopfli  $(basename "$apk"): $before -> $after bytes (saved $((before - after)))"
}

# One zipalign per APK at a time, the APKs side by side (zipalign -z uses one core).
pids=()
for apk in "$@"; do one "$apk" & pids+=($!); done
for p in "${pids[@]}"; do wait "$p"; done
exit 0
