#!/usr/bin/env bash
# NINADA, PROVEN AGAINST ITS OWN LIBRARY (2026-12-01; Meta MMS, proven here
# beside it, was removed from the app on 2026-12-02).
#
#  1. NINADA TEXT: the app's NinadaText (VitsText.kt) against ninada 5.1.2 itself
#     (studio_g2p's vocabularies, clean_studio_text, studio_text_to_ids;
#     engine.split_studio_sentence_blocks at 220 characters, as its stream()
#     asks), every text of texts.py through all twelve languages. The library
#     is run with the app's two documented choices (the voice's own language;
#     letters of another script not transliterated), everything else its own
#     code: blocks, cleaned text and ids must be IDENTICAL. And where the
#     library's own stream() speaks a block with this very language's model,
#     the app's ids must be IDENTICAL to the ids it uses there.
#     And every split check's input is the voice's own script (calibration).
#  2. SOUND: PiperSplit cuts Ninada models (studio and mobile); the app's pieces
#     are spoken by the whole model as the app's infer runs it, and streamed
#     chunk by chunk (PiperEngine.streamPiece, the sessions made with the app's
#     own options: the decoder keeps its working memory and gives it back on
#     the last chunk), noise 0, against onnxruntime on the original model in
#     Python. Whole: the same; streamed: within STREAM_TOL of the piece's peak;
#     and the noise a voice speaks with by default against the library's.
#
#   VITS_PY=<python with ninada 5.1.2, onnxruntime 1.32, numpy>
#                                   else a venv in tools/.cache
#   VITS_SECTIONS="text sound"      run only these
#   VITS_NINADA_SOUND="onnx/hi.onnx ..."
#                                   section 2 on these models alone (empty: none)
#   EV_NEG=ninadalast|ninadablank|nolettercheck|blocks|digits|tamilfold
#                                   break the app's text code: section 1 must FAIL
#   EV_NEG=noswap|nocontext|nokeep|givebackall
#                                   break the engine's inputs, streaming or kept
#                                   memory: section 2 must FAIL
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
CACHE="$ROOT/tools/.cache"
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT
APP="$ROOT/app/src/main/java/com/sachinbaria/easyvoice"
SECTIONS=${VITS_SECTIONS:-text sound}
STREAM_TOL=${STREAM_TOL:-2e-4}

PY=${VITS_PY:-$CACHE/vits-venv/bin/python}
if [ ! -x "$PY" ]; then
  python3 -m venv "$CACHE/vits-venv"
  "$CACHE/vits-venv/bin/pip" install -q "ninada==5.1.2" "onnxruntime==1.32.0" numpy
fi
"$PY" -I -c "import ninada, sys; v = ninada.__dict__.get('__version__', ''); sys.exit(0)" || { echo "run.sh: $PY has no ninada"; exit 1; }

NINADA_REV=$(sed -n 's/.*NINADA_REVISION = "\([0-9a-f]*\)".*/\1/p' "$APP/VitsVoices.kt")
[ -n "$NINADA_REV" ] || { echo "run.sh: VitsVoices.kt has no revision"; exit 1; }
NINADA_BASE="https://huggingface.co/gnumanth/ninada/resolve/$NINADA_REV"

# --- the app's code, lifted and compiled for the desktop
python3 -I "$HERE/gen.py" "$APP" "$WORK/Harness.kt"
cp "$APP/VitsText.kt" "$WORK/VitsText.kt"
neg_text() {  # old new: one exact replacement in the copy of VitsText.kt
  python3 -I - "$WORK/VitsText.kt" "$1" "$2" <<'PYEOF'
import sys
p, old, new = sys.argv[1:4]
s = open(p, encoding="utf-8").read()
if s.count(old) != 1: sys.exit("run.sh: the negative's text is not in VitsText.kt once: " + old)
open(p, "w", encoding="utf-8").write(s.replace(old, new))
PYEOF
}
TEXT_NEG=; SOUND_NEG=
case "${EV_NEG:-}" in
  "") ;;
  ninadalast) neg_text 'list.forEachIndexed { index, token -> map[token] = index }' 'list.forEachIndexed { index, token -> map.putIfAbsent(token, index) }'; TEXT_NEG=1 ;;
  ninadablank) neg_text 'val out = LongArray(raw.size * 2 + 1) { vocab.blankId.toLong() }' 'val out = LongArray(raw.size * 2 + 1) { vocab.padId.toLong() }'; TEXT_NEG=1 ;;
  nolettercheck) neg_text 'if (cps.none { it in range } && cps.none { Py.isAlpha(it) }) {' 'if (cps.none { it in range }) {'; TEXT_NEG=1 ;;
  blocks) neg_text 'private const val BLOCK_CHARS = 220' 'private const val BLOCK_CHARS = 340'; TEXT_NEG=1 ;;
  digits) neg_text 'if (Character.getType(cp) == Character.DECIMAL_DIGIT_NUMBER.toInt()) return true' 'if (Character.getType(cp) == Character.DECIMAL_DIGIT_NUMBER.toInt() || Character.getType(cp) == Character.OTHER_NUMBER.toInt()) return true'; TEXT_NEG=1 ;;
  tamilfold) neg_text 'val f = TAMIL_FOLD[cp]; if (f != null) folded.append(f) else folded.appendCodePoint(cp)' 'folded.appendCodePoint(cp)'; TEXT_NEG=1 ;;
  noswap|nocontext|nokeep|givebackall) SOUND_NEG=1 ;;
  *) echo "unknown EV_NEG"; exit 2 ;;
