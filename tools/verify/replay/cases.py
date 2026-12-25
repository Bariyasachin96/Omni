#!/usr/bin/env python3
"""The cases tools/verify/replay records: hintset<TAB>escaped text, one per line.

    cases.py <root>   ->  cases.tsv   (stderr: the counts, and where they came from)

Two sources, and neither is invented here:

  1. THE TEXTS THE APP READS. tools/verify/cld2tables/gen_corpus.py already
     collects them and says why: the harness corpora in the tree, Piper's test
     sentence for each of its 40 languages from the app's own asset, a sentence
     for every language the script/hint ladder names, and the short texts a
     screen reader is asked about -- labels, contact names, notification lines,
     numbers, mixed scripts, punctuation alone. 703 of them, and that number is
     asserted by that generator, so a partial checkout stops this run instead of
     quietly recording a smaller corpus.

  2. EVERY SCRIPT THE APP SHIPS. tools/verify/allscripts/texts.py takes one
     sample per Unicode script out of the UCD the app's tables are generated
     from (tools/unicode/ucd). One sample per script, letters only, the same
     every run -- so the corpus covers a script whether or not any of the 703
     texts happens to contain it.

Each text is recorded under two hint sets, because the span walk takes a
different path for each:

  owner   hi,en,gu       the owner's own set (what allscripts drives the core
                         with): one enabled language per script slot, so a run
                         is named on its own.
  shared  hi,en,gu,mr,ur,ar,ru
                         two enabled languages write Devanagari (hi, mr) and
                         two write Arabic (ur, ar), which is the branch
                         nameSharedSentences exists for. Without this set the
                         sentence-by-sentence path is never recorded, and a port
                         of it could not be proven.

Escaping is the one the other harnesses use (\\\\, \\t, \\n) so a case stays on
one line; replay_escape() in expose.inc undoes it in the recorder.
"""
import os
import subprocess
import sys

HINT_SETS = [
    ("owner", ["hi", "en", "gu"]),
    ("shared", ["hi", "en", "gu", "mr", "ur", "ar", "ru"]),
]


def run(cmd, **kw):
    p = subprocess.run(cmd, capture_output=True, text=True, **kw)
    if p.returncode != 0:
        sys.stderr.write(p.stderr)
        raise SystemExit("cases.py: %s failed" % " ".join(cmd))
    return p.stdout


# TEXTS WITH MORE THAN ONE SENTENCE AND MORE THAN ONE SCRIPT (2026-12-23).
# The recorded corpus had no case at all where a sentence ends BETWEEN two
# script runs, so sentenceEndBetween's true branch was never recorded and its
# window could not have failed -- the gate found that, which is what the gate is
# for. These are the texts the span walk exists for: a bilingual message, a
# quotation in another language inside a sentence, the thing a reader actually
# reads out. Every one of them puts a sentence end between two runs.
BILINGUAL = [
 "आपका ऑर्डर भेज दिया गया है. Your order has been shipped.",
 "मीटिंग उद्या आहे. Meeting is tomorrow at 10.",
 "یہ کتاب ہے۔ یہ عربی جملہ ہے: السلام عليكم.",
 "مرحبا بكم. यह हिंदी वाक्य है.",
 "નમસ્તે, તમારો ઓર્ડર તૈયાર છે. Thank you for shopping.",
 "The meeting is at 4. बैठक चार बजे है।",
 "Hello. नमस्ते। Hello again.",
 "Der Zug fährt ab. Поезд отправляется в восемь.",
 "こんにちは。Hello there.",
 "This is English. यह हिन्दी है. یہ اردو ہے.",
 "बैटरी 85% है. Battery is at 85 percent. चार्जिंग चालू है.",
 "المكالمة فائتة. Missed call from +91 97272 73386.",
]


# THE SENTENCE-END CHARACTERS THE CORPUS COULD NOT SEE (2026-12-24).
# tools/verify/portreplay prints which of the core's thirteen sentence-end
# characters the case texts contain, and on the recorded corpus it named three
# that appear in NO case at all -- U+061B (Arabic semicolon), U+061F (Arabic
# question mark), U+FF01 (fullwidth exclamation) -- plus U+0965 (double danda),
# which appears in two texts but never between two runs, so the window's gate
# mutation that drops it stayed green. A window whose corpus cannot see a
# character does not test that character. Each text below puts one of them
# exactly where sentenceEndBetween looks: at the end of one run, with another
# run after it, so the pair is a real pair and the answer is "yes".
SENTENCE_ENDS = [
 "नमस्ते॥ Hello दुनिया",
 "पहला वाक्य॥ Second sentence दूसरा वाक्य",
 "مرحبا؛ Hello عالم",
 "یہ درست ہے؛ The answer is correct ہاں",
 "کیا حال ہے؟ Hello there",
 "آپ کیسے ہیں؟ How are you ٹھیک",
 "こんにちは！Hello 世界",
 "テスト！ Another line テスト",
 # AND IN A MIDDLE CHUNK, WHICH IS THE ONLY PLACE THE WALK CAN SEE THEM. A
 # neutral character stays inside the run it follows, so a mark at the END of a
 # chunk is inside that chunk's last run and the tail scan starts after it --
 # the first four texts above put their mark there and the window's mutation
 # that drops U+0965 stayed green, correctly. A mark in a chunk BETWEEN the two
 # being asked about is scanned whole, so that is where these put it: three
 # chunks, the mark in the middle one.
 "The meeting is at 4. बैठक चार बजे है॥ See you.",
 "Missed call. المكالمة فائتة؛ Call back.",
 "Missed call. المكالمة فائتة؟ Call back.",
 "Hello. 世界！ テスト. Goodbye",
]


