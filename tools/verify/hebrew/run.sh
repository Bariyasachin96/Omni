#!/usr/bin/env bash
# THE HEBREW VOICE'S FRONTEND, RUN FOR REAL (2026-12-26).
#
# he_IL-saspeech-medium's phonemes are not eSpeak's: Piper's Hebrew frontend is
# Nakdimon (niqqud, a 21.3 MB ONNX model) and then hebrew_ipa.py, and the voice
# was trained on that pair and on nothing else. Both halves are in this tree now
# (HebrewFrontend.kt, HebrewRules.kt, HebrewNumbers.kt, HebrewLatin.kt, and the
# model's address and hash in Nakdimon.kt), and this harness is where they are
# measured:
#
#   1. THE APP'S FILES, UNMODIFIED, ON THE REAL MODEL AND THE REAL CONFIG. Driver.kt
#      compiles the four Kotlin files the app ships and calls HebrewFrontend.sentences
#      with ONNX Runtime - the same library the phone runs - on the Nakdimon bytes
#      Nakdimon.kt pins, and on the .onnx.json our own catalogue entry points at,
#      checked by the entry's own sha256.
#   2. THE IPA IS PIPER'S, character for character (compare.py), for every text that
#      is not spelled. expected.tsv is RECORDED from piper-tts by record.py, never
#      typed: the expectation is the frontend the voice was trained on, not ours.
#   3. EVERY PHONEME IS IN THE VOICE'S ID MAP, so no symbol is dropped in silence,
#      and the digits and the Latin word speak (HebrewNumbers, HebrewLatin).
#
#   KOTLINC=<kotlinc>   else tools/.cache/kotlinc/bin/kotlinc (tools/bootstrap.sh)
#   EV_NEG=ref          one expected IPA altered: the run MUST fail, naming that text
#   EV_COMPILE_ONLY=1   build and stop (tools/ci/harness-compile.sh)
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
CACHE="$ROOT/tools/.cache"
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-hebrew
KOTLINC=${KOTLINC:-$CACHE/kotlinc/bin/kotlinc}
APP="$ROOT/app/src/main/java/com/sachinbaria/easyvoice"
mkdir -p "$CACHE" "$WORK"

# --- the libraries: ONNX Runtime's desktop jar (the app's own classes and the
# native library for this machine) and org.json, which the config is read with.
. "$ROOT/tools/verify/libjar.sh"
ORT=$(lib_ort) || exit 1
JSON=$CACHE/json-20250107.jar
if [ ! -s "$JSON" ]; then
  # The same fetch, version and retries tools/verify/voicecatalogue/parse.sh uses.
  curl -sfL --retry 3 --retry-delay 2 --retry-connrefused --connect-timeout 20 -m 300 -o "$JSON" \
    https://repo1.maven.org/maven2/org/json/json/20250107/json-20250107.jar \
    || { rm -f "$JSON"; echo "could not fetch org.json"; exit 1; }
fi

# --- Nakdimon, the bytes Nakdimon.kt pins: the address AND the hash are read out
# of the app's own file, so a model that moves stops this harness instead of
# testing something the phone does not have.
SIZE=$(sed -n 's/^    const val SIZE = \([0-9_]*\)L.*/\1/p' "$APP/Nakdimon.kt" | tr -d '_')
NAKDIMON=$CACHE/nakdimon-$(sed -n 's/^    const val SHA256 = "\([0-9a-f]*\)".*/\1/p' "$APP/Nakdimon.kt").onnx
if [ ! -s "$NAKDIMON" ]; then
  URL=$(sed -n 's/^    const val URL = "\([^"]*\)".*/\1/p' "$APP/Nakdimon.kt")
  COMMIT=$(sed -n 's/^    const val COMMIT = "\([0-9a-f]*\)".*/\1/p' "$APP/Nakdimon.kt")
  [ -n "$URL" ] && [ -n "$COMMIT" ] || { echo "could not read Nakdimon.URL and Nakdimon.COMMIT out of Nakdimon.kt"; exit 1; }
  # THE FETCH IS THE ONLY THING HARDENED HERE (2026-12-27, harness compile #551). One aborted download of
  # this 21.3 MB file failed the compile job while the pin itself answered 200 from outside the runner, and
  # a red compile job next to a green run job reports a failure that is not one. So: five attempts, each
  # RESUMING the partial file instead of starting the 21 MB again, and a longer delay between them. What
  # this does NOT change is what a failure means - a model that cannot be had still stops the harness here,
  # and a model of the wrong size still fails, before it is allowed anywhere near the cache: a short file
  # left in the cache would be reused by every later run and fail on the size check forever.
  attempt=0
  while [ "$attempt" -lt 4 ]; do
    attempt=$((attempt + 1))
    # THE LAST ATTEMPT STARTS FROM ZERO: a server that refuses the resume makes -C - fail immediately, and
    # four refusals in a row would not be four retries, they would be one error four times.
    [ "$attempt" -eq 4 ] && rm -f "$NAKDIMON.tmp"
    # BOUNDED, BECAUSE A HARD FAILURE MUST STAY A FAST FAILURE: --retry-all-errors is what makes a partial
    # transfer retryable at all, and --retry-max-time is what keeps a 404 from spending the budget on it.
    # Measured here: a bad URL fails in about half a minute, and a good one finishes in under a second.
    if curl -sfL -C - --retry 2 --retry-delay 2 --retry-max-time 60 --retry-connrefused --retry-all-errors \
        --connect-timeout 15 -m 240 -o "$NAKDIMON.tmp" "$URL$COMMIT/src/piper_tts/hebrew/nakdimon.onnx"; then
      break
    fi
    have=0
    [ -f "$NAKDIMON.tmp" ] && have=$(wc -c < "$NAKDIMON.tmp")
    echo "Nakdimon fetch attempt $attempt did not finish; $have bytes are here and the next attempt resumes from them"
    sleep $((attempt * 3))
  done
  [ -s "$NAKDIMON.tmp" ] || { echo "could not fetch Nakdimon"; exit 1; }
  GOT=$(wc -c < "$NAKDIMON.tmp")
  [ "$GOT" = "$SIZE" ] || { rm -f "$NAKDIMON.tmp"; echo "Nakdimon is $GOT bytes, Nakdimon.kt says $SIZE"; exit 1; }
  mv -f "$NAKDIMON.tmp" "$NAKDIMON"