esac
source "$ROOT/tools/verify/libjar.sh"
ORT=$(lib_ort)
JSON="$CACHE/android-json-0.0.20131108.vaadin1.jar"
"$CACHE/kotlinc/bin/kotlinc" -nowarn -cp "$ORT:$JSON" "$WORK/Harness.kt" "$APP/PiperSplit.kt" "$WORK/VitsText.kt" "$HERE/Main.kt" -d "$WORK/harness.jar" 2> "$WORK/kotlinc.log" ||
  { grep -v "Picked up" "$WORK/kotlinc.log"; exit 1; }
KRT="$CACHE/kotlinc/lib/kotlin-stdlib.jar"
run_app() { LC_ALL=C.UTF-8 java -Dfile.encoding=UTF-8 -cp "$WORK/harness.jar:$ORT:$JSON:$KRT" com.sachinbaria.easyvoice.MainKt "$@" 2> >(grep -v "Picked up" >&2); }
caught() { [ -n "${EV_NEG:-}" ] && { echo "EV_NEG=$EV_NEG was caught"; exit 1; }; exit 1; }

# --- 1. Ninada text
if [[ " $SECTIONS " == *" text "* ]]; then
  run_app vocab "$WORK/vocab-app.tsv"
  "$PY" -I "$HERE/ref.py" vocab "$WORK/vocab-ref.tsv"
  LC_ALL=C sort "$WORK/vocab-app.tsv" > "$WORK/va"; LC_ALL=C sort "$WORK/vocab-ref.tsv" > "$WORK/vr"
  if ! cmp -s "$WORK/va" "$WORK/vr"; then echo "vocabularies DIFFER"; diff "$WORK/va" "$WORK/vr" | head -5; caught; fi
  echo "vocabularies: $(wc -l < "$WORK/vr") entries over 12 languages IDENTICAL (every code point probed)"
  python3 -I "$HERE/texts.py" ninada "$WORK/texts.jsonl"
  run_app ninada "$WORK/texts.jsonl" "$WORK/ninada-app.tsv"
  "$PY" -I "$HERE/ref.py" ninada "$WORK/texts.jsonl" "$WORK/ninada-ref.tsv" "$WORK/kinds.tsv"
  python3 -I - "$WORK/ninada-app.tsv" "$WORK/ninada-ref.tsv" "$WORK/kinds.tsv" <<'PYEOF' || caught
import sys
a = open(sys.argv[1], encoding="utf-8").read().split("\n")
b = open(sys.argv[2], encoding="utf-8").read().split("\n")
diff = [(x, y) for x, y in zip(a, b) if x != y] + ([("length", "")] if len(a) != len(b) else [])
blocks = sum(1 for l in b if l.count("\t") == 5)
print("ninada text: %d blocks (%d lines): blocks, cleaned text and ids differ in %d" % (blocks, len(b) - 1, len(diff)))
if diff:
    for x, y in diff[:3]: print("  app", x[:220]); print("  lib", y[:220])
    sys.exit(1)
app = {tuple(f[:3]): f[5] for f in (l.split("\t") for l in a) if len(f) == 6}
same = differ = 0
for line in open(sys.argv[3], encoding="utf-8"):
    case, lang, i, kind, lib = line.rstrip("\n").split("\t")
    if kind == "same":
        same += 1
        differ += app[(case, lang, i)] != lib
print("where the library's own stream() speaks the block with this model: %d blocks, ids differ in %d" % (same, differ))
sys.exit(1 if differ else 0)
PYEOF
  echo "ninada text IDENTICAL"
  run_app calibration
fi

[ -n "$TEXT_NEG" ] && { echo "EV_NEG=$EV_NEG was NOT caught"; exit 1; }

# --- 2. sound
if [[ " $SECTIONS " == *" sound "* ]]; then
  run_app defaults > "$WORK/defaults"
  cat "$WORK/defaults"
  python3 -I - "$WORK/defaults" <<'PYEOF' || exit 1
