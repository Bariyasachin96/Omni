#!/usr/bin/env bash
# THE VOICES EASY VOICE SPEAKS ITSELF, ON SHERPA-ONNX, PROVEN ON THE DESKTOP
# (owner, 2026-12-02: "Sherpa library add karte hain ... isko hi integrate karo").
#
# The app's own PiperText.kt and SherpaConfig.kt, unchanged, run on sherpa-onnx's
# desktop build of the SAME release the app carries (its Linux x64 JNI library and
# the Kotlin API out of the app's own aar), with the app's eSpeak NG bridge
# (piper_bridge.c) and eSpeak NG data built for this machine from the sources and
# data the APK carries.
#
#  1. PIPER, AGAINST PIPER ITSELF. rhasspy's raw voices converted for sherpa-onnx
#     by the app's code (tokens.txt and the model's metadata, PiperText), planned
#     by it (SherpaConfig.plan), their text phonemized (PiperText), vowel clusters
#     joined and cut into pieces (SherpaConfig.pieces) as the app does it, noise 0
#     -- against piper-tts 1.8.0 (ref.py): phonemes string for string, pieces id
#     for id (the rule written out on its own), and every piece's sound sample
#     for sample. Voices of every shape: vowel clusters (hi rohan, mr google, 9
#     speakers), 65 speakers (vi vivos x_low), low and high, a phoneme_type
#     "text" voice (uk ukrainian_tts), and IhorShevchuk's gu arjun and de dii.
#  2. EVERY SHERPA-ONNX FAMILY THE CATALOG OFFERS. One model of each family and
#     frontend, downloaded with the catalog's own pinned addresses and hashes,
#     planned and spoken as the app does it: the sound is there (length, peak,
#     loudness), and the load time and the time to the first sound are printed.
#
#   PIPER_PY=<python with piper-tts 1.8.0>    else a venv in tools/.cache
#   SHERPA_SECTIONS="1 2"                     which sections (default both)
#   SHERPA_VOICES="<keys>"                    section 1 on these voices alone
#   EV_NEG=noflag|nonfd|nocluster|nopieces|nometa   breaks the app's code; section 1 must FAIL
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
CACHE="$ROOT/tools/.cache"
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT
APP="$ROOT/app/src/main/java/com/sachinbaria/easyvoice"
CPP="$ROOT/app/src/main/cpp"
RHASSPY=https://huggingface.co/rhasspy/piper-voices/resolve/main
SECTIONS=${SHERPA_SECTIONS:-1 2}

fetch() {  # url dest
  local n=0
  until [ "$n" -ge 3 ]; do
    if curl -fsSL -m 1800 -o "$2.part" "$1"; then mv "$2.part" "$2"; return 0; fi
    n=$((n + 1)); sleep $((n * 5))
  done
  rm -f "$2.part"; echo "run.sh: could not fetch $1"; return 1
}

# --- sherpa-onnx: the Kotlin API out of the app's aar, and the desktop JNI build
bash "$ROOT/tools/ci/sherpa.sh" > /dev/null
VERSION=$(sed -n 's/^sherpaOnnx *= *"\([^"]*\)".*/\1/p' "$ROOT/gradle/libs.versions.toml")
SH="$CACHE/sherpa-$VERSION"
mkdir -p "$SH"
[ -s "$SH/classes.jar" ] || unzip -q -o -p "$ROOT/app/libs/sherpa-onnx-static-link-onnxruntime-$VERSION.aar" classes.jar > "$SH/classes.jar"
JNI_TAR=sherpa-onnx-v$VERSION-linux-x64-jni.tar.bz2
JNI_SHA=1781f9ee5ec5c2416e8f16a981c203d54323b29b4e827dac1b6c3c3d6dcf891f
if [ ! -s "$SH/lib/libsherpa-onnx-jni.so" ]; then
  [ "$VERSION" = 2.0.3 ] || { echo "run.sh: the desktop build's SHA-256 is pinned for 2.0.3, the catalog says $VERSION"; exit 1; }
  fetch "https://github.com/k2-fsa/sherpa-onnx/releases/download/v$VERSION/$JNI_TAR" "$WORK/$JNI_TAR"
  [ "$(sha256sum "$WORK/$JNI_TAR" | cut -d' ' -f1)" = "$JNI_SHA" ] || { echo "run.sh: $JNI_TAR has the wrong SHA-256"; exit 1; }
  mkdir -p "$SH/lib"
  tar -xjf "$WORK/$JNI_TAR" -C "$WORK" "sherpa-onnx-v$VERSION-linux-x64-jni/lib"
  cp "$WORK/sherpa-onnx-v$VERSION-linux-x64-jni/lib/"*.so "$SH/lib/"
