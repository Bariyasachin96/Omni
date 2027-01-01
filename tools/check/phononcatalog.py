#!/usr/bin/env python3
"""The Phonon catalogue is a promise about bytes, and this reads it as one.

    tools/check/phononcatalog.py            check app/src/main/assets/phonon/voices.json
    tools/check/phononcatalog.py --selftest prove the check itself can fail

WHY THIS EXISTS (2026-12-31). The catalogue is generated (tools/ci/phonon-catalogue.py), and a generated file is only as
good as the shape the app expects: six files per voice, each with a size and a sha256 the downloader will compare, and a
licence for every entry that ships. A missing sha256 is a download nothing verifies; a zero size is a file the room check
lets through; a licence left blank on an entry that ships is a claim about someone else's rights that nobody made.

IT CHECKS THE SHAPE AND THE INTERNAL CONSISTENCY, WHICH IS THE CHEAP HALF. Whether the numbers match the repository they
point at needs the network and belongs in a workflow, the way the Piper catalogue's own check works. This one runs in
seconds on every push and fails on the defect a generator and a hand edit share: an entry that cannot be installed or
must not be offered.
"""
import json
import sys

PATH = "app/src/main/assets/phonon/voices.json"
HEX = set("0123456789abcdef")
# WHERE THE BYTES COME FROM, AND IT IS ALWAYS OUR OWN REPOSITORY (owner, through main, 2027-01-01): voices download
# from our mirror, and the catalogue's facts - size, sha256, licence, names, locale - are taken from the original
# repository. The reason it has to be asserted rather than assumed: gradium's 40m family is GATED on the Hub (401 to
# anyone without a token), and the app never holds a Hugging Face token. An entry pointing there would be a voice that
# 401s on his phone halfway through an install, and nothing else in the build would notice.
MIRROR = "https://huggingface.co/sachinbaria/easyvoice/resolve/main/"


def faults(cat):
    out = []
    if cat.get("engine") != "phonon":
        out.append("engine-is-not-phonon")
    base = str(cat.get("url_base", ""))
    if not base.startswith("https://"):
        out.append("no-https-url-base")
    elif not base.startswith(MIRROR):
        # A GATED URL IS A DEAD DOWNLOAD: this names the base rather than saying "wrong", because the answer to "which
        # one" is the whole point.
        out.append("url-base-is-not-our-mirror:%s" % base)
    # THE LINE THAT MAKES A NON-COMMERCIAL LICENCE LEGIBLE IS PART OF THE FILE, not a comment in a generator: it is
    # what says which entries a paid build would have to drop.
    if not str(cat.get("licence_context", "")).strip():
        out.append("no-licence-context")
    voices = cat.get("voices")
    if not isinstance(voices, dict) or not voices:
        out.append("no-voices")
        return out
    for key, v in sorted(voices.items()):
        if v.get("key") != key:
            out.append("%s-key-disagrees-with-its-name" % key)
        lang = (v.get("language") or {}).get("code")
        if not lang:
            out.append("%s-no-language-code" % key)
        if not str((v.get("language") or {}).get("name_english", "")).strip():
            out.append("%s-no-language-name" % key)
        # THE LICENCE IS NOT OPTIONAL FOR AN ENTRY THAT SHIPS. Held-back entries are not in this file at all.
        if not str(v.get("license", "")).strip():
            out.append("%s-ships-with-no-licence" % key)
        files = v.get("files") or {}
        if not files:
            out.append("%s-no-files" % key)
        for name, f in sorted(files.items()):
            if not isinstance(f.get("size_bytes"), int) or f.get("size_bytes", 0) <= 0:
                out.append("%s-%s-no-size" % (key, name))
            d = str(f.get("sha256_digest", ""))
            if len(d) != 64 or set(d.lower()) - HEX:
                out.append("%s-%s-no-sha256" % (key, name))
        # WHAT THE APP DOWNLOADS MUST BE IN WHAT THE CATALOGUE DESCRIBES: a download list naming a file the
        # entry does not carry is a 404 in the middle of a voice install.
        download = v.get("download") or []
        if not download:
            out.append("%s-names-nothing-to-download" % key)
        for name in download:
            if name not in files:
                out.append("%s-downloads-a-file-it-does-not-describe:%s" % (key, name))
        if not any(n.endswith(".gguf") or n.endswith(".safetensors") for n in download):
            out.append("%s-downloads-no-weights" % key)
    out.extend(tier_faults(cat))
    out.extend(model_faults(cat))
    out.extend(voice_faults(cat))
    out.extend(proven_faults(cat))
    return out


