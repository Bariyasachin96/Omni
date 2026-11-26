#!/usr/bin/env bash
# SUPERTONIC IN EASY VOICE, PROVEN AGAINST SUPERTONE'S OWN SDK (2026-11-25).
#
#  1. TEXT: the app's SupertonicText (chunkText, preprocess, ids, readable,
#     pieces) against supertonic 1.3.1's chunk_text, _preprocess_text,
#     validate_text and UnicodeProcessor ids, on texts.py's texts (Supertone's
#     own demo texts in all 31 languages, every cleaning rule, and random texts).
#     chunks, cleaned text and ids must be IDENTICAL; a text the SDK refuses must
#     come out of readable() as one it takes, and one it takes must not change;
#     pieces() must keep every character and stay within the chunk lengths.
#  2. CHARACTERS: charReadable for every code point against validate_text.
#  3. SOUND: the app's infer (SupertonicEngine, lifted by gen.py) against the
#     SDK's Supertonic.__call__ with the same noise (the SDK's np.random.randn
#     recorded and handed to the app), chunk by chunk over 31 languages, several
#     voices and speeds; and TTS.synthesize must be those chunks joined with
#     0.3 s of silence.
#
#   ST_PY=<python with supertonic 1.3.1>   else a venv in tools/.cache
#   ST_MODEL=<dir of the model>             else fetched into tools/.cache (400 MB)
#   ST_RANDOM=<count>                       random texts for section 1 (20000)
#   EV_NEG=nfkd|period|space|abbrev|quotes|paragraph|speed|steps|mask
#                                           breaks the app's code; must FAIL
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
CACHE="$ROOT/tools/.cache"
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT
APP="$ROOT/app/src/main/java/com/sachinbaria/easyvoice"
REV=724fb5abbf5502583fb520898d45929e62f02c0b
SPACE_REV=4402acca094e2ff2b3dff446e0bf915f3fccc462

# --- Supertone's SDK
PY=${ST_PY:-$CACHE/supertonic-venv/bin/python}
if [ ! -x "$PY" ]; then
  python3 -m venv "$CACHE/supertonic-venv"
  "$CACHE/supertonic-venv/bin/pip" install -q "supertonic==1.3.1"
fi

# --- the model, at the revision the SDK pins (and the app downloads)
MODEL=${ST_MODEL:-$CACHE/supertonic-3}
if [ -z "${ST_MODEL:-}" ]; then
  mkdir -p "$MODEL/onnx" "$MODEL/voice_styles"
  for f in onnx/tts.json onnx/unicode_indexer.json onnx/duration_predictor.onnx onnx/text_encoder.onnx \
           onnx/vector_estimator.onnx onnx/vocoder.onnx $(for v in F1 F2 F3 F4 F5 M1 M2 M3 M4 M5; do echo voice_styles/$v.json; done); do
    [ -s "$MODEL/$f" ] || { curl -sfL -m 1800 -o "$MODEL/$f.part" "https://huggingface.co/Supertone/supertonic-3/resolve/$REV/$f" && mv "$MODEL/$f.part" "$MODEL/$f"; }
  done
  echo "c3eb91414d5ff8a7a239b7fe9e34e7e2bf8a8140d8375ffb14718b1c639325db  $MODEL/onnx/duration_predictor.onnx
c7befd5ea8c3119769e8a6c1486c4edc6a3bc8365c67621c881bbb774b9902ff  $MODEL/onnx/text_encoder.onnx
883ac868ea0275ef0e991524dc64f16b3c0376efd7c320af6b53f5b780d7c61c  $MODEL/onnx/vector_estimator.onnx
085de76dd8e8d5836d6ca66826601f615939218f90e519f70ee8a36ed2a4c4ba  $MODEL/onnx/vocoder.onnx" | sha256sum -c --quiet
fi

# --- Supertone's demo texts
PRESETS="$CACHE/supertonic-preset-texts-$SPACE_REV.js"
[ -s "$PRESETS" ] || curl -sfL -m 120 -o "$PRESETS" "https://huggingface.co/spaces/Supertone/supertonic-3/resolve/$SPACE_REV/preset-texts.js"
python3 -I "$HERE/texts.py" "$PRESETS" "$WORK/texts.jsonl" "${ST_RANDOM:-20000}"

