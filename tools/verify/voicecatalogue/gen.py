#!/usr/bin/env python3
# Lifts the REAL catalogue code of PiperVoices.kt into one object for the JVM:
# the entry parser, the speakable rule, the asset's parser, the locale a voice
# belongs to, and the preview a speaker of it plays.
#   gen.py <PiperVoices.kt> <out.kt>
#
# It is a pattern match, like the other harnesses' lifts: the day the app's code
# moves, this stops compiling rather than testing a copy of something else.
import os, re
import sys

src = open(sys.argv[1], encoding='utf-8').read()
# THE CATALOGUE'S OWN KEYS MOVED TO THE APP'S JSON LAYER (2026-12-28). PiperVoices.kt used to declare BASE_KEY and
# PREVIEW_KEY itself; the platform work moved them to PiperJson.kt as EASYVOICE_BASE_KEY and EASYVOICE_PREVIEW_KEY, so
# the lift looks in both files. Read beside the file this generator was pointed at, and optional: a tree that still
# declares them locally needs nothing from it.
_json_path = os.path.join(os.path.dirname(os.path.abspath(sys.argv[1])), 'PiperJson.kt')
try:
    json_lines = open(_json_path, encoding='utf-8').read().split('\n')
except OSError:
    json_lines = []
lines = src.split('\n')

# THE HEBREW VOICE'S FRONTEND MODEL IS PART OF ITS DOWNLOAD (2026-12-26). Voice.downloadSize counts Nakdimon
# (Nakdimon.kt) for a Hebrew voice, because the voice cannot speak without it and the screen must not promise a
# smaller download than it makes. So the lift carries the one constant it reads, taken from the app's own file
# beside PiperVoices.kt rather than restated here: a copy of 21,312,753 in a harness is a number that goes stale
# the day the model is republished, and this one is checked against the file it is downloaded from.
nakdimon_path = os.path.join(os.path.dirname(os.path.abspath(sys.argv[1])), 'Nakdimon.kt')
try:
    nakdimon_src = open(nakdimon_path, encoding='utf-8').read()
except OSError:
    sys.exit('gen.py: Nakdimon.kt is not beside PiperVoices.kt, and Voice.downloadSize counts its SIZE')
NAKDIMON_SIZE = [l for l in nakdimon_src.split('\n') if l.strip().startswith('const val SIZE')]
if len(NAKDIMON_SIZE) != 1:
    sys.exit('gen.py: Nakdimon.kt has %d `const val SIZE` declarations, expected one' % len(NAKDIMON_SIZE))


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


def declaration(*markers):
    """The one line starting with any of `markers`, in this file or in the app's JSON layer."""
    found = [l for l in lines + json_lines if any(l.startswith(m) for m in markers)]
    if len(found) != 1:
        sys.exit(why(' or '.join(markers), len(found)))
    return found[0]


def function(name):
    return block('    @JvmStatic fun %s(' % name) if any(
        l.startswith('    @JvmStatic fun %s(' % name) for l in lines) else block('    private fun %s(' % name)


parts = [
    declaration('    private const val LEGACY_SOURCE'),
    declaration('    private const val BASE_KEY', 'internal const val EASYVOICE_BASE_KEY'),
    declaration('    private const val PREVIEW_KEY', 'internal const val EASYVOICE_PREVIEW_KEY'),
    declaration('    private val OTHER_PHONEMIZER_FAMILIES'),
    declaration('    private val SPOKEN_PHONEME_TYPES'),
    declaration('    private const val SPEAKER_MARK'),
    block('    class FileInfo('),
    block('    class Voice('),
]
for name in ['localeOfCode', 'parseCatalog', 'speakable', 'plainName', 'parseEntry', 'previewUrlFor']:
    parts.append(function(name))

body = '\n\n'.join(parts)
# THE SCHEME RULE'S THREE WAYS TO BE WRONG, ONE AT A TIME (2026-12-24). The app decides what a preview path is by
# asking the string's own scheme, and there are three distinct cases it can get wrong: an https address used as
# it is, an http address treated as a path (not an address), and a bare path joined onto the base. A single fault
# that broke the whole rule would show only that SOMETHING is wrong; each mutation below breaks exactly one case,
# so parse.sh can require that the failing check is the one that names that case. A mutation whose target text is
# not found stops here rather than shipping a file that looks mutated and is not.
SRC_NEG = os.environ.get("EV_SRC_NEG", "")
if SRC_NEG:
    rule = 'if (it.toUri().scheme == "https") it else url(it)'
    if rule not in body:
        sys.exit("EV_SRC_NEG: the preview scheme rule is not the shape this mutation knows -- update it")
    muts = {
        "schemepassthru": 'if (false) it else url(it)',
        "schemehttp": 'if (it.toUri().scheme == "https" || it.toUri().scheme == "http") it else url(it)',
        # a bare path (no scheme at all) taken as an address: it must be joined onto the base and is not
        "schemenull": 'if (it.toUri().scheme == "https" || it.toUri().scheme == null) it else url(it)',
    }
    if SRC_NEG not in muts:
        sys.exit("EV_SRC_NEG: unknown fault " + SRC_NEG)
    body = body.replace(rule, muts[SRC_NEG])
body = re.sub(r'(?m)^(\s*)private (const val|val|fun)', r'\1\2', body)
# THE LIFT BRINGS ITS IMPORTS (2026-12-23). The app's Voice.url calls the androidx KTX extension toUri(), and
# an extension is only in scope where it is imported - the generated file is its own compilation unit, so it
# carries the import the app has. ToUri.kt beside this file is the stand-in that import resolves to.
# THE LIFT BRINGS THE JSON LIBRARY'S IMPORTS TOO (2026-12-28). parseCatalog now decodes through the app's own
# piperJson, whose serializer calls name MapSerializer, JsonElement and the built-in serializers; an import is
# only in scope where it is written, and the generated file is its own compilation unit. Added only when the
# lifted body names them, so a tree that reads its catalogue by hand still generates a file with no kotlinx
# import at all.
_imports = ['import java.util.Locale', 'import androidx.core.net.toUri', 'import org.json.JSONObject']
if 'MapSerializer' in body:
    _imports.append('import kotlinx.serialization.builtins.MapSerializer')
if '.serializer()' in body:
    _imports.append('import kotlinx.serialization.builtins.serializer')
if 'JsonElement' in body:
    _imports.append('import kotlinx.serialization.json.JsonElement')
HEADER = '\n'.join(_imports) + '\n'
open(sys.argv[2], 'w', encoding='utf-8').write(HEADER + '''
object Nakdimon {
''' + NAKDIMON_SIZE[0] + '''
}

object PV {
''' + body + '\n}\n')
