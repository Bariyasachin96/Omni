#!/usr/bin/env python3
# Lifts the REAL setup of the eSpeak NG data (2026-12-16: the tables as they are,
# every dictionary compiled from its sources) out of the app: from PiperEngine.kt
# the PiperNative object (its native declarations; the library loaded from the
# path in the system property ev.piperlib instead of the APK), the
# EspeakDictionary class and unpackEspeak (the asset opened from a file instead
# of the APK), and from PiperVoices.kt hexDigest. A logger that writes nothing
# stands in for EasyVoiceLogger.
#   gen.py <PiperEngine.kt> <PiperVoices.kt> <out.kt>
import re, sys

def block(lines, start_pred, what):
    """The lines of the declaration whose first line matches, to its closing brace."""
    starts = [i for i, l in enumerate(lines) if start_pred(l)]
    if len(starts) != 1: sys.exit("gen.py: %s found %d times" % (what, len(starts)))
    i = starts[0]
    depth, out, j, opened = 0, [], i, False
    while True:
        l = lines[j]
        out.append(l)
        c = re.sub(r'"(?:\\.|[^"\\])*"', '""', l)
        c = re.sub(r"'(?:\\.|[^'\\])'", "''", c)
        depth += c.count('{') - c.count('}')
        if '{' in c: opened = True
        if opened and depth == 0: break
        j += 1
    return '\n'.join(out)

engine = open(sys.argv[1]).read().split('\n')
voices = open(sys.argv[2]).read().split('\n')
native = block(engine, lambda l: l.startswith('object PiperNative {'), 'object PiperNative')
if native.count('System.loadLibrary("easyvoicepiper")') != 1: sys.exit("gen.py: PiperNative does not load easyvoicepiper")
native = native.replace('System.loadLibrary("easyvoicepiper")', 'System.load(System.getProperty("ev.piperlib"))')
dictionary = block(engine, lambda l: l.strip().startswith('private class EspeakDictionary('), 'class EspeakDictionary')
unpack = block(engine, lambda l: l.strip().startswith('private fun unpackEspeak(ctx: Context, dir: File)'), 'fun unpackEspeak')
if unpack.count('ctx.assets.open("piper/espeak-ng-data.zip.xz")') != 1:
    sys.exit("gen.py: unpackEspeak does not open piper/espeak-ng-data.zip.xz")
unpack = unpack.replace('private fun unpackEspeak(ctx: Context, dir: File)', 'fun unpackEspeak(asset: File, dir: File)')
unpack = unpack.replace('ctx.assets.open("piper/espeak-ng-data.zip.xz")', 'java.io.FileInputStream(asset)')
digest = block(voices, lambda l: l.strip().startswith('@JvmStatic fun hexDigest(file: File, digest: MessageDigest): String'), 'fun hexDigest')
open(sys.argv[3], 'w').write('''package com.sachinbaria.easyvoice

import java.io.File
import java.io.IOException
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.zip.ZipInputStream
import okio.ByteString.Companion.toByteString
import okio.blackholeSink
import okio.buffer
import org.tukaani.xz.XZInputStream

object EasyVoiceLogger {
    const val TAG = "EasyVoice"
    inline fun debug(tag: String, message: () -> String) { if (tag.isEmpty()) message() }
}

''' + native + '''

object PiperVoices {
''' + digest + '''
}

''' + dictionary.strip() + '''

''' + unpack.strip() + '\n')
