#!/usr/bin/env bash
# NO NUMBERED COPIES IN THE TREE (owner, 2026-12-23).
#
# What it looks for: a file named like a copy -- "Foo (2).kt", "build (3).kts",
# "notes (1).md" -- anywhere under app/, sender/ or tools/.
#
# WHY IT IS A BUILD BREAK, NOT A TIDINESS RULE. Gradle compiles every .kt, .java,
# .c and .cpp under app/src/main, and a copy declares the same class, object or
# function as the file it was copied from: two declarations of one name in one
# package do not compile ("Redeclaration"). Three times now a change has been
# made in a copy instead of the file -- AudioFocus (2)/(3).kt, then
# EasyVoiceTtsService (2).kt and PiperText (2).kt on 2026-12-23, the last two
# pushed as if they were the change. The copy is also how a fix goes missing: the
# real file keeps the old body, the build breaks on the duplicate, and the branch
# looks like it did the work.
#
#   tools/check/stray-copies.sh          # exit 0 only when there is no copy
#
# The fix is a rename when the copy holds the change (git mv over the original),
# a delete when it does not. The message names every offending path, so there is
# nothing to look up.
set -u

ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)
cd "$ROOT"

# A space, a parenthesised number, a dot, a source or document extension, at the
# end of the path. "Foo(2).kt" without the space is not a copy pattern -- it is
# someone's odd name -- and is left alone.
PATTERN=' \([0-9]+\)\.(kt|kts|java|c|cpp|h|txt|md)$'

# Tracked files only: a copy that was never added cannot break a build, and this
# keeps build/, .gradle/ and downloaded artifacts out of the answer.
if git rev-parse --git-dir >/dev/null 2>&1; then
  all=$(git ls-files)
else
  all=$(find . -type f 2>/dev/null | sed 's|^\./||')
fi

hits=$(printf '%s\n' "$all" | grep -E '^(app|sender|tools)/' | grep -E "$PATTERN" || true)

if [ -n "$hits" ]; then
  n=$(printf '%s\n' "$hits" | grep -c . || true)
  echo "  FAIL  $n numbered copy of a file is in the tree -- it compiles beside the original"
  printf '%s\n' "$hits" | sed 's/^/          /'
  echo "          rename it over the original (git mv), or delete it"
  echo
  echo "  a numbered copy does not compile beside the file it copies, and the change"
  echo "  that went into it is not in the tree at all -- move it into the original"
  exit 1
fi

echo "  copies: no numbered copy under app/, sender/ or tools/"
exit 0
