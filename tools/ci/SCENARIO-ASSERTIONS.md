# Before you assert anything in a scenario

2026-12-23 cost a day to four measurements that lied. Every one of them compiled, every one of them ran, and every
one of them reported something that was not true:

- an evidence file that named nothing, read by a scenario that never wrote it;
- a zero-byte read counted as "the app saved no list" — a fact about the read, reported as a fact about the app;
- a wait for the saved list to *change*, standing in for the assertion that the list was right;
- an engine listed with no voices, called green because its package name appeared in a list.

Three of those are mechanical and `tools/ci/harnessaudit.py` looks for them. The fourth is not, and this file is
about the fourth.

## Name the fact the user cares about

"Google's engine is in the app's list" is not the fact. The fact is "the phone speaks with Google's engine". A
list entry is a proxy for it: the entry can be there while the engine has no voices, cannot bind, or is never
picked. When the owner says "it does not speak", a green list entry is the harness agreeing with itself.

## If you assert a proxy, say so in the scenario

Write down, next to the assertion, which proxy it is and what would make it lie. One line is enough:

    # PROXY: the engine's package is in the persisted list. It lies if the engine is listed with no voices or
    # cannot bind -- which is exactly the owner's symptom, so stub-empty and stub-slow assert a bind as well.

A proxy with its failure mode written down is honest and reviewable. A proxy presented as the fact is how a
green run hides the bug it was built to find.

## The other three, in one sentence

Inputs must be proven, by provenance and presence, before they are interpreted: the file is the one this scenario
wrote, it returned something, and what you waited for is asserted rather than assumed. `harnessaudit.py` reports
those three; it never fails a build, and neither does this note. They are both there to be read.
