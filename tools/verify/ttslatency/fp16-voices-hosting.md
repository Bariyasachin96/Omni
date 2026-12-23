# Hosting the float16 voices

**UPLOADED, AND THE APP NOW READS FROM IT (2026-12-23).** The 193 voices are in
`sachinbaria/easyvoice`, folder `piper-voices/`, and the app's catalogue points at
them and at nothing else: `app/src/main/assets/piper/voices.json`, built by
`tools/verify/voicecatalogue/make.py` from `fp16-manifest.json`, with each
entry's model size and sha256 taken from the manifest and each config's from the
file itself. The old sources (rhasspy's catalogue, the fp16 collection, the four
pinned singles) are gone from the code, not kept as a fallback, on the owner's
word ("the catalogue should not keep the old one, why would we; we keep ours").
What that costs, and what is deliberately still not ours, is at the end of this
file. Everything below was written before the upload and is kept as the record of
how the folder was laid out.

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

- ~~Whether to host all 193 voices or a subset.~~ All 193 were uploaded and all
  193 are in the catalogue (2026-12-23).
- Licences, and this is the one that should be settled before the first upload.
  Each voice's own MODEL_CARD states its licence and that is what
  `fp16-manifest.json` records, with `fp16licences.py` reading it: 158 voices
  state one, 20 say only "See URL" (the dataset's URL is kept as the pointer and
  the licence is NOT known), and 15 state none at all - among them en_US-amy-low,
  the voice every measurement so far used. 18 are CC BY-NC-SA and a few are
  non-commercial or vendor-licensed. Redistribution is a question for those terms,
  not for this harness, and the folder's README lists the licence against every
  voice so the boundary with the rest of the repository is visible.
- ~~Nothing was uploaded, no download source or catalogue entry was changed, and
  the app does not know these files exist.~~ All three changed on 2026-12-23.

## What shipped, and the two things that are still not ours

The catalogue is one asset in the APK (`app/src/main/assets/piper/voices.json`,
250 KB, 228 voices), and `PiperVoices.loadCatalog` reads it instead of the
network. 228 = the 193 converted here + the 35 voices rhasspy does not publish
that the fp16 collection publishes already in float16 (2026-12-23, second half of
the same day): for those the converter found nothing to convert -- its output was
byte-identical to its input -- so they were copied, checked against the
publisher's own md5 and size, run through ONNX Runtime, and uploaded in the same
layout. The 35th, `fa_IR-haaniye-low`, was held back that day on the INVALID_GRAPH
the app's own runtime had recorded for it, and is added the next day with its
opset declaration corrected from 13 to 14 -- no node touched, the same 31,690,210
bytes (docs/INVARIANTS.md 53, "The voice", has the measurement). The refusal was
the file's declaration, not the voice: the publisher's other Persian voices run
CumSum on float16 too, at opset 15, and always loaded. `tools/verify/voicecatalogue/run.sh` checks every entry against the Hub
itself -- each model's size and sha256 as the Hub records them, each config
downloaded and hashed -- and fails on a missing file, a wrong size, a wrong hash,
a voice dropped, a voice invented, or a file in the folder that no entry names;
`parse.sh` beside it compiles the app's own parser and reads the asset with it.
The workflow `.github/workflows/voice-catalogue.yml` runs both on a push and
weekly, because the folder can change without a commit here.

TWO THINGS ARE DELIBERATELY NOT OURS, and both are for the owner to decide:

- ~~**The recordings.**~~ They are ours now (2026-12-23, same day): 3,004 files,
  one per speaker of every voice (2,965 for the rhasspy voices, one each for the
  four singles and the 35 copied voices), in `piper-voices/samples/<key>/`, each
  copied from the publisher and checked against the publisher's own size and
  digest before upload and again after it. The catalogue's `easyvoice_preview`
  points at ours for all 228 voices and at nothing else, so Preview no longer
  touches the old source either. ONE VOICE KEEPS ONE RECORDING FOR ALL ITS
  SPEAKERS: `en_GB-southern_english_male-medium` (one of the 34) has more than
  one speaker and its publisher publishes a single sample, so every speaker of
  it plays that file -- which is what it played before this change too.
- ~~The 35 voices only the fp16 collection had.~~ All 35 are ours now
  (2026-12-23): copied from the collection, verified by its own md5 and size,
  uploaded, and in the catalogue. The 35th, `fa_IR-haaniye-low`, went in the next
  day with its opset declaration corrected from 13 to 14 -- the same bytes, no
  node touched -- because opset 13's CumSum takes no float16 and the file ran
  CumSum on float16. The voice was never broken (docs/INVARIANTS.md 53).
