#!/usr/bin/env bash
# PHONON'S DOWNLOAD TRANSPORT (2026-12-31). PhononVoices.install() is a voice's whole download - four files, each
# into "<name>.part" and renamed into place only after its size and sha256 check, the free space asked for before the
# first byte, voice.json written last, and the whole folder deleted on any failure. None of it runs outside a phone,
# and the two things it must never do are the two a review cannot see: leave a half folder, or leave a half file where
# the engine will read it. gen.py lifts the REAL code; Driver.kt is the phone.
#   tools/verify/phononfiles/run.sh
#   EV_NEG=noclean|nopart|nohash|nosize|roomlate|offlinelate breaks the lifted copy (must FAIL by name)
#   EV_COMPILE_ONLY=1 tools/verify/phononfiles/run.sh   build it and stop, for the compile gate
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-phononfiles${EV_NEG:+-$EV_NEG}
source "$ROOT/tools/verify/libjar.sh"
CO=$(libjar coroutines https://repo1.maven.org/maven2 org/jetbrains/kotlinx kotlinx-coroutines-core-jvm)
SER=$(lib_serialization_json)
# THE CORE JAR TOO: kotlinx-serialization-json's Json implements StringFormat from -core, and with only the -json jar on
# the classpath the compiler says "cannot access kotlinx.serialization.StringFormat" rather than naming the missing jar.
SERCORE=$(lib_serialization_core)
# THE APP'S JSON LAYER NEEDS ITS COMPILER PLUGIN (2027-01-01). The voice layer's entries are @Serializable, and without
# the plugin a @Serializable class compiles and then throws at its first use - the failure piperfiles' own comment
# records. Same shape as piperfiles: the plugin ships inside the kotlinc the harnesses already use, so its version is
# the catalog's Kotlin exactly.
SERARGS=""
if grep -qE 'phononJson|PhononCatalogVoice' "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/PhononVoices.kt"; then
  SERARGS="-Xplugin=$(lib_serialization_plugin)"
fi
OKIO=$(lib_okio)
rm -rf "$WORK"; mkdir -p "$WORK"
SRC=app/src/main/java/com/sachinbaria/easyvoice/PhononVoices.kt
# A NEGATIVE THAT CHANGES NOTHING IS A RED, AND gen.py IS WHERE THAT IS DECIDED: it exits when the line its
# break names is not in the lift, which is the same failure as a mutation that found nothing to mutate. (The
# copy-and-compare that piperfiles does cannot work here, because the mutation happens inside gen.py rather
# than in a sed after it - the copy was taken after the change and always matched.)
python3 "$HERE/gen.py" "$ROOT/$SRC" "$HERE/Driver.kt" "$WORK/Check.kt"
"$KOTLINC" -nowarn $SERARGS -cp "$CO:$SER:$SERCORE:$OKIO" "$WORK/Check.kt" -include-runtime -d "$WORK/check.jar" 2>&1 \
  | grep -v -e '^warning' -e '^Picked up' || true
[ -f "$WORK/check.jar" ] || { echo "phononfiles: did not compile"; exit 1; }
# ONE WAY INTO EITHER ENGINE (2027-01-01). A dispatch test proves the rule; this proves nothing in the app walks past
# it. Both engines' speak() are named here, over every app source file but the dispatcher's own, so a new direct call is
# a red the day it is written - and the dispatch being called from outside its own file is asserted too, because a rule
# nobody uses passes any test of the rule.
PKG="$ROOT/app/src/main/java/com/sachinbaria/easyvoice"
DIRECT=""
CALLERS=0
for f in "$PKG"/*.kt; do
  case "$(basename "$f")" in
    InAppVoices.kt) continue ;;
  esac
  if grep -nE 'PiperEngine\.speak\(|PhononEngine\.speak\(' "$f"; then DIRECT="$f"; fi
  if grep -q 'InAppVoices\.speak(' "$f"; then CALLERS=$((CALLERS + 1)); fi
done
if [ -n "$DIRECT" ]; then
  echo "phononfiles: $DIRECT calls an engine's speak directly - it must go through InAppVoices.speak, or one path" \
       "speaks in the wrong engine and only a listener would notice"; exit 1
fi
if [ "$CALLERS" -eq 0 ]; then
  echo "phononfiles: nothing outside the dispatcher calls InAppVoices.speak - the dispatch this harness proves is unused"
  exit 1
fi
# A LIFT THAT NAMES SOMETHING NOTHING PROVIDES IS A RED HERE, NOT AT RUN TIME: liftcheck.py names a call that is a
# function in the app's own source but neither declared nor lifted - the shape that broke restore, persist and
# audiofocus on 2026-12-30. A report here is a failure; an empty answer is the pass.
set +e
LC=$(python3 "$ROOT/tools/ci/liftcheck.py" --app "$ROOT/$SRC" --declares "$HERE/Driver.kt" "$WORK/Check.kt")
lcrc=$?
set -e
if [ "$lcrc" -ne 0 ] || [ -n "$LC" ]; then echo "$LC"; echo "phononfiles: liftcheck - the lift names something nothing provides (see above)"; exit 1; fi
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0
java -cp "$WORK/check.jar:$CO:$SER:$SERCORE:$OKIO" -Djava.io.tmpdir="$WORK" CheckKt 2>&1 \
  | grep -v -e JAVA_TOOL -e '^Picked up'
