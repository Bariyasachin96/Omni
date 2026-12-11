#!/usr/bin/env python3
# Lifts the REAL folder code of PiperVoices.kt into one object for the JVM:
# the file helpers, the split check's reader, finished(), deleteUnfinished(),
# the lock, the download registry and the download's registration line.
#   gen.py <PiperVoices.kt> <out.kt>
import re, sys

src = open(sys.argv[1]).read()
lines = src.split('\n')

def code_of(line):
    line = re.sub(r'"(?:\\.|[^"\\])*"', '""', line)
    line = re.sub(r"'(?:\\.|[^'\\])'", "''", line)
    return line.split('//')[0]

def function(name):
    pat = re.compile(r'^\s*(?:@JvmStatic\s+)?(?:private\s+)?(?:@JvmStatic\s+)?fun\s+' + re.escape(name) + r'\s*\(')
    starts = [i for i, l in enumerate(lines) if pat.match(l)]
    if len(starts) != 1:
        sys.exit("gen.py: fun %s found %d times" % (name, len(starts)))
    out, paren, brace, j = [], 0, 0, starts[0]
    while True:
        out.append(lines[j])
        c = code_of(lines[j])
        paren += c.count('(') - c.count(')')
        brace += c.count('{') - c.count('}')
        if paren <= 0 and brace <= 0 and not c.rstrip().endswith(('=', '&&', '||', '+', ',', '(', '.', '{')):
            break
        j += 1
    return '\n'.join(out)

def declaration(regex):
    found = [l for l in lines if re.match(regex, l)]
    if len(found) != 1:
        sys.exit("gen.py: declaration %r found %d times" % (regex, len(found)))
    return found[0]

parts = [
    declaration(r'^\s*class SplitInfo\('),
    declaration(r'^\s*private const val SPLIT_VERSION ='),
    declaration(r'^\s*class Progress\('),
    declaration(r'^\s*private val downloadsFlow ='),
    declaration(r'^\s*private val jobs ='),
    declaration(r'^\s*private val filesLock ='),
]
for name in ['root', 'voicesDir', 'voiceDir', 'modelFile', 'configFile', 'markerFile', 'encoderFile',
             'decoderFile', 'splitInfoFile', 'splitInfo', 'finished', 'deleteUnfinished']:
    parts.append(function(name))
reg = [l for l in lines if 'synchronized(filesLock) { downloadsFlow.update' in l]
if len(reg) != 1:
    sys.exit("gen.py: the download's registration line found %d times" % len(reg))
parts.append('    fun registerDownload(voice: V) {\n' + reg[0] + '\n    }')

body = '\n'.join(parts)
body = re.sub(r'(?m)^(\s*)private (const val|val|fun)', r'\1\2', body)
open(sys.argv[2], 'w').write('''import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject

object PV {
''' + body + '\n}\n')
