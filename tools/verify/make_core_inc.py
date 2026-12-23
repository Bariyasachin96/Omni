#!/usr/bin/env python3
"""Slice the native core into something a desktop harness can compile.

app/src/main/cpp/tts_engine_core.cpp is an Android JNI translation unit: it
includes <jni.h> and CLD2, and half of it is Java_… entry points. A
verification harness wants none of that -- it wants the pure functions, compiled
by an ordinary g++, so their output can be diffed against AutoTTS's own Java.

So this takes the file, cuts it at a named function, drops the JNI and detector
plumbing, and appends the few stubs the remainder needs. The result is a .inc the
harness #includes.

WHAT IS DROPPED, and why it is safe for the two proofs that use this:
  * #include <jni.h> and the CLD2 headers -- nothing before the cut point
    calls into either library. The segmenter never detects (buildMixChunks
    segments and merges; detection happens back in Kotlin), and the script
    family is table lookups.
  * JNI_OnLoad and every extern "C" JNIEXPORT function -- entry points only.

WHAT IS ADDED:
  * a jchar typedef, because a couple of UTF-16 helpers use it;
  * currentLanguageHints(), which really lives in the JNI half. The stub also
    invalidates the smart-number keyword cache, because AutoTTS caches its
    keyword set for the life of the process (c3.d0.j is assigned in exactly two
    places and nothing clears it) and the Java harness resets it per case -- the
    two must reset together or they are not comparing the same thing.

Usage:
    make_core_inc.py --until buildMixChunks          --out core.inc
    make_core_inc.py --until scriptLangForCpFiltered --out core2.inc

--until names the LAST function to keep. Everything from the start of the file
through the end of that function is kept.
"""
import argparse
import os
import sys

DEFAULT_SOURCE = 'app/src/main/cpp/tts_engine_core.cpp'

DROP_INCLUDES = (
    '#include <jni.h>',
    '#include "compact_lang_det.h"',
    '#include "encodings.h"',
    '#include "image_warm.h"',      # used only by JNI_OnLoad, which the slice drops
    '#include "compact_lang_det_impl.h"',
)

HINTS_STUB = """
// ---- harness-only stubs; see tools/verify/make_core_inc.py ----------------
static std::string g_testHints;
static std::string currentLanguageHints(){ return g_testHints; }
"""

CACHE_STUB = """static void setLanguageHintsForTest(const std::string& s){
    g_testHints = s;
    // NO FLAG TO CLEAR ANY MORE (J-48, 2026-12-23). AutoTTS caches d0.a()'s keyword
    // set in d0.j for the life of the process and never rebuilds it; the Java
    // harness resets d0.j per case, and this stub used to clear the matching bool.
    // The keyword cache is keyed on the hint string now, so it answers for whatever
    // hints it is given and setting them here is the whole reset -- a flag nobody
    // has to remember, which is the point of the fix.
}
"""


def cut_point(lines, name):
    """Index one past the closing brace of the definition of `name`."""
    start = None
    for index, line in enumerate(lines):
        stripped = line.lstrip()
        if name + '(' not in line:
            continue
        if not (stripped.startswith('static ') or stripped.startswith('inline ')
                or stripped.startswith('std::') or stripped.startswith('auto ')):
            continue
        if line.rstrip().endswith(';'):
            continue          # a forward declaration, not the definition
        start = index
        break
    if start is None:
        raise SystemExit('make_core_inc: no definition of %s found' % name)
    depth = 0
    seen_brace = False
    for index in range(start, len(lines)):
        depth += lines[index].count('{') - lines[index].count('}')
        if '{' in lines[index]:
            seen_brace = True
        if seen_brace and depth <= 0:
            return index + 1
    raise SystemExit('make_core_inc: %s never closes' % name)


