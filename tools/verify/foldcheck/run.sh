#!/bin/sh
# The fold must move presentation forms, never a character that carries sound.
# See check.py. Numbers this prints are the ones quoted in FancyFold.kt.
set -e
cd "$(dirname "$0")/../../.."
# COMPILE ONLY: parse the check and stop (tools/ci/harness-compile.sh). There is nothing to build here, so
# the parse is the build -- and it must be able to fail, which is why it is not wrapped in "|| true".
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exec python3 -c 'compile(open("tools/verify/foldcheck/check.py").read(), "check.py", "exec")'
exec python3 tools/verify/foldcheck/check.py --repo .
