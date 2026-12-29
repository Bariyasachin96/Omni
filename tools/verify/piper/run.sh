#!/usr/bin/env bash
# THE INBUILT PIPER VOICES, PROVEN AGAINST PIPER ITSELF (2026-11-25).
#
#  1. PHONEMES AND IDS: the app's own code (PiperEngine's phonemize, ids and pieces,
#     lifted by gen.py, on the app's piper_bridge.c and eSpeak NG built from the
#     same sources and data the APK carries) against piper-tts 1.8.0's own
#     EspeakPhonemizer + phonemes_to_ids (its own eSpeak NG and data), for every
#     voice the app offers (all the eSpeak and text voices of rhasspy's
#     voices.json) and every text in texts.py, joined into pieces as the app
#     joins them (ref.py's pieces: Piper's training form, up to MAX_IDS). Must
#     be IDENTICAL.
#  2. SOUND: the app's infer (lifted) against PiperVoice.synthesize, noise 0 so
#     both are deterministic, two voices (Hindi rohan medium, English kathleen
#     low): the int16 samples compared.
#  3. STREAMING (2026-11-25, later): the app's PiperSplit on seven voices of every
#     shape against Piper's own split_voice_for_streaming at the same latent
#     (latent and decoder sound), and the app's streamPiece -- chunk by chunk, as
#     it is spoken -- against the whole model, noise 0; and level's checks.
#
#   PIPER_PY=<python with piper-tts 1.8.0>   else a venv in tools/.cache (onnx is
#                                            added for section 3)
#   PIPER_CONFIGS=<dir of .onnx.json>        else fetched into tools/.cache
#   PIPER_MODELS=<dir with the models>       else fetched (about 130 MB, and about
#                                            400 MB more for section 3's voices)
#   PIPER_SPLIT_VOICES="<rhasspy keys>"      section 3 on these alone (default: seven
#                                            voices, two of them from other sources)
#   EV_NEG=noflag|nonfd|nopad|nocluster|nojoin  breaks the lifted code; sections 1-2 must FAIL
#   EV_NEG=nocontext|nolevel                    breaks streaming; section 3 must FAIL
#   EV_ORT_NATIVE=<dir>   the app's side runs on the ONNX Runtime library in <dir>
#                         (libonnxruntime.so + libonnxruntime4j_jni.so, ONNX
#                         Runtime's own onnxruntime.native.path) instead of the
#                         jar's -- e.g. a desktop build of tools/ci/ort's reduced
#                         operator set, to prove the smaller runtime speaks every
#                         voice as the official one does (2026-12-10)
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
CACHE="$ROOT/tools/.cache"
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT
APP="$ROOT/app/src/main/java/com/sachinbaria/easyvoice"
CPP="$ROOT/app/src/main/cpp"
BASE=https://huggingface.co/rhasspy/piper-voices/resolve/main

ESRC="$CPP/espeak_src"

# --- the bridge and eSpeak NG for this machine, from CMakeLists.txt's own list
# (tools/verify/piperhost.sh), and the data as the phone sets it up: the tables
# and every dictionary compiled from the asset's sources (espeaktree.sh).
HOSTLIB="$(bash "$ROOT/tools/verify/piperhost.sh")/libpiperhost.so"
bash "$ROOT/tools/verify/espeaktree.sh" "$WORK/espeak"

# --- Piper itself
PY=${PIPER_PY:-$CACHE/piper-venv/bin/python}
if [ ! -x "$PY" ]; then
  python3 -m venv "$CACHE/piper-venv"
  "$CACHE/piper-venv/bin/pip" install -q "piper-tts==1.8.0"
fi

