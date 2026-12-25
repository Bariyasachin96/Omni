# Reviewing a harness, or a check, or a gate

Eleven rules, ten of them paid for on 2026-12-24. They are here together because they are one idea seen eleven
ways: a check must be able to tell you it is wrong. A check that cannot fail, or that fails for a reason it did
not measure, or that measures the neighbouring symbol, or that never applied at all, is worse than no check - it
is a green you will trust.

Before a harness or a check is called proven, it is reviewed against all eleven.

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

## 8. A lift knows what it owes, and a guard asks the question rather than keeping a list

A harness that lifts code out of the app has to carry everything that code calls. A list of names can be complete
today and short tomorrow, and it fails in one direction only: it exits on a name it holds and cannot find, and says
nothing when the lift is complete but no longer enough. The hole is in the direction nobody writes a test for.

The case: the clean-up of a failed language moved into `deleteOwnSources(dir, one)`, both halves called it, and
espeakunpack's lift had a call to a function it did not carry - so the compile gate went red on the commit that
moved it (run 51631186863, `Check.kt:130:13: error: unresolved reference 'deleteOwnSources'`). Worse, and this is
the part worth keeping: `compileRefusal` was ALREADY unlifted before that commit, and the error list did not name
it, because Kotlin reports only the first unresolved reference in a file. The gate was one error short of the
truth, and a gate that reports one error at a time against a file with two teaches you to fix in rounds.

So the fix is the question rather than a longer list: every private function the app file declares, which of those
the lifted text calls, which are missing - named with the line that calls them. A function the Driver provides is
excluded, because the harness deliberately replaces three things, and a guard that did not know that would fail a
tree that builds: the same defect in the other coat, a check accusing code of a fault it has not got.

And a lift says what it does not cover. The refusal path - a -5 reaching the record as `COMPILE:-5:0x2:<sentence>`
- is measured by nothing in this repository, and it is the exact path that produced the missing `en_rules` red.

## 9. A check that cannot tell a correct answer from the fault it looks for will report whichever its author expected

An assertion that only allows the answers its author pictured will eventually count a correct answer as a fault.
The number it then prints is not a measurement of the code; it is a measurement of how narrow the assertion was.

The case: chunkiso3's threaded half compared `iso3()` against the language read BEFORE the call and the language
read AFTER it. Four threads reassign languages every fiftieth read, so a chunk can change twice inside that window,
and the answer - correct for the language `iso3()` actually saw - matched neither candidate. It reported 1
difference in 800000 threaded reads, on run 51632665154, on a tree whose two app files were byte-identical to a tree
where the same harness was green. The fix was not to widen the tolerance: the chunk now records the iso3 answers of
every language it has held (recorded before the assignment, so a reader never sees one that is not yet in the set),
which is a question the race cannot falsify.

And the same rule catching its own author twenty minutes later: the first cut of that fix compared the ANSWER
("asm") against the chunk's LANGUAGES ("as") and reported 765487 differences in 800000 reads on a tree where the
app was right. It was caught only because the number was absurd.

So: a new or changed assertion is run against a tree known to be right before it is believed against one that is
not, and an implausibly large number is treated as a fault in the check rather than as a finding about the app.
Two of us wrote a false accusation on 2026-12-24 - this one, and an inventory that named two red harnesses as
proof of a change - and neither was caught by reading it.

## 10. "No state" is a claim about a path, and it must say which path wrote nothing

When a wait gives up because nothing recorded anything, the message is only as good as its ability to say WHICH
way through the code wrote nothing. Otherwise the reader is told that a thing did not happen, by the one component
that cannot see where it did not happen.

The case: `EngineCompatTest.aPiperVoiceDownloadsAndSpeaks` timed out on b8eb3408 with "timed out waiting for the
voice download (no state recorded)" - and that sentence was written on purpose, to replace a bare timeout. It was
still silent, because the state it reads is written at `PiperVoices.kt:1168`, inside the in-process watch, while
`start()` has two returns before it reaches there: line 633, `if (claimed.putIfAbsent(voice.key, true) != null)
return`, and line 636, `if (enqueue(ctx, voice, ...)) return`. A download that took either of those paths records
nothing at all, so "no state recorded" meant "one of two silent paths", which is what the reader already knew.

