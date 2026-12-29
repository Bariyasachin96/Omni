#!/usr/bin/env bash
# THE INPUTS THE HARNESSES BUILD FROM, IN ONE PLACE (2026-12-24).
#
# Two jobs in harness-compile.yml build and run the harnesses: `compile` builds all of them, `run` executes the
# set. They need the same environment - the harnesses' tools, the CLD2 sources the native core compiles, eSpeak
# NG's data, and modelfmt's own documented python requirement - and until today only `compile` had the second and
# third of those, because `run` executed two harnesses and neither wanted them. The moment `run` executed the
# whole layer, allscripts was the only red in it and it was NOT RUN: "clone CLD2 into app/src/main/cpp/cld2_src
# first". A setup step that exists in one job and not the other is how one job knows something the other does not.
#
# So there is one script and both jobs call it. The next input anyone adds goes here, once.
set -euo pipefail
# A STEP THAT FAILS MUST SAY WHY IN THE ANNOTATION (2026-12-25, run 51703772971). This step failed on 24ff9704 and its
# annotation was "Process completed with exit code 1" and nothing else - the reason lives in the job log, which nobody
# without a token can read. So a failure names the line and the command that failed, and the last lines it printed, in a
# form the run's annotations carry. set -E so the trap also fires inside a function (pip_install's retry loop).
set -E
ERRTRAP_RAN=
trap 'rc=$?; ERRTRAP_RAN=1; echo "::error title=harness inputs::the harnesses inputs step failed at line $LINENO (exit $rc): $(sed -n "${LINENO}p" "$0" | sed "s/^[[:space:]]*//" | cut -c1-180)"' ERR
# AN EXIT TRAP BESIDE THE ERR TRAP (2026-12-25). The ERR trap fires when a command returns non-zero. It does NOT fire on
# an explicit `exit N`, and it is suppressed inside `if`, `||` and `&&` - and this script does both, so the two cases it
# covers are the two least likely here and the two it cannot see are the most likely. That is not theory: on run
# 51722102014 the compile job died in this step in 16 seconds and its only annotation was "Process completed with exit
# code 1", with no "harness inputs" line at all, on a tree where the trap above was present and identical to
# integration's. So this one fires on EVERY way out and names the last command, which is what makes the next occurrence
# answerable. $LINENO is not reliable in an EXIT trap, so it reports the command rather than a line.
trap 'rc=$?; if [ "$rc" -ne 0 ] && [ -z "${ERRTRAP_RAN:-}" ]; then echo "::error title=harness inputs::the harnesses inputs step ended with exit $rc and no failing command (last command: ${BASH_COMMAND:-unknown})"; fi' EXIT
ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)
cd "$ROOT" || exit 2

