#!/usr/bin/env python3
"""Record the expected IPA from Piper's own Hebrew frontend.

    PIPER_PY=<venv with piper-tts> python3 record.py > expected.tsv

THIS IS NOT PART OF A RUN. run.sh compares the app against expected.tsv, which
this writes once; the run itself needs no Python package and no network for
Piper, so it stays fast and offline. Run this again only when the sentences in
texts.py change, and keep the file it writes: the header carries the version of
piper-tts that produced it and the sha256 of the Nakdimon model it used, so a
recorded expectation can always be traced back to the frontend that made it.

Piper's HebrewPhonemizer is phonemize_hebrew.py: Nakdimon (its own bundled copy
of the model) then hebrew_ipa.py. That is the frontend he_IL-saspeech-medium was
trained on, and it is what this app's HebrewRules.kt and HebrewFrontend.kt are
ports of - so the expectation is Piper's answer, never the app's.
"""
import hashlib
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import texts  # noqa: E402


def main():
    try:
        import piper
        from piper.phonemize_hebrew import HebrewPhonemizer
    except ImportError:
        sys.exit("record.py: no piper-tts in this Python (PIPER_PY=<venv with piper-tts>)")
    model = os.path.join(os.path.dirname(piper.__file__), "hebrew", "nakdimon.onnx")
    digest = hashlib.sha256(open(model, "rb").read()).hexdigest() if os.path.exists(model) else "missing"
    phonemizer = HebrewPhonemizer()
    print("# recorded from piper-tts %s, its hebrew/nakdimon.onnx sha256 %s"
          % (getattr(piper, "__version__", "unknown"), digest))
    print("# index<TAB>ipa  (tools/verify/hebrew/texts.py, in order)")
    for index, text in enumerate(texts.texts()):
        sentences = phonemizer.phonemize(text)
        ipa = "".join("".join(sentence) for sentence in sentences)
        print("%d\t%s" % (index, ipa))


if __name__ == "__main__":
    main()
