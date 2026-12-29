#!/usr/bin/env bash
# A STAND-IN THAT CARRIES THE REAL FILE'S NAME IS HOW A READER COMES TO BELIEVE THE REAL FILE IS COVERED (2026-12-30,
# 0161b).
#
# Eight harnesses under tools/verify declare their own `object InAppVoices`, and not one of them executes
# app/src/main/java/com/sachinbaria/easyvoice/InAppVoices.kt. The CI lane counted six on 2026-12-29; by 2026-12-30 there
# were eight, because two more harnesses needed the name to resolve. A marker that someone has to remember to add to
# the ninth is a marker that will be missing from the ninth, so the marker is checked rather than remembered.
#
# WHAT IS CHECKED: every Kotlin file under tools/verify that DECLARES `object InAppVoices` must carry the marker line
# above the declaration.
#
# A MENTION IS NOT A DECLARATION (2026-12-30, 0161b, second cut). The first version grepped the phrase anywhere on a line,
# so the inappvoices driver's header - which QUOTES the declaration to explain why it exists - was counted as a stand-in
# declaration, and then failed for not carrying a marker. A marker added to a declaration that does not exist is worse
# than no marker: it makes the count read eleven when ten harnesses carry the name. So the match is anchored to the
# start of a line, indentation allowed, which a `//` comment line can never satisfy.
#
# WHAT THIS CANNOT SEE: the stand-ins that gen.py writes into the generated Check.kt at run time. Those files do not
# exist before a build, so this text check cannot read them; a harness whose stand-in is generated rather than written
# (inappvoices is one) is not covered by this rule at all. That is unproved, and stated here rather than papered over. The count is printed on every run, pass or fail, because the number is the finding: it grew
# from six to eight in a day and nothing said so.
#
#   bash tools/ci/standins.sh              check every harness
#   bash tools/ci/standins.sh speakpipe    check only this harness's files
#
# It needs bash and grep, no kotlinc, no network, no device: this is a text rule about the harnesses, and it has to be
# able to run before a build.
set -uo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../.." && pwd)
VERIFY="$ROOT/tools/verify"
MARKER="STAND-IN, NOT THE APP'S FILE"
# THE MARKER MUST BE ABOVE THE DECLARATION, within this many lines: a marker elsewhere in the file would satisfy a
# reader looking at the top and leave the declaration looking like the app's.
WINDOW=8
targets=("$@")
declare_count=0
missing=0
missing_list=""
checked=0
for dir in "$VERIFY"/*/; do
  name=$(basename "$dir")
  if [ ${#targets[@]} -gt 0 ]; then
    skip=1
    for t in "${targets[@]}"; do [ "$t" = "$name" ] && skip=0; done
    [ "$skip" = 1 ] && continue
  fi
  for f in "$dir"*.kt; do
    [ -f "$f" ] || continue
    checked=$((checked + 1))
    while IFS=: read -r line _; do
      declare_count=$((declare_count + 1))
      start=$((line - WINDOW)); [ "$start" -lt 1 ] && start=1
      if ! sed -n "${start},${line}p" "$f" | grep -qF "$MARKER"; then
        missing=$((missing + 1))
        rel=${f#"$ROOT"/}
        missing_list="$missing_list $rel:$line"
        echo "standins: MISSING MARKER $rel:$line declares object InAppVoices without the marker above it"
      fi
    done < <(grep -nE '^[[:space:]]*((public|internal|private|open|data|sealed|final)[[:space:]]+)*object[[:space:]]+InAppVoices([^A-Za-z0-9_]|$)' "$f")
  done
done
echo "standins: $declare_count stand-in declaration(s) of object InAppVoices in $checked Kotlin file(s) under tools/verify"
if [ "$declare_count" -eq 0 ]; then
  # ZERO IS NOT A PASS. Either the harnesses were changed to lift the real file (in which case this check should be
  # retired deliberately) or the grep stopped matching and the check has gone blind.
  echo "standins: THE CHECK FOUND NOTHING TO CHECK - not a pass, and not a finding about the app: either the stand-ins"
  echo "  are gone (retire this check deliberately) or this script no longer matches them."
  exit 3
fi
if [ "$missing" -gt 0 ]; then
  echo "standins: $missing declaration(s) carry the real file's name without saying they are a stand-in:$missing_list"
  echo "  Add the marker above the declaration: the real InAppVoices.kt is NOT executed by this harness."
  exit 1
fi
echo "standins: every declaration says it is a stand-in, not the app's file."
