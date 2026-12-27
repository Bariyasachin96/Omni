#!/usr/bin/env python3
"""An independent reading of the UCD files: what every predicate our Kotlin
answers must say, written from the Unicode definitions, not from
tools/unicode/gen_tables.py.

LEFT, the dump on stdin: Dump.kt's answers, taken from the app's own Kotlin --
FancyFold.fold, Segmenter.isEmoji, Segmenter.isLetter, Spans.scriptSlot,
Segmenter.isLatinBufferCp, UnicodeData.bidiControl, UnicodeData.attach.

RIGHT, this file: tools/unicode/ucd read on its own, plus the one table the UCD
cannot supply -- the fold's FIRST step is clsCLD2.a, AutoTTS's own ladder, and
AutoTTS's own clsCLD2.java (the decompile in autotts_reference), lifted by
run.sh through tools/verify/normalizer/slice_ref.py, is dumped and passed in as
argv[3]. Without it the fold column would be
asked a smaller question than the app answers: 128 of the app's 1,062 clsCLD2.a
mappings are not Unicode styling forms at all.

argv: ucd dir, Kotlin UnicodeTables.kt, AutoTTS fold dump (or "-")
"""
import sys, os, re
ucd, kt, autottsdump = sys.argv[1:4]
def rows(f):
    for line in open(os.path.join(ucd, f), encoding="utf-8"):
        b = line.split("#")[0].strip()
        if not b: continue
        x = [y.strip() for y in b.split(";")]; a = x[0].split("..")
        yield int(a[0], 16), int(a[-1], 16), x[1]
def setof(f, val):
    s = set()
    for lo, hi, v in rows(f):
        if v == val: s.update(range(lo, hi + 1))
    return s
def version():
    first = open(os.path.join(ucd, "Scripts.txt"), encoding="utf-8").readline()
    return first.strip("# \n").replace("Scripts-", "").replace(".txt", "")
sc = {}; scx = {}; gc = {}
for lo, hi, v in rows("Scripts.txt"):
    for c in range(lo, hi + 1): sc[c] = v
for lo, hi, v in rows("ScriptExtensions.txt"):
    for c in range(lo, hi + 1): scx[c] = set(v.split())
for lo, hi, v in rows("DerivedGeneralCategory.txt"):
    for c in range(lo, hi + 1): gc[c] = v
cased = setof("DerivedCoreProperties.txt", "Cased")
ldelta = {}
for line in open(os.path.join(ucd, "UnicodeData.txt"), encoding="utf-8"):
    f = line.split(";")
    if len(f) > 13 and f[13]:
        ldelta[int(f[0], 16)] = int(f[13], 16) - int(f[0], 16)
emoji = setof("emoji-data.txt", "Extended_Pictographic") | setof("emoji-data.txt", "Emoji_Component")
bidi = setof("PropList.txt", "Bidi_Control")
# the span slots, by name -- deliberately a different spelling of the same rule
GROUPS = [("Latin","Latn"),("Cyrillic","Cyrl"),("Arabic","Arab"),("Devanagari","Deva"),
          (("Han","Hiragana","Katakana","Bopomofo"),("Hani","Hira","Kana","Bopo")),("Bengali","Beng"),
          ("Greek","Grek"),("Armenian","Armn"),("Hebrew","Hebr"),("Georgian","Geor"),("Gurmukhi","Guru"),
          ("Gujarati","Gujr"),("Oriya","Orya"),("Tamil","Taml"),("Telugu","Telu"),("Kannada","Knda"),
          ("Malayalam","Mlym"),("Sinhala","Sinh"),("Thai","Thai"),("Lao","Laoo"),("Tibetan","Tibt"),
          ("Myanmar","Mymr"),("Khmer","Khmr"),("Ethiopic","Ethi"),("Hangul","Hang")]
longslot = {}; shortslot = {}
for i, (l, s) in enumerate(GROUPS, 1):
    for x in (l if isinstance(l, tuple) else (l,)): longslot[x] = i
    for x in (s if isinstance(s, tuple) else (s,)): shortslot[x] = i
# a living script (CLDR: UAX #31 Recommended or Limited_Use, with a likely
# language) that neither list above names: 34, 35 ... in the order of its name
cldr = os.path.join(os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))), "unicode", "cldr")
code_of = {}
for line in open(os.path.join(ucd, "PropertyValueAliases.txt"), encoding="utf-8"):
    f = [y.strip() for y in line.split("#")[0].split(";")]
    if f[0] == "sc" and len(f) > 2: code_of[f[2]] = f[1]
