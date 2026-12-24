#!/usr/bin/env python3
"""A trace line may not print a constant where a measurement belongs.

The owner's rule (2026-12-24): every value on a trace line is read at that call,
and no line claims a cause it did not observe. That is a review rule, and this is
the part of it a grep can decide.

What it looks at: the string literals inside a Trace/TraceEnv/TraceHooks call.
What it flags:
  1. a MEASUREMENT field written as a literal -- `"count=0"`, `"ret=-1"`,
     `"ms=0"`, `"status=0"`. The value belongs in the expression: `"count=" + n`.
  2. a VERDICT word as a value -- `ok`, `failed`, `dead`, `alive`, `killed`,
     `crashed`, `gone`, `hung`, `broken`, `works`. Those are conclusions; a line
     carries the branch that ran (`why=speakReturnedError`) or the platform's own
     word, never our reading of it.

It cannot see a variable that holds a constant. It is a floor, not a proof.
"""
import os
import re
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import evpaths

MEASUREMENTS = ('ret', 'ms', 'count', 'prev_count', 'prev_ago_ms', 'len', 'level',
                'status', 'keys', 'size', 'bytes', 'free', 'total', 'pid', 'uid',
                'rate', 'pitch', 'code', 'granted', 'answer', 'pool', 'clients',
                'index', 'id', 'sdk', 'up_ms', 'since_boot_ms', 'heap_used_kb')
VERDICTS = ('ok', 'failed', 'dead', 'alive', 'killed', 'crashed', 'gone', 'hung',
            'stuck', 'broken', 'works', 'fine', 'success')
CALL = re.compile(r'\b(Trace|TraceEnv|TraceHooks)\.[a-zA-Z]+\(')
LITERAL = re.compile(r'"([^"\\]*(?:\\.[^"\\]*)*)"')
MEASURED = re.compile(r'\b(' + '|'.join(MEASUREMENTS) + r')=(-?\d+(?:\.\d+)?|true|false)\b')
VERDICT = re.compile(r'\b(' + '|'.join(VERDICTS) + r')\b')
# A field is `key=value` inside the literal. The event name ("e=write.failed") is a
# branch name and is allowed: it says which path ran, not what it concluded.
FIELD = re.compile(r'(?<![\w.])(\w+)=([^\s]+)')


def scan(path):
    problems = []
    raw = open(path, encoding='utf-8').read()
    for number, line in enumerate(raw.split('\n'), 1):
        code = line.split('//')[0]
        if not CALL.search(code):
            continue
        for literal in LITERAL.findall(code):
            if MEASURED.search(literal):
                problems.append((number, 'constant where a measurement belongs: "%s"' % literal))
            for key, value in FIELD.findall(literal):
                if VERDICT.search(value):
                    problems.append((number, 'verdict in %s=%s' % (key, value)))
    return problems


def main():
    root = os.path.join(evpaths.kotlin_dir())
    found = 0
    for base, _, files in os.walk(root):
        for name in sorted(files):
            if not name.endswith('.kt'):
                continue
            path = os.path.join(base, name)
            for number, problem in scan(path):
                found += 1
                print('%s:%d: %s' % (os.path.relpath(path, root), number, problem))
    print('trace-fields: %d problem(s)' % found)
    return 1 if found else 0


if __name__ == '__main__':
    sys.exit(main())
