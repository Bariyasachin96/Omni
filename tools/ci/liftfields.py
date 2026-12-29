#!/usr/bin/env python3
"""EVERY FIELD A LIFT READS IS CARRIED, ASKED OF THE FILE THAT COMPILES (2026-12-29).

The harnesses in tools/verify lift app code into a generated Kotlin file and carry the class fields that code reads
as a NAMED SET. A field the app adds is invisible to that set until someone adds it by hand, and the tempting fix is
to drop the function that reads it, which builds again and measures less with nothing in any log to say a case was
lost.

ONE RULE, AND IT IS THE COMPILER'S OWN. This reads the harness's GENERATED file. A name it uses that is one of the
app class's fields and is declared nowhere in it - not in the file, not in the harness's other compiled sources, not
as a local or a parameter - is a field the harness is missing, and kotlinc would stop on it one step later with
"unresolved reference".

There used to be a second rule in this file: it inferred which functions a harness lifts from the text of its
gen.py. Four of the eight harnesses it flagged were generated and read, and not one of the named fields appeared in
its generated file at all, because a gen.py mentions far more names than it lifts - watchPackages in enginefinder,
the word "last" inside a log line in scansched. It reported on code the harness does not carry, which is the same
fault as a check that cannot fail, and it is gone (0145). What it did find once was real, and this rule finds it:
endsynth's finishCallback reading utterancesInFlight with nothing declaring it.

A second question, kept separate on purpose: a field the harness gives a VALUE OF ITS OWN. A number the harness chose
is the harness answering for the app, so it must say at the point of use what it cannot change.

Usage:
  liftfields.py --harness NAME --generated FILE.kt --app APP.kt [--app APP.kt] [--gen GEN.py] [--declares FILE] ...

Exit codes, and the difference between them matters:
  0  every app field the generated file reads is declared in it
  1  a finding: it reads an app field it declares nowhere, or a stand-in value has no reason beside it
  2  NOT CHECKED: this file is not the lift (none of the app class's fields appear in it), or it could not be read.
     A gap in the check or in the box, printed with the reason, never counted as a pass
  3  the check itself failed. Never a finding about the app, and never a pass.
"""
import re
import sys

KEYWORDS = {
    "val", "var", "fun", "return", "if", "else", "when", "for", "while", "do", "try", "catch", "finally", "is",
    "in", "as", "throw", "object", "class", "interface", "super", "this", "it", "null", "true", "false", "new",
    "break", "continue", "by", "lazy", "lateinit", "const", "override", "private", "public", "internal",
    "protected", "companion", "init", "get", "set", "field", "suspend", "inline", "operator", "infix", "vararg",
    "out", "reified", "typealias", "package", "import", "where", "constructor", "enum", "annotation", "data",
}

# A CLASS-BODY FIELD of the app: four spaces of indent inside the file's class, whatever comes first.
FIELD = re.compile(
    r"^    (?:(?:private|public|internal|protected|lateinit|const|override|open|final"
    r"|@\w+(?:\([^)]*\))?)\s+)*(var|val)\s+(\w+)", re.M)
LOCAL = re.compile(r"\b(?:val|var)\s+(\w+)")
IDENT = re.compile(r"(?<![\w.$])([A-Za-z_]\w*)")


def read(path):
    with open(path, encoding="utf-8", errors="replace") as f:
        return f.read()


def blank(text, strings_too):
    """Comments become spaces, and with strings_too their literals do as well, so an offset in the result is the
    same offset in the source and an identifier scan sees only code. The word "last" inside a log line is not a
    field, and a generated file is full of log lines."""
    out = []
    i, n = 0, len(text)
    while i < n:
        c = text[i]
        if c == '"' or (c == "'" and strings_too):
            j = i + 1
            while j < n:
                if text[j] == "\\":
                    j += 2
                    continue
                if text[j] == c:
                    break
                j += 1
            out.append(" " * (j - i + 1) if strings_too else text[i:j + 1])
            i = j + 1
            continue
        if text.startswith("//", i):
            j = text.find("\n", i)
            j = n if j < 0 else j
            out.append(" " * (j - i))
            i = j
            continue
        if text.startswith("/*", i):
            j = text.find("*/", i)
            j = n if j < 0 else j + 2
            out.append(" " * (j - i))
            i = j
            continue
        out.append(c)
        i += 1
    return "".join(out)


def blank_comments(text):
    return blank(text, False)


def blank_code(text):
    return blank(text, True)


def app_fields(app_texts):
    fields = {}
    for path, text in app_texts:
        for m in FIELD.finditer(text):
            name = m.group(2)
            if name in KEYWORDS:
                continue
            line = text.count("\n", 0, m.start()) + 1
            if name not in fields:
                fields[name] = (path, line, m.group(0).strip())
    return fields


def marked(text, tag):
    """`# <tag>: a, b -- the reason` -> {name: reason}"""
    out = {}
    for m in re.finditer(tag + r":\s*([A-Za-z0-9_,\s]+?)\s*(?:--|:|$)(.*)", text):
        reason = m.group(2).strip()
        for part in m.group(1).split(","):
            part = part.strip()
            if re.fullmatch(r"[A-Za-z_]\w*", part):
                out[part] = reason
    return out


