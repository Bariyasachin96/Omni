#!/usr/bin/env python3
# THE COMMENT-MOVE GATE. Proves a comment-only edit changed no executable line.
#
#   python3 tools/check/strip.py <file at HEAD> <file after the edit>
#
# Both files are stripped of every comment outside a string literal -- line
# comments, block comments, Kotlin raw strings and char literals are all
# modelled -- then blank lines and trailing spaces are dropped, and the two
# results must be identical. An empty answer means the edit removed prose and
# nothing else.
#
# It cannot see a compile break a comment was load-bearing for (an annotation
# inside a comment, say), so a batch that passes this still needs the App
# compiles workflow on its branch.


import sys


def strip(src):
    out = []
    i = 0
    n = len(src)
    state = 'code'   # code | line | block | str | raw | char
    while i < n:
        c = src[i]
        nxt = src[i + 1] if i + 1 < n else ''
        if state == 'code':
            if c == '/' and nxt == '/':
                state = 'line'
                i += 2
                continue
            if c == '/' and nxt == '*':
                state = 'block'
                i += 2
                continue
            if c == '"' and src[i:i + 3] == '"""':
                state = 'raw'
                out.append('"""')
                i += 3
                continue
            if c == '"':
                state = 'str'
                out.append(c)
                i += 1
                continue
            if c == "'":
                state = 'char'
                out.append(c)
                i += 1
                continue
            out.append(c)
            i += 1
        elif state == 'line':
            if c == '\n':
                state = 'code'
                out.append('\n')
            i += 1
        elif state == 'block':
            if c == '*' and nxt == '/':
                state = 'code'
                i += 2
                continue
            if c == '\n':
                out.append('\n')
            i += 1
        elif state == 'str':
            out.append(c)
            if c == '\\':
                if i + 1 < n:
                    out.append(src[i + 1])
                i += 2
                continue
            if c == '"':
                state = 'code'
            i += 1
        elif state == 'raw':
            if src[i:i + 3] == '"""':
                state = 'code'
                out.append('"""')
                i += 3
                continue
            out.append(c)
            i += 1
        elif state == 'char':
            out.append(c)
            if c == '\\':
                if i + 1 < n:
                    out.append(src[i + 1])
                i += 2
                continue
            if c == "'":
                state = 'code'
            i += 1
    return ''.join(out)


def norm(text):
    """Drop blank lines and trailing whitespace, so a comment removal alone is invisible."""
    return '\n'.join(l.rstrip() for l in text.split('\n') if l.strip())


if __name__ == '__main__':
    a = open(sys.argv[1], encoding='utf-8').read()
    b = open(sys.argv[2], encoding='utf-8').read()
    sa, sb = norm(strip(a)), norm(strip(b))
    if sa == sb:
        print("STRIPPED IDENTICAL (%d lines of code)" % len(sa.split('\n')))
    else:
        import difflib
        d = list(difflib.unified_diff(sa.split('\n'), sb.split('\n'), 'before', 'after', lineterm='', n=2))
        print("STRIPPED DIFFERS")
        print('\n'.join(d[:80]))
        sys.exit(1)