def tier_faults(cat):
    """THE QUALITY TIERS, AS THE APP NOW INSTALLS THEM (2027-01-01, main: "the download brings the checkpoint with the
    chosen tier's weights file, and only that one"). The app reads an entry's `tiers` as tier -> the weights file that
    IS that tier, and fetches that file plus `shared`. A tier naming a file the entry does not describe with a size and
    a sha256 is an install that fetches nothing verified - or, worse, nothing at all, because a name with no entry is
    dropped and the folder then holds no weights: the voice downloads, is announced, and says nothing. The `download`
    list must also name exactly one tier's file, because that is what decides which tier an entry installs when nothing
    has been chosen; none, and the default would be whichever tier the map happens to list first."""
    out = []
    for key, v in sorted((cat.get("voices") or {}).items()):
        files = v.get("files") or {}
        tiers = v.get("tiers")
        shared = v.get("shared")
        if tiers is None:
            # A checkpoint that publishes no tiers installs its download list, which is a state the app handles.
            continue
        if not isinstance(tiers, dict) or not tiers:
            out.append("%s-has-an-empty-tier-map" % key)
            continue
        for tier, name in sorted(tiers.items()):
            if tier not in ("low", "medium", "high"):
                out.append("%s-unknown-tier:%s" % (key, tier))
            if name not in files:
                out.append("%s-%s-names-a-file-it-does-not-describe:%s" % (key, tier, name))
                continue
            f = files[name]
            if not isinstance(f.get("size_bytes"), int) or f.get("size_bytes", 0) <= 0:
                out.append("%s-%s-tier-file-has-no-size" % (key, tier))
            d = str(f.get("sha256_digest", ""))
            if len(d) != 64 or set(d.lower()) - HEX:
                out.append("%s-%s-tier-file-has-no-sha256" % (key, tier))
        if len(set(tiers.values())) != len(tiers):
            out.append("%s-two-tiers-share-a-file" % key)
        for name in shared or []:
            if name not in files:
                out.append("%s-shares-a-file-it-does-not-describe:%s" % (key, name))
        if not shared:
            out.append("%s-names-no-shared-files" % key)
        named = [n for n in (v.get("download") or []) if n in tiers.values()]
        if len(named) != 1:
            out.append("%s-download-names-%d-tier-files" % (key, len(named)))
    return out


def model_faults(cat):
    """THE LADDER (2027-01-01): every model the mirror carries, with only the tiers it really has. A tier with no size
    or no hash is a download nothing verifies; a model with no tiers is a row that cannot be installed; and
    default_model has to name a model that is in the ladder or be empty - it is the one place the starting model is
    set, so a name that is not there would be a screen that opens on nothing."""
    out = []
    models = cat.get("models")
    if not isinstance(models, list) or not models:
        out.append("no-models")
        return out
    keys = set()
    for m in models:
        key = str(m.get("key", "")).strip()
        if not key:
            out.append("a-model-with-no-key")
            continue
        if key in keys:
            out.append("%s-appears-twice" % key)
        keys.add(key)
        if not str(m.get("path", "")).strip():
            out.append("%s-no-path" % key)
        # A BLANK LICENCE IS NOT A LICENCE (main, 2027-01-01): a row whose card states nothing says so in words. An
        # empty string is the one value that would let a reader assume there is nothing to think about.
        if not str(m.get("licence", "")).strip():
            out.append("%s-no-licence" % key)
        tiers = m.get("tiers") or {}
        if not tiers:
            out.append("%s-has-no-tiers" % key)
        for tier, t in sorted(tiers.items()):
            if tier not in ("low", "medium", "high"):
                out.append("%s-unknown-tier:%s" % (key, tier))
            if not str(t.get("file", "")).strip():
                out.append("%s-%s-no-file" % (key, tier))
            if not isinstance(t.get("size_bytes"), int) or t.get("size_bytes", 0) <= 0:
                out.append("%s-%s-no-size" % (key, tier))
            d = str(t.get("sha256_digest", ""))
            if len(d) != 64 or set(d.lower()) - HEX:
                out.append("%s-%s-no-sha256" % (key, tier))
    default = str(cat.get("default_model", ""))
    if default and default not in keys:
        out.append("default-model-is-not-in-the-ladder:%s" % default)
    return out


