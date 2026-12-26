#!/usr/bin/env bash
# STAGE A LANGUAGE'S eSPEAK DATA ON THE EMULATOR, SO THE TEST DOES NOT HAVE TO FETCH IT (2026-12-26).
#
#   bash tools/ci/espeak-preseed.sh <app apk> <the voice's config url>
#
# WHY. The app does not ship a LANGUAGE's eSpeak data (owner, 2026-12-22: "नहीं नहीं नहीं, डेटा हमें ऐप में
# नहीं रखना है"): the shared tables are in the APK, and a language's file and dictionary sources are downloaded
# when a voice of that language is downloaded, each checked against the SHA-256 the build wrote. That is the
# real production path, so the test needs it - but the test needs it ONCE, and it needs it from a network the
# emulator does not always have. Run 51905087535 failed at t2 with "not ready (FETCH)", and the twelve-level
# matrix would have been twelve identical reds for a reason that says nothing about the app.
#
# WHAT THIS DOES, AND WHAT IT DELIBERATELY DOES NOT. It puts the same bytes the app would download where the
# app would put them, and nothing else. It does NOT write lang-<code>.ready: that marker is what makes the app
# skip the COMPILE, and the compile on that Android version is one of the things the test exists to prove. A
# step that makes a test pass by doing the test's own work is the same defect as a gate that measures nothing.
#
# WHERE THE BYTES COME FROM: tools/ci/espeak-data/, IN THE TREE (2026-12-26). This step and the app used to fetch
# the same files from raw.githubusercontent.com, so one bad network took out the mitigation and the thing it
# mitigates together: run 51915741319 could not stage the data, the app could not fetch it either, and the language
# check then refused for a reason that said nothing about the app. That was the third run lost to it. A file in the
# tree cannot fail. The set is the five files English needs - 364 KB - vendored at the commit the build pins.
#
# WHERE THE SUMS COME FROM: the APK's own assets/piper/espeak-languages.txt.xz, read here with unzip and xz, and
# UNCHANGED by the vendoring. That is what keeps this honest: a vendored file that does not match the catalogue the
# APK carries fails loudly here, so a stale set cannot silently buy nothing. Never a list kept beside this script -
# two copies drift, every file then fails its hash check, the app fetches anyway and the step quietly buys nothing.
#
# THE PROOF IT LEAVES: one line per file saying the bytes on the DEVICE hash to the catalogue's SHA-256, and a
# final count. piper-speak.sh then asserts the app logged "espeak fetch" zero times, which is the absence of
# the fetch itself rather than a hope that it did not happen.
set -u

apk=${1:?the app apk}
voice_url=${2:?the config.json url of the voice}
root=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)
# THE PACKAGE COMES OUT OF THE APK THAT WAS INSTALLED, not a constant here: run-as refuses for a package that is
# not installed, and a debug variant with an applicationIdSuffix would make every line below fail for a reason
# that says nothing about the app. aapt2 is on the runner (setup-android); the constant is only a fallback.
pkg=$(aapt2 dump badging "$apk" 2>/dev/null | sed -n "s/^package: name='\([^']*\)'.*/\1/p" | head -1)
[ -n "${pkg:-}" ] || pkg=com.sachinbaria.easyvoice
summary=${GITHUB_STEP_SUMMARY:-/dev/null}
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT

fail() { echo "::error::$*"; exit 1; }

# 1. THE CATALOGUE AND THE eSPEAK VERSION, OUT OF THE APK.
unzip -p "$apk" assets/piper/espeak-languages.txt.xz > "$tmp/cat.xz" || fail "no espeak catalogue in the APK"
xz -dc "$tmp/cat.xz" > "$tmp/cat.txt" || fail "the catalogue in the APK is not xz"
version=$(unzip -p "$apk" assets/piper/espeak-ng-data.version | tr -d '\r\n') || fail "no espeak version in the APK"
echo "catalogue: $(wc -l < "$tmp/cat.txt") lines, eSpeak NG $version"

# 2. WHICH LANGUAGES: the eSpeak voice the test's voice names, plus English, which every language needs
#    (PiperEngine.SHARED_LANGUAGE: eSpeak switches per clause, and an English clause without en_dict is empty).
# NOT A HARD DEPENDENCY (2026-12-26): this only names which eSpeak voice to stage, and a name the app cannot
# resolve falls back to English (PiperEngine.languagesFor), which is what the empty file below produces. A network
# that cannot reach one JSON must not turn a language check into a red that says nothing about the app.
if curl -fsSL --retry 2 --retry-delay 2 --connect-timeout 15 -m 60 "$voice_url" -o "$tmp/voice.json"; then
  echo "the voice's config came from $voice_url"
else
  echo "::warning::the voice's config did not download ($voice_url); staging English, the app's own fallback"
  : > "$tmp/voice.json"
fi
voice=$(python3 - "$tmp/voice.json" <<'PY'
import json, sys
try:
    print(json.load(open(sys.argv[1])).get("espeak", {}).get("voice", "en-us"))
except Exception:
    print("en-us")
PY
)
# THE APP'S OWN FALLBACK (PiperEngine.languagesFor): the voice names an eSpeak voice, and a name the catalogue
# does not have falls back to English rather than failing - eSpeak itself falls back for a name it cannot
# resolve, and the voice still speaks. en-us is exactly that case: the catalogue has one entry for English.
echo "the voice names the eSpeak voice: $voice"

