#!/usr/bin/env bash
# Every shell fragment in .github/workflows/build.yml, parsed by the shell that
# will actually run it.
#
#   tools/check/workflow-shell.sh
#
# WHY THIS EXISTS. Build 868 and 869 both went red on one line:
#
#     /usr/bin/sh -c set -o pipefail
#     /usr/bin/sh: 1: set: Illegal option -o pipefail
#
# The fragment was valid BASH and had been tested as bash. What was not tested
# is that `reactivecircus/android-emulator-runner` runs its `script:` input with
# /usr/bin/sh -- dash -- so a bashism in there is a two-run outage that no local
# test would have caught. This checks each fragment against ITS OWN shell:
#
#     run:      -> bash -n     (GitHub runs `run:` with bash on Linux)
#     script:   -> dash -n     (the emulator action runs it with sh)
#
# It is a SYNTAX check, so it costs milliseconds and cannot execute anything.
set -u
ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)
cd "$ROOT"
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT

# EVERY WORKFLOW, NOT ONE OF THEM (2026-12-29). This half was pinned to build.yml, so every other workflow's run
# blocks were parsed by nothing at all - and the steps that keep arriving in them (the invariants gate, the
# invariant numbering check, the structural checks that had no step of their own) are exactly the ones whose typo
# nobody would see until a runner refused the file. The second half of this script already reads every workflow
# for the emulator rule; the syntax half now matches it, and each label carries the workflow so two jobs with the
# same name in different files cannot be confused.
fail=0
WFS=$(ls .github/workflows/*.yml 2>/dev/null || true)
[ -n "$WFS" ] || { echo "workflow shell syntax (.github/workflows)"; echo "  no workflow files -- nothing to check"; exit 0; }

for WF in $WFS; do
  echo "workflow shell syntax ($WF)"
  python3 - "$WF" "$WORK" <<'PY'
import sys, os, yaml
wf, work = sys.argv[1], sys.argv[2]
base = os.path.basename(wf)
doc = yaml.safe_load(open(wf)) or {}
n = 0
for jobname, job in (doc.get('jobs') or {}).items():
    for i, step in enumerate(job.get('steps') or []):
        name = step.get('name', f'step {i}')
        if 'run' in step:
            kind, body = 'bash', step['run']
        elif isinstance(step.get('with'), dict) and 'script' in step['with']:
            kind, body = 'dash', step['with']['script']
        else:
            continue
        n += 1
        path = os.path.join(work, f'{base}.{n:02d}.{kind}.sh')
        open(path, 'w').write(body)
        open(path + '.label', 'w').write(f'{base} / {jobname} / {name}')
print(f'  {n} shell fragments extracted')
PY
  # A WORKFLOW THAT DOES NOT PARSE HAS ZERO FRAGMENTS, and zero fragments is indistinguishable from "nothing to
  # check" in the summary. That is the same green that measured nothing this whole script exists to prevent, so the
  # extractor's own status is a result: if it could not read the file, the file is the finding.
  if [ $? -ne 0 ]; then
    printf '  FAIL  %-16s %s  (the workflow file itself does not parse)\n' "[yaml]" "$WF"
    fail=1
  fi
done

# A SYNTAX CHECK ALONE IS NOT ENOUGH, and finding that out is the reason this
# script has a second half. `dash -n` PARSES every one of these happily:
#
#     set -o pipefail        <- the exact line that broke builds 868 and 869
#     if [[ 1 == 1 ]]; then
#     f() { local n=0; }
#
# They are syntactically fine and fail at RUNTIME ("Illegal option -o pipefail",
# "[[: not found"). So a checker built only on `dash -n` would have reported ok
# for precisely the bug it was written to prevent. It was written that way
# first, and tested, and it said ok.
#
# Hence a bashism blacklist for the fragments that run under sh. `local` is NOT
# on it: dash implements it, and Ubuntu's /bin/sh IS dash.
BASHISMS='set -o pipefail|set -o posix|\[\[|^\s*function [A-Za-z_]|<<<|\$\(\(.*\*\*|=\(\)|source |\$\{[A-Za-z_][A-Za-z0-9_]*\^\^|\$\{[A-Za-z_][A-Za-z0-9_]*,,|echo -e|&>'

for f in "$WORK"/*.bash.sh "$WORK"/*.dash.sh; do
  [ -e "$f" ] || continue
  label=$(cat "$f.label")
  case "$f" in
    *.bash.sh) sh_bin=bash ;;
    *.dash.sh) sh_bin=$(command -v dash || echo sh) ;;
  esac
  bad=""
  "$sh_bin" -n "$f" 2>"$f.err" || bad="syntax"
  if [ "$bad" = "" ] && [ "${f##*.}" != "" ]; then
    case "$f" in
      *.dash.sh)
        hits=$(grep -nE "$BASHISMS" "$f" || true)
        if [ -n "$hits" ]; then bad="bashism"; printf '%s\n' "$hits" > "$f.err"; fi
        ;;
    esac
  fi
  if [ -z "$bad" ]; then
    printf '  ok    %-16s %s\n' "[$sh_bin]" "$label"
  else
    printf '  FAIL  %-16s %s  (%s)\n' "[$sh_bin]" "$label" "$bad"
    sed 's/^/          /' "$f.err"
    fail=1
  fi
done

# AND THE EMULATOR ACTION DOES NOT GIVE THE SCRIPT ONE SHELL AT ALL (2026-12-25).
# reactivecircus/android-emulator-runner runs its `script:` input LINE BY LINE, each line in a
# shell of its own - so a backslash continuation is valid bash, valid to every check above, and
# arrives there as a literal "\" followed by the next line as a command. The first version of
# the accessibility filter did exactly that and the job died in 14 seconds with
#     Task '\' not found in root project 'EasyVoice'
# which is a red that names Gradle for a fault in a YAML block. So: no continuations and no
# heredocs in any script an emulator step runs, in ANY workflow - this half reads all of them,
# because the rule belongs to the action rather than to build.yml.
python3 - .github/workflows <<'EMUSCAN'
import sys, glob, yaml
bad = 0
for path in sorted(glob.glob(sys.argv[1] + '/*.yml')):
    doc = yaml.safe_load(open(path)) or {}
    for jobname, job in (doc.get('jobs') or {}).items():
        for step in (job.get('steps') or []):
            if 'android-emulator-runner' not in str(step.get('uses', '')):
                continue
            body = str((step.get('with') or {}).get('script', step.get('run', '')))
            for i, line in enumerate(body.splitlines(), 1):
                s = line.rstrip()
                if s.endswith('\\'):
                    print('  FAIL  %s / %s: line %d ends with a backslash, and this action runs each line in its own shell' % (path, step.get('name', '?'), i))
                    bad = 1
                if '<<' in s and '<<<' not in s:
                    print('  FAIL  %s / %s: line %d has a heredoc, which needs one shell' % (path, step.get('name', '?'), i))
                    bad = 1
print('  ok    emulator scripts: no continuations, no heredocs' if not bad else '  a script the emulator action runs needs more than one shell')
sys.exit(1 if bad else 0)
EMUSCAN
[ $? = 0 ] || fail=1

[ "$fail" = 0 ] && echo "EVERY FRAGMENT PARSES IN ITS OWN SHELL" || echo "A WORKFLOW SHELL FRAGMENT DOES NOT PARSE"
exit $fail
