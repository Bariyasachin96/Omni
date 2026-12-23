#!/usr/bin/env python3
"""Prove the app's catalogue against the repository it points at.

    tools/verify/voicecatalogue/run.sh

WHAT IT PROVES, for every one of the app's voices (owner, 2026-12-23: "a change
to the download path touches every user's first experience - so the evidence has
to be a check that would catch a wrong entry, not a spot check of two"):

  1. THE ASSET IS THE MANIFEST. app/src/main/assets/piper/voices.json and
     tools/verify/ttslatency/fp16-manifest.json hold the same voices: no voice
     dropped, none invented, and each entry's model size and sha256 are the
     manifest's (the numbers the conversion produced).
  2. THE FILE IS THERE AND IS THAT FILE. For each entry, the model at
     huggingface.co/sachinbaria/easyvoice has that byte size and that sha256 --
     taken from Hugging Face's own record of the file, not from the catalogue --
     and the config, downloaded and hashed here, is the file the entry names.
     A missing file, a replaced file or a wrong hash fails.
  3. NOTHING ELSE IS OFFERED AND NOTHING IS LEFT BEHIND. Every .onnx and
     .onnx.json in the repository belongs to an entry: a voice whose entry went
     missing is as wrong as an entry whose file did.
  4. THE RECORDINGS EXIST. Each voice's preview is fetched (a HEAD: the file is
     there, it is audio), and for a voice of several speakers the last speaker's
     recording is fetched too, because the app builds every speaker's URL from
     the first one's.
  5. THE CHECK ITSELF CAN FAIL. Nine deliberate faults are put into a copy of
     the catalogue -- a wrong size, a wrong hash, a path that is not there, a
     dropped voice, an invented voice, a wrong base, a preview that is not a
     URL, a wrong language, a config hash that does not match the file -- and
     each one must be caught. A check that cannot fail proves nothing.

It needs the network (Hugging Face) and nothing else: no emulator, no device, no
APK, no kotlinc. The asset's own reading by the app's parser is
tools/verify/voicecatalogue/parse.sh beside it.
"""
import copy
import hashlib
import json
import os
import sys
import time
import urllib.error
import urllib.request

# THE HUB'S OWN CLIENT, NOT A HAND-ROLLED ONE (owner, 2026-12-23: "whatever
# library, component, module or dependency is needed, research it properly; if
# one exists, use it"). huggingface_hub lists a repository tree page by page --
# a hand-written request with a limit stops at the limit and says nothing, which
# is exactly how a check like this one goes blind -- and it reads a file through
# the same cache and hashing the uploads used. Only the preview HEADs are plain
# HTTP: they are someone else's CDN and no client of ours owns them.
from huggingface_hub import HfApi, hf_hub_download

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.abspath(os.path.join(HERE, '..', '..', '..'))
ASSET = os.path.join(ROOT, 'app/src/main/assets/piper/voices.json')
MANIFEST = os.path.join(ROOT, 'tools/verify/ttslatency/fp16-manifest.json')

REPO = 'sachinbaria/easyvoice'
FOLDER = 'piper-voices'
BASE = 'https://huggingface.co/%s/resolve/main/%s/' % (REPO, FOLDER)
CACHE = os.path.join(os.environ.get('EV_WORK') or (os.environ.get('TMPDIR') or '/tmp'), 'ev-verify-voicecatalogue-cache')
MODEL = '{key}.fp16.onnx'
CONFIG = '{key}.fp16.onnx.json'

# WHICH VOICES THE APP CAN SPEAK IS THE APP'S ANSWER, NOT THIS FILE'S. PiperVoices
# decides it (OTHER_PHONEMIZER_FAMILIES and SPOKEN_PHONEME_TYPES) and Driver.kt
# asserts the asset against that list; this file used to restate the rule here, and
# the restatement went stale twice in one day -- Lithuanian when eSpeak turned out
# to read it, then the two pinyin Chinese voices when Pinyin.kt arrived. It is gone
# rather than corrected a third time.


def get(url, method='GET', timeout=120):
    req = urllib.request.Request(url, method=method, headers={'User-Agent': 'instinct-easyvoice-catalogue/1'})
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return r.read(), r.headers


