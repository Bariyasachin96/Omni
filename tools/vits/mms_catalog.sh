#!/usr/bin/env bash
# The MMS catalog the app ships (app/src/main/assets/mms/voices.tsv), rebuilt from
# its sources -- run it again only to move to another commit of the models.
#  - willwade/mms-tts-multilingual-models-onnx at VitsVoices.kt's MMS_REVISION:
#    languages-supported.json (the languages with an ONNX model, their English
#    names and countries) and each language folder's files at that commit
#    (model.onnx's size and SHA-256 from its LFS pointer, tokens.txt's size and
#    git blob hash, whether a sample.wav is there);
#  - facebook/mms-tts-<iso>'s tokenizer_config.json: a language is offered only
#    when its own tokenizer reads its native script (is_uroman false; the app
#    has no uroman). A language whose config cannot be read is left out;
#  - the region: the country column's ISO 3166 code when it names one country,
#    by the JDK's English region names and the few other English names the
#    list uses (Ethnologue's: Myanmar, Ivory Coast, ...).
# Usage: tools/vits/mms_catalog.sh [out.tsv]     (default: the app's asset)
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
OUT=${1:-$ROOT/app/src/main/assets/mms/voices.tsv}
REV=$(sed -n 's/.*MMS_REVISION = "\([0-9a-f]*\)".*/\1/p' "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/VitsVoices.kt")
[ -n "$REV" ] || { echo "mms_catalog.sh: VitsVoices.kt has no MMS_REVISION"; exit 1; }
CACHE="$ROOT/tools/.cache/mms-catalog-$REV"
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT
mkdir -p "$CACHE/tree" "$CACHE/config"
[ -s "$CACHE/languages-supported.json" ] ||
  curl -sfL -m 300 -o "$CACHE/languages-supported.json" "https://huggingface.co/willwade/mms-tts-multilingual-models-onnx/resolve/$REV/languages-supported.json"
python3 -I - "$CACHE/languages-supported.json" > "$WORK/isos" <<'PYEOF'
import json, sys, urllib.parse
for e in json.load(open(sys.argv[1], encoding="utf-8")):
    if e.get("ONNX Exists"):
        print(e["Iso Code"] + "\t" + urllib.parse.quote(e["Iso Code"]))
PYEOF
fetch() {  # iso encoded-iso cache rev
  local f="$3/tree/$2.json" c="$3/config/$2.json"
  [ -s "$f" ] || curl -sfL -m 120 -o "$f" "https://huggingface.co/api/models/willwade/mms-tts-multilingual-models-onnx/tree/$4/$2" || echo "[]" > "$f"
  [ -s "$c" ] || curl -sfL -m 120 -o "$c" "https://huggingface.co/facebook/mms-tts-$2/resolve/main/tokenizer_config.json" || echo "{}" > "$c"
}
export -f fetch
tr '\t' ' ' < "$WORK/isos" | xargs -P 16 -L 1 bash -c 'fetch "$0" "$1" "'"$CACHE"'" "'"$REV"'"'
cat > "$WORK/Regions.java" <<'JEOF'
import java.util.Locale;
public class Regions {
    public static void main(String[] a) {
        for (String c : Locale.getISOCountries()) System.out.println(new Locale("", c).getDisplayCountry(Locale.ENGLISH) + "\t" + c);
    }
}
JEOF
java "$WORK/Regions.java" > "$WORK/regions" 2> /dev/null
python3 -I - "$CACHE" "$WORK/isos" "$WORK/regions" "$OUT" "$REV" <<'PYEOF'
import json, os, sys, urllib.parse
cache, isos, regions_path, out, rev = sys.argv[1:6]
langs = {e["Iso Code"]: e for e in json.load(open(os.path.join(cache, "languages-supported.json"), encoding="utf-8")) if e.get("ONNX Exists")}
regions = {}
for line in open(regions_path, encoding="utf-8"):
    name, code = line.rstrip("\n").split("\t")
    regions[name.lower()] = code
# English names the list uses that the JDK spells otherwise.
regions.update({"myanmar": "MM", "ivory coast": "CI", "turkey": "TR", "democratic republic of the congo": "CD",
                "congo": "CG", "saint lucia": "LC", "east timor": "TL", "saint kitts and nevis": "KN"})
rows, left = [], []
for line in open(isos, encoding="utf-8"):
    iso, enc = line.rstrip("\n").split("\t")
    tree = json.load(open(os.path.join(cache, "tree", enc + ".json"), encoding="utf-8"))
    config = json.load(open(os.path.join(cache, "config", enc + ".json"), encoding="utf-8"))
    files = {f["path"].split("/")[-1]: f for f in tree if isinstance(f, dict) and f.get("type") == "file"}
    m, t = files.get("model.onnx"), files.get("tokens.txt")
    if not m or not t or "lfs" not in m or config.get("is_uroman") is not False:
        left.append(iso); continue
    e = langs[iso]
    name = e["Language Name"].replace("\t", " ").strip()
    country = (e.get("Country") or "").replace("\t", " ").strip()
    rows.append((iso, name, country, m["lfs"]["size"], m["lfs"]["oid"], t["size"], t["oid"],
                 1 if "sample.wav" in files else 0, regions.get(country.lower(), "")))
rows.sort()
with open(out, "w", encoding="utf-8") as fh:
    fh.write("# Meta MMS TTS voices as ONNX: willwade/mms-tts-multilingual-models-onnx at %s (CC-BY-NC-4.0).\n" % rev)
    fh.write("# Only languages whose own tokenizer reads their native script (facebook/mms-tts-<iso>: is_uroman false).\n")
    fh.write("# key\tname\tcountry\tmodel_size\tmodel_sha256\ttokens_size\ttokens_git_sha1\tsample\tregion\n")
    for r in rows:
        fh.write("\t".join(str(x) for x in r) + "\n")
print("mms_catalog.sh: %d languages offered; %d left out (no model, no tokens, uroman or no config): %s"
      % (len(rows), len(left), " ".join(left)))
PYEOF