# --- every voice the app offers: its config
CONFIGS=${PIPER_CONFIGS:-$CACHE/piper-configs}
if [ -z "${PIPER_CONFIGS:-}" ]; then
  mkdir -p "$CONFIGS"
  # THE SAME RETRIES ITS SIBLINGS HAVE, AND A PARTIAL FILE IS NOT A CACHE (2026-12-25). A bare fetch failed the whole run on
  # a blip (voicecatalogue, run 51734530333), and a fetch that fails halfway leaves a truncated file that the next run's
  # [ -s ] trusts. Both are fixed here and below: retry the pinned artifact, and delete what a failed attempt left.
  [ -s "$CACHE/piper-voices.json" ] || {
    curl -sfL --retry 3 --retry-delay 2 --retry-connrefused --connect-timeout 20 -m 120 -o "$CACHE/piper-voices.json" "$BASE/voices.json" \
      || { rm -f "$CACHE/piper-voices.json"; echo "could not fetch piper voices.json"; exit 1; }
  }
  python3 -I - "$CACHE/piper-voices.json" "$CONFIGS" "$BASE" <<'PYEOF'
import json, os, subprocess, sys
voices, dest, base = json.load(open(sys.argv[1])), sys.argv[2], sys.argv[3]
for key, v in voices.items():
    path = next(p for p in v["files"] if p.endswith(".onnx.json"))
    out = os.path.join(dest, key + ".onnx.json")
    if not os.path.exists(out):
        subprocess.run(["curl", "-sfL", "-m", "60", "-o", out, base + "/" + path], check=True)
PYEOF
fi
python3 -I - "$CONFIGS" "$WORK/configs" <<'PYEOF'
import glob, json, sys
keep = []
for p in sorted(glob.glob(sys.argv[1] + "/*.json")):
    t = json.load(open(p)).get("phoneme_type", "espeak") or "espeak"
    if t in ("espeak", "text"):
        keep.append(p)
open(sys.argv[2], "w").write("\n".join(keep) + "\n")
print(len(keep), "voices the app offers")
PYEOF
python3 -I "$HERE/texts.py" "$ROOT/app/src/main/assets/piper/test_sentences.tsv" "$WORK/texts.jsonl"

# --- the app's code, lifted, on the desktop
python3 -I "$HERE/gen.py" "$APP" "$WORK/Harness.kt"
MAXIDS=$(sed -n 's/^    private const val MAX_IDS = \([0-9]*\).*/\1/p' "$APP/PiperEngine.kt")
MAXSENT=$(sed -n 's/^    private const val MAX_SENTENCE_IDS = \([0-9]*\).*/\1/p' "$APP/PiperEngine.kt")
[ -n "$MAXIDS" ] && [ -n "$MAXSENT" ] || { echo "run.sh: PiperEngine.kt has no MAX_IDS / MAX_SENTENCE_IDS"; exit 1; }
case "${EV_NEG:-}" in
  "") ;;
  noflag) sed -i 's/languageFlag.replace(fields\[0\], "")/fields[0]/' "$WORK/Harness.kt" ;;
  nonfd) sed -i 's/Normalizer.normalize(phonemes, Normalizer.Form.NFD)/phonemes/' "$WORK/Harness.kt" ;;
  nopad) sed -i 's/put(phoneme); put("_")/put(phoneme)/' "$WORK/Harness.kt" ;;
  nocluster) sed -i 's/all.add(mergeClusters(sentence, config))/all.add(sentence)/' "$WORK/Harness.kt" ;;
  nojoin) sed -i 's/if (joined.isNotEmpty() \&\& joined.size + partIds.size > MAX_IDS)/if (joined.isNotEmpty())/' "$WORK/Harness.kt" ;;
  # The streaming negatives skip straight to section 3 (and the level check).
  nocontext) sed -i 's/private const val STREAM_CONTEXT_FRAMES = [0-9]*/private const val STREAM_CONTEXT_FRAMES = 0/' "$WORK/Harness.kt"; STREAM_NEG=1 ;;
  nolevel) sed -i 's/for (x in sound) { val a = kotlin.math.abs(x); if (a > peak) peak = a }/for (x in sound) { val a = kotlin.math.abs(x); if (a > peak \&\& peak == 0f) peak = a }/' "$WORK/Harness.kt"; STREAM_NEG=1 ;;
  *) echo "unknown EV_NEG"; exit 2 ;;
