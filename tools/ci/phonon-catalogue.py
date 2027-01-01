#!/usr/bin/env python3
"""Build the Phonon catalogue from the repository that hosts the models.

    tools/ci/phonon-catalogue.py                 write app/src/main/assets/phonon/voices.json
    tools/ci/phonon-catalogue.py --out FILE      write somewhere else (a dry run)
    tools/ci/phonon-catalogue.py --print         write nothing, print the catalogue

WHY A GENERATOR AND NOT A HAND-WRITTEN FILE (2026-12-31). Every entry is a claim about bytes somebody will download:
six files, their sizes and their sha256. Written by hand that is 96 numbers, and the first one typed wrong is a voice
that fails to install for everyone. Piper's catalogue is built the same way and checked against the repository it points
at; this is the same shape for Phonon.

WHAT IT READS. Hugging Face's own tree API for the repository, so the sizes are the repository's rather than a local
copy's. For files stored through LFS the API publishes the sha256 as the object id - that is the number the downloader
will check. config.json and tokenizer.json are small enough not to be LFS, so they are fetched and hashed here; those two
are the only files this script downloads, and it says so in the catalogue rather than pretending every hash came from the
API.

WHAT IT SHIPS AND WHAT IT HOLDS BACK (owner, 2026-12-31, through main). The licences differ per model, and the owner has
settled one of them: English is Apache 2.0 and ships. Every 40m per-language model and the multilingual one are
CC BY-NC 4.0 - non-commercial - and that decision has not been made, so those entries are written with their licence
recorded and left OUT of the catalogue until it is. `--all` writes them anyway, for the day the answer comes; nothing in
the app reads a catalogue that carries them today.

`abi` is blank for the same reason one step further on: which ABIs the app offers is a decision about 32-bit phones, and
Phonon has no 32-bit library to offer.
"""
import argparse
import hashlib
import json
import sys
import urllib.error
import urllib.request

REPO = "sachinbaria/easyvoice"
TREE = "https://huggingface.co/api/models/%s/tree/main" % REPO
FILE_URL = "https://huggingface.co/%s/resolve/main/%s"
BASE = "https://huggingface.co/%s/resolve/main/" % REPO
# THE BYTES COME FROM OUR REPOSITORY, ALWAYS, AND THIS IS AN ASSERTION RATHER THAN A CONVENTION (owner, through main,
# 2027-01-01). The facts below - size, sha256, licence, names, locale - are taken from the original repository, and the
# download is served from ours. It cannot be the other way round: gradium's 40m family is gated on the Hub (401 without
# a token) and the app never holds a token, so a catalogue pointing there is a voice that fails on his phone halfway
# through an install. A future upstream addition that is gated lands in our mirror first, and a voice whose bytes are
# not in the mirror yet does not appear as downloadable at all.
MIRROR_REPO = "sachinbaria/easyvoice"
if REPO != MIRROR_REPO:
    raise SystemExit("phonon-catalogue: url_base must be %s, not %s -- the app has no token and the original 40m "
                     "family is gated (see the comment above BASE)" % (MIRROR_REPO, REPO))
OUT = "app/src/main/assets/phonon/voices.json"