# 3. EACH FILE THE APP WOULD DOWNLOAD FOR THOSE LANGUAGES, downloaded here, checked against the catalogue,
#    and written into the app's own directory through run-as (the APK is debuggable, which is also how
#    piper-speak.sh reads the result file).
python3 - "$tmp/cat.txt" "$voice" > "$tmp/wanted.txt" <<'PY'
import sys
cat, voice = sys.argv[1], sys.argv[2].lower()
langs, files = {}, {}
for line in open(cat):
    f = line.strip().split(" ")
    if not f or not f[0]:
        continue
    if f[0] == "L" and len(f) >= 7:
        srcs = [] if f[6] == "-" else f[6].split(",")
        langs[f[1].lower()] = (f[1], f[2], f[3], srcs)      # code, langFile, dict, sources
    elif f[0] == "F" and len(f) == 4:
        files[f[1]] = (f[2], f[3])                           # sha256, size
wanted = [voice] if voice in langs else []
if not wanted:
    if "en" not in langs:
        sys.exit("the catalogue has no entry for " + voice + " and none for en")
    print("the catalogue has no entry for " + voice + "; the app falls back to en, so en is staged",
          file=sys.stderr)
    wanted = ["en"]
if "en" in langs and "en" not in wanted:
    wanted.append("en")
print("staging languages: " + ", ".join(wanted), file=sys.stderr)
seen = set()
for w in wanted:
    code, lang_file, _dict, srcs = langs[w]
    for path in [lang_file] + srcs:
        if path not in files:
            sys.exit("the catalogue has no F line for " + path)
        sha, size = files[path]
        # THE DESTINATION IS THE APP'S OWN (PiperEngine.fetchLanguage): a dictionary source is placed by its
        # BASENAME under dictsource/, and a language file keeps its path. Two languages share English's
        # dictsource files, so a destination is staged once.
        dest = ("files/piper/espeak/dictsource/" + path.rsplit("/", 1)[-1]) if path.startswith("dictsource/") \
               else ("files/piper/espeak/" + path)
        if dest in seen:
            continue
        seen.add(dest)
        print("%s\t%s\t%s\t%s\t%s" % (code, path, sha, size, dest))
PY
[ -s "$tmp/wanted.txt" ] || fail "no files to stage (the catalogue has no entry for this voice's language)"

echo "package: $pkg"

# THE TREE FIRST, AND AS ITS OWN STEP (run 51906712672, 2026-12-26). On a fresh install files/piper/espeak/ does
# not exist until the app creates it, so a write into espeak-ng-data/lang/gmw/ failed with the shell's "No such
# file or directory" and this script said only "run-as could not write". A verdict without the shell's words is
# the same defect as a red without a reason: every run-as call below now prints its status and its stderr.
mkdirs="files/piper/espeak/espeak-ng-data/lang/gmw files/piper/espeak/dictsource"
id_out=$(adb shell "run-as $pkg id" 2>&1); id_status=$?
echo "run-as $pkg id: status $id_status, $id_out"
if [ "$id_status" -ne 0 ]; then
  fail "run-as refused for $pkg (status $id_status): $id_out -- the APK is not debuggable, or this is not the package that was installed"
fi
mkdir_out=$(adb shell "run-as $pkg mkdir -p $mkdirs" 2>&1); mkdir_status=$?
if [ "$mkdir_status" -ne 0 ]; then
  fail "run-as mkdir -p $mkdirs failed (status $mkdir_status): $mkdir_out"
fi
echo "made through run-as: $mkdirs"

staged=0
while IFS=$'\t' read -r code path sha size dest; do
  name=$(basename "$path")
  # OUT OF THE TREE, NOT OFF THE NETWORK. The catalogue check below is unchanged and is what proves the file is the
  # right one: size and SHA-256 must match what the APK itself says, so a stale set fails here in one line.
  vendored="$root/tools/ci/espeak-data/$path"
  if [ ! -f "$vendored" ]; then
    fail "not vendored: tools/ci/espeak-data/$path (eSpeak $version). The catalogue asks for a file this repo does not carry - add it at the pinned commit, do not put the download back"
  fi
  cp "$vendored" "$tmp/$name"
  got_sha=$(sha256sum "$tmp/$name" | cut -d' ' -f1)
  got_size=$(wc -c < "$tmp/$name" | tr -d ' ')
  [ "$got_size" = "$size" ] || fail "$path is $got_size bytes, the catalogue says $size"
  [ "$got_sha" = "$sha" ] || fail "$path hashes to $got_sha, the catalogue says $sha"
  write_out=$(adb shell "run-as $pkg sh -c 'cat > $dest'" < "$tmp/$name" 2>&1); write_status=$?
  if [ "$write_status" -ne 0 ]; then
    fail "run-as could not write $dest (status $write_status): $write_out"
  fi
  # READ BACK THROUGH exec-out AND HASHED ON THE HOST: toybox's sha256sum is not on every image this runs
  # on, and a verification step that cannot run on API 24 is a step that proves nothing on API 24.
  on_device=$(adb exec-out run-as $pkg cat "$dest" 2>/dev/null | sha256sum | cut -d' ' -f1)
  if [ "$on_device" != "$sha" ]; then
    fail "$dest on the device hashes to $on_device, the catalogue says $sha"
  fi
  echo "staged $code: $dest ($size bytes, sha $sha) - on the device, matched"
  staged=$((staged + 1))
done < "$tmp/wanted.txt"

[ "$staged" -gt 0 ] || fail "nothing was staged"
{
  echo "### API preseed: eSpeak data staged before the test"
  echo '```'
  echo "eSpeak NG $version; the voice names \"$voice\"; staged $staged file(s)"
  echo "$staged file(s), each verified by SHA-256 against the APK's own catalogue and re-read from the device"
  echo "the compile is NOT preseeded: no lang-<code>.ready was written, so the app still compiles on this image"
  echo '```'
} >> "$summary"
echo "espeak preseed: $staged file(s) staged and verified; the compile is left to the app"