fi
GOT=$(wc -c < "$NAKDIMON")
[ "$GOT" = "$SIZE" ] || { echo "Nakdimon is $GOT bytes, Nakdimon.kt says $SIZE"; exit 1; }

# --- the voice's config, from OUR catalogue's own entry for it: the address, the
# file name and the sha256 the app will check a download by.
python3 - "$ROOT/app/src/main/assets/piper/voices.json" "$WORK" <<'PY'
import json, sys, urllib.parse
asset, work = sys.argv[1], sys.argv[2]
entry = json.load(open(asset, encoding='utf-8'))['he_IL-saspeech-medium']
name = 'he_IL-saspeech-medium.fp16.onnx.json'
info = entry['files'][name]
url = entry['easyvoice_base'] + urllib.parse.quote(name)
open(work + '/config.url', 'w').write(url + '\n' + info['sha256_digest'] + '\n' + str(info['size_bytes']) + '\n')
PY
CONFIG=$WORK/he_IL-saspeech-medium.onnx.json
if [ ! -s "$CONFIG" ]; then
  curl -sfL --retry 3 --retry-delay 2 --retry-connrefused --connect-timeout 20 -m 300 -o "$CONFIG" "$(sed -n '1p' "$WORK/config.url")" \
    || { rm -f "$CONFIG"; echo "could not fetch the voice's config"; exit 1; }
fi
WANT=$(sed -n '2p' "$WORK/config.url")
GOT=$(sha256sum "$CONFIG" | cut -d' ' -f1)
[ "$WANT" = "$GOT" ] || { echo "the config is not the one the catalogue publishes: $GOT against $WANT"; exit 1; }

# --- the texts, and the app's own files compiled beside the driver
python3 "$HERE/texts.py" > "$WORK/texts.tsv"
rm -f "$WORK/hebrew.jar"
"$KOTLINC" -nowarn -cp "${EV_APP_CP:-}$ORT:$JSON" \
  "$APP/HebrewFrontend.kt" "$APP/HebrewRules.kt" "$APP/HebrewNumbers.kt" "$APP/HebrewLatin.kt" \
  "$HERE/Driver.kt" -include-runtime -d "$WORK/hebrew.jar" 2>&1 |
  grep -v -e '^warning' -e '^Picked up' || true
[ -f "$WORK/hebrew.jar" ] || { echo "did not compile"; exit 1; }
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

java -cp "$WORK/hebrew.jar:$ORT:$JSON" DriverKt "$NAKDIMON" "$CONFIG" "$WORK/texts.tsv" "$WORK/out.tsv" 2>&1 |
  grep -v -e JAVA_TOOL -e _JAVA_OPTIONS

# --- the comparison, and the one fault it must catch
EXPECTED="$HERE/expected.tsv"
if [ -n "${EV_NEG:-}" ]; then
  case "$EV_NEG" in
    ref)
      # ONE EXPECTED IPA ALTERED, at a text the comparison reaches: the run must fail and name it.
      python3 - "$EXPECTED" "$WORK/expected-broken.tsv" <<'PY'
import sys
src, dst = sys.argv[1], sys.argv[2]
lines = open(src, encoding='utf-8').read().split('\n')
out, done = [], False
for line in lines:
    if not done and line.startswith('0\t'):
        out.append(line.replace('ʃ', 's', 1))
        done = True
    else:
        out.append(line)
assert done, 'EV_NEG=ref: no row 0 to alter'
open(dst, 'w', encoding='utf-8').write('\n'.join(out))
PY
      if python3 "$HERE/compare.py" "$WORK/out.tsv" "$WORK/expected-broken.tsv" > "$WORK/neg.txt" 2>&1; then
        echo "EV_NEG=ref was not caught"; exit 1
      fi
      grep -q 'FAIL text 0' "$WORK/neg.txt" || { echo "EV_NEG=ref failed, but not on text 0:"; cat "$WORK/neg.txt"; exit 1; }
      echo "EV_NEG=ref caught, as it must be"
      exit 0
      ;;
    *) echo "EV_NEG=$EV_NEG is not a fault this harness knows"; exit 1 ;;
  esac
fi

python3 "$HERE/compare.py" "$WORK/out.tsv" "$EXPECTED"
