#!/usr/bin/env python3
"""A LIFTED FUNCTION THAT READS A FIELD THE HARNESS DOES NOT CARRY (2026-12-29).

The harnesses in tools/verify lift named code out of the app's sources: a function by name, or a region from one
anchor line to another. Lifted code that reads a CLASS FIELD needs that field in the harness too, and the harnesses
carry fields as a NAMED SET: a tuple in gen.py, a declaration line copied from the app, or a line in the driver's
template. A field the app adds is invisible to that set until someone adds it by hand, and the evening of 2026-12-29
spent three harnesses on exactly that (0070's own field, speakpipe's 0138, langstore's TextToSpeech shim).

The failure that costs most is not the compile error. It is the tempting fix: drop the function that reads the new
field from the lift's list, which makes the harness build again and measure less, with nothing in any log to say a
case was lost. This check exists to make that fix unnecessary, by naming the field, the function, the harness and
what to do about it, BEFORE anything compiles.

It also names every field the harness gives a value of its own, so a stand-in is never silent: a number the harness
chose is a number the harness answers for the app, and it must say at the point of use what it cannot change.

Usage:
  liftfields.py --harness NAME --app APP.kt [--app APP.kt] --gen GEN.py [--declares FILE] ...

Exit codes, and the difference between them matters:
  0  every field the lifted code reads is carried or excused, and every stand-in has its reason
  1  a finding: a field the lift reads is not carried, a stand-in has no reason, or a declared span is stale
  2  NO LIFT FOUND: this harness's gen.py names its lift in a shape this check does not read. A gap in the check,
     printed with the reason and where the fix belongs, never counted as a pass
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

# A CLASS-BODY FIELD: four spaces of indent inside the file's class, whatever modifiers and annotations come first.
FIELD = re.compile(
    r"^    (?:(?:private|public|internal|protected|lateinit|const|override|open|final"
    r"|@\w+(?:\([^)]*\))?)\s+)*(var|val)\s+(\w+)", re.M)
SIG = re.compile(r"(?:^|\s)(?:(?:private|public|internal|protected|override|open|suspend|inline)\s+)*"
                 r"fun\s+(\w+)\s*\(")
FUN = re.compile(r"\bfun\s+(\w+)\s*\(")
LOCAL = re.compile(r"\b(?:val|var)\s+(\w+)")
PARAM = re.compile(r"\b(\w+)\s*:")
LAMBDA_PARAM = re.compile(r"\{\s*([\w\s,:<>?.]+?)\s*->")
IDENT = re.compile(r"(?<![\w.$])([A-Za-z_]\w*)")
LITERAL = re.compile(r'"((?:[^"\\]|\\.)*)"')
INDEX_START = re.compile(r'(\w+)\s*=\s*\w+\.index\("((?:[^"\\]|\\.)*)"\)')
INDEX_END = re.compile(r'(\w+)\s*=\s*\w+\.index\("((?:[^"\\]|\\.)*)",\s*(\w+)\)')
HELPER = r"(?:fun|function|lift|block|region|body)"


def read(path):
    with open(path, encoding="utf-8", errors="replace") as f:
        return f.read()


def unescape(lit):
    """A literal as gen.py writes it: the escapes that matter here, and nothing that could raise."""
    return (lit.replace("\\\\", "\x00").replace("\\n", "\n").replace("\\t", "\t")
            .replace('\\"', '"').replace("\x00", "\\"))


def blank_comments(text):
    """Comments become spaces, so an offset in the result is the same offset in the source."""
    out = []
    i, n = 0, len(text)
    while i < n:
        c = text[i]
        if c == '"' or c == "'":
            j = i + 1
            while j < n:
                if text[j] == "\\":
                    j += 2
                    continue
                if text[j] == c:
                    break
                j += 1
            out.append(text[i:j + 1])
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


def blank_code(text):
    """Comments AND string literals become spaces, so an identifier scan sees only code. The word "last" inside a
    log line is not a field, and the generated files are full of log lines."""
    out = []
    i, n = 0, len(text)
    while i < n:
        c = text[i]
        if c == '"' or c == "'":
            j = i + 1
            while j < n:
                if text[j] == "\\":
                    j += 2
                    continue
                if text[j] == c:
                    break
                j += 1
            out.append(" " * (j - i + 1))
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


def block_from(text, start):
    """The brace-matched body that begins at or after `start`."""
    j = text.index("{", start)
    depth = 0
    while j < len(text):
        c = text[j]
        if c == "{":
            depth += 1
        elif c == "}":
            depth -= 1
            if depth == 0:
                return text[start:j + 1]
        elif c == '"':
            j += 1
            while j < len(text) and text[j] != '"':
                if text[j] == "\\":
                    j += 1
                j += 1
        elif c == "'" and j + 2 < len(text) and text[j + 2] == "'":
            j += 2
        j += 1
    return text[start:]


def lifted_names(gen_text):
    """Every function name this harness's gen.py lifts, in each shape the tree actually uses.

    A harness that names its lift in none of these ways is reported with the reason (exit 2), not passed:
      fun(t, "    private fun startCallback(")      a copy of the declaration line
      fun(text, "hasEngineForLang")                 a bare name beside the source
      fun("engineSettled")                          a single bare name
      fun(n) for n in [ "a", "b" ]                  a list of names, possibly across lines
      for extra in ("a", "b")                       names bound in a loop
    """
    names = set()
    for lit in LITERAL.findall(gen_text):
        m = SIG.search(unescape(lit))
        if m:
            names.add(m.group(1))
    for m in re.finditer(r"\b" + HELPER + r"\s*\(\s*(?:\w+\s*,\s*)?\"([A-Za-z_]\w*)\"", gen_text):
        names.add(m.group(1))
    for m in re.finditer(r"\b" + HELPER + r"\s*\([^)]*\)\s*for\s+\w+\s+in\s*\[([^\]]*)\]", gen_text, re.S):
        for lit in LITERAL.findall(m.group(1)):
            if re.fullmatch(r"[A-Za-z_]\w*", lit):
                names.add(lit)
    # A BARE TUPLE OF NAMES IS NOT EVIDENCE OF A LIFT (2026-12-29). This took every `for x in ("a", "b")` in a
    # gen.py, and coldstart's negative-control names came with it: it then reported walkPending(), which coldstart
    # does not lift at all. A harness whose names live in a tuple states them with LIFTFIELDS-SPANS instead, which
    # is one visible line rather than a guess.
    return names


def declared_spans(gen_text):
    """`# LIFTFIELDS-SPANS: a, b` -- a harness whose gen.py builds its lift in a shape this check cannot follow
    states what it lifts here. The statement is verified against the app: a name the app no longer declares is a
    finding, so a stale declaration cannot pass, and it is one visible line in the diff."""
    out = set()
    for m in re.finditer(r"LIFTFIELDS-SPANS:\s*(.*)", gen_text):
        for part in re.split(r"[,\s]+", m.group(1).strip()):
            if re.fullmatch(r"[A-Za-z_]\w*", part):
                out.add(part)
    return out


def whole_file(gen_text):
    """`# LIFTFIELDS-WHOLE-FILE: <why>` -- the harness compiles the app's own source rather than slicing it, so
    every field it reads is carried by construction and there is nothing for this check to ask."""
    m = re.search(r"LIFTFIELDS-WHOLE-FILE:\s*(.*)", gen_text)
    return m.group(1).strip() if m else None


def lifted_regions(gen_text, app_texts):
    """Every span of app source this harness lifts: a function lifted by name, and a region gen.py cuts with two
    `t.index(...)` calls. Both are read out of the harness's own code, so the check looks where the lift looks."""
    spans = []
    for name in lifted_names(gen_text) | declared_spans(gen_text):
        for path, text in app_texts:
            m = re.search(r"\bfun\s+" + re.escape(name) + r"\s*\(", blank_comments(text))
            if not m:
                # A DECLARED SPAN IS NOT ALWAYS A FUNCTION (2026-12-29): awaitlang lifts Setup, SetupFailure and
                # SetupReason, which are classes, and a check that only knew `fun` called its own statement stale.
                m2 = re.search(r"\b(?:class|object|interface|enum\s+class)\s+" + re.escape(name) + r"\b",
                               blank_comments(text))
                if m2:
                    body = block_from(text, m2.start())
                    spans.append((path, text, m2.start(), m2.start() + len(body)))
                    break
                continue
            if m:
                # AN EXPRESSION-BODIED FUNCTION ENDS AT ITS OWN LINE (2026-12-29). block_from() hunts for the next
                # `{`, and `private fun normPkg(pkg: String): String = pkg.replace(...)` has none: the span then ran
                # on to the next function that did, hundreds of lines later, and the check reported fields read by
                # walkPending() as if coldstart lifted it. A span that is not the lift is the same fault as a check
                # that cannot fail, one layer down.
                head_end = text.find("\n", m.start())
                head = text[m.start():head_end if head_end > 0 else len(text)]
                if "{" not in head and "=" in head:
                    spans.append((path, text, m.start(), head_end if head_end > 0 else len(text)))
                else:
                    body = block_from(text, m.start())
                    spans.append((path, text, m.start(), m.start() + len(body)))
                break
    for var, lit in INDEX_START.findall(gen_text):
        for end_var, end_lit, ref in INDEX_END.findall(gen_text):
            if ref != var:
                continue
            start_lit, stop_lit = unescape(lit), unescape(end_lit)
            for path, text in app_texts:
                i = text.find(start_lit)
                if i < 0:
                    continue
                j = text.find(stop_lit, i)
                if j < 0:
                    continue
                spans.append((path, text, i, j + len(stop_lit)))
    return spans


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


