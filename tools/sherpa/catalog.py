#!/usr/bin/env python3
"""Writes app/src/main/assets/sherpa/models.json: every sherpa-onnx TTS model a screen
reader can use, from the Hugging Face repositories k2-fsa publishes them in
(huggingface.co/csukuangfj/<model>), each pinned to its commit and every file to its
hash (SHA-256 for LFS files, git's blob SHA-1 for small ones).

    python3 -I tools/sherpa/catalog.py            # fetch what is missing, write the asset
    python3 -I tools/sherpa/catalog.py --check    # the asset is what the cache gives

Piper voices come from rhasspy's own catalog at run time (newest Piper, converted on the
phone: SherpaVoices); this file lists the sherpa-onnx models of every OTHER family and the
Piper voices only sherpa-onnx publishes. How each family is spoken (config, eSpeak voice or
plain text, lexicons, rule FSTs, vocoder) is decided here from the model's own ONNX metadata
and file list -- the rules are sherpa-onnx 2.0.3's (offline-tts-*-impl.h InitFrontend and its
docs' own command lines), written out in decide() below.
"""
import json, os, re, ssl, sys, time, urllib.request

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
CACHE = os.path.join(ROOT, 'tools', '.cache', 'sherpa-catalog')
OUT = os.path.join(ROOT, 'app', 'src', 'main', 'assets', 'sherpa', 'models.json')
HF = 'https://huggingface.co'
QUERIES = ['vits', 'kokoro', 'kitten', 'matcha', 'melo']
CA = '/root/.ccr/ca-bundle.crt'
# Matcha's vocoders (not in the models' own repositories).
VOCODERS = {
    22050: ('vocos-22khz-univ.onnx', 'https://github.com/k2-fsa/sherpa-onnx/releases/download/vocoder-models/vocos-22khz-univ.onnx',
            53884024, '0574a135aa1db2de6e181050db2ec528496cacd4a4701fc5d7faf9f9804c0081'),
    16000: ('vocos-16khz-univ.onnx', 'https://huggingface.co/csukuangfj/sherpa-onnx-vocoders/resolve/ba83e216a24b2b756cccd01291cbd9953ba46079/vocos-16khz-univ.onnx',
            53882848, 'b599142a1fb8ff03'),  # replaced by the full hash below at fetch time
}

def ctx():
    return ssl.create_default_context(cafile=CA) if os.path.exists(CA) else ssl.create_default_context()

def get(url, rng=None):
    err = None
    for attempt in range(4):
        try:
            req = urllib.request.Request(url, headers={'User-Agent': 'easyvoice-catalog'})
            if rng:
                req.add_header('Range', rng)
            with urllib.request.urlopen(req, context=ctx(), timeout=120) as r:
                return r.read()
        except Exception as e:  # noqa: BLE001 -- retried, then raised
            err = e
            time.sleep(2 + attempt * 3)
    raise err

def cached(path, url, rng=None, fetch=True):
    if not os.path.exists(path):
        if not fetch:
            raise SystemExit('not in the cache: ' + path)
        os.makedirs(os.path.dirname(path), exist_ok=True)
        data = get(url, rng)
        with open(path + '.part', 'wb') as f:
            f.write(data)
        os.replace(path + '.part', path)
        time.sleep(0.2)
    with open(path, 'rb') as f:
        return f.read()

def varint(b, i):
    r = s = 0
    while True:
        c = b[i]; i += 1; r |= (c & 0x7f) << s; s += 7
        if c < 0x80:
            return r, i

def onnx_metadata(data):
    """ModelProto.metadata_props (field 14) entries found in the tail of a model file."""
    out, i, n = {}, 0, len(data)
    while i < n - 4:
        if data[i] == 0x72:
            try:
                length, j = varint(data, i + 1)
                if 4 < length < 200000 and j + length <= n and data[j] == 0x0a:
                    sub = data[j:j + length]
                    kl, k = varint(sub, 1)
                    if k + kl < len(sub) and sub[k + kl] == 0x12:
                        vl, v = varint(sub, k + kl + 1)
                        if v + vl == len(sub):
                            out[sub[k:k + kl].decode('utf-8', 'replace')] = sub[v:v + vl].decode('utf-8', 'replace')
                            i = j + length
                            continue
            except IndexError:
                pass
        i += 1
    return out