import sys
# ninada 5.1.2 engine.stream: noise 0.56 for English else 0.40, its duration
# noise min(0.80, noise x 1.10) for English else 0; length 1 (rate 1).
want = {("ninada", "hi"): (0.40, 1.0, 0.0), ("ninada", "en"): (0.56, 1.0, 0.616)}
for line in open(sys.argv[1]):
    fam, lang, *v = line.split()
    w = want[(fam, lang)]
    if any(abs(float(x) - y) > 1e-6 for x, y in zip(v, w)): sys.exit("defaults DIFFER: %s %s %s, want %s" % (fam, lang, v, w))
print("defaults: the noise a Ninada voice speaks with is its library's")
PYEOF
  sound_one() {  # lang url sha256
    local lang=$1 url=$2 sha=$3 name f
    name=$(echo "$url" | sed 's|.*/resolve/[0-9a-f]*/||; s|/|-|g')
    f="$CACHE/vits-models/$name"
    if [ ! -s "$f" ]; then
      mkdir -p "$CACHE/vits-models"
      curl -sfL -m 1800 -o "$f.part" "$url" && mv "$f.part" "$f"
    fi
    [ "$(sha256sum "$f" | cut -d' ' -f1)" = "$sha" ] || { echo "run.sh: $name is not the pinned file"; exit 1; }
    python3 -I "$HERE/texts.py" sound "$lang" "$WORK/sound-$name.jsonl"
    run_app sound "$lang" "$f" "$WORK/sound-$name.jsonl" "$WORK/s-$name"
    "$PY" -I "$HERE/ref.py" whole "$f" "$WORK/s-$name/ids.tsv" "$WORK/s-$name/ref.bin"
    "$PY" -I - "$WORK/s-$name" "$name" "$STREAM_TOL" <<'PYEOF' || caught
import struct, sys
import numpy as np
d, name, tol = sys.argv[1], sys.argv[2], float(sys.argv[3])
def read(p, short=False):
    data, out, i = open(p, "rb").read(), [], 0
    while i < len(data):
        (n,) = struct.unpack_from(">i", data, i); i += 4
        if short: out.append(np.frombuffer(data, ">i2", n, i).astype(np.float64)); i += 2 * n
        else: out.append(np.frombuffer(data, ">f4", n, i).astype(np.float64)); i += 4 * n
    return out
ref, whole, stream, infer = read(d + "/ref.bin"), read(d + "/whole.bin"), read(d + "/streamed.bin"), read(d + "/infer.bin", True)
assert len(ref) == len(whole) == len(stream) == len(infer) and ref, name
samples = 0; w_worst = s_worst = 0.0; i_worst = 0; bad = []
for k, (r, w, s, p) in enumerate(zip(ref, whole, stream, infer)):
    peak = max(np.abs(r).max(initial=0.0), 1e-9)
    if len(w) != len(r) or len(s) != len(r) or len(p) != len(r): bad.append((k, "length", len(r), len(w), len(s), len(p))); continue
    samples += len(r)
    w_worst = max(w_worst, float(np.abs(w - r).max(initial=0.0)) / peak)
    s_worst = max(s_worst, float(np.abs(s - r).max(initial=0.0)) / peak)
    expect = np.clip(np.clip(r / peak, -1, 1) * 32767.0, -32767, 32767).astype(np.int32)
    i_worst = max(i_worst, int(np.abs(p - expect).max(initial=0)))
print("sound %s: %d pieces, %d samples; whole %.1e, streamed %.1e of the peak, infer %d of 32767 from the library's model" % (name, len(ref), samples, w_worst, s_worst, i_worst))
if bad or w_worst > 1e-5 or s_worst > tol or i_worst > 1:
    print("sound DIFFERS", bad[:3]); sys.exit(1)
PYEOF
  }
  sha() { python3 -I - "$APP/VitsVoices.kt" "$1" <<'PYEOF'
import re, sys
m = re.search(r'"%s" to \(\d+L to "([0-9a-f]{64})"\)' % re.escape(sys.argv[2]), open(sys.argv[1], encoding="utf-8").read())
print(m.group(1) if m else "")
PYEOF
  }
  for path in ${VITS_NINADA_SOUND-onnx/hi.onnx onnx_mobile/hi_female.onnx onnx/en_female.onnx onnx_mobile/gu.onnx}; do
    lang=$(basename "$path" .onnx); lang=${lang%_female}
    sound_one "$lang" "$NINADA_BASE/$path" "$(sha "$path")"
  done
fi
[ -n "$SOUND_NEG" ] && { echo "EV_NEG=$EV_NEG was NOT caught"; exit 1; }
echo "ALL PASS"