Two things to carry with it. If the stale claim at 633 is the answer, that is a real app bug - a claim held from an
earlier attempt in the same process - and not a harness fault. And the test itself did not lie: on 4e172957 it
reported "eSpeak NG's data could not be set up (COMPILE:-5:0x2: ... dictsource/en_rules: No such file or directory)"
and on b8eb3408 it reported the next thing honestly. Five reds that were two different reasons is a test that was
right twice.

## 11. An extraction that can return nothing must say whether nothing was found or the pattern does not fit

A pattern that matches nothing yields nothing, and nothing reads as a clean result. So every extraction, parse or grep
whose empty answer is legal has to distinguish the two cases and say which one it got: "there were none" is a fact
about the data, and "the pattern does not fit" is a fact about the check.

The case, twice in one hour on 2026-12-24. The audioemit verdict was to name the cases that failed, by reading
audio.py's `    <case>: <what is wrong>` lines - with four spaces of indent. audio.py writes two. The extraction
therefore returned nothing on every real tree, the `HARNESS CASES:` line would never have appeared, and the red would
have gone on saying only how many APIs failed: the exact silence the line existed to remove. It was caught because the
integrator ran the negative on the real tree instead of believing the extraction, and the empty case now prints
"(none named - its failures printed nothing this pattern reads)" rather than printing nothing at all.

The same shape is rule 7's `str.replace` that does not fail when its pattern is gone, and rule 9's check that cannot
tell a right answer from a wrong one. What is different here is the direction of the silence: rules 7 and 9 fail
loudly in the wrong place, and this one says nothing at all, which is indistinguishable from success.

## 12. A gate that counts can see a symbol that is extra, and never one that is missing

A count, a floor or a "nothing beyond this set" rule is a one-directional question: it answers "is there too much"
and stays green on "there is too little". So a gate written that way cannot report the absence it exists to catch,
and it is green exactly when the thing it guards has gone.

The case, 2026-12-25. `tools/check/native-exports.sh` asserts that a `libeasyvoice.so` exports nothing but `Java_*`
and `JNI_OnLoad`, and that it exports at least six `Java_` entry points. The shipped arm64 and armeabi-v7a
libraries export eight, all `EasyVoiceTtsService_*`, and the gate was green - on a library that implements none of
the five `Cld2Bridge_*` functions the Kotlin bridge calls, because `app/src/main/cpp/CMakeLists.txt` never listed
`bridge/cld2_bridge.cpp`. Nothing in the repository could see that: no harness builds the file, the app compile
resolves Kotlin to a declaration and needs no implementation behind it, and the one gate that reads the shipped
symbols only counts them. The owner's own checks screen found it on his phone, in the JVM's own words: "No
implementation found for int com.sachinbaria.easyvoice.Cld2Bridge.languageFromCode(java.lang.String)".

So a gate over a set of symbols, files, exports or entry points is asked two questions before it is trusted: can it
fail on absence, and does it name the members it requires rather than only how many there are. A floor of N is not a
list of N. Where the required set is known, the gate names it and asserts it present, per ABI, per artifact.

## A structural check proves structure, and only a compile proves a compile (2026-12-25)

Written after a tree was handed over as "invariants hold, ktcheck green" and did not compile.
ktcheck, ktimports, xmlcheck and tools/check/invariants.sh are all text over source: they prove
braces close, imports exist, resources resolve and stated rules hold. None of them resolves a name
to a declaration, so a file can pass every one of them while calling a function that is not there.
That is exactly what happened when the logging layer came back and three helpers it uses
(`askedAt`, `deviceName`, `mediaPlaying`) stayed deleted: ktcheck green, tree unbuildable.

Only a compiler proves a compile, and the compiler that names the FILE is tools/ci/harness-compile.sh:
each harness lifts real app files and builds them, so an unresolved name is reported against the
file that lost its declaration rather than as a class name in a CI log a cycle later. The app
compile is the last word, not the first check.

## A harness that builds or lifts the app inherits every app change (2026-12-25)

A harness that compiles or lifts app sources is red for every change the app makes to them, and almost
none of those reds are the app. In one day: the JNI bridge arrived and cld2tables stopped on a missing
jni.h; the same arrival truncated sources.py's source list to one file; the mediaPlaying guard reached for
a version constant the stand-in did not carry; the split load's two threads landed in a recorder that was
not thread-safe; Detection.kt arrived and selfcheck's file list did not carry it. Every one of those read
as a red about the app and every one was the harness.

