#!/usr/bin/env python3
"""A LIFT THAT USES SOMETHING NOTHING PROVIDES (2026-12-23).

The harnesses in tools/verify lift the app's own functions out of its sources into a generated Kotlin file and
compile that against a scaffolding. When the app adds a line inside a lifted function that writes a property, or
calls a function, the scaffolding does not have -- queryThrewLastTime in enginefinder and clearUnavailable in
enginewait, both on 2026-12-23 -- the generated file stops compiling, and the reason arrives as a kotlinc error
about a name nobody has heard of, thirty seconds and one dispatch later. This reads the generated file and says
what to do instead.

Usage: liftcheck.py --app <app source the harness lifts from> [--app more] <generated.kt> ...

Two things are reported:
  * a bare assignment (x = ...) whose identifier is declared nowhere in the generated file;
  * a call name( ... ) that IS a function in one of the --app sources but is neither declared in the generated
    file nor lifted into it.
Calls are only judged against the app's own functions, so Kotlin's stdlib and the scaffolding are left alone, and
a property of another object (foo.bar = ...) is not this check's business.
"""
import re, sys

DECL = re.compile(r'\b(?:val|var|fun|class|object)\s+(?:<[^>]*>\s*)?(\w+)')
ASSIGN = re.compile(r'^\s*(\w+)\s*(?:\+|-|\*|/|%|\|\||&&)?=\s*(?!=)')
CALL = re.compile(r'(?<![\w.])([a-z]\w*)\s*\(')
FUN = re.compile(r'\bfun\s+(?:<[^>]*>\s*)?(\w+)\s*\(')
KEYWORDS = {"val", "var", "return", "if", "else", "when", "for", "while", "do", "try", "catch", "finally", "is",
            "in", "as", "throw", "object", "class", "fun", "super", "this"}

def app_functions(paths):
    out = set()
    for p in paths:
        text = open(p, encoding="utf-8", errors="replace").read()
        out.update(FUN.findall(text))
    return out

def declarations(lines):
    declared = set()
    for ln in lines:
        declared.update(DECL.findall(ln))
    # FUNCTION PARAMETERS COUNT AS DECLARED (2026-12-23). A lifted function's own parameters are not written with
    # val or var, and a lambda parameter it invokes looked like a call to something nobody provides.
    text = "\n".join(lines)
    for m in re.finditer(r'\bfun\s+(?:<[^>]*>\s*)?\w+\s*\(([^)]*)\)', text):
        for part in m.group(1).split(","):
            mm = re.match(r'\s*(?:vararg\s+|noinline\s+|crossinline\s+)?(\w+)\s*:', part)
            if mm:
                declared.add(mm.group(1))
    return declared


def check(path, app_funs, declared):
    lines = open(path, encoding="utf-8", errors="replace").read().split("\n")
    bad, current, depth = [], "?", 0
    for number, ln in enumerate(lines, 1):
        m = FUN.search(ln)
        if m:
            current = m.group(1)
        code = ln.split("//")[0]
        # A NAMED ARGUMENT IS NOT AN ASSIGNMENT (2026-12-23). corruptionHandler = ... inside a call spanning
        # several lines is an argument, not a write to a property, and the first version of this check called
        # it a missing declaration. Inside an open parenthesis nothing here is a statement.
        inside_call = depth > 0
        depth += code.count("(") - code.count(")")
        if depth < 0:
            depth = 0
        if inside_call:
            continue
        a = ASSIGN.match(code)
        if a and a.group(1) not in KEYWORDS and a.group(1) not in declared:
            bad.append((number, current, a.group(1), "assigns to"))
            continue
        for name in CALL.findall(code):
            if name in declared or name not in app_funs:
                continue
            bad.append((number, current, name, "calls"))
    return bad

args = sys.argv[1:]
apps, files = [], []
while args:
    a = args.pop(0)
    if a == "--app":
        apps.append(args.pop(0))
    else:
        files.append(a)
app_funs = app_functions(apps)
# EVERY FILE THE HARNESS COMPILES COUNTS (2026-12-23). A property or function declared in the scaffolding, the
# driver or a second generated file is not missing just because it is not in the file being checked.
all_declared = set()
for path in files:
    all_declared |= declarations(open(path, encoding="utf-8", errors="replace").read().split("\n"))
failed = False
for path in files:
    for number, func, name, verb in check(path, app_funs, all_declared):
        failed = True
        print("%s:%d: in %s: the lift %s '%s', and nothing in this file declares it." % (path, number, func, verb, name))
        print("  The app now uses %s inside %s. Add it to the harness's own state -- the STATE block in its gen.py"
              % (name, func))
        print("  -- lift its declaration from the app as well, or (for a function) lift that function, then re-run.")
sys.exit(1 if failed else 0)
