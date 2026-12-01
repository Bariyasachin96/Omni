#!/usr/bin/env python3
"""The texts the Ninada and MMS proofs read. Written once, deterministic (a
fixed seed), so a difference always reproduces.

  texts.py ninada <out.jsonl>
      every language's own sentences, the strings a screen reader sends (labels,
      times, numbers, percentages, currency, abbreviations, emoji, URLs), digits
      of every Indic script, punctuation the cleaning rewrites, mixed scripts,
      long paragraphs (each way the block splitter cuts), and random strings
      built from each language's script, its vocabulary, Latin, digits,
      punctuation and white space.
  texts.py sound <lang> <out.jsonl>
      a voice's own sentences, labels, a number and a long paragraph (section 3).
  texts.py mms <tokens.txt> <ninada texts.jsonl> <out.jsonl>
      the same sentences, plus random strings from that language's own
      vocabulary and its upper-case forms (the tokenizer lower-cases what is not
      in the vocabulary), punctuation, digits and white space.
"""
import json, random, sys, unicodedata

NATIVE = {
    "hi": ["नमस्ते, आप कैसे हैं?", "मेरा नाम सचिन है। मैं गुजरात में रहता हूँ।", "बैटरी 45% बची है",
           "आज 10:23 बजे मीटिंग है।", "कृपया सेटिंग्स खोलें।", "क्या आप हिंदी बोलते हैं? हाँ!",
           "यह एक लंबा वाक्य है जिसमें कई शब्द हैं, और यह परीक्षण के लिए लिखा गया है कि वाक्यों को सही तरीके से तोड़ा जाता है या नहीं; "
           "इसमें अल्पविराम भी हैं, और अर्धविराम भी, ताकि हर नियम एक बार चले और कोई भी हिस्सा छूटे नहीं।",
           "राम|| श्याम| गीता॥ सीता।। ऋषि ज़रूरी फ़ोन ड़ ढ़ क़ ख़ ग़", "अ॒ग्निमी॑ळे पु॒रोहि॑तं"],
    "mr": ["नमस्कार, तुम्ही कसे आहात?", "माझे नाव सचिन आहे.", "आज पाऊस पडत आहे॥", "नवीन चॅट सुरू करा",
           "ळ ॲ ऑ मराठी भाषा", "पुढील पायरी: सेटिंग्ज उघडा"],
    "gu": ["નમસ્તે, તમે કેમ છો?", "મારું નામ સચિન છે.", "આજે વરસાદ પડે છે।", "બેટરી ૪૫% બાકી છે",
           "ગુજરાતી ભાષા॥ સરસ છે", "નવો સંદેશ: ૧૦:૨૩ વાગ્યે"],
    "bn": ["নমস্কার, আপনি কেমন আছেন?", "আমার নাম সচিন।", "আজ বৃষ্টি হচ্ছে॥", "ৰ ৱ অসমীয়া", "বাংলা ভাষা ১২৩"],
    "pa": ["ਸਤ ਸ੍ਰੀ ਅਕਾਲ, ਤੁਸੀਂ ਕਿਵੇਂ ਹੋ?", "ਮੇਰਾ ਨਾਮ ਸਚਿਨ ਹੈ।", "ੴ ਸਤਿ ਨਾਮੁ॥", "ਪੰਜਾਬੀ ੧੨੩ 456"],
    "or": ["ନମସ୍କାର, ଆପଣ କେମିତି ଅଛନ୍ତି?", "ମୋ ନାମ ସଚିନ।", "ଓଡ଼ିଆ ଭାଷା॥ ୧୨୩"],
    "ta": ["வணக்கம், நீங்கள் எப்படி இருக்கிறீர்கள்?", "என் பெயர் சச்சின்.", "ௐ நம சிவாய", "ஶ்ரீ ராமர்",
           "தமிழ் மொழி, அழகானது", "இது ஒரு வாக்கியம்!"],
    "te": ["నమస్కారం, మీరు ఎలా ఉన్నారు?", "నా పేరు సచిన్.", "తెలుగు భాష ౧౨౩", "ఇది ఒక వాక్యం!"],
    "kn": ["ನಮಸ್ಕಾರ, ನೀವು ಹೇಗಿದ್ದೀರಿ?", "ನನ್ನ ಹೆಸರು ಸಚಿನ್.", "ದುಃಖ ಅಂತಃ ಮನಃ, ಗುರುಃ ಕವಿಃ.", "ಙ್ಮ ಙ್ ಙ ಱ ೞ ೄ ೖ ೠ ಌ ೡ ಁ",
           "ಕನ್ನಡ ಭಾಷೆ ೧೨೩"],
    "ml": ["നമസ്കാരം, സുഖമാണോ?", "എന്റെ പേര് സച്ചിൻ ആണ്.", "അവന്‍ വന്നു", "ൺ ൻ ർ ൽ ൾ ൿ",
           "ണ്‍ ന്‍ ര്‍ ല്‍ ള്‍ ക്‍ ണ്‌ ന്‌", "ൎ ൔ ഺ ൄ", "മലയാളം, ഭാഷ", "ഇത് ഒരു വാക്യം!"],
    "sa": ["धर्मक्षेत्रे कुरुक्षेत्रे समवेता युयुत्सवः।", "ॐ नमः शिवाय॥", "सत्यमेव जयते ऽस्ति",
           "अ॒ग्निमी॑ळे पु॒रोहि॑तं य॒ज्ञस्य॑ दे॒वमृ॒त्विज॑म्।", "राम ऽऽ इति|| गच्छति|", "कर्मण्येवाधिकारस्ते मा फलेषु कदाचन"],
    "en": ["Hello, how are you?", "Dr. Smith lives at 221B Baker St. in London.", "Battery 45%",
           "It costs $3.50 or ₹100 or €2, and $1,250.75 in all.", "The 1st, 2nd, 3rd, 4th, 11th, 12th, 13th, 21st and 101st items.",
           "Version 1.2.3 is out; 192.168.0.1 too.", "CamelCaseWord, HTMLParser, iPhone, ABCdef and XMLHttpRequest.",
           "e.g. this, i.e. that, etc. and approx. 2,500 people; Mr. and Mrs. Jones vs. Prof. Ltd. Co. Inc. Corp.",
           "Call 1234567890 or 9876543210123.", "10:23 am", "It's “quoted” — and ‘single’… done; really: yes",
           "A - B – C — D", "abc123 and 123abc and a1b2c3", "Rs. 500 and No. 7 and St. John", "0 1 2 10 20 99 100 1000 1000000 123456789012",
           "100th 1000th 23rd 42nd 0th", "Wi-Fi, Bluetooth & NFC (on) [off] <auto> \"yes\" @home #tag",
           "U.S.A. and U.K. and e.g.e.g.", "Ünïcödé ñ é àçcents and ﬁ ligature"],
}