def listing():
    """The repository as Hugging Face records it: path -> (bytes, sha256 or None).

    A model is an LFS object and its sha256 is the one the hub stores; a config is
    small enough to be an ordinary git blob, whose id is a sha1, so it is hashed
    from the file itself (config_hash) instead."""
    api = HfApi()
    files = {}
    for item in api.list_repo_tree(REPO, path_in_repo=FOLDER, recursive=True):
        if not hasattr(item, 'size'):
            continue
        lfs = getattr(item, 'lfs', None)
        files[item.path] = (item.size, getattr(lfs, 'sha256', None) if lfs else None)
    return files


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def config_hash(name):
    """A config's sha256, from the file itself, fetched by the hub's client."""
    path = hf_hub_download(REPO, FOLDER + '/' + name, cache_dir=CACHE)
    with open(path, 'rb') as f:
        return sha256(f.read())


def check(asset, manifest, actual):
    """Everything about the catalogue that can be decided from these three.

    `actual` maps a repository path to (bytes, sha256) as the repository itself
    records it; the configs' hashes are computed by the caller. Returns a list of
    what is wrong; empty means it holds."""
    errors = []
    keys = set(asset)
    wanted = set(manifest)
    for key in sorted(wanted - keys):
        errors.append('missing from the catalogue: ' + key)
    for key in sorted(keys - wanted):
        errors.append('in the catalogue but not in the manifest: ' + key)

    for key in sorted(keys & wanted):
        entry = asset[key]
        m = manifest[key]
        where = key + ': '
        if entry.get('key') != key:
            errors.append(where + 'its own key says %r' % entry.get('key'))
        base = entry.get('easyvoice_base')
        if base != BASE:
            errors.append(where + 'base is %r, not our repository' % base)
        preview = entry.get('easyvoice_preview', '')
        if not preview.startswith('https://'):
            errors.append(where + 'preview is not an absolute URL: %r' % preview)
        language = (entry.get('language') or {}).get('code')
        if language != m.get('language'):
            errors.append(where + 'language is %r, the manifest says %r' % (language, m.get('language')))
        if entry.get('quality') != m.get('quality'):
            errors.append(where + 'quality is %r, the manifest says %r' % (entry.get('quality'), m.get('quality')))
        if entry.get('num_speakers') != (m.get('speakers') or 1):
            errors.append(where + 'num_speakers is %r, the manifest says %r'
                          % (entry.get('num_speakers'), m.get('speakers') or 1))

        files = entry.get('files') or {}
        model_name = MODEL.format(key=key)
        config_name = CONFIG.format(key=key)
        model = files.get(model_name)
        config = files.get(config_name)
        if model is None:
            errors.append(where + 'no model file named ' + model_name)
        else:
            if model.get('size_bytes') != m['fp16']['bytes']:
                errors.append(where + 'model size %r, the manifest says %r'
                              % (model.get('size_bytes'), m['fp16']['bytes']))
            if (model.get('sha256_digest') or '').lower() != m['fp16']['sha256']:
                errors.append(where + 'model sha256 is not the manifest\'s')
            if len(model.get('sha256_digest') or '') != 64:
                errors.append(where + 'model hash is not a sha256')
        if config is None:
            errors.append(where + 'no config file named ' + config_name)
        else:
            if not (config.get('size_bytes') or 0) > 0:
                errors.append(where + 'config size %r' % config.get('size_bytes'))
            if len(config.get('sha256_digest') or '') != 64:
                errors.append(where + 'config hash is not a sha256')

        for name, info in ((model_name, model), (config_name, config)):
            if info is None:
                continue
            path = FOLDER + '/' + name
            if path not in actual:
                errors.append(where + path + ' is not in the repository')
                continue
            size, digest = actual[path]
            if size != info.get('size_bytes'):
                errors.append(where + path + ' is %r bytes, the entry says %r'
                              % (size, info.get('size_bytes')))
            if digest is not None and digest.lower() != (info.get('sha256_digest') or '').lower():
                errors.append(where + path + ' hashes differently in the repository')

    referenced = set()
    for key, entry in asset.items():
        for name in (entry.get('files') or {}):
            referenced.add(FOLDER + '/' + name)
    for path in sorted(actual):
        if path.endswith(('.onnx', '.onnx.json')) and path not in referenced:
            errors.append('in the repository and in no entry: ' + path)
    return errors


