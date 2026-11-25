"""Piper's own answers, from piper-tts itself (1.8.0, the release the app's code
was read from): run with that package's Python.
  ids <configs list> <texts.jsonl> <out.tsv>
      phonemes by piper.phonemize_espeak.EspeakPhonemizer (its own eSpeak NG and
      data), ids by piper.phoneme_ids.phonemes_to_ids -- as PiperVoice.phonemize
      and synthesize use them, without the [[ ]] blocks and Arabic's diacritizer,
      which the app deliberately does not take
  audio <model> <config with noise 0> <texts.jsonl> <out.bin>
      PiperVoice.phoneme_ids_to_audio and synthesize's own scaling, per piece
The app reads a chunk's sentences JOINED, as Piper's training joins a text of
several sentences (train/vits/dataset.py: the chain of each sentence's
phonemes_to_ids), up to MAX_IDS, a sentence cut only past MAX_SENTENCE_IDS
(the last two arguments, read from PiperEngine.kt);
pieces() below is that rule written out on its own."""
import json, struct, sys, unicodedata

def pieces(sentences, id_map, max_ids, max_sentence_ids, phonemes_to_ids):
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
            ids = phonemes_to_ids(part, id_map)
            if joined and len(joined) + len(ids) > max_ids:
                out.append(joined)
                joined = []
            joined = joined + ids
    if joined:
        out.append(joined)
    return out

def texts_of(path):
    with open(path, encoding="utf-8") as fh:
        return [json.loads(l) for l in fh if l.strip()]

if sys.argv[1] == "ids":
    from piper.phonemize_espeak import EspeakPhonemizer
    from piper.phoneme_ids import phonemes_to_ids
    import logging
    logging.disable(logging.WARNING)
    phonemizer = EspeakPhonemizer()
    configs = [l.strip() for l in open(sys.argv[2]) if l.strip()]
    texts = texts_of(sys.argv[3])
    n_sentences = n_pieces = more = 0
    with open(sys.argv[4], "w", encoding="utf-8") as out:
        for path in configs:
            cfg = json.load(open(path, encoding="utf-8"))
            key = path.split("/")[-1]
            for suffix in (".onnx.json", ".json"):
                if key.endswith(suffix):
                    key = key[: -len(suffix)]
                    break
            ptype = cfg.get("phoneme_type", "espeak")
            vc = cfg.get("vowel_clusters", {})
            vc = {tuple(v) for v in vc} if vc else None
            for ti, text in enumerate(texts):
                if ptype == "text":
                    sentences = [list(unicodedata.normalize("NFD", text))]
                else:
                    sentences = phonemizer.phonemize(cfg["espeak"]["voice"], text, vowel_clusters=vc)
                if sentences and not sentences[-1]:
                    sentences.pop()
                made = pieces(sentences, cfg["phoneme_id_map"], int(sys.argv[5]), int(sys.argv[6]), phonemes_to_ids)
                whole = sum(1 for x in sentences if x)
                n_sentences += whole
                n_pieces += len(made)
                more += len(made) > whole
                for pi, ids in enumerate(made):
                    out.write(f"{key}\t{ti}\t{pi}\t{','.join(map(str, ids))}\n")
    print(f"Piper's own sentences {n_sentences}, pieces read {n_pieces}; texts with more pieces than sentences {more}")
else:
    import logging
    logging.disable(logging.WARNING)
    import numpy as np
    from piper import PiperVoice
    from piper.config import SynthesisConfig
    from piper.phoneme_ids import phonemes_to_ids
    voice = PiperVoice.load(sys.argv[2], config_path=sys.argv[3])
    texts = texts_of(sys.argv[4])
    syn = SynthesisConfig()
    with open(sys.argv[5], "wb") as out:
        for text in texts:
            sentences = voice.phonemize(text)
            chunks = []
            for ids in pieces(sentences, voice.config.phoneme_id_map, int(sys.argv[6]), int(sys.argv[7]), phonemes_to_ids):
                audio = voice.phoneme_ids_to_audio(ids, syn)
                # synthesize's own scaling, as it is written there
                max_val = np.max(np.abs(audio))
                audio = np.zeros_like(audio) if max_val < 1e-8 else audio / max_val
                audio = np.clip(audio, -1.0, 1.0).astype(np.float32)
                chunks.append(np.clip(audio * 32767.0, -32767.0, 32767.0).astype(np.int16))
            out.write(struct.pack(">i", len(chunks)))
            for a in chunks:
                out.write(struct.pack(">i", len(a)))
                out.write(a.astype(">i2").tobytes())