bash tools/bootstrap.sh --harness-tools
# THE JARS THE HARNESSES BUILD AGAINST, FETCHED HERE, BEFORE ANY OF THEM MEASURES (2026-12-24).
# Six of sixty-four harnesses measured nothing on run 51604885029 (87be15fd) because their own build
# could not fetch a jar: enginetest, langnames, langview and namesearch ("could not fetch ICU4J"),
# piperfiles ("could not fetch AOSP's org.json"), persist ("could not fetch okio-jvm 3.9.1") and
# espeakunpack ("could not fetch the xz jar"). The same six had built and run six minutes earlier, so
# it was not the tree: each harness curls its own jar from repo1.maven.org or dl.google.com at the
# moment it measures, and a host being briefly unavailable took the measurement with it. A jar is an
# input of the layer, not something a measurement should fetch, so it is fetched once here: a failure
# now fails this setup step loudly, for both jobs, instead of losing harnesses one at a time later.
# The per-harness fetch stays as the fallback for a jar nobody listed here, and it retries.
#
# The two literal-URL jars, which do not go through tools/verify/libjar.sh - they are fetched by URL here
# because neither is a catalog key - so they get libjar's published-checksum check by calling into it.
CACHE=$ROOT/tools/.cache
mkdir -p "$CACHE"
source "$ROOT/tools/verify/libjar.sh"
# WHAT IS IN THE CACHE HAS TO OPEN (2026-12-25). A cached jar can come back truncated - a half-restored cache, a
# fetch killed at the wrong moment - and `-s` cannot tell a truncated jar from a whole one: prefetch would skip the
# request and the corruption would surface later as a compile error in a harness, which reads as the app being broken.
# A jar is a zip, so the check is that it opens and its entries are intact. python3 is on every runner this runs on.
jar_ok() {
  python3 - "$1" <<'PY'
import sys, zipfile
try:
    with zipfile.ZipFile(sys.argv[1]) as z:
        sys.exit(0 if z.namelist() and z.testzip() is None else 1)
except Exception:
    sys.exit(1)
PY
}
# AND IT IS THE PUBLISHED JAR, NOT JUST A JAR THAT OPENS (2026-12-29). "It opens as a zip" catches a truncated
# file and nothing else: a jar built from another source, or restored from a cache entry that belonged to a
# different artifact, opens perfectly. So the repository's published checksum is checked too, by the same
# function tools/verify/libjar.sh uses for the jars that do go through it - and with the same rule: a cached
# jar with the wrong bytes is replaced once, while a repository with nothing to check against fails, because
# no amount of refetching turns that into an answer.
prefetch() {  # prefetch <url> <file name in tools/.cache>
  local url=$1 name=$2 f="$CACHE/$2" side="$CACHE/$2.checksum" tmp="$CACHE/$2.tmp.$$" rc
  if [ -s "$f" ]; then
    if jar_ok "$f"; then
      _libjar_verify "$f" "$url" "$side" "$name" && return 0
      rc=$?
      [ "$rc" -eq 2 ] || return 1
      echo "harness-inputs: $name is in the cache and is not the published jar; fetching it again" >&2
    else
      echo "harness-inputs: $name is in the cache and does not open as a jar; fetching it again" >&2
    fi
    rm -f "$f" "$side"
  fi
  if curl -sfL --retry 3 --retry-delay 2 --retry-connrefused --connect-timeout 20 -m 600 -o "$tmp" "$url" \
    && [ -s "$tmp" ] && jar_ok "$tmp"; then
    if _libjar_verify "$tmp" "$url" "$side" "$name"; then
      mv -f "$tmp" "$f"
      return 0
    fi
    rm -f "$tmp"
    echo "harness-inputs: what $url served for $name is not the published artifact" >&2
    return 1
  fi
  rm -f "$tmp"
  echo "could not fetch $name from $url" >&2
  return 1
}
prefetch https://repo1.maven.org/maven2/com/ibm/icu/icu4j/79.1/icu4j-79.1.jar icu4j-79.1.jar
prefetch https://repo1.maven.org/maven2/com/vaadin/external/google/android-json/0.0.20131108.vaadin1/android-json-0.0.20131108.vaadin1.jar android-json-0.0.20131108.vaadin1.jar
# And the ones the harnesses share through libjar.sh, at the versions gradle/libs.versions.toml declares.
lib_collection >/dev/null
lib_okio >/dev/null
lib_xz >/dev/null
# The CLD2 sources the native core compiles, and eSpeak NG's data: both come from the scripts the build uses, so a
# runner ends in the same state as a developer who has run tools/bootstrap.sh.
bash tools/ci/clone-cld2.sh
bash tools/ci/espeak.sh
# ONE BOUNDED RETRY FOR A PIP PACKAGE (2026-12-24). A runner that loses a package index for a moment has cost this
# layer two reds today (enginetest's ICU4J, espeakunpack's xz); PyPI is the same shape of dependency and the same
# one-line answer. Three attempts, then this script fails with the package named - a package that did not install
# must not turn into a harness reporting the app broken.
pip_install() {
  local what=$1 attempt=1; shift
  while :; do
    # --break-system-packages IS NOT A SHORTCUT, IT IS THE POINT (2026-12-25, run 51705465241). Without it pip
    # installs into the user site (~/.local/lib/pythonX/site-packages), and `python3 -I` - isolated, which is how
    # audio.py runs - drops the user site by definition. The install then succeeds, the plain `import numpy` in this
    # script succeeds, and the measurement still says "needs numpy": the exact two-answers-from-one-environment that
    # cost a night. System site-packages is on the isolated path, so that is where it has to go.
    if python3 -m pip install --quiet --break-system-packages "$@"; then return 0; fi
    if [ "$attempt" -ge 3 ]; then echo "harness-inputs: could not install $what after $attempt attempts"; return 1; fi
    echo "harness-inputs: installing $what failed (attempt $attempt), retrying"
    attempt=$((attempt + 1)); sleep 5
  done
}
# modelfmt reads a Piper voice with onnx; that is the harness's own documented requirement, not something invented
# here (tools/verify/modelfmt/requirements.txt).
pip_install modelfmt -r tools/verify/modelfmt/requirements.txt
# numpy: audioemit MEASURES the audio it produced with it, which audio.py states itself. It was never installed on a
# runner, and nothing noticed until patch 128 stopped that harness dying at its own grep - the red then read
# "the measurement needs numpy (pip install numpy)" for Android API 31 and again for API 30. One package away is
# not "cannot see": it is installed here, and audioemit only reports cannot-see if this failed.
# PINNED (2026-12-24). audioemit's measurement is a number, and a number computed by whatever numpy the runner happens
# to install is a number that can move without a commit: on run 51632665154 both API levels failed on the runner while
# both passed on a developer box, and the first suspect is the version - this installs the one the measurement was
# calibrated against (2.2.6, the box where audioemit passes), and a change to that line is a change to what the harness
# measures, so it belongs in a commit with a reason.
pip_install numpy numpy==2.2.6
# AND THE INTERPRETER THAT USES IT MUST BE ABLE TO SEE IT (2026-12-25, run 51664134087). audio.py is run under `python3 -I`,
# and a plain `import numpy` in this script proves only that some interpreter can find it: on that run the install succeeded,
# the check passed, and the measurement then reported "needs numpy". So the question is asked in the same mode the harness
# uses, and a miss fails HERE with the reason, instead of arriving as a red about the app's audio.
# ONE HARNESS'S MEASUREMENT PACKAGE MUST NOT TAKE OUT THE OTHER SIXTY-FOUR (2026-12-25, run 51705465241). The check above
# exited 1, and both jobs died at this step before running anything: 65 harnesses lost their verdict because one
# measurement package was not visible to one interpreter. The finding is real and it stays loud - an ::error annotation
# naming the interpreter and its isolated path - but the layer goes on, and audioemit reports cannot-see in its own
# verdict, which is a red about that harness and nothing else.
# ASKED THE WAY THE MEASUREMENT ASKS IT (2026-12-25, runs 51705465241 and 51708027463). This checked `python3 -I` for an
# hour and reported, correctly, that the install is not visible to an isolated interpreter - and the isolated sys.path it
# printed showed why: the user site is not on it, and pip puts packages there on this runner. audio.py no longer runs
# isolated (its run.sh says why, in the same commit), so the check asks the plain interpreter again - the same one the
# measurement uses. 162's principle is the one that matters and it is kept: the check and the measurement must ask the
# same question. What changed is which question is answerable on this runner.
# THE IMPORT S OWN WORDS GO IN THE MESSAGE (2026-12-25, 166 from CI health, re-cut onto the plain-interpreter check).
# "cannot-see" with no reason is the defect this layer keeps meeting: the two causes look identical from outside - an
# install that landed somewhere else (ModuleNotFoundError) or a numpy with no wheel for this Python (an ABI or wheel
# complaint naming 3.14). One run should say which, so the interpreter s real path and version and the import s own
# exception both travel with the failure.
numpy_err=$(python3 -c 'import numpy' 2>&1 >/dev/null)
if [ -n "$numpy_err" ]; then
  msg="numpy is not importable by the interpreter audioemit measures with; python3 is $(command -v python3) ($(python3 -V 2>&1 | sed 's/^Python //')); the import says: $(printf '%s' "$numpy_err" | tail -1)"
  echo "harness-inputs: $msg"
  [ -z "${GITHUB_ACTIONS:-}" ] || echo "::error title=harness inputs: audioemit cannot measure::$msg"
fi
