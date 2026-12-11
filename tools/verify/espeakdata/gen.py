#!/usr/bin/env python3
# Lifts the REAL unpack of the eSpeak NG data out of PiperEngine.ensureEspeak:
# from `val base =` to the end of the ZipInputStream(...).use block, with the
# asset opened from a file instead of the APK.
#   gen.py <PiperEngine.kt> <out.kt>
import re, sys
lines = open(sys.argv[1]).read().split('\n')
start = [i for i, l in enumerate(lines) if l.strip().startswith('val base = dir.canonicalPath')]
if len(start) != 1: sys.exit("gen.py: `val base =` found %d times" % len(start))
i = start[0]
depth, out, j, opened = 0, [], i, False
while True:
    l = lines[j]
    out.append(l)
    c = re.sub(r'"(?:\\.|[^"\\])*"', '""', l)
    depth += c.count('{') - c.count('}')
    if '{' in c: opened = True
    if opened and depth == 0 and j > i: break
    j += 1
body = '\n'.join(out)
if body.count('ctx.assets.open("piper/espeak-ng-data.zip.xz")') != 1:
    sys.exit("gen.py: the unpack does not open piper/espeak-ng-data.zip.xz")
body = body.replace('ctx.assets.open("piper/espeak-ng-data.zip.xz")', 'java.io.FileInputStream(asset)')
open(sys.argv[2], 'w').write('''import java.io.File
import java.util.zip.ZipInputStream
import org.tukaani.xz.XZInputStream

fun unpack(asset: File, dir: File) {
''' + body + '\n}\n')
