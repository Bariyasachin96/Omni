# tools/verify/portreplay -- the Kotlin span walk, against CLD2's recorded answers

`tools/verify/replay` records what CLD2 and the native span walk answered, and
its `check.sh` replays those answers through the **native** functions. That
proves the corpus and the stub; it says nothing about a port. This is the arm
that asks the port.

| file | what it is |
| --- | --- |
| `run.sh` | compiles the port's `UnicodeData`, `Spans`, `MixChunker`, `Segmenter`, `FancyFold` out of `app/src` with `kotlinc`, runs `PortCheck` over the corpus |
| `PortCheck.kt` | the window: for each case, build the chunks, scan their runs, ask `Spans.sentenceEndBetween` over every pair of named chunks, and compare the recorded line |
| `native-chunks.sh`, `chunkdump.cpp` | the **core's** chunk list for every case, built from the app's own `buildMixChunks`, so the sentence walk can be judged without the port's chunker in the way |
| `gate.sh` | breaks a copy of `Spans.kt` three ways; each must make the window fail by name |

## Running it

```sh
tools/verify/portreplay/run.sh                                  # the port's own chunker
tools/verify/portreplay/native-chunks.sh                        # the core's chunk lists
EV_CHUNKS=/tmp/.../chunks.tsv tools/verify/portreplay/run.sh    # the sentence walk alone
tools/verify/portreplay/gate.sh                                 # the three mutations
```

Needs `kotlinc` (`tools/bootstrap.sh --harness-tools`), a JDK 17 or newer, and
for `native-chunks.sh` g++, python3 and the CLD2 sources the core includes. No
CLD2 library is linked and no detector is in the process.

## What green means

Every case's `sentenceEndBetween` record -- the bit string over every pair of
named chunks, exactly as `expose.inc` asked it -- comes back identical, and the
run prints how many "yes" and "no" answers it actually read. A window that could
only say "no" would be a window that tests nothing; the corpus reads 646 "yes"
and 602 "no" over the core's chunks.

It also prints which of the thirteen sentence-end characters the corpus can see.
Three of them -- `U+061B` (Arabic semicolon), `U+061F` (Arabic question mark),
`U+FF01` (fullwidth exclamation) -- are in no case text at all, so no green here
covers them.

## What it found on its first run (2026-12-24)

Run against the **port's own chunker**, 14 of the 1,752 cases differ -- and the
difference is not in `sentenceEndBetween`. The port's `MixChunker` builds a
different chunk list from the core's `buildMixChunks` on those 14 texts, so the
window is asked about different pairs. The first is case 80 (`hi,en,gu`), whose
text holds a literal `\0` (backslash, zero) between a Devanagari run and a Latin
one:

```
core    2:'नमस्ते' | 1:'\0' | 2:'दुनिया 😀' | 1:'\0 Hello Bold\0end'
port    2:'नमस्ते\0दुनिया \0 ' | 1:'Hello Bold\0end'
```

The core gives the backslash a Latin chunk of its own; the port keeps it in the
run it is in. Given the **core's** chunk lists, the window is green on all 1,752
cases: `sentenceEndBetween` itself is identical everywhere the corpus reaches.
So the open item is the chunker, not this function.

## The gate

Three mutations of a copy of `Spans.kt`, each checked to apply exactly once, and
each must make the window fail by name: the danda dropped from the thirteen
characters, the `isSentenceEnd` test dropped so any gap counts, and an
off-by-one that skips the last text in the cross-text walk. The mutations run
against the core's chunk lists, so a red can only be the sentence walk.
