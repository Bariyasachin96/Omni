# Corrections to the port survey (2026-12-25)

The survey was delivered as a message on 2026-12-25 and is the document the
owner was given the size of this work from. Where it is wrong, it is corrected
here rather than left standing, with the evidence and the consequence.

## 1. "The port touches no app code and leaves the C++ path identical"

**The claim, the first correction, and the retraction of that correction.**
The survey said the port is additive and leaves the native behaviour identical.
It was then reported, on the strength of the line

    changed from the old tables: fold 85, emoji 0, letter 0, family 0

that `unicode_tables.h` changes what `foldCodepoint` answers for 85 code points
and that the native fold therefore differs from integration's on those points.
**That second claim was wrong, and this document's whole purpose is not to leave
a wrong sentence standing, so it is retracted here.**

**What is actually true.** The 85 is a property of the HARNESS, not of the
header, and it compares two different functions in the same tree:

- `tools/verify/unicode/dump.cpp` (this branch's) prints `foldCodepoint(cp)`.
- `tools/verify/unicode/run.sh` builds the "old" dump inline, and that one
  prints `normalizeFancyCodepoint(cp)`.

(Both halves of that comparison left the tree on 2026-12-26: `dump.cpp` went with the native
core, and the inline old dump with it. The harness now dumps the Kotlin's `FancyFold.fold` --
the same two steps -- against the UCD and `Norm.java`. The correction below is unchanged.)

And `foldCodepoint` is defined as

    static int foldCodepoint(int cp){
        int folded = normalizeFancyCodepoint(cp);
        if(folded != cp) return folded;
        return uniValue(kUniFold, cp, cp);
    }

so the 85 are exactly the code points where the table `kUniFold` supplies a fold
the older function does not: 85 code points the current core folds through the
table and the inner function leaves alone. The line says nothing about
`unicode_tables.h` and nothing about what merging this branch does.

**The evidence.** `kUniFold` in this branch's header and in `09cd2d24`'s is
byte-identical: the same 28,320 characters between `kUniFold[] = {` and `};`.
The two dumps also differ in shape -- the old one prints five columns, the new
one ten -- which is the visible sign that they are not the same program. The
integrator's independent block-by-block reading agrees: every shared table is
identical, and the header on the branch is a strict SUPERSET of integration's,
adding `kUniPunctSpace` and `kUniNoSpaceScript` and altering nothing.

**So the survey's original sentence stands**, with one qualification worth
keeping: the branch adds two tables to a header the core compiles, and a table
nobody reads changes nothing. Merging does not change the fold.

**The comparison that settles the port, run from this side on 2026-12-25.** The
question the 85 was standing in for is whether the port's Kotlin fold agrees
with the C++ fold the app actually uses. It does: `FancyFold.fold(cp)` against
`foldCodepoint(cp)` over **all 1,112,064 code points** gives **0 differences**,
the 85 included. `FancyFold.fold` is `mapOf(cp)` (the 1,062-mapping table) and
otherwise `UnicodeData.fold` (kUniFold) -- the same two steps `foldCodepoint`
takes -- so the port and the core fold identically, and wiring it would change
no character's fold.

**What this episode does say, and it is worth more than the 85.** A harness that
compares "new" against "old" with two different programs is a harness that
manufactures differences. `run.sh`'s inline old dump should call the same
function as `dump.cpp`, or the line it prints should say which two functions it
compared. That is a real defect in the harness and it is not fixed here.

**What the switch-over commit will say.** That the fold is identical and that the
85 was a harness artifact -- not, as first instructed, that the fold changes on
85 points.

## 2. A generated header without its generator

**What was claimed.** That the port's tables are generated and never typed.

**What was true of the first landing patch.** The header was carried from
`instinct/kotlin-port` without `tools/unicode/gen_tables.py` and the four
`emit_*` generators that produce it, so `tools/verify/unicode` regenerated the
header with the older generator, got a different file, and refused to run
("out of date"). The header itself was generated; the branch simply could not
reproduce it. Fixed in `3bc60df`, which carries the five generators.

## 3. "Not a GIT packfile" is not corruption

Reported as a risk and withdrawn: the same line appears on a freshly cloned
repository, `git fsck --connectivity-only` is clean, and every object read or
written was intact. It is a message this environment's git prints during commit
and repack. The patch-per-commit workflow is still right, for a different
reason: a branch that exists on one disk is one disk away from gone.

## 4. A commit whose message did not cover its contents

**What happened.** `e4fafa4` is titled "docs: retract the 85-point claim -- it was
the harness comparing two functions" and carries three files:
`docs/PORT_SURVEY_CORRECTIONS.md` (this document), `SpanNamer.kt` (+113) and
`PortCheck.kt` (+63). The last two are the spansFlat port -- `nameSpanTexts`,
`languageSpansFlat`, `foldAndSpansFlat`, `canonicalLanguage`, `languageSlot`,
`slotLanguages` -- and its window: 898 records compared, 898 skipped for the
shared-hint set, 0 differ, both negatives firing. They were already in the
working tree when the retraction was committed, and `git add -A` took them along.

**Why it is recorded here rather than fixed.** The commit is pushed. Rewriting it
would make the integrator's build trail unverifiable, and a commit that corrects
the record is worth more than a rewritten history nobody can check. Read
`e4fafa4` as the retraction plus the spansFlat port.

**The rule it repeats.** A thing that reports one state while being in another is
the defect this document is about. Commit a port apart from a document, and do
not run `git add -A` on a tree you have not just read.