QUALITIES = ('x_low', 'low', 'medium', 'high')
PIPER_FAMILY_LABEL = {'vits-piper-': 'Piper', 'vits-mimic3-': 'Mimic 3'}

def code_fix(code):
    lang, _, region = code.partition('_')
    lang = lang.lower()
    region = region.upper()
    if lang == 'ko' and region == 'KO':
        region = 'KR'           # Mimic 3's ko_KO: Korea is KR
    if not re.fullmatch(r'[A-Z]{2}', region) or region.lower() in ('en',):
        region = ''             # fa_en: Persian (with English), not a country
    return lang + ('_' + region if region else '')

def split_piper_key(key):
    """xx_YY-name-quality, xx-name_quality (Mimic 3) -> code, name, quality."""
    parts = key.split('-')
    code = parts[0]
    rest = parts[1:]
    quality = ''
    precision = ''
    if rest and rest[-1] in ('fp16', 'int8'):
        precision = rest.pop()
    if rest and rest[-1] in QUALITIES:
        quality = rest.pop()
    elif rest and '_' in rest[-1] and rest[-1].rsplit('_', 1)[1] in ('low', 'medium', 'high'):
        last, quality = rest[-1].rsplit('_', 1)
        if last.endswith('_x'):
            last, quality = last[:-2], 'x_' + quality
        rest[-1] = last
    if precision:
        quality = (quality + ' ' + precision).strip()
    return code_fix(code), '-'.join(rest) or key, quality

def files_of(meta, names):
    out = {}
    sib = {s['rfilename']: s for s in meta['siblings']}
    for name in names:
        s = sib[name]
        info = {'size_bytes': s['size']}
        if s.get('lfs'):
            info['sha256_digest'] = s['lfs']['sha256']
        else:
            info['git_sha1'] = s['blobId']
        out[name] = info
    return out

def fsts(top, wanted):
    return ','.join(f for f in wanted if f in top)

