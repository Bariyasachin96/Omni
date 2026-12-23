#!/usr/bin/env python3
"""Break the catalogue one way, so the parse harness can prove it notices.

    break.py <voices.json> <out.json> drop|hash|base|preview

Each of these is a catalogue the app would read wrongly, and each must make
tools/verify/voicecatalogue/parse.sh fail: a voice missing from the list, a
model the download would check against the wrong hash, files resolved against a
repository that is not ours, and a preview that is not an address at all.
"""
import json
import sys

src, out, how = sys.argv[1:4]
asset = json.load(open(src, encoding='utf-8'))
key = sorted(asset)[0]
entry = asset[key]

if how == 'drop':
    del asset[key]
elif how == 'hash':
    name = key + '.fp16.onnx'
    entry['files'][name]['sha256_digest'] = 'f' * 64
elif how == 'base':
    entry['easyvoice_base'] = 'https://example.invalid/piper-voices/'
elif how == 'preview':
    entry['easyvoice_preview'] = 'samples/speaker_0.mp3'
else:
    sys.exit('unknown fault: ' + how)

json.dump(asset, open(out, 'w', encoding='utf-8'), indent=1, sort_keys=True)
