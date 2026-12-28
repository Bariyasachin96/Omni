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