def decide(repo, meta, md, fetch):
    """The entry for one repository, or (None, why not)."""
    top = sorted(s['rfilename'] for s in meta.get('siblings', []) if '/' not in s['rfilename'])
    onnx = [f for f in top if f.endswith('.onnx')]
    if not onnx or not md:
        return None, 'no model in the repository'
    model_type = md.get('model_type', '')
    comment = md.get('comment', '')
    rate = int(md.get('sample_rate', '0') or 0)
    n_speakers = max(1, int(md.get('n_speakers', '1') or 1))
    voice = md.get('voice', '').strip().lower()
    base = f"{HF}/csukuangfj/{repo}/resolve/{meta['sha']}/"
    # The full-precision model where a repository has several.
    model = next((f for f in onnx if 'int8' not in f), onnx[0]) if len(onnx) > 1 else onnx[0]
    sherpa = {'sample_rate': rate}
    files = [model, 'tokens.txt']
    entry = {'key': repo, 'easyvoice_base': base, 'num_speakers': n_speakers, 'speaker_id_map': {}}
    lexicon = 'lexicon.txt' if 'lexicon.txt' in top else ''
    if model_type in ('vits', 'melo-vits'):
        sherpa['family'] = 'vits'
        sherpa['model'] = model
        if 'piper' in comment:
            prefix = next(p for p in PIPER_FAMILY_LABEL if repo.startswith(p))
            code, name, quality = split_piper_key(repo[len(prefix):])
            label = PIPER_FAMILY_LABEL[prefix]
            sherpa.update(frontend='phonemize', espeak_voice=voice)
            cfg_name = model + '.json'
            if cfg_name in top:
                files.append(cfg_name)
                cfg = json.loads(cached(os.path.join(CACHE, 'configs', repo + '.json'), base + cfg_name, fetch=fetch))
                ids = cfg.get('speaker_id_map') or {}
                entry['speaker_id_map'] = {k: int(v) for k, v in ids.items()}
                inf = cfg.get('inference') or {}
                sherpa.update(noise_scale=inf.get('noise_scale', 0.667), length_scale=inf.get('length_scale', 1.0),
                              noise_scale_w=inf.get('noise_w', 0.8))
        elif comment == 'coqui':
            lang = repo[len('vits-coqui-'):].split('-')[0]
            code, name, quality, label = code_fix(lang), repo.split('-', 3)[3], '', 'Coqui'
            if md.get('frontend') == 'characters':
                sherpa['frontend'] = 'text'
            elif md.get('has_espeak') == '1' and voice:
                sherpa.update(frontend='phonemize', espeak_voice=voice)
            else:
                return None, 'Coqui model with neither characters nor eSpeak'
        elif comment == 'mms':
            iso3 = repo[len('vits-mms-'):]
            code, name, quality, label = iso3, 'MMS', '', 'MMS'
            sherpa['frontend'] = 'text'
        elif 'Inflect' in comment:
            code, name, quality, label = 'en_US', repo[len('vits-inflect-en-'):], '', 'Inflect'
            sherpa.update(frontend='phonemize', espeak_voice=voice)
        elif comment == 'melo':
            if not lexicon:
                return None, 'MeloTTS without a lexicon'
            files.append(lexicon)
            sherpa.update(frontend='text', lexicon=lexicon, rule_fsts=fsts(top, ['date.fst', 'number.fst']))
            if md.get('language', '').lower().startswith('english'):
                code, name, quality, label = 'en_US', 'MeloTTS English', '', 'MeloTTS'
            else:
                code, name, quality, label = 'zh_CN', 'MeloTTS Chinese and English', '', 'MeloTTS'
                entry['languages'] = ['zh_CN', 'en_US']
        elif lexicon:
            files.append(lexicon)
            language = md.get('language', '')
            sherpa.update(frontend='text', lexicon=lexicon)
            if language == 'English':
                code = 'en_GB' if 'vctk' in repo else 'en_US'
                label, name, quality = 'VITS', repo[len('vits-'):], ''
            elif language == 'Chinese':
                code = 'yue_HK' if 'cantonese' in repo else 'zh_CN'
                label, name, quality = 'VITS', repo.replace('sherpa-onnx-', '').replace('vits-', ''), ''
                sherpa['rule_fsts'] = fsts(top, ['phone.fst', 'date.fst', 'number.fst', 'rule.fst'])
                sherpa['rule_fars'] = fsts(top, ['rule.far'])
            else:
                return None, 'lexicon model of language ' + language
        else:
            return None, 'VITS model with no frontend sherpa-onnx 2.0.3 can use'
    elif model_type == 'matcha-tts':
        sherpa.update(family='matcha', acoustic_model=model)
        voc = VOCODERS.get(rate)
        if voc is None:
            return None, 'Matcha at %d Hz has no vocoder' % rate
        sherpa['vocoder'] = voc[0]
        language = md.get('language', '')
        label, quality = 'Matcha', ''
        if lexicon:
            files.append(lexicon)
            sherpa.update(frontend='text', lexicon=lexicon, rule_fsts=fsts(top, ['phone.fst', 'date.fst', 'number.fst', 'phone-zh.fst', 'date-zh.fst', 'number-zh.fst']))
            code = 'zh_CN'
            if 'en' in repo.split('-')[-1] or 'english' in language.lower():
                entry['languages'] = ['zh_CN', 'en_US']
            name = repo[len('matcha-icefall-'):] if repo.startswith('matcha-icefall-') else repo
        elif md.get('has_espeak') == '1' and voice:
            sherpa.update(frontend='phonemize', espeak_voice=voice)
            if voice == 'fa':
                code, name = 'fa', repo.rsplit('-', 1)[1]
            else:
                code, name = 'en_US', repo[len('matcha-icefall-en_US-'):] if 'en_US' in repo else repo
        else:
            return None, 'Matcha model with no frontend'
    elif model_type == 'kokoro':
        if 'voices.bin' not in top:
            return None, 'Kokoro without voices.bin'
        names = [s for s in md.get('speaker_names', '').split(',') if s]
        sherpa.update(family='kokoro', model=model, voices='voices.bin', frontend='text',
                      lexicon={'en_US': 'lexicon-us-en.txt,lexicon-zh.txt', 'en_GB': 'lexicon-gb-en.txt,lexicon-zh.txt',
                               'zh_CN': 'lexicon-us-en.txt,lexicon-zh.txt'},
                      rule_fsts=fsts(top, ['phone-zh.fst', 'date-zh.fst', 'number-zh.fst']))
        files += ['voices.bin', 'lexicon-us-en.txt', 'lexicon-gb-en.txt', 'lexicon-zh.txt'] + [f for f in ['phone-zh.fst', 'date-zh.fst', 'number-zh.fst'] if f in top]
        # sherpa-onnx speaks Kokoro in English and Chinese (its docs: "Chinese +
        # English"); the voices of its other languages are not offered.
        by_prefix = {'a': 'en_US', 'b': 'en_GB', 'z': 'zh_CN'}
        speakers, langs = {}, {}
        for i, s in enumerate(names):
            lang = by_prefix.get(s[:1])
            if lang:
                speakers[s] = i
                langs[s] = lang
        if not speakers:
            return None, 'Kokoro with no English or Chinese speaker'
        entry['speaker_id_map'] = speakers
        entry['speaker_language'] = langs
        entry['languages'] = sorted(set(langs.values()), key=['en_US', 'en_GB', 'zh_CN'].index)
        code = entry['languages'][0]
        version = re.search(r'v(\d+)_(\d+)', repo)
        name = 'Kokoro' + (' ' + version.group(1) + '.' + version.group(2) if version else '')
        quality = 'int8' if 'int8' in repo else ''
        label = 'Kokoro'
    elif model_type == 'kitten-tts':
        if 'voices.bin' not in top:
            return None, 'Kitten without voices.bin'
        names = [s for s in md.get('speaker_names', '').split(',') if s]
        sherpa.update(family='kitten', model=model, voices='voices.bin', frontend='phonemize', espeak_voice=voice or 'en-us')
        files.append('voices.bin')
        entry['speaker_id_map'] = {s: i for i, s in enumerate(names)}
        code, label = 'en_US', 'Kitten'
        m = re.match(r'kitten-(\w+)-en-v(\d+)_(\d+)', repo)
        name = 'Kitten ' + (m.group(1) + ' ' + m.group(2) + '.' + m.group(3) if m else repo)
        quality = 'fp16' if 'fp16' in repo else ''
    else:
        return None, 'model type ' + model_type
    entry.update(name=name, quality=quality, engine_family=label, sherpa=sherpa)
    entry['language'] = {'code': code, 'family': code.split('_')[0], 'region': code.split('_')[1] if '_' in code else ''}
    # EVERY FILE THE CONFIG NAMES IS DOWNLOADED (2026-12-02: tools/verify/sherpa
    # found the Chinese and Cantonese models' rule FSTs named in the config and
    # missing from the download -- sherpa-onnx refuses such a config, "Rule fst
    # ... does not exist"). The vocoder is the one file kept elsewhere (its url).
    named = []
    for k in ('rule_fsts', 'rule_fars'):
        named += [f for f in sherpa.get(k, '').split(',') if f]
    lex = sherpa.get('lexicon')
    for value in (lex.values() if isinstance(lex, dict) else [lex or '']):
        named += [f for f in value.split(',') if f]
    named += [sherpa[k] for k in ('model', 'acoustic_model', 'voices') if sherpa.get(k)]
    missing = [f for f in named if f not in top]
    if missing:
        return None, 'its config names files the repository lacks: ' + ', '.join(missing)
    files += [f for f in dict.fromkeys(named) if f not in files]
    entry['files'] = files_of(meta, files)
    if sherpa.get('vocoder'):
        voc = VOCODERS[rate]
        entry['files'][voc[0]] = {'size_bytes': voc[2], 'sha256_digest': voc[3], 'url': voc[1]}
    return entry, ''

