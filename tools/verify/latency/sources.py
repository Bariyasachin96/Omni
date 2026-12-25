#!/usr/bin/env python3
"""Print the native source list, read from CMakeLists.txt rather than globbed.

    sources.py app/src/main/cpp

CLD2's internal/ carries files the app deliberately does not
build: offline tools that have their own main(), alternate data tables that
redefine the same symbols, debug_empty.cc alongside debug.cc. A glob picks all
of those up and the link dies on duplicate definitions -- which is exactly what
happened the first time this harness was written.

Reading add_library()'s real list instead means the harness compiles what CI
compiles, and cannot drift out of step with it.
"""
import os
import re
import sys


def sources(cpp_dir):
    # Absolute, so that a ${CLD2_DIR} expansion is already absolute and the
    # join below cannot glue the tree onto itself.
    cpp_dir = os.path.abspath(cpp_dir)
    text = open(os.path.join(cpp_dir, 'CMakeLists.txt'), encoding='utf-8').read()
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
    body = text[text.index('add_library('):]
    body = body[:body.index(')')]
    variables = {
        'CMAKE_CURRENT_SOURCE_DIR': cpp_dir,
        'CLD2_DIR': os.path.join(cpp_dir, 'cld2_src', 'internal'),
    }
    out = []
    for token in body.split():
        if token in ('add_library(', 'easyvoice', 'SHARED'):
            continue
        # CMake builds this one with file(GLOB ...) and then filters out tests.
        path = re.sub(r'\$\{(\w+)\}',
                      lambda m: variables.get(m.group(1), m.group(0)), token)
        if not os.path.isabs(path):
            path = os.path.join(cpp_dir, path)
        if path.endswith(('.cc', '.cpp')):
            out.append(path)
    return out


def main():
    if len(sys.argv) != 2:
        print(__doc__.strip())
        return 2
    for path in sources(sys.argv[1]):
        print(path)
    return 0


if __name__ == '__main__':
    sys.exit(main())