fi

# --- eSpeak NG: the bridge for this machine, from CMakeLists.txt's own source list
bash "$ROOT/tools/ci/espeak.sh" > /dev/null
ESRC="$CPP/espeak_src"
HOSTLIB="$CACHE/piper-host/libpiperhost.so"
STAMP="$(git -C "$ESRC" rev-parse HEAD) $(sha256sum "$CPP/piper_bridge.c" "$CPP/CMakeLists.txt" | sha256sum | cut -c1-16)"
if [ ! -s "$HOSTLIB" ] || [ "$(cat "$CACHE/piper-host/stamp" 2>/dev/null)" != "$STAMP" ]; then
  mkdir -p "$CACHE/piper-host/obj" "$CACHE/piper-host/cfg"
  # glibc: <endian.h>, not bionic's <sys/endian.h>.
  printf '#define HAVE_MKSTEMP 1\n#define HAVE_NBTOOL_CONFIG_H 0\n#define HAVE_DECL_OPTRESET 0\n#define HAVE_SYS_ENDIAN_H 0\n#define HAVE_ISWBLANK 1\n#define USE_ASYNC 0\n#define USE_KLATT 0\n#define USE_LIBPCAUDIO 0\n#define USE_LIBSONIC 0\n#define USE_MBROLA 0\n#define USE_SPEECHPLAYER 0\n#define PACKAGE_VERSION "1.52.0.1"\n' > "$CACHE/piper-host/cfg/config.h"
  sed -n '/add_library(espeakng STATIC/,/^)/p' "$CPP/CMakeLists.txt" | grep '\.c$' |
    sed -e "s|\${ESPEAK_LIB_DIR}|$ESRC/src/libespeak-ng|" -e "s|\${ESPEAK_UCD_DIR}|$ESRC/src/ucd-tools/src|" -e 's/^ *//' > "$WORK/sources"
  [ "$(wc -l < "$WORK/sources")" -ge 30 ] || { echo "run.sh: could not read eSpeak's source list from CMakeLists.txt"; exit 1; }
  JINC="$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")/include"
  xargs -P "$(nproc)" -I{} sh -c 'gcc -c -O2 -fPIC -fwrapv -w -DLIBESPEAK_NG_EXPORT=1 -DN_PATH_HOME=512 -DPATH_ESPEAK_DATA="\"/nonexistent\"" \
      -I"$0/cfg" -I"$1/src/include" -I"$1/src/include/compat" -I"$1/src/ucd-tools/src/include" "{}" -o "$0/obj/$(basename "{}" .c).o"' \
      "$CACHE/piper-host" "$ESRC" < "$WORK/sources"
  gcc -shared -fPIC -O2 -DLIBESPEAK_NG_EXPORT=1 -I"$JINC" -I"$JINC/linux" -I"$ESRC/src/include" \
      "$CPP/piper_bridge.c" "$CACHE"/piper-host/obj/*.o -o "$HOSTLIB" -lm -lpthread
  echo "$STAMP" > "$CACHE/piper-host/stamp"
fi
# PiperNative loads "easyvoicepiper", as on the phone.
mkdir -p "$WORK/lib" "$WORK/espeak"
cp "$HOSTLIB" "$WORK/lib/libeasyvoicepiper.so"
cp "$SH/lib/"*.so "$WORK/lib/"
unzip -q "$ROOT/app/espeak/assets/piper/espeak-ng-data.zip" -d "$WORK/espeak"

# --- the app's code, compiled for the desktop (a copy, so a negative can break it)
cp "$APP/PiperText.kt" "$APP/SherpaConfig.kt" "$WORK/"
case "${EV_NEG:-}" in
  "") ;;
  noflag) sed -i 's/languageFlag.replace(fields\[0\], "")/fields[0]/' "$WORK/PiperText.kt" ;;
  nonfd) sed -i 's/sentence.append(Normalizer.normalize(phonemes, Normalizer.Form.NFD))/sentence.append(phonemes)/' "$WORK/PiperText.kt" ;;
  nocluster) sed -i 's/if (clusters.isEmpty()) return cps$/return cps/' "$WORK/PiperText.kt" ;;
  nopieces) sed -i 's/if (piece.isNotEmpty() \&\& ids + partIds > MAX_IDS)/if (piece.isNotEmpty())/' "$WORK/SherpaConfig.kt" ;;
  nometa) sed -i 's/@JvmStatic fun appendMetadata(model: File, meta: List<Pair<String, String>>) = model.appendBytes(metadataBytes(meta))/@JvmStatic fun appendMetadata(model: File, meta: List<Pair<String, String>>) {}/' "$WORK/PiperText.kt" ;;
  *) echo "unknown EV_NEG"; exit 2 ;;
esac
if [ -n "${EV_NEG:-}" ] && cmp -s "$APP/PiperText.kt" "$WORK/PiperText.kt" && cmp -s "$APP/SherpaConfig.kt" "$WORK/SherpaConfig.kt"; then
  echo "run.sh: EV_NEG=$EV_NEG changed nothing (the code it breaks has moved)"; exit 2
fi
JSON="$CACHE/android-json-0.0.20131108.vaadin1.jar"
[ -s "$JSON" ] || fetch https://repo1.maven.org/maven2/com/vaadin/external/google/android-json/0.0.20131108.vaadin1/android-json-0.0.20131108.vaadin1.jar "$JSON"
ANDROID_JAR=$(ls -d "$CACHE"/android-sdk/platforms/android-*/android.jar | tail -1)
# Compiled against android.jar's org.json (its keys() is Iterator<String>, as on the
# phone); run on a real org.json, which comes before android.jar's stubs.
"$CACHE/kotlinc/bin/kotlinc" -nowarn -cp "$SH/classes.jar:$ANDROID_JAR" \
  "$WORK/PiperText.kt" "$WORK/SherpaConfig.kt" "$HERE/Main.kt" "$HERE/Stubs.kt" -d "$WORK/harness.jar" 2> "$WORK/kotlinc.log" ||
  { cat "$WORK/kotlinc.log"; exit 1; }