GENERIC = ["Settings", "OK", "10:23", "45%", "1", "5", "123", "", " ", "...", "।", "॥", "|", "||", "😀", "👍🏽 ok",
           "a", "A", "Wi-Fi", "₹1,250.50", "https://example.com/a?b=c", "user@example.com", "(test) [x] <y> \"z\"",
           "‌‍﻿", "०१२३ ૧૨૩ ১২৩ ੧੨੩ ୧୨୩ ௧௨௩ ౧౨౩ ೧೨೩ ൧൨൩ 456", "१२:३० बजे", "²³ ① ½",
           "नमस्ते Hello", "Hello नमस्ते", "નમસ્તે नमस्ते", "Привет мир", "مرحبا بالعالم", "你好世界", "こんにちは",
           "- - -", "—", "–", "…", ";;", "::", "''", "\"\"", "“”", "‘’", "a\tb\nc\r\nd", "  spaced   out  ", "  x　y",
           "Mr.", "Dr. ", "e.g.", "No. 5", "1.", "2.5", "1,000", "$5", "€", "₹", "3:45:12", "1/2", "50-50"]

def long_texts():
    hi = "यह एक बहुत लंबा वाक्य है जिसमें कोई विराम चिह्न नहीं है और यह इतना लंबा है कि इसे शब्दों के बीच तोड़ना पड़ेगा क्योंकि इसमें दो सौ बीस से अधिक अक्षर हैं और पुस्तकालय इसे बराबर हिस्सों में बांटता है ताकि हर हिस्सा छोटा रहे और मॉडल को आसानी हो"
    en = ("This is a very long sentence without any punctuation that goes on and on for well over two hundred and twenty characters so that "
          "the block splitter has to cut it between words into roughly equal parts and then glue a short tail back on to the part before it ok")
    clauses = ", ".join("clause number %d has a few words in it" % i for i in range(1, 12)) + "."
    hi_clauses = ", ".join("यह खंड %d है जिसमें कुछ शब्द हैं" % i for i in range(1, 12)) + "।"
    many = " ".join("Sentence %d is short." % i for i in range(1, 30))
    tiny = "A. B. C. Hi. Ok. Yes. No. Go. " * 6
    mixed = "Hello. नमस्ते। How are you? आप कैसे हैं? I am fine! मैं ठीक हूँ॥ " * 3
    return [hi, en, clauses, hi_clauses, many, tiny, mixed, en + " " + en, hi + " " + hi, en + ", tail", en + " two words",
            "word " * 120, ("verylongword" * 30 + " ") * 2]

