#!/usr/bin/env python3
"""The corpus: a spread of every code point, then mixed-script text.

One text per line. Every 509th code point is wrapped in Latin letters so the run
boundary it makes is visible, then the mixed sentences that the real cases have.
"""
import sys
out = sys.stdout
for cp in range(0, 0x110000, 509):
    if 0xD800 <= cp <= 0xDFFF or cp in (0x00, 0x0A, 0x0D):
        continue
    ch = chr(cp)
    out.write("a" + ch + "b\n")
    out.write(ch + "\n")
for s in ("Hello world", "नमस्ते दुनिया", "Hello नमस्ते world", "123 hello", "1234",
          "مرحبا hello", "Hello, world! 123", "।।", "क ख ग", "日本語のテキスト and English",
          "한국어 텍스트", "ไทย 123 ภาษา", "Привет мир", "Γειά σου κόσμε", "שלום עולם",
          "a।b", "1।2", "abc😀def", "😀😀", "ﬁ ﬂ", "K K K", "Ω Ω"):
    out.write(s + "\n")
