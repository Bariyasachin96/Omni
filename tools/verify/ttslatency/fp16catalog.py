#!/usr/bin/env python3
"""Convert the voices a catalogue offers to weight-only float16, and record for
each one what a catalogue entry needs to carry both files: byte size and sha256
of the float32 original and of the converted file.

    python3 fp16catalog.py --catalog voices.json --out /workspace/fp16-voices \
        --prefix en_ --prefix hi_ [--budget-seconds 900] [--limit N]

It is the same conversion as fp16voice.py, imported rather than copied, so a
voice this script refuses is refused by exactly the check the harness uses: the
one that stops when it cannot find the weight PiperSplit reads as an initializer.

WHAT IT WRITES, in --out:
    <key>.onnx          the converted model, named as the app names the file it
                        downloads (PiperVoices.modelFile: <key>.onnx)
    manifest.json       one entry per voice: both files' bytes and sha256, the
                        catalogue's own size and md5 for the original, the
                        initializers left in float32, and any refusal with its
                        reason. Rewritten after every voice, so an interrupted
                        run resumes where it stopped and nothing is lost.

WHAT IT DOES NOT DO: it uploads nothing, changes no catalogue and no source, and
the original float32 file is deleted after its sha256 is taken (a second run
downloads it again) so that converting every voice does not need 12 GB of disk.
"""
import argparse
import hashlib
import importlib.util
import json
import os
import sys
import time
import urllib.parse
import urllib.request

BASE = 'https://huggingface.co/rhasspy/piper-voices/resolve/main/'


def load_converter(script):
    spec = importlib.util.spec_from_file_location('fp16voice', script)
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


def sha256(path):
    h = hashlib.sha256()
    with open(path, 'rb') as f:
        for block in iter(lambda: f.read(1 << 20), b''):
            h.update(block)
    return h.hexdigest()


def md5(path):
    h = hashlib.md5()
    with open(path, 'rb') as f:
        for block in iter(lambda: f.read(1 << 20), b''):
            h.update(block)
    return h.hexdigest()


