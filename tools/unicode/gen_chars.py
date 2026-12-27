#!/usr/bin/env python3
"""Emit the character-class table for every script the app has voices for.

WHAT SHIPS is code point to class, plus the script that owns the character and
the scripts that also use it, so a shared character -- the danda, the double
danda, the Vedic stress signs -- is never claimed by one script. No names ship:
the class IS the identification, and a name string in the app would be data no
call site reads.

WHAT DOES NOT SHIP is the Unicode name of every character. The generator needs
the names -- the class is derived from them -- and so does the gate, which has to
name the exact character that broke. Both live here and in
tools/verify/chars/expected.txt; neither is in the APK.

The class comes from the name and the general category, by the ladder below, and
never invents a distinction the name does not state. Where a script has a sign
with a name of its own -- Sinhala AL-LAKUNA, Tibetan MCHU CAN, Hebrew ACCENT
ETNAHTA -- the name is the record and the class stays OTHER_MARK.

Identification only: nothing here rewrites a character, and what a voice
pronounces for it is the voice's business.

    tools/unicode/gen_chars.py --ucd tools/unicode/ucd \
        --out app/src/main/java/com/sachinbaria/easyvoice/CharactersData.kt \
        --gate tools/verify/chars/expected.txt

With --check it writes nothing: it regenerates the table and compares it with what
is committed, so tools/check-all.sh can fail on a table that has drifted from the
UCD. The gate file is written only by a real run, because it is the record a
reviewer reads, not a build product.
"""
import argparse, os, sys

SCRIPTS = ["Devanagari", "Bengali", "Gurmukhi", "Gujarati", "Oriya", "Tamil", "Telugu",
           "Kannada", "Malayalam", "Sinhala", "Arabic", "Hebrew", "Thai", "Lao",
           "Khmer", "Myanmar", "Tibetan"]

INDIC = {"Devanagari", "Bengali", "Gurmukhi", "Gujarati", "Oriya", "Tamil", "Telugu",
         "Kannada", "Malayalam", "Sinhala"}

# A CLASS WITH NO READER DOES NOT SHIP - THAT WAS THE RULE, AND IT IS NOT TRUE YET
# (2026-12-27). Nine classes have a predicate in Devanagari.kt, and NOTHING CALLS
# Devanagari: the object has no call site in app/, sender/ or the tests, and the
# other twelve classes are not named outside this table. So the table identifies
# every character and no decision asks it yet - see CODE_NOTES, "The character
# table is identification, and it is not yet a decision", for the one site a
# wiring would touch and the evidence it would need. The rule stays here because
# it is the rule to restore, not because the tree meets it.
CLASSES = [
    "LETTER", "INDEPENDENT_VOWEL", "CONSONANT", "COMBINING_LETTER", "VOWEL_SIGN",
    "ANUSVARA", "CANDRABINDU", "VISARGA", "VIRAMA", "NUKTA", "AVAGRAHA", "OM",
    "VEDIC_SIGN", "DIGIT", "COMBINING_DIGIT", "DANDA", "DOUBLE_DANDA",
    "ABBREVIATION_SIGN", "OTHER_MARK", "OTHER_SIGN", "UNASSIGNED",
]

VOWEL_WORDS = {"A", "AA", "I", "II", "U", "UU", "R", "RR", "L", "LL", "E", "AI", "O",
               "AU", "OE", "OOE", "AW", "CANDRA A", "CANDRA E", "SHORT E", "SHORT O",
               "CANDRA O"}


def tail(name):
    return name.split()[-1] if name else ""


