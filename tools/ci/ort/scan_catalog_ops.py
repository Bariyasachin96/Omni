#!/usr/bin/env python3
# Rebuild tools/ci/ort/catalog-ops.txt: the operators of every Piper voice model the
# app can download, read node by node from each published file WITHOUT downloading
# its weights.
#
#   python3 -I tools/ci/ort/scan_catalog_ops.py > tools/ci/ort/catalog-ops.txt
#
# Why it is safe to read only the start of a file: a ModelProto is serialized by
# protobuf's C++ code in field-number order, so its graph (field 7) comes before
# opset_import (field 8), and inside the graph every node (GraphProto field 1) comes
# before the initializers (field 5) that hold the weights. Subgraphs (the If nodes'
# then/else branches) are attributes of their node, so they are read with it.
# Checked against the onnx library on a whole downloaded model: the same 50
# operators and the same opset (2026-12-10).
#
# The catalogs are the app's own (PiperVoices.kt): rhasspy/piper-voices' voices.json,
# IhorShevchuk/piper1-voices-fp16-quantized's voices.json (every .onnx file of both,
# a superset of what the app offers), and the pinned single voices, read out of
# PiperVoices.kt so the list cannot drift from the app.
import collections, concurrent.futures, json, os, re, ssl, sys, urllib.parse, urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.normpath(os.path.join(HERE, '..', '..', '..'))
VOICES_KT = os.path.join(ROOT, 'app/src/main/java/com/sachinbaria/easyvoice/PiperVoices.kt')
CA = '/root/.ccr/ca-bundle.crt'
CTX = ssl.create_default_context(cafile=CA) if os.path.exists(CA) else ssl.create_default_context()
BLOCK = 262144


class Source:
    """A file read over HTTP range requests, a block at a time."""
    def __init__(self, url):
        self.url, self.blocks = urllib.parse.quote(url, safe=':/'), {}

    def block(self, i):
        if i not in self.blocks:
            a = i * BLOCK
            req = urllib.request.Request(self.url, headers={'Range': 'bytes=%d-%d' % (a, a + BLOCK - 1)})
            for attempt in range(4):
                try:
                    self.blocks[i] = urllib.request.urlopen(req, context=CTX, timeout=60).read()
                    break
                except Exception:
                    if attempt == 3:
                        raise
        return self.blocks[i]

    def get(self, a, n):
        out = b''
        while n > 0:
            chunk = self.block(a // BLOCK)[a % BLOCK:a % BLOCK + n]
            if not chunk:
                raise EOFError
            out += chunk
            a += len(chunk)
            n -= len(chunk)
        return out


def varint(src, p):
    v = shift = 0
    while True:
        c = src.get(p, 1)[0]
        p += 1
        v |= (c & 0x7f) << shift
        shift += 7
        if not c & 0x80:
            return v, p


def fields(src, p, end):
    while p < end:
        key, p = varint(src, p)
        number, wire = key >> 3, key & 7
        if wire == 0:
            v, p = varint(src, p)
            yield number, wire, v
        elif wire == 1:
            yield number, wire, None
            p += 8
        elif wire == 5:
            yield number, wire, None
            p += 4
        elif wire == 2:
            n, p = varint(src, p)
            yield number, wire, (p, p + n)
            p += n
        else:
            raise ValueError('wire type %d' % wire)


def text(src, span):
    return src.get(span[0], span[1] - span[0]).decode()


def node_ops(src, span, ops):
    op = domain = None
    for number, wire, v in fields(src, *span):
        if number == 4 and wire == 2:
            op = text(src, v)
        elif number == 7 and wire == 2:
            domain = text(src, v)
        elif number == 5 and wire == 2:            # AttributeProto
            for a_number, a_wire, a_v in fields(src, *v):
                if a_number in (6, 12) and a_wire == 2:   # g, graphs: subgraphs
                    graph_ops(src, a_v, ops, nodes_only=False)
    ops.add((domain or 'ai.onnx', op))


def graph_ops(src, span, ops, nodes_only=True):
    for number, wire, v in fields(src, *span):
        if number == 1 and wire == 2:
            node_ops(src, v, ops)
        elif nodes_only:
            return                                  # the initializers start: no more nodes


def scan(url):
    src, ops, opsets = Source(url), set(), {}
    try:
        for number, wire, v in fields(src, 0, 1 << 40):
            if number == 7 and wire == 2:
                graph_ops(src, v, ops)
            elif number == 8 and wire == 2:
                domain, version = '', 0
                for o_number, o_wire, o_v in fields(src, *v):
                    if o_number == 1:
                        domain = text(src, o_v)
                    elif o_number == 2:
                        version = o_v
                opsets[domain or 'ai.onnx'] = version
    except EOFError:
        pass
    return ops, opsets


def fetch_json(url):
    return json.load(urllib.request.urlopen(urllib.parse.quote(url, safe=':/'), context=CTX, timeout=60))


def catalog_urls():
    kt = open(VOICES_KT, encoding='utf-8').read()
    rhasspy = re.search(r'RHASSPY = "([^"]+)"', kt).group(1)
    collection = re.search(r'COLLECTION = "([^"]+)"', kt).group(1)
    urls = []
    for base in (rhasspy, collection):
        for voice in fetch_json(base + 'voices.json').values():
            urls += [base + f for f in voice.get('files', {}) if f.endswith('.onnx')]
    for repo, revision, model in re.findall(
            r'Single\("([^"]+)", "([0-9a-f]{40})",[^)]*?"([^"]+-model\.onnx)"', kt, re.S):
        urls.append('https://huggingface.co/%s/resolve/%s/%s' % (repo, revision, model))
    return urls


def main():
    urls = catalog_urls()
    ops, opsets, failed = collections.defaultdict(set), collections.defaultdict(set), []
    with concurrent.futures.ThreadPoolExecutor(4) as pool:
        for url, result in zip(urls, pool.map(lambda u: _try(u), urls)):
            if isinstance(result, Exception):
                failed.append((url, result))
                continue
            for domain, op in result[0]:
                ops[domain].add(op)
            for domain, version in result[1].items():
                opsets[domain].add(version)
    if failed:
        for url, ex in failed:
            print('FAILED', url, ex, file=sys.stderr)
        sys.exit(1)
    print('# Operators of every Piper voice model the app can download: all %d .onnx files' % len(urls))
    print('# of the catalogs PiperVoices.kt reads, scanned by tools/ci/ort/scan_catalog_ops.py.')
    print('# domain;opsets the models import;operators')
    for domain in sorted(ops):
        print('%s;%s;%s' % (domain, ','.join(str(v) for v in sorted(opsets[domain])), ','.join(sorted(ops[domain]))))


def _try(url):
    try:
        return scan(url)
    except Exception as ex:
        return ex


if __name__ == '__main__':
    main()
