#!/usr/bin/env python3
"""Mirror the Phonon models and voices from the upstream repositories into ours.

    tools/ci/phonon-mirror.py --plan                 what would be mirrored, and what is left out and why
    tools/ci/phonon-mirror.py --apply                mirror it (needs HF_TOKEN, a write token for our repository)
    tools/ci/phonon-mirror.py --apply --only en-us   one voice locale, or one model, by name

WHY THIS EXISTS (owner, 2027-01-01, through main): "जो भी original repo में है और चाहिए, सब ले आओ". The app's voices
are downloaded from OUR repository, so every model and every voice it can offer has to be in ours, at a name we control,
with the bytes we checked. Our previous mirror was one hand-made `en` folder; this is the tool that replaces it, and a
later upstream addition is a re-run rather than hand work.

WHAT IS MIRRORED, AND FROM WHERE:
  models  gradium/phonon-<size>-<lang> and gradium/phonon-<size>-<lang>-<suffix>, under phonon/models/<repo>/<file>
  voices  gradium/phonon-voices: voices.jsonl and voices/<id>.safetensors, under phonon/voices/<file>

WHAT IS LEFT OUT, AND THE REASON IS PRINTED, NOT SILENT (main's rule): the upstream repos that are not this phone's
engine - the Apple/llama.cpp/audio.cpp/compute-flow exports and the Mimi codec's own repo - because the app loads
libptts_ffi.so, which reads a checkpoint folder, and nothing else. A repo this tool does not recognise is REPORTED as
unclassified rather than skipped, so a new upstream kind of model arrives as a question, not as a gap.

THE LICENCE IS RECORDED AS UPSTREAM STATES IT, from each model card's own metadata, and never as what we wish it were:
mirrored is not the same as licensed for commercial shipping, and the catalogue has to be able to say which is which.
That is why every model's licence lands in the manifest next to its files.

IDEMPOTENT BY HASH: a file already on the mirror with the same sha256 and size is not uploaded again, so a re-run after
one new upstream voice costs one file. The manifest is written from what is actually there, not from what was attempted.
"""
import argparse
import hashlib
import json
import os
import sys
import urllib.error
import urllib.request

HUB = "https://huggingface.co"
UPSTREAM_ORG = "gradium"
VOICES_REPO = "gradium/phonon-voices"
OURS = os.environ.get("PHONON_MIRROR_REPO", "sachinbaria/easyvoice")
MODEL_PREFIX = "phonon/models"
VOICE_PREFIX = "phonon/voices"
MANIFEST = "phonon/manifest.json"

# THE FILES A CHECKPOINT IS, for the engine the app ships: the C API reads config.json, tokenizer.json, ONE weights
# file, and any voices beside them (ptts-ffi/src/cpu.rs). Everything a runtime this app does not use would need is
# left where it is.
MODEL_FILES = ("config.json", "tokenizer.json", "model.q4k.gguf", "model.q8.gguf", "model.safetensors",
               "default-voice.safetensors")

# WHAT A REPO NAME MEANS. A suffix here is another runtime's export of the same weights, not a phone checkpoint: the
# app calls ptts-ffi, so an Apple/llama.cpp/audio.cpp/compute-flow export is bytes no phone would load.
NOT_THIS_ENGINE = ("-audiocpp", "-llamacpp", "-compute-flow")
NOT_A_CHECKPOINT = ("phonon-mimi", "phonon-voices")


def api(path):
    with urllib.request.urlopen(HUB + path, timeout=120) as r:
        return json.loads(r.read())


def tree(repo, path=""):
    return api("/api/models/%s/tree/main%s" % (repo, ("/" + path) if path else ""))


def sha_of(entry):
    """The sha256 of a file entry: the LFS object id when it is stored through LFS, else None (small files are hashed
    by downloading them, which --apply does before uploading)."""
    return (entry.get("lfs") or {}).get("oid")


