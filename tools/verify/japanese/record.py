#!/usr/bin/env python3
"""Record OpenJTalk's labels and Piper's phonemes for each sentence.

    PIPER_PY=<venv with piper-tts and pyopenjtalk-plus> python3 record.py > <dir>

Writes labels.tsv (index, the sentence's full-context labels joined by U+001F)
and expected.tsv (index, the IPA Piper's own frontend makes of those labels).

THE LABELS ARE THE INPUT BECAUSE THEY ARE THE BOUNDARY. OpenJTalk is a native
library the app does not have yet; everything after its labels is a port
(JapaneseFrontend.kt). Recording the labels lets the harness hold the port
against Piper's own output on exactly the data OpenJTalk produces, with no
stand-in anywhere in between - and the day the native half lands, these same
files are what it has to reproduce.
"""
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import texts  # noqa: E402


def main():
    out = sys.argv[1] if len(sys.argv) > 1 else "."
    try:
        import pyopenjtalk
        from piper.phonemize_japanese import JapanesePhonemizer, _split_sentences
    except ImportError as exc:
        sys.exit("record.py: %s (PIPER_PY=<venv with piper-tts and pyopenjtalk-plus>)" % exc)
    phonemizer = JapanesePhonemizer()
    labels_out, expected_out, index = [], [], 0
    for text in texts.TEXTS:
        for sentence in _split_sentences(text):
            labels = pyopenjtalk.make_label(pyopenjtalk.run_frontend(sentence))
            phonemes = phonemizer.phonemize(sentence)
            ipa = "".join("".join(one) for one in phonemes)
            labels_out.append("%d\t%s" % (index, "\u001f".join(labels)))
            expected_out.append("%d\t%s" % (index, ipa))
            index += 1
    open(os.path.join(out, "labels.tsv"), "w", encoding="utf-8").write("\n".join(labels_out) + "\n")
    open(os.path.join(out, "expected.tsv"), "w", encoding="utf-8").write("\n".join(expected_out) + "\n")
    print("recorded %d sentences" % index)


if __name__ == "__main__":
    main()
