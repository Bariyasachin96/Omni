#!/usr/bin/env python3
"""Record, for every voice in the fp16 manifest, the licence its own model card
states.

    python3 fp16licences.py --manifest fp16-manifest.json [--out fp16-manifest.json]

The model card is the voice's own metadata, published beside the model by the
same catalogue the app reads its entries from (rhasspy's `files` list carries
MODEL_CARD for every voice), so the licence comes from the voice itself and not
from an assumption about the collection it sits in.

Three outcomes, and the difference is kept rather than flattened:
    "stated"     the card names a licence (a URL or a name)
    "see-url"    the card says only "See URL": the dataset's URL is recorded as
                 the pointer and the licence is NOT known
    "not stated" the card has no licence line at all
"""
import argparse
import json
import os
import re
import urllib.request

BASE = 'https://huggingface.co/rhasspy/piper-voices/resolve/main/'
SINGLE_CARDS = {
    'gu_IN-nita-medium': 'https://huggingface.co/IhorShevchuk/piper-voice-gu-nita/resolve/404b11175f9fead73581c9092067933c7e49f4fe/MODEL_CARD',
    'gu_IN-arjun-medium': 'https://huggingface.co/IhorShevchuk/piper-voice-gu-arjun/resolve/9379c78a2fcb11fbfbaa75044058cef2f827c5d3/MODEL_CARD',
    'or_IN-ananya-medium': 'https://huggingface.co/IhorShevchuk/piper-voice-or-ananya/resolve/d401d7620571b72c3ef0c59267ad7ef601577db1/MODEL_CARD',
    'tl_PH-filipino-medium': 'https://huggingface.co/IhorShevchuk/piper-voice-tl-filipino/resolve/f2cfe5d746916654b656a441bee21d5bb6e0886b/MODEL_CARD',
}


def card_url(key, entry):
    if key in SINGLE_CARDS:
        return SINGLE_CARDS[key]
    path = entry.get('catalogPath') or ''
    folder = path.rsplit('/', 1)[0]
    return BASE + folder + '/MODEL_CARD' if folder else None


def read(url):
    req = urllib.request.Request(url, headers={'User-Agent': 'instinct-fp16-catalogue/1'})
    with urllib.request.urlopen(req, timeout=60) as r:
        return r.read().decode('utf-8', 'replace')


def licence_of(text):
    url = None
    m = re.search(r'^\s*[*-]\s*URL:\s*(\S+)', text, re.M | re.I)
    if m:
        url = m.group(1)
    m = re.search(r'^\s*[*-]\s*Licen[cs]e:\s*(.+)$', text, re.M | re.I)
    if not m:
        return {'status': 'not stated', 'value': None, 'datasetUrl': url}
    value = m.group(1).strip()
    if re.fullmatch(r'see url\.?', value, re.I):
        return {'status': 'see-url', 'value': None, 'datasetUrl': url}
    if re.fullmatch(r'none|unknown|n/?a', value, re.I):
        return {'status': 'not stated', 'value': value, 'datasetUrl': url}
    return {'status': 'stated', 'value': value, 'datasetUrl': url}