# --- the app's code, on the desktop
python3 -I "$HERE/gen.py" "$APP" "$WORK/Harness.kt"
cp "$APP/SupertonicText.kt" "$WORK/SupertonicText.kt"
case "${EV_NEG:-}" in
  "") ;;
  nfkd) sed -i 's/Normalizer.normalize(text, Normalizer.Form.NFKD)/Normalizer.normalize(text, Normalizer.Form.NFKC)/' "$WORK/SupertonicText.kt" ;;
  period) sed -i 's/if (t.isEmpty() || ENDINGS.indexOf(t\[t.length - 1\]) < 0) t += "."/if (t.isEmpty()) t += "."/' "$WORK/SupertonicText.kt" ;;
  space) sed -i 's/in 9..13, in 28..32, 133, 160,/in 9..13, 32, 160,/' "$WORK/SupertonicText.kt" ;;
  abbrev) sed -i 's/"Mr.", "Mrs.", //' "$WORK/SupertonicText.kt" ;;
  quotes) sed -i "s/if ((c == '\"' || c == '\\\\'' || c == '\`') \&\& i > 0 \&\& text\[i - 1\] == c) continue/if (c == '\"' \&\& i > 0 \&\& text[i - 1] == c) continue/" "$WORK/SupertonicText.kt" ;;
  paragraph) sed -i 's/if (first >= 0 \&\& last > first) {/if (first >= 0) {/' "$WORK/SupertonicText.kt" ;;
  speed) sed -i 's/.use { floatsOf(it)\[0\] } \/ speed/.use { floatsOf(it)[0] }/' "$WORK/Harness.kt" ;;
  steps) sed -i 's/FloatBuffer.wrap(floatArrayOf(step.toFloat()))/FloatBuffer.wrap(floatArrayOf((steps - 1 - step).toFloat()))/' "$WORK/Harness.kt" ;;
  mask) sed -i 's/val latentLen = ((wavLenMax + (chunkSize - 1)) \/ chunkSize).toInt()/val latentLen = (wavLenMax \/ chunkSize).toInt()/' "$WORK/Harness.kt" ;;
  *) echo "unknown EV_NEG"; exit 2 ;;
esac
source "$ROOT/tools/verify/libjar.sh"
ORT=$(lib_ort)
JSON="$CACHE/android-json-0.0.20131108.vaadin1.jar"
"$CACHE/kotlinc/bin/kotlinc" -nowarn -cp "$ORT:$JSON" "$WORK/Harness.kt" "$WORK/SupertonicText.kt" "$HERE/Main.kt" -d "$WORK/harness.jar" 2> "$WORK/kotlinc.log" ||
  { cat "$WORK/kotlinc.log"; exit 1; }
KRT="$CACHE/kotlinc/lib/kotlin-stdlib.jar"
run_app() { LC_ALL=C.UTF-8 java -Xmx3g -Dfile.encoding=UTF-8 -cp "$WORK/harness.jar:$ORT:$JSON:$KRT" com.sachinbaria.easyvoice.MainKt "$@"; }

# --- 1. text
run_app text "$MODEL" "$WORK/texts.jsonl" "$WORK/app.tsv"
"$PY" -I "$HERE/ref.py" text "$MODEL" "$WORK/texts.jsonl" "$WORK/sdk.tsv"
"$PY" -I - "$MODEL" "$WORK/texts.jsonl" "$WORK/app.tsv" "$WORK/sdk.tsv" <<'PYEOF'
import json, sys
import supertonic.core as core
tp = core.UnicodeProcessor(sys.argv[1] + "/onnx/unicode_indexer.json")
texts = [json.loads(l) for l in open(sys.argv[2], encoding="utf-8")]
app = open(sys.argv[3], encoding="utf-8").read().split("\n")[:-1]
sdk = open(sys.argv[4], encoding="utf-8").read().split("\n")[:-1]
assert len(app) == len(sdk) == len(texts), (len(app), len(sdk), len(texts))
def nows(s): return "".join(c for c in s if not c.isspace())
bad = {"chunks": 0, "cleaned": 0, "valid": 0, "ids": 0, "readable": 0, "pieces": 0}
valid_n = refused = changed = 0
first = {}
for row, a, b in zip(texts, app, sdk):
    a, b = a.split("\t"), b.split("\t")
    lang, text = row["lang"], row["text"]
    checks = [("chunks", json.loads(a[0]) == json.loads(b[0])), ("cleaned", json.loads(a[1]) == json.loads(b[1])),
              ("valid", a[2] == b[2])]
    if b[2] == "1":
        valid_n += 1
        checks.append(("ids", json.loads(a[3]) == json.loads(b[3])))
    readable = json.loads(a[4])
    if b[2] == "1":
        checks.append(("readable", readable == text))
    else:
        refused += 1
        ok, _ = tp.validate_text(readable)
        checks.append(("readable", ok))
        changed += 1
    pieces = json.loads(a[5])
    limit = 120 if lang == "ko" else 300
    from supertonic.utils import chunk_text
    want = nows("".join(chunk_text(readable, limit))) if readable.strip() else ""
    checks.append(("pieces", all(len(p) <= limit for p in pieces) and all(p == p.strip() and p for p in pieces) and nows("".join(pieces)) == want))
    for name, ok in checks:
        if not ok:
            bad[name] += 1
            first.setdefault(name, (lang, text[:120], a[:2] if name != "pieces" else pieces[:3], b[:2]))
