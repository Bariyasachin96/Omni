"""piper-tts 1.8.0 itself, against what Main.kt's `piper` command wrote.

    ref.py <model (the app's converted copy)> <config> <out prefix> <sid> <max ids> <max sentence ids>

For every text:
  1. its sentences' phonemes (PiperVoice.phonemize) must be the app's, string for
     string;
  2. its pieces -- Piper's sentences, a sentence longer than <max sentence ids>
     cut at its last , ; : or space, joined up to <max ids> ids (pieces() below,
     the app's rule written out on its own) -- must be the app's pieces, id for
     id (phonemes_to_ids);
  3. every piece through phoneme_ids_to_audio, noise 0, against the app's
     samples (sherpa-onnx's run of the same piece).
Exits 1 on any phoneme, piece or length difference, or a sample difference
above 1e-4 of the peak -- except for a model whose weights are float16 (the
IhorShevchuk collection's): its arithmetic is rounded differently by each ONNX
Runtime build (sherpa-onnx links its own), so there the bar is the sound's own
level above the difference, 30 dB at the least (de_DE-dii-high: 41 dB, the
same length to the sample).
"""
import json
import logging
import sys

import numpy as np
from piper import PiperVoice
from piper.config import SynthesisConfig

logging.disable(logging.WARNING)


def pieces(sentences, id_map, max_ids, max_sentence_ids, to_ids):
    pad = len(id_map.get("_", []))
    frame = len(id_map.get("^", [])) + pad + len(id_map.get("$", []))

    def split_long(sentence):
        parts, start = [], 0
        while start < len(sentence):
            count, end, last_clause, last_space = frame, start, -1, -1
            while end < len(sentence):
                cost = len(id_map[sentence[end]]) + pad if sentence[end] in id_map else 0
                if count + cost > max_sentence_ids and end > start:
                    break
                count += cost
                if sentence[end] in (",", ";", ":"):
                    last_clause = end
                elif sentence[end] == " ":
                    last_space = end
                end += 1
            if end >= len(sentence):
                cut = end
            elif last_clause > start:
                cut = last_clause + 1
            elif last_space > start:
                cut = last_space + 1
            else:
                cut = end
            parts.append(sentence[start:cut])
            start = cut
        return parts

    out, joined = [], []
    for s in sentences:
        if not s:
            continue
        for part in split_long(s):
            ids = to_ids(part)
            if joined and len(joined) + len(ids) > max_ids:
                out.append(joined)
                joined = []
            joined = joined + ids
    if joined:
        out.append(joined)
    return out


model, config, out, sid, max_ids, max_sentence_ids = sys.argv[1:7]
voice = PiperVoice.load(model, config_path=config)
import onnx
weights = [t.data_type for t in onnx.load(model, load_external_data=False).graph.initializer]
fp16 = weights.count(onnx.TensorProto.FLOAT16) * 2 > len(weights)
multi = voice.config.num_speakers > 1
syn = SynthesisConfig(noise_scale=0.0, noise_w_scale=0.0, speaker_id=int(sid) if multi else None)
id_map = voice.config.phoneme_id_map
samples = np.fromfile(out + ".f32", dtype="<f4")
at = 0
texts = pieces_n = phonemes_bad = pieces_bad = length_bad = 0
worst = 0.0
snr = 999.0
for line in open(out + ".jsonl", encoding="utf-8"):
    row = json.loads(line)
    texts += 1
    sentences = voice.phonemize(row["text"])
    if ["".join(s) for s in sentences] != row["sentences"]:
        phonemes_bad += 1
        print("PHONEMES DIFFER:", row["text"][:60])
        print("  app  ", row["sentences"])
        print("  piper", ["".join(s) for s in sentences])
    ref_pieces = pieces(sentences, id_map, int(max_ids), int(max_sentence_ids), voice.phonemes_to_ids)
    app_pieces = [sum((voice.phonemes_to_ids(s) for s in piece), []) for piece in row["pieces"]]
    if app_pieces != ref_pieces:
        pieces_bad += 1
        print("PIECES DIFFER:", row["text"][:60], [len(p) for p in app_pieces], "vs", [len(p) for p in ref_pieces])
    for ids, count in zip(ref_pieces, row["counts"]):
        pieces_n += 1
        audio = np.asarray(voice.phoneme_ids_to_audio(ids, syn), dtype=np.float32).reshape(-1)
        app = samples[at:at + count]
        at += count
        if len(app) != len(audio):
            length_bad += 1
            print("LENGTH DIFFERS:", len(app), "vs", len(audio), "::", row["text"][:60])
            continue
        peak = float(np.max(np.abs(audio))) or 1.0
        worst = max(worst, float(np.max(np.abs(app - audio))) / peak)
        noise = float(np.sum((app - audio) ** 2))
        snr = min(snr, 10 * np.log10(float(np.sum(audio ** 2)) / noise) if noise > 0 else 999.0)
    at += sum(row["counts"][len(ref_pieces):])
print(f"  {texts} texts, {pieces_n} pieces: phonemes differ {phonemes_bad}, pieces differ {pieces_bad}, "
      f"lengths differ {length_bad}, worst sample difference {worst:.3g} of the peak, lowest signal to difference {snr:.1f} dB")
if fp16:
    print("  float16 weights: the bar is 30 dB of signal above the difference")
sys.exit(1 if phonemes_bad or pieces_bad or length_bad or (snr < 30 if fp16 else worst > 1e-4) else 0)