living_codes = set()
for line in open(os.path.join(cldr, "scriptMetadata.txt"), encoding="utf-8"):
    f = [y.strip() for y in line.split("#")[0].split(";")]
    if len(f) > 5 and f[5] in ("RECOMMENDED", "LIMITED_USE"): living_codes.add(f[0])
has_language = set(re.findall(r'from="und_([A-Z][a-z]{3})" to="[a-z]', open(os.path.join(cldr, "likelySubtags-scripts.txt"), encoding="utf-8").read()))
extra = ["Syriac", "Thaana", "Cherokee", "Canadian_Aboriginal", "Mongolian", "Tagalog", "Limbu"]
own = sorted(n for n in set(sc.values()) if code_of.get(n) in living_codes and code_of.get(n) in has_language
             and n not in longslot and n not in extra)
def slot(c):
    if c < 0x80: return 1 if chr(c).isascii() and chr(c).isalpha() else -1
    if sc.get(c) in longslot: return longslot[sc[c]]
    if sc.get(c) in extra: return 26 + extra.index(sc[c])
    if sc.get(c) in own: return 34 + own.index(sc[c])
    if sc.get(c, "Unknown") not in ("Common", "Inherited", "Unknown"): return 33
    hits = scxslots(c)
    return hits.pop() if len(hits) == 1 else -1
# every slot a Script_Extensions entry names -- the 25, the seven, the living
# ones on 34.., any other (historic) script 33
name_of = {s: n for n, s in code_of.items()}
def slot_of_name(n):
    if n in longslot: return longslot[n]
    if n in extra: return 26 + extra.index(n)
    if n in own: return 34 + own.index(n)
    return None if n in ("Common", "Inherited", "Unknown") else 33
def scxslots(c):
    return {slot_of_name(name_of[x]) for x in scx.get(c, ())} - {None}
def attach(c):
    if c < 0x80 or (c in emoji and c != 0x200D): return -1     # emoji keep their own handling (ZWJ is not one)
    if sc.get(c) == "Inherited" or (sc.get(c) == "Common" and gc.get(c, "Cn") in ("Lm", "Sk", "Mn", "Mc", "Me")):
        return 0 if (c not in scx or "Latn" in scx[c]) else 1
    return -1
# the styling compatibility forms, exactly as gen_tables.py reads them: one
# ASCII letter or digit, a styling tag, not Latin-1 (the ordinal indicators
# a-bar and o-bar are words in Spanish and Portuguese) and not an emoji.
fold = {}
for line in open(os.path.join(ucd, "UnicodeData.txt"), encoding="utf-8"):
    f = line.split(";")
    m = re.match(r"<(font|circle|wide|super|sub|square|small|narrow)> ([0-9A-F]+)$", f[5])
    if m:
        t = int(m.group(2), 16)
        if chr(t).isascii() and chr(t).isalnum() and int(f[0], 16) >= 0x100 and int(f[0], 16) not in emoji:
            fold[int(f[0], 16)] = t
# clsCLD2.a: the fold's first step, and the only part of this reading that is not
# the UCD. It is AutoTTS's own answer, from the repo's transcription of it.
autotts = {}
if autottsdump != "-":
    for line in open(autottsdump):
        a, b = line.split()
        autotts[int(a, 16)] = int(b, 16)
def load_digit_values(ucd):
    """U+XXXX -> its decimal digit value, from UnicodeData.txt field 6."""
    out = {}
    for line in open(os.path.join(ucd, "UnicodeData.txt"), encoding="utf-8"):
        f = line.split(";")
        if len(f) > 6 and f[6]:
            out[int(f[0], 16)] = int(f[6])
    return out


def want_fold(c):
    t = autotts.get(c, c)
    return t if t != c else fold.get(c, c)
lci = []
nums = [int(x, 16) for x in re.findall(r"0x([0-9A-F]+)", open(kt).read().split("intArrayOf(")[1].split(")")[0])]
ktset = set()
for a, b in zip(nums[::2], nums[1::2]): ktset.update(range(a, b + 1))
bad = {k: 0 for k in ("fold", "emoji", "letter", "slot", "latinbuf", "bidi", "attach", "kotlin",
                      "mark", "digit", "punctSpace", "currency", "cased", "lowerDelta")}