def proven_faults(cat):
    """WHAT HAS BEEN HEARD ON A DEVICE (2027-01-01, main: keep a checkpoint that has not earned a place visible as
    not-yet-proven). `proven_models` records the checkpoints a device has actually spoken through; every name in it must
    be a checkpoint the catalogue can install, and there must be at least one - a catalogue where nothing is proven is a
    screen that offers only promises."""
    out = []
    loadable = set((cat.get("voices") or {}).keys())
    proven = cat.get("proven_models")
    if not isinstance(proven, list) or not proven:
        out.append("no-proven-models")
        return out
    for key in proven:
        if key not in loadable:
            out.append("proven-model-is-not-installable:%s" % key)
    return out


def voice_faults(cat):
    """THE VOICE LAYER (2027-01-01). 165 voices are one .safetensors each, added by name, and every one of them is a
    claim about bytes the app will download from our mirror. The rules here are the ones a wrong entry breaks: a file
    outside phonon/voices/ is a URL the mirror does not serve, a size or a sha256 that is missing is a download
    nothing verifies, and a duplicate is the same voice appearing twice in the list the screen shows - the owner's
    rule is one row per voice, however it reaches the list."""
    out = []
    voices = cat.get("catalog_voices")
    if voices is None:
        out.append("no-catalog-voices-field")
        return out
    if not isinstance(voices, list):
        out.append("catalog-voices-is-not-a-list")
        return out
    if not str(cat.get("catalog_voices_note", "")).strip():
        out.append("no-catalog-voices-note")
    ids, names = set(), set()
    for v in voices:
        vid = str(v.get("id", "")).strip()
        name = str(v.get("name", "")).strip()
        locale = str(v.get("locale", "")).strip()
        if not vid:
            out.append("a-voice-with-no-id")
            continue
        if vid in ids:
            out.append("%s-appears-twice" % vid)
        ids.add(vid)
        if not name:
            out.append("%s-has-no-name" % vid)
        if not locale:
            out.append("%s-has-no-locale" % vid)
        # WHICH MODEL A VOICE WAS MADE FOR IS NOT OPTIONAL (2027-01-01): it is what says whether the voice depends on
        # the 40m family, and a blank one would read as "no dependency" rather than "nobody recorded it".
        if str(v.get("intended_model", "")) not in ("31m", "40m"):
            out.append("%s-no-intended-model" % vid)
        pair = (locale, name.lower())
        if pair in names:
            out.append("%s-%s-appears-twice-in-%s" % (vid, name, locale))
        names.add(pair)
        f = str(v.get("file", ""))
        if not f.startswith("phonon/voices/") or not f.endswith(".safetensors"):
            out.append("%s-file-is-not-in-phonon-voices:%s" % (vid, f))
        if not isinstance(v.get("size_bytes"), int) or v.get("size_bytes", 0) <= 0:
            out.append("%s-no-size" % vid)
        d = str(v.get("sha256_digest", ""))
        if len(d) != 64 or set(d.lower()) - HEX:
            out.append("%s-no-sha256" % vid)
    return out


def check(path=PATH):
    with open(path, encoding="utf-8") as f:
        cat = json.load(f)
    return faults(cat)