esac
source "$ROOT/tools/verify/libjar.sh"
ORT=$(lib_ort)
# AOSP's org.json, which the lifted app code calls (tools/verify/piperfiles does
# the same): the harness used to assume a previous harness had left it in
# tools/.cache, so on a fresh machine -- a CI runner, for instance -- the
# Kotlin compile failed with "unresolved reference: JSONObject" (2026-12-22).
JSON="$CACHE/android-json-0.0.20131108.vaadin1.jar"
if [ ! -s "$JSON" ]; then
  curl -sfL --retry 3 --retry-delay 2 --retry-connrefused --connect-timeout 20 -m 300 -o "$JSON" https://repo1.maven.org/maven2/com/vaadin/external/google/android-json/0.0.20131108.vaadin1/android-json-0.0.20131108.vaadin1.jar \
    || { rm -f "$JSON"; echo "could not fetch AOSP's org.json"; exit 1; }
fi
# OKIO, BECAUSE THE APP FILE THIS HARNESS COMPILES NOW IMPORTS IT (2026-12-27, run 52056905141). 00e7319b
# replaced File.renameTo with okio's atomicMove in PiperSplit.kt, so the app file compiled below carries
# "import okio.Path.Companion.toOkioPath" and calls okio.FileSystem.SYSTEM.atomicMove. The Gradle build gets okio
# from app/build.gradle.kts (libs.squareup.okio); this harness builds its classpath by hand, so the whole
# harness-compile gate went red on "unresolved reference: 'okio'" while App compiles was GREEN on the same sha -
# two compiles of the same file, one of them missing a dependency the app declares. The version is the app's own
# (gradle/libs.versions.toml:71, okio = "3.18.2"), and it is the JVM artifact: com.squareup.okio:okio is a
# multiplatform metadata jar, com.squareup.okio:okio-jvm is the one with the classes on a JVM classpath.
OKIO="$CACHE/okio-jvm-3.18.2.jar"
if [ ! -s "$OKIO" ]; then
  curl -sfL --retry 3 --retry-delay 2 --retry-connrefused --connect-timeout 20 -m 300 -o "$OKIO" https://repo1.maven.org/maven2/com/squareup/okio/okio-jvm/3.18.2/okio-jvm-3.18.2.jar \
    || { rm -f "$OKIO"; echo "could not fetch okio-jvm 3.18.2"; exit 1; }
fi
# THE APP'S OWN SynthTrace IS COMPILED IN, NOT FAKED (2026-12-23). The producer's change gives
# PiperEngine and the service a SynthTrace that records where a request's time goes; the lifted code
# calls SynthTrace.at/span/note, so this harness needs the object to exist. It is plain Kotlin -- its only
# import is java.util.concurrent.ConcurrentHashMap and its only app reference is the logger -- so the real
# file is compiled in beside the lifted code instead of a stand-in that would have to be kept in step by
# hand. The trace is off unless something sets SynthTrace.on, so nothing here changes what is measured.
# THE APP'S SynthTrace IS COMPILED IN, NOT FAKED, AND ITS PACKAGE LINE GOES (2026-12-23). The producer's
# change gives PiperEngine and the service a SynthTrace that records where a request's time goes, and the
# lifted code calls SynthTrace.at/span/note. It is plain Kotlin -- one import, java.util.concurrent
# .ConcurrentHashMap -- so the real file is compiled in beside the lift rather than a stand-in kept in step
# by hand. The package line is stripped from the copy because this harness compiles in the default package:
# with it, the object lands in com.sachinbaria.easyvoice and the lift cannot see it. tools/verify/runlang's
# gen.py strips the same line from IsoCodes for the same reason.
# AND THE LOGGER IT CALLS, IN THE SAME (DEFAULT) PACKAGE (2026-12-23). Main.kt carries the app's
# logger stand-in, but Main.kt is in com.sachinbaria.easyvoice -- the app's own package, because it is
# THE APP'S KOTLINX JSON LAYER, WHEN THE LIFT CALLS IT (2026-12-28). Config and phonemeType are lifted from files that
# read a voice's JSON; on a tree that reads it with a @Serializable class the lift needs that class, the two runtime jars
# and the serialization plugin. On a tree that still reads it with org.json the three variables stay empty and this
# classpath is byte for byte what it was.
SERCP=""; SERARGS=""; SERFILE=""
if lib_uses_piperjson "$WORK/Harness.kt"; then
  SERCP=$(lib_serialization_core):$(lib_serialization_json) || exit 1
  SERARGS="-Xplugin=$(lib_serialization_plugin)"
  # AND ITS PACKAGE LINE STAYS (2026-12-28). Harness.kt is generated with `package com.sachinbaria.easyvoice`, the app's
  # own, so PiperConfigJson has to land in that package or the lift cannot see it - the opposite of SynthTrace above,
  # and the opposite of piperfiles, whose generated file is in the default package and strips the line for that reason.
  SERFILE="$APP/PiperJson.kt"