def repos(fetch):
    ids = set()
    for q in QUERIES:
        data = cached(os.path.join(CACHE, 'q_%s.json' % q), f'{HF}/api/models?author=csukuangfj&search={q}&limit=1000', fetch=fetch)
        for x in json.loads(data):
            ids.add(x['id'].split('/', 1)[1])
    skip_prefix = ('ncnn-', 'icefall-tts-')
    return sorted(i for i in ids if not i.startswith(skip_prefix) and i not in ('matcha-tts-files', 'melo-tts', 'vits-japanese-models'))

def app_piper_keys(fetch):
    """Keys the app's run-time Piper catalogs already list (rhasspy, IhorShevchuk's, the
    pinned single voices): their newest files win, so sherpa-onnx's copies are not listed."""
    keys = set()
    for name, url in (('rhasspy.json', f'{HF}/rhasspy/piper-voices/resolve/main/voices.json'),
                      ('ihor.json', f'{HF}/IhorShevchuk/piper1-voices-fp16-quantized/resolve/main/voices.json')):
        keys |= set(json.loads(cached(os.path.join(CACHE, name), url, fetch=fetch)).keys())
    src = open(os.path.join(ROOT, 'app', 'src', 'main', 'java', 'com', 'sachinbaria', 'easyvoice', 'SherpaVoices.kt'), encoding='utf-8').read()
    keys |= set(re.findall(r'Single\("[^"]+", "[0-9a-f]{40}", "([^"]+)"', src))
    return keys

