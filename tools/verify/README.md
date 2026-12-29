# tools/verify

Each directory here is a harness: a piece of the app's own code, compiled on the
desktop JVM and run against real inputs. Most of them do not import the app.
They lift it: `gen.py` copies named declarations out of `app/src/main/` into a
single Kotlin file, with stand-ins for whatever touches Android.

That is why a change in the app is a change here.

## The app is the source of truth

The harness is a copy of the app, so the app decides what the copy looks like.
When a harness and the app disagree, the harness is wrong.

**A rename or a move in `app/src` is a rename or a move in the harness, in the
same commit.** If a lift anchors on a declaration and that declaration moves
file, changes name, or gains a different signature, edit the harness in the
change that moves it, and grep `tools/verify` for the old name before pushing.
The gate is fast to satisfy and slow to discover: a red run costs a whole
workflow, and the message it prints is the one you could have read in the
diff.

## Two faults, not one

A lift breaks in one of two ways, and they are caught in different places:

1. **The name moved.** `gen.py` anchors on a line of app source and the line is
   gone or there twice. Caught at generation, before anything compiles, with a
   message naming the declaration it wanted and how many times it found it.
   The fix is in the anchor list. Prefer an anchor that survives a rename: match
   the declaration and its kind (`private class Config\b`, `fun phonemeType(.*)`)
   rather than its arguments, its parameters or its variable names, which are
   the app's business and change freely.

2. **The lift grew a dependency.** The anchors still match, but the lifted body
   now calls something that lives outside it: a class from a file that moved,
   an extension function, a serializer, a jar. Caught by `kotlinc` after
   generation, as an `unresolved reference` or a `ClassNotFoundException`. The
   fix is to compile the missing source in beside the lift, or to put the jar on
   the line. A jar that is needed at compile time is usually needed at run time
   too: `-include-runtime` bundles the Kotlin stdlib and nothing else, so a
   dependency added to the `kotlinc -cp` line belongs on the `java -cp` line as
   well.

Both are the same fault in the end, a copy that stopped matching its original.
Both are cheap when they fail loudly at the moment of the change, and expensive
when they fail in a run that has to be read and diagnosed. So: let them fail
loudly, name the missing thing, and do not paper over either one with a looser
check.

## The fields a lift carries, and the values it chooses

A lifted body that reads a class field needs that field in the harness, and each harness carries fields as a NAMED
SET: a tuple in `gen.py`, a declaration line copied from the app, or a line in the driver's template. A field the app
adds is invisible to that set until someone adds it by hand, which on 2026-12-29 cost three harnesses in one evening
(0070's own field, speakpipe's 0138, langstore's `TextToSpeech` shim).

`tools/ci/liftfields.sh` reads the harness's own `gen.py`, takes the same spans it lifts (a function by name, or the
region between two `t.index(...)` anchors), and fails when a field that code reads is neither carried nor excused. It
needs `python3` and nothing else, so it runs in seconds before any build.

The check reads the harness's **generated** Kotlin file, not its `gen.py`: whatever that file reads and declares
nowhere is a field the harness is missing, and `kotlinc` would stop on it one step later. A harness that cannot
produce its file on the machine running the check is reported as not checked, with the reason, and never as clean.

Two lines answer it, and both live in the harness's `gen.py` beside the code they are about:

    # LIFTFIELDS-EXEMPT: someField -- why the lifted region cannot act on it
    # LIFTFIELDS-STANDIN: someField -- what this value cannot change, and what proves the behaviour instead

An exemption is read from the **generated file's** text, so a `gen.py` that means it must write the line into what it
produces. The claim then sits beside the code it is about, in the file a reader opens, rather than in a generator
they never look at.

The second is the one to think about. A number the harness chose is the harness answering for the app, so it says at
the point of use what it cannot affect; a value taken from the platform needs no reason at all.

**What it does not do.** It does not replace `liftcheck.sh`, which asks whether the lift uses something nothing
provides. This asks whether the harness is still the program it says it is. A harness the check cannot see is named
as `NO LIFT FOUND` rather than passed, because a check that cannot see its subject and says "clean" is the fault
both files exist for.

