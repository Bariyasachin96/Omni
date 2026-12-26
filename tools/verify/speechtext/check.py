#!/usr/bin/env python3
"""What each case in cases.tsv must SOUND like, and that it did not before.

    check.py <prepared.txt> <raw.txt>

Both files are what tools/verify/speechtext/probe.cpp printed: the app now
(PiperText.prepare applied, cases.tsv's third column) and the app before
2026-12-22 (the raw column), over the same cases.

THIS TABLE IS THE REFERENCE SIDE, and it is the reason this harness is not the
Kotlin comparing itself with the Kotlin: our Kotlin chunker decides the chunks,
real eSpeak NG at the pinned commit turns them into IPA, and what that IPA has to
contain is written here by hand, from that eSpeak's own answers. The two sides
are our MixChunker.kt against the IPA eSpeak NG speaks at the commit
tools/ci/espeak.sh pins.

Two assertions, per case:

  * every expectation in EXPECT holds on the IPA the app produces now;
  * for a case marked `fixed`, the raw run BREAKS at least one of the same
    expectations -- otherwise the harness would be proving that a rule exists
    rather than that it changed what is heard, and a rule that stops doing
    anything would pass silently.

The IPA is eSpeak NG's own, at the commit the APK carries, so these are the
phonemes the voice is trained on: "ɖˈɔkʈəɾ" is "doctor" and "ɖˈɔ |" is the
abbreviation read as "do" and cut off as a sentence.

Exit 1 when any case does not hold, and the verdict line names how many did.
"""
import sys

