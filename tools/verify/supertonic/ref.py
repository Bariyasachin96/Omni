#!/usr/bin/env python3
"""Supertone's own SDK (supertonic 1.3.1) on the harness's texts -- the reference
the app's Kotlin is compared with.

  text  <model dir> <texts.jsonl> <out.tsv>
        per text: chunk_text's chunks, each chunk's _preprocess_text, whether
        validate_text takes the text, and (if so) each chunk's ids.
  chars <model dir> <out.bin>
        validate_text of every single code point: one byte each (1 = taken).
  audio <model dir> <cases.jsonl> <out.bin>
        per case (lang, voice, speed, text): for each chunk_text chunk, the
        SDK's own Supertonic.__call__ (8 steps) with np.random.randn recorded:
        the noise it drew, the duration and the sound. Also checks that
        TTS.synthesize joins those sounds with 0.3 s of silence.
"""
import json, struct, sys
import numpy as np
import supertonic.core as core
from supertonic import TTS
from supertonic.config import DEFAULT_MAX_CHUNK_LENGTH, DEFAULT_MAX_CHUNK_LENGTH_KO
from supertonic.utils import chunk_text

mode, model_dir = sys.argv[1], sys.argv[2]

def max_len(lang):
    return DEFAULT_MAX_CHUNK_LENGTH_KO if lang == "ko" else DEFAULT_MAX_CHUNK_LENGTH

if mode == "text":
    tp = core.UnicodeProcessor(model_dir + "/onnx/unicode_indexer.json")
    with open(sys.argv[4], "w", encoding="utf-8") as out:
        for line in open(sys.argv[3], encoding="utf-8"):
            row = json.loads(line)
            lang, text = row["lang"], row["text"]
            try:
                chunks = chunk_text(text, max_len(lang))
            except Exception as e:
                chunks = ["ERROR " + type(e).__name__]
            pre = [tp._preprocess_text(c, lang) for c in chunks]
            valid, _ = tp.validate_text(text)
            ids = []
            if valid:
                for c in chunks:
                    i, _ = tp([c], lang)
                    ids.append([int(x) for x in i[0]])
            out.write("\t".join([json.dumps(chunks, ensure_ascii=True), json.dumps(pre, ensure_ascii=True),
                                 "1" if valid else "0", json.dumps(ids)]) + "\n")
elif mode == "chars":
    tp = core.UnicodeProcessor(model_dir + "/onnx/unicode_indexer.json")
    out = bytearray(0x110000)
    for cp in range(0x110000):
        if 0xD800 <= cp <= 0xDFFF:
            continue
        ok, _ = tp.validate_text(chr(cp))
        out[cp] = 1 if ok else 0
    open(sys.argv[3], "wb").write(bytes(out))
elif mode == "audio":
    tts = TTS(model="supertonic-3", model_dir=model_dir, auto_download=False)
    drawn = []
    rng = np.random.default_rng(20261125)
    def randn(*shape):
        a = rng.standard_normal(shape)
        drawn.append(a.astype(np.float32))
        return a
    np.random.randn = randn
    with open(sys.argv[4], "wb") as out:
        cases = [json.loads(l) for l in open(sys.argv[3], encoding="utf-8")]
        out.write(struct.pack(">i", len(cases)))
        for case in cases:
            style = tts.get_voice_style(case["voice"])
            chunks = chunk_text(case["text"], max_len(case["lang"]))
            out.write(struct.pack(">i", len(chunks)))
            wavs = []
            recorded = []
            for chunk in chunks:
                drawn.clear()
                wav, dur = tts.model([chunk], style, 8, case["speed"], case["lang"])
                recorded.append(drawn[0].copy())
                noise = drawn[0].reshape(-1)
                wav = wav.reshape(-1).astype(np.float32)
                wavs.append(wav)
                out.write(struct.pack(">f", float(dur[0])))
                out.write(struct.pack(">i", noise.size)); out.write(noise.astype(">f4").tobytes())
                out.write(struct.pack(">i", wav.size)); out.write(wav.astype(">f4").tobytes())
            # TTS.synthesize on the whole text, given the same noise again, must
            # be these chunks joined with 0.3 s of silence (nothing trimmed).
            replay = [n for n in recorded]
            np.random.randn = lambda *shape: replay.pop(0).reshape(shape)
            whole, _ = tts.synthesize(case["text"], voice_style=style, total_steps=8, speed=case["speed"], lang=case["lang"])
            np.random.randn = randn
            silence = np.zeros(int(0.3 * tts.sample_rate), dtype=np.float32)
            joined = []
            for i, w in enumerate(wavs):
                joined.append(w)
                if i < len(wavs) - 1:
                    joined.append(silence)
            joined = np.concatenate(joined)
            same = whole.reshape(-1).shape == joined.shape and np.array_equal(whole.reshape(-1), joined)
            out.write(struct.pack(">i", 1 if same else 0))
else:
    sys.exit("unknown mode " + mode)