KRT="$CACHE/kotlinc/lib/kotlin-stdlib.jar"
run_app() { LC_ALL=C.UTF-8 java -Dfile.encoding=UTF-8 -Djava.library.path="$WORK/lib" \
  -cp "$WORK/harness.jar:$SH/classes.jar:$JSON:$KRT:$ANDROID_JAR" com.sachinbaria.easyvoice.MainKt "$@"; }

fail=0
# --- 1. Piper, against Piper itself
if [[ " $SECTIONS " == *" 1 "* ]]; then
  PY=${PIPER_PY:-$CACHE/piper-venv/bin/python}
  if [ ! -x "$PY" ]; then
    python3 -m venv "$CACHE/piper-venv"
    "$CACHE/piper-venv/bin/pip" install -q "piper-tts==1.8.0"
  fi
  MAXIDS=$(sed -n 's/^    const val MAX_IDS = \([0-9]*\).*/\1/p' "$APP/SherpaConfig.kt")
  MAXSENT=$(sed -n 's/^    const val MAX_SENTENCE_IDS = \([0-9]*\).*/\1/p' "$APP/SherpaConfig.kt")
  [ -n "$MAXIDS" ] && [ -n "$MAXSENT" ] || { echo "run.sh: SherpaConfig.kt has no MAX_IDS / MAX_SENTENCE_IDS"; exit 1; }
  MODELS="$CACHE/piper-models"
  mkdir -p "$MODELS"
  echo "1. Piper voices, converted and spoken by the app's code on sherpa-onnx $VERSION, against piper-tts 1.8.0 (noise 0):"
  # key sid source-path (rhasspy's, or a pinned single's base) -- the models are cached
  while read -r key sid url; do
    [ -n "$key" ] || continue
    [ -z "${SHERPA_VOICES:-}" ] || [[ " $SHERPA_VOICES " == *" $key "* ]] || continue
    if [ ! -s "$MODELS/$key.onnx" ] || [ ! -s "$MODELS/$key.onnx.json" ]; then
      fetch "$url.onnx" "$MODELS/$key.onnx"
      fetch "$url.onnx.json" "$MODELS/$key.onnx.json"
    fi
    echo " $key (speaker $sid)"
    run_app piper "$WORK/espeak" "$MODELS/$key.onnx" "$MODELS/$key.onnx.json" "$key" "$WORK/v/$key" "$HERE/texts.tsv" "$WORK/v/$key/out" "$sid" ||
      { echo "  the app could not speak it"; fail=1; continue; }
    "$PY" -I "$HERE/ref.py" "$WORK/v/$key/$key.onnx" "$MODELS/$key.onnx.json" "$WORK/v/$key/out" "$sid" "$MAXIDS" "$MAXSENT" || fail=1
    rm -rf "$WORK/v/$key"
  done <<EOF
