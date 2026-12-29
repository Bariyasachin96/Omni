#!/usr/bin/env python3
"""Every string a Kotlin file asks for exists, and gets the arguments it asks for.

A MISSING RESOURCE AND A MISMATCHED ARGUMENT ARE DIFFERENT KINDS OF WRONG (2026-12-29). A missing one is a compile
error: Gradle names it and stops. A mismatched argument is not: `getString(R.string.slider_state, value)` against a
string with two placeholders compiles, ships, and throws MissingFormatArgumentException the moment that line runs --
on a screen, on a device, in front of the user. Nothing in this repository checked the second kind.

WHAT IT CHECKS, EACH WITH A BROKEN CASE IN --selftest
  1 every R.string.<name> named in Kotlin exists in res/values/strings.xml
  2 getString/stringResource/pluralStringResource pass exactly as many arguments as the string has placeholders,
    counted by the highest %n$ index when the string numbers its placeholders (slider_state uses %1$d and %2$d),
    or by the number of bare %s/%d when it does not
  3 a string WITH placeholders is never passed zero arguments (Android formats nothing and the placeholder is shown
    to the user as literal text -- no crash, so nothing else would ever catch it)
  4 the check refuses to pass if it cannot read the strings file or finds no Kotlin files, rather than passing empty

WHAT IT DOES NOT DO: it does not type-check the arguments (an int passed to %1$s throws at runtime and is not visible
here), and it does not read @string/ references inside layouts -- tools/check/xmlcheck.py resolves those already.
"""
import os
import re
import sys
import xml.etree.ElementTree as ET

XMLNS = "{http://schemas.android.com/apk/res/android}"
CALLS = ("getString", "stringResource", "pluralStringResource")


def fail(msg, out):
    out.append("  FAIL  " + msg)
    return 1


def strings_from(path):
    """name -> the highest numbered placeholder, or the count of bare ones."""
    root = ET.parse(path).getroot()
    spec = {}
    for el in root:
        if el.tag not in ("string", "plurals"):
            continue
        name = el.get("name")
        if not name:
            continue
        text = "".join(el.itertext())
        if el.tag == "plurals":
            # quantity variants each carry their own placeholders; the count is the same in a well-formed file.
            variants = ["".join(i.itertext()) for i in el if i.tag == "item"]
            numbered = max([numbered_placeholders(v) for v in variants] or [0])
            bare = max([bare_placeholders(v) for v in variants] or [0])
        else:
            numbered, bare = numbered_placeholders(text), bare_placeholders(text)
        spec[name] = max(numbered, bare)
    return spec


# %1$s / %2$d -- and NOT %% and NOT %s. A literal percent is written %% in a resource string.
NUMBERED = re.compile(r"%(?P<n>[1-9][0-9]*)\$[-#+ 0,(]*[0-9]*(?:\.[0-9]+)?[a-zA-Z]")
BARE = re.compile(r"%(?!%)(?P<conv>[-#+ 0,(]*[0-9]*(?:\.[0-9]+)?[a-zA-Z])")


def numbered_placeholders(text):
    idx = [int(m.group("n")) for m in NUMBERED.finditer(text.replace("%%", ""))]
    return max(idx) if idx else 0


def bare_placeholders(text):
    t = NUMBERED.sub("", text.replace("%%", ""))
    return len(BARE.findall(t))


def call_args(text, start):
    """The arguments of the call whose '(' is at `start`, as a list of source slices, or None if unterminated."""
    depth = 0
    args, cur, i, n = [], "", start, len(text)
    in_str = None
    while i < n:
        c = text[i]
        if in_str:
            cur += c
            if c == "\\":
                cur += text[i + 1:i + 2]
                i += 2
                continue
            if c == in_str:
                in_str = None
            i += 1
            continue
        if c in "\"'":
            in_str = c
            cur += c
        elif c in "([{":
            depth += 1
            if depth > 1:
                cur += c
        elif c in ")]}":
            depth -= 1
            if depth == 0:
                if cur.strip():
                    args.append(cur.strip())
                return args
            cur += c
        elif c == "," and depth == 1:
            args.append(cur.strip())
            cur = ""
        else:
            cur += c
        i += 1
    return None


CALL_RE = re.compile(r"\b(?:%s)\s*\(" % "|".join(CALLS))


def check_kotlin(path, spec, out, root_rel, seen):
    bad = 0
    text = open(path, encoding="utf-8", errors="replace").read()
    # 1. existence, for every R.string.<name> in the file, call or not.
    for m in re.finditer(r"(?<![A-Za-z0-9_.])R\.string\.([A-Za-z0-9_]+)", text):
        seen["refs"] += 1
        if m.group(1) not in spec:
            bad += fail("%s: R.string.%s is not in res/values/strings.xml" % (root_rel, m.group(1)), out)
    # 2 and 3. argument counts, at each call site.
    for m in CALL_RE.finditer(text):
        seg = text[m.end():m.end() + 400]
        rm = re.search(r"(?<![A-Za-z0-9_.])R\.string\.([A-Za-z0-9_]+)", seg)
        if not rm:
            continue  # a call through a variable; nothing to check here
        name = rm.group(1)
        # the call's own '(' is the one right after the function name; the resource name follows it.
        paren = m.end() - 1
        args = call_args(text, paren)
        if args is None:
            continue
        rest = args[1:]  # args[0] is the R.string.<name> reference itself
        seen["calls"] += 1
        if rest:
            seen["calls_with_args"] += 1
        want = spec.get(name)
        if want is None:
            continue  # already reported as missing
        if want and not rest:
            bad += fail("%s: %s(R.string.%s) passes no arguments but the string has %d placeholder(s)"
                        % (root_rel, m.group(0).split("(")[0].strip(), name, want), out)
        elif rest and len(rest) != want:
            bad += fail("%s: %s(R.string.%s) passes %d argument(s); the string has %d placeholder(s)"
                        % (root_rel, m.group(0).split("(")[0].strip(), name, len(rest), want), out)
    return bad