fi
"$CACHE/kotlinc/bin/kotlinc" -nowarn $SERARGS -cp "${EV_APP_CP:-}$ORT:$JSON:$OKIO${SERCP:+:$SERCP}" "$WORK/Harness.kt" "$APP/PiperSplit.kt" "$HERE/Main.kt" ${SERFILE:+"$SERFILE"} -d "$WORK/harness.jar" 2> "$WORK/kotlinc.log" ||
  { cat "$WORK/kotlinc.log"; exit 1; }
KRT="$CACHE/kotlinc/lib/kotlin-stdlib.jar"
run_app() { LC_ALL=C.UTF-8 java -Dsun.jnu.encoding=UTF-8 -Dfile.encoding=UTF-8 -Dpiper.lib="$HOSTLIB" ${EV_ORT_NATIVE:+-Donnxruntime.native.path=$EV_ORT_NATIVE} -cp "$WORK/harness.jar:$ORT:$JSON:$KRT:$OKIO${SERCP:+:$SERCP}" com.sachinbaria.easyvoice.MainKt "$@"; }

# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

MODELS=${PIPER_MODELS:-$CACHE/piper-models}
sed -n '9,16p;41,48p' "$WORK/texts.jsonl" > "$WORK/audio.jsonl"
if [ -z "${STREAM_NEG:-}" ]; then
# --- 1. phonemes and ids
run_app ids "$WORK/espeak" "$WORK/configs" "$WORK/texts.jsonl" "$WORK/app.tsv"
"$PY" -I "$HERE/ref.py" ids "$WORK/configs" "$WORK/texts.jsonl" "$WORK/piper.tsv" "$MAXIDS" "$MAXSENT"
python3 -I - "$WORK/app.tsv" "$WORK/piper.tsv" <<'PYEOF'
import sys
a = open(sys.argv[1], encoding="utf-8").read().splitlines()
b = open(sys.argv[2], encoding="utf-8").read().splitlines()
voices = len({l.split("\t")[0] for l in b})
diff = sum(1 for x, y in zip(a, b) if x != y) + abs(len(a) - len(b))
print(f"ids: {len(b)} pieces over {voices} voices; app {len(a)}, differ {diff}")
if diff:
    for x, y in zip(a, b):
        if x != y:
            print("  app  ", x[:160]); print("  piper", y[:160]); break
    sys.exit(1)
PYEOF
echo "ids IDENTICAL"
[ -n "${EV_NEG:-}" ] && { echo "EV_NEG=$EV_NEG was NOT caught"; exit 1; }

# --- 2. sound, noise 0
for key in hi_IN-rohan-medium en_US-kathleen-low; do
  if [ ! -s "$MODELS/$key.onnx" ]; then
    mkdir -p "$MODELS"
    dir=$(echo "$key" | sed -E 's|^(([a-z]+)_[A-Z]+)-([^-]+)-(.+)$|\2/\1/\3/\4|')
    curl -sfL -m 900 -o "$MODELS/$key.onnx" "$BASE/$dir/$key.onnx"
    curl -sfL -m 60 -o "$MODELS/$key.onnx.json" "$BASE/$dir/$key.onnx.json"
  fi
  python3 -I - "$MODELS/$key.onnx.json" "$WORK/$key.json" <<'PYEOF'
