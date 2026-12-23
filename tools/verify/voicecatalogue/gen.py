#!/usr/bin/env python3
# Lifts the REAL catalogue code of PiperVoices.kt into one object for the JVM:
# the entry parser, the speakable rule, the asset's parser, the locale a voice
# belongs to, and the preview a speaker of it plays.
#   gen.py <PiperVoices.kt> <out.kt>
#
# It is a pattern match, like the other harnesses' lifts: the day the app's code
# moves, this stops compiling rather than testing a copy of something else.
import re
import sys

src = open(sys.argv[1], encoding='utf-8').read()
lines = src.split('\n')


def code_of(line):
    line = re.sub(r'"(?:\\.|[^"\\])*"', '""', line)
    line = re.sub(r"'(?:\\.|[^'\\])'", "''", line)
    return line.split('//')[0]


def why(marker, n):
    """A failure a reader can act on: what was looked for, where, and what to do."""
    return ('gen.py: expected the declaration %r in %s and found it %d time(s).\n'
            '  The app is the source of truth and its rule moved: that name is gone (or is\n'
            '  there twice). Update the list of names this generator lifts, in gen.py, to\n'
            '  match the app -- do not change the app to suit the lift.\n'
            % (marker, sys.argv[1], n))


def block(marker):
    """From the line that starts with `marker` to its matching closing brace."""
    starts = [i for i, l in enumerate(lines) if l.startswith(marker)]
    if len(starts) != 1:
        sys.exit(why(marker, len(starts)))
    out, depth, j = [], 0, starts[0]
    while True:
        out.append(lines[j])
        c = code_of(lines[j])
        depth += c.count('{') - c.count('}')
        if depth == 0 and j > starts[0] and not c.rstrip().endswith(('=', '&&', '||', '+', ',', '(', '.', '{')):
            break
        j += 1
    return '\n'.join(out)


def declaration(marker):
    found = [l for l in lines if l.startswith(marker)]
    if len(found) != 1:
        sys.exit(why(marker, len(found)))
    return found[0]


def function(name):
    return block('    @JvmStatic fun %s(' % name) if any(
        l.startswith('    @JvmStatic fun %s(' % name) for l in lines) else block('    private fun %s(' % name)


parts = [
    declaration('    private const val LEGACY_SOURCE'),
    declaration('    private const val BASE_KEY'),
    declaration('    private const val PREVIEW_KEY'),
    declaration('    private val OTHER_PHONEMIZER_FAMILIES'),
    declaration('    private val SPOKEN_PHONEME_TYPES'),
    declaration('    private const val SPEAKER_MARK'),
    block('    class FileInfo('),
    block('    class Voice('),
]
for name in ['localeOfCode', 'parseCatalog', 'speakable', 'plainName', 'parseEntry', 'previewUrlFor']:
    parts.append(function(name))

body = '\n\n'.join(parts)
body = re.sub(r'(?m)^(\s*)private (const val|val|fun)', r'\1\2', body)
# THE LIFT BRINGS ITS IMPORTS (2026-12-23). The app's Voice.url calls the androidx KTX extension toUri(), and
# an extension is only in scope where it is imported - the generated file is its own compilation unit, so it
# carries the import the app has. ToUri.kt beside this file is the stand-in that import resolves to.
open(sys.argv[2], 'w', encoding='utf-8').write('''import java.util.Locale
import androidx.core.net.toUri
import org.json.JSONObject

object PV {
''' + body + '\n}\n')
