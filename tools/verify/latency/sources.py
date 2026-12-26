#!/usr/bin/env python3
"""Print the native source list, read from CMakeLists.txt rather than globbed.

    sources.py app/src/main/cpp              every source the app's library builds
    sources.py app/src/main/cpp --no-core    the same list without our own core

CLD2's internal/ carries files the app deliberately does not
build: offline tools that have their own main(), alternate data tables that
redefine the same symbols, debug_empty.cc alongside debug.cc. A glob picks all
of those up and the link dies on duplicate definitions -- which is exactly what
happened the first time this harness was written.

Reading add_library()'s real list instead means the harness compiles what CI
compiles, and cannot drift out of step with it.

--no-core EXISTS BECAUSE THE CORE IS GOING (2026-12-26). tts_engine_core.cpp is
our own hand-written core, and it becomes Kotlin: the harnesses that must not
build it said so with `grep -v tts_engine_core` over this list, which excludes a
file by NAME from a list the caller otherwise does not understand -- and would go
on printing a green list on the day the core is renamed, or on the day the list
grows a second entry for it. Naming it here means one place knows what "our core"
is, and tools/verify/latency -- which measures the Kotlin port AGAINST that core
and must never link it -- cannot compile it by accident. The default output is
unchanged for every other caller.
"""
import os
import re
import sys

# Our own hand-written core: the file this repository is replacing with Kotlin.
CORE = 'tts_engine_core.cpp'


def sources(cpp_dir, no_core=False):
    # Absolute, so that a ${CLD2_DIR} expansion is already absolute and the
    # join below cannot glue the tree onto itself.
    cpp_dir = os.path.abspath(cpp_dir)
    cmake = os.path.join(cpp_dir, 'CMakeLists.txt')
    if not os.path.exists(cmake):
        raise SystemExit('sources.py: no %s -- the source list is read from it, so there is '
                         'nothing to list' % cmake)
    text = open(cmake, encoding='utf-8').read()
    # CMake comments are dropped FIRST, and that is not tidiness (2026-12-25).
    # The list below is read by taking the text from add_library( to the first
    # ')' - and a comment inside the list that contains a ')' ends it early. It
    # happened: the bridge's entry in the list carries a note quoting the owner
    # with "(owner," in it, and this function then returned ONE source,
    # tts_engine_core.cpp, so the registernatives harness linked a library with
    # no CLD2 in it and died on "undefined symbol: CLD2::LanguageCode". A parser
    # that a comment can truncate is a parser that reports the tree is smaller
    # than it is, which is the one thing a source list must never do.
    text = re.sub(r'(?m)#.*$', '', text)
    if 'add_library(easyvoice' not in text:
        raise SystemExit('sources.py: %s has no add_library(easyvoice ...) -- the list this '
                         'prints has moved, and a harness reading it must be pointed at the new one'
                         % cmake)
    body = text[text.index('add_library(easyvoice'):]
    if ')' not in body:
        raise SystemExit('sources.py: add_library(easyvoice in %s never closes' % cmake)
    body = body[:body.index(')')]
    variables = {
        'CMAKE_CURRENT_SOURCE_DIR': cpp_dir,
        'CLD2_DIR': os.path.join(cpp_dir, 'cld2_src', 'internal'),
    }
    out = []
    for token in body.split():
        if token in ('add_library(', 'add_library(easyvoice', 'easyvoice', 'SHARED'):
            continue
        # CMake builds this one with file(GLOB ...) and then filters out tests.
        path = re.sub(r'\$\{(\w+)\}',
                      lambda m: variables.get(m.group(1), m.group(0)), token)
        if not os.path.isabs(path):
            path = os.path.join(cpp_dir, path)
        if path.endswith(('.cc', '.cpp')):
            if no_core and os.path.basename(path) == CORE:
                continue
            out.append(path)
    return out


def main():
    args = [a for a in sys.argv[1:] if not a.startswith('--')]
    flags = [a for a in sys.argv[1:] if a.startswith('--')]
    unknown = [f for f in flags if f != '--no-core']
    if len(args) != 1 or unknown:
        print(__doc__.strip())
        return 2
    for path in sources(args[0], no_core='--no-core' in flags):
        print(path)
    return 0


if __name__ == '__main__':
    sys.exit(main())
