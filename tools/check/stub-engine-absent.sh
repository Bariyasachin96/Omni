#!/usr/bin/env bash
# THE TEST-ONLY STUB ENGINE IS IN NO ARTIFACT THE BUILD PRODUCES.
#
#   tools/check/stub-engine-absent.sh EasyVoice-1.apk ... --bundle EasyVoice-1.aab
#
# testttsengine (see its README) is an engine the emulator harness puts into the
# states a real engine cannot be put into: it answers its init with SUCCESS and then
# reports no voices, or it never answers at all. It is its own application with its
# own applicationId and nothing in :app or :sender depends on it, so it cannot get
# into a published file by being referenced. But "cannot by construction" is exactly
# the kind of claim that stops being true quietly, and a test module inside a
# published APK is what nobody would notice. So this reads the finished files, on
# every build, including the publish path.
#
# A CHECK THAT CANNOT SEE IS A FAILURE, NOT A PASS. An artifact whose dex cannot be
# read leaves the claim unproven, and this exits non-zero rather than reporting ok;
# an artifact with no dex at all is the same case. That is the rule the module ships
# under: if the guard cannot prove it, the module does not ship.
set -euo pipefail
[ "$#" -gt 0 ] || { echo "usage: $0 <artifact>... [--bundle <aab>]" >&2; exit 2; }
python3 - "$@" <<'PY'
import sys, re, zipfile

# THE PACKAGE PATH AS IT APPEARS IN A DEX: a class descriptor reads
# Lcom/sachinbaria/easyvoice/testonly/stubengine/StubTtsService;, so the package
# path is the marker, and it cannot appear in an artifact that does not carry the
# module.
STUB_ENGINE_PACKAGE = 'com/sachinbaria/easyvoice/testonly/stubengine'

args = sys.argv[1:]
paths, bundle = [], None
i = 0
while i < len(args):
    if args[i] == '--bundle':
        bundle = args[i + 1]; i += 2
    else:
        paths.append(args[i]); i += 1
if bundle:
    paths.append(bundle)
if not paths:
    print('usage: stub-engine-absent.sh <artifact>... [--bundle <aab>]')
    sys.exit(2)

problems = 0
for path in paths:
    name = path.split('/')[-1]
    dexes, found = [], []
    try:
        with zipfile.ZipFile(path) as z:
            for entry in z.namelist():
                # classes.dex, classes2.dex ... in an APK; base/dex/classes.dex in a
                # bundle. Nothing else in either file is code.
                if re.search(r'(^|/)classes\d*\.dex$', entry):
                    dexes.append(entry)
                    if STUB_ENGINE_PACKAGE.encode('utf-8') in z.read(entry):
                        found.append(entry)
    except Exception as ex:
        print('  FAIL  %s could not be read: %s' % (name, ex))
        problems += 1
        continue
    if found:
        print('  FAIL  %s carries the test-only stub engine (%s in %s): a test module '
              'is in a published artifact' % (name, STUB_ENGINE_PACKAGE, ', '.join(found)))
        problems += 1
    elif not dexes:
        print('  FAIL  %s carries no dex this check could read, so "the test-only stub '
              'engine is not in it" is unproven' % name)
        problems += 1
    else:
        print('  ok    %s carries no class of the test-only stub engine (%d dex read)'
              % (name, len(dexes)))

print()
if problems:
    print('stub-engine-absent: %d problem(s)' % problems)
    sys.exit(1)
print('stub-engine-absent: %d artifact(s) carry no test-only stub engine' % len(paths))
PY