SCRIPT_RANGE = {"sa": (0x0900, 0x097F), "hi": (0x0900, 0x097F), "mr": (0x0900, 0x097F), "bn": (0x0980, 0x09FF),
                "pa": (0x0A00, 0x0A7F), "gu": (0x0A80, 0x0AFF), "or": (0x0B00, 0x0B7F), "ta": (0x0B80, 0x0BFF),
                "te": (0x0C00, 0x0C7F), "kn": (0x0C80, 0x0CFF), "ml": (0x0D00, 0x0D7F), "en": (0x0041, 0x007A)}
PUNCT = list("|।॥.,;:!?-—–…“”‘’\"'()[]<>{}/\\@#$%&*+=~^_`₹€$") + ["||", "।।", "...", ". .", ""]
SPACES = [" ", " ", " ", "  ", "\n", "\t", " ", " ", "　", "‌", "‍", "﻿", "\r\n"]
LATIN = ["hello", "World", "ABC", "camelCase", "iPhone", "x", "Dr.", "Mr.", "e.g.", "i.e.", "etc.", "approx.", "St.", "Rs.", "No.",
         "1st", "2nd", "3rd", "11th", "21st", "45%", "$3.50", "₹100", "€2", "1,250", "2.5", "1.2.3", "10:23", "a1", "1a"]
DIGITS = [str(n) for n in (0, 1, 7, 12, 99, 100, 123, 2024, 45678, 1234567890)] + ["०", "१२३", "૧૨", "১২", "੧੨", "୧", "௧௨", "౧", "೧೨", "൧"]
VEDIC = ["॑", "॒", "॓", "॔", "᳐", "᳚", "ᳲ", "ऽ", "ऽऽ"]

def script_run(rng, lang, length):
    lo, hi = SCRIPT_RANGE[lang]
    if lang == "en":
        return "".join(rng.choice("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ") for _ in range(length))
    out = []
    for _ in range(length):
        cp = rng.randint(lo, hi)
        out.append(chr(cp))
    return "".join(out)

def fuzz(rng, lang, n):
    other = [l for l in SCRIPT_RANGE if l != lang]
    out = []
    for _ in range(n):
        parts = []
        for _ in range(rng.randint(1, 14)):
            k = rng.random()
            if k < 0.35:
                parts.append(script_run(rng, lang, rng.randint(1, 8)))
            elif k < 0.45:
                parts.append(script_run(rng, rng.choice(other), rng.randint(1, 5)))
            elif k < 0.55:
                parts.append(rng.choice(LATIN))
            elif k < 0.65:
                parts.append(rng.choice(DIGITS))
            elif k < 0.80:
                parts.append(rng.choice(PUNCT))
            elif k < 0.85:
                parts.append(rng.choice(VEDIC))
            else:
                parts.append(rng.choice(SPACES))
            if rng.random() < 0.6:
                parts.append(rng.choice(SPACES))
        out.append("".join(parts))
    return out

