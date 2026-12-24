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
only say "no" would be a window that tests nothing; the corpus reads 654 "yes"
and 662 "no" over the core's chunks.

It also prints which of the thirteen sentence-end characters the corpus can see,
because a corpus that never puts one of them where the walk looks does not test
it. On 2026-12-24 that line named four it could not see -- `U+061B` (Arabic
semicolon), `U+061F` (Arabic question mark) and `U+FF01` (fullwidth exclamation)
in no case at all, and `U+0965` (double danda) in two cases but never in a place
the walk scans. `cases.py` now carries twelve cases that put them there, and all
thirteen are covered.

WHERE A MARK HAS TO SIT TO BE SEEN. A neutral character stays inside the run it
follows, so a full stop at the END of a chunk is inside that chunk's last run
and the tail scan starts after it: the first attempt at covering `U+0965` put it
there and the mutation that drops it stayed green, correctly. A mark in a chunk
BETWEEN the two being asked about is scanned whole, so that is where the cases
put it -- three chunks, the mark in the middle one.

## What it found, and the fix (2026-12-24)

Run against the **port's own chunker**, 14 of the 1,776 cases differed -- and
the difference was not in `sentenceEndBetween`. The port's `MixChunker` built a
different chunk list from the core's `buildMixChunks` on those 14 texts, so the
window was asked about different pairs. The first was case 80 (`hi,en,gu`),
whose text holds a literal backslash between a Devanagari run and a Latin one:

```
core    2:'नमस्ते' | 1:'\0' | 2:'दुनिया 😀' | 1:'\0 Hello Bold\0end'
port    2:'नमस्ते\0दुनिया 😀\0 ' | 1:'Hello Bold\0end'
```

Every one of the 14 holds either a backslash (U+005C) or a zero-width joiner
(U+200B, U+200C) and nothing else, and both come from one line:
`Segmenter.isPunctRun`. The port replaced the core's block test (U+2000-206F)
with Unicode's General_Category P*/Zs, which was right for the danda and the
Arabic comma and also moved two classes the core never moved:

* the backslash became a punct run. The core keeps it out on purpose --
  `cpIsAsciiPunct` excludes U+005C while `cpIsPosixPunct` includes it.
* U+200B..U+200F, U+2028..U+202E, U+2044, U+2052 and U+2060..U+206F stopped
  being punct runs: they are format characters and separators, not punctuation.

`isPunctRun` now keeps the UCD test for every script's punctuation and restores
those two, so the port chunks the way the core does. After the change the
window is green on all 1,776 cases **with the port's own chunker** (654 yes, 662
no), and `tools/verify/segmenter/run_kotlin.sh` is still identical to AutoTTS
over its 202,176 cases apart from the known pound sign.

`native-chunks.sh` and `EV_CHUNKS` stay: they are how the sentence walk is
judged without the chunker in the way, and how the next disagreement will be
attributed in one run instead of an afternoon.

## The gate

Four mutations of a copy of `Spans.kt`, each checked to apply exactly once, and
each must make the window fail by name: the danda dropped from the thirteen
characters, the double danda dropped, the `isSentenceEnd` test dropped so any gap
counts, and an off-by-one that skips the last text in the cross-text walk. The mutations run
against the core's chunk lists, so a red can only be the sentence walk.
