#!/usr/bin/env bash
# A LATIN WORD INSIDE A HEBREW UTTERANCE IS SPOKEN, AND THE SOUND SAYS SO (2026-12-27).
#
# he_IL-saspeech-medium's frontend is Hebrew and nothing else: Piper's own hebrew_to_ipa turns
# "שָׁלוֹם iPhone" into "ʃˈalom ", so the English word was not mispronounced, it was absent -- silence for that
# word, and for a text with no Hebrew in it, silence for the whole utterance. HebrewFrontend now cuts the text
# where the script changes and hands each Latin run to its caller, and PiperEngine answers with eSpeak.
#
# THIS HARNESS MEASURES THE SOUND, NOT THE BRANCH. Driver.kt compiles the app's four Hebrew files unmodified,
# builds the phoneme stream the old way and the new way for every case, and SYNTHESISES both with the real
# voice model through ONNX Runtime at noise 0. compare.py then reads the audio columns: every Latin case must
# have at least 50 ms of sound after the point where the old stream stopped, at an RMS ten times above float
# noise; every Hebrew case must be unchanged, sample for sample; and no phoneme may fall outside the voice's
# id map (ids() drops an unknown symbol in silence).
#
# NOT ONLY LATIN (2026-12-27, later the same day): the same cut takes any non-Hebrew word, so mixed-hindi puts
# "नमस्ते" after a Hebrew sentence and eSpeak answers it in Hindi (it switches language for Devanagari by itself,
# measured on the host bridge). The recording is keyed by word whatever its script, and a word is a
# whitespace-separated token with its punctuation trimmed, never a Latin-alphabet regex.
#
#   KOTLINC=<kotlinc>   else tools/.cache/kotlinc/bin/kotlinc (tools/bootstrap.sh)
#   EV_NEG=drop         the Latin side answered by nothing -- the tree before today -- and the run MUST fail
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
CACHE="$ROOT/tools/.cache"
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-hebrewlatin
KOTLINC=${KOTLINC:-$CACHE/kotlinc/bin/kotlinc}
APP="$ROOT/app/src/main/java/com/sachinbaria/easyvoice"
mkdir -p "$CACHE" "$WORK"

# --- the libraries: ONNX Runtime's desktop jar (the app's own classes and the native library for this
# machine) and org.json, which the config and the recording are read with.
. "$ROOT/tools/verify/libjar.sh"
ORT=$(lib_ort) || exit 1
JSON=$CACHE/json-20250107.jar
if [ ! -s "$JSON" ]; then
  curl -sfL --retry 3 --retry-delay 2 --retry-connrefused --connect-timeout 20 -m 300 -o "$JSON" \
    https://repo1.maven.org/maven2/org/json/json/20250107/json-20250107.jar \
    || { rm -f "$JSON"; echo "could not fetch org.json"; exit 1; }
fi

# --- Nakdimon, the bytes Nakdimon.kt pins: the address AND the hash are read out of the app's own file, so a
# model that moves stops this harness instead of testing something the phone does not have.
SIZE=$(sed -n 's/^    const val SIZE = \([0-9_]*\)L.*/\1/p' "$APP/Nakdimon.kt" | tr -d '_')
NAKDIMON=$CACHE/nakdimon-$(sed -n 's/^    const val SHA256 = "\([0-9a-f]*\)".*/\1/p' "$APP/Nakdimon.kt").onnx
if [ ! -s "$NAKDIMON" ]; then
  URL=$(sed -n 's/^    const val URL = "\([^"]*\)".*/\1/p' "$APP/Nakdimon.kt")
  COMMIT=$(sed -n 's/^    const val COMMIT = "\([0-9a-f]*\)".*/\1/p' "$APP/Nakdimon.kt")
  # THE ADDRESS IS BUILT THE WAY Nakdimon.kt BUILDS IT: the pinned commit and then the path, so a constant that
  # moves stops this harness rather than fetching something else.
  curl -sfL --retry 3 --retry-delay 2 --retry-connrefused --connect-timeout 20 -m 300 -o "$NAKDIMON.tmp" \
    "$URL$COMMIT/src/piper_tts/hebrew/nakdimon.onnx" \
    || { rm -f "$NAKDIMON.tmp"; echo "could not fetch Nakdimon"; exit 1; }
  GOT=$(wc -c < "$NAKDIMON.tmp")
  [ "$GOT" = "$SIZE" ] || { rm -f "$NAKDIMON.tmp"; echo "Nakdimon is $GOT bytes, Nakdimon.kt says $SIZE"; exit 1; }
  mv -f "$NAKDIMON.tmp" "$NAKDIMON"
