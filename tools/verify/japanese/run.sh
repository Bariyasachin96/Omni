#!/usr/bin/env bash
# THE JAPANESE FRONTEND'S PORTABLE HALF, ON OPENJTALK'S OWN LABELS (2026-12-27).
#
# ja_JP-hi_fi_captain-medium and ja_JP-kokoro-medium were trained on Piper's
# phonemize_japanese.py, whose second half is plain code: OpenJTalk's full-context
# labels -> phones -> prosody symbols -> IPA. That half is JapaneseFrontend.kt in
# this app now, and this harness is where it is held against Piper's own output
# on the same labels.
#
# WHAT IT DOES NOT COVER, SAID HERE RATHER THAN IMPLIED: OpenJTalk itself. The
# labels come from record.py on a host, not from the app, so a green here means
# the mapping is Piper's - not that a phone can phonemise Japanese. The native
# half (OpenJTalk, MeCab, the dictionary) is a build that does not exist yet, and
# until it does no Japanese voice is offered and Driver.kt's unspeakable list
# still names both of them.
#
#   KOTLINC=<kotlinc>   else tools/.cache/kotlinc/bin/kotlinc
#   EV_NEG=ref          one expected phoneme altered: the run MUST fail, naming it
#   EV_COMPILE_ONLY=1   build and stop (tools/ci/harness-compile.sh)
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-japanese
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
APP="$ROOT/app/src/main/java/com/sachinbaria/easyvoice"
mkdir -p "$WORK"

# THE LABELS ARE RECORDED, NOT COMPUTED HERE: OpenJTalk is a host-side Python
# package and this run needs no network and no Python package of its own.
for f in labels.tsv expected.tsv; do
  [ -s "$HERE/$f" ] || { echo "tools/verify/japanese/$f is missing: run record.py where pyopenjtalk and piper-tts are installed"; exit 1; }
done

rm -f "$WORK/japanese.jar"
"$KOTLINC" -nowarn "$APP/JapaneseFrontend.kt" "$HERE/Driver.kt" -include-runtime -d "$WORK/japanese.jar" 2>&1 |
  grep -v -e '^warning' -e '^Picked up' || true
[ -f "$WORK/japanese.jar" ] || { echo "did not compile"; exit 1; }
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

java -cp "$WORK/japanese.jar" DriverKt "$HERE/labels.tsv" "$WORK/out.tsv"

if [ -n "${EV_NEG:-}" ]; then
  case "$EV_NEG" in
    ref)
      python3 - "$HERE/expected.tsv" "$WORK/expected-broken.tsv" <<'PY'
import sys
src, dst = sys.argv[1], sys.argv[2]
lines = open(src, encoding='utf-8').read().split('\n')
out, done = [], False
for line in lines:
    if not done and line.startswith('0\t'):
        out.append(line.replace('k', 'g', 1)); done = True
    else:
        out.append(line)
assert done, 'EV_NEG=ref: no row 0 to alter'
open(dst, 'w', encoding='utf-8').write('\n'.join(out))
PY
      if python3 "$HERE/compare.py" "$WORK/out.tsv" "$WORK/expected-broken.tsv" > "$WORK/neg.txt" 2>&1; then
        echo "EV_NEG=ref was not caught"; exit 1
      fi
      grep -q 'FAIL sentence 0' "$WORK/neg.txt" || { echo "EV_NEG=ref failed, but not on sentence 0:"; cat "$WORK/neg.txt"; exit 1; }
      echo "EV_NEG=ref caught, as it must be"; exit 0 ;;
    *) echo "EV_NEG=$EV_NEG is not a fault this harness knows"; exit 1 ;;
  esac
fi

python3 "$HERE/compare.py" "$WORK/out.tsv" "$HERE/expected.tsv"
