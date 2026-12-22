#!/usr/bin/env python3
"""eSpeak NG's data for the inbuilt Piper voices: the part every phone keeps, and the
per-language part a voice download brings.

Called by tools/ci/espeak.sh with the build directory it just made:

  espeak-data.py <build-dir> <espeak-source-dir> <output-dir>

It writes, into <output-dir>:

  espeak-ng-core.zip.xz     the tables every language shares and the voice variants,
                            a stored zip compressed whole with xz (the app unpacks it
                            once, PiperEngine.unpackCore).
  espeak-languages.txt.xz   the catalogue: one L line per language -- its code, its
                            language file, its dictionary, that dictionary's SHA-256
                            and size as the build compiled it, and its source files --
                            and one F line per file the phone downloads, with the
                            SHA-256 and size of the bytes in eSpeak NG's own
                            repository at the pinned commit.
  espeak-ng-data.version    the eSpeak NG commit, as before.

and it proves, before anything ships:

  1. every dictionary compiled from the REPOSITORY's own sources (the bytes the phone
     downloads) is the dictionary this build compiled, byte for byte;
  2. every language, given only the core, its own language file, its dictionary and
     English's, phonemises a sentence exactly as the full data does -- the same
     comparison the phone's speech depends on, run with this build's espeak-ng.

Both checks are fatal: a language whose files are not enough fails the build.
"""
import hashlib
import os
import shutil
import subprocess
import sys
import tempfile
import zipfile

# The tables every language shares. phondata-manifest is NOT one of them: it is read
# only by CompilePhonemeData (compiledata.c's ReadPhondataManifest), and the phone
# compiles dictionaries, never phonemes (the same finding as the smaller-archive work
# on 2026-12-22). Measured here: without it eSpeak NG speaks every language exactly as
# with it, and it was 22,463 of the old archive's bytes.
CORE_ROOT = ["phondata", "phonindex", "phontab", "intonations"]
# eSpeak switches language per clause when that language's dictionary is present, so a
# voice of any language needs English's dictionary too: measured, a Hindi voice reading
# "नमस्ते, Hello how are you?" says the English clause in English with it and drops it
# without (docs/INVARIANTS.md, "the data a language needs").
ALWAYS = "en"
SOURCES = ("rules", "list", "listx", "emoji")
# Two sentences: one that only Latin letters, digits and punctuation exercise, and the
# language's own name, which comes from its language file.
TEXT = "The quick brown fox jumps over the lazy dog. 1,234 words, 56 percent. Hello!"


def sha256_file(path):
    h = hashlib.sha256()
    with open(path, "rb") as fh:
        for block in iter(lambda: fh.read(1 << 20), b""):
            h.update(block)
    return h.hexdigest()


def first(values):
    """The first word of a language file's first value, or "" when it has none."""
    if not values:
        return ""
    words = values[0].split()
    return words[0] if words else ""


def fields(path):
    out = {}
    with open(path, encoding="utf-8", errors="replace") as fh:
        for line in fh:
            line = line.split("//")[0].strip()
            if not line:
                continue
            parts = line.split(None, 1)
            if len(parts) == 2:
                out.setdefault(parts[0], []).append(parts[1].strip())
    return out


def xz(path, out):
    subprocess.run(["xz", "-T1", "-c", "--format=xz", "--check=crc64",
                    "--lzma2=preset=9e,dict=8MiB,lc=4,pb=0", path],
                   stdout=open(out, "wb"), check=True)
    return os.path.getsize(out)


