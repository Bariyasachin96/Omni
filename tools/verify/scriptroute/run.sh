#!/usr/bin/env bash
# A LATIN RUN INSIDE A SCRIPT THE CHOSEN VOICE CANNOT SAY IS SPOKEN, IN THE MODES THAT DO NOT SPLIT (2026-12-28).
#
# zh_CN-chaowen-medium's frontend is pinyin: it counts Latin letters and says nothing for them, and its id map (85
# symbols) has no English IPA mark, so eSpeak's phonemes cannot be merged into it the way HebrewFrontend merges them
# into the Hebrew voice. In mixed and multilingual the span walk already cuts a text into script runs and gives each
# run its own voice; auto, Google and none did not, so "iPhone" inside a Chinese sentence was silence.
# ScriptRoute.route cuts the refused run out and hands it to the first enabled Latin language whose voice can say it.
#
# THIS HARNESS MEASURES THE SOUND, NOT THE BRANCH. Driver.kt compiles the app's three files unmodified (ScriptRoute,
# Spans, Pinyin), builds the stream the old way, the Chinese-only stream and the routed stream for every case, and
# SYNTHESISES each with the real voice models through ONNX Runtime at noise 0 -- the Chinese voice for the Chinese
# pieces, the English voice for the routed one, with eSpeak's own phonemes recorded in ipa.tsv. compare.py then reads
# the audio columns: the routed run must carry at least 50 ms of sound at an RMS above the floor, the old stream must
# be the text with the word removed sample for sample, a text with no Latin must be unchanged, and no phoneme may
# fall outside either voice's id map.
#
# THE TOOLCHAIN IT FETCHES, AND WHERE (2026-12-28). kotlinc 2.5.0 refuses to run on a JDK older than 17, and a box
# with only JDK 11 on it is common enough that this harness does not fail on it: the JDK search below looks in
# tools/.cache/jdk first, so a Temurin 17 unpacked there is found without touching JAVA_HOME, and the models and jars
# go to tools/.cache as every harness's do (all of it gitignored). On a clean runner the first run fetches the two
# voices from our own catalogue, ORT, org.json, pinyin4j and -- if no JDK 17 is anywhere on the box -- a JDK, exactly
# as tools/bootstrap.sh does for kotlinc.
#
#   KOTLINC=<kotlinc>   else tools/.cache/kotlinc/bin/kotlinc (tools/bootstrap.sh)
#   EV_NEG=drop         the routed run answered by nothing -- the tree before today -- and the run MUST fail
#   EV_NEG=mergeipa     the routed run answered in eSpeak IPA and synthesised with the CHINESE voice, which is the
#                       fix the Hebrew voice could take and this one cannot; the run MUST fail, on the id map and on
#                       the sound
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
CACHE="$ROOT/tools/.cache"
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-scriptroute
KOTLINC=${KOTLINC:-$CACHE/kotlinc/bin/kotlinc}
APP="$ROOT/app/src/main/java/com/sachinbaria/easyvoice"
mkdir -p "$CACHE" "$WORK"