def run(root, out):
    strings = os.path.join(root, "app", "src", "main", "res", "values", "strings.xml")
    src = os.path.join(root, "app", "src", "main", "java")
    if not os.path.isfile(strings):
        return fail("cannot read %s -- refusing to pass on an empty check" % strings, out)
    try:
        spec = strings_from(strings)
    except ET.ParseError as e:
        return fail("%s does not parse: %s" % (strings, e), out)
    if not spec:
        return fail("%s declares no strings -- refusing to pass on an empty check" % strings, out)
    files = []
    for dirpath, dirnames, filenames in os.walk(src):
        dirnames[:] = [d for d in dirnames if d not in ("build", ".gradle")]
        files += [os.path.join(dirpath, f) for f in filenames if f.endswith(".kt")]
    if not files:
        return fail("no .kt files under %s -- refusing to pass on an empty check" % src, out)
    bad = 0
    seen = {"refs": 0, "calls": 0, "calls_with_args": 0}
    for f in sorted(files):
        bad += check_kotlin(f, spec, out, os.path.relpath(f, root), seen)
    # A GREEN THAT MEASURED NOTHING IS THE FAILURE THIS WHOLE FILE EXISTS TO AVOID. If the scan found no references or
    # no call sites, it is looking in the wrong place, and that is a failure, not a pass.
    if not seen["refs"] or not seen["calls"]:
        return bad + fail("found %d R.string reference(s) and %d call site(s) -- refusing to pass on a scan that "
                          "measured nothing" % (seen["refs"], seen["calls"]), out)
    if bad == 0:
        print("string-format: %d strings, %d Kotlin files, %d references and %d call sites (%d with arguments): every "
              "reference resolves and every call passes the arguments its string asks for"
              % (len(spec), len(files), seen["refs"], seen["calls"], seen["calls_with_args"]))
    return bad


def selftest():
    import tempfile
    rc = 0
    with tempfile.TemporaryDirectory() as tmp:
        os.makedirs(os.path.join(tmp, "app", "src", "main", "res", "values"))
        os.makedirs(os.path.join(tmp, "app", "src", "main", "java", "com", "x"))
        strs = os.path.join(tmp, "app", "src", "main", "res", "values", "strings.xml")
        kt = os.path.join(tmp, "app", "src", "main", "java", "com", "x", "S.kt")

        def write_strings(body):
            open(strs, "w").write('<resources>%s</resources>' % body)

        def write_kt(body):
            open(kt, "w").write("package com.x\n\nfun f() {\n%s\n}\n" % body)

        # 1. a clean tree passes.
        write_strings('<string name="plain">Plain</string>'
                      '<string name="two"><xliff:g id="a">%1$s</xliff:g> <xliff:g id="b">%2$d</xliff:g></string>'
                      .replace("<xliff:g", "<x").replace("</xliff:g>", "</x>")
                      .replace("<x ", "<x ").replace(">%1$s</x>", ">%1$s</x>"))
        write_kt('    getString(R.string.plain)\n'
                 '    getString(R.string.two, a, b)\n'
                 '    stringResource(R.string.two, a, b)')
        out = []
        if run(tmp, out):
            print("  FAIL  a clean tree was rejected: %s" % out)
            rc = 1
        # 2. a reference to a string that does not exist is caught.
        write_kt('    getString(R.string.nope)')
        out = []
        if not run(tmp, out) or not any("R.string.nope is not in" in l for l in out):
            print("  FAIL  a reference to a missing string was accepted")
            rc = 1
        # 3. too few arguments is caught.
        write_kt('    getString(R.string.two, a)')
        out = []
        if not run(tmp, out) or not any("passes 1 argument(s); the string has 2" in l for l in out):
            print("  FAIL  a call passing too few arguments was accepted")
            rc = 1
        # 4. too many is caught.
        write_kt('    stringResource(R.string.two, a, b, c)')
        out = []
        if not run(tmp, out) or not any("passes 3 argument(s); the string has 2" in l for l in out):
            print("  FAIL  a call passing too many arguments was accepted")
            rc = 1
        # 5. a placeholder string fetched with no arguments at all is caught.
        write_kt('    getString(R.string.two)')
        out = []
        if not run(tmp, out) or not any("passes no arguments but the string has 2" in l for l in out):
            print("  FAIL  a placeholder string fetched with no arguments was accepted")
            rc = 1
        # 6. an empty strings file is refused rather than passed.
        write_strings("")
        write_kt('    getString(R.string.plain)')
        out = []
        if not run(tmp, out) or not any("declares no strings" in l for l in out):
            print("  FAIL  an empty strings.xml was passed")
            rc = 1
    if rc == 0:
        print("  ok    the selftest: a clean tree passes, and a missing string, too few arguments, too many "
              "arguments, a placeholder fetched with none, and an empty strings file are each caught")
    return rc


def main():
    args = sys.argv[1:]
    if "--selftest" in args:
        sys.exit(selftest())
    root = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
    out = []
    bad = run(root, out)
    for line in out:
        print(line)
    if bad:
        print("string-format: FAILED - %d problem(s)" % bad)
        sys.exit(1)
    sys.exit(0)


if __name__ == "__main__":
    main()