fi

# --- the voice itself, from OUR catalogue's own entry for it: the addresses, the names and the sha256 the app
# checks a download by. The model is what makes the sound; the config is where the id map comes from.
python3 - "$ROOT/app/src/main/assets/piper/voices.json" "$WORK" <<'PY'
import json, sys, urllib.parse
asset, work = sys.argv[1], sys.argv[2]
entry = json.load(open(asset, encoding='utf-8'))['he_IL-saspeech-medium']
base = entry['easyvoice_base']
for name in ('he_IL-saspeech-medium.fp16.onnx', 'he_IL-saspeech-medium.fp16.onnx.json'):
    info = entry['files'][name]
    open(work + '/' + name + '.url', 'w').write(
        base + urllib.parse.quote(name) + '\n' + info['sha256_digest'] + '\n' + str(info['size_bytes']) + '\n')
PY
for NAME in he_IL-saspeech-medium.fp16.onnx he_IL-saspeech-medium.fp16.onnx.json; do
  DEST="$CACHE/$NAME"
  if [ ! -s "$DEST" ]; then
    curl -sfL --retry 3 --retry-delay 2 --retry-connrefused --connect-timeout 20 -m 300 -o "$DEST.tmp" \
      "$(sed -n '1p' "$WORK/$NAME.url")" || { rm -f "$DEST.tmp"; echo "could not fetch $NAME"; exit 1; }
    WANT=$(sed -n '2p' "$WORK/$NAME.url")
    GOT=$(sha256sum "$DEST.tmp" | cut -d' ' -f1)
    [ "$WANT" = "$GOT" ] || { rm -f "$DEST.tmp"; echo "$NAME is not the file the catalogue publishes: $GOT against $WANT"; exit 1; }
    mv -f "$DEST.tmp" "$DEST"
  fi
done
MODEL="$CACHE/he_IL-saspeech-medium.fp16.onnx"
CONFIG="$CACHE/he_IL-saspeech-medium.fp16.onnx.json"

# --- the app's own files, compiled unmodified, beside the driver
rm -f "$WORK/hebrewlatin.jar"
"$KOTLINC" -nowarn -cp "${EV_APP_CP:-}$ORT:$JSON" \
  "$APP/HebrewFrontend.kt" "$APP/HebrewRules.kt" "$APP/HebrewNumbers.kt" "$APP/HebrewLatin.kt" \
  "$HERE/Driver.kt" -include-runtime -d "$WORK/hebrewlatin.jar" 2>&1 |
  grep -v -e '^warning' -e '^Picked up' || true
[ -f "$WORK/hebrewlatin.jar" ] || { echo "did not compile"; exit 1; }

# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh). IT SITS AFTER THE BUILD AND NOT BEFORE
# IT, which is the whole contract: the gate's premise is that this harness's own recipe compiles the app's files,
# so a guard placed earlier would make the gate green without compiling anything. The model, the voice and the
# jars it needs are already in tools/.cache, so a compile-only run costs the kotlinc and nothing else.
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

java -cp "$WORK/hebrewlatin.jar:$ORT:$JSON" DriverKt "$NAKDIMON" "$MODEL" "$CONFIG" \
  "$HERE/texts.tsv" "$HERE/latin.tsv" "$WORK/out.tsv" 2>&1 |
  grep -v -e JAVA_TOOL -e _JAVA_OPTIONS

# --- the audio, and the fault this harness must catch
if [ -n "${EV_NEG:-}" ]; then
  case "$EV_NEG" in
    drop)
      if python3 "$HERE/compare.py" "$HERE/texts.tsv" "$WORK/out.tsv" > "$WORK/neg.txt" 2>&1; then
        echo "EV_NEG=drop was not caught"; exit 1
      fi
      grep -q 'FAIL mixed-word: only 0 samples of sound after the Hebrew side' "$WORK/neg.txt" ||
        { echo "EV_NEG=drop failed, but not on the case it must:"; cat "$WORK/neg.txt"; exit 1; }
      echo "EV_NEG=drop caught, as it must be"
      exit 0
      ;;
    *) echo "EV_NEG=$EV_NEG is not a fault this harness knows"; exit 1 ;;
  esac
fi

python3 "$HERE/compare.py" "$HERE/texts.tsv" "$WORK/out.tsv"
