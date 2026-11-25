"""Piper's own answers, from piper-tts itself (1.8.0, the release the app's code
was read from): run with that package's Python.
  ids <configs list> <texts.jsonl> <out.tsv>
      phonemes by piper.phonemize_espeak.EspeakPhonemizer (its own eSpeak NG and
      data), ids by piper.phoneme_ids.phonemes_to_ids -- as PiperVoice.phonemize
      and synthesize use them, without the [[ ]] blocks and Arabic's diacritizer,
      which the app deliberately does not take
  audio <model> <config with noise 0> <texts.jsonl> <out.bin>
      PiperVoice.synthesize's int16 sound per sentence"""
import json, struct, sys, unicodedata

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
                for si, s in enumerate(sentences):
                    if not s:
                        continue
                    ids = phonemes_to_ids(s, cfg["phoneme_id_map"])
                    out.write(f"{key}\t{ti}\t{si}\t{','.join(map(str, ids))}\n")
else:
    import logging
    logging.disable(logging.WARNING)
    from piper import PiperVoice
    from piper.config import SynthesisConfig
    voice = PiperVoice.load(sys.argv[2], config_path=sys.argv[3])
    texts = texts_of(sys.argv[4])
    with open(sys.argv[5], "wb") as out:
        for text in texts:
            chunks = [c.audio_int16_array for c in voice.synthesize(text, SynthesisConfig())]
            out.write(struct.pack(">i", len(chunks)))
            for a in chunks:
                out.write(struct.pack(">i", len(a)))
                out.write(a.astype(">i2").tobytes())
