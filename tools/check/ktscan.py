"""Shared lexer helper: strip comments and string literals from Kotlin source.

Every checker needs to look at CODE only -- a brace inside a string or a
capitalised word inside a comment must never be treated as syntax.

ONE PASS, LEFT TO RIGHT (2026-12-24). This used to be five regular expressions
applied in sequence: raw strings, then normal strings, then char literals, then
the two comment forms. That order is wrong, and the app had a line that proved
it: `engine.label.replace('"', ' ')` in EngineSpeakTest.kt is a char literal
holding a double quote, and the string pass ran first, so it took that quote as
the START of a string and swallowed code up to the next quote on the line. The
brace count then lost real code and ktcheck reported seven problems in a file
whose Kotlin is valid. A scanner cannot be ordered wrongly: whichever of the
five it meets first, it consumes it and carries on after it.
"""
import re


def code_only(text):
    out = []
    i = 0
    n = len(text)
    while i < n:
        c = text[i]
        if c == "/" and text.startswith("//", i):
            j = text.find("\n", i)
            if j < 0:
                break
            out.append("\n")          # the line break stays, so line numbers hold
            i = j + 1
            continue
        if c == "/" and text.startswith("/*", i):
            j = text.find("*/", i + 2)
            seg = text[i:] if j < 0 else text[i:j + 2]
            out.append("\n" * seg.count("\n"))
            i = n if j < 0 else j + 2
            continue
        if text.startswith('"""', i):
            j = text.find('"""', i + 3)
            seg = text[i:] if j < 0 else text[i:j + 3]
            out.append('""' + "\n" * seg.count("\n"))
            i = n if j < 0 else j + 3
            continue
        if c == '"':
            j = i + 1
            while j < n:
                if text[j] == "\\":
                    j += 2
                    continue
                if text[j] == '"':
                    j += 1
                    break
                if text[j] == "\n":   # an unterminated literal: stop at the line
                    break
                j += 1
            out.append('""')
            i = j
            continue
        if c == "'":
            j = i + 1
            while j < n:
                if text[j] == "\\":
                    j += 2
                    continue
                if text[j] == "'":
                    j += 1
                    break
                if text[j] == "\n":
                    break
                j += 1
            out.append("' '")
            i = j
            continue
        out.append(c)
        i += 1
    return "".join(out)