# --- a JDK 17 or newer, which kotlinc refuses to run without (the same search the other harnesses do).
jdk_ok() { [ -n "${1:-}" ] && [ -x "$1/bin/java" ] && "$1/bin/java" -version 2>&1 | grep -qE 'version "(1[7-9]|[2-9][0-9])'; }
JH=${JAVA_HOME:-}
if ! jdk_ok "$JH"; then
  JH=""
  for c in "$ROOT/tools/.cache/jdk" /workspace/jdk /workspace/jdk* /usr/lib/jvm/*; do jdk_ok "$c" && { JH=$c; break; }; done
fi
[ -n "$JH" ] || { echo "no JDK 17 or newer found: kotlinc refuses to run on an older one" >&2; exit 2; }
[ -x "$KOTLINC" ] || { echo "kotlinc not found at $KOTLINC (tools/bootstrap.sh --harness-tools)" >&2; exit 2; }
export JAVA_HOME="$JH"

# --- the libraries: ONNX Runtime's desktop jar and org.json, as the harness next door.
. "$ROOT/tools/verify/libjar.sh"
ORT=$(lib_ort) || exit 1
JSON=$CACHE/json-20250107.jar
if [ ! -s "$JSON" ]; then
  curl -sfL --retry 3 --retry-delay 2 --retry-connrefused --connect-timeout 20 -m 300 -o "$JSON" \
    https://repo1.maven.org/maven2/org/json/json/20250107/json-20250107.jar \
    || { rm -f "$JSON"; echo "could not fetch org.json"; exit 1; }
fi
# pinyin4j, which Pinyin.kt reads each Han character's reading with, at the version the app declares.
PINYIN=$(libjar pinyin4j https://repo1.maven.org/maven2 com/belerweb pinyin4j) || exit 1

# --- the two voices, from OUR catalogue's own entries: the addresses, the names and the sha256 the app checks a
# download by. The models are what make the sound; each config is where its phoneme_type and id map come from.
for KEY in zh_CN-chaowen-medium en_US-lessac-medium; do
  python3 - "$ROOT/app/src/main/assets/piper/voices.json" "$WORK" "$KEY" <<'PY'
import json, sys, urllib.parse
asset, work, key = sys.argv[1], sys.argv[2], sys.argv[3]
entry = json.load(open(asset, encoding='utf-8'))[key]
base = entry['easyvoice_base']
for name in (key + '.fp16.onnx', key + '.fp16.onnx.json'):
    info = entry['files'][name]
    open(work + '/' + name + '.url', 'w').write(
        base + urllib.parse.quote(name) + '\n' + info['sha256_digest'] + '\n' + str(info['size_bytes']) + '\n')
PY
  for NAME in "$KEY.fp16.onnx" "$KEY.fp16.onnx.json"; do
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
done

# --- the app's own files, compiled unmodified, beside the driver.
rm -f "$WORK/scriptroute.jar"
"$KOTLINC" -nowarn -cp "$ORT:$JSON:$PINYIN" \
  "$APP/ScriptRoute.kt" "$APP/Spans.kt" "$APP/UnicodeData.kt" "$APP/Pinyin.kt" \
  "$HERE/Driver.kt" -include-runtime -d "$WORK/scriptroute.jar" 2>&1 |
  grep -v -e '^warning' -e '^Picked up' || true
[ -f "$WORK/scriptroute.jar" ] || { echo "did not compile"; exit 1; }

# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh). It sits after the build and not before it,
# for the reason tools/verify/hebrewlatin's run.sh gives: the gate's premise is that this harness's own recipe
# compiles the app's files.
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

java -cp "$WORK/scriptroute.jar:$ORT:$JSON:$PINYIN" DriverKt \
  "$CACHE/zh_CN-chaowen-medium.fp16.onnx" "$CACHE/zh_CN-chaowen-medium.fp16.onnx.json" \
  "$CACHE/en_US-lessac-medium.fp16.onnx" "$CACHE/en_US-lessac-medium.fp16.onnx.json" \
  "$ROOT/app/src/main/assets/piper/zh_phrases.tsv.gz" "$HERE/cases.tsv" "$HERE/ipa.tsv" "$WORK/out.tsv" 2>&1 |
  grep -v -e JAVA_TOOL -e _JAVA_OPTIONS

# --- the audio, and the two faults this harness must catch
if [ -n "${EV_NEG:-}" ]; then
  case "$EV_NEG" in
    drop)
      if python3 "$HERE/compare.py" "$HERE/cases.tsv" "$WORK/out.tsv" > "$WORK/neg.txt" 2>&1; then
        echo "EV_NEG=drop was not caught"; exit 1
      fi
      grep -q 'FAIL zh-latin-only: only 0 samples of sound for the Latin run' "$WORK/neg.txt" ||
        { echo "EV_NEG=drop failed, but not on the case it must:"; cat "$WORK/neg.txt"; exit 1; }
      echo "EV_NEG=drop caught, as it must be"
      exit 0
      ;;
    mergeipa)
      if python3 "$HERE/compare.py" "$HERE/cases.tsv" "$WORK/out.tsv" > "$WORK/neg.txt" 2>&1; then
        echo "EV_NEG=mergeipa was not caught"; exit 1
      fi
      grep -q 'phonemes are not in the voice.s id map' "$WORK/neg.txt" ||
        { echo "EV_NEG=mergeipa failed, but not on the id map:"; cat "$WORK/neg.txt"; exit 1; }
      echo "EV_NEG=mergeipa caught, as it must be"
      exit 0
      ;;
    *) echo "EV_NEG=$EV_NEG is not a fault this harness knows"; exit 1 ;;
  esac
fi

python3 "$HERE/compare.py" "$HERE/cases.tsv" "$WORK/out.tsv"