def strip(lines, source):
    out = []
    index = 0
    while index < len(lines):
        line = lines[index]
        if line.strip() in DROP_INCLUDES:
            index += 1
            continue
        # The generated Unicode tables (2026-10-06) are pasted in, so a slice
        # stays one self-contained file: from beside the source when that copy
        # has them (an old commit's core with its own tables), else the tree's.
        # THE KEYWORD CACHE'S HEADER IS PASTED IN TOO (J-48, 2026-12-23): the slice
        # calls SmartNumberKeywordCache, and a harness that cannot find the header
        # stops with "'smart_number_keywords.h' file not found" -- which says nothing
        # about the real cause, the same way the JNIEnv helper did. Pasted rather than
        # copied per harness, so a slice stays one self-contained file and every
        # harness that cuts past this point compiles the real cache, not a stand-in.
        if line.startswith('#include "smart_number_keywords.h"'):
            here = os.path.join(os.path.dirname(os.path.abspath(source)), 'smart_number_keywords.h')
            if not os.path.exists(here):
                here = os.path.join(os.path.dirname(os.path.abspath(DEFAULT_SOURCE)), 'smart_number_keywords.h')
            out.extend(open(here, encoding='utf-8').read().split('\n'))
            index += 1
            continue
        if line.startswith('#include "unicode_tables.h"'):
            here = os.path.join(os.path.dirname(os.path.abspath(source)), 'unicode_tables.h')
            if not os.path.exists(here):
                here = os.path.join(os.path.dirname(os.path.abspath(DEFAULT_SOURCE)), 'unicode_tables.h')
            out.extend(l for l in open(here, encoding='utf-8').read().split('\n') if l.strip() != '#pragma once')
            index += 1
            continue
        if line.startswith('JNIEXPORT jint JNI_OnLoad') or line.startswith('extern "C" JNIEXPORT'):
            depth = 0
            seen_brace = False
            while index < len(lines):
                depth += lines[index].count('{') - lines[index].count('}')
                if '{' in lines[index]:
                    seen_brace = True
                index += 1
                if seen_brace and depth <= 0:
                    break
            continue
        # ANY function that takes a JNIEnv* belongs to the JNI half, whatever
        # its linkage, and must go with the rest of it -- <jni.h> is one of the
        # includes dropped above, so JNIEnv has no definition in the slice.
        #
        # The rule above only catches `extern "C" JNIEXPORT` entry points, and
        # that was enough until a `static` JNI HELPER appeared: jstringToStd,
        # which reads a jstring safely and which the entry points share. It sits
        # above the scriptfamily harness's cut point, so the slice kept it and
        # stopped compiling with "'out' was not declared in this scope" -- an
        # error that says nothing about the real cause.
        #
        # A rule rather than a name, so the next JNI helper cannot repeat it.
        # The `(` and the comment tests matter: the WORD JNIEnv also appears in
        # prose above jstringToStd, and consuming from a comment line would eat
        # real code until the braces happened to balance.
        stripped_line = line.lstrip()
        if ('JNIEnv' in line and '(' in line
                and not stripped_line.startswith('//')
                and not stripped_line.startswith('*')):
            if line.rstrip().endswith(';'):        # a forward declaration
                index += 1
                continue
            depth = 0
            seen_brace = False
            while index < len(lines):
                depth += lines[index].count('{') - lines[index].count('}')
                if '{' in lines[index]:
                    seen_brace = True
                index += 1
                if seen_brace and depth <= 0:
                    break
            continue
        out.append(line)
        index += 1
    return out


def main():
    parser = argparse.ArgumentParser(description=__doc__,
                                     formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('--source', default=DEFAULT_SOURCE)
    parser.add_argument('--until', required=True,
                        help='name of the last function to keep')
    parser.add_argument('--out', required=True)
    args = parser.parse_args()

    if not os.path.exists(args.source):
        raise SystemExit('make_core_inc: %s not found -- run from the repository '
                         'root' % args.source)

    lines = open(args.source, encoding='utf-8').read().split('\n')
    kept = strip(lines[:cut_point(lines, args.until)], args.source)
    text = '\n'.join(kept)
    # Only stub what the slice actually needs. A short slice -- the normaliser,
    # say -- contains neither the hint accessor nor the keyword cache.
    stubs = ''
    # Only when the slice does not already DEFINE it: a cut that reaches past the
    # definition (the span walk's slices do) would otherwise get two of them.
    if 'currentLanguageHints' in text and 'static std::string currentLanguageHints(){' not in text:
        stubs += HINTS_STUB
        # THE HINT SETTER GOES WITH THE ACCESSOR IT WRITES, ALWAYS (2026-12-23).
        # It used to be emitted only when the slice contained a second identifier,
        # `smartNumberCacheValid`; J-48 removed that flag, so the stub stopped being
        # emitted at all and tools/verify/segmenter -- the harness that carries the
        # 163,296-case proof -- silently stopped compiling. A slice that reads the
        # hints is one a harness may want to set them on, and the keyed cache needs no
        # separate flag (see CACHE_STUB), so there is nothing left to ask for.
        stubs += CACHE_STUB
    body = 'typedef unsigned short jchar;\n' + text + stubs
    with open(args.out, 'w', encoding='utf-8') as out:
        out.write(body)
    print('%s: %d lines, cut after %s' % (args.out, body.count('\n'), args.until))


if __name__ == '__main__':
    sys.exit(main())