def classify(name, cat, script, vowels):
    """Name, category, script and the script's vowel tokens in; class out."""
    if not name or name.startswith("<"):
        return "UNASSIGNED"
    if "DANDA" in name:
        return "DOUBLE_DANDA" if "DOUBLE" in name else "DANDA"
    if "ABBREVIATION SIGN" in name: return "ABBREVIATION_SIGN"
    if name.endswith(" LETTER OM") or name.endswith(" OM"): return "OM"
    if "VEDIC" in name: return "VEDIC_SIGN"
    if "ANUSVARA" in name or "ANUSVARAYA" in name: return "ANUSVARA"
    if "CANDRABINDU" in name or "CANDRA BINDU" in name: return "CANDRABINDU"
    if "VISARGA" in name or "VISARGAYA" in name: return "VISARGA"
    if "VIRAMA" in name or "HALANT" in name: return "VIRAMA"
    if "NUKTA" in name: return "NUKTA"
    if "AVAGRAHA" in name: return "AVAGRAHA"
    if name.startswith("COMBINING DEVANAGARI DIGIT"): return "COMBINING_DIGIT"
    if name.startswith("COMBINING DEVANAGARI LETTER"): return "COMBINING_LETTER"
    if cat == "Nd": return "DIGIT"
    if cat.startswith("M"):
        if "VOWEL SIGN" in name or "PRISHTHAMATRA" in name or "SARA " in name:
            return "VOWEL_SIGN"
        if " SIGN " in name and tail(name) in vowels: return "VOWEL_SIGN"
        return "OTHER_MARK"
    if cat in ("Lo", "Lm", "Lt", "Lu", "Ll"):
        if script in INDIC and " LETTER " in name:
            return "INDEPENDENT_VOWEL" if tail(name) in VOWEL_WORDS else "CONSONANT"
        return "LETTER"
    return "OTHER_SIGN"


