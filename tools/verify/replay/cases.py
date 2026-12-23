#!/usr/bin/env python3
"""The replay corpus inputs: hints<TAB>text, one per line.

Text chosen to exercise what the naming functions decide: one script per line,
mixed scripts, a run alone, a run inside Latin, numbers, punctuation, the danda,
CJK, Hangul, kana, Thai, Arabic, Hebrew, Greek, Cyrillic, Devanagari, Tamil.
"""
import sys

TEXTS = [
    "Hello world", "hello", "नमस्ते", "नमस्ते दुनिया", "Hello नमस्ते world",
    "مرحبا", "مرحبا hello", "שלום עולם", "Γειά σου κόσμε", "Привет мир",
    "こんにちは", "日本語のテキスト", "한국어 텍스트", "ภาษาไทย", "தமிழ்",
    "1234", "123 hello", "hello 123", "।", "क ख ग", "a।b", "Hello, world!",
    "ﬁ ﬂ", "K K K", "Ω Ω", "😀", "abc😀def", "x", "A", "न",
]
HINTS = ["-", "hi", "ar", "th", "zh,ja", "en,hi", "ru,uk", "he"]
for h in HINTS:
    for t in TEXTS:
        sys.stdout.write(h + "\t" + t + "\n")