import json, sys
c = json.load(open(sys.argv[1]))
c.setdefault("inference", {})
c["inference"]["noise_scale"] = 0.0
c["inference"]["noise_w"] = 0.0
json.dump(c, open(sys.argv[2], "w"))
PYEOF
  run_app audio "$WORK/espeak" "$MODELS/$key.onnx" "$WORK/$key.json" "$WORK/audio.jsonl" "$WORK/app-$key.bin"
  "$PY" -I "$HERE/ref.py" audio "$MODELS/$key.onnx" "$WORK/$key.json" "$WORK/audio.jsonl" "$WORK/piper-$key.bin" "$MAXIDS" "$MAXSENT"
  "$PY" -I - "$WORK/app-$key.bin" "$WORK/piper-$key.bin" "$key" <<'PYEOF'
import struct, sys
import numpy as np
def read(p):
    data, out, i = open(p, "rb").read(), [], 0
    while i < len(data):
        (n,) = struct.unpack_from(">i", data, i); i += 4
        text = []
        for _ in range(n):
            (m,) = struct.unpack_from(">i", data, i); i += 4
            text.append(np.frombuffer(data, ">i2", m, i).astype(np.int32)); i += 2 * m
        out.append(text)
    return out
a, b = read(sys.argv[1]), read(sys.argv[2])
samples = same = 0; worst = 0; shape = True
for ta, tb in zip(a, b):
    if len(ta) != len(tb): shape = False; continue
    for x, y in zip(ta, tb):
        if len(x) != len(y): shape = False; continue
        samples += len(x); same += int((x == y).sum()); worst = max(worst, int(np.abs(x - y).max(initial=0)))
print(f"sound {sys.argv[3]}: {len(b)} texts, {samples} samples, identical {same}, largest difference {worst} of 32767")
if not shape or len(a) != len(b) or worst > 64:
    print("sound DIFFERS"); sys.exit(1)
PYEOF
done
fi

# --- 3. a voice split for streaming (PiperSplit) and streamed chunk by chunk
#     THE CHUNK PLAN IS PINNED (2026-12-29, gen.py): the app sizes each chunk from System.nanoTime() against the
#     measured decode speed, so the plan - and the streamed residual - moved with the machine (4.74e-06 and 0.000566
#     on the same model and inputs). This section now compares the chunked decode path at ONE fixed plan. It does not
#     certify the adaptive sizing, and the log says so on its own line.
#     (PiperEngine.streamPiece), noise 0: the split against Piper's own
#     split_voice_for_streaming at the same latent, and the streamed sound
#     against the whole model. Voices of every shape the catalog has: medium
#     with an If (rohan, an older export whose decoder node has no "conv_pre"
#     name), low, x_low and medium with several speakers (sid), high, a float16
#     voice of the collection, and a single Gujarati voice.
run_app level
SPLITPY="$WORK/split_voice_for_streaming.py"
PIPER1=6aacdbc98eda4b1cb81d960bef7c7fae710b13fd
[ -s "$CACHE/split_voice_for_streaming-$PIPER1.py" ] || {
  curl -sfL --retry 3 --retry-delay 2 --retry-connrefused --connect-timeout 20 -m 60 -o "$CACHE/split_voice_for_streaming-$PIPER1.py" "https://raw.githubusercontent.com/OHF-Voice/piper1-gpl/$PIPER1/src/piper/split_voice_for_streaming.py" \
    || { rm -f "$CACHE/split_voice_for_streaming-$PIPER1.py"; echo "could not fetch the piper split script"; exit 1; }
}
cp "$CACHE/split_voice_for_streaming-$PIPER1.py" "$SPLITPY"
# ONNX IS SECTION 3'S, AND ITS ABSENCE IS SAID OUT LOUD (2026-12-24). This used to be
# `"$(dirname "$PY")/pip" install -q onnx`, which is the pip of a venv only by assumption: a PIPER_PY from
# elsewhere, or a venv whose pip script points at another environment, installs into the wrong place, and then
# section 3 dies as a raw ModuleNotFoundError traceback out of ref.py - a failure that names a module instead of
# naming what did not run. $PY -m pip is the interpreter that will import it. If it still cannot be had, say so
# and stop: sections 1-2 above have already printed their verdicts, and a stated "streaming did not run" is a
# red someone can act on, where a traceback is a red that looks like a harness crash.
if ! "$PY" -c "import onnx" 2>/dev/null; then
  "$PY" -m pip install -q onnx || true
  if ! "$PY" -c "import onnx" 2>/dev/null; then
    echo "STREAMING DID NOT RUN: section 3 needs the onnx module for $PY and it could not be installed." >&2
    echo "  Sections 1-2 above did run and their verdicts stand; nothing here says the streaming path is right." >&2
    exit 1
  fi