The defence is not a checklist of app files - a checklist is a list that falls out of date, and this is the
same lesson as the one below. The defence is that a harness's failure NAMES WHICH SIDE IT IS ON: a compile
error in a lifted file is the stand-in or the file list, a CANNOT SEE line is the harness, and a figure that
moved is the one case where the app is the answer. Write the failure so that the side is readable from the
annotation, because the person reading it has one line.

## A note about a list must never live inside the list (2026-12-25)

Twice in one day a comment changed what a parser saw, in two different languages.

sources.py read the app's `add_library(easyvoice ...)` up to the first `)`, and a note written beside the
bridge's entry quoted the owner with "(owner," in it - so the list ended inside the quotation and returned
ONE source out of twenty-six. The harness then linked a library with no CLD2 in it and reported an undefined
symbol, which read as a bridge defect.

Then the first fix for selfcheck put its explanation INSIDE the kotlinc file list, and a `#` line inside a
backslash-continued command ENDS the command: every file after it was dropped and the compiler blamed a file
that had nothing to do with the change.

A note about a list belongs above it or below it, never in it, because the parser cannot tell a note from a
member. Both of these were found by reading the error rather than the code, which is the only reason they
were found at all.

## A red nobody can diagnose costs what no red costs, minus the trust (2026-12-25)

CANNOT SEE, or no verdict line at all, means the harness measured NOTHING - and that is a fault in the
harness, never a finding about the app. The reds of 2026-12-25 that read like findings about the app were
this sentence in different clothes: selfcheck exiting zero with no verdict line, speakpipe's oracle breaking
silently when a log line changed, the logger harness that no job ran, registernatives with its reason
sitting unread in the log, cld2tables stopping on an include path it was missing. Those are examples and not
a set - a fourth arrived before this paragraph was a day old - and the rule they are examples of is the one
that does not go stale: read a harness red as a question about the instrument first, and about the app second.

Two rules came out of one red, and the first of them is why the second was findable at all.

### A verdict line carries numbers, a cases line carries names

pipersplitload went red on 2026-12-25 and its annotation read `FAIL (1)` - one line, no
name in it. 181 had already tried to fix exactly that, by putting the names of the failed
checks into the verdict: `failed=1+both+sessions+made`. A name is not a number, and
harness-run.sh compares a verdict's figures against tools/ci/harness-baselines.tsv and
refuses a value that is not digits. So the figure could never be compared, the harness could
never be a known state, and it was red on every run whatever the app did, with the reason
reading "failed is not a number".

The fix for "the red does not say what failed" had produced "the red can never be green".
The names belong on a `HARNESS CASES:` line, which the runner appends to the annotation
after the baseline comparison and never parses as a figure.

What that bought, the same day: the next red's annotation read `HARNESS VERDICT: FAIL
pipersplitload checks=9 fails=1 ... | HARNESS CASES: pipersplitload 1+both+sessions+made`.
It named the check AND carried figures a baseline could compare, and that is the only reason
the failure was diagnosable at all. A red nobody can diagnose costs what no red costs, minus
the trust in the ones that do read.

### A harness that shares mutable state across the threads it lifts is measuring its own recorder

That second red was not the app. The lifted split branch creates the encoder and the decoder
session on two threads of a pool of two, and both arrive at the harness's `Factory.made`
through `createSession`, which was a plain ArrayList. `ArrayList.add` from two threads loses
an entry: measured on one box at 291 to 346 losses in 20000 two-thread adds, about 1.5%,
while CopyOnWriteArrayList lost none of 60000 in the same measurement. The check reads
`made.size`, so the harness failed roughly one run in seventy.

The tell is in the annotation, and it is worth knowing because it needs no reproduction: only
`1 both sessions made` failed, and in the same case `1 the pair is returned` passed. Both
sessions existed and were handed back, so only the count of them was wrong. An assertion pair
that disagrees with itself like that is about the instrument, not the subject. The other
confirmation needs no run either: the only file that differed between the green run and the red
one was another harness's Check.kt.

So: any harness that lifts code which runs on more than one thread must check what its OWN
recorders do under that. Atomics, or a thread-safe collection, or a structure only the test
thread touches - and the last of those has to be true of every path, not the obvious one.

And the sweep for it has to grep the right file. pipersplitload's own Driver names no thread
at all: the two threads are in the LIFTED text, so a grep of the harness files finds nothing
and reports clean - which is what a sweep of the wrong file always does. The file to read is
the generated one, or the app region the lift takes. A sweep that greps the wrong file is a
sweep that reports clean.