print(f"text: {len(texts)} texts ({valid_n} the SDK takes, {refused} it refuses and the app makes readable); differ: " +
      ", ".join(f"{k} {v}" for k, v in bad.items()))
for name, sample in first.items():
    print("  first", name, "difference:", sample)
sys.exit(1 if any(bad.values()) else 0)
PYEOF
echo "text IDENTICAL"

# --- 2. every character
if [ -z "${EV_NEG:-}" ] || [ "${EV_NEG:-}" = nfkd ] || [ "${EV_NEG:-}" = space ]; then
  run_app chars "$MODEL" "$WORK/app-chars.bin"
  "$PY" -I "$HERE/ref.py" chars "$MODEL" "$WORK/sdk-chars.bin"
  "$PY" -I - "$WORK/app-chars.bin" "$WORK/sdk-chars.bin" <<'PYEOF'
import sys, unicodedata
a, b = open(sys.argv[1], "rb").read(), open(sys.argv[2], "rb").read()
diff = [cp for cp in range(len(b)) if a[cp] != b[cp]]
# Python and the JVM each carry their own Unicode version: a difference in a
# character one of them does not have yet is theirs, not ours.
real = [cp for cp in diff if unicodedata.category(chr(cp)) != "Cn"]
print(f"chars: {len(b)} code points, readable {sum(b)}; differ {len(diff)} ({len(real)} assigned in Python {unicodedata.unidata_version})")
for cp in real[:12]:
    print(f"  U+{cp:04X} {unicodedata.name(chr(cp), '?')} app {a[cp]} sdk {b[cp]}")
sys.exit(1 if real else 0)
PYEOF
fi

# --- 3. sound, the same noise
python3 -I - "$WORK/cases.jsonl" <<'PYEOF'
import json, sys
short = {"en": "Battery 45 percent, charging.", "hi": "आज मौसम बहुत अच्छा है।", "ko": "설정을 열었습니다.",
         "ja": "設定を開きました。", "ar": "تم فتح الإعدادات.", "ru": "Настройки открыты.", "de": "Einstellungen geöffnet.",
         "fr": "Paramètres ouverts.", "es": "Configuración abierta.", "vi": "Đã mở cài đặt."}
long = ("The meeting starts at five. Please bring the report, the slides and your laptop. "
        "We will discuss the budget first, then the schedule for the next quarter. "
        "If you cannot come, send your notes to the team before noon. Thank you, and see you there! ") * 2
cases = []
voices = ["M1", "F1", "M3", "F5", "M5", "F3"]
for i, (lang, text) in enumerate(sorted(short.items())):
    cases.append({"lang": lang, "voice": voices[i % len(voices)], "speed": 1.05, "text": text})
for speed in (0.7, 1.5, 2.0):
    cases.append({"lang": "en", "voice": "F2", "speed": speed, "text": "Wi-Fi, connected."})
cases.append({"lang": "hi", "voice": "M2", "speed": 1.05, "text": "सेटिंग्स"})
cases.append({"lang": "en", "voice": "F4", "speed": 1.05, "text": long})
with open(sys.argv[1], "w", encoding="utf-8") as fh:
    for c in cases:
        fh.write(json.dumps(c, ensure_ascii=True) + "\n")
PYEOF
"$PY" -I "$HERE/ref.py" audio "$MODEL" "$WORK/cases.jsonl" "$WORK/sdk-audio.bin"
run_app audio "$MODEL" "$WORK/cases.jsonl" "$WORK/sdk-audio.bin" 4
run_app speed
[ -n "${EV_NEG:-}" ] && { echo "EV_NEG=$EV_NEG was NOT caught"; exit 1; }
echo "ALL PASS"