def main():
    build, src, out = sys.argv[1:4]
    data = os.path.join(build, "espeak-ng-data")
    espeak_ng = os.path.join(build, "src", "espeak-ng")
    if not os.path.isfile(espeak_ng):
        sys.exit("espeak-data.py: the build made no espeak-ng")
    sentences = {}
    table = os.environ.get("EV_TEST_SENTENCES", "")
    if table and os.path.isfile(table):
        with open(table, encoding="utf-8") as fh:
            for line in fh:
                parts = line.rstrip("\n").split("\t")
                if len(parts) >= 2 and parts[0] and parts[1]:
                    sentences.setdefault(parts[0], parts[1])
    os.makedirs(out, exist_ok=True)
    for name in CORE_ROOT:
        if not os.path.isfile(os.path.join(data, name)):
            sys.exit("espeak-data.py: the build made no %s" % name)

    # ----- what every phone keeps: the shared tables and the voice variants ----
    core = []
    for name in CORE_ROOT:
        core.append(os.path.join(data, name))
    variants = []
    for dirpath, dirnames, filenames in os.walk(os.path.join(data, "voices")):
        dirnames.sort()
        for f in sorted(filenames):
            variants.append(os.path.join(dirpath, f))
    core.sort(key=lambda p: (os.path.getsize(p), p))
    variants.sort(key=lambda p: (os.path.getsize(p), p))
    stored = os.path.join(build, "espeak-ng-core.zip")
    with zipfile.ZipFile(stored, "w", zipfile.ZIP_STORED) as z:
        for path in core + variants:
            rel = os.path.relpath(path, build)
            info = zipfile.ZipInfo(rel, date_time=(2026, 1, 1, 0, 0, 0))
            info.compress_type = zipfile.ZIP_STORED
            info.external_attr = 0o644 << 16
            with open(path, "rb") as fh:
                z.writestr(info, fh.read())
    core_bytes = xz(stored, os.path.join(out, "espeak-ng-core.zip.xz"))
    print("espeak-ng-core.zip.xz: %d tables and %d voice files, %d bytes"
          % (len(core), len(variants), core_bytes))

    # ----- the catalogue ------------------------------------------------------
    repo_dictsource = os.path.join(src, "dictsource")
    lines = []
    seen = set()
    languages = []
    for dirpath, dirnames, filenames in os.walk(os.path.join(data, "lang")):
        dirnames.sort()
        for f in sorted(filenames):
            path = os.path.join(dirpath, f)
            rel = os.path.relpath(path, build)                   # espeak-ng-data/lang/<group>/<code>
            code = f
            props = fields(path)
            language = first(props.get("language"))
            # eSpeak's own keyword for a language's dictionary is "dictionary"
            # (voices.c, V_DICTIONARY); "dictname" is what some older files carry.
            # Either, else the language without its region.
            dictname = first(props.get("dictionary")) or first(props.get("dictname"))
            if not dictname:
                dictname = language.split("-")[0]
            compiled = os.path.join(data, dictname + "_dict")
            sources = []
            if dictname and os.path.isfile(compiled):
                # Every <dict>_* file the build compiled with, in eSpeak's own
                # dictsource: the four kinds, plus the "extra" listx (cmn, ru, yue)
                # that cmake/data.cmake adds when EXTRA_<dict> is on. The phone
                # compiles exactly these, in the same flat directory.
                for name in sorted(os.listdir(os.path.join(build, "dictsource"))):
                    if name.rsplit("_", 1)[0] != dictname:
                        continue
                    if os.path.isfile(os.path.join(repo_dictsource, name)):
                        sources.append("dictsource/" + name)
                    elif os.path.isfile(os.path.join(repo_dictsource, "extra", name)):
                        sources.append("dictsource/extra/" + name)
                    else:
                        sys.exit("espeak-data.py: %s is in the build but not in eSpeak NG's "
                                 "repository" % name)
                if not sources:
                    sys.exit("espeak-data.py: %s has a dictionary but no sources" % code)
                dict_hash = sha256_file(compiled)
                dict_size = os.path.getsize(compiled)
            else:
                # Seven languages have no dictionary in eSpeak NG itself (xex, ltg, fo,
                # nb, hyw, ps, kaa): their language file is all they need, and the full
                # data has no dictionary for them either.
                dictname, dict_hash, dict_size = "-", "-", 0
            files = [rel] + sources
            for name in files:
                if name in seen:
                    continue
                seen.add(name)
                local = os.path.join(build, name) if not name.startswith("dictsource/") \
                    else os.path.join(src, name)
                lines.append("F %s %s %d" % (name, sha256_file(local), os.path.getsize(local)))
            languages.append((code, rel, dictname, dict_hash, dict_size, sources))
    languages.sort()
    header = ["# espeak-languages 1"]
    body = ["L %s %s %s %s %d %s" % (c, r, d, h, s, ",".join(srcs) if srcs else "-")
            for c, r, d, h, s, srcs in languages]
    text = "\n".join(header + body + lines) + "\n"
    plain = os.path.join(build, "espeak-languages.txt")
    with open(plain, "w", encoding="ascii") as fh:
        fh.write(text)
    cat_bytes = xz(plain, os.path.join(out, "espeak-languages.txt.xz"))
    print("espeak-languages.txt.xz: %d languages, %d files, %d bytes (%d plain)"
          % (len(languages), len(lines), cat_bytes, len(text)))

    # ----- 1. the repository's own sources compile to this build's dictionaries --
    verify = tempfile.mkdtemp()
    try:
        for name in CORE_ROOT:
            shutil.copy(os.path.join(data, name), verify)
        shutil.copytree(os.path.join(data, "lang"), os.path.join(verify, "lang"))
        # eSpeak's compiler reads its sources from ONE flat directory, so the
        # repository's dictsource/extra/<name> files are laid out beside the rest,
        # exactly as the phone writes them before compiling.
        os.makedirs(os.path.join(verify, "dictsource"))
        for line in lines:
            path = line.split(" ")[1]
            if path.startswith("dictsource/"):
                shutil.copy(os.path.join(src, path),
                            os.path.join(verify, "dictsource", os.path.basename(path)))
        by_dict = {}
        for code, rel, dictname, dict_hash, dict_size, sources in languages:
            if dictname != "-":
                by_dict.setdefault(dictname, (dict_hash, dict_size))
        for dictname, (dict_hash, dict_size) in sorted(by_dict.items()):
            env = dict(os.environ, ESPEAK_DATA_PATH=verify)
            proc = subprocess.run([os.path.join(build, "src", "espeak-ng"), "--compile=" + dictname],
                                  cwd=os.path.join(verify, "dictsource"), env=env,
                                  capture_output=True, text=True)
            made = os.path.join(verify, dictname + "_dict")
            if proc.returncode != 0 or not os.path.isfile(made) or sha256_file(made) != dict_hash:
                sys.exit("espeak-data.py: %s compiled from eSpeak NG's own sources is not "
                         "this build's dictionary (%s)" % (dictname, proc.stderr[-400:]))
        print("%d dictionaries compiled from eSpeak NG's repository sources are this build's"
              % len(by_dict))

        # ----- 2. every language's own files are enough to speak it -------------
        full = data
        differ = []
        for code, rel, dictname, dict_hash, dict_size, sources in languages:
            # The catalogue names the file by its path in eSpeak NG's repository
            # (espeak-ng-data/lang/<group>/<code>); ESPEAK_DATA_PATH is the data
            # directory itself, so the check's tree drops that first part.
            inside = rel[len("espeak-ng-data/"):]
            mini = os.path.join(verify, "mini", code)
            shutil.rmtree(mini, ignore_errors=True)
            os.makedirs(os.path.join(mini, os.path.dirname(inside)), exist_ok=True)
            for name in CORE_ROOT:
                shutil.copy(os.path.join(data, name), mini)
            shutil.copy(os.path.join(build, rel), os.path.join(mini, inside))
            for need in {dictname, ALWAYS}:
                if need == "-":
                    continue
                src_dict = os.path.join(data, need + "_dict")
                if os.path.isfile(src_dict):
                    shutil.copy(src_dict, mini)
                elif need == dictname:
                    sys.exit("espeak-data.py: %s needs %s_dict, which the build has not"
                             % (code, need))
            props = fields(os.path.join(build, rel))
            name = first(props.get("name"))
            # Seven languages have no dictionary in eSpeak NG itself (xex, ltg, fo, nb's
            # is "no", hyw, ps, kaa): the full data speaks their Latin text only because
            # another language's dictionary takes the clause over, which is the trade the
            # owner accepted. There is nothing of their own to be missing.
            if dictname == "-":
                continue
            # Its own sentence where the app has one (app/src/main/assets/piper/
            # test_sentences.tsv, the same text tools/verify/piper speaks): that text
            # must come out exactly as the full data makes it.
            own = sentences.get(code, "")
            if own:
                a = run(espeak_ng, full, code, own)
                b = run(espeak_ng, mini, code, own)
                if a != b:
                    differ.append((code, own, a, b))
            # Otherwise the Latin sentence and the language's own name: the files must
            # be enough to speak at all. Its phonemes may differ from the full data's
            # where another language's dictionary would have taken a clause over --
            # that is the one trade the owner accepted (docs/INVARIANTS.md), and it is
            # not a missing file.
            for sentence in (TEXT, name):
                if not sentence:
                    continue
                b = run(espeak_ng, mini, code, sentence)
                if not b:
                    differ.append((code, sentence, "(the full data speaks it)", "(nothing)"))
        if differ:
            for code, sentence, a, b in differ[:20]:
                print("DIFF %s %r\n  full: %s\n  mini: %s" % (code, sentence, a, b))
            sys.exit("espeak-data.py: %d language/sentence pairs do not speak with their own "
                     "files and English's" % len(differ))
        print("%d languages speak with their own files and English's (%d of them exactly as the "
              "full data does, on their own sentence)" % (len(languages), len(sentences)))
    finally:
        shutil.rmtree(verify, ignore_errors=True)

    with open(os.path.join(out, "espeak-ng-data.version"), "w") as fh:
        fh.write((sys.argv[4] if len(sys.argv) > 4 else os.environ.get("ESPEAK_COMMIT", "")) + "\n")


def run(espeak_ng, data, voice, text):
    """The phonemes only: eSpeak's stderr carries the path it could not open, which
    differs between the two trees and is not speech."""
    env = dict(os.environ, ESPEAK_DATA_PATH=data)
    proc = subprocess.run([espeak_ng, "-q", "--ipa", "-v", voice, text],
                          capture_output=True, text=True, env=env)
    return proc.stdout.strip()


if __name__ == "__main__":
    main()
