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
    from piper.config import PiperConfig, SynthesisConfig
    from piper.phoneme_ids import phonemes_to_ids
    # Piper's own tool: piper1-gpl's src/piper/split_voice_for_streaming.py
    # (not in the piper-tts 1.8.0 release), fetched by run.sh beside the work.
    sys.path.insert(0, sys.argv[5] + "/..")
    from split_voice_for_streaming import split_model
    model, config_path, texts_path, app = sys.argv[2], sys.argv[3], sys.argv[4], sys.argv[5]
    max_ids, max_sentence_ids = int(sys.argv[6]), int(sys.argv[7])
    # THE THREADS COME FROM THE HARNESS, NOT FROM A RULE OF THIS FILE'S OWN (2026-12-29). The app speaks on
    # PiperEngine.speakingThreads() = availableProcessors().coerceIn(1, 4); the harness runs that same code and
    # writes the number it used, and run.sh passes it here. Working it out again in Python would be a second copy
    # of the app's rule that can drift from the first (os.sched_getaffinity is not what the JVM answers under a
    # cgroup quota), which is the whole failure this fixes. Required, with no default: a reference that quietly
    # picks its own thread count is what made this comparison machine-dependent.
    try:
        threads = int(sys.argv[8])
    except (IndexError, ValueError):
        print("ref.py: split needs the harness's intra-op thread count as its 8th argument", file=sys.stderr)
        sys.exit(2)
    if threads < 1:
        print("ref.py: split was given %r intra-op threads" % (sys.argv[8],), file=sys.stderr)
        sys.exit(2)
    latent = open(app + "/latent").read().strip()
    encoder_p, decoder_p = split_model(onnx.load(model), latent)
    so = ort.SessionOptions()
    so.log_severity_level = 3
    # THE SAME THREADS THE APP SPOKE ON, OR THIS COMPARES TWO RUNNERS AND NOT TWO DECODERS (2026-12-29).
    # ONNX Runtime's kernels do not give the same float32 answer at different intra-op counts. Measured on
    # hi_IN-rohan-medium, text 16 piece 1 (337 ids, 222464 samples), the whole model against itself with only the
    # thread count changed:
    #     1 vs 2 threads   bit-identical
    #     1 vs 4 threads   at most 0.000566 at sample 142340; 5207 samples over 1e-5, 461 over 1e-4
    #     1 vs 8 threads   at most 0.000717
    # Text 16 is where the worst sample sits because it is the densest stream in the set, not because it is last:
    # 337 ids for 52 characters, against about 1.6 ids per character for the paragraph texts, since eSpeak spells its
    # Arabic-script words out in the Hindi voice, and the worst sample is 64% into the piece and not at a seam.
    # 0.000566 at sample 142340 is exactly what the streamed-vs-whole line reported on run 52429316358, so that
    # number was this session's thread count and not the app's arithmetic: the chunked decode and the split graphs
    # add nothing measurable at that scale, and the run where the two counts happened to agree read 4.74e-06. The
    # app's side of this comparison runs on speakingThreads(), so this side does too, and a runner with a different
    # core count no longer changes the verdict. What the episode was, in one line: this comparison was measuring two
    # thread counts and calling the difference a code defect. The field evidence is better than the bench: commit
    # a1511bd ran this section twice on the same tree, attempt 1 read 0.000566 and attempt 2 read inside the limit,
    # with nothing between them but the runner - one commit, two runners, two answers. A measurement whose answer
    # depends on the machine is worse than no measurement, because it looks like evidence.
    so.intra_op_num_threads = threads
    so.inter_op_num_threads = 1
    def session(m):
        return ort.InferenceSession(m if isinstance(m, str) else m.SerializeToString(), so, providers=["CPUExecutionProvider"])
    enc_p, dec_p = session(encoder_p), session(decoder_p)
    enc_o, dec_o = session(app + "/encoder.onnx"), session(app + "/decoder.onnx")
    # THE WHOLE SIDE ON THE SAME OPTIONS AS EVERYTHING ELSE IN THIS SECTION (2026-12-29). It was
    # voice.phoneme_ids_to_audio, whose session is the one PiperVoice.load builds with a bare SessionOptions() and
    # which therefore ran on whatever thread count ONNX Runtime picks for the machine (see the note on `so` above).
    # This runs the same model with the same feed under the app's thread count. It is the same computation, checked
    # rather than assumed: the feed below is the one phoneme_ids_to_audio builds, and the two agreed to 0 over
    # 222464 samples at 1 thread and again at 2.
    whole_s = session(model)
    # THE SESSION PIPERVOICE.LOAD BUILDS IS NOT USED IN THIS SECTION (2026-12-29). This branch reads the config and
    # phonemizes, and the whole side now runs on whole_s, so loading the voice built a second full-model session that
    # nothing ran: memory spent to read a JSON file, and on a 1.9 GB machine part of why this section cannot be run
    # locally at all. PiperConfig.from_dict + PiperVoice(session=None) gives the same config and the same phonemes,
    # checked rather than assumed: cfg equal, and phonemize identical sentence for sentence over all 16 texts of
    # audio.jsonl on hi_IN-rohan-medium, and again on vi_VN-vivos-x_low (65 speakers).
    cfg = PiperConfig.from_dict(json.load(open(config_path, encoding="utf-8")))
    voice = PiperVoice(session=None, config=cfg)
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
            whole = whole_s.run(None, feed)[0].reshape(-1).astype(np.float32)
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
    verdict = (f"split vs Piper's own: {pieces_n} pieces; latent differs by at most {worst_z:.3g}, decoder sound by {worst_a:.3g}; "
               f"streamed vs whole model: {samples} samples, at most {worst_s:.3g}{where}")
    print(verdict)
    # THE SAME LINE AS A NOTICE, WORD FOR WORD (2026-12-29). The numbers existed only in the log, and a log is not
    # read by everyone who sees a green: this section's whole history is a green that meant nothing to whoever
    # looked at it. So the verdict goes where a run can be read without an artifact, and it carries the same line,
    # not a summary of it - the worst sample and the count over 1e-5 are the two numbers that tell a spike from a
    # floor. A notice is a REPORT AND NEVER A GATE: printing it cannot change the exit code, and the limit check
    # below is still the only thing that decides. It is printed before that check so a red carries its numbers too.
    print("::notice::" + verdict)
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