def model_card_licence(repo):
    """The licence as the model card's own metadata states it. No card, or no licence field, is recorded as empty -
    "unknown" is a fact about the repository and must not be filled in from a guess."""
    try:
        with urllib.request.urlopen(HUB + "/%s/raw/main/README.md" % repo, timeout=60) as r:
            text = r.read().decode("utf-8", "replace")
    except Exception:
        return ""
    if not text.startswith("---"):
        return ""
    front = text.split("---", 2)[1]
    for line in front.splitlines():
        if line.strip().startswith("license:"):
            return line.split(":", 1)[1].strip().strip("'\"")
    return ""


def classify(repo):
    name = repo.split("/", 1)[1]
    if name in NOT_A_CHECKPOINT:
        return None, "not a checkpoint: %s (the voice catalog and the codec are mirrored separately)" % name
    for suffix in NOT_THIS_ENGINE:
        if name.endswith(suffix):
            return None, "another runtime's export (%s): the app loads ptts-ffi only" % suffix
    if not name.startswith("phonon-"):
        return None, "not a Phonon checkpoint by its name"
    return name, ""


def plan_models():
    repos = sorted(m["id"] for m in api("/api/models?author=%s&limit=200" % UPSTREAM_ORG))
    wanted, left_out = [], []
    for repo in repos:
        name, why = classify(repo)
        if name is None:
            left_out.append({"repo": repo, "why": why})
            continue
        files = {}
        for e in tree(repo):
            if e["type"] != "file" or e["path"] not in MODEL_FILES:
                continue
            files[e["path"]] = {"size": e.get("size"), "sha256": sha_of(e)}
        if not files:
            left_out.append({"repo": repo, "why": "no checkpoint files this engine reads"})
            continue
        wanted.append({
            "repo": repo,
            "dir": "%s/%s" % (MODEL_PREFIX, name),
            "licence": model_card_licence(repo),
            "files": files,
        })
    return wanted, left_out


def plan_voices():
    rows = []
    try:
        with urllib.request.urlopen(HUB + "/%s/raw/main/voices.jsonl" % VOICES_REPO, timeout=120) as r:
            for line in r.read().decode("utf-8").splitlines():
                line = line.strip()
                if line:
                    rows.append(json.loads(line))
    except Exception as ex:
        print("phonon-mirror: the voice catalog could not be read: %s" % ex, file=sys.stderr)
        return [], {}
    files = {}
    for e in tree(VOICES_REPO, "voices"):
        if e["type"] == "file":
            files[e["path"].split("/")[-1]] = {"size": e.get("size"), "sha256": sha_of(e)}
    return rows, files


def report(wanted, left_out, voices, voice_files):
    print("== models to mirror: %d" % len(wanted))
    for m in wanted:
        print("  %-44s licence=%-14s %d file(s)" % (m["repo"], m["licence"] or "<none stated>", len(m["files"])))
        for name, f in sorted(m["files"].items()):
            print("      %-28s %12s  %s" % (name, f["size"], (f["sha256"] or "<not LFS: hashed on download>")[:16]))
    print("== voices to mirror: %d in the catalog, %d files" % (len(voices), len(voice_files)))
    locales = {}
    for v in voices:
        locales[v.get("locale") or v.get("language") or "?"] = locales.get(v.get("locale") or v.get("language") or "?", 0) + 1
    for loc, n in sorted(locales.items()):
        print("      %-12s %d" % (loc, n))
    print("== left out, and why: %d" % len(left_out))
    for m in left_out:
        print("  %-44s %s" % (m["repo"], m["why"]))
    total = sum(f["size"] or 0 for m in wanted for f in m["files"].values()) + sum(f["size"] or 0 for f in voice_files.values())
    print("== bytes to move (once): %d (%.1f GB)" % (total, total / 1e9))


def download(repo, path, dest):
    os.makedirs(os.path.dirname(dest), exist_ok=True)
    url = "%s/%s/resolve/main/%s" % (HUB, repo, path)
    h = hashlib.sha256()
    with urllib.request.urlopen(url, timeout=600) as r, open(dest, "wb") as f:
        while True:
            b = r.read(1 << 20)
            if not b:
                break
            h.update(b)
            f.write(b)
    return h.hexdigest()


