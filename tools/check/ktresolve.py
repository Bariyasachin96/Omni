"""Check every call to OUR OWN top-level functions against its signature.

A regex cannot resolve arbitrary Kotlin identifiers -- implicit receivers inside
apply{}/run{}, inherited Activity members and named arguments all look like bare
names, so a general resolver is 90% false positives and gets ignored. This does
one narrow job soundly instead, and it is exactly the bug that once reached CI:

    buildModesTabView(container.context, prefs) { testTts }

Adding a trailing `settingsOnlyForMode: String?` parameter silently rebound that
trailing lambda to the NEW last parameter instead of testTtsProvider. Nothing
short of a type-checker saw it. Here, arity and named-argument checking do.

Reports, per call site:
  * a named argument the function does not declare
  * more arguments than the function accepts
  * a required (no-default) parameter left unsupplied

WHAT THIS DOES NOT CHECK, AND WHY IT IS WRITTEN HERE (2026-12-27). It does not check constructor calls. That was
always its scope - it indexes our own top-level functions - and this morning it still reported 22 mismatches on a
tree that compiles, because `@Composable private fun ReadingSettings(codes, labels)` at ModesScreen.kt:227 and
`internal class ReadingSettings(` at EngineSettings.kt:21 share a name and a call site cannot be told apart by
this tool. A name declared BOTH as a function and as a type is now checked against both (see collect()); a type
with no function of the same name is not checked at all. Widening that needs parse_params to parse every primary
constructor faithfully first: indexing all constructors was tried and put three false positives on the clean tree,
which are the test cases for whoever widens it - ScanYield.kt:22 (passes 6 args, takes 5), ScriptHints.kt:20
(passes 4 args, takes 3), Spans.kt:20 (passes 5 args, takes 4). A coverage boundary nobody can see is how this
tool came to be believed while it was wrong.
"""
import os
import re
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import ktscan

import evpaths
SRC = evpaths.kotlin_dir()
FUN_RE = re.compile(r'^(?:@\w+\s+)*(?:(?:private|internal|public)\s+)?fun\s+(\w+)\s*\(', re.M)
# A type whose PRIMARY CONSTRUCTOR is a parameter list, which is a callable at the same name as any
# function called the same. Nested classes are included on purpose: the call site cannot tell them apart.
TYPE_RE = re.compile(r'^(?:@\w+\s+)*(?:(?:private|internal|public|protected|sealed|abstract|open|data|enum|annotation|value|inner|external)\s+)*(?:class|object)\s+(\w+)\s*\(', re.M)


def split_top(text, sep=',', generics=False):
    """Split on separators that are not nested in (), <>, [] or {}.

    The '>' of a function type's '->' is NOT a closing bracket; counting it as
    one drives the depth negative and mis-splits every later parameter. That is
    a false-positive factory -- '(Int) -> Unit' looked like an unclosed group.
    """
    out, depth, buf, prev = [], 0, '', ''
    for ch in text:
        if ch in '([{' or (generics and ch == '<'):
            depth += 1
        elif ch in ')]}':
            depth -= 1
        elif generics and ch == '>' and prev != '-':
            depth -= 1
        if ch == sep and depth == 0:
            out.append(buf); buf = ''
        else:
            buf += ch
        prev = ch
    if buf.strip():
        out.append(buf)
    return [s.strip() for s in out if s.strip()]


def balanced(text, start):
    """start is the index of '('; return (inner, index after the ')')."""
    depth = 0
    for i in range(start, len(text)):
        if text[i] in '([{':
            depth += 1
        elif text[i] in ')]}':
            depth -= 1
            if depth == 0:
                return text[start + 1:i], i + 1
    return None, len(text)


def parse_params(sig):
    """[(name, has_default)] for a parameter list, ignoring the receiver."""
    params = []
    for part in split_top(sig, generics=True):
        # `val`/`var`/visibility come first in a primary constructor's parameters, and `vararg` in a function's:
        # without this the class side of the union below parsed as ZERO parameters and every constructor call
        # looked like "passes 17 args, takes 0".
        m = re.match(r'(?:@\w+\s+)*(?:(?:private|internal|public|protected|override|val|var|vararg)\s+)*(\w+)\s*:', part)
        if not m:
            continue
        params.append((m.group(1), '=' in part.split(':', 1)[1]))
    return params


