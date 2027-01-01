"""Structural sanity check on every generated Kotlin file.

Cheap checks that run in a second and catch the damage a bad string-splice does
to build.yml long before kotlinc (2 minutes) or CI (4 minutes) would.
"""
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import ktscan

import evpaths
SRC = evpaths.kotlin_dir()
PAIRS = {'{': '}', '(': ')', '[': ']'}
CLOSERS = {v: k for k, v in PAIRS.items()}


def check(name, raw):
    problems = []
    code = ktscan.code_only(raw)

    # 1. an odd number of quotes means a literal was cut in half by an edit
    if raw.count('"') % 2 or raw.count('"""') % 2:
        problems.append('unbalanced quotes')

    # 2. brackets must balance, and must close in the right order
    stack = []
    for line_no, line in enumerate(code.split('\n'), 1):
        for ch in line:
            if ch in PAIRS:
                stack.append((ch, line_no))
            elif ch in CLOSERS:
                if not stack:
                    problems.append('line %d: stray %r' % (line_no, ch))
                elif stack[-1][0] != CLOSERS[ch]:
                    problems.append('line %d: %r closes %r opened on line %d'
                                    % (line_no, ch, stack[-1][0], stack[-1][1]))
                    stack.pop()
                else:
                    stack.pop()
    for ch, line_no in stack:
        problems.append('line %d: %r never closed' % (line_no, ch))

    # 3. the package line must survive every splice
    if not raw.startswith('package com.sachinbaria.easyvoice\n'):
        problems.append('missing or misplaced package declaration')

    # 4. an empty or near-empty file means a block was swallowed
    if len(raw.strip()) < 40:
        problems.append('file is suspiciously short (%d bytes)' % len(raw.strip()))

    # 5. THE SAME ANNOTATION TWICE ON ONE DECLARATION (2027-01-01). A block of code inserted between an annotation and
    # the declaration it belongs to leaves the annotation stacked on the new one, and the declaration it was written
    # for loses it: kotlinc then says "This annotation is not repeatable" at the first and "@Composable invocations can
    # only happen from the context of a @Composable function" on every line of the function that lost it, which is
    # forty errors that all read as one unrelated thing. This cost three pushes on a red tree; the shape is one line
    # of code to see. Comments between the two are skipped, because a KDoc block between an annotation and its
    # declaration is the ordinary way this happens.
    code_lines = code.split('\n')
    at = 0
    while at < len(code_lines):
        line = code_lines[at].strip()
        if not line.startswith('@') or ':' in line.split(' ')[0]:
            at += 1
            continue
        # The next annotation, skipping blanks and comments.
        nxt = at + 1
        while nxt < len(code_lines) and (not code_lines[nxt].strip() or code_lines[nxt].strip().startswith('//')):
            nxt += 1
        if nxt < len(code_lines) and code_lines[nxt].strip() == line:
            problems.append('line %d: %r is applied twice (lines %d and %d)' % (nxt + 1, line, at + 1, nxt + 1))
        at = nxt if nxt > at else at + 1
    return problems


def selftest():
    """The lexer on the shapes that broke it, and the errors it must still catch.

    Exits non-zero on a miss. A parser fix that only makes things green is not a
    fix, so half of these fixtures are files that MUST fail.
    """
    PKG = "package com.sachinbaria.easyvoice\n// a fixture, long enough not to trip the size check\n"
    cases = [
        # THE REGRESSION (2026-12-24): a char literal holding a double quote, on a
        # line that also builds a string. The string pass ran first and took that
        # quote as the start of a string, swallowing the code after it, so a file
        # with balanced braces was reported as having four that never closed.
        (PKG + 'fun f() {\n    line(" a=\\"" + s.replace(\'"\', \' \') + "\\"")\n'
               '    line(" b=\\"" + s.replace(\'"\', \' \') + "\\"")\n}\n', None),
        # a brace inside a string is not a brace
        (PKG + 'fun f() {\n    val s = "}"\n    val t = "{"\n}\n', None),
        # a brace inside a line comment is not a brace
        (PKG + 'fun f() {\n    // } { }\n}\n', None),
        # a brace inside a block comment is not a brace
        (PKG + 'fun f() {\n    /* } } */\n}\n', None),
        # a brace inside a raw string is not a brace
        (PKG + 'fun f() {\n    val s = """} }"""\n}\n', None),
        # AND A GENUINE ONE IS STILL AN ERROR: a function never closed
        (PKG + 'fun f() {\n    if (true) {\n        g()\n}\n', "'{' never closed"),
        # a stray closer
        (PKG + 'fun f() {\n}\n}\n', "stray '}'"),
        # a mismatched pair
        (PKG + 'fun f() {\n    g(]\n}\n', "']' closes '('"),
        # THE ANNOTATION APPLIED TWICE (2027-01-01): a block inserted between an annotation and its declaration, with a
        # KDoc block in between the two - the shape that shipped three red pushes.
        (PKG + '@Composable\n/** doc */\n@Composable\nprivate fun Rows() { }\n', 'is applied twice'),
        # AND ONE APPLIED ONCE IS NOT A FAULT, with a KDoc between it and its declaration.
        (PKG + '@Composable\n/** doc */\nprivate fun Rows() { }\n', None),
    ]
    bad = 0
    for src, want in cases:
        got = check("Fixture.kt", src)
        if want is None:
            if got:
                print("selftest FAIL: %r -> %s, wanted none" % (src, got))
                bad += 1
        elif not any(want in p for p in got):
            print("selftest FAIL: %r -> %s, wanted %r" % (src, got, want))
            bad += 1
    print("ktcheck selftest: %s" % ("ok" if bad == 0 else "%d FAILED" % bad))
    return 1 if bad else 0


def main():
    if "--selftest" in sys.argv:
        return selftest()
    total = 0
    # The app, and then the instrumented tests. The tests are here because they
    # compile only in CI's emulator job: before this, an unbalanced brace in
    # AccessibilityChecksTest.kt was found thirteen minutes after the push, and
    # only after an emulator had booted. This is a structure check, so it needs
    # no classpath and costs nothing.
    dirs = [SRC]
    tests = evpaths.android_test_dir()
    if tests:
        dirs.append(tests)
    for directory in dirs:
        for name in sorted(os.listdir(directory)):
            if not name.endswith('.kt'):
                continue
            raw = open(os.path.join(directory, name), encoding='utf-8').read()
            for p in check(name, raw):
                print('   %-26s %s' % (name, p))
                total += 1
    print('PROBLEMS:', total)
    return 1 if total else 0


if __name__ == '__main__':
    sys.exit(main())
