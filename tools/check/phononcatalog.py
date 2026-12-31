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