def ranges(path):
    out = []
    for line in open(path, encoding="utf-8"):
        line = line.split("#")[0].strip()
        if not line:
            continue
        rng, name = [x.strip() for x in line.split(";")]
        a, b = rng.split("..") if ".." in rng else (rng, rng)
        out.append((int(a, 16), int(b, 16), name))
    out.sort()
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--ucd", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--gate")
    ap.add_argument("--check", action="store_true",
                    help="regenerate and compare with --out; write nothing")
    a = ap.parse_args()
    if not a.check and not a.gate:
        ap.error("--gate is required unless --check is given")

    scripts = ranges(os.path.join(a.ucd, "Scripts.txt"))
    scx = ranges(os.path.join(a.ucd, "ScriptExtensions.txt"))
    bit = {s: 1 << i for i, s in enumerate(SCRIPTS)}

    # Script_Extensions lists the short aliases ("Deva", "Beng"); Scripts.txt uses
    # the long names. The aliases come from the UCD, not from a table here.
    alias = {}
    for line in open(os.path.join(a.ucd, "PropertyValueAliases.txt"), encoding="utf-8"):
        line = line.split("#")[0].strip()
        if not line.startswith("sc ;"):
            continue
        f = [x.strip() for x in line.split(";")]
        if len(f) >= 3:
            alias[f[1]] = f[2]

    def script_of(cp):
        for lo, hi, name in scripts:
            if lo <= cp <= hi: return name
            if lo > cp: return None
        return None

    def scx_of(cp):
        for lo, hi, names in scx:
            if lo <= cp <= hi:
                return sum(bit[alias[n]] for n in names.split() if n in alias and alias[n] in bit)
            if lo > cp: return 0
        return 0

    raw = []
    for line in open(os.path.join(a.ucd, "UnicodeData.txt"), encoding="utf-8"):
        f = line.split(";")
        cp = int(f[0], 16)
        name, cat = f[1], f[2]
        if name.endswith(", First>") or name.endswith(", Last>"):
            continue
        own = script_of(cp)
        shared = scx_of(cp)
        if own in bit:
            shared |= bit[own]
        elif not shared:
            continue
        raw.append((cp, name, cat, own, shared))
    raw.sort()

    # Each script's vowel tokens: the tail of a letter the script also writes as
    # a sign. Devanagari LETTER AA pairs with VOWEL SIGN AA; a Tibetan SIGN YAR
    # TSHES pairs with nothing and stays a mark under its own name.
    letters, signs = {}, {}
    for cp, name, cat, own, shared in raw:
        if " LETTER " in name:
            letters.setdefault(own, set()).add(tail(name))
        if " SIGN " in name:
            signs.setdefault(own, set()).add(tail(name))
    vowels = {s: letters.get(s, set()) & signs.get(s, set()) for s in SCRIPTS}

    rows = [(cp, name, cat, own, shared, classify(name, cat, own, vowels.get(own, set())))
            for cp, name, cat, own, shared in raw]

    w = ["package com.sachinbaria.easyvoice", "",
         "// GENERATED by tools/unicode/gen_chars.py from the Unicode Character Database.",
         "// Do not edit; re-run the script. One entry per character: what it is (its class),",
         "// the script that owns it, and the scripts that also use it. No names: the class is",
         "// the identification. Identification only; nothing here rewrites a character.",
         "internal object CharactersData {",
         "    enum class Class { " + ", ".join(CLASSES) + " }", "",
         "    // The seventeen scripts, in bit order for the Script_Extensions mask.",
         "    val SCRIPT_NAMES = arrayOf(%s)" % ", ".join('"%s"' % s for s in SCRIPTS), "",
         "    val CODE_POINTS: IntArray by lazy { ints(\"%s\") }" % ",".join(str(r[0]) for r in rows),
         "    val CLASSES: ByteArray by lazy { bytes(\"%s\") }" % ",".join(
             str(CLASSES.index(r[5])) for r in rows),
         "    val OWN: ByteArray by lazy { bytes(\"%s\") }" % ",".join(
             str(SCRIPTS.index(r[3])) if r[3] in bit else "-1" for r in rows),
         "    val SHARED: IntArray by lazy { ints(\"%s\") }" % ",".join(str(r[4]) for r in rows),
         "",
         """    private fun ints(s: String): IntArray {
        var n = 1
        for (ch in s) if (ch == ',') n++
        val out = IntArray(n)
        var at = 0
        var i = 0
        while (i < s.length) {
            var j = i
            var neg = false
            if (s[j] == '-') { neg = true; j++ }
            var v = 0
            while (j < s.length && s[j] != ',') { v = v * 10 + (s[j] - '0'); j++ }
            out[at++] = if (neg) -v else v
            i = j + 1
        }
        return out
    }

    private fun bytes(s: String): ByteArray {
        val v = ints(s)
        val out = ByteArray(v.size)
        for (k in v.indices) out[k] = v[k].toByte()
        return out
    }
}"""]
    text = "\n".join(w) + "\n"
    if a.check:
        have = open(a.out, encoding="utf-8").read() if os.path.exists(a.out) else ""
        if have != text:
            sys.exit("%s is out of date; re-run tools/unicode/gen_chars.py without --check" % a.out)
        print("%s matches the UCD" % a.out)
        return
    open(a.out, "w", encoding="utf-8").write(text)

    # The gate's copy: the name of every character, so a failure names it. Test
    # data, checked in, never in the APK.
    os.makedirs(os.path.dirname(a.gate), exist_ok=True)
    with open(a.gate, "w", encoding="utf-8") as g:
        g.write("# code point;class;Unicode name -- test data, from tools/unicode/gen_chars.py\n")
        for cp, name, cat, own, shared, cls in rows:
            g.write("%04X;%s;%s\n" % (cp, cls, name))

    from collections import Counter
    print("wrote %s: %d characters, %d bytes of class data"
          % (a.out, len(rows), sum(len(str(r[0])) + 3 for r in rows)))
    print("  " + ", ".join("%s %d" % kv for kv in sorted(
        Counter(r[3] if r[3] in bit else "shared" for r in rows).items())))
    print("  classes: " + ", ".join("%s %d" % kv for kv in Counter(r[5] for r in rows).most_common()))


if __name__ == "__main__":
    main()