def collect(codes, with_types=True):
    """name -> [parameter list]. A name may be a top-level function AND a class; both are kept.

    A TYPE IS ONLY ADDED WHEN A FUNCTION OF THE SAME NAME EXISTS. Checking every constructor call was the first
    version of this fix and it reported three more false positives on the clean tree (ScanYield, HintState,
    SpanText) because a primary constructor's parameter list is not always parsed faithfully by this regex. The
    tool's scope stays what it was - calls to OUR OWN top-level functions - and the union only answers the case
    that broke it: one name, two declarations.
    """
    sigs = {}
    for f, code in codes.items():
        for m in FUN_RE.finditer(code):
            if code[:m.start()].count('{') - code[:m.start()].count('}') > 0:
                continue                      # nested in a class/object -- skip
            inner, _ = balanced(code, m.end() - 1)
            if inner is None:
                continue
            sigs.setdefault(m.group(1), []).append(parse_params(inner))
    if not with_types:
        return sigs
    # SECOND PASS, so a type in one file and its function in another are still a collision (A.kt holds the class,
    # B.kt the composable, and the first version of this fix missed it by checking types file by file).
    for f, code in codes.items():
        # A CLASS OR OBJECT WITH A PRIMARY CONSTRUCTOR IS A CALLABLE TOO (2026-12-27). ModesScreen.kt:227 declares
        # `@Composable private fun ReadingSettings(codes, labels)` and EngineSettings.kt:21 declares
        # `internal class ReadingSettings(` with seventeen named parameters. Indexing functions alone made this tool
        # check the class's own declaration, its property initialiser and its constructor against the composable and
        # report 22 mismatches on a tree that compiles (check-all red on the clean tip 332c8741). The union is the
        # honest fix: a call site passes if it matches ANY declaration with that name, and a call that matches none
        # is still reported. Skipping the name would have been decidable too, but it throws the coverage away.
        for m in TYPE_RE.finditer(code):
            if m.group(1) not in sigs:
                continue                      # a type with no function of the same name was never checked here
            inner, _ = balanced(code, m.end() - 1)
            if inner is None:
                continue
            sigs[m.group(1)].append(parse_params(inner))
    return sigs


def check_call(args, params, trailing):
    names = [p[0] for p in params]
    named = [a.split('=')[0].strip() for a in args if re.match(r'^\w+\s*=[^=]', a)]
    positional = len(args) - len(named)
    problems = []
    for n in named:
        if n not in names:
            problems.append('no parameter named %r' % n)
    if positional + len(named) + trailing > len(params):
        problems.append('passes %d args, takes %d' % (positional + len(named) + trailing, len(params)))
    supplied = set(names[:positional]) | set(named)
    if trailing and len(params):
        supplied.add(names[-1])
    for pname, has_default in params:
        if pname not in supplied and not has_default:
            problems.append('required parameter %r not supplied' % pname)
    return problems


def check(codes, with_types=True):
    sigs = collect(codes, with_types)
    problems = []
    for f in sorted(codes):
        code = codes[f]
        for name, decls in sigs.items():
            for m in re.finditer(r'(?<![\w.])' + re.escape(name) + r'\s*\(', code):
                before = code[:m.start()].rstrip()
                if before.endswith('fun'):
                    continue                  # this is the declaration itself
                inner, after = balanced(code, m.end() - 1)
                if inner is None:
                    continue
                args = split_top(inner)
                trailing = 1 if re.match(r'\s*\{', code[after:]) else 0
                line = code[:m.start()].count('\n') + 1
                # A call site passes if it matches ANY declaration with this name; if none matches, the CLOSEST
                # one's problems are what gets reported, so the message still names a real parameter list.
                tries = [check_call(args, p, trailing) for p in decls]
                if any(not t for t in tries):
                    continue
                best = min(tries, key=len)
                for msg in best:
                    problems.append((f, line, name, msg))
    return problems


def selftest():
    """The three cases this tool gets wrong, run against a source set built for them (2026-12-27)."""
    cases = {
        # a class with a primary constructor and a top-level function of the SAME name, exactly the ReadingSettings
        # shape, plus three call sites: one matching the class, one matching the function, one matching neither.
        'A.kt': 'internal class Widget(\n    val a: Int,\n    val b: String,\n    val c: Boolean)\n\n'
                'fun useClass() {\n    val w = Widget(\n        a = 1,\n        b = "x",\n        c = true)\n}\n',
        'B.kt': '@Composable\nprivate fun Widget(x: Int, y: Int) {\n}\n\n'
                'fun useFunction() {\n    Widget(1, 2)\n}\n',
        'C.kt': 'fun useNeither() {\n    Widget(1, 2, 3, 4, 5)\n}\n',
    }
    fails = []
    union = check(cases)
    # (1) and (2): the call that matches the CLASS and the call that matches the FUNCTION must both pass, and the
    # call that matches NEITHER must still be reported - exactly one problem, on C.kt's line.
    if len(union) != 1:
        fails.append('expected exactly one problem (the call that matches neither), got %r' % (union,))
    elif union[0][0] != 'C.kt' or union[0][1] != 2:
        fails.append('the one problem is not the call that matches neither: %r' % (union[0],))
    # (3) AND WITH THE OLD BEHAVIOUR BACK, this selftest must fail - which is what makes it a falsifier
    old = check(cases, with_types=False)
    if not any(n == 'Widget' for _, _, n, _ in old):
        fails.append('with classes left out of the index the false positive did not reproduce, so this selftest '
                     'would not catch the defect it exists for')
    if fails:
        for f in fails:
            print('   FAIL  ' + f)
        print('ktresolve selftest: FAILED')
        return 1
    print('ktresolve selftest: OK (collision not reported, call matching neither still reported, '
          'old behaviour reproduces the false positive)')
    return 0


def main():
    if '--selftest' in sys.argv:
        return selftest()
    files = [f for f in sorted(os.listdir(SRC)) if f.endswith('.kt')]
    codes = {f: ktscan.code_only(open(os.path.join(SRC, f), encoding='utf-8').read())
             for f in files}
    problems = check(codes)
    print('signature mismatches at call sites:', len(problems))
    for p in problems:
        print('   %-26s %4d  %-24s %s' % p)
    return 1 if problems else 0


if __name__ == '__main__':
    sys.exit(main())
