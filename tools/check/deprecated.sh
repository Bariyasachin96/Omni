#!/usr/bin/env bash
# NO DEPRECATED API, UNLESS THE ALLOWLIST SAYS WHY (owner, 2026-12-23:
# "never use a deprecated API; use the current one everywhere").
#
# WHAT THE COMPILER ALREADY DOES. app/build.gradle.kts sets kotlin
# allWarningsAsErrors, so a deprecated call with no suppression fails the build.
# That leaves exactly one way for a deprecated API to stay in the tree: a
# @Suppress("DEPRECATION"). The compiler cannot see past it, lint does not fail
# on it, and the next reader sees a clean file. So this checks the suppressions.
#
# IT FAILS CLOSED. A suppression in a file the allowlist does not name is an
# error, and a file with more suppressions than its entry allows is an error.
# Both name the file and the line. A file with FEWER than its entry allows is
# only a note -- somebody fixed one -- so a fix never has to wait for this file.
#
#   tools/check/deprecated.sh            # check; exit 0 only when it is clean
#   tools/check/deprecated.sh --list     # what is here now, ready to paste
#
# The allowlist (tools/check/deprecated-allowlist.txt) is path|count|why, and
# every entry has to say why the deprecated call is the right one. The three
# kinds that belong there, and nothing else:
#   * an API whose replacement does not exist on the oldest Android this app
#     installs on (minSdk 26), used BEHIND an SDK check with the current call;
#   * a method that is abstract AND deprecated, so it has to be implemented;
#   * a framework class the tools/verify drivers stand in for;
#   * an API the OWNER has ordered used in place of a newer one, with his
#     words and the date on the entry (added 2026-12-30 for setSpeakerphoneOn).
set -u

ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)
cd "$ROOT"
ALLOW=tools/check/deprecated-allowlist.txt

# The one spelling Kotlin uses. A suppression may carry other names beside it
# (@Suppress("DEPRECATION", "UNCHECKED_CAST")), so the pattern stops at the
# quote rather than requiring the closing paren.
PATTERN='@Suppress("DEPRECATION"'

hits=$(grep -rn --include='*.kt' --include='*.java' --include='*.kts' \
        -F "$PATTERN" app/src sender/src tools 2>/dev/null || true)

if [ "${1:-}" = "--list" ]; then
  echo "$hits" | sed '/^$/d' | cut -d: -f1 | sort | uniq -c | sort -k2 |
    awk '{printf "%s|%d|(why)\n", $2, $1}'
  exit 0
fi

[ -f "$ALLOW" ] || { echo "deprecated: no allowlist at $ALLOW"; exit 2; }

# path|count|why -> the counts, in one lookup-friendly form.
allowed=$(grep -v '^[[:space:]]*#' "$ALLOW" 2>/dev/null | grep -v '^[[:space:]]*$' |
          awk -F'|' '{gsub(/[[:space:]]/,"",$2); print $1" "$2}')

fail=0
files=$(echo "$hits" | sed '/^$/d' | cut -d: -f1 | sort -u)

for f in $files; do
  found=$(echo "$hits" | grep -c "^$f:" || true)
  want=$(echo "$allowed" | awk -v p="$f" '$1 == p {print $2}' | head -1)
  if [ -z "$want" ]; then
    fail=1
    echo "  FAIL  $f: $found @Suppress(\"DEPRECATION\"), and no entry in $ALLOW"
    echo "$hits" | grep "^$f:" | while IFS= read -r h; do
      line=$(echo "$h" | cut -d: -f2)
      src=$(echo "$h" | cut -d: -f3- | sed 's/^[[:space:]]*//' | cut -c1-100)
      echo "          $f:$line  $src"
    done
    echo "          fix the call, or add a line saying why it is the right one"
  elif [ "$found" -gt "$want" ]; then
    fail=1
    echo "  FAIL  $f: $found @Suppress(\"DEPRECATION\"), the allowlist allows $want"
    # Every one in the file, not just the "extra" ones: the allowlist entry says why
    # ONE of them is right and this script cannot tell which, so it shows them all.
    echo "$hits" | grep "^$f:" | while IFS= read -r h; do
      line=$(echo "$h" | cut -d: -f2)
      src=$(echo "$h" | cut -d: -f3- | sed 's/^[[:space:]]*//' | cut -c1-100)
      echo "          $f:$line  $src"
    done
  elif [ "$found" -lt "$want" ]; then
    echo "  note  $f: the allowlist allows $want, found $found -- lower it to $found"
  fi
done

if [ "$fail" = 0 ]; then
  n=$(echo "$hits" | sed '/^$/d' | grep -c . || true)
  echo "  deprecated: $n @Suppress(\"DEPRECATION\"), every one of them in the allowlist with a reason"
else
  echo
  echo "  a deprecated API is in the tree without a reason on record --"
  echo "  use the current call, or record why this one is right in $ALLOW"
fi
exit $fail
