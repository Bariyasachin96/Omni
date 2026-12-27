#!/usr/bin/env python3
"""RECORD WHAT eSPEAK SAYS FOR EACH LATIN WORD IN THE CASES (2026-12-27).

Nothing here is typed by hand. The left side of the harness (tools/verify/hebrewlatin/Driver.kt)
hands every non-Hebrew run to eSpeak, so the phonemes it gets back are eSpeak's, and this file is
where they are recorded -- from piper-tts 1.8.0's own EspeakPhonemizer, the same frontend
tools/verify/piper compares the app's eSpeak path against, with its own eSpeak NG and data.

    python3 record.py texts.tsv latin.tsv

A word is a run of letters or digits; punctuation is not looked up, because eSpeak's own answer
for a leading space or comma is the word itself (measured 2026-12-27). Run it only when a case
gains a word: latin.tsv is committed, so the harness compares against the same bytes every time.
"""
import json
import re
import sys

from piper.phonemize_espeak import EspeakPhonemizer

WORD = re.compile(r"[^\W_]+", re.UNICODE)


def main() -> int:
    texts_path, out_path = sys.argv[1], sys.argv[2]
    words = []
    with open(texts_path, encoding="utf-8") as f:
        next(f)  # the header
        for line in f:
            line = line.rstrip("\n")
            if not line.strip():
                continue
            _, _, text = line.split("\t")
            for word in WORD.findall(text):
                if word not in words and not any("\u0590" <= c <= "\u05FF" for c in word):
                    words.append(word)
    e = EspeakPhonemizer()
    with open(out_path, "w", encoding="utf-8") as out:
        out.write("# word\teSpeak's phonemes, as JSON, from piper-tts 1.8.0 EspeakPhonemizer('en')\n")
        for word in words:
            phonemes = e.phonemize("en", word)
            out.write(word + "\t" + json.dumps(phonemes[0], ensure_ascii=False) + "\n")
    print("recorded " + str(len(words)) + " words into " + out_path)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
