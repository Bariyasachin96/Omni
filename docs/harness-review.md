# Reviewing a harness, or a check, or a gate

Seven rules, six of them paid for on 2026-12-24. They are here together because they are one idea seen seven
ways: a check must be able to tell you it is wrong. A check that cannot fail, or that fails for a reason it did
not measure, or that measures the neighbouring symbol, or that never applied at all, is worse than no check - it
is a green you will trust.

Before a harness or a check is called proven, it is reviewed against all seven.

## 1. Every assertion names the exact symbol it means

An assertion must name the symbol it is about, and a mutation of the *neighbouring* symbol must prove it does
nothing. If mutating the thing next door makes it fire, it was never aimed.

The case: #43/#49's slices moved from `download()` to `downloadInPlace()`/`finishInstall()` with the downloader
rewrite, and the assertions kept passing against regions that had been rearranged. When they were re-cut, each
one was proven by mutating the region it names and watching the named line fire.

## 2. A reading must name the thing that made the difference

Never a summary in its place. "It differs" is not a reading; "the new arm delivers an onDone the old arm never
delivered" is.

The case: the inapplayer comparison could only say `old != new`, so a completion the old player LOST counted as a
failure against the new one. It took reading two seeds' records - same end time, old heard 68 frames against the
new arm's 293 - to see that the old arm had lost the head of a chunk.

## 3. Every negative control names the line it mutates, and the harness fails when the mutation stops applying

A negative control that controls nothing reads as proof: the file says the fault is covered, and it is not.

The case: four of the eight EV_NEG controls in inapplayer each mutated a line the player no longer had, and each
exited "changed nothing" - silently, until a guard was added that fails when a mutation does not apply. A green
that measured nothing is at least visible once you look; a negative that controls nothing is not. It happened
twice more the same night, in speakpipe: norate's replacement required a line that a comment had taken the place
of, and a dead control came back to life only because the guard refused to let the mutation match nothing.

THE GUARD ITSELF IS LOAD-BEARING AND IS PROTECTED. Nobody removes it or weakens it, and a patch that does must
say in its message what it replaced it with. A rule whose enforcement can be deleted without anything noticing
is a rule that will be deleted: both dead controls above were invisible to every person who read them, and the
guard is the only thing that made either of them loud.

## 4. An anchor must not hardcode a return type

Name the type separately, or anchor on something that survives a change of answer. A change of return type must
produce ONE named failure, not eight at once.

The case: three times in one night. Invariant #49's sed anchors ended `: Boolean {`, and when the function
started answering `SetupFailure?` both extractions came back empty and all eight sub-checks failed for one
reason - and an empty string satisfied the "nothing of eSpeak's is called here" line. Then `: SetupFailure? {`
did the same when the answer became `Setup?`. The anchors are `[^{]*{` now.

## 5. A type change enumerates every caller and every reader by grep, and the report lists them

The compile is the backstop, not the check. It catches the callers that fail to build and says nothing about a
caller that still compiles and now reads the wrong thing.

The case: for 131 (awaitLanguage answering `SetupFailure?`) every caller was enumerated - four of them, three of
which the patch itself did not name. For 137 (the same function answering `Setup?`) the invariants and two
planted negatives were checked and the callers were not, and app-compile went red on
`PiperSpeakTest.kt:132: Unresolved reference 'name' on receiver of type 'PiperEngine.Setup'`. Same check, one
patch later, skipped.

That is also the shape of the worst bug of the day: the downloader that finished in three seconds and said
nothing for twenty minutes, because nothing was watching. A caller that still compiles and reads the wrong
thing is the same silence one layer up.

## 6. A running action is disabled AND says it is running

While a long action is in flight its button is disabled, and the screen announces what is happening. A disabled
button that says nothing is worse than an enabled one for a blind user: it reads as broken rather than busy. The
in-flight guard underneath stays as well, as the second line of defence - a screen reader can deliver a tap from
a stale node after the tree has already changed.

The case: the owner tapped Download twice on a voice and two pairs of requests went out over mobile data. The
screen swaps Download for Cancel while a download runs and the status line already announces itself, but a
process that restarted mid-download knew nothing about the running work, so it offered Download for a voice that
was already arriving. The state the screen reads now includes a download the system is running on our behalf,
and the guard holds the same claim the button's absence does.

## 7. An injection by source replacement asserts that the replacement took effect

A harness that installs something by replacing source text - a virtual clock, a mutation, a stub - does not fail
when its pattern is gone. `str.replace` returns the string unchanged and says nothing. So the moment the line it
patches is deleted or reworded, the injection silently stops applying and the harness runs on the real thing:
every assertion downstream then measures the machine it was supposed to be isolated from, and passes.

The rule: a replacement names the line it replaces, counts what it replaced, and fails loudly on zero.

The case: inapplayer installs its virtual clock by replacing `private fun nowNs(): Long = System.nanoTime()`
with `Clock.nowNs()`, and that one line is the whole of its timing. Ranked 19 would have deleted
`reportTrace("failed")`, which sits inside the block `nofailflush` mutates and next to the line the clock
injection replaces. The patch would have shipped a harness whose clock was no longer virtual, whose timing
assertions measured real nanoseconds, and whose negatives would all still have passed: neither the harness nor
any control would have gone red, and the clock would simply have become real.

That one was found before the change it describes rather than after, which is the first time today a rule has
arrived ahead of its defect instead of behind it.
