# tools/verify/replay -- CLD2's answers, recorded once, so a Kotlin port can be proven

Eleven functions in `app/src/main/cpp/tts_engine_core.cpp` are the last thing
between the app and a Kotlin detector, and every one of them asks CLD2. A Kotlin
port of them cannot be checked against CLD2 on a JVM, so this records CLD2's
answers once, with the exact bytes and hint that produced them, and replays them
with no CLD2 in the process.

| file | what it is |
| --- | --- |
| `cases.py` | the cases: 703 texts the app reads (from `tools/verify/cld2tables/gen_corpus.py`) + one sample of every Unicode script the tables are generated from + 12 bilingual texts, under two hint sets |
| `mkcopy.py` | makes the core copy: the app's own code with only the CLD2 boundary renamed to `Replay::` |
| `expose.inc` | appended to that copy; calls the eleven functions where they are and prints what each answered |
| `replay_shim.h`, `replay_shim_record.cpp` | the record build of the boundary: forward to CLD2, write the answer down |
| `replay_shim_stub.cpp` | the stub build: answer from the corpus, no libcld2 linked at all |
| `recorder.cpp` | the driver that writes the corpus |
| `check.cpp`, `check.sh` | replays every case against the corpus and compares, one window per function |
| `stub/RecordedCld2.kt` | the same stub for the Kotlin side, plus `StubCheck.kt` which replays every recorded answer through it |
| `gate.sh` | breaks each function on purpose and shows its window fails, by name |
| `corpus/replay.corpus` | the recorded corpus |

## Running it

```sh
tools/ci/clone-cld2.sh                 # once
tools/verify/replay/record.sh          # record; records twice and diffs
tools/verify/replay/check.sh           # all eleven windows
tools/verify/replay/check.sh cld2Pick  # one window, by name
tools/verify/replay/stub/run.sh        # the Kotlin stub, field for field
tools/verify/replay/gate.sh            # all eleven mutations
```

## What green means

`record.sh` records twice, from the same build, and diffs the two files byte for
byte. A corpus that changes between runs cannot pin anything, so anything
but `recorded twice, byte-identical` is a failure.

The corpus header carries the CLD2 commit, a hash of every CLD2 source compiled
into it, the app commit and a hash of the recorder. `check.sh` refuses a corpus
recorded from a different CLD2 than the tree it is being replayed in.

Measured on 2026-12-23, CLD2 `b56fa78`:

```
corpus   1,776 cases, 11,182 CLD2 answers, 60,384 function records, 170 languages
replay   PASSED -- 11 windows, 0 misses
stub     PASSED -- 11,182 answers served, field for field, 0 misses
gate     PASSED -- 11 of 11 windows fail when their function is broken

The corpus grew on 2026-12-24: eight texts, twelve cases, for the four
sentence-end characters it could not see (see the portreplay README). Recorded
twice, byte-identical, and replayed green on the same CLD2.
```

## What it does not prove yet

The eleven windows run the **native** functions through the recorded answers.
That proves the corpus is complete (every answer the span walk needs is in it)
and that the stub is faithful. It does not prove a Kotlin port, because there is
no Kotlin port of these eleven functions in this tree yet. When one lands, its
window runs the same corpus with `RecordedCld2` in place of CLD2, and the bar is
the same: every record identical, and a red that names the function and the case.

THE PORT'S ARM LIVES BESIDE THIS ONE: `tools/verify/portreplay` asks the
Kotlin port the same question over this corpus, and its README records what it
found -- 14 cases where the port's own chunker differs from the core's, and a
green over all 1,752 once the chunks are the core's.

`sentenceEndBetween` is asked about every pair of chunks, not just neighbours --
the first version of this harness asked only neighbours, recorded 1,752 answers
of "no", and was a window that could only say one thing. Pairing every pair puts
a middle chunk's full stop between two others and the corpus now records 2,222
"yes" answers beside the "no" ones.

## The gate

Each mutation is one targeted edit to a copy of the core -- a threshold moved, a
filter dropped, a branch inverted -- and the window that owns that function must
then fail, by name. A mutation that no longer applies exactly once is a failure
too, so a gate that has rotted cannot report a pass.

## MERGING THIS BRANCH — READ THIS FIRST

Never merge instinct/kotlin-port into instinct/integration wholesale. This branch is BEHIND integration on
`app/src/main/cpp/tts_engine_core.cpp`, and taking this branch's copy of that file REMOVES the iso-map
concurrency fix that landed on integration: `g_iso2to3Mutex`, the immutable snapshot, and the
build-beside-and-swap in `setIsoMap` all disappear, back to a plain `unordered_map`. That is the crash the
concurrency audit fixed, and a naive merge undoes it silently.

So: merge or cherry-pick only the Kotlin port files and `tools/verify/replay`, and leave
`app/src/main/cpp/tts_engine_core.cpp` on integration's version. If a port commit needs something from that
file, rebase the branch onto integration first and resolve that file deliberately, with the iso-map fix intact.

Also: this branch adds lines to `app/src/main/cpp/unicode_tables.h`, which can move the segmenter, and two
windows run over `buildMixChunks`' chunks. If the chunking moved, the corpus must be re-recorded on the branch
before its windows mean anything.