# THE MACHINE-READABLE FORM (2026-12-23). Whatever is decided about hosting, the
# decision has to be applicable to the list without reading 193 model cards again,
# so every voice carries an id and a status:
#   licenceId      an SPDX-style id where the card states one it can be mapped to
#                  ("CC0-1.0", "CC-BY-4.0", "Apache-2.0", "MIT", ...), else null
#   licenceStatus  "stated", "see-url" (the card points at the dataset and does not
#                  name a licence) or "not-stated"
#   licenceUrl     the URL the card gave, when it gave one
#   nonCommercial  true when the stated licence forbids commercial use
# The mapping is deliberately conservative: a text it cannot place keeps its raw
# value and gets licenceId null rather than a guess.
# URL forms come first: half the cards state the licence as a creativecommons.org link
# rather than a name, and "licenses/by-nc-sa/4.0" is the same licence as "CC BY-NC-SA 4.0".
SPDX = [
    (r'licen[cs]es/by-nc-sa/(\d\.\d)', lambda m: 'CC-BY-NC-SA-' + m.group(1), True),
    (r'licen[cs]es/by-nc/(\d\.\d)', lambda m: 'CC-BY-NC-' + m.group(1), True),
    (r'licen[cs]es/by-sa/(\d\.\d)', lambda m: 'CC-BY-SA-' + m.group(1), False),
    (r'licen[cs]es/by/(\d\.\d)', lambda m: 'CC-BY-' + m.group(1), False),
    (r'\bcc0\b|public domain|\bunlicense\b', 'CC0-1.0', False),
    (r'cc[ -]?by[ -]?nc[ -]?sa', 'CC-BY-NC-SA-4.0', True),
    (r'cc[ -]?by[ -]?nc(?![- ]?sa)', 'CC-BY-NC-4.0', True),
    (r'cc[ -]?by[ -]?sa', 'CC-BY-SA-4.0', False),
    (r'cc[ -]?by\b|attribution', 'CC-BY-4.0', False),
    (r'\bmit\b', 'MIT', False),
    (r'apache', 'Apache-2.0', False),
    (r'agpl', 'AGPL-3.0', False),
    (r'\bgpl[ -]?2', 'GPL-2.0', False),
    (r'rail', 'OpenRAIL-D', True),
]


def identify(lic):
    """Fill licenceId / licenceUrl / nonCommercial on a licence record, in place."""
    status = lic.get('status')
    value = (lic.get('value') or '').strip()
    lic['licenceId'] = None
    lic['nonCommercial'] = None
    url = None
    m = re.search(r'https?://\S+', value)
    if m:
        url = m.group(0).rstrip(').,')
    if lic.get('datasetUrl') and not url:
        url = lic['datasetUrl']
    lic['licenceUrl'] = url
    if status == 'stated':
        low = value.lower()
        if re.match(r'(none|no licen[cs]e)', low):
            lic['status'] = 'not-stated'
            lic['licenceId'] = None
            return lic
        if re.fullmatch(r'see (the )?(dataset url|licen[cs]e file|url)\.?', low):
            lic['status'] = 'see-url'
            return lic
        for pattern, spdx, nc in SPDX:
            m = re.search(pattern, low)
            if m:
                lic['licenceId'] = spdx(m) if callable(spdx) else spdx
                lic['nonCommercial'] = nc
                break
        if lic['licenceId'] is None and ('all rights reserved' in low):
            lic['licenceId'] = 'AllRightsReserved'
        if lic['licenceId'] is None and 'data-baker' in low:
            lic['licenceId'] = 'Vendor-NC'
        if 'non-commercial' in low or 'noncommercial' in low or 'not licensed for commercial' in low:
            lic['nonCommercial'] = True
    return lic


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--manifest', required=True)
    ap.add_argument('--out', default=None)
    args = ap.parse_args()
    manifest = json.load(open(args.manifest))
    counts = {}
    for key in sorted(manifest):
        entry = manifest[key]
        if entry.get('status') != 'converted':
            continue
        url = card_url(key, entry)
        try:
            lic = licence_of(read(url))
        except Exception as ex:
            lic = {'status': 'not stated', 'value': None, 'datasetUrl': None,
                   'error': '%s: %s' % (type(ex).__name__, ex)}
        lic['card'] = url
        entry['license'] = identify(lic)
        counts[lic['status']] = counts.get(lic['status'], 0) + 1
        print('%-30s %-10s %s' % (key, lic['status'], lic.get('value') or lic.get('datasetUrl') or ''), flush=True)
    json.dump(manifest, open(args.out or args.manifest, 'w'), indent=1, sort_keys=True)
    print(counts, file=__import__('sys').stderr)


if __name__ == '__main__':
    main()
