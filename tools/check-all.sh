#!/usr/bin/env bash
# Every static check, in the order that fails cheapest first.
#
#   tools/check-all.sh
#
# Run this before every push (after tools/bootstrap.sh once per container). It
# takes a few minutes, most of it the real Gradle compile, and it has caught
# things CI would only have found thirteen minutes later.
#
# The last step compiles the app AND its instrumented tests with the same
# Gradle, AGP, Kotlin and Compose plugin CI uses, and fails on any error or
# compiler warning. It does not package an APK; the native build and the
# emulator run stay CI's job.
#
# The behavioural proofs are separate and slower -- tools/verify/*/run.sh.
set -uo pipefail

ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
cd "$ROOT"

fail=0
step() {
  echo
  echo "── $1 ────────────────────────────────────────────"
  shift
  "$@" || { echo "   ^^ FAILED"; fail=1; }
}

step "kotlin structure"        python3 tools/check/ktcheck.py
step "kotlin structure selftest" python3 tools/check/ktcheck.py --selftest
step "kotlin call signatures"  python3 tools/check/ktresolve.py
# ITS OWN FALSIFIER, NEXT TO THE OTHER TWO (2026-12-27). ktresolve had none, which is why it could report 22
# mismatches on a clean tree (the ReadingSettings class/function collision) and be believed. The selftest
# requires that false positive to REAPPEAR when types are left out of the index, so it cannot pass against
# the code that was wrong.
step "kotlin call signatures selftest" python3 tools/check/ktresolve.py --selftest
step "kotlin imports"          python3 tools/check/ktimports.py
step "kotlin imports selftest" python3 tools/check/ktimports.py --selftest
step "xml resources"           python3 tools/check/xmlcheck.py
step "invariants"              bash    tools/check/invariants.sh
# THE TWO NUMBERINGS, RECONCILED (2026-12-29). The checker labels its checks with numbers of its own and the
# document numbers its rules separately, 39 rows apart; the table in INVARIANTS.md is what turns a citation in
# code into the rule it means. Nothing compared the two until this line existed, which is how they drifted that
# far. It fails when the table stops matching either side - a checker label with no row, a row pointing at a
# heading that is not there, or a row whose stated rule is not the heading it points at.
step "invariant numbers"       bash    tools/check/invariant-numbers.sh
step "unicode tables current"  python3 tools/unicode/gen_tables.py --check
step "unicode character table current" python3 tools/unicode/gen_chars.py --ucd tools/unicode/ucd --out app/src/main/java/com/sachinbaria/easyvoice/CharactersData.kt --check
step "decided character sets current" python3 tools/unicode/gen_decisions.py --out app/src/main/java/com/sachinbaria/easyvoice/DecisionSets.kt --check
step "c++ syntax"              bash    tools/check/cpp-syntax.sh
step "native PGO profile fresh" bash   tools/check/pgo-fresh.sh
step "minSdk API usage"        bash    tools/check/minsdk-api.sh
step "workflow shell"          bash    tools/check/workflow-shell.sh
# A WORKFLOW THAT IS NOT A WORKFLOW AT ALL (2027-01-01). GitHub refuses a file with a duplicate top-level key, and it
# refuses it as a run named after the file path with no jobs and a "failure" - which phonon-mirror.yml was, on the day
# it was written, because it declared `name:` twice. Neither the shell check nor the paths check can see that.
step "workflow yaml"           python3 tools/check/workflow-yaml.py
step "workflow yaml selftest"  python3 tools/check/workflow-yaml.py --selftest
step "every source parses"     bash    tools/check/sources-parse.sh
step "every source parses selftest" bash tools/check/sources-parse.sh --selftest
step "manifest and build scripts" python3 tools/check/manifest-gradle.py
step "manifest and build scripts selftest" python3 tools/check/manifest-gradle.py --selftest
step "string resources and their call sites" python3 tools/check/string-format.py
step "string resources selftest" python3 tools/check/string-format.py --selftest
step "every workflow starts on the files it runs" python3 tools/check/workflow-paths.py
# THE MOBILE-DATA GATE IS GONE, FROM BOTH ENGINES (owner, 2027-01-01). A download starts on whatever link the phone
# has - no question, no marker, no threshold. What can still go wrong is that the gate comes back, and that is a fact
# about the source rather than a branch a harness can drive, so it is checked statically; the selftest plants each
# name again and requires a red.
step "no mobile-data gate" python3 tools/check/metered-absent.py
step "no mobile-data gate selftest" python3 tools/check/metered-absent.py --selftest
step "workflow paths selftest" python3 tools/check/workflow-paths.py --selftest
# THE EMULATOR'S PHONON LIBRARY IS IN NO PUBLISHED FILE (2027-01-01). The check itself reads finished APKs and the
# bundle, so it runs in build.yml where those exist; its selftest runs here, on every local pass, because the
# failure it guards against is a source-set line in app/build.gradle.kts that nobody would notice until the file
# he downloads grew by 9.6 MB.
step "phonon ABIs selftest"    bash    tools/check/phonon-abis.sh --selftest
step "harness work directories" bash   tools/check/harness-workdirs.sh
# THE HARNESSES WHOSE NAMED LISTS THE CHANGE TOUCHED COMPILE HERE, BEFORE THE PUSH (2026-12-27). A harness lifts a
# NAMED list of app files, so a file the subject starts calling has to be added by hand -- and until now the only
# thing that said so was harness-compile.yml, twenty-two minutes later, naming the subject rather than the list.
# Same compile, run locally, on the harnesses the change actually touched; no app file changed means nothing to
# compile, which it says.
# THE LIST OF WHICH HARNESSES LIFT WHICH APP FILE, CHECKED (2026-12-31). lift-compile below is the stronger check -
# it compiles them - but its named_files() reads only the "$APP/Name.kt" shape, so the harnesses that name their
# subject by full path are invisible to it: a dry run on the change that touched EasyVoiceTtsService.kt selected six
# harnesses and not speakpipe, which is the one that broke that night. This list reads both shapes, so it answers
# "who lifts this file" before an edit and fails when the tree and the list disagree. Its selftest proves it can fail
# both ways - a dropped row and an invented one.
step "harness lift list" python3 tools/ci/liftlist.py
step "harness lift list selftest" python3 tools/ci/liftlist.py --selftest
step "harness list selection selftest" bash tools/check/lift-compile.sh --selftest
step "harness lists lift what they use" bash tools/check/lift-compile.sh
step "gradle compile (app + androidTest)" bash tools/check/gradle-compile.sh
step "android lint (Android + AndroidX rules)" bash tools/check/lint.sh

echo
if [ "$fail" = 0 ]; then
  echo "ALL CHECKS PASSED"
else
  echo "SOMETHING FAILED -- see above"
fi
exit $fail
