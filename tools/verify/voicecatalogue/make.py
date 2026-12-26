#!/usr/bin/env python3
"""Build the app's own voice catalogue from the float16 manifest.

    python3 tools/verify/voicecatalogue/make.py            # writes the asset
    python3 tools/verify/voicecatalogue/make.py --check    # fails if it differs

The app used to read its catalogue from the network at run time: rhasspy's
voices.json, a third party's second catalogue, and four voices pinned in the
source. Since 2026-12-23 it ships ONE catalogue, in the APK, and every entry in
it points at a float16 file of ours on huggingface.co/sachinbaria/easyvoice
(owner, 2026-12-23: "the catalogue should not keep the old one, why would we; we
keep ours"). This script is where that catalogue comes from.

WHAT IT READS

  * tools/verify/ttslatency/fp16-manifest.json -- the authority for what we
    host: per voice, the float16 file's byte size and sha256. Every voice in it
    must appear in the catalogue; the script fails rather than drop one.
  * rhasspy's voices.json -- only for what a voice IS: its name, its language's
    names, its quality, how many speakers it has and their names. None of its
    file paths or hashes survive: those are the manifest's now.
  * the four voices rhasspy does not publish (SINGLES below), whose names were
    pinned in the app's source until this catalogue replaced them.
  * our own config files on Hugging Face (4-5 KB each): the catalogue carries
    the sha256 of the file it will download, not one copied from a catalogue
    that published a different copy of it.

WHAT IT WRITES

  app/src/main/assets/piper/voices.json -- one entry per voice, in the shape the
  app already reads (PiperVoices.parseEntry), with two keys of our own:

      "easyvoice_base"     where the voice's files are (our repository)
      "easyvoice_preview"  the recording its publisher publishes, absolute

  The entry's "files" are the two files a download fetches, under the names they
  have in our repository (<key>.fp16.onnx and <key>.fp16.onnx.json), each with
  the byte size and sha256 the app checks them by.

WHAT IT DOES NOT DO: it uploads nothing and changes no source. The catalogue it
writes is checked against the repository itself by check.py beside it, which is
what proves an entry points at a file that is there and hashes as it says.
"""
import argparse
import hashlib
import json
import os
import sys
import urllib.parse

# The hub's own client for the hub's own files (owner, 2026-12-23: use the
# library that exists rather than hand-rolling it): the same cache and hashing
# the upload used, and no URL assembly of our own.
from huggingface_hub import hf_hub_download

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.abspath(os.path.join(HERE, '..', '..', '..'))

# Our voices: one folder, one model and one config per voice, flat, named after
# the voice's key (tools/verify/ttslatency/fp16-voices-hosting.md).
BASE = 'https://huggingface.co/sachinbaria/easyvoice/resolve/main/piper-voices/'
# Where rhasspy publishes each voice's recording. The recordings were not
# converted and are not ours: a preview is the publisher's own sample of the
# voice, and the catalogue keeps pointing at it (see the note this script prints).
PREVIEW_SOURCE = 'https://huggingface.co/rhasspy/piper-voices/resolve/main/'
RHASSPY_CATALOG = PREVIEW_SOURCE + 'voices.json'
# The second catalogue: the voices rhasspy does not publish, which the same
# repository publishes already in float16 (2026-12-23, 34 of them). Its metadata
# is the authority for their names and language, exactly as rhasspy's is for the
# rest; its recording is one file per voice, beside the model.
COLLECTION = 'IhorShevchuk/piper1-voices-fp16-quantized'
COLLECTION_BASE = 'https://huggingface.co/' + COLLECTION + '/resolve/main/'
MODEL = '{key}.fp16.onnx'
CONFIG = '{key}.fp16.onnx.json'
BASE_KEY = 'easyvoice_base'
PREVIEW_KEY = 'easyvoice_preview'

# The four voices rhasspy does not publish: Piper's first voices for Gujarati,
# Odia and Filipino, each in its own repository (IhorShevchuk/piper-voice-*).
# Their names are the ones the app carried in its source until this catalogue
# replaced it; their recording is the one their repository publishes.
SINGLES = {
    'gu_IN-nita-medium': dict(name='nita', code='gu_IN', native='ગુજરાતી', english='Gujarati', country='India',
                              sample='samples/sample.mp3',
                              repo='https://huggingface.co/IhorShevchuk/piper-voice-gu-nita/resolve/404b11175f9fead73581c9092067933c7e49f4fe/'),
    'gu_IN-arjun-medium': dict(name='arjun', code='gu_IN', native='ગુજરાતી', english='Gujarati', country='India',
                               sample='samples/sample.mp3',
                               repo='https://huggingface.co/IhorShevchuk/piper-voice-gu-arjun/resolve/9379c78a2fcb11fbfbaa75044058cef2f827c5d3/'),
    'or_IN-ananya-medium': dict(name='ananya', code='or_IN', native='ଓଡ଼ିଆ', english='Odia', country='India',
                                sample='samples/sample.mp3',
                                repo='https://huggingface.co/IhorShevchuk/piper-voice-or-ananya/resolve/d401d7620571b72c3ef0c59267ad7ef601577db1/'),
    'tl_PH-filipino-medium': dict(name='filipino', code='tl_PH', native='Filipino', english='Filipino', country='Philippines',
                                  sample='samples/sample.wav',
                                  repo='https://huggingface.co/IhorShevchuk/piper-voice-tl-filipino/resolve/f2cfe5d746916654b656a441bee21d5bb6e0886b/'),
}


REPO = 'sachinbaria/easyvoice'
CACHE = os.path.join(os.environ.get('TMPDIR') or '/tmp', 'ev-voicecatalogue-cache')