first = {}
def miss(k, c, got, want):
    bad[k] += 1
    if k not in first: first[k] = "U+%04X got %s wanted %s" % (c, got, want)
ucdver = version()
dval = load_digit_values(ucd)
ktver = None
lines = 0
for line in sys.stdin:
    if line.startswith("#"):
        # "#kotlin-unicode<TAB>18.0.0" -- the version UnicodeData.kt was generated from
        parts = line.rstrip("\n").split("\t")
        if parts[0] == "#kotlin-unicode": ktver = parts[1]
        continue
    f = line.rstrip("\n").split("\t"); c = int(f[0], 16); lines += 1
    w = want_fold(c)
    if int(f[1], 16) != w: miss("fold", c, "0x%X" % int(f[1], 16), "0x%X" % w)
    e = c in emoji and not (c in (0x23, 0x2A, 0x200D) or 0x30 <= c <= 0x39)
    if (f[2] == "1") != e: miss("emoji", c, f[2], int(e))
    if (f[3] == "1") != (gc.get(c, "Cn") in ("Lu", "Ll", "Lt", "Lm", "Lo") or (c < 0x80 and chr(c).isalpha())):
        miss("letter", c, f[3], int(gc.get(c, "Cn") in ("Lu", "Ll", "Lt", "Lm", "Lo") or (c < 0x80 and chr(c).isalpha())))
    if int(f[4]) != slot(c): miss("slot", c, f[4], slot(c))
    lat = (c <= 0x24F or 0x1E00 <= c <= 0x1EFF or 0x2000 <= c <= 0x206F or 0x20A0 <= c <= 0x20CF
           or 0x2C60 <= c <= 0x2C7F or 0xA720 <= c <= 0xA7FF or sc.get(c) == "Latin")
    if (f[5] == "1") != lat: miss("latinbuf", c, f[5], int(lat))
    if (f[6] == "1") != (c in bidi): miss("bidi", c, f[6], int(c in bidi))
    if int(f[7]) != attach(c): miss("attach", c, f[7], attach(c))
    # THE TABLES, NOT THE FUNCTIONS THAT READ THEM (2026-12-27). Segmenter asks the
    # platform first for these four by the 2026-12-26 decision, so the function's
    # answer is the platform's wherever the platform has one and cannot be compared
    # with the UCD here. The table can be, and was compared with nothing until now.
    cat = gc.get(c, "Cn")
    if (f[8] == "1") != cat.startswith("M"): miss("mark", c, f[8], int(cat.startswith("M")))
    if (f[9] == "1") != (c in dval): miss("digit", c, f[9], int(c in dval))
    if (f[10] == "1") != (cat.startswith("P") or cat == "Zs"):
        miss("punctSpace", c, f[10], int(cat.startswith("P") or cat == "Zs"))
    # the table is the Sc set OUTSIDE ASCII on purpose: U+0024 is named at its own call site.
    if (f[11] == "1") != (cat == "Sc" and c > 0x7F): miss("currency", c, f[11], int(cat == "Sc" and c > 0x7F))
    # cased is DerivedCoreProperties' Cased property, which is what Final_Sigma asks.
    if (f[12] == "1") != (c in cased): miss("cased", c, f[12], int(c in cased))
    # lowerDelta is UnicodeData field 13 (simple Lowercase_Mapping) as a delta, 0 when
    # there is none; SpecialCasing's U+0130 and Final_Sigma are applied in code, not here.
    if int(f[13]) != ldelta.get(c, 0): miss("lowerDelta", c, f[13], ldelta.get(c, 0))
    if (c in ktset) != (sc.get(c) in ("Latin", "Common", "Inherited")):
        miss("kotlin", c, int(c in ktset), int(sc.get(c) in ("Latin", "Common", "Inherited")))
print("Unicode predicates over %d code points, the Kotlin against UCD %s:" % (lines, ucdver))
if ktver is None:
    print("  VERSION  the dump named no Unicode version: Dump.kt must print its header line")
    sys.exit(1)
if ktver != ucdver:
    print("  VERSION  UnicodeData.kt says %s, the UCD here is %s: the tables and the"
          " reference are not the same Unicode" % (ktver, ucdver))
    sys.exit(1)
for k, v in bad.items():
    print("  %-9s %s%s" % (k, "IDENTICAL to the UCD" if v == 0 else "%d DIFFER" % v,
                           "" if v == 0 else "   first: " + first[k]))
sys.exit(1 if any(bad.values()) else 0)
