# The AutoTTS side of the script-family proof

`ScriptFam.java` is **AutoTTS's `com/vnspeak/autotts/a.java`**, lifted out of
`autotts_reference/v5.7.7.26/decompiled_java/` so its answers can be compared
with ours over every Unicode code point. `Main.java` and `Fam.java` are drivers.

| file | what it prints, one line per code point |
|---|---|
| `Main.java <langs>` | the resolved language — what `clsCLD2.d`'s fallback would use |
| `Fam.java` | `primary\|member,member,…` for the unfiltered family, **in iteration order** |

## What the reference is pinned to, and how

The other side of this harness is our Kotlin port — `Families.kt` and the table
it reads, `FamiliesData.kt`, in `app/src/main/java/com/sachinbaria/easyvoice` —
not the C++ core the port replaced.

Two files make up the reference, and `reference/PIN` holds the sha256 of both:

    version=5.7.7.26
    source=autotts_reference/v5.7.7.26/decompiled_java/com/vnspeak/autotts/a.java
    sha256_decompile=62a2f819…
    sha256_transcription=089633f1…

`run.sh` checks both hashes before it builds anything and **fails** — never
skips — when either file is missing or has changed. It then runs `lift.py`, which
lifts `a.java` mechanically and requires this file to carry the decompile's string
literals, in order: the hash says the transcription has not been edited since it
was pinned, and the literals say what it holds is still AutoTTS's table. Re-pinning
is a deliberate edit to `reference/PIN`, made with the diff in front of you.

(`autotts_reference/decompiled_java/` holds the same table from 5.7.7.18; the two
decompiles differ only in how CFR named one temporary inside `a.f()`. Either could
be pinned; this one is the newer.)

## Departures from the decompile

| where | what CFR emitted | what is here |
|---|---|---|
| package | `package com.vnspeak.autotts;` | dropped, so the class compiles in the default package |
| class name | `a`, which collides with its own inner class `a` | outer renamed `ScriptFam`; the inner `a` is untouched |
| `a.f()` | one `Object` used as `Set`, `Iterator` and `String` | named `members`, `scan`, `kept`; same control flow |
| `a.g()` | the `Set` parameter reassigned to its own `Iterator` | a separate `Iterator it` |
| every `new HashSet<>(Arrays.asList(…))` | verbatim | routed through `androidSet(…)` — **see below** |

The first four are what makes the decompile compile at all; none of them changes
an answer. The last one does, on some JDKs.

## `androidSet` is not a cosmetic change, and removing it invalidates the proof

Android's libcore keeps the classic constructor:

    public HashSet(Collection<? extends E> c) {
        map = new HashMap<>(Math.max((int) (c.size()/.75f) + 1, 16));
        addAll(c);
    }

**JDK 19 replaced it** with `HashMap.newHashMap(c.size())`, i.e. capacity
`ceil(size/0.75)`. For a **12-element** family that is table **32** on Android
and **16** on JDK 19+, and the iteration orders differ:

    Devanagari, table 32 (Android):  hi,new,mr,kok,bh,bho,awa,sa,mai,ne,raj,hne
    Devanagari, table 16 (JDK 21):   hi,new,mai,mr,kok,bh,ne,bho,awa,raj,sa,hne

Only the two 12-member families — Devanagari and the digit family — are
affected, and the order is exactly what `a.f` and `clsCLD2.d` walk to pick a
language. The first run of this proof reported a difference for those two
families; **our C++ was right and the harness was wrong**. `androidSet` restores
the Android form on whatever JVM the harness happens to run on.

Any future Java harness that compares collection order must do the same.