hi_IN-rohan-medium 0 $RHASSPY/hi/hi_IN/rohan/medium/hi_IN-rohan-medium
mr_IN-google-medium 4 $RHASSPY/mr/mr_IN/google/medium/mr_IN-google-medium
en_US-kathleen-low 0 $RHASSPY/en/en_US/kathleen/low/en_US-kathleen-low
en_US-lessac-high 0 $RHASSPY/en/en_US/lessac/high/en_US-lessac-high
vi_VN-vivos-x_low 11 $RHASSPY/vi/vi_VN/vivos/x_low/vi_VN-vivos-x_low
uk_UA-ukrainian_tts-medium 1 $RHASSPY/uk/uk_UA/ukrainian_tts/medium/uk_UA-ukrainian_tts-medium
gu_IN-arjun-medium 0 https://huggingface.co/IhorShevchuk/piper-voice-gu-arjun/resolve/9379c78a2fcb11fbfbaa75044058cef2f827c5d3/gu_IN-arjun-medium-model
de_DE-dii-high 0 https://huggingface.co/IhorShevchuk/piper1-voices-fp16-quantized/resolve/main/de/de_DE/dii/high/de_DE-dii-high
EOF
  if [ -n "${EV_NEG:-}" ]; then
    [ "$fail" = 1 ] && { echo "EV_NEG=$EV_NEG FAILED, as it must"; exit 0; }
    echo "EV_NEG=$EV_NEG was NOT caught"; exit 1
  fi
fi

# --- 2. every sherpa-onnx family of the catalog: one model each
if [[ " $SECTIONS " == *" 2 "* ]] && [ -z "${EV_NEG:-}" ]; then
  echo "2. one model of every sherpa-onnx family the catalog offers, spoken by the app's code:"
  SM="$CACHE/sherpa-models"
  python3 -I - "$ROOT/app/src/main/assets/sherpa/models.json" "$SM" "$WORK/family" <<'PYEOF'
