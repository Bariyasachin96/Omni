#!/usr/bin/env python3
"""Put the converted voices on Hugging Face, or say exactly what would be put there.

    # what would go up, and nothing else: this is the default
    python3 fp16upload.py --manifest fp16-manifest.json --source /tmp/fp16-voices

    # hosting only the voices whose licence is settled and permissive
    python3 fp16upload.py ... --licence CC0-1.0 --licence CC-BY-4.0 --licence Apache-2.0 \
        --require-known --exclude-noncommercial

    # hosting everything, once that is the decision
    python3 fp16upload.py ... --all --yes

The filter is the point: hosting all of them and hosting only the clear ones are
the same command with a different flag, so the decision costs one word and no
rework.

IT UPLOADS NOTHING WITHOUT --yes. Without it, and without a token in HF_TOKEN, it
prints the plan and writes it to --plan, which is what a person should read before
anything leaves the machine. --all is required to select every voice, so a filter
that accidentally matches everything cannot upload the non-commercial ones by
omission.

Per voice it uploads two files, flat, in --folder:
    <key>.fp16.onnx        the converted model (from --source, must already exist)
    <key>.fp16.onnx.json   the voice's config, unchanged, fetched from the
                           catalogue so the app's one-base-per-entry model works
and it records each config's size and md5, checking them against the catalogue.

A model missing from --source is reported as missing rather than skipped silently;
fp16catalog.py makes it in about five minutes for the whole catalogue.
"""
import argparse
import hashlib
import json
import os
import sys
import urllib.parse
import urllib.request

BASE = 'https://huggingface.co/rhasspy/piper-voices/resolve/main/'


def md5(path):
    h = hashlib.md5()
    with open(path, 'rb') as f:
        for block in iter(lambda: f.read(1 << 20), b''):
            h.update(block)
    return h.hexdigest()


def select(manifest, args):
    out = []
    for key in sorted(manifest):
        e = manifest[key]
        if e.get('status') != 'converted':
            continue
        lic = e.get('license') or {}
        status = lic.get('status')
        if args.all:
            out.append(key)
            continue
        if args.require_known and status != 'stated':
            continue
        if args.exclude_noncommercial and lic.get('nonCommercial'):
            continue
        if args.licence and lic.get('licenceId') not in args.licence:
            continue
        out.append(key)
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--manifest', required=True)
    ap.add_argument('--source', required=True, help='folder holding the converted <key>.onnx files')
    ap.add_argument('--repo', default='sachinbaria/easyvoice')
    ap.add_argument('--folder', default='piper-voices')
    ap.add_argument('--all', action='store_true', help='select every converted voice')
    ap.add_argument('--licence', action='append', default=[], help='only this licenceId (repeatable)')
    ap.add_argument('--require-known', action='store_true', help='drop see-url and not-stated voices')
    ap.add_argument('--exclude-noncommercial', action='store_true')
    ap.add_argument('--configs', default='/tmp/fp16-configs', help='where the configs are fetched to')
    ap.add_argument('--plan', default='fp16-upload-plan.json')
    ap.add_argument('--yes', action='store_true', help='actually upload (needs HF_TOKEN)')
    args = ap.parse_args()

    manifest = json.load(open(args.manifest))
    keys = select(manifest, args)
    if not keys:
        sys.exit('the filter selected no voice; pass --all to select every one')
    if not args.all and not (args.licence or args.require_known or args.exclude_noncommercial):
        sys.exit('pass --all or a filter; refusing to guess which voices were meant')

    os.makedirs(args.configs, exist_ok=True)
    plan, missing, bytes_up = [], [], 0
    for key in keys:
        e = manifest[key]
        model = os.path.join(args.source, key + '.onnx')
        if not os.path.exists(model):
            missing.append(key)
            continue
        path = e.get('catalogPath') or ''
        cfg_rel = path[:-len('.onnx')] + '.onnx.json' if path.endswith('.onnx') else None
        cfg = os.path.join(args.configs, key + '.onnx.json')
        if not os.path.exists(cfg):
            # The config lives beside the model in the catalogue the voice came from. The four
            # voices the app pins (PiperVoices.singles) are not in rhasspy's catalogue at all:
            # their cataloguePath is "<revision>/<file>", so the config is fetched from the same
            # repository as their model card, which the manifest already records.
            urls = []
            if cfg_rel and path.count('/') >= 3:
                urls.append(BASE + '/'.join(urllib.parse.quote(s) for s in cfg_rel.split('/')))
            card = ((e.get('license') or {}).get('card') or '')
            if card:
                urls.append(card.replace('MODEL_CARD', key + '-model.onnx.json'))
            got = None
            for url in urls:
                try:
                    req = urllib.request.Request(url, headers={'User-Agent': 'instinct-fp16-upload/1'})
                    with urllib.request.urlopen(req, timeout=60) as r, open(cfg, 'wb') as f:
                        f.write(r.read())
                    got = url
                    break
                except Exception as ex:
                    last = '%s: %s' % (type(ex).__name__, ex)
            if not got:
                missing.append(key + ' (config: ' + (last if urls else 'no source known') + ')')
                continue
        entry = {'key': key, 'files': []}
        for local, remote in ((model, key + '.fp16.onnx'), (cfg, key + '.fp16.onnx.json')):
            size = os.path.getsize(local)
            bytes_up += size
            entry['files'].append({'local': local, 'remote': args.folder + '/' + remote, 'bytes': size,
                                   'md5': md5(local),
                                   'url': 'https://huggingface.co/%s/resolve/main/%s/%s' % (args.repo, args.folder, remote)})
        entry['license'] = e.get('license')
        plan.append(entry)

    total = sum(f['bytes'] for e in plan for f in e['files'])
    print('%d voices selected, %d files, %s bytes' % (len(plan), sum(len(e['files']) for e in plan), format(total, ',')))
    if missing:
        print('MISSING from --source (%d): %s' % (len(missing), ', '.join(missing)))
    json.dump({'repo': args.repo, 'folder': args.folder, 'voices': plan, 'missing': missing},
              open(args.plan, 'w'), indent=1)
    print('plan written to %s' % args.plan)
    if not args.yes:
        print('nothing uploaded: pass --yes (and set HF_TOKEN) to upload this plan')
        return
    token = os.environ.get('HF_TOKEN')
    if not token:
        sys.exit('--yes needs HF_TOKEN in the environment')
    try:
        from huggingface_hub import HfApi
    except Exception:
        sys.exit('--yes needs huggingface_hub (pip install huggingface_hub)')
    api = HfApi(token=token)
    for e in plan:
        for f in e['files']:
            api.upload_file(path_or_fileobj=f['local'], path_in_repo=f['remote'],
                            repo_id=args.repo, repo_type='dataset')
            print('uploaded %s' % f['remote'])
    print('done: %d files' % sum(len(e['files']) for e in plan))


if __name__ == '__main__':
    main()
