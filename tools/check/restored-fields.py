#!/usr/bin/env python3
"""EVERY FIELD THE SCAN SAVES MUST SURVIVE THE ROUND TRIP (2026-12-24).

ScanMemory.Saved is what a scan writes; EngineFinder.Restored is what a new process reads it back into; applyMemory
puts it on the statics. Three lists that must name the same fields, and nothing checked that they did - the removal
dropped `unread` from Restored's constructor and left a reader behind, which the compiler caught only because that
reader happened to be in the same file. A field dropped from applyMemory instead would compile and silently never
reach the screens.

    tools/check/restored-fields.py     exit 1 and name the field, or exit 0
"""
import re
import sys

SAVED = 'app/src/main/java/com/sachinbaria/easyvoice/ScanMemory.kt'
FINDER = 'app/src/main/java/com/sachinbaria/easyvoice/EngineFinder.kt'


def block(text, header):
    """The text from `header` to the parenthesis or brace that closes it."""
    i = text.index(header)
    j = text.index('(', i)
    depth = 0
    for k in range(j, len(text)):
        if text[k] == '(':
            depth += 1
        elif text[k] == ')':
            depth -= 1
            if depth == 0:
                return text[i:k + 1]
    raise SystemExit(header + ': unbalanced')


def body(text, header):
    """The text from `header` to the brace that closes its body."""
    i = text.index(header)
    j = text.index('{', i)
    depth = 0
    for k in range(j, len(text)):
        if text[k] == '{':
            depth += 1
        elif text[k] == '}':
            depth -= 1
            if depth == 0:
                return text[i:k + 1]
    raise SystemExit(header + ': unbalanced')


def names(sig):
    """The parameter names of a constructor signature: `val x: T = d,` and `var x: T,`."""
    body = sig[sig.index('(') + 1:sig.rindex(')')]
    out = []
    depth = 0
    current = ''
    for ch in body:
        if ch in '(<[{':
            depth += 1
        elif ch in ')>]}':
            depth -= 1
        if ch == ',' and depth == 0:
            out.append(current)
            current = ''
            continue
        current += ch
    if current.strip():
        out.append(current)
    found = []
    for part in out:
        m = re.search(r'\b(?:val|var)\s+([A-Za-z_][A-Za-z0-9_]*)', part)
        if m:
            found.append(m.group(1))
    return found


def main():
    saved = open(SAVED, encoding='utf-8').read()
    finder = open(FINDER, encoding='utf-8').read()

    saved_fields = names(block(saved, 'data class Saved('))
    restored_fields = names(block(finder, 'class Restored('))
    built = block(finder, 'return Restored(')
    applied = body(finder, 'fun applyMemory(')

    bad = []
    for f in saved_fields:
        if f not in restored_fields:
            bad.append(f + ': saved by the scan, missing from EngineFinder.Restored')
        elif not re.search(r'\b' + re.escape(f) + r'\b', built):
            bad.append(f + ': on Restored, but readMemory does not fill it')
        elif not re.search(r'\brestored\.' + re.escape(f) + r'\b', applied):
            bad.append(f + ': carried through, but applyMemory never puts it on a static')

    # THE EMPTY STRING IS NOT "NO ENGINE" (2026-12-24). `bounds` stores the bound engine as `boundTo ?: ""`, so a
    # mark that had no bound engine comes back as an empty string. An empty-string boundTo reaching the row is the
    # kind of thing that compiles, round-trips and is wrong: every field survives and the sentence says the phone
    # bound it to nothing. So the restore must map "" back to null, and this fails if that mapping is removed.
    if 'restored.bounds' in applied and 'ifEmpty { null }' not in applied:
        bad.append('bounds: the restore does not map an empty bound engine back to null')

    if bad:
        for b in bad:
            print('FIELD ' + b)
        print('restored-fields: ' + str(len(bad)) + ' field(s) do not survive the round trip')
        return 1
    print('restored-fields: ' + str(len(saved_fields)) + ' saved field(s) all survive the round trip '
          '(' + ', '.join(saved_fields) + ')')
    return 0


if __name__ == '__main__':
    sys.exit(main())