import json, os, sys
models = {m["key"]: m for m in json.load(open(sys.argv[1]))["models"]}
dest, work = sys.argv[2], sys.argv[3]
os.makedirs(work, exist_ok=True)
texts = {
    "en": "Hello! This is Easy Voice, reading with sherpa-onnx. The battery is at 85 percent.",
    "pt": "Olá! Este é o Easy Voice, lendo uma frase de teste.",
    "fi": "Hei! Tämä on äänen testi, ja se luetaan nyt.",
    "uk": "Привіт! Це перевірка голосу, і вона триває.",
    "zh": "你好！这是一个语音测试。今天是二零二六年十二月二日。",
    "yue": "你好！我係語音測試，今日天氣好好。",
    "eng": "hello this is a test of the voice and it reads a whole sentence",
}
plan = [  # key, text language, speaker language (a model of several)
    ("vits-inflect-en-nano-v2", "en", None),
    ("kitten-nano-en-v0_2-fp16", "en", None),
    ("vits-piper-pt_BR-cadu-medium-int8", "pt", None),
    ("vits-mimic3-fi_FI-harri-tapani-ylilammi_low", "fi", None),
    ("vits-coqui-uk-mai", "uk", None),
    ("vits-coqui-en-ljspeech", "en", None),
    ("vits-mms-eng", "eng", None),
    ("matcha-icefall-en_US-ljspeech", "en", None),
    ("matcha-icefall-zh-baker", "zh", None),
    ("kokoro-int8-multi-lang-v1_0", "en", "en_US"),
    ("kokoro-int8-multi-lang-v1_0", "zh", "zh_CN"),
    ("vits-melo-tts-en", "en", None),
    ("vits-cantonese-hf-xiaomaiiwn", "yue", None),
]
with open(os.path.join(work, "list"), "w") as out:
    for key, lang, speaker_lang in plan:
        m = models[key]
        sid = 0
        if speaker_lang:
            sid = min(v for k, v in m["speaker_id_map"].items() if m["speaker_language"][k] == speaker_lang)
        d = os.path.join(dest, key)
        os.makedirs(d, exist_ok=True)
        with open(os.path.join(work, key + ".json"), "w", encoding="utf-8") as f:
            json.dump(m, f, ensure_ascii=False)
        for name, info in m["files"].items():
            url = info.get("url") or m["easyvoice_base"] + name
            algo = "sha256" if info.get("sha256_digest") else "git"
            digest = info.get("sha256_digest") or info.get("git_sha1")
            out.write("F\t%s\t%s\t%s\t%s\t%d\n" % (url, os.path.join(d, os.path.basename(name)), algo, digest, info["size_bytes"]))
        out.write("M\t%s\t%s\t%s\t%d\n" % (key, os.path.join(work, key + ".json"), texts[lang], sid))
PYEOF
  while IFS=$'\t' read -r kind a b c d e; do
    if [ "$kind" = F ]; then
      # a file: fetched once, checked by its hash (as the app checks it)
      if [ ! -s "$b" ] || [ "$(stat -c %s "$b")" != "$e" ]; then fetch "$a" "$b" || { fail=1; continue; }; fi
      if [ "$c" = sha256 ]; then have=$(sha256sum "$b" | cut -d' ' -f1)
      else have=$( { printf 'blob %s\0' "$e"; cat "$b"; } | sha1sum | cut -d' ' -f1); fi
      [ "$have" = "$d" ] || { echo "  $(basename "$b"): wrong hash"; rm -f "$b"; fail=1; }
    else
      run_app family "$WORK/espeak" "$b" "$SM/$a" "$c" "$d" || fail=1
    fi
  done < "$WORK/family/list"
fi

[ "$fail" = 0 ] && echo "ALL PASS" || { echo "FAILED"; exit 1; }