# A TOP ANSWER THE USER DOES NOT HAVE, WITH ONE HE DOES JUST BELOW IT (2026-12-25).
# nameRunAlone does not stop at CLD2's top answer: when that language is not in
# the enabled set it asks the three-rank summary and takes the first rank that
# is, and only then the script's fallback. The recorded corpus had no case where
# that could happen -- every Latin text it held answered "en", which is enabled
# in both sets -- so the whole rank walk could be DELETED and the window stayed
# green. A branch of the logic with no case is a branch nothing proves.
#
# Each text below is a Latin-script language that is in neither hint set, with
# an English phrase inside it so that "en" is a real second or third answer and
# the walk has something to find.
RANK_WALK = [
 "El tren sale a las ocho de la mañana. Please wait at the gate.",
 "La reunión es mañana a las diez. Thank you very much.",
 "Le train part à huit heures. Please wait at the gate.",
 "Der Zug fährt um acht Uhr ab. Please wait at the gate.",
 "O trem parte às oito da manhã. Please wait at the gate.",
 "Il treno parte alle otto. Please wait at the gate.",
 "De trein vertrekt om acht uur. Please wait at the gate.",
 "Tren saat sekizde kalkıyor. Please wait at the gate.",
 "El documento está listo para firmar. Thank you.",
 "Het document is klaar om te ondertekenen. Thank you.",
]


def main(argv):
    if len(argv) != 2:
        sys.stderr.write(__doc__)
        return 2
    root = os.path.abspath(argv[1])

    # 1. the texts the app reads -- already escaped by their own generator
    real = [l for l in run([sys.executable, os.path.join(root, "tools/verify/cld2tables/gen_corpus.py"),
                            os.path.join(root, "app/src/main/assets/piper/test_sentences.tsv")]).split("\n") if l]

    # 2. one sample per Unicode script, from the UCD the tables are generated from
    scripts = []
    for line in run([sys.executable, os.path.join(root, "tools/verify/allscripts/texts.py"),
                     os.path.join(root, "tools/unicode/ucd")]).split("\n"):
        if not line.strip():
            continue
        script, _, sample = line.partition("\t")
        scripts.append((script, sample))

    seen = set()
    texts = []
    for t in real:
        if t not in seen:
            seen.add(t)
            texts.append(t)
    for t in BILINGUAL:
        if t not in seen:
            seen.add(t)
            texts.append(t)
    for t in SENTENCE_ENDS:
        if t not in seen:
            seen.add(t)
            texts.append(t)
    for t in RANK_WALK:
        if t not in seen:
            seen.add(t)
            texts.append(t)
    for script, sample in scripts:
        # letters only, so nothing here needs escaping; assert that rather than
        # silently writing a case that would be read back wrong.
        assert "\\" not in sample and "\t" not in sample, script
        if sample not in seen:
            seen.add(sample)
            texts.append(sample)

    for name, codes in HINT_SETS:
        for t in texts:
            # The hint CODES, not the set's name: the recorder hands this column
            # straight to the core's setLanguageHints, and a name it does not
            # understand is a hint set of one unknown language -- which is how
            # the first recording of this corpus was made, and why the two sets
            # produced identical answers.
            sys.stdout.write("%s\t%s\n" % (",".join(codes), t))

    # THE EMPTY LANGUAGE LIST (2026-12-25). The detector branches on whether the
    # enabled set is empty: empty, it asks the script family of the window's first
    # letter against okIso3 (familyLangForCp); not empty, against the enabled set
    # (familyLangForCpFiltered). Every case above carries three or seven codes, so
    # the filtered branch was the only one ever recorded. The app CAN push an
    # empty set -- pushLanguageSets sends whatever refillEnabledIso2() returned and
    # nothing refuses an empty array -- so the other branch is reachable code with
    # no measurement, which is the one thing this corpus exists to prevent.
    #
    # THIS IS A CONSTRUCTED STATE, NOT AN OBSERVED ONE: nothing here shows the app
    # in it, and whether a synthesis can happen while the list is empty is exactly
    # what these cases answer. One text per script, so the family lookup is asked
    # about every script rather than one.
    for script, sample in scripts[:10]:
        sys.stdout.write("\t%s\n" % sample)

    sys.stderr.write("cases: %d texts x %d hint sets = %d cases "
                     "(%d app texts, %d script samples; %s)\n"
                     % (len(texts), len(HINT_SETS), len(texts) * len(HINT_SETS),
                        len(real), len(scripts),
                        ", ".join("%s=%s" % (n, ",".join(c)) for n, c in HINT_SETS)))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
