# Corrections to the port survey (2026-12-25)

The survey was delivered as a message on 2026-12-25 and is the document the
owner was given the size of this work from. Where it is wrong, it is corrected
here rather than left standing, with the evidence and the consequence.

## 1. "The port touches no app code and leaves the C++ path identical"

**What was claimed.** That the port is additive: fifteen new Kotlin files, one
bridge, generated table lines, and no change to anything the app already runs,
so `instinct/integration`'s native behaviour is untouched.

**What is actually true.** `app/src/main/cpp/unicode_tables.h` is compiled into
`tts_engine_core.cpp`, and the version carried by the port branch changes what
`foldCodepoint` answers for **85 code points**. So on a branch that carries that
header, the NATIVE fold is not identical to integration's. The claim was true of
every Kotlin file and false of this one header.

**The evidence**, from `tools/verify/unicode/run.sh`, which dumps the real
functions over all 1,112,064 code points for the branch's tables and for
`09cd2d24`'s and compares them field by field:

    changed from the old tables: fold 85, emoji 0, letter 0, family 0

and the 85, compared code point by code point:

| group | count | example |
| --- | --- | --- |
| phonetic superscripts and subscripts (U+1D2C-U+1D42, U+1D62-U+1D65, U+209D-U+209F) | 25 | U+1D2C -> `A` |
| double-struck italic capitals (U+2145-U+2149) | 5 | U+2145 -> `D` |
| Latin Extended-C (U+2C7C, U+2C7D) | 2 | U+2C7C -> `j` |
| modifier letters (U+A7F1-U+A7F4) | 4 | U+A7F1 -> `S` |
| Latin small q with hook (U+107A5) | 1 | U+107A5 -> `q` |
| outlined Latin letters and digits (U+1CCD6-U+1CCF9) | 36 | U+1CCD6 -> `A` |
| circled italic C and R (U+1F12B, U+1F12C) | 2 | U+1F12B -> `C` |
| segmented digits (U+1FBF0-U+1FBF9) | 10 | U+1FBF0 -> `0` |

**All 85 are ADDITIVE: in every one the old table folded nothing (identity) and
the new one folds to an ASCII base letter or digit. Not one existing mapping
changed target.** That is the whole difference: the port's fold table reaches
characters the old one left alone, all of them Latin letters or digits written
as a variant shape.

**The consequence, stated rather than implied.** Text containing one of those 85
now folds where it did not, so it reaches the segmenter as an ASCII letter and
can take a different voice than it did before. The Kotlin `FancyFold` was
generated from the same table, so the port and the table agree with each other;
what is not true is that the C++ path on a branch carrying this header is
byte-identical to integration's. The switch-over has to account for those 85
explicitly, or the header comes off and the Kotlin is regenerated from
integration's table.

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
