#!/usr/bin/env python3
"""Throws away what the port is given, for the langstore negative (EV_NEG=portdrop).

The service pushes its language sets through the port feed now, so the harness's subject is the
EngineSettings the app calls, not the native setters it used to call. This rewrites the two port
setters in the generated Check.kt so they keep their signatures and lose their bodies - what a port
that receives the sets and forgets them looks like from the service's side - and the harness must
then FAIL. If it still passes, it is not measuring the port at all.

The bodies are matched by counting braces rather than by a regular expression: the recording body
has a nested block (`if (langs != null) { ... }`), and a `[^{}]*` pattern silently matched nothing on
the first version of this file - which the harness's own "changed nothing" guard caught, and which is
the reason that guard exists.

    portdrop.py <generated Check.kt>      exit 0 when both setters were blanked, 1 otherwise
"""
import sys

SIGNATURES = ('fun setLanguageHints(', 'fun setDetectSets(')


def blank_body(text, start):
    """Replace the body of the function whose signature begins at `start` with `{}`."""
    brace = text.index('{', start)
    depth = 0
    for i in range(brace, len(text)):
        if text[i] == '{':
            depth += 1
        elif text[i] == '}':
            depth -= 1
            if depth == 0:
                return text[:brace] + '{}' + text[i + 1:]
    raise ValueError('unbalanced braces')


def main():
    if len(sys.argv) < 2:
        print('usage: portdrop.py <Check.kt>', file=sys.stderr)
        return 2
    path = sys.argv[1]
    text = open(path, encoding='utf-8').read()
    try:
        block_start = text.index('object EngineSettings {')
    except ValueError:
        print('portdrop: no EngineSettings object in the generated file', file=sys.stderr)
        return 1
    count = 0
    for sig in SIGNATURES:
        try:
            at = text.index(sig, block_start)
        except ValueError:
            continue
        text = blank_body(text, at)
        count += 1
    if count != len(SIGNATURES):
        print('portdrop: expected ' + str(len(SIGNATURES)) + ' port setters to blank, found ' + str(count), file=sys.stderr)
        return 1
    open(path, 'w', encoding='utf-8').write(text)
    print('portdrop: blanked ' + str(count) + ' port setters')
    return 0


if __name__ == '__main__':
    sys.exit(main())
