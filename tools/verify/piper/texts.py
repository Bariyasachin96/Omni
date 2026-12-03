"""The texts both sides read: Piper's own first test sentence of every language
(the app's asset), and what a screen reader sends -- labels, numbers, mixed
scripts, punctuation alone, abbreviations, several sentences, clauses."""
import json, sys
asset, out = sys.argv[1], sys.argv[2]
texts = []
with open(asset, encoding="utf-8") as fh:
    for line in fh:
        if "\t" in line:
            texts.append(line.rstrip("\n").split("\t", 1)[1])
texts += [
    "Settings", "Battery 85 percent", "बैटरी 85 प्रतिशत", "सेटिंग्स", "Wi-Fi चालू है।",
    "नमस्ते, आप कैसे हैं? मैं ठीक हूँ।", "मराठी भाषा: नवीन चॅट", "ज्ञान के साथ अच्छे اخلاق और जिम्मेदारी भी ضروری हैं।",
    "Dr. Sharma said: wait; then go, quickly!", "One. Two! Three? Four", "...", "?!", "-", "  ", "(hello) [world] {x}",
    "Line one\nLine two", "Tab\there", "😀 Hello 👍", "https://example.com/a?b=c", "10:23 am, 3.14, 1,234,567",
    "€5 and ₹100 and $7", "He said \"yes\" and 'no'.", "یہ اردو کا جملہ ہے۔", "مرحبا بالعالم", "Привет, мир!",
    "你好世界。", "こんにちは", "ভালো আছি।", "నమస్కారం", "നമസ്കാരം", "Ça va? Très bien.", "Grüße aus Köln",
    "A" * 3 + " " + "very " * 40 + "long sentence without any stop",
]
with open(out, "w", encoding="utf-8") as fh:
    for t in texts:
        fh.write(json.dumps(t, ensure_ascii=False) + "\n")
print(len(texts), "texts")