def check_previews(asset):
    """Each voice's recording, and the last speaker's of a voice of several."""
    errors = []
    checked = 0
    for key, entry in sorted(asset.items()):
        url = entry.get('easyvoice_preview') or ''
        speakers = entry.get('num_speakers') or 1
        urls = [url]
        if speakers > 1 and 'speaker_0.mp3' in url:
            urls.append(url.replace('speaker_0.mp3', 'speaker_%d.mp3' % (speakers - 1)))
        for u in urls:
            checked += 1
            headers = None
            # A CDN answers 429 when it is asked for too many files in a row, and
            # that is the CDN talking, not a missing recording: wait and ask again
            # before calling a file that is there a failure.
            for attempt in range(4):
                try:
                    _, headers = get(u, method='HEAD')
                    break
                except urllib.error.HTTPError as ex:
                    if ex.code == 429 and attempt < 3:
                        time.sleep(2 * (attempt + 1))
                        continue
                    errors.append('%s: %s answers %s' % (key, u, ex.code))
                    break
            if headers is None:
                continue
            kind = headers.get('Content-Type', '')
            if not kind.startswith('audio/'):
                errors.append('%s: %s is %r, not audio' % (key, u, kind))
    print('  recordings: %d fetched' % checked)
    return errors


def main():
    asset = json.load(open(ASSET, encoding='utf-8'))
    manifest = json.load(open(MANIFEST, encoding='utf-8'))
    print('catalogue: %d voices; manifest: %d' % (len(asset), len(manifest)))

    files = listing()
    actual = {}
    for path, (size, digest) in files.items():
        actual[path] = (size, digest)
    configs = [p for p in actual if p.endswith('.onnx.json')]
    print('  repository: %d files, %d configs to hash' % (len(files), len(configs)))
    for path in configs:
        actual[path] = (actual[path][0], config_hash(path.split('/')[-1]))

    errors = check(asset, manifest, actual)
    errors += check_previews(asset)
    if errors:
        print('FAIL')
        for e in errors[:40]:
            print('  ' + e)
        if len(errors) > 40:
            print('  ... and %d more' % (len(errors) - 40))
        return 1
    print('PASS: every entry names a file that is there, with the size and hash it says')

    # THE CHECK ITSELF. Each fault is put into a copy of the catalogue and must be
    # caught; a fault that slips through means the check above proves nothing.
    faults = {
        'wrong size': lambda a: a[first(a)]['files'][MODEL.format(key=first(a))].__setitem__('size_bytes', 1),
        'wrong hash': lambda a: a[first(a)]['files'][MODEL.format(key=first(a))].__setitem__(
            'sha256_digest', 'f' * 64),
        'path that is not there': lambda a: a[first(a)]['files'].__setitem__(
            'not-a-voice.fp16.onnx', a[first(a)]['files'].pop(MODEL.format(key=first(a)))),
        'dropped voice': lambda a: a.pop(first(a)),
        'invented voice': lambda a: a.__setitem__('xx_XX-nobody-medium', a[first(a)]),
        'wrong base': lambda a: a[first(a)].__setitem__('easyvoice_base', 'https://example.invalid/'),
        'preview that is not a URL': lambda a: a[first(a)].__setitem__('easyvoice_preview', 'samples/x.mp3'),
        'wrong language': lambda a: a[first(a)]['language'].__setitem__('code', 'zz_ZZ'),
        'config hash that is not the file': lambda a: a[first(a)]['files'][CONFIG.format(key=first(a))].__setitem__(
            'sha256_digest', 'e' * 64),
    }
    blind = []
    for name, fault in faults.items():
        copy_asset = copy.deepcopy(asset)
        fault(copy_asset)
        if not check(copy_asset, manifest, actual):
            blind.append(name)
    if blind:
        print('FAIL: the check did not catch: ' + ', '.join(blind))
        return 1
    print('PASS: %d deliberate faults, all caught' % len(faults))
    return 0


def first(asset):
    return sorted(asset)[0]


if __name__ == '__main__':
    sys.exit(main())