def standins(gen_text):
    """A field the harness gives a body of its own: `members + "\\n    val name = <literal>\\n"`."""
    found = {}
    for m in re.finditer(r'"\\n\s+(?:(?:private|@Volatile)\s+)*(?:val|var)\s+(\w+)\s*=\s*([^"\\]*)\\n"', gen_text):
        found[m.group(1)] = m.group(2).strip()
    return found


def run(argv):
    harness = "?"
    apps, gen, declares, generated = [], None, [], None
    i = 0
    while i < len(argv):
        a = argv[i]
        if a == "--harness":
            harness = argv[i + 1]
            i += 2
        elif a == "--app":
            apps.append(argv[i + 1])
            i += 2
        elif a == "--generated":
            generated = argv[i + 1]
            i += 2
        elif a == "--gen":
            gen = argv[i + 1]
            i += 2
        elif a == "--declares":
            declares.append(argv[i + 1])
            i += 2
        else:
            sys.exit("liftfields: unknown argument %r" % a)
    if not apps or not generated:
        sys.exit("liftfields: --app and --generated are both required")

    app_texts = [(p, read(p)) for p in apps]
    fields = app_fields(app_texts)
    gtext = blank_code(read(generated))

    # WHAT THE GENERATED FILE DECLARES: its own val/var, the harness's other compiled sources (a top-level property
    # in Driver.kt is visible unqualified inside the generated object in the same package), and every local or
    # parameter it introduces.
    declared = set(re.findall(r"\b(?:var|val)\s+(\w+)", gtext))
    for path in declares:
        declared |= set(re.findall(r"\b(?:var|val)\s+(\w+)", blank_comments(read(path))))
    declared |= set(LOCAL.findall(gtext))
    for m in re.finditer(r"\bfun\s+\w+\s*\(([^)]*)\)", gtext):
        for part in m.group(1).split(","):
            declared.add(part.strip().split(":")[0].strip())

    # AN EXEMPTION IS READ WHERE THE READER IS: from the generated file's own text and nowhere else, so a gen.py
    # that means one must emit the line into what it writes.
    excused = marked(read(generated), "LIFTFIELDS-EXEMPT")

    present = sum(1 for f in fields if re.search(r"\b" + re.escape(f) + r"\b", gtext))
    if present == 0:
        # NOT ONE OF THE APP CLASS'S FIELDS IS IN THIS FILE, so this file is not the lift: the old arm's dump, the
        # harness's own driver, or a generation that stopped early. A clean verdict here would be a green about a
        # file nothing was asked of.
        print("liftfields: %s -- NOT CHECKED: not one of the app class's %d field(s) appears in %s, so that file is "
              "not the lift." % (harness, len(fields), generated.split("/")[-1]))
        return 2

    problems, seen = [], set()
    for m in IDENT.finditer(gtext):
        name = m.group(1)
        if name in KEYWORDS or name in declared or name in excused or name in seen:
            continue
        if name not in fields:
            continue
        seen.add(name)
        fpath, fline, fdecl = fields[name]
        problems.append(
            "  %s: the generated file reads the service field '%s' and declares nothing of that name.\n"
            "    the app declares it at %s:%d  (%s)\n"
            "    this is the compiler's own question asked one step early: kotlinc would stop on it as an "
            "unresolved reference.\n"
            "    carry it as the app declares it in the harness's gen.py, or have gen.py emit "
            "# LIFTFIELDS-EXEMPT: %s -- <why> into the file it writes."
            % (harness, name, fpath.split("/")[-1], fline, fdecl, name))

    # THE SECOND QUESTION: a value the harness chose, and whether it says so.
    if gen:
        gen_text = read(gen)
        stand_ok = marked(read(generated), "LIFTFIELDS-STANDIN")
        for field, value in sorted(standins(gen_text).items()):
            if field in stand_ok:
                continue
            problems.append(
                "  %s: the harness gives the service field '%s' a value of its own (%s), and says nothing about it.\n"
                "    a value the harness chose is the harness answering for the app, so it must say at the point of "
                "use what it cannot change;\n"
                "    have gen.py emit  # LIFTFIELDS-STANDIN: %s -- <what this number cannot affect, and what proves "
                "the behaviour instead>  into the generated file,\n"
                "    or take the value from the platform the way the app does, which needs no reason at all."
                % (harness, field, value, field))

    if problems:
        print("liftfields: %s (generated)" % harness)
        print("\n".join(problems))
        return 1

    print("liftfields: %s clean, read from the generated file: %d of the app class's field(s) appear in it, every "
          "one of them declared there." % (harness, present))
    return 0


if __name__ == "__main__":
    try:
        sys.exit(run(sys.argv[1:]))
    except SystemExit:
        raise
    except Exception as ex:  # noqa: BLE001 - a crash in this check is never a finding about the app
        print("liftfields: the check itself failed on %s: %s: %s" % (" ".join(sys.argv[1:3]), type(ex).__name__, ex))
        sys.exit(3)
