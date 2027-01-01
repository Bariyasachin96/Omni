# Where Phonon's models and voices come from

The app downloads Phonon from **huggingface.co/sachinbaria/easyvoice**, our own repository, and never from Gradium's.
`tools/ci/phonon-mirror.py` is what puts them there, and `.github/workflows/phonon-mirror.yml` runs it. A later
upstream addition is a re-run of that job, not hand work.

## What upstream is, as of 2027-01-01

Two different things, and the list the owner described is the second one:

- **Models** (checkpoints), one per language, in the `gradium` organisation: `phonon-4.5m-en-9voices`, `6.8m-en`,
  `13.3m-en`, `31m-en`, `40m-en`, and `40m-<lang>` for ar, de, es, fi, fr, hi, it, ja, ko, multilingual, nl, no, pl,
  pt, sv. Each publishes up to six files: `config.json`, `tokenizer.json`, `model.q4k.gguf`, `model.q8.gguf`,
  `model.safetensors`, and often `default-voice.safetensors`.
- **Voices**, in `gradium/phonon-voices`: `voices.jsonl` plus one `.safetensors` per voice. **165 voices**, each with
  its own locale: en-us 15, en-gb 15, fr-fr 15, de-de 13, es-es 13, es-mx 12, pt-br 12, ar 6, hi-in 6, it-it 6,
  ja-jp 6, ko-kr 6, nl-nl 6, pl-pl 6, sv-se 6, fi-fi 5, no-no 5, characters 12.

So English has two locales with fifteen voices each, and a language's voices are the second dropdown. A model carries
no locale of its own; the voice does.

## What is mirrored

`phonon/models/<repo>/<file>` for each checkpoint, `phonon/voices/<file>` for the voices, `phonon/voices/voices.jsonl`
for the catalog, and `phonon/manifest.json` for the record: every file's byte size and sha256, every model's licence as
its own card states it, and the whole voice catalog. **21 checkpoints and 165 voices, about 4.5 GB.**

## What is left out, and why

`--plan` prints this list; it is never a silent omission.

- `phonon-31m-en-audiocpp`, `phonon-31m-en-llamacpp`, `phonon-31m-en-compute-flow`, `phonon-40m-compute-flow` - another
  runtime's export of the same weights. The app calls `ptts-ffi` through JNA and reads a checkpoint folder; an audio.cpp,
  llama.cpp or compute-flow export is bytes no phone in this app would load.
- `phonon-mimi` - the codec's own repository. It is inside every checkpoint as a GGUF tensor block; nothing downloads it.
- `phonon-voices` - not a checkpoint. It is mirrored, as the voice catalog.
- `preview-*` - not a Phonon model by its name.

A repository the tool does not recognise is reported as unclassified rather than skipped, so a new upstream kind of
model arrives as a question.

## The licence is recorded, never assumed

The catalogue and the manifest carry each model's licence **as the model's own card states it**: `31m-en` is
`apache-2.0`. Mirrored is not the same as licensed for commercial shipping, and the record keeps the two apart so the
choice of which model ships stays open and visible.

**The 40m models are gated on the Hub** ("Access to model gradium/phonon-40m-en is restricted"). Their cards therefore
cannot be read anonymously, and their licence cannot be read by this tool without a token whose account has been
granted access. What is known about them comes from the `31m-en` card's own family table - 40m and the multilingual
model are **CC BY-NC 4.0** - and from our mirror's README, which says the same of the language folders it holds.

**AND THE OWNER HAS SETTLED THE USE OF IT (2027-01-01, through main):** the app is free and not sold, so the
non-commercial family is permissible here, and every licence stays written exactly as upstream states it - the
catalogue carries a `licence_context` line saying the same, so the entries a paid build would have to drop are named
in one place rather than remembered. What that does NOT settle is quality: a voice the voices README assigns to the
40m model of its language (it, ar, hi, sv, ko, pl, nl, fi, no, ja - 58 of the 165) has never been heard on the 31M
checkpoint, and each entry records its `intended_model` so that stays visible.

## What the token has to be

`HF_TOKEN` in the `mirror` job must be a token that can **write** `sachinbaria/easyvoice` **and read the gated
`gradium` models**. A write token for our repository alone is not enough: the 40m checkpoints refuse an anonymous read,
and that is also why our existing `en` folder exists at all - someone put it there with access.

## The one change to upstream's source the library needs

`ptts-ffi/src/cpu.rs` names the weight files it will load, and the list is
`[("model.q8.gguf", Quant::Q80), ("model.safetensors", Quant::F32)]`: **q4k is not in it**, so the owner's "low"
quality cannot load through the C API the app calls, while the Rust crate itself supports it. Adding the third entry is
the fix, and it is applied by our library build rather than by editing a copy of their repository:
`tools/ci/phonon-q4k.patch`, applied in `.github/workflows/phonon-lib.yml` with `git apply --check` first, so a pinned
commit that no longer carries that line stops the job instead of building a library without the tier it exists for.
Every record the job writes says `upstream_patch_q4k=1`.

The whole diff is that one list, and the entry goes LAST so the order the other two are tried in does not change:

```diff
-const WEIGHTS: [(&str, Quant); 2] =
-    [("model.q8.gguf", Quant::Q80), ("model.safetensors", Quant::F32)];
+const WEIGHTS: [(&str, Quant); 3] =
+    [("model.q8.gguf", Quant::Q80), ("model.safetensors", Quant::F32), ("model.q4k.gguf", Quant::Q4k)];
```

With it, a voice folder holding only `model.q4k.gguf` loads at Q4K; without it, that folder is refused with "no weights
in ...; expected one of model.q8.gguf, model.safetensors". It is the only change this tree makes to upstream's source.