# id -> (expectations, fixed)
#   contains / absent: substrings of the whole case's IPA (all chunks, in order)
#   chunks: the chunk count
#   sentences: the number of sentence ends ("|") -- one per sentence, and a
#              false break inside an abbreviation makes it two
#   langs: the language of each chunk, in order
EXPECT = {
    # ---- Hindi -------------------------------------------------------------
    # "डॉ. शर्मा आए।": the abbreviation is the word doctor, and the sentence
    # does not end after it.
    "hi-abbrev-doctor": ({"contains": ["ɖˈɔkʈəɾ"], "absent": ["ɖˈɔ |"], "sentences": 1}, True),
    # "यह 5 कि.मी. दूर है।": kilometre, one sentence.
    "hi-abbrev-km": ({"contains": ["kˌɪloːmˈiːʈəɾ"], "absent": ["kˈɪ |"], "sentences": 1}, True),
    # The same with the Devanagari abbreviation sign ॰ (U+0970) instead of a dot.
    "hi-abbrev-sign": ({"contains": ["ɖˈɔkʈəɾ"], "absent": ["ɖˈɔ "], "sentences": 1}, True),
    # An abbreviation straight after a danda with no space, and after an em dash:
    # the character before it is punctuation, so it still starts a word. The
    # danda is a real sentence end, so this one is two sentences.
    "hi-abbrev-after-danda": ({"contains": ["ɖˈɔkʈəɾ"], "absent": ["ɖˈɔ |"], "sentences": 2}, True),
    "hi-abbrev-after-dash": ({"contains": ["ɖˈɔkʈəɾ"], "absent": ["ɖˈɔ |"], "sentences": 1}, True),
    # "तारीख 22/12/2026 है।": December, and no English "slash" inside Hindi.
    "hi-date": ({"contains": ["dɪsˈʌmbəɾ"], "absent": ["sl"], "sentences": 1}, True),
    "hi-date-dash": ({"contains": ["dɪsˈʌmbəɾ"], "absent": ["sl"], "sentences": 1}, True),
    # A date that does not exist is NOT invented: 29 February in a common year and
    # 31 February stay as written, so the slash is still read. These are here so a
    # rule cannot quietly start producing a date that was never on the page.
    "hi-date-invalid": ({"contains": ["sl"], "sentences": 1}, False),
    "hi-date-feb-31": ({"contains": ["sl"], "sentences": 1}, False),
    # "मेरे पास ₹500 हैं।": the amount says rupees.
    "hi-currency": ({"contains": ["ɾˈʊpj"], "sentences": 1}, True),
    # Already right before: 500 rupees written out, lakh grouping, a clock time,
    # a question mark. These are here so a rule cannot break them.
    "hi-rupees": ({"contains": ["pˈãcsˈɔː ɾˈʊpjˌeː"], "sentences": 1}, False),
    "hi-number": ({"contains": ["lˈaːkʰ"], "sentences": 1}, False),
    "hi-time": ({"contains": ["dˈʌs tˈiːs"], "sentences": 1}, False),
    "hi-question": ({"contains": ["hˈaːl"], "sentences": 1}, False),
    # eSpeak's own Hindi decimal word is "dəsəmlo"; the written word is right.
    "hi-decimal": ({"contains": ["dˈʌʃəm"], "absent": ["dˌəsəml"], "sentences": 1}, True),
    # A decimal inside a Latin run in a Hindi sentence: the chunker keeps the run
    # apart, so it is read by the English voice as "point", never with the Hindi
    # word for the point. Pinned so a chunk-agnostic decimal rule cannot creep in.
    "hi-mixed-decimal": ({"chunks": 2, "langs": ["eng", "hin"], "contains": ["pɔɪnt"],
                          "absent": ["dˈʌʃəm"]}, False),
    # An English word inside a Hindi sentence keeps its own voice.
    "hi-mixed": ({"chunks": 3, "langs": ["hin", "eng", "hin"]}, False),
    # Text with no sentence end stays one chunk.
    "hi-long": ({"chunks": 1}, False),
    # ---- English -----------------------------------------------------------
    # "Meeting on 22/12/2026.": a date, not "slash".
    "en-date": ({"contains": ["dᵻsˈɛmbɚ"], "absent": ["slˈæʃ"], "sentences": 1}, True),
    # The other order, yyyy-mm-dd, with the sentence's full stop right after the
    # year. Run #1150 proved the old rule refused that full stop and left the date
    # as written; this case and its Kotlin twin pin it.
    "en-date-iso": ({"contains": ["dᵻsˈɛmbɚ"], "sentences": 1}, True),
    "hi-date-iso": ({"contains": ["dɪsˈʌmbəɾ"], "sentences": 1}, True),
    # "Dr. Smith arrived at 10:30 a.m.": no sentence ends after the title.
    "en-abbrev": ({"contains": ["dˈɑːktɚ"], "absent": ["dˈɑːktɚ|"], "sentences": 1}, True),
    # "No. 5 is ready.": number, not "no" and a full stop.
    "en-number-abbrev": ({"contains": ["nˈʌmbɚ"], "absent": ["nˈoʊ"], "sentences": 1}, True),
    # "St. Mary Rd. is 5 km away.": Saint and Road, not "sənt" and "R D".
    "en-street": ({"contains": ["sˈeɪnt", "ɹˈoʊd"], "absent": ["sənt", "ɑːɹdˈiː"], "sentences": 1}, True),
    # Already right before, and must stay right: "$500", "12.5%", a long sentence.
    "en-currency": ({"contains": ["dˈɑːlɚ fˈaɪvhˈʌndɹɪd"], "sentences": 1}, False),
    "en-decimal": ({"contains": ["pɔɪnt fˈaɪv pɚsˈɛnt"], "sentences": 1}, False),
    "en-long": ({"chunks": 1}, False),
}