def fetch(url, path):
    req = urllib.request.Request(url, headers={'User-Agent': 'instinct-fp16-catalog/1'})
    with urllib.request.urlopen(req, timeout=120) as r, open(path, 'wb') as f:
        while True:
            block = r.read(1 << 20)
            if not block:
                break
            f.write(block)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--catalog', required=True)
    ap.add_argument('--out', required=True)
    ap.add_argument('--converter', default=os.path.join(os.path.dirname(os.path.abspath(__file__)), 'fp16voice.py'))
    ap.add_argument('--prefix', action='append', default=[], help='only keys starting with this (repeatable)')
    ap.add_argument('--limit', type=int, default=0)
    ap.add_argument('--budget-seconds', type=int, default=0, help='stop cleanly after this long (0: no limit)')
    ap.add_argument('--extra', help='JSON list of voices outside the rhasspy catalogue: key, url, bytes, sha256')
    args = ap.parse_args()

    conv = load_converter(args.converter)
    catalog = json.load(open(args.catalog))

    # One job per voice, whatever catalogue it comes from: the rhasspy list is the
    # bulk of it, and --extra carries the voices the app pins itself (PiperVoices.singles:
    # a repo, a revision and a sha256 in the source) in the same shape.
    jobs = []
    for key in sorted(k for k in catalog if not args.prefix or any(k.startswith(p) for p in args.prefix)):
        voice = catalog[key]
        files = voice.get('files', {})
        model_rel = next((p for p in files if p.endswith('.onnx')), None)
        if not model_rel:
            jobs.append({'key': key, 'status': 'refused', 'reason': 'the catalogue lists no .onnx for this voice'})
            continue
        want = files[model_rel]
        jobs.append({
            'key': key, 'quality': voice.get('quality'), 'speakers': voice.get('num_speakers'),
            'language': (voice.get('language') or {}).get('code'), 'catalogPath': model_rel,
            # The path is quoted segment by segment: one catalogue path carries a non-ASCII
            # name (pt/pt_PT/tugao/medium/...), and urllib refuses a URL it cannot encode as
            # ASCII. The app does the same (PiperVoices.url encodes each segment).
            'url': BASE + '/'.join(urllib.parse.quote(seg) for seg in model_rel.split('/')),
            'bytes': want.get('size_bytes'), 'md5': want.get('md5_digest'), 'sha256': None,
        })
    if args.extra:
        for e in json.load(open(args.extra)):
            jobs.append({
                'key': e['key'], 'quality': e.get('quality'), 'speakers': e.get('speakers', 1),
                'language': e.get('language'), 'catalogPath': e['url'].split('/resolve/')[-1],
                # An extra voice's catalogue publishes its md5 as the rhasspy one does;
                # checking it is what proves the file we converted is the file it names.
                'url': e['url'], 'bytes': e.get('bytes'), 'md5': e.get('md5'), 'sha256': e.get('sha256'),
            })
    if args.limit:
        jobs = jobs[:args.limit]
    keys = [j['key'] for j in jobs]
    os.makedirs(args.out, exist_ok=True)
    manifest_path = os.path.join(args.out, 'manifest.json')
    manifest = json.load(open(manifest_path)) if os.path.exists(manifest_path) else {}

    started = time.time()
    done = refused = skipped = failed = 0
    for i, job in enumerate(jobs, 1):
        key = job['key']
        if args.budget_seconds and time.time() - started > args.budget_seconds:
            print('budget reached after %d of %d voices' % (i - 1, len(jobs)), file=sys.stderr)
            break
        if key in manifest and manifest[key].get('status') in ('converted', 'refused'):
            skipped += 1
            continue
        if job.get('status') == 'refused':
            manifest[key] = job
            refused += 1
            json.dump(manifest, open(manifest_path, 'w'), indent=1, sort_keys=True)
            continue
        src = os.path.join(args.out, key + '.fp32.onnx')
        dst = os.path.join(args.out, key + '.onnx')
        entry = {
            'key': key, 'quality': job.get('quality'), 'speakers': job.get('speakers'),
            'language': job.get('language'), 'catalogPath': job.get('catalogPath'),
            'fp32': {'bytes': job.get('bytes'), 'md5': job.get('md5'), 'sha256': job.get('sha256')},
        }
        try:
            fetch(job['url'], src)
            got = os.path.getsize(src)
            if job.get('bytes') and got != job['bytes']:
                raise IOError('size %d, catalogue says %d' % (got, job['bytes']))
            if job.get('md5') and md5(src) != job['md5']:
                raise IOError('md5 does not match the catalogue')
            if job.get('sha256') and sha256(src) != job['sha256']:
                raise IOError('sha256 does not match the app source')
            entry['fp32']['bytes'] = got
            entry['fp32']['sha256'] = sha256(src)
            conv.convert(src, dst)
            entry['fp16'] = {'file': key + '.onnx', 'bytes': os.path.getsize(dst), 'sha256': sha256(dst)}
            entry['status'] = 'converted'
            done += 1
        except SystemExit as ex:            # fp16voice.py's refusal: it exits with the reason
            entry['status'] = 'refused'
            entry['reason'] = str(ex)
            refused += 1
        except Exception as ex:             # a download that failed is not a refusal
            entry['status'] = 'failed'
            entry['reason'] = '%s: %s' % (type(ex).__name__, ex)
            failed += 1
        finally:
            if os.path.exists(src):
                os.remove(src)
        if entry.get('status') == 'converted':
            print('%-30s %11d -> %11d B  %s' % (key, entry['fp32']['bytes'], entry['fp16']['bytes'],
                                                entry['fp16']['sha256'][:16]), flush=True)
        else:
            print('%-30s %s: %s' % (key, entry['status'], entry.get('reason')), flush=True)
        manifest[key] = entry
        json.dump(manifest, open(manifest_path, 'w'), indent=1, sort_keys=True)

    print('converted %d, refused %d, failed %d, already done %d, of %d selected'
          % (done, refused, failed, skipped, len(jobs)), file=sys.stderr)


if __name__ == '__main__':
    main()
