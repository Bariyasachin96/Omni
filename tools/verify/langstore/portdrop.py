#!/usr/bin/env python3
"""Throws away what the port is given, for the langstore negative (EV_NEG=portdrop).

The service pushes its language sets through the port feed now, so the harness's subject is the
EngineSettings the app calls, not the native setters it used to call. This rewrites the two port
setters in the generated Check.kt so they keep their signatures and lose their bodies - what a port
that receives the sets and forgets them looks like from the service's side - and the harness must
then FAIL. If it still passes, it is not measuring the port at all.

    portdrop.py <generated Check.kt>      exit 0 when both setters were blanked, 1 otherwise
"""
import re
import sys


def main():
    if len(sys.argv) < 2:
        print('usage: portdrop.py <Check.kt>', file=sys.stderr)
        return 2
    path = sys.argv[1]
    text = open(path, encoding='utf-8').read()
    try:
        start = text.index('object EngineSettings {')
    except ValueError:
        print('portdrop: no EngineSettings object in the generated file', file=sys.stderr)
        return 1
    end = text.index('\n}', start)
    block = text[start:end]
    new, count = re.subn(r'(fun set(?:LanguageHints|DetectSets)\([^)]*\))\s*\{[^{}]*\}', r'\1 {}', block, flags=re.S)
    if count != 2:
        print('portdrop: expected two port setters to blank, found ' + str(count), file=sys.stderr)
        return 1
    open(path, 'w', encoding='utf-8').write(text[:start] + new + text[end:])
    print('portdrop: blanked ' + str(count) + ' port setters')
    return 0


if __name__ == '__main__':
    sys.exit(main())