# Text with no letters at all -- marks, digits, dandas, punctuation of every
# Indic script: the one kind of text the app converts as the library does
# (to_native_model_text), so every rule of that conversion is reached.
MARKS = [c for lo, hi in ((0x0900, 0x0D7F),) for c in range(lo, hi + 1)
         if unicodedata.category(chr(c))[0] in ("M", "N", "P")]

def letterless(rng, n):
    out = []
    for _ in range(n):
        parts = []
        for _ in range(rng.randint(1, 6)):
            parts.append("".join(chr(rng.choice(MARKS)) for _ in range(rng.randint(1, 4))))
            if rng.random() < 0.3:
                parts.append(rng.choice(DIGITS + PUNCT))
            parts.append(rng.choice([" ", " ", "", "\u200c", "\u200d"]))
        out.append("".join(parts))
    return out

def ninada(path):
    rng = random.Random(20261126)
    texts = []
    for lang, sentences in NATIVE.items():
        texts.extend(sentences)
    texts.extend(GENERIC)
    texts.extend(long_texts())
    # each language's script without letters of another, letters of another
    # without its own, and digits alone: the three ways clean() can go
    for lang in SCRIPT_RANGE:
        texts.extend(fuzz(rng, lang, 300))
        lo, hi = SCRIPT_RANGE[lang]
        if lang != "en":
            texts.append("".join(chr(c) for c in range(lo, hi + 1)))   # the whole block once
    texts.extend(letterless(rng, 600))
    with open(path, "w", encoding="utf-8") as fh:
        for t in texts:
            fh.write(json.dumps(t) + "\n")
    print("ninada texts:", len(texts))

def mms(tokens_path, ninada_path, out):
    rng = random.Random(20261126)
    toks = []
    for line in open(tokens_path, encoding="utf-8").read().split("\n"):
        line = line.rstrip("\r")
        if not line or " " not in line:
            continue
        toks.append(line[: line.rindex(" ")])
    chars = [t for t in toks if len(t) == 1 and t != " "]
    multi = [t for t in toks if len(t) > 1]
    upper = [c.upper() for c in chars if c.upper() != c]
    base = [json.loads(l) for l in open(ninada_path, encoding="utf-8")][:400]
    texts = list(base)
    for _ in range(150):
        parts = []
        for _ in range(rng.randint(1, 16)):
            k = rng.random()
            if k < 0.45 and chars:
                parts.append("".join(rng.choice(chars) for _ in range(rng.randint(1, 7))))
            elif k < 0.60 and upper:
                parts.append("".join(rng.choice(upper) for _ in range(rng.randint(1, 4))))
            elif k < 0.65 and multi:
                parts.append(rng.choice(multi))
            elif k < 0.75:
                parts.append(rng.choice(PUNCT))
            elif k < 0.82:
                parts.append(rng.choice(DIGITS))
            elif k < 0.86:
                parts.append(rng.choice(["İstanbul", "STRASSE ß", "ΣΟΦΙΑ Σ", "ǅungla", "Ǉ", "ﬀ", "Å", "K"]))
            else:
                parts.append(rng.choice(SPACES))
            parts.append(rng.choice(SPACES))
        texts.append("".join(parts))
    with open(out, "w", encoding="utf-8") as fh:
        for t in texts:
            fh.write(json.dumps(t) + "\n")

def sound(lang, out):
    """A voice's own sentences, labels, a number, and a long paragraph."""
    lang = {"hin": "hi", "guj": "gu", "mar": "mr", "eng": "en"}.get(lang, lang)
    own = NATIVE[lang]
    texts = own + ["Settings", "123", "45%", "10:23", "OK"] + [" ".join(own * 3), own[0] + " Hello " + own[-1]]
    with open(out, "w", encoding="utf-8") as fh:
        for t in texts:
            fh.write(json.dumps(t) + "\n")

if __name__ == "__main__":
    if sys.argv[1] == "ninada":
        ninada(sys.argv[2])
    elif sys.argv[1] == "sound":
        sound(sys.argv[2], sys.argv[3])
    else:
        mms(sys.argv[2], sys.argv[3], sys.argv[4])