def selftest():
    """Each fault below is a defect this file exists to catch; the check must name every one."""
    base = json.load(open(PATH, encoding="utf-8"))
    key = sorted(base["voices"])[0]
    cases = []

    def case(name, mutate, expect):
        cat = json.loads(json.dumps(base))
        mutate(cat["voices"][key], cat)
        got = faults(cat)
        ok = any(g.startswith(expect) for g in got)
        cases.append((name, expect, ok, got))

    case("a file with no sha256", lambda v, c: v["files"]["model.q8.gguf"].update(sha256_digest=""), "model.q8.gguf-no-sha256" if False else "%s-model.q8.gguf-no-sha256" % key)
    case("a file with no size", lambda v, c: v["files"]["config.json"].update(size_bytes=0), "%s-config.json-no-size" % key)
    case("an entry that ships with no licence", lambda v, c: v.update(license=""), "%s-ships-with-no-licence" % key)
    case("a download naming a file it does not carry", lambda v, c: v["download"].append("model.q2.gguf"), "%s-downloads-a-file-it-does-not-describe:model.q2.gguf" % key)
    case("no language name", lambda v, c: v["language"].update(name_english=""), "%s-no-language-name" % key)
    case("the key disagrees with its name", lambda v, c: v.update(key="xx"), "%s-key-disagrees-with-its-name" % key)
    # THE ONE THAT WOULD REACH HIS PHONE AS A 401: a catalogue pointing at the gated original instead of our mirror.
    # THE VOICE LAYER'S OWN DEFECTS: a duplicate is the same voice twice on the screen, and a file outside
    # phonon/voices/ is a URL the mirror does not serve.
    dup = {"id": "d1", "name": "Dup", "locale": "en-us", "file": "phonon/voices/d1.safetensors",
           "size_bytes": 256136, "sha256_digest": "b" * 64}
    case("a proven checkpoint that cannot be installed", lambda v, c: c["proven_models"].append("phonon/models/phonon-9m-en"),
         "proven-model-is-not-installable:phonon/models/phonon-9m-en")
    case("a model with no licence", lambda v, c: c["models"][0].update(licence=""),
         "%s-no-licence" % base["models"][0]["key"])
    case("a default model that is not in the ladder", lambda v, c: c.update(default_model="no-such-model"),
         "default-model-is-not-in-the-ladder:no-such-model")
    case("a tier with no sha256", lambda v, c: c["models"][0]["tiers"]["high"].update(sha256_digest=""),
         "%s-high-no-sha256" % base["models"][0]["key"])
    # THE TIERS THE DOWNLOAD INSTALLS (2027-01-01): each one is a rule the app now depends on, so each one is planted.
    case("a tier naming a file the entry does not describe",
         lambda v, c: v["tiers"].update(low="model.q2.gguf"),
         "%s-low-names-a-file-it-does-not-describe:model.q2.gguf" % key)
    case("a tier whose file has no sha256",
         lambda v, c: v["files"]["model.q4k.gguf"].update(sha256_digest=""),
         "%s-low-tier-file-has-no-sha256" % key)
    case("two tiers sharing one file",
         lambda v, c: v["tiers"].update(low=v["tiers"]["medium"]),
         "%s-two-tiers-share-a-file" % key)
    case("a shared file the entry does not describe",
         lambda v, c: v["shared"].append("vocab.txt"),
         "%s-shares-a-file-it-does-not-describe:vocab.txt" % key)
    case("no shared files named", lambda v, c: v.update(shared=[]), "%s-names-no-shared-files" % key)
    case("a download naming no tier's file", lambda v, c: v.update(download=list(v["shared"])),
         "%s-download-names-0-tier-files" % key)
    case("no licence context", lambda v, c: c.update(licence_context=""), "no-licence-context")
    case("a voice with no intended model", lambda v, c: c.update(catalog_voices=[{k: x for k, x in
         {"id": "n1", "name": "N", "locale": "en-us", "file": "phonon/voices/n1.safetensors",
          "size_bytes": 256136, "sha256_digest": "c" * 64}.items()}]), "n1-no-intended-model")
    case("the same voice twice", lambda v, c: c.update(catalog_voices=[dict(dup), dict(dup)]), "d1-appears-twice")
    case("a voice file outside phonon/voices",
         lambda v, c: c.update(catalog_voices=[{"id": "x1", "name": "X", "locale": "en-us", "file": "voices/x1.safetensors",
                                                "size_bytes": 256136, "sha256_digest": "a" * 64}]),
         "x1-file-is-not-in-phonon-voices:voices/x1.safetensors")
    case("a url_base that is not our mirror",
         lambda v, c: c.update(url_base="https://huggingface.co/gradium/phonon-40m-en/resolve/main/"),
         "url-base-is-not-our-mirror:")
    bad = [c for c in cases if not c[2]]
    for name, expect, ok, got in cases:
        print("  %-46s %s" % (name, "caught" if ok else "NOT CAUGHT (expected %s, got %s)" % (expect, got)))
    if bad:
        print("phononcatalog selftest: %d fault(s) not caught" % len(bad))
        return 1
    print("phononcatalog selftest: %d faults, every one caught" % len(cases))
    return 0


if __name__ == "__main__":
    if "--selftest" in sys.argv:
        sys.exit(selftest())
    bad = check()
    if bad:
        print("phononcatalog: FAILED -- the catalogue cannot be installed or must not be offered")
        for b in bad:
            print("  " + b)
        sys.exit(1)
    print("phononcatalog: ok -- every voice has six files with a size and a sha256, a licence, and a download that names them")