def hub_file(repo, name):
    return hf_hub_download(repo, name, cache_dir=CACHE)


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def quoted(path):
    """A path as a URL: each segment percent-encoded (one voice's folder is "tugão")."""
    return '/'.join(urllib.parse.quote(seg) for seg in path.split('/'))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--manifest', default=os.path.join(ROOT, 'tools/verify/ttslatency/fp16-manifest.json'))
    ap.add_argument('--catalog', default=RHASSPY_CATALOG, help='rhasspy voices.json (path or URL)')
    ap.add_argument('--out', default=os.path.join(ROOT, 'app/src/main/assets/piper/voices.json'))
    ap.add_argument('--check', action='store_true', help='write nothing; fail if the asset differs')
    args = ap.parse_args()

    manifest = json.load(open(args.manifest, encoding='utf-8'))
    catalog = json.load(open(hub_file('rhasspy/piper-voices', 'voices.json') if args.catalog == RHASSPY_CATALOG
                             else args.catalog, encoding='utf-8'))
    collection = json.load(open(hub_file(COLLECTION, 'voices.json'), encoding='utf-8'))

    out = {}
    missing = []
    config_bytes = 0
    for key in sorted(manifest):
        m = manifest[key]
        if key in catalog or key in collection:
            src = catalog.get(key) or collection[key]
            language = src['language']
            entry = {
                'key': key,
                'name': src.get('name', ''),
                'language': {
                    'code': language['code'],
                    'family': language.get('family', ''),
                    'region': language.get('region', ''),
                    'name_native': language.get('name_native', ''),
                    'name_english': language.get('name_english', ''),
                    'country_english': language.get('country_english', ''),
                },
                'quality': src.get('quality', ''),
                'num_speakers': src.get('num_speakers', 1),
                'speaker_id_map': src.get('speaker_id_map') or {},
            }
            # The recording is OURS now too (2026-12-23): every speaker's sample
            # was copied into our repository beside its voice, so the catalogue
            # points there and nowhere else. A voice of several speakers keeps one
            # file per speaker (speaker_0.mp3 is the first; PiperVoices.previewUrlFor
            # makes the others from its name); a voice whose publisher has only one
            # recording keeps that one, and every speaker plays it, as before.
            recording = ('speaker_0.mp3' if key in catalog
                         else SINGLES[key]['sample'].rsplit('/', 1)[1] if key in SINGLES else 'sample.mp3')
            preview = BASE + quoted('samples/' + key + '/' + recording)
        else:
            s = SINGLES.get(key)
            if s is None:
                missing.append(key)
                continue
            entry = {
                'key': key,
                'name': s['name'],
                'language': {
                    'code': s['code'],
                    'family': s['code'].split('_')[0],
                    'region': s['code'].split('_')[1],
                    'name_native': s['native'],
                    'name_english': s['english'],
                    'country_english': s['country'],
                },
                'quality': m.get('quality') or 'medium',
                'num_speakers': 1,
                'speaker_id_map': {},
            }
            preview = BASE + quoted('samples/' + key + '/' + s['sample'].rsplit('/', 1)[1])

        # The config: ours, byte for byte, so its hash is taken from the file the
        # app will download rather than copied from a catalogue that published a
        # different copy.
        with open(hub_file(REPO, 'piper-voices/' + CONFIG.format(key=key)), 'rb') as f:
            config = f.read()
        config_bytes += len(config)
        entry['files'] = {
            MODEL.format(key=key): {'size_bytes': m['fp16']['bytes'], 'sha256_digest': m['fp16']['sha256']},
            CONFIG.format(key=key): {'size_bytes': len(config), 'sha256_digest': sha256(config)},
        }
        entry[BASE_KEY] = BASE
        entry[PREVIEW_KEY] = preview
        out[key] = entry

    if missing:
        sys.exit('these voices are in the manifest and this script has no metadata for them: ' + ', '.join(missing))

    text = json.dumps(out, indent=1, sort_keys=True, ensure_ascii=False) + '\n'
    # THE COUNT THIS PRINTS IS THE ENTRY COUNT, AND NOTHING ELSE (2026-12-26). This used to recompute an
    # "offered" figure from a hardcoded exclusion list - families he/ja/lt/th and two zh voices - written on
    # 23 Dec and never touched again, so it went on saying "220 offered" after Lithuanian (5293712c) and the
    # pinyin voices (5b9d7ae8) landed and the app offered 224. A number computed from a second copy of the
    # rule is a number that will be wrong the day the rule moves, and this one was read as fact by the next
    # person to run the generator. What the app offers is measured where the app decides it:
    # tools/verify/voicecatalogue/parse.sh lifts parseEntry/parseCatalog/speakable out of PiperVoices.kt and
    # prints "228 entries parsed, 224 offered", and docs/INVARIANTS.md records 224.
    print('%d voices in the catalogue' % len(out))
    print('%d bytes of configs fetched; catalogue %d bytes' % (config_bytes, len(text.encode('utf-8'))))

    if args.check:
        current = open(args.out, encoding='utf-8').read() if os.path.exists(args.out) else ''
        if current != text:
            sys.exit('%s is not what this script writes: regenerate it' % os.path.relpath(args.out, ROOT))
        print('the asset is exactly what this script writes')
        return

    os.makedirs(os.path.dirname(args.out), exist_ok=True)
    tmp = args.out + '.part'
    with open(tmp, 'w', encoding='utf-8') as f:
        f.write(text)
    os.replace(tmp, args.out)
    print('wrote ' + os.path.relpath(args.out, ROOT))


if __name__ == '__main__':
    main()
