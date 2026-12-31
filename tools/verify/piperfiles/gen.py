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

def function(name, args=None):
    pat = re.compile(r'^\s*(?:@JvmStatic\s+)?(?:private\s+)?(?:@JvmStatic\s+)?fun\s+' + re.escape(name) + r'\s*\(')
    starts = [i for i, l in enumerate(lines) if pat.match(l)]
    # TWO FUNCTIONS CAN SHARE A NAME, AND THEN THE SIGNATURE DECIDES WHICH ONE THIS IS (2026-12-24). The
    # downloader patch (99) added `finished(rows: List<Row>?): Row?` beside the file helper
    # `finished(ctx: Context, key: String): Boolean`, and this generator stopped - correctly - rather than lifting
    # one of them. Picking by position would have been the quiet way to be wrong: the helper is the one this harness
    # is about (it is listed beside deleteUnfinished, which asks the same question), so the ARGUMENTS name it, and a
    # future change that moves either one stops here again instead of lifting the wrong body.
    if args is not None:
        starts = [i for i in starts if re.search(r'fun\s+' + re.escape(name) + r'\s*\(\s*' + re.escape(args), lines[i])]
    if len(starts) != 1:
        sys.exit("gen.py: fun %s%s found %d times" % (name, "" if args is None else "(" + args + ")", len(starts)))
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
    # THE IN-FLIGHT REGISTRY WAS RENAMED (2026-12-31): `jobs` (a map of Job) is now `claimed` (a map of Boolean), set
    # where a download is claimed; the progress map is still downloadsFlow. The lift follows the code.
    declaration(r'^\s*private val claimed ='),
    declaration(r'^\s*private val filesLock ='),
]
for name in ['root', 'voicesDir', 'voiceDir', 'modelFile', 'configFile', 'markerFile', 'encoderFile',
             'decoderFile', 'splitInfoFile', 'splitInfo', 'deleteUnfinished']:
    parts.append(function(name))
# THE FILE HELPER, NOT THE DOWNLOADER'S ROW PICKER: see function() above.
parts.append(function('finished', 'ctx: Context, key: String'))
# THE REGISTRATION MOVED OUT OF filesLock (2026-12-31): the line that used to be `synchronized(filesLock) { downloadsFlow.update ... }`
# no longer exists. Registration is now a bare progress entry, written at two sites.
PAT = 'downloadsFlow.update { it + (voice.key to Progress(0, voice.downloadSize)) }'
# TWO SITES WRITE THAT ENTRY: the enqueue path, which registers a download it just started, and the re-adoption path,
# which registers one already running (there the claim is taken on the very next line). registerDownload models the
# first - a download this process started - so the re-adoption pair is excluded by its claim line, not by position.
reg = [i for i, l in enumerate(lines) if PAT in l and 'claimed.putIfAbsent(voice.key, true)' not in lines[i + 1]]
if len(reg) != 1:
    sys.exit("gen.py: the download's registration line found %d times" % len(reg))
parts.append('    fun registerDownload(voice: V) {\n' + lines[reg[0]] + '\n    }')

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
