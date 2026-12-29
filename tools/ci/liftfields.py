#!/usr/bin/env python3
"""A LIFTED FUNCTION THAT READS A FIELD THE HARNESS DOES NOT CARRY (2026-12-29).

The harnesses in tools/verify lift named code out of the app's sources: a function by name, or a region from one
anchor line to another. Lifted code that reads a CLASS FIELD needs that field in the harness too, and the harnesses
carry fields as a NAMED SET: a tuple in gen.py, or a line in the driver's template. A field the app adds is
invisible to that set until someone adds it by hand, and the evening of 2026-12-29 spent three harnesses on exactly
that (0070's own field, speakpipe's 0138, langstore's TextToSpeech shim).

The failure that costs most is not the compile error. It is the tempting fix: drop the function that reads the new
field from the lift's list, which makes the harness build again and measure less, with nothing in any log to say a
case was lost. This check exists to make that fix unnecessary, by naming the field, the function, the harness and
what to do about it, BEFORE anything compiles.

It also names every field the harness gives a value of its own, so a stand-in is never silent: a number the harness
chose is a number the harness answers for the app, and it must say at the point of use what it cannot change.

Usage:
  liftfields.py --harness NAME --app APP.kt [--app APP.kt] --gen GEN.py [--declares FILE] ...

Exit 0 when every field a lifted body reads is carried or excused, and every stand-in is declared. Exit 1 otherwise.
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

FIELD = re.compile(
    r"^    (?:(?:private|public|internal|protected|lateinit|const|override|open|final"
    r"|@\w+(?:\([^)]*\))?)\s+)*(var|val)\s+(\w+)", re.M)
SIG = re.compile(r"(?:^|\s)(?:(?:private|public|internal|protected|override|open|suspend|inline)\s+)*fun\s+(\w+)\s*\(")
FUN = re.compile(r"\bfun\s+(\w+)\s*\(")
LOCAL = re.compile(r"\b(?:val|var)\s+(\w+)")
PARAM = re.compile(r"\b(\w+)\s*:")
LAMBDA_PARAM = re.compile(r"\{\s*([\w\s,:<>?.]+?)\s*->")
IDENT = re.compile(r"(?<![\w.$])([A-Za-z_]\w*)")
LITERAL = re.compile(r'"((?:[^"\\]|\\.)*)"')
INDEX_START = re.compile(r'(\w+)\s*=\s*\w+\.index\("((?:[^"\\]|\\.)*)"\)')
INDEX_END = re.compile(r'(\w+)\s*=\s*\w+\.index\("((?:[^"\\]|\\.)*)",\s*(\w+)\)')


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
    """Every function name the harness's gen.py lifts by name. Over-inclusion is harmless: a name the app does not
    declare is skipped."""
    names = set()
    for lit in LITERAL.findall(gen_text):
        m = SIG.search(unescape(lit))
        if m:
            names.add(m.group(1))
    # A HARNESS THAT NAMES THE FUNCTION IN A HELPER CALL (2026-12-29): approute lifts with `fun(text,
    # "hasEngineForLang")` rather than a copy of the declaration line, so the name is a bare literal beside a call.
    # Without this the check found no lift in such a harness at all - which it now reports as NO LIFT FOUND rather
    # than a pass, and which is still nothing measured.
    for m in re.finditer(r"\b(?:fun|lift|block|region|body)\s*\(\s*\w+\s*,\s*\"([A-Za-z_]\w*)\"", gen_text):
        names.add(m.group(1))
    for group in re.findall(r"for\s+\w+\s+in\s*\(([^)]*)\)", gen_text):
        for part in group.split(","):
            part = part.strip().strip('"').strip()
            if re.fullmatch(r"[A-Za-z_]\w*", part):
                names.add(part)
    return names


def lifted_regions(gen_text, app_texts):
    """Every span of app source this harness lifts: a function lifted by name, and a region gen.py cuts with two
    `t.index(...)` calls. Both are read out of the harness's own code, so the check looks where the lift looks."""
    spans = []
    for name in lifted_names(gen_text):
        for path, text in app_texts:
            m = re.search(r"\bfun\s+" + re.escape(name) + r"\s*\(", blank_comments(text))
            if m:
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
    # A FIELD CARRIED BY COPYING ITS DECLARATION LINE (2026-12-29). Most harnesses carry a field by naming it in a
    # tuple and copying the app's line; voicelist and voicenow name the line itself (`line(n, "private val
    # parsedLocales")`, `t.index("    private val writes = ...")`). Both are the app's own declaration carried into
    # the lift, so both count, and a check that missed the second shape would fire on harnesses that are correct.
    # ... and in ANY shape the harness writes one: a declaration line copied from the app, a field inside a
    # multi-line template, or a field inside a one-line object built with string concatenation. All three are the
    # harness carrying the field, and a check that could not see them would fire on harnesses that are correct.
    for text in [gen_text] + [unescape(l) for l in LITERAL.findall(gen_text)]:
        for m in re.finditer(r"\b(?:var|val)\s+(\w+)", blank_comments(text)):
            names.add(m.group(1))
    for group in re.findall(r"for\s+fld\s+in\s*\(([^)]*)\)", gen_text, re.S):
        for part in group.split(","):
            part = part.strip().strip('"').strip()
            if re.fullmatch(r"[A-Za-z_]\w*", part):
                names.add(part)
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


def main(argv):
    harness = "?"
    apps, gen, declares = [], None, []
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
        elif a == "--declares":
            declares.append(argv[i + 1])
            i += 2
        else:
            sys.exit("liftfields: unknown argument %r" % a)
    if not apps or not gen:
        sys.exit("liftfields: --app and --gen are both required")

    app_texts = [(p, read(p)) for p in apps]
    gen_text = read(gen)
    fields = app_fields(app_texts)
    carry = carried_names(gen_text, declares)
    excuse = marked(gen_text, "LIFTFIELDS-EXEMPT")
    stand = standins(gen_text)
    stand_ok = marked(gen_text, "LIFTFIELDS-STANDIN")
    harness_dir = gen.rsplit("/", 1)[0].rsplit("/", 1)[-1]

    problems, reported, read_fields = [], set(), set()
    for path, text, start, end in lifted_regions(gen_text, app_texts):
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

    spans = lifted_regions(gen_text, app_texts)
    if not spans:
        print("liftfields: %s -- NO LIFT FOUND. This harness's gen.py names no function and cuts no region this "
              "check can see in %s, so it has measured nothing here. That is a gap in the check, not a pass."
              % (harness, ", ".join(p.split("/")[-1] for p in apps)))
        return 2

    if problems:
        print("liftfields: %s" % harness)
        print("\n".join(problems))
        return 1
    print("liftfields: %s clean (%d lifted span(s), %d field(s) read by lifted code, every one carried or excused, "
          "%d stand-in(s) declared)" % (harness, len(spans), len(read_fields), len(stand)))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
