#!/usr/bin/env python3
"""A DELETION MUST NOT MOVE A STATEMENT INTO A BRANCH IT WAS NOT IN (2026-12-24).

The logging removal deleted calls that were the ENTIRE body of an `if`/`else` header with no
braces. Two things follow from that, and only one of them is visible to the compiler:

  if (reloaded != 0)
      EasyVoiceLogger.error(...)      <- deleted
  espeakVoiceSet = null               <- was ALWAYS run; now the if's body

That compiles, and it silently changes what the statement below is guarded by. Three such sites
were found by hand on the removal branch (two in PiperEngine.kt, one in InAppPlayer.kt) and the
first was only caught because the build happened to break on a different one.

THE RULE, and it is the one that separates the two shapes: a header is bodyless when its
parentheses balance and NOTHING follows them - no `{`, no statement on the same line. A header
like `if (x) call()` has a body already and is never a risk. A deleted log line whose pre-image
line above it is a bodyless header, while that header still exists in the head, has moved the
statement below it into the branch.

    tools/check/absorbed.py <base> [head]     exit 1 and name each site, or exit 0

Runs on a push against the commit it replaced; see .github/workflows/absorbed-statements.yml.
No dependencies beyond git and the standard library.
"""
import re
import subprocess
import sys

LOG = re.compile(r'\b(?:EasyVoiceLogger|TraceLog|Trace|Log)\s*\.')
HEADER = re.compile(r'^(?:\}\s*)?(?:else\s+)?(?:if|while|for)\s*\(')
BARE_ELSE = re.compile(r'^(?:\}\s*)?else\s*$')


def git(*args):
    r = subprocess.run(['git'] + list(args), capture_output=True, text=True)
    if r.returncode != 0:
        return None
    return r.stdout


def bodyless(header):
    """True when this line is a branch header with no body on it or after it on the same line."""
    t = header.strip()
    if not t or t.startswith('//') or t.startswith('*'):
        return False
    if BARE_ELSE.match(t):
        return True
    m = HEADER.match(t)
    if not m:
        return False
    i = t.index('(')
    depth = 0
    for j in range(i, len(t)):
        c = t[j]
        if c == '(':
            depth += 1
        elif c == ')':
            depth -= 1
            if depth == 0:
                rest = t[j + 1:].strip()
                # nothing after the parentheses, or only a comment: no body on this line
                return rest == '' or rest.startswith('//')
    return False


def lines_of(ref, path):
    out = git('show', ref + ':' + path)
    return None if out is None else out.split('\n')


def changed_files(base, head):
    out = git('diff', '--name-only', base, head)
    return [] if out is None else [f for f in out.split('\n') if f]


def deleted_log_lines(base, head, path):
    """(old line number, text) for every deleted line that carried a log call."""
    out = git('diff', '-U0', base, head, '--', path)
    if out is None:
        return []
    found = []
    cursor = None
    for line in out.split('\n'):
        m = re.match(r'^@@ -(\d+)(?:,\d+)? ', line)
        if m:
            cursor = int(m.group(1))
            continue
        if line.startswith('---') or line.startswith('+++'):
            continue
        if cursor is None:
            continue
        if line.startswith('-'):
            text = line[1:]
            if LOG.search(text):
                found.append((cursor, text))
            cursor += 1
        elif line.startswith('+'):
            continue
        else:
            cursor += 1
    return found


def find_header(new_lines, header_text, near):
    """Where the surviving header sits in the head: nearest occurrence to the pre-image line."""
    want = header_text.strip()
    best = None
    for i, l in enumerate(new_lines):
        if l.strip() == want:
            if best is None or abs(i - near) < abs(best - near):
                best = i
    return best


def absorbed_statement(new_lines, index):
    j = index + 1
    while j < len(new_lines):
        t = new_lines[j].strip()
        if t and not t.startswith('//') and not t.startswith('*'):
            return t
        j += 1
    return '(end of file)'


def main():
    if len(sys.argv) < 2 or sys.argv[1] in ('-h', '--help'):
        print('usage: tools/check/absorbed.py <base> [head]', file=sys.stderr)
        return 2
    base = sys.argv[1]
    head = sys.argv[2] if len(sys.argv) > 2 else 'HEAD'
    # A FIRST PUSH HAS NO PRE-IMAGE, and saying so is not the same as passing: the message says what
    # was not checked. A ref that does not exist is a different thing - a broken call - and it fails.
    if set(base) == {'0'}:
        print('absorbed: first push on this branch, no pre-image to compare - not a pass, nothing to check')
        return 0
    if git('cat-file', '-t', base) is None:
        print('absorbed: base ' + base + ' is not a commit in this clone', file=sys.stderr)
        return 2
    if git('cat-file', '-t', head) is None:
        print('absorbed: head ' + head + ' is not a commit', file=sys.stderr)
        return 2
    bad = []
    for path in changed_files(base, head):
        if not path.endswith(('.kt', '.java')):
            continue
        old = lines_of(base, path)
        new = lines_of(head, path)
        if old is None or new is None:
            continue
        for old_no, text in deleted_log_lines(base, head, path):
            # THE HEADER MAY BE THE DELETED LINE ITSELF: "} else EasyVoiceLogger.debug(...) { ... }" is a
            # header and its body on one line, and deleting it leaves "} else" behind. Strip the call and
            # ask the same question of what is left.
            m = LOG.search(text)
            fragment = text[:m.start()].rstrip() if m else ''
            if fragment and bodyless(fragment):
                at = find_header(new, fragment, old_no)
                if at is not None:
                    bad.append((path, at + 1, fragment.strip(), absorbed_statement(new, at)))
                    continue
            if old_no < 2 or old_no - 2 >= len(old):
                continue
            header = old[old_no - 2]
            if not bodyless(header):
                continue
            at = find_header(new, header, old_no)
            if at is None:
                continue  # the header went too, so nothing was left behind to absorb it
            bad.append((path, at + 1, header.strip(), absorbed_statement(new, at)))
    if bad:
        for path, line, header, statement in bad:
            print('ABSORBED ' + path + ':' + str(line) + ': deleting the log call under "' + header +
                  '" made this line the branch body: ' + statement)
        print('absorbed: ' + str(len(bad)) + ' statement(s) moved into a branch by a deletion')
        return 1
    print('absorbed: no deletion moved a statement into a branch')
    return 0


if __name__ == '__main__':
    sys.exit(main())
