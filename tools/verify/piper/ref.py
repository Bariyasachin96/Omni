"""Piper's own answers, from piper-tts itself (1.8.0, the release the app's code
was read from): run with that package's Python.
  ids <configs list> <texts.jsonl> <out.tsv>
      phonemes by piper.phonemize_espeak.EspeakPhonemizer (its own eSpeak NG and
      data), ids by piper.phoneme_ids.phonemes_to_ids -- as PiperVoice.phonemize
      and synthesize use them, without the [[ ]] blocks and Arabic's diacritizer,
      which the app deliberately does not take
  audio <model> <config with noise 0> <texts.jsonl> <out.bin>
      PiperVoice.phoneme_ids_to_audio and synthesize's own scaling, per piece
  split <model> <config with noise 0> <texts.jsonl> <app dir> <max ids> <max sentence ids>
      Piper's own split_voice_for_streaming.split_model at the latent the app's
      PiperSplit found (app dir/latent) against the app's encoder and decoder
      (app dir/encoder.onnx, decoder.onnx): the latent and the sound of every
      piece; and the app's streamed sound (app dir/streamed.bin, chunk by chunk
      as PiperEngine.streamPiece makes it) against phoneme_ids_to_audio on the
      whole model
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
elif sys.argv[1] == "split":
    import logging
    logging.disable(logging.WARNING)
    import numpy as np, onnx, onnxruntime as ort
    from piper import PiperVoice
    from piper.config import SynthesisConfig
    from piper.phoneme_ids import phonemes_to_ids
    # Piper's own tool: piper1-gpl's src/piper/split_voice_for_streaming.py
    # (not in the piper-tts 1.8.0 release), fetched by run.sh beside the work.
    sys.path.insert(0, sys.argv[5] + "/..")
    from split_voice_for_streaming import split_model
    model, config_path, texts_path, app = sys.argv[2], sys.argv[3], sys.argv[4], sys.argv[5]
    max_ids, max_sentence_ids = int(sys.argv[6]), int(sys.argv[7])
    latent = open(app + "/latent").read().strip()
    encoder_p, decoder_p = split_model(onnx.load(model), latent)
    so = ort.SessionOptions()
    so.log_severity_level = 3
    def session(m):
        return ort.InferenceSession(m if isinstance(m, str) else m.SerializeToString(), so, providers=["CPUExecutionProvider"])
    enc_p, dec_p = session(encoder_p), session(decoder_p)
    enc_o, dec_o = session(app + "/encoder.onnx"), session(app + "/decoder.onnx")
    voice = PiperVoice.load(model, config_path=config_path)
    cfg = voice.config
    speaker = cfg.default_speaker_id if cfg.num_speakers > 1 else None
    syn = SynthesisConfig(speaker_id=speaker)
    data = open(app + "/streamed.bin", "rb").read()
    at = 0
    def take(fmt, n=1):
        global at
        v = struct.unpack_from(">" + fmt * n, data, at); at += struct.calcsize(">" + fmt * n); return v
    worst_z = worst_a = worst_s = 0.0
    pieces_n = samples = 0
    # WHERE THE WORST SAMPLE IS, AND HOW MANY ARE OVER A THRESHOLD (2026-12-29). "at most 0.000566" twice, from two
    # different chunk plans, is not what drift looks like: drift accumulates and lands somewhere slightly different
    # each time. One identical maximum smells like a single sample at a single place, and that is a different finding
    # from a decode path that differs everywhere. So the line now names the text, the piece and the sample offset of
    # the worst one, and counts how many samples are over 1e-5 - one number for "a spike" and another for "a floor".
    worst_s_at = None
    over_1e5 = 0
    for text_i, text in enumerate(texts_of(texts_path), 1):
        (n_app,) = take("i")
        made = pieces(voice.phonemize(text), cfg.phoneme_id_map, max_ids, max_sentence_ids, phonemes_to_ids)
        if n_app != len(made):
            print("split: pieces differ", n_app, len(made)); sys.exit(1)
        for piece_i, ids in enumerate(made, 1):
            (m,) = take("i")
            streamed = np.array(take("f", m), dtype=np.float32)
            feed = {"input": np.array([ids], dtype=np.int64), "input_lengths": np.array([len(ids)], dtype=np.int64),
                    "scales": np.array([cfg.noise_scale, cfg.length_scale, cfg.noise_w_scale], dtype=np.float32)}
            if speaker is not None:
                feed["sid"] = np.array([speaker], dtype=np.int64)
            z_p, z_o = enc_p.run(None, feed)[0], enc_o.run(None, feed)[0]
            worst_z = max(worst_z, float(np.max(np.abs(z_p.astype(np.float32) - z_o.astype(np.float32)))))
            dec_in_p, dec_in_o = {"z": z_p}, {"z": z_o}
            if speaker is not None:
                dec_in_p["sid"] = dec_in_o["sid"] = feed["sid"]
            a_p, a_o = dec_p.run(None, dec_in_p)[0].reshape(-1), dec_o.run(None, dec_in_o)[0].reshape(-1)
            worst_a = max(worst_a, float(np.max(np.abs(a_p - a_o))))
            whole = np.asarray(voice.phoneme_ids_to_audio(ids, syn), dtype=np.float32).reshape(-1)
            if len(whole) != len(streamed):
                print("split: lengths differ", len(whole), len(streamed)); sys.exit(1)
            diff = np.abs(whole - streamed)
            over_1e5 += int(np.count_nonzero(diff > 1e-5))
            if float(diff.max()) > worst_s:
                worst_s = float(diff.max())
                worst_s_at = (text_i, piece_i, int(diff.argmax()), int(whole.size))
            pieces_n += 1; samples += len(whole)
    where = (f"; worst at text {worst_s_at[0]} piece {worst_s_at[1]} sample {worst_s_at[2]} of {worst_s_at[3]}, "
             f"{over_1e5} sample(s) over 1e-5" if worst_s_at else "")
    print(f"split vs Piper's own: {pieces_n} pieces; latent differs by at most {worst_z:.3g}, decoder sound by {worst_a:.3g}; "
          f"streamed vs whole model: {samples} samples, at most {worst_s:.3g}{where}")
    limit = 2e-3 if any(t.data_type == 10 for t in onnx.load(model).graph.initializer[:8]) else 1e-4
    if worst_z > limit or worst_a > limit or worst_s > limit:
        print(f"split DIFFERS (limit {limit})"); sys.exit(1)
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
