#!/usr/bin/env python3
"""The corpus: every code point, then every kind of skipped character, then mixes.

One case per line. Each is a string whose answer is known by construction:
  <cp> 'a' 'b'   the first character if it can carry a script, else 'a'
  <cp> <cp>      all skipped -> -1
"""
import sys

out = sys.stdout
# Every code point, then a letter so a skipped first character shows as 'a'.
for cp in range(0x110000):
    if 0xD800 <= cp <= 0xDFFF:
        continue          # lone surrogates are not text; the core never sees them
    if cp in (0x0A, 0x0D):
        continue          # they end the line this corpus is read by
    out.write(chr(cp) + "ab\n")
# Runs of skipped characters on their own: spaces, tabs, punctuation, digits.
for s in ("   ", "\t\r\n", "...", ",,,", "1234", "12,345", "1.2.3", " 42 ", "०१२", "١٢٣", "๑๒๓", "1234abc", "  a", "!!?"):
    out.write(s + "\n")