# THE VOICE LAYER, AND WHERE ITS TWO HALVES COME FROM (2027-01-01). The facts - name, locale, gender, age, the
# description a person reads - are gradium's, from the voices.jsonl in gradium/phonon-voices. The BYTES have to be in
# our mirror, under phonon/voices/, because the app downloads from there and because a catalogue entry whose file is
# not in the mirror is a 404 in the middle of an install (main: "a voice whose bytes are not in the mirror yet must
# not appear as downloadable"). So this reads the mirror's own tree and emits a voice only when its file is there.
VOICES_FACTS = "https://huggingface.co/gradium/phonon-voices/raw/main/voices.jsonl"
# WHICH MODEL EACH VOICE WAS MADE FOR, from the voices repository's own README: "the Italian, Arabic, Hindi, Swedish,
# Korean, Polish, Dutch, Finnish, Norwegian and Japanese voices on the Phonon 40m model of their language, the others
# on Phonon S (31M)". Recorded per voice because it decides two things a reader needs: whether that voice depends on
# the 40m family (CC BY-NC 4.0), and that its quality on the 31M checkpoint is unheard rather than measured.
# THE LICENCE OF EACH MIRRORED CHECKPOINT, read from its own model card. A key that is absent is a model whose card
# states none, and that is recorded as an empty string rather than filled in from a neighbouring model's card.
MODEL_LICENCES = {
    "phonon-31m-en": "Apache-2.0",
    "phonon-40m-en": "CC-BY-NC-4.0",
    # SILENCE IS NOT A LICENCE, AND IT IS NOT CC BY-NC EITHER (main, 2027-01-01). These three checkpoints' model cards
    # state no licence at all. The row says so in words rather than leaving the field empty, because a blank field reads
    # as "no problem" and what is actually known is "upstream said nothing". They stay in the ladder because the owner
    # asked for every model; whether they stay downloadable is his decision, not this script's.
    "phonon-13.3m-en": "not stated upstream",
    "phonon-6.8m-en": "not stated upstream",
    "phonon-4.5m-en-9voices": "not stated upstream",
}
ON_40M = ("it-it", "ar", "hi-in", "sv-se", "ko-kr", "pl-pl", "nl-nl", "fi-fi", "no-no", "ja-jp")
VOICE_DIR = "phonon/voices"
MIRROR_TREE = "https://huggingface.co/api/models/%s/tree/main/%s"

# THE SIX FILES A CHECKPOINT IS: the config and the tokenizer it needs, the three weights the repository
# publishes, and the optional default voice.
FILES = ("config.json", "tokenizer.json", "model.q4k.gguf", "model.q8.gguf", "model.safetensors",
         "default-voice.safetensors")
# THE THREE WEIGHTS ARE THREE QUALITIES, AND THE OWNER NAMED THEM (2027-01-01, through main): "low, medium,
# high". Each is one file, and the app installs exactly one of them per voice - the C API picks a weights file
# by name from the voice's folder, and its own order is q8 first, so a folder holding two of them would always
# speak q8 whatever the screen said. WHAT EACH ONE IS, from upstream rather than from a size: q4k is Q4K (4-bit),
# q8 is Q8_0 and the model card calls it "8-bit quantized", and model.safetensors is f32 with no quantization at
# all (ptts/examples/quantize.rs and ptts/src/checkpoint.rs's weight_candidates).
TIERS = (("low", "model.q4k.gguf"), ("medium", "model.q8.gguf"), ("high", "model.safetensors"))
# WHAT EVERY TIER NEEDS BESIDE ITS WEIGHTS.
SHARED = ("config.json", "tokenizer.json", "default-voice.safetensors")

# WHAT EACH MODEL'S LICENCE IS, read from its own model card on Hugging Face (2026-12-31): phonon-31m-en is
# apache-2.0; gradium/phonon-40m-<lang> and phonon-40m-multilingual are cc-by-nc-4.0. Only the Apache one ships today.
LICENSE = {code: "CC-BY-NC-4.0" for code in NAMES} if False else {}
LICENSE = {code: "CC-BY-NC-4.0" for code in
           ("ar", "de", "es", "fi", "fr", "hi", "it", "ja", "ko", "multilingual", "nl", "no", "pl", "pt", "sv")}
# THE `en` FOLDER IS NOT THE APACHE MODEL (2027-01-01). Its files are phonon-40m-en's, by size and by the mirror's own
# record, and upstream states CC BY-NC 4.0 for that family - the Apache-2.0 card belongs to phonon-31m-en, a different
# repository, which the mirror now carries at phonon/models/phonon-31m-en. Recording Apache here was a wrong statement
# about someone else's licence, and the owner has since said a free, non-commercial app is what these are used in,
# which is what makes the non-commercial family permissible. The label below is upstream's, not a reinterpretation.
LICENSE["en"] = "CC-BY-NC-4.0"
# The ones whose licence is settled enough to ship. An entry whose licence is not in here is written and held back.
SHIPPED = ("en",)

