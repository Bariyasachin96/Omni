#!/usr/bin/env python3
"""Decide which above-minSdk hits a reviewed guard already covers.

    tools/check/minsdk-guards.py <src-dir> <hits: File.kt:LINE:Symbol> [--explain]

WHY THIS EXISTS (2026-12-29). minsdk-api compiles the app against minSdk's own android.jar and reports every symbol
that does not exist there. kotlinc reports a call whether or not it can run: an `if (SDK_INT >= O) x.setPerformanceMode()`
is a hit exactly like an unguarded one. The first CI run of the check produced fourteen hits, eight of which sit behind
a guard the source plainly shows - on the same line, on the line the call continues from, behind an early return in
the enclosing function, or under an @RequiresApi on that function. Fourteen lines of allowlist would have recorded the
matcher's blindness as reviewed judgement, so the guards are read instead.

WHAT IT CANNOT DO, and says rather than guesses: a symbol that is not an Android API at all (a property of a class
that failed to compile because a compiler plugin was missing) is not distinguishable here - it is not a guard
question. Those are printed under UNJUDGED, not dropped.
"""
import os, re, sys

FUN = re.compile(r'^(\s*)(?:(?:private|internal|public|protected|override|open|suspend|inline|tailrec)\s+)*fun\s+([A-Za-z_][\w]*)')
CLASS = re.compile(r'^(\s*)(?:(?:private|internal|public|abstract|open|sealed|data|enum|annotation)\s+)*(?:class|object|interface)\s+([A-Za-z_][\w]*)')


def indent(line):
    return len(line) - len(line.lstrip())


def enclosing(lines, idx, pattern):
    """The nearest declaration above idx whose indentation is smaller than the line's."""
    me = indent(lines[idx])
    for k in range(idx - 1, -1, -1):
        m = pattern.match(lines[k])
        if m and len(m.group(1)) < me:
            return k, m
    return None, None


def guard_reason(lines, idx, symbol):
    line = lines[idx]
    # 0. THE HIT LINE IS ITSELF THE ANNOTATION (2026-12-29). PhoneSpeakerRoute's O is only ever the argument of
    # @RequiresApi, so a hit on that line has no function below it to look at and every rule that looks ABOVE the
    # enclosing function misses it. The annotation is the guard.
    # The line must BE the annotation, not merely mention it: an unguarded call with the comment
    # "// no @RequiresApi here, this is API 30" on the same line must survive, and a filter that can be talked out of
    # a finding by a comment is the failure this whole script exists to avoid.
    if 'RequiresApi' in line and line.lstrip().startswith('@'):
        return 'the hit is inside the @RequiresApi annotation that guards it'
    # 1. the guard and the call on the same line, guard first. The symbol is matched as a WHOLE TOKEN and only the
    # occurrence after the comparison counts: with a one-letter symbol, find('O') lands inside "VERSION" long before
    # the real VERSION_CODES.O, and the comparison then looks like it comes later than the call.
    cmp = re.search(r'SDK_INT\s*(>=|>|==)', line)
    if cmp:
        for tok in re.finditer(r'\b' + re.escape(symbol) + r'\b', line):
            if tok.start() > cmp.start():
                return 'SDK_INT comparison on the same line, before the call'
    # 2. the call is the continuation of an `if (...)` opened on an earlier line
    for k in range(idx - 1, max(-1, idx - 4), -1):
        prev = lines[k]
        if not prev.strip():
            continue
        if 'SDK_INT' in prev and re.search(r'SDK_INT\s*(>=|>|==)', prev):
            if prev.count('(') > prev.count(')') or prev.rstrip().endswith('('):
                return 'SDK_INT comparison opened on line %d, which this line continues' % (k + 1)
        if prev.count('(') <= prev.count(')'):
            break
    # 3. an early return in the enclosing function. If the hit line is itself a one-line function declaration, that
    # line IS the function, and scanning the whole file for an early return would clear a hit from an unrelated
    # function above it - so with no enclosing function found, this rule does not apply at all.
    if FUN.match(line):
        fk = idx
    else:
        fk, _ = enclosing(lines, idx, FUN)
    if fk is not None:
        for k in range(fk, idx):
            if 'SDK_INT' in lines[k] and re.search(r'SDK_INT\s*<', lines[k]) and 'return' in lines[k]:
                return 'the enclosing function returns early on an SDK_INT check at line %d' % (k + 1)
    # 4. @RequiresApi on the function, or on the class that holds it
    if fk is not None:
        for k in range(max(0, fk - 4), fk + 1):
            if '@RequiresApi' in lines[k] or '@androidx.annotation.RequiresApi' in lines[k]:
                return '@RequiresApi on the function declared at line %d' % (fk + 1)
        ck, cm = enclosing(lines, fk, CLASS)
        if ck is not None:
            for k in range(max(0, ck - 4), ck + 1):
                if 'RequiresApi' in lines[k]:
                    return '@RequiresApi on the class declared at line %d' % (ck + 1)
    return None


def main():
    src, hits_path = sys.argv[1], sys.argv[2]
    explain = '--explain' in sys.argv
    kept, guarded, unjudged = [], [], []
    for raw in open(hits_path, encoding='utf-8'):
        raw = raw.strip()
        if not raw or ':' not in raw:
            continue
        parts = raw.split(':')
        if len(parts) < 3 or not parts[1].isdigit():
            unjudged.append((raw, 'no line number in the hit'))
            continue
        name, line_no, symbol = parts[0], int(parts[1]), ':'.join(parts[2:])
        path = os.path.join(src, name)
        if not os.path.exists(path):
            unjudged.append((raw, 'the file is not in the source tree'))
            continue
        lines = open(path, encoding='utf-8', errors='replace').read().split('\n')
        if line_no < 1 or line_no > len(lines):
            unjudged.append((raw, 'line %d is past the end of the file' % line_no))
            continue
        reason = guard_reason(lines, line_no - 1, symbol)
        if reason:
            guarded.append((raw, reason))
        else:
            kept.append(raw)
    for raw, reason in guarded:
        if explain:
            sys.stderr.write('  guarded  %-58s %s\n' % (raw, reason))
    for raw, reason in unjudged:
        sys.stderr.write('  UNJUDGED %-58s %s\n' % (raw, reason))
    sys.stderr.write('minsdk-guards: %d behind a guard, %d not covered by any guard, %d unjudged\n' % (len(guarded), len(kept), len(unjudged)))
    for raw in kept:
        print(raw)
    return 0


if __name__ == '__main__':
    sys.exit(main())