def read_names(text, start, end):
    code = blank_comments(text[start:end])
    local = set(LOCAL.findall(code))
    head = code[:code.find("{") + 1] if "{" in code else code
    local |= set(PARAM.findall(head))
    for m in LAMBDA_PARAM.finditer(code):
        for part in m.group(1).split(","):
            part = part.strip().split(":")[0].strip()
            if re.fullmatch(r"[A-Za-z_]\w*", part or ""):
                local.add(part)
    for m in re.finditer(r"\bfor\s*\(([^)]*)\)", code):
        for part in m.group(1).split(","):
            local.add(part.strip().split(":")[0].strip())
    for m in re.finditer(r"\bcatch\s*\(([^)]*)\)", code):
        local.add(m.group(1).split(":")[0].strip())
    out = []
    for m in IDENT.finditer(code):
        name = m.group(1)
        if name in KEYWORDS or name in local:
            continue
        out.append((name, start + m.start()))
    return out


def enclosing_fun(text, pos):
    found = "?"
    for m in FUN.finditer(blank_comments(text[:pos])):
        found = m.group(1)
    return found


def carried_names(gen_text, declares):
    names = set()
    for group in re.findall(r"for\s+fld\s+in\s*\(([^)]*)\)", gen_text, re.S):
        for part in group.split(","):
            part = part.strip().strip('"').strip()
            if re.fullmatch(r"[A-Za-z_]\w*", part):
                names.add(part)
    # ... and in ANY shape the harness writes one: a declaration line copied from the app, a field inside a
    # multi-line template, or a field inside a one-line object built with string concatenation. All three are the
    # harness carrying the field, and a check that could not see them would fire on harnesses that are correct.
    for text in [gen_text] + [unescape(l) for l in LITERAL.findall(gen_text)]:
        for m in re.finditer(r"\b(?:var|val)\s+(\w+)", blank_comments(text)):
            names.add(m.group(1))
    for path in declares:
        text = blank_comments(read(path))
        # EVERY DECLARATION COUNTS, the rule liftcheck.py already uses: a field declared in the driver's template
        # is carried, and the template writes several to a line ("var a = 1f; var b = 1f").
        for m in re.finditer(r"\b(?:var|val)\s+(\w+)", text):
            names.add(m.group(1))
    return names