## Running one by hand

CI is the reference: `tools/ci/harness-compile.sh` builds every `run.sh` it
finds, and `tools/ci/harness-run.sh` runs the ones on its list. A by-hand run is
worth doing before a push, and it only means something if it is called the way
CI calls it.

**Install the harness tools first.** `kotlinc` is not on a bare machine's PATH.
It lives in `tools/.cache/kotlinc/bin/kotlinc`, which is where
`bash tools/bootstrap.sh --harness-tools` puts it, at the version
`gradle/libs.versions.toml` names. A run started without that step stops with
`kotlinc: command not found` before it compiles anything - a missing tool, not a
harness fault - and `harness-run.sh` says so in its own words when
`tools/.cache/kotlinc/bin/kotlinc` is absent.

**Then call the harness's own `run.sh` from the repo root.** It is the only
entry point worth calling:

    bash tools/bootstrap.sh --harness-tools      # once per machine
    set -euo pipefail
    tools/verify/enginefinder/run.sh

Three conditions, and each of them has produced a green that the workflow then
contradicted when it was left out. `set -euo pipefail` in the calling shell,
because a harness that tolerates an unset variable by hand is a harness the
workflow will fail. The real `run.sh`, not its body lifted into a shell function,
because a function inherits the caller's options and working directory and a
`run.sh` does not. And the repo root as the working directory, because the
harness reads app source through `git -C "$ROOT"` and a `REF` of the app's older
tree.

The cache needs no clearing: each `run.sh` deletes its own work directory
(`rm -rf "$WORK"`) before it compiles, so a by-hand run starts cold by
construction. `tools/.cache` is the other kind of cache - the `kotlinc` and the
jars that a run needs in order to start - and it should stay.

**What this does not check.** `bootstrap.sh --harness-tools` proves that a `java`
is on PATH and nothing more: the comment at line 27 says java 17+, and the check
is `command -v java`, so a JDK 11 satisfies it and then fails inside `kotlinc`
with an error that reads like a fault in the harness. It is documented here
rather than enforced. `tools/ci/harness-compile.sh` does compare the major
version and names it in the failure, so a run in CI is covered; by hand,
`java -version` before the run is the whole workaround.

## When the working copy comes back wrong

A lane that resumes after a sandbox restart can find its checkout unusable in
two shapes. They look different and have the same answer.

- **Most of the tree is missing.** `git status` reports thousands of deletions
  and the files it names are not on disk. The sparse checkout never completed.
- **`not a GIT packfile`.** Anything that opens an object dies with
  `fatal: ... not a GIT packfile`, or the index itself will not read. The pack
  the clone wrote is truncated.

Neither is repaired in place. `git checkout -- .`, `git reset --hard` and
`git fsck --full` all read the pack that is already broken, and a pack rebuilt
by hand is a tree nobody can vouch for. Clone again, and do not clone the whole
history: a full network clone does not finish inside the minutes one call
allows.

    git clone --no-checkout --depth 1 --branch <branch> <url> <dir>   # about 5s
    cd <dir>
    git read-tree HEAD
    git checkout-index -a -f

`--no-checkout` fetches the pack and nothing else; `read-tree` fills the index
from the commit; `checkout-index` writes the working copy from the index. Each
of the last two is a fraction of a second on a disk that is working, and both of
them still work when a first checkout did not.

**Verify the tree before you patch it.** Every tracked file has to hash to the
blob the index names for it - `git ls-files -s` gives the blob, `git hash-object`
the file. A mismatch is a clone that failed quietly, and a patch applied to a
tree that is not what the branch says is worse than no patch.

**If the reads themselves fail** with `Input/output error`, or a git command
dies on a bus error, the volume under the working copy is having a bad minute.
That is transient and it is not the pack's fault: wait, and put the clone on
local disk rather than on the shared volume. Three lanes lost time to this in
one day, and every one of them lost it by retrying on the same volume.