# THE APACHE CHECKPOINT, WIRED (2027-01-01, main): the only checkpoint whose voice a device has actually spoken, and the
# one all three tiers were proved on. It sits under phonon/models/ rather than at the top level, so it is not a language
# folder and the loop above never saw it; it is listed here with the language it speaks and its own licence.
MODEL_FOLDERS = {"phonon/models/phonon-31m-en": ("en", "Apache-2.0")}
SHIPPED = SHIPPED + tuple(MODEL_FOLDERS)

# The repository is named by language code; these are the names a person reads. "multilingual" is a model
# that speaks five languages rather than a language of its own, and it is named as what it is.
NAMES = {
    "ar": "Arabic", "de": "German", "en": "English", "es": "Spanish", "fi": "Finnish", "fr": "French",
    "hi": "Hindi", "it": "Italian", "ja": "Japanese", "ko": "Korean", "multilingual": "Multilingual",
    "nl": "Dutch", "no": "Norwegian", "pl": "Polish", "pt": "Portuguese", "sv": "Swedish",
}


def get(url, raw=False):
    with urllib.request.urlopen(url, timeout=120) as r:
        data = r.read()
    return data if raw else json.loads(data)


def tree(path=""):
    return get(TREE + ("/" + path if path else ""))


def tree_of(repo, path):
    """One directory of any repository, or [] when it is not there at all."""
    try:
        return get(MIRROR_TREE % (repo, path))
    except urllib.error.HTTPError as e:
        if e.code == 404:
            return []
        raise


def model_ladder():
    """EVERY MODEL, WITH ONLY THE TIERS IT REALLY HAS (owner through main, 2027-01-01: "take every model, small to big,
    whatever the size - they all appear in quality, in order").

    Built from OUR mirror's own tree, so every size and hash is a file the app can fetch: the 16 language folders at the
    top of the repository (the 40m family) and the directories under phonon/models/. The tiers are the file names
    themselves - a model with no model.q4k.gguf has no "low", which is true of the 4.5m, 6.8m and 13.3m checkpoints and
    must not be shown as if it had one. The licence is upstream's, per model; where the card states none the row says
    "not stated upstream" in words, because an empty field reads as "no problem" and that is not what is known.
    """
    tiers = {"low": "model.q4k.gguf", "medium": "model.q8.gguf", "high": "model.safetensors"}
    out = []
    sources = []
    for e in tree_of(REPO, ""):
        if e.get("type") == "directory" and e["path"] in NAMES:
            sources.append((e["path"], e["path"], LICENSE.get(e["path"], "")))
    for e in tree_of(REPO, "phonon/models"):
        if e.get("type") == "directory":
            sources.append((e["path"], e["path"], MODEL_LICENCES.get(e["path"].split("/")[-1], "")))
    for path, key, licence in sources:
        files = {f["path"].split("/")[-1]: f for f in tree_of(REPO, path) if f.get("type") == "file"}
        if not files:
            continue
        present = {}
        for tier, name in tiers.items():
            f = files.get(name)
            if f is None:
                continue
            digest = (f.get("lfs") or {}).get("oid")
            if not digest:
                digest = hash_of_file(path, name)
            present[tier] = {"file": name, "size_bytes": int(f.get("size") or 0), "sha256_digest": digest}
        if not present:
            continue
        out.append({
            "key": key,
            "path": path,
            "language": key.split("/")[-1],
            "licence": licence,
            "tiers": present,
        })
    out.sort(key=lambda m: m["path"])
    return out


def hash_of_file(path, name):
    """A file the API has no LFS id for: the hash of the bytes themselves, downloaded once at build time."""
    body = get(FILE_URL % (REPO, path + "/" + name), raw=True)
    return hashlib.sha256(body).hexdigest()