def build(fetch):
    voc16 = cached(os.path.join(CACHE, 'meta', 'sherpa-onnx-vocoders.json'), f'{HF}/api/models/csukuangfj/sherpa-onnx-vocoders?blobs=true', fetch=fetch)
    for s in json.loads(voc16)['siblings']:
        if s['rfilename'] == 'vocos-16khz-univ.onnx':
            VOCODERS[16000] = (VOCODERS[16000][0], VOCODERS[16000][1], s['size'], s['lfs']['sha256'])
    have = app_piper_keys(fetch)
    out, skipped = [], []
    for repo in repos(fetch):
        if repo.startswith('vits-piper-') and repo[len('vits-piper-'):] in have:
            continue
        meta = json.loads(cached(os.path.join(CACHE, 'meta', repo + '.json'), f'{HF}/api/models/csukuangfj/{repo}?blobs=true', fetch=fetch))
        sib = [s for s in meta.get('siblings', []) if s['rfilename'].endswith('.onnx') and '/' not in s['rfilename']]
        md = {}
        if sib:
            big = max(sib, key=lambda s: s.get('size') or 0)
            tail = cached(os.path.join(CACHE, 'onnxmeta', repo + '.tail'), f"{HF}/csukuangfj/{repo}/resolve/{meta['sha']}/{big['rfilename']}", 'bytes=-300000', fetch=fetch)
            md = onnx_metadata(tail)
        entry, why = decide(repo, meta, md, fetch)
        if entry:
            out.append(entry)
        else:
            skipped.append((repo, why))
    return out, skipped

def main():
    check = '--check' in sys.argv
    if check and not os.path.isdir(CACHE):
        # A fresh container has no copy of the sources to check against.
        print('sherpa catalog: SKIPPED -- no tools/.cache/sherpa-catalog; run tools/sherpa/catalog.py once')
        return
    models, skipped = build(fetch=not check)
    text = json.dumps({'source': 'huggingface.co/csukuangfj (k2-fsa sherpa-onnx TTS models)', 'models': models},
                      ensure_ascii=False, indent=0, sort_keys=True) + '\n'
    if check:
        if open(OUT, encoding='utf-8').read() != text:
            raise SystemExit('assets/sherpa/models.json is not what tools/sherpa/catalog.py writes')
        print('sherpa catalog: current (%d models)' % len(models))
        return
    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    with open(OUT, 'w', encoding='utf-8') as f:
        f.write(text)
    fams = {}
    for m in models:
        fams[m['engine_family']] = fams.get(m['engine_family'], 0) + 1
    print('wrote %d models: %s' % (len(models), fams))
    for repo, why in skipped:
        print('  not listed: %s (%s)' % (repo, why))

if __name__ == '__main__':
    main()
