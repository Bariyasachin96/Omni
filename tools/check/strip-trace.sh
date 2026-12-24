#!/usr/bin/env bash
# PROVE THE TRACING COMES OUT IN ONE MOVE (owner, 2026-12-24: "then later we will
# remove all of it, once everything is fixed ... deleting one package plus the
# call sites, not an archaeology project").
#
# Deleting the package is not proof. This strips the layer from a COPY of the
# working tree and then BUILDS that copy and runs the harnesses, so "removable"
# is measured instead of claimed. A tree that strips cleanly and does not build
# has proved nothing.
#
# What it removes, and nothing else:
#   app/src/main/java/com/sachinbaria/easyvoice/trace/   the layer
#   EasyVoiceApp.kt and its android:name line             the hooks' host
#   every line that is a Trace/TraceEnv/TraceHooks call    the call sites
#   every import of the package
#
# Usage: tools/check/strip-trace.sh [--strip-only]
#   --strip-only   stop after the strip and the reference check (no SDK needed)
set -euo pipefail
ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-strip-trace
rm -rf "$WORK"; mkdir -p "$WORK"
tar -C "$ROOT" -cf - --ignore-failed-read --exclude=.git --exclude=tools/.cache --exclude=./autotts_reference . | tar -x -C "$WORK"

python3 - "$WORK" <<'PY'
import os, re, shutil, sys
root = sys.argv[1]
app = os.path.join(root, 'app/src/main/java/com/sachinbaria/easyvoice')
shutil.rmtree(os.path.join(app, 'trace'), ignore_errors=True)
host = os.path.join(app, 'EasyVoiceApp.kt')
if os.path.exists(host):
    os.remove(host)
manifest = os.path.join(root, 'app/src/main/AndroidManifest.xml')
text = open(manifest, encoding='utf-8').read()
text = text.replace('        android:name=".EasyVoiceApp"\n', '')
open(manifest, 'w', encoding='utf-8').write(text)
call = re.compile(r'^\s*(com\.sachinbaria\.easyvoice\.trace\.)?(Trace|TraceEnv|TraceHooks|TraceLog)\.')
imp = re.compile(r'^import com\.sachinbaria\.easyvoice\.trace\.(Trace|TraceEnv|TraceHooks)( as TraceLog)?$')
removed = 0
for base, _, files in os.walk(root):
    for name in files:
        if not name.endswith('.kt'):
            continue
        path = os.path.join(base, name)
        lines = open(path, encoding='utf-8').read().split('\n')
        keep = []
        for line in lines:
            if imp.match(line) or call.match(line):
                removed += 1
                continue
            keep.append(line)
        open(path, 'w', encoding='utf-8').write('\n'.join(keep))
print('strip-trace: removed %d lines' % removed)
PY

# 1. NOTHING MAY STILL NAME IT. A reference left behind is a build that fails
#    later, or worse, a value the app reads from a layer that is gone.
if grep -rn --include='*.kt' -e 'easyvoice\.trace' -e 'EasyVoiceApp' "$WORK/app/src" > /tmp/strip-left.txt 2>&1; then
    if [ -s /tmp/strip-left.txt ]; then
        echo "strip-trace: FAILED, something still names the layer:"
        cat /tmp/strip-left.txt
        exit 1
    fi
fi

if [ "${1:-}" = "--strip-only" ]; then
    echo "strip-trace: strip clean (build not run: --strip-only)"
    exit 0
fi

# 2. THE STRUCTURE OF THE STRIPPED TREE.
python3 "$WORK/tools/check/ktcheck.py"

# 3. IT MUST BUILD. The real build, the one CI runs, on the stripped tree.
bash "$WORK/tools/check/gradle-compile.sh"

# 4. AND THE HARNESSES THAT BUILD TODAY MUST STILL BUILD.
bash "$WORK/tools/verify-all.sh"

echo "strip-trace: the tracing came out and the tree still builds"
