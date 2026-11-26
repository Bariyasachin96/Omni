#!/usr/bin/env python3
"""The texts the Supertonic harness compares on, one JSON object per line:
{"lang": <Supertonic code>, "text": <text>}.

  - Supertone's own demo texts, every language (the Space's preset-texts.js:
    a quote and a paragraph each);
  - hand-made texts for every rule of the SDK's cleaning and cutting
    (abbreviations, quotes, dashes, emoji, symbols, Unicode compatibility
    forms, whitespace of every kind, paragraphs, endings);
  - random texts from a pool of all of those characters (seeded).

Usage: texts.py <preset-texts.js> <out.jsonl> [random count]"""
import json, random, re, sys

presets, out = sys.argv[1], sys.argv[2]
count = int(sys.argv[3]) if len(sys.argv) > 3 else 20000
LANGS = ["en", "ko", "ja", "ar", "bg", "cs", "da", "de", "el", "es", "et", "fi", "fr", "hi", "hr", "hu",
         "id", "it", "lt", "lv", "nl", "pl", "pt", "ro", "ru", "sk", "sl", "sv", "tr", "uk", "vi"]
rows = []

js = open(presets, encoding="utf-8").read()
for section in ("quote", "paragraph"):
    m = re.search(section + r": \{(.*?)\n    \}", js, re.S)
    for lang, text in re.findall(r'\n        ([a-z]{2}): "((?:[^"\\]|\\.)*)"', m.group(1)):
        text = json.loads('"' + text + '"')
        rows.append((lang, text))
        # Its sentences one by one too, and the whole as two paragraphs.
        for sentence in re.split(r"(?<=[.!?。।؟])\s*", text):
            if sentence.strip():
                rows.append((lang, sentence))
        rows.append((lang, text[: len(text) // 2] + "\n\n" + text[len(text) // 2:]))

EDGE = [
    "Mr. Smith met Dr. Jones. They talked.", "Mrs. Brown and Ms. Green went home. Prof. X stayed!",
    "Sr. and Jr. Inc. Ltd. Co. Corp. St. Ave. Blvd. are here. Next sentence?", "He has a Ph.D. in physics. Wow!",
    "Apples, e.g., red ones. Also i.e., the best. And etc. after. vs. them.", "J. K. Rowling wrote it. A. Done.",
    "The U.S. Army. The U.K. Navy.", "x.Y. z", "End.  Two spaces.   Three!\tTab? New\nline.",
    "''double single'' \"\"\"triple\"\"\" ``back`` “smart” ‘single’ ´acute´", "a -- b – c — d ‑ e ¯ f _ g",
    "a [b] c | d / e # f → g ← h", "Love ♥ star ☆ heart ♡ copy © back\\slash", "Email me @ home @user",
    "Hello , world . Yes ! Why ? So ; then : it 's", "Smile 😀 rocket 🚀 flag 🇮🇳 sun ☀ check ✔ star ✨",
    "ﬁne ﬂower ½ ² ① Ｆｕｌｌ ｗｉｄｔｈ 𝐁𝐨𝐥𝐝 ℌ ㎏ ™ …", "No end", "Ends with quote\"", "Ends with (paren)",
    "Ends with bracket]", "Ends with brace}", "Ends 「括弧」", "Ends 《书名》", "Ends »guillemet«", "Ends ‹single›",
    "", " ", "\n\n", ".", ",", "?!", "a", "😀", "#", "@", "__", " lead and trail　",
    "para one.\n\npara two.", "para one.\n \n\npara two", "para one\r\n\r\npara two", "line\none\nline two",
    "x y z\x1cw\x1dv\x1eu\x1ft\x85s", "Multiple     spaces and thin", "‌ZWNJ‍ZWJ‎",
    "नमस्ते, आप कैसे हैं? मैं ठीक हूँ। धन्यवाद!", "क़िला ख़ुश ग़ज़ल ज़रूर फ़ोन ड़र ढ़", "ऋषि ॐ ॥ १२३ ४५६",
    "안녕하세요. 반갑습니다! 잘 지내요?", "こんにちは。元気ですか？はい、元気です！", "مرحبا، كيف حالك؟ أنا بخير.",
    "Привет, как дела? Всё хорошо.", "Γειά σου κόσμε! Τι κάνεις;", "Xin chào, bạn khỏe không? Tôi khỏe.",
    "1,234.56 and 10:30 and 99% and $5 and 3+4=7 and a*b and x^2 and ~home",
    "https://example.com/a/b?c=1#frag and user@example.com", "Wi-Fi, Bluetooth, NFC.",
    "A sentence that is long enough to push past the limit when it is repeated many times over and over. " * 6,
    "Sentence without any stop marks but very long " * 20,
    "हिंदी का एक बहुत लंबा वाक्य जिसमें पूर्ण विराम नहीं है बल्कि दंड है। " * 10,
    "これは長い日本語の文です。句点で区切られています。" * 15,
]
for i, text in enumerate(EDGE):
    for lang in (LANGS if i % 7 == 0 else [LANGS[i % len(LANGS)], "en", "hi"]):
        rows.append((lang, text))

POOL = (list("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789") * 3 +
        list(" .,!?;:'\"`-_[]|/#@\\()<>{}%$&*+=~^") * 2 + [" "] * 20 + ["\n"] * 4 + ["\t", "\r"] +
        list("–—‑¯´“”‘’→←♥☆♡©…。」』】〉》›»«‹｡！？") + list("   　 \x1c\x85‌‍") +
        list("नमस्तेआपकैसेहैंक़ख़ऋॐ॥।१२३") + list("안녕하세요こんにちは元気مرحباПриветΓειάxinchàoşğüöçİı") +
        ["e.g.,", "i.e.,", "Mr.", "Dr.", "Ph.D.", "U.S.", "J.", "etc.", "😀", "🚀", "🇮", "🇳", "✨", "☀", "𝐁", "ﬁ", "½", "①", "Ｆ"])
rng = random.Random(20261125)
for _ in range(count):
    n = rng.randint(1, 80)
    rows.append((rng.choice(LANGS), "".join(rng.choice(POOL) for _ in range(n))))

with open(out, "w", encoding="utf-8") as fh:
    for lang, text in rows:
        fh.write(json.dumps({"lang": lang, "text": text}, ensure_ascii=True) + "\n")
print(len(rows), "texts")
