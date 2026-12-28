#!/usr/bin/env bash
# THE TRANSLATION TABLE IS THE ONLY THING THAT MAKES TWO NUMBERINGS SAFE (2026-12-29).
#
# tools/check/invariants.sh labels every check it runs with a number of its own, and docs/INVARIANTS.md numbers its
# rules separately: 39 of the checker's 56 labels point at a different rule than the same number does in the document,
# because the checker's numbering is the older one and was never renumbered when rules were inserted. A citation in
# code means the CHECKER's number, and the table in INVARIANTS.md is how a reader gets from one to the other.
#
# A table is only worth having while it is true. Nothing compared the two numberings until this check existed, which
# is how they drifted 39 rows apart without anyone noticing; the day a rule is inserted into the document, every row
# below the insertion is off by one and every citation in the tree silently names the wrong rule. So this fails when
# the table stops matching either side:
#
#   1. a checker label with no row, so a new `ok "#N ..."` cannot arrive unlabelled;
#   2. a row pointing at a document number that has no heading;
#   3. a row whose stated rule is not the heading it points at - the table saying one thing and the document another.
#
#   tools/check/invariant-numbers.sh          the tree's own two files
#   tools/check/invariant-numbers.sh DOC CHK  named files (how the negatives are run)
set -uo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../.." && pwd)
DOC=${1:-$ROOT/docs/INVARIANTS.md}
CHK=${2:-$ROOT/tools/check/invariants.sh}
[ -f "$DOC" ] || { echo "invariant numbers: no $DOC"; exit 2; }
[ -f "$CHK" ] || { echo "invariant numbers: no $CHK"; exit 2; }
python3 - "$DOC" "$CHK" <<'EOF'
import re, sys

doc_path, chk_path = sys.argv[1], sys.argv[2]
doc = open(doc_path, encoding="utf-8").read()
chk = open(chk_path, encoding="utf-8").read()

# the document's own headings: "## N. Title"
heads = {}
for m in re.finditer(r'(?m)^## (\d+)\. (.+)$', doc):
    heads[int(m.group(1))] = m.group(2).strip()

# the checker's own labels: ok "#N <label>"
labels = {}
for m in re.finditer(r'ok "#(\d+) ([^"\\]*)', chk):
    n = int(m.group(1))
    if n not in labels:
        labels[n] = m.group(2).strip()

# the table: | #checker | #doc | rule |
rows = []
for m in re.finditer(r'(?m)^\| #(\d+) \| (?:#(\d+)|-) \| (.+?) \|\s*$', doc):
    rows.append((int(m.group(1)), int(m.group(2)) if m.group(2) else None, m.group(3).strip()))

def norm(s):
    return re.sub(r'\s+', ' ', s).strip().rstrip('.')

bad = []
seen = set()
for c, d, rule in rows:
    if c in seen:
        bad.append("the table has two rows for checker #%d" % c)
    seen.add(c)
    if d is None:
        continue
    if d not in heads:
        bad.append("row #%d points at document #%d, which has no heading" % (c, d))
        continue
    if norm(rule) not in (norm(heads[d]), ) and not norm(heads[d]).startswith(norm(rule)):
        bad.append("row #%d says \"%s\" and document #%d is \"%s\"" % (c, rule[:60], d, heads[d][:60]))
for c in sorted(labels):
    if c not in seen:
        bad.append("the checker labels #%d (\"%s\") and the table has no row for it" % (c, labels[c][:60]))

if bad:
    for b in bad:
        print("FAIL  " + b)
    print("%d problem(s): the table and the two numberings disagree" % len(bad))
    sys.exit(1)
print("invariant numbers: %d checker labels, %d table rows (%d pointing at a rule here, %d with no entry), "
      "%d rules in the document; the table agrees with both" %
      (len(labels), len(rows), sum(1 for _, d, _ in rows if d is not None), sum(1 for _, d, _ in rows if d is None), len(heads)))
EOF
