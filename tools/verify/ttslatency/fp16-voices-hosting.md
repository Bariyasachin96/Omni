# Hosting the float16 voices

Everything here is prepared and nothing is uploaded. The destination is
`sachinbaria/easyvoice`, folder `piper-voices/`; this file says exactly what goes
where.

## What is ready

193 voices are converted to weight-only float16 with the same converter the app's
harness uses (`tools/verify/ttslatency/fp16voice.py`), and every one of them kept
the weight `PiperSplit` reads as an initializer, so every one can still be cut for
streaming. None refused the conversion.

| | voices | float32 bytes | float16 bytes | saved |
| --- | --- | --- | --- | --- |
| all | 193 | 12,801,125,118 | 6,667,292,182 | 47.9% |
| en_US | 29 | 1,922,837,706 | 1,095,832,986 | 43.0% |
| en_GB | 12 | 778,984,637 | 445,339,563 | 42.8% |
| hi_IN | 3 | 189,504,666 | 98,555,836 | 48.0% |

189 come from rhasspy's catalogue (`voices.json`) and 4 are the voices the app
pins itself in `PiperVoices.singles` (gu_IN-nita, gu_IN-arjun, or_IN-ananya,
tl_PH-filipino); those four were checked against the sha256 the app's source
already carries, and they match.

`tools/verify/ttslatency/fp16-manifest.json` holds, per voice: the float32 file's
size, md5 (the catalogue's own) and sha256, the float16 file's name, size and
sha256, the catalogue path, quality, language and speaker count. That is every
number a catalogue entry needs.

To regenerate or extend (it resumes; each voice already done is skipped):

    python3 tools/verify/ttslatency/fp16catalog.py \
        --catalog voices.json --out /somewhere/fp16-voices \
        [--prefix en_ --prefix hi_] [--extra singles.json]

`voices.json` is https://huggingface.co/rhasspy/piper-voices/resolve/main/voices.json.
`--extra` takes the four pinned voices as a JSON list (key, url, bytes, sha256).

## The repository layout

Flat, one folder, two files per voice, named after the voice's key:

    piper-voices/en_US-amy-low.fp16.onnx
    piper-voices/hi_IN-pratham-medium.fp16.onnx
    piper-voices/...
    piper-voices/manifest.json       the same table, machine-readable

One file per voice, flat, named `<voice id>.fp16.onnx` so a person can tell what
it is without opening it.

A FLAT FOLDER OF MODELS IS NOT QUITE ENOUGH, and this is the one open consequence.
The app resolves ALL of a voice's files against ONE base URL per catalogue entry
(`easyvoice_base`, `PiperVoices.parseEntry`), so an entry pointed at this folder
would look for the voice's CONFIG here too. Two ways to close that:

  a. put `<voice id>.fp16.onnx.json` (the config, 4-5 KB, unchanged) beside each
     model in the same flat folder - about 900 KB for all 193 voices. No app
     change, no new catalogue field, and the app already reads a catalogue shaped
     exactly this way: the collection at IhorShevchuk/piper1-voices-fp16-quantized
     carries its own base and its own files.
  b. host only the models and add a per-file URL or base to the catalogue entry -
     an app change, which the owner has not asked for.

(a) is what the rest of this file assumes.

## The URL a catalogue entry carries

    https://huggingface.co/sachinbaria/easyvoice/resolve/main/piper-voices/<key>.fp16.onnx

for the model, and `.../piper-voices/<key>.fp16.onnx.json` for the config under
(a). Hugging Face serves that path directly, follows to its CDN, and does not
require a token for a public repository.

## What changes in a catalogue entry

Per voice, three things and nothing else:

    "easyvoice_base": "https://huggingface.co/sachinbaria/easyvoice/resolve/main/piper-voices/",
    "files": {
      "<key>.fp16.onnx":      { "size_bytes": <fp16 bytes>, "sha256_digest": "<fp16 sha256>" },
      "<key>.fp16.onnx.json": { "size_bytes": <config bytes>, "md5_digest": "<config md5>" }
    }

The app's existing check keeps working unchanged: it compares the byte count and
the digest it finds in the entry, preferring `md5_digest` and otherwise using
`sha256_digest` (`PiperVoices.digestFor`, `expectedHash`). The converted model has
a sha256 in the manifest and no md5 in any catalogue, so `sha256_digest` is the
field it wants. The config keeps rhasspy's md5, because the file is unchanged.

Everything else in the entry - key, name, language, quality, speakers, the sample
preview - stays as it is.

## What a download costs after this

Today a voice download is: the model (the bulk), its config, and then eSpeak NG's
data for the voice's language, which the app fetches from eSpeak's own repository
and compiles into a dictionary on the phone (`PiperEngine.ensureLanguage`). Only
the first part changes: the model arrives at half the bytes, from a second host.
The eSpeak step is untouched - same sources, same compile, same few hundred KB
per language - and the config is the same 4-5 KB.

So a converted voice costs about half the network it does now, spread over two
hosts instead of one, and no new kind of work on the phone. If the owner would
rather host only the model and leave the config on rhasspy, that needs a new
per-file URL or base in the catalogue entry - an app change, not a hosting one -
so it is not proposed here.

## What is not decided, and what this file does not do

- Whether to host all 193 voices or a subset. The three Hindi voices and the 41
  English ones are the ones he uses; the rest are the catalogue's.
- Licences, and this is the one that should be settled before the first upload.
  Each voice's own MODEL_CARD states its licence and that is what
  `fp16-manifest.json` records, with `fp16licences.py` reading it: 158 voices
  state one, 20 say only "See URL" (the dataset's URL is kept as the pointer and
  the licence is NOT known), and 15 state none at all - among them en_US-amy-low,
  the voice every measurement so far used. 18 are CC BY-NC-SA and a few are
  non-commercial or vendor-licensed. Redistribution is a question for those terms,
  not for this harness, and the folder's README lists the licence against every
  voice so the boundary with the rest of the repository is visible.
- Nothing was uploaded, no download source or catalogue entry was changed, and
  the app does not know these files exist.
