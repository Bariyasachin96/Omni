#!/usr/bin/env python3
"""The references the app's Ninada and MMS code is compared with: the
libraries themselves (ninada 5.1.2, transformers' VitsTokenizer, onnxruntime).

  ref.py vocab <out.tsv>
      every language's studio vocabulary: code point (or token) -> id.
  ref.py ninada <texts.jsonl> <out.tsv> <kinds.tsv>
      for every text and every language: the library's sentence blocks
      (engine.split_studio_sentence_blocks, 220 characters, as stream() asks)
      and, per block, clean_studio_text and studio_text_to_ids's ids in the
      VOICE'S OWN language with letters of another script left as they are
      (the app's two documented choices; everything else is the library's
      own code). kinds.tsv says, per block, what the library's own stream()
      would do: "same" (it speaks this language's model with these very ids --
      the app's ids must be IDENTICAL to the library's own there), "translit"
      (letters of another script, no letter of this one: the library
      transliterates them), "switch" (its detection names another language's
      model) or "silent" (no akshara: 0.1 s of room tone).
  ref.py mms <hf tokenizer dir> <texts.jsonl> <out.tsv>
      VitsTokenizer(text).input_ids (empty where nothing of the text is in the
      vocabulary).
  ref.py whole <ninada|mms> <model.onnx> <ids.tsv> <out.bin>
      the whole model's raw sound for each piece the app made (noise 0, length
      1), float32 big-endian: count, then samples, per piece.
"""
import json, struct, sys

def load_texts(path):
    return [json.loads(line) for line in open(path, encoding="utf-8")]

def esc(s):
    return s.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n").replace("\r", "\\r")

def cmd_vocab(out):
    from ninada import studio_g2p as sg
    with open(out, "w", encoding="utf-8") as fh:
        for lang in sorted(sg.STUDIO_VOCABS):
            spec = sg.STUDIO_VOCABS[lang]
            fh.write("%s\tpad\t%d\n%s\tblank\t%d\n" % (lang, spec["pad_id"], lang, spec["blank_id"]))
            for token, i in sorted(spec["char_to_id"].items(), key=lambda kv: kv[0]):
                key = token if len(token) > 1 else "U+%04X" % ord(token)
                fh.write("%s\t%s\t%d\n" % (lang, key, i))

def cmd_ninada(texts_path, out, kinds_out):
    from ninada import studio_g2p as sg, engine as eng, g2p
    orig_native, orig_iast = sg.to_native_model_text, sg.iast_to_devanagari
    def has_alpha(t):
        return any(c.isalpha() for c in t)
    def native_kept(t, *a, **k):
        return t if has_alpha(t) else orig_native(t, *a, **k)
    def iast_kept(t, *a, **k):
        return t if has_alpha(t) else orig_iast(t, *a, **k)
    texts = load_texts(texts_path)
    langs = sorted(sg.STUDIO_VOCABS)
    counts = {}
    with open(out, "w", encoding="utf-8") as fh, open(kinds_out, "w", encoding="utf-8") as kh:
        for case, text in enumerate(texts):
            blocks = eng.split_studio_sentence_blocks(text, max_chars=220)
            for lang in langs:
                spec = sg.STUDIO_VOCABS[lang]
                c2i, blank = spec["char_to_id"], int(spec["blank_id"])
                fh.write("%d\t%s\t%d\n" % (case, lang, len(blocks)))
                for i, block in enumerate(blocks):
                    # the library's own stream(), unpatched
                    sg.to_native_model_text, sg.iast_to_devanagari = orig_native, orig_iast
                    parsed = g2p.text_to_ids(block, lang=lang)
                    lib_ids, resolved, _ = sg.studio_text_to_ids(block, lang=parsed["lang"])
                    lo, hi = sg._SCRIPT_RANGES[lang]
                    letters_elsewhere = lang != "en" and not any(lo <= ord(c) <= hi for c in block.strip()) and has_alpha(block)
                    if letters_elsewhere:
                        kind = "translit"
                    elif not eng._has_pronounceable_content(parsed):
                        kind = "silent"
                    elif resolved != lang:
                        kind = "switch"
                    else:
                        kind = "same"
                    # the voice's own language, letters of another script kept as they are
                    sg.to_native_model_text, sg.iast_to_devanagari = native_kept, iast_kept
                    cleaned = sg.clean_studio_text(block, lang)
                    raw = [c2i[ch] for ch in cleaned if ch in c2i] or [c2i.get(" ", int(spec["pad_id"]))]
                    ids = [blank]
                    for r in raw:
                        ids += [int(r), blank]
                    fh.write("%d\t%s\t%d\t%s\t%s\t%s\n" % (case, lang, i, esc(block), esc(cleaned), ",".join(map(str, ids))))
                    kh.write("%d\t%s\t%d\t%s\t%s\n" % (case, lang, i, kind, ",".join(map(str, lib_ids)) if kind == "same" else ""))
                    counts[kind] = counts.get(kind, 0) + 1
    sg.to_native_model_text, sg.iast_to_devanagari = orig_native, orig_iast
    print("ninada ref: %d texts x %d languages; blocks by what the library's stream() does: %s"
          % (len(texts), len(langs), ", ".join("%s %d" % kv for kv in sorted(counts.items()))))

def cmd_mms(tokdir, texts_path, out):
    import logging
    logging.disable(logging.WARNING)
    from transformers import VitsTokenizer
    tok = VitsTokenizer.from_pretrained(tokdir)
    assert tok.normalize and tok.add_blank and not tok.phonemize and not tok.is_uroman, tokdir
    with open(out, "w", encoding="utf-8") as fh:
        for case, text in enumerate(load_texts(texts_path)):
            ids = tok(text)["input_ids"]
            fh.write("%d\t%s\n" % (case, ",".join(map(str, ids))))

def cmd_whole(family, model, ids_path, out):
    import numpy as np, onnxruntime as ort
    opts = ort.SessionOptions()
    opts.intra_op_num_threads = 4
    s = ort.InferenceSession(model, opts, providers=["CPUExecutionProvider"])
    with open(out, "wb") as fh:
        for line in open(ids_path, encoding="utf-8"):
            ids = np.asarray([[int(x) for x in line.split("\t")[-1].strip().split(",")]], np.int64)
            if family == "ninada":
                feed = {"input_ids": ids, "scales": np.asarray([1.0, 0.0, 0.0], np.float32)}
            else:
                feed = {"x": ids, "x_length": np.asarray([ids.shape[1]], np.int64), "noise_scale": np.asarray([0.0], np.float32),
                        "length_scale": np.asarray([1.0], np.float32), "noise_scale_w": np.asarray([0.0], np.float32)}
            y = np.asarray(s.run(None, feed)[0], np.float32).reshape(-1)
            fh.write(struct.pack(">i", len(y)))
            fh.write(y.astype(">f4").tobytes())

if __name__ == "__main__":
    c = sys.argv[1]
    if c == "vocab": cmd_vocab(sys.argv[2])
    elif c == "ninada": cmd_ninada(sys.argv[2], sys.argv[3], sys.argv[4])
    elif c == "mms": cmd_mms(sys.argv[2], sys.argv[3], sys.argv[4])
    elif c == "whole": cmd_whole(sys.argv[2], sys.argv[3], sys.argv[4], sys.argv[5])
    else: sys.exit("ref.py: unknown command " + c)
