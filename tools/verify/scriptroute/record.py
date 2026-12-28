#!/usr/bin/env python3
"""RECORD WHAT eSPEAK SAYS FOR EACH WORD A ROUTED LATIN RUN CARRIES (2026-12-28).

The routed side of the harness (tools/verify/scriptroute/Driver.kt) hands a Latin run to the language that can say
it, and the phonemes the English voice receives are eSpeak's -- exactly what PiperEngine.espeakRun asks eSpeak NG
for. Nothing here is typed by hand: this file records them from piper-tts 1.8.0's own EspeakPhonemizer, the same
frontend tools/verify/piper compares the app's eSpeak path against and the one tools/verify/hebrewlatin's
record.py uses, with its own eSpeak NG and data.

    python3 record.py cases.tsv ipa.tsv

A word is a whitespace-separated token trimmed of punctuation at both ends (the rule record.py uses next door, and
the one Driver.kt reads with). Run it only when a case gains a word: ipa.tsv is committed, so the harness compares
against the same bytes every time.
"""
import json
import re
import sys
import unicodedata

from piper.phonemize_espeak import EspeakPhonemizer

# THE LATIN RUNS, AS THE SCRIPT WALK CUTS THEM. Driver.kt splits a routed piece on whitespace, and the piece itself is
# one run of one script, so a run of Latin letters and digits (with the marks a word carries inside it: a hyphen, an
# apostrophe, a full stop in an abbreviation) is the thing to record. Splitting the whole TEXT on whitespace would
# miss every word written against a Han character -- "打开Wi-Fi设置" is one whitespace token and two scripts.
LATIN_RUN = re.compile(r"[A-Za-z0-9][A-Za-z0-9'\u2019._-]*")


def is_word_char(ch: str) -> bool:
    return ch.isalnum() or unicodedata.category(ch).startswith("M")


def words_in(text: str):
    out = []
    for raw in text.split():
        token = raw
        while token and not is_word_char(token[0]):
            token = token[1:]
        while token and not is_word_char(token[-1]):
            token = token[:-1]
        if token:
            out.append(token)
    return out


def main() -> int:
    cases_path, out_path = sys.argv[1], sys.argv[2]
    words = []
    with open(cases_path, encoding="utf-8") as f:
        next(f)  # the header
        for line in f:
            line = line.rstrip("\n")
            if not line.strip():
                continue
            _, kind, text, _, _ = line.split("\t")
            if kind == "plain":
                continue
            for word in LATIN_RUN.findall(text):
                if word not in words:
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