def marked(gen_text, tag):
    """`# <tag>: a, b -- the reason` -> {name: reason}"""
    out = {}
    for m in re.finditer(tag + r":\s*([A-Za-z0-9_,\s]+?)\s*(?:--|:|$)(.*)", gen_text):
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


def unseen_reason(gen_text):
    """Why this harness's lift could not be read, and where the fix belongs: in this check, or in its gen.py.

    Two shapes, and they are different facts about a harness:
      * it slices the app's file through a helper of its own, but names what it slices in a way this check does not
        read (a variable, a list built elsewhere, a regex pattern) - the fix may be here or in that gen.py;
      * it does not slice the file at all: it compiles the app's own source, so every field is carried by
        construction and this check has nothing to ask - the harness should say so, and then it is not a gap.
    """
    for n, ln in enumerate(gen_text.split("\n"), 1):
        m = re.match(r"\s*def\s+(fun|function|lift|block|region|body)\s*\(", ln)
        if m:
            return ("it slices the app's file through its own %s() (gen.py:%d) and names what it slices in a shape "
                    "this check does not read: a variable, a list built elsewhere, or a regex pattern"
                    % (m.group(1), n),
                    "either tools/ci/liftfields.py (teach it that shape) or %s/gen.py, which can state it: "
                    "# LIFTFIELDS-SPANS: a, b")
    return ("it does not slice the app's file at all: it compiles the app's own source, so every field it reads is "
            "carried by construction",
            "%s/gen.py: say so with  # LIFTFIELDS-WHOLE-FILE: <why every field is carried>")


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
        elif a == "--gen":
            gen = argv[i + 1]
            i += 2
        elif a == "--generated":
            generated = argv[i + 1]
            i += 2
        elif a == "--declares":
            declares.append(argv[i + 1])
            i += 2
        else:
            sys.exit("liftfields: unknown argument %r" % a)
    if not apps or (not gen and not generated):
        sys.exit("liftfields: --app and one of --gen / --generated are required")

    app_texts = [(p, read(p)) for p in apps]

    if generated:
        # THE COMPILER'S OWN QUESTION, ASKED OF THE FILE THAT COMPILES (2026-12-29). Everything above infers what a
        # harness lifts from the text of its gen.py, and a gen.py mentions far more names than it lifts: the first
        # four harnesses this mode was compared against were all reported for fields read by functions they do not
        # carry at all. The generated file is not an inference. Whatever it reads and does not declare is a field
        # the harness is missing, and nothing else can be reported.
        gtext = blank_code(read(generated))
        fields = app_fields(app_texts)
        declared_here = set(re.findall(r"\b(?:var|val)\s+(\w+)", gtext))
        # THE HARNESS'S OTHER FILES DECLARE TOO (2026-12-29). A top-level property in Driver.kt is visible
        # unqualified inside the generated object in the same package: endsynth's enginePool, stuckAfterSentence and
        # recoverAfterSentence live there, and a check that read only the generated file called all three missing.
        for path in declares:
            declared_here |= set(re.findall(r"\b(?:var|val)\s+(\w+)", blank_comments(read(path))))
        # AND A NAME DECLARED AS A PARAMETER OR A LOCAL ANYWHERE IN THE FILE IS NOT A FIELD (2026-12-29): scansched's
        # `languages` is the parameter of resultApplied(ctx: Context, languages: Int), and `last` was the word "last"
        # inside a string.
        declared_here |= set(LOCAL.findall(gtext))
        for m in re.finditer(r"\bfun\s+\w+\s*\(([^)]*)\)", gtext):
            for part in m.group(1).split(","):
                declared_here.add(part.strip().split(":")[0].strip())
        # AN EXEMPTION IS READ WHERE THE READER IS (2026-12-29). It is a claim about the generated file, so the check
        # takes it from the generated file's own text and from nowhere else: a gen.py that means it must emit the
        # line into what it writes. That keeps the claim beside the code it is about, and it cannot be a note in a
        # file the reader of the generated Kotlin never opens.
        excused_here = marked(read(generated), "LIFTFIELDS-EXEMPT")
        stand_here = marked(read(gen), "LIFTFIELDS-STANDIN") if gen else {}
        problems, seen = [], set()
        for m in IDENT.finditer(gtext):
            name = m.group(1)
            if name in KEYWORDS or name in declared_here or name in excused_here or name in seen:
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
                "    carry it as the app declares it in the harness's gen.py, or write "
                "# LIFTFIELDS-EXEMPT: %s -- <why>."
                % (harness, name, fpath.split("/")[-1], fline, fdecl, name))
        for name in sorted(stand_here):
            pass
        if problems:
            print("liftfields: %s (generated)" % harness)
            print("\n".join(problems))
            return 1
        present = sum(1 for f in fields if re.search(r"\b" + re.escape(f) + r"\b", gtext))
        if present == 0:
            # NOT ONE OF THE APP CLASS'S FIELDS IS IN THIS FILE, so this file is not the lift: it is the old arm's
            # dump, the harness's own driver, or a generation that stopped early. A clean verdict here would be a
            # green about a file nothing was asked of - the fault this check exists for, one level down.
            print("liftfields: %s -- NOT CHECKED: not one of the app class's %d field(s) appears in %s, so that file "
                  "is not the lift." % (harness, len(fields), generated.split("/")[-1]))
            return 2
        print("liftfields: %s clean, read from the generated file: %d of the app class's field(s) appear in it, "
              "every one of them declared there." % (harness, present))
        return 0

    gen_text = read(gen)
    harness_dir = gen.rsplit("/", 1)[0].rsplit("/", 1)[-1]
    fields = app_fields(app_texts)
    carry = carried_names(gen_text, declares)
    excuse = marked(gen_text, "LIFTFIELDS-EXEMPT")
    stand = standins(gen_text)
    stand_ok = marked(gen_text, "LIFTFIELDS-STANDIN")
    declared = declared_spans(gen_text)
    spans = lifted_regions(gen_text, app_texts)

    problems = []
    DECL_OF = r"\b(?:fun|class|object|interface|enum\s+class|val|var)\s+"
    for name in sorted(declared):
        if not any(re.search(DECL_OF + re.escape(name) + r"\b", blank_comments(t)) for _, t in app_texts):
            problems.append(
                "  %s: gen.py says it lifts '%s' (LIFTFIELDS-SPANS) and no app file this harness reads declares it.\n"
                "    Either the declaration is stale or the app moved the function: both are fixed in %s/gen.py."
                % (harness, name, harness_dir))

    reported, read_fields = set(), set()
    for path, text, start, end in spans:
        for field, pos in read_names(text, start, end):
            if field not in fields:
                continue
            read_fields.add(field)
            if field in carry or field in excuse:
                continue
            key = (field, path)
            if key in reported:
                continue
            reported.add(key)
            fpath, fline, fdecl = fields[field]
            fun = enclosing_fun(text, pos)
            problems.append(
                "  %s: the lifted code in %s() reads the service field '%s', and the harness carries neither it "
                "nor a reason.\n"
                "    the app declares it at %s:%d  (%s)\n"
                "    the harness lifts that code out of %s (the read is near line %d)\n"
                "    carry it as the app declares it: add '%s' to the field list in %s/gen.py, so the app stays the "
                "one place it is defined;\n"
                "    or, if this region cannot act on it, write  # LIFTFIELDS-EXEMPT: %s -- <why>  in that file;\n"
                "    do not drop %s() from the lift to make this go away: that builds again and measures less, and "
                "nothing in any log says a case was lost."
                % (harness, fun, field, fpath.split("/")[-1], fline, fdecl, path.split("/")[-1],
                   text.count("\n", 0, pos) + 1, field, harness_dir, field, fun))

    for field, value in sorted(stand.items()):
        if field in stand_ok:
            continue
        problems.append(
            "  %s: the harness gives the service field '%s' a value of its own (%s), and says nothing about it.\n"
            "    a value the harness chose is the harness answering for the app, so it must say at the point of use "
            "what it cannot change;\n"
            "    write  # LIFTFIELDS-STANDIN: %s -- <what this number cannot affect, and what proves the behaviour "
            "instead>  in %s/gen.py;\n"
            "    or take the value from the platform the way the app does, which needs no reason at all."
            % (harness, field, value, field, harness_dir))

    if problems:
        print("liftfields: %s" % harness)
        print("\n".join(problems))
        return 1

    if not spans:
        why, fix = unseen_reason(gen_text)
        if whole_file(gen_text):
            why = whole_file(gen_text).split(". ")[0].strip().rstrip(".")
            print("liftfields: %s whole file, by its own statement: %s." % (harness, why))
            return 0
        print("liftfields: %s -- NO LIFT FOUND: %s." % (harness, why))
        print("    fix in %s" % (fix % harness_dir if "%s" in fix else fix))
        return 2

    print("liftfields: %s clean (%d lifted span(s), %d field(s) read by lifted code, every one carried or excused, "
          "%d stand-in(s) declared)" % (harness, len(spans), len(read_fields), len(stand)))
    return 0


if __name__ == "__main__":
    try:
        sys.exit(run(sys.argv[1:]))
    except SystemExit:
        raise
    except Exception as ex:  # noqa: BLE001 - a crash in this check is never a finding about the app
        print("liftfields: the check itself failed on %s: %s: %s" % (" ".join(sys.argv[1:3]), type(ex).__name__, ex))
        sys.exit(3)