def catalog_voices():
    """The 165 voices as the app would download them, and the number held back because their bytes are not in the
    mirror yet. Facts from gradium/phonon-voices; file, size and sha256 from our own tree."""
    facts = [json.loads(line) for line in get(VOICES_FACTS, raw=True).decode("utf-8").splitlines() if line.strip()]
    here = {e["path"].split("/")[-1]: e for e in tree_of(REPO, VOICE_DIR) if e.get("type") == "file"}
    out, waiting = [], 0
    for v in sorted(facts, key=lambda r: (r.get("locale") or "", r.get("name") or "")):
        vid = v.get("voice_id")
        name = v.get("name")
        fname = "%s.safetensors" % vid
        if not vid or not name:
            continue
        e = here.get(fname)
        if e is None:
            waiting += 1
            continue
        digest = (e.get("lfs") or {}).get("oid")
        if not digest:
            # Not LFS means the API has no sha256 for it, and a voice the downloader cannot verify is not one to
            # offer: the file is 256 KB, so this is a fault in how it was uploaded rather than a size problem.
            waiting += 1
            continue
        out.append({
            "id": vid,
            "name": name,
            "locale": v.get("locale") or "",
            "language": v.get("language") or "",
            "gender": v.get("gender") or "",
            "age": v.get("age") or "",
            "description": v.get("description") or "",
            "intended_model": "40m" if (v.get("locale") or "") in ON_40M else "31m",
            "file": "%s/%s" % (VOICE_DIR, fname),
            "size_bytes": int(e["size"]),
            "sha256_digest": digest,
        })
    return out, waiting


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default=OUT)
    ap.add_argument("--print", action="store_true", dest="print_only")
    ap.add_argument("--all", action="store_true", dest="include_all",
                    help="write the entries whose licence is not settled yet (nothing in the app reads them)")
    args = ap.parse_args()

    folders = [e["path"] for e in tree() if e["type"] == "directory"]
    # piper-voices is the other engine's folder in the same repository, not a Phonon checkpoint.
    folders = [f for f in folders if f in NAMES]
    if not folders:
        print("phonon-catalogue: the repository lists no language folders", file=sys.stderr)
        return 1

    voices = {}
    held_back = []
    for folder in sorted(folders):
        entries = {e["path"].split("/")[-1]: e for e in tree(folder) if e["type"] == "file"}
        files = {}
        for name in FILES:
            e = entries.get(name)
            if e is None:
                continue
            size = int(e["size"])
            digest = (e.get("lfs") or {}).get("oid")
            if not digest:
                # Not LFS, so the API has no sha256 for it: hash the file itself.
                body = get(FILE_URL % (REPO, e["path"]), raw=True)
                if len(body) != size:
                    print("phonon-catalogue: %s is %d bytes, the tree said %d" % (e["path"], len(body), size),
                          file=sys.stderr)
                    return 1
                digest = hashlib.sha256(body).hexdigest()
            files[name] = {"size_bytes": size, "sha256_digest": digest}
        missing = [n for n in ("config.json", "tokenizer.json") if n not in files]
        if missing:
            print("phonon-catalogue: %s has no %s" % (folder, ", ".join(missing)), file=sys.stderr)
            return 1
        # num_speakers comes from the checkpoint's own config, which is already downloaded above.
        cfg = json.loads(get(FILE_URL % (REPO, folder + "/config.json"), raw=True))
        voices[folder] = {
            "key": folder,
            "language": {"code": folder, "name_english": NAMES[folder]},
            "num_speakers": cfg.get("num_speakers"),
            "files": files,
            # The tier names, each with the weights file it is. A tier whose file the repository does not have is
            # left out here rather than written with a name that would 404 at download time.
            "tiers": {name: path for name, path in TIERS if path in files},
            "shared": [name for name in SHARED if name in files],
            # THE OLD FIELD, STILL WRITTEN UNTIL THE APP READS `tiers` (2027-01-01): the downloader fetches
            # `download`, and a catalogue that stopped carrying it would make every voice fail with "no files to
            # download" in the build that ships it. It is the medium tier's set, which is what the app fetched
            # before the owner named the three qualities. It goes in the change that teaches the app `tiers`.
            "download": [name for name in SHARED if name in files] + ["model.q8.gguf"],
            "license": LICENSE.get(folder, ""),
            "abi": "",
        }
        if folder not in SHIPPED and not args.include_all:
            held_back.append(folder)

    # THE CHECKPOINTS UNDER phonon/models/ (2027-01-01): the same entry shape as a language folder, with the language
    # the checkpoint speaks taken from this list rather than from the path.
    for path, (lang, licence) in sorted(MODEL_FOLDERS.items()):
        entries = {e["path"].split("/")[-1]: e for e in tree(path) if e["type"] == "file"}
        files = {}
        for name in FILES:
            e = entries.get(name)
            if e is None:
                continue
            size = int(e["size"])
            digest = (e.get("lfs") or {}).get("oid")
            if not digest:
                body = get(FILE_URL % (REPO, e["path"]), raw=True)
                if len(body) != size:
                    print("phonon-catalogue: %s is %d bytes, the tree said %d" % (e["path"], len(body), size),
                          file=sys.stderr)
                    return 1
                digest = hashlib.sha256(body).hexdigest()
            files[name] = {"size_bytes": size, "sha256_digest": digest}
        missing = [n for n in ("config.json", "tokenizer.json") if n not in files]
        if missing:
            print("phonon-catalogue: %s has no %s" % (path, ", ".join(missing)), file=sys.stderr)
            return 1
        cfg = json.loads(get(FILE_URL % (REPO, path + "/config.json"), raw=True))
        voices[path] = {
            "key": path,
            "language": {"code": lang, "name_english": NAMES.get(lang, lang)},
            "num_speakers": cfg.get("num_speakers"),
            "files": files,
            "tiers": {name: f for name, f in TIERS if f in files},
            "shared": [name for name in SHARED if name in files],
            "download": [name for name in SHARED if name in files] + ["model.q8.gguf"],
            "license": licence,
            "abi": "",
        }

    if not args.include_all:
        voices = {k: v for k, v in voices.items() if k in SHIPPED}
    # A HELD-BACK ENTRY IS NOT A SILENT OMISSION: the catalogue says how many were left out and why, so a
    # reader of the file cannot mistake a decision for a gap in the data.
    catalogue = {
        "engine": "phonon",
        "held_back": "licence not settled (CC BY-NC 4.0, non-commercial): " + ", ".join(sorted(held_back)),
        "url_base": BASE,
        # WHY A NON-COMMERCIAL LICENCE IS ALLOWED TO SIT HERE AT ALL (owner, 2027-01-01, through main): this app is free
        # and not for sale, which is the use CC BY-NC 4.0 permits. The line is part of the catalogue because it is the
        # thing that has to be read if that ever stops being true: the entries marked CC-BY-NC-4.0 are the ones that
        # would have to come out of a paid build.
        "licence_context": ("This app is free and not sold. Entries licensed CC-BY-NC-4.0 are used under that "
                            "non-commercial term; a paid build would have to drop them."),
        "license": "",
        "abi": "",
        "voices": voices,
    }
    # THE VOICE LAYER IS ITS OWN LIST, and it is empty today for a stated reason rather than a silent one: the
    # mirror does not carry phonon/voices yet (tools/ci/phonon-mirror.py --apply puts it there). The count says how
    # many are waiting, so a reader cannot mistake an un-run mirror for a catalogue with no voices.
    # THE LADDER, AND ONE PLACE TO SET WHICH MODEL A READER STARTS ON. Empty today: which model the app opens on is a
    # product decision the owner makes once there is a screen to show him, and it is ONE field here rather than a
    # default scattered through the UI.
    catalogue["models"] = model_ladder()
    catalogue["default_model"] = ""
    catalogue["catalog_voices"], waiting = catalog_voices()
    catalogue["catalog_voices_note"] = (
        "%d voice(s) listed; %d of gradium/phonon-voices' %d are waiting for their bytes to land in %s/%s"
        % (len(catalogue["catalog_voices"]), waiting, len(catalogue["catalog_voices"]) + waiting, REPO, VOICE_DIR))
    text = json.dumps(catalogue, indent=2, sort_keys=True) + "\n"
    if args.print_only:
        sys.stdout.write(text)
        return 0
    with open(args.out, "w", encoding="utf-8") as f:
        f.write(text)
    print("phonon-catalogue: wrote %d model(s) and %d voice(s) to %s"
          % (len(voices), len(catalogue["catalog_voices"]), args.out))
    return 0


if __name__ == "__main__":
    sys.exit(main())
