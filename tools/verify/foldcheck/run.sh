#!/bin/sh
# The fold must move presentation forms, never a character that carries sound.
# See check.py. Numbers this prints are the ones quoted in FancyFold.kt.
set -e
cd "$(dirname "$0")/../../.."
exec python3 tools/verify/foldcheck/check.py --repo .