def parse(path):
    cases, order, current = {}, [], None
    for line in open(path, encoding="utf-8"):
        line = line.rstrip("\n")
        if line.startswith("CASE "):
            body = line[5:]
            cid, _, text = body.partition(" | ")
            current = {"id": cid, "text": text, "prepared": None, "chunks": []}
            cases[cid] = current
            order.append(cid)
        elif current is None:
            continue
        elif line.startswith("  TEXT | "):
            current["prepared"] = line[len("  TEXT | "):]
        elif line.startswith("  CHUNK "):
            rest = line[len("  CHUNK "):]
            head, _, tail = rest.partition(" | ")
            lang, _, voice = head.partition(" ")
            text, _, ipa = tail.rpartition(" | ")
            current["chunks"].append({"lang": lang, "voice": voice, "text": text, "ipa": ipa})
    return cases, order


def breaks(result):
    """Every expectation, as (ok, message)."""
    out = []
    ipa = " ".join(c["ipa"] for c in result["chunks"])
    exp = EXPECT[result["id"]][0]
    for want in exp.get("contains", []):
        out.append((want in ipa, "IPA must contain %r" % want))
    for unwanted in exp.get("absent", []):
        out.append((unwanted not in ipa, "IPA must not contain %r" % unwanted))
    if "chunks" in exp:
        out.append((len(result["chunks"]) == exp["chunks"],
                    "expected %d chunks, got %d" % (exp["chunks"], len(result["chunks"]))))
    if "langs" in exp:
        got = [c["lang"] for c in result["chunks"]]
        out.append((got == exp["langs"], "expected languages %s, got %s" % (exp["langs"], got)))
    if "sentences" in exp:
        got = ipa.count("|")
        out.append((got == exp["sentences"], "expected %d sentence ends, got %d" % (exp["sentences"], got)))
    return out


def main():
    prepared, prepared_order = parse(sys.argv[1])
    raw, _ = parse(sys.argv[2])
    failures = 0
    checked = 0
    checks = 0
    named = set()
    for cid in prepared_order:
        if cid not in EXPECT:
            print("NO EXPECTATION for case %s (cases.tsv and check.py have drifted apart)" % cid)
            failures += 1
            named.add(cid)
            continue
        checked += 1
        checks += len(breaks(prepared[cid]))
        for ok, message in breaks(prepared[cid]):
            if not ok:
                print("FAIL %-18s %s" % (cid, message))
                print("     IPA: %s" % " ".join(c["ipa"] for c in prepared[cid]["chunks"]))
                failures += 1
                named.add(cid)
        if EXPECT[cid][1]:
            if cid not in raw:
                # THE RAW RUN IS THE OTHER HALF OF THE PROOF, so its absence is a
                # failure of its own and not a pass by default.
                print("FAIL %-18s the raw run did not produce this case, so the rule's own "
                      "case cannot be shown to fail without it" % cid)
                failures += 1
                named.add(cid)
            elif all(ok for ok, _ in breaks(raw[cid])):
                print("FAIL %-18s the raw run already satisfies every expectation, so the rule "
                      "is not doing what this case was written for" % cid)
                failures += 1
                named.add(cid)
    missing = [cid for cid in EXPECT if cid not in prepared]
    for cid in missing:
        print("MISSING case %s in cases.tsv (check.py expects it)" % cid)
        failures += 1
        named.add(cid)
    # THE VERDICT IS THE LAST LINE AND CARRIES THE NUMBERS (tools/ci/harness-run.sh
    # quotes it, and compares its figures against tools/ci/harness-baselines.tsv);
    # the names of what failed go on the line before, because a name is not a
    # figure and a verdict that says how many failed and not which is a red nobody
    # can diagnose from an annotation.
    if failures:
        print("\n%d expectation(s) not met over %d cases" % (failures, checked))
        print("HARNESS CASES: speechtext %s" % ",".join(sorted(named)))
        print("HARNESS VERDICT: FAIL speechtext cases=%d checks=%d fails=%d" % (checked, checks, failures))
        return 1
    print("all %d cases hold: every expectation met, and every rule's own case fails without it" % checked)
    print("HARNESS VERDICT: PASS speechtext cases=%d checks=%d fails=0" % (checked, checks))
    return 0


if __name__ == "__main__":
    sys.exit(main())