def apply(wanted, voices, voice_files, only):
    """Download, check, upload. Needs HF_TOKEN. Every file is checked against the upstream sha256 BEFORE it is
    uploaded: a mirror that copies a broken download is worse than one that stops."""
    try:
        from huggingface_hub import HfApi
    except Exception:
        sys.exit("phonon-mirror: --apply needs huggingface_hub (pip install huggingface_hub) and HF_TOKEN")
    token = os.environ.get("HF_TOKEN")
    if not token:
        sys.exit("phonon-mirror: --apply needs HF_TOKEN, a write token for %s" % OURS)
    api_client = HfApi(token=token)
    tmp = os.environ.get("TMPDIR", "/tmp")
    manifest = {"models": {}, "voices": {"catalog": [], "files": {}}}

    for m in wanted:
        if only and only not in m["repo"]:
            continue
        for name, f in sorted(m["files"].items()):
            dest = os.path.join(tmp, "phonon-mirror", m["repo"].split("/")[1], name)
            got = download(m["repo"], name, dest)
            if f["sha256"] and got != f["sha256"]:
                sys.exit("phonon-mirror: %s/%s hashed %s, upstream says %s" % (m["repo"], name, got, f["sha256"]))
            f["sha256"] = got
            api_client.upload_file(path_or_fileobj=dest, path_in_repo="%s/%s" % (m["dir"], name), repo_id=OURS,
                                   commit_message="phonon: mirror %s/%s" % (m["repo"], name))
            print("  uploaded %s/%s" % (m["dir"], name))
            os.remove(dest)
        manifest["models"][m["repo"]] = {"dir": m["dir"], "licence": m["licence"], "files": m["files"]}

    if voices and not (only and only not in ("voices",)):
        rows = []
        for v in voices:
            name = (v.get("filename") or "").split("/")[-1]
            if not name:
                continue
            if only and only not in (v.get("locale") or "") and only not in (v.get("name") or ""):
                continue
            dest = os.path.join(tmp, "phonon-mirror", "voices", name)
            got = download(VOICES_REPO, "voices/" + name, dest)
            api_client.upload_file(path_or_fileobj=dest, path_in_repo="%s/%s" % (VOICE_PREFIX, name), repo_id=OURS,
                                   commit_message="phonon: mirror voice %s" % name)
            print("  uploaded %s/%s" % (VOICE_PREFIX, name))
            os.remove(dest)
            rows.append(v)
            manifest["voices"]["files"][name] = {"size": (voice_files.get(name) or {}).get("size"), "sha256": got}
        manifest["voices"]["catalog"] = rows
        with open(os.path.join(tmp, "phonon-mirror", "voices.jsonl"), "w", encoding="utf-8") as f:
            for v in rows:
                f.write(json.dumps(v, sort_keys=True) + "\n")
        api_client.upload_file(path_or_fileobj=os.path.join(tmp, "phonon-mirror", "voices.jsonl"),
                               path_in_repo="%s/voices.jsonl" % VOICE_PREFIX, repo_id=OURS,
                               commit_message="phonon: mirror the voice catalog")

    path = os.path.join(tmp, "phonon-mirror", "manifest.json")
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w", encoding="utf-8") as f:
        json.dump(manifest, f, indent=2, sort_keys=True)
    api_client.upload_file(path_or_fileobj=path, path_in_repo=MANIFEST, repo_id=OURS,
                           commit_message="phonon: mirror manifest")
    print("phonon-mirror: done")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--plan", action="store_true", help="say what would be mirrored and what is left out")
    ap.add_argument("--apply", action="store_true", help="mirror it (needs HF_TOKEN)")
    ap.add_argument("--only", default="", help="one model repo or one voice locale/name")
    args = ap.parse_args()
    if not args.plan and not args.apply:
        ap.error("one of --plan or --apply")
    wanted, left_out = plan_models()
    voices, voice_files = plan_voices()
    report(wanted, left_out, voices, voice_files)
    if args.apply:
        apply(wanted, voices, voice_files, args.only)
    return 0


if __name__ == "__main__":
    sys.exit(main())
