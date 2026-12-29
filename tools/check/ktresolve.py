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

CONSTRUCTOR CALLS ARE CHECKED TOO (2026-12-27). A class or object with a primary constructor is a callable at the
same name, so every call site is checked against every declaration of that name -- functions AND types -- and a call
that matches none of them is reported. The first attempt at this indexed all constructors and reported three
mismatches on a tree that compiles: ScanYield.kt:22, ScriptHints.kt:20 and Spans.kt:20. All three are the
DECLARATIONS themselves, not calls, and a declaration's own parameter list was being read as an argument list --
Spans.kt's `MutableList<MutableList<Pair<Int, String>>>` is one parameter and three commas, so its own declaration
"passed 5 args" against its own 4 parameters. Two things fix that: a `fun`/`class`/`object`/`interface` keyword
before the name means a declaration and never a call site, and the selftest holds a negative that reproduces the
defect if that exclusion is ever removed. The earlier note here said widening "needs parse_params to parse every
primary constructor faithfully first" -- it did not; the parser was fine and the CALL SITE was wrong.

WHAT IS STILL OUT OF SCOPE, said plainly so nobody reads more into a green run: a call written with an explicit type
argument that contains a comma splits as two arguments (arguments are not split with the generic rule, because a
lambda body's `a > b` would drive the depth negative and collapse the whole list -- measured, four false positives on
EngineFinder.kt:1124). Names declared outside this source set -- the JDK, androidx, the platform -- are not indexed and
never checked; this tool's subject stays our own code.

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
            inner, _ = balanced(code, m.end() - 1)
            if inner is None:
                continue
            sigs.setdefault(m.group(1), []).append(parse_params(inner))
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


def check(codes, with_types=True, skip_decls=True):
    sigs = collect(codes, with_types)
    problems = []
    for f in sorted(codes):
        code = codes[f]
        for name, decls in sigs.items():
            for m in re.finditer(r'(?<![\w.])' + re.escape(name) + r'\s*\(', code):
                before = code[:m.start()].rstrip()
                if skip_decls and re.search(r'(?:^|[^\w])(?:fun|class|object|interface)\s*$', before):
                    continue                  # this is a declaration, not a call site
                inner, after = balanced(code, m.end() - 1)
                if inner is None:
                    continue
                # ARGUMENTS ARE SPLIT WITHOUT THE GENERIC RULE, DELIBERATELY (2026-12-27). With '<'/'>' counted as
                # nesting, a lambda body's `applied > 0` drives the depth negative and the whole argument list
                # collapses -- that version reported four "required parameter not supplied" on the clean
                # EngineFinder.kt:1124, whose ScanYield(...) call passes all five. The cost of not doing it is the
                # opposite case, a call written with an explicit type argument holding a comma, which is rare and
                # reads as a mismatch rather than as silence; the parameters have always been split the other way.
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
    # THE CONSTRUCTOR CASES (2026-12-27). A class with NO function of the same name is checked now, and a
    # DECLARATION must never be read as a call: the first version of this widening reported the three declarations
    # ScanYield.kt:22, ScriptHints.kt:20 and Spans.kt:20 as arity mismatches on a tree that compiles.
    ctor = {
        'D.kt': 'internal class SpanText(\n    val text: CharSequence,\n    var named: Boolean = false,\n'
                '    val runs: MutableList<Pair<Int, String>> = ArrayList(),\n)\n',
        'E.kt': 'fun good() {\n    SpanText("x", true)\n}\n\n'
                'fun tooMany() {\n    SpanText("x", true, ArrayList(), ArrayList(), 42)\n}\n',
        'F.kt': 'internal class ScanYield(\n    private val yieldToSpeech: () -> Boolean,\n'
                '    private val armWatchdog: (Long) -> Unit,\n)\n',
    }
    got = check(ctor)
    if len(got) != 1 or got[0][0] != 'E.kt' or got[0][1] != 6:
        fails.append('the constructor call with one arg too many is not the only problem reported: %r' % (got,))
    # AND WITH DECLARATIONS READ AS CALLS the two class declarations above must be reported - that is what makes
    # the exclusion a fix rather than a silence.
    naive = check(ctor, skip_decls=False)
    if not any(f in ('D.kt', 'F.kt') for f, _, _, _ in naive):
        fails.append('with declarations read as call sites the false positive did not reproduce, so this selftest '
                     'would not catch the defect it exists for')
    if fails:
        for f in fails:
            print('   FAIL  ' + f)
        print('ktresolve selftest: FAILED')
        return 1
    print('ktresolve selftest: OK (collision not reported, call matching neither still reported, '
          'old behaviour reproduces the false positive, constructor call checked, declarations not read as calls)')
    return 0


def main():
    if '--selftest' in sys.argv:
        return selftest()
    files = [f for f in sorted(os.listdir(SRC)) if f.endswith('.kt')]
    codes = {f: ktscan.code_only(open(os.path.join(SRC, f), encoding='utf-8').read())
             for f in files}
    problems = check(codes)
    # WHAT THIS FIGURE IS WORTH, IN THE LINE ITSELF (2026-12-29). On the tree where Gradle said "Argument type
    # mismatch: actual type is 'JSONObject', but 'PiperConfigJson' was expected" at PiperVoices.kt:207, this printed 0
    # and was right to: it checks arity, named arguments and required parameters, and a type is none of those. The
    # number read like a compile verdict, so the line now says what it checked instead of leaving the reader to assume
    # the rest. The prefix is unchanged, so anything that matches on it still matches.
    print('signature mismatches at call sites:', len(problems),
          "(arity, named arguments and required parameters; types are the compiler's)")
    for p in problems:
        print('   %-26s %4d  %-24s %s' % p)
    return 1 if problems else 0


if __name__ == '__main__':
    sys.exit(main())