fi
COLL=https://huggingface.co/IhorShevchuk/piper1-voices-fp16-quantized/resolve/main
GU=https://huggingface.co/IhorShevchuk/piper-voice-gu-arjun/resolve/9379c78a2fcb11fbfbaa75044058cef2f827c5d3
split_one() {  # key, model URL, config URL
  local key=$1
  if [ ! -s "$MODELS/$key.onnx" ]; then
    mkdir -p "$MODELS"
    curl -sfL -m 1800 -o "$MODELS/$key.onnx.part" "$2" && mv "$MODELS/$key.onnx.part" "$MODELS/$key.onnx"
    curl -sfL -m 60 -o "$MODELS/$key.onnx.json" "$3"
  fi
  python3 -I - "$MODELS/$key.onnx.json" "$WORK/$key.json" <<'PYEOF'
import json, sys
c = json.load(open(sys.argv[1]))
c.setdefault("inference", {})
c["inference"]["noise_scale"] = 0.0
c["inference"]["noise_w"] = 0.0
json.dump(c, open(sys.argv[2], "w"))
PYEOF
  run_app split "$WORK/espeak" "$MODELS/$key.onnx" "$WORK/$key.json" "$WORK/audio.jsonl" "$WORK/split-$key"
  # THE REFERENCE RUNS ON THE THREADS THE APP SPOKE ON (2026-12-29). The count is the app's own speakingThreads(),
  # which the harness used for its sessions and wrote beside the latent. It is passed to ref.py rather than worked
  # out again there, so there is one rule in the tree; and it is required, not defaulted: a section that compares
  # two thread counts and calls the difference a code defect is worse than a section that does not run.
  THREADS=$(cat "$WORK/split-$key/threads" 2>/dev/null || true)
  case "$THREADS" in
    ''|*[!0-9]*) echo "run.sh: the harness did not say how many intra-op threads it spoke on ($WORK/split-$key/threads); ref.py cannot be run on the same ones, so section 3's sound comparison would be two thread counts and not two decoders"; exit 1 ;;
  esac
  "$PY" -I "$HERE/ref.py" split "$MODELS/$key.onnx" "$WORK/$key.json" "$WORK/audio.jsonl" "$WORK/split-$key" "$MAXIDS" "$MAXSENT" "$THREADS"
}
rh() { echo "$BASE/$(echo "$1" | sed -E 's|^(([a-z]+)_[A-Z]+)-([^-]+)-(.+)$|\2/\1/\3/\4|')/$1.onnx${2:-}"; }
co() { echo "$COLL/$(echo "$1" | sed -E 's|^(([a-z]+)_[A-Z]+)-([^-]+)-(.+)$|\2/\1/\3/\4|')/$1.onnx${2:-}"; }
for key in ${PIPER_SPLIT_VOICES:-hi_IN-rohan-medium en_US-kathleen-low vi_VN-vivos-x_low mr_IN-google-medium en_US-lessac-high}; do
  split_one "$key" "$(rh "$key")" "$(rh "$key" .json)"
done
if [ -z "${PIPER_SPLIT_VOICES:-}" ]; then
  split_one de_DE-dii-high "$(co de_DE-dii-high)" "$(co de_DE-dii-high .json)"
  split_one gu_IN-arjun-medium "$GU/gu_IN-arjun-medium-model.onnx" "$GU/gu_IN-arjun-medium-model.onnx.json"
fi
[ -n "${STREAM_NEG:-}" ] && { echo "EV_NEG=$EV_NEG was NOT caught"; exit 1; }
echo "ALL PASS"
