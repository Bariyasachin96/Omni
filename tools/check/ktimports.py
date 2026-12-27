import sys, os, re
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import evpaths
SRC = evpaths.kotlin_dir()

BUILTINS = set('''
String Int Long Float Double Boolean Char Byte Short Unit Any Nothing Array List MutableList
Set MutableSet Map MutableMap Pair Triple Comparable Comparator Iterable Iterator Sequence Collection
Exception Throwable RuntimeException IllegalStateException IllegalArgumentException
InterruptedException IndexOutOfBoundsException NumberFormatException UnsupportedOperationException SecurityException
ArrayList ArrayDeque HashMap HashSet LinkedHashMap LinkedHashSet Object Runnable Thread ThreadLocal Class Runtime Regex CharSequence
Number Enum Lazy Result System Character Charsets Math StringBuilder ByteArray IntArray
FloatArray ShortArray LongArray DoubleArray BooleanArray CharArray Integer Locale Collections
JvmStatic JvmField Volatile Synchronized Suppress Deprecated SuppressLint JvmOverloads Throws
OptIn Composable IntRange
# THE UNSIGNED FAMILY IS DEFAULT-IMPORTED TOO (2026-12-27, check-all red on the clean tip 332c8741). kotlin.ULong,
# kotlin.ULongArray and kotlin.ExperimentalUnsignedTypes need no import - the same as Int and IntArray above - and
# omitting them reported three built-in types in SharedSentences.kt and SharedTables.kt as unimported names.
UInt ULong UShort UByte UIntArray ULongArray UShortArray UByteArray ExperimentalUnsignedTypes
'''.split())

DECL_RE = re.compile(r'\b(?:class|object|interface|enum\s+class|annotation\s+class)\s+([A-Z]\w*)')
CONST_RE = re.compile(r'\b(?:val|var)\s+([A-Z]\w*)\b')
FUN_RE = re.compile(r'\bfun\s+(?:<[^>]*>\s*)?([A-Z]\w*)\s*\(')
# A capitalised TOP-LEVEL val/var -- SCREAMING_SNAKE is Kotlin's own convention
# for one, so HIDDEN_MODES in ModesScreen.kt looks exactly like an unimported type
# to the scan below. Anchored at column 0 on purpose: CONST_RE matches every
# `val X` including locals and class properties, and adding those module-wide
# would suppress real findings rather than one false one.
TOP_VAL_RE = re.compile(r'^(?:const\s+)?(?:val|var)\s+([A-Z]\w*)\b', re.M)

# Receiver-scope members: called on a scope, never imported. Verified against the
# material3 sources for the version we build against, not assumed --
#   1.4.0 : class ExposedDropdownMenuBoxScope { ... public final void
#           ExposedDropdownMenu(...) }        -> MEMBER, must NOT be imported
#   1.5.0 : `public fun ExposedDropdownMenuBoxScope.ExposedDropdownMenu(...)` at
#           top level, the member left HIDDEN-deprecated -> extension, needs an
#           import (BOM 2026.11.01, 2026-11-20: without it, "Unresolved
#           reference 'ExposedDropdownMenu'").
# None is left. Revisit this whenever the Compose BOM moves.
COMPOSE_SCOPE_MEMBERS = set()

ANDROID_INHERITED = set('''
AUDIO_SERVICE START_STICKY START_NOT_STICKY START_REDELIVER_INTENT NOTIFICATION_SERVICE
BIND_AUTO_CREATE MODE_PRIVATE RESULT_OK RESULT_CANCELED CONTEXT_IGNORE_SECURITY
TELEPHONY_SERVICE POWER_SERVICE ACTIVITY_SERVICE
'''.split())

# Names that are RECEIVER-SCOPE members, never importable on their own. Importing
# one compiles to an unresolved reference, which no missing-import check could
# ever see -- so flag the import itself.
SCOPE_ONLY_IMPORTS = set("""
weight align alignByBaseline matchParentSize menuAnchor animateItemPlacement
""".split())


def code_only(text):
    """Strip comments and string literals so only real code is scanned."""
    text = re.sub(r'"""(?:.|\n)*?"""', '""', text)
    text = re.sub(r'(?<!\\)"(?:[^"\\\n]|\\.)*"', '""', text)
    # Char literals ('A', '\n', '\u0041'): a capital letter in one is not a name
    # (2026-11-20: `it in 'A'..'Z'` read as the types A and Z).
    text = re.sub(r"'(?:[^'\\\n]|\\u[0-9a-fA-F]{4}|\\.)'", "' '", text)
    text = re.sub(r'//[^\n]*', '', text)
    text = re.sub(r'/\*(?:.|\n)*?\*/', '', text)
    return text


def bad_scope_imports(text):
    out = []
    for m in re.finditer(r'^import\s+([\w.]+)\s*$', text, re.M):
        leaf = m.group(1).rsplit('.', 1)[-1]
        if leaf in SCOPE_ONLY_IMPORTS:
            out.append((m.group(1), text[:m.start()].count(chr(10)) + 1))
    return out


def declared_types(text):
    return set(DECL_RE.findall(text))


# An enum class's entries (2026-11-26: an enum's NINADA entry read as
# unimported types): the capitalised names that start the lines of its body,
# up to its first ';' or '}'.
ENUM_BODY_RE = re.compile(r'\benum\s+class\s+\w+[^{]*\{([^;}]*)')


def enum_entries(text):
    # A one-line enum (2026-12-23: `enum class Mode { MASCULINE, FEMININE,
    # DIGITS }` in HebrewNumbers.kt was read as three unimported types) puts its
    # entries on the SAME line as the brace, where a line-anchored pattern never
    # looks. Split the body on commas and newlines instead, and take the leading
    # capitalised word of each part: that reads both shapes, and a constructor
    # argument (`A(1)`) or an annotation (`@Deprecated B`) cannot be mistaken for
    # an entry because the entry is always the first token of its part.
    out = set()
    for body in ENUM_BODY_RE.findall(text):
        for part in re.split(r'[,\n]', body):
            m = re.match(r'\s*([A-Z][A-Z0-9_]*)\b', part)
            if m:
                out.add(m.group(1))
    return out


def selftest():
    """The enum-entry parsing, on the shapes that broke it. Exits non-zero on a miss."""
    cases = [
        # the one-line enum that was read as unimported types
        ('enum class Mode { MASCULINE, FEMININE, DIGITS }',
         {'MASCULINE', 'FEMININE', 'DIGITS'}),
        # a multi-line body with entries that carry constructor arguments
        ('enum class Kind {\n    A(1),\n    B("x"),\n    C\n}',
         {'A', 'B', 'C'}),
        # entries before a semicolon, members after it: only the entries count
        ('enum class E {\n    ONE,\n    TWO;\n    fun f() = ONE\n}',
         {'ONE', 'TWO'}),
    ]
    bad = 0
    for src, want in cases:
        got = enum_entries(src)
        if got != want:
            print('selftest FAIL: %r -> %s, wanted %s' % (src, sorted(got), sorted(want)))
            bad += 1
    # The regression itself: a name that IS an enum entry must not be reported.
    src = 'enum class Mode { MASCULINE, FEMININE, DIGITS }\nval m = Mode.FEMININE\n'
    known = declared_types(src) | enum_entries(src)
    for name in ('FEMININE', 'DIGITS', 'MASCULINE'):
        if name not in known:
            print('selftest FAIL: %s would be reported as unimported' % name)
            bad += 1
    print('ktimports selftest: %s' % ('ok' if bad == 0 else '%d FAILED' % bad))
    return 1 if bad else 0


def main():
    files = [f for f in sorted(os.listdir(SRC)) if f.endswith('.kt')]
    module_types = set()
    sources = {}
    for f in files:
        text = open(os.path.join(SRC, f), encoding='utf-8').read()
        sources[f] = text
        module_types |= declared_types(text)
        module_types |= enum_entries(text)
        module_types |= set(re.findall(r'^typealias\s+([A-Z]\w*)', text, re.M))
        module_types |= set(FUN_RE.findall(text))
        module_types |= set(TOP_VAL_RE.findall(text))

    problems = []
    for f in files:
        for imp, ln in bad_scope_imports(sources[f]):
            problems.append((f, ln, imp, 'SCOPE-ONLY import: ' + imp))
    for f in files:
        code = code_only(sources[f])
        imported = {m.rsplit('.', 1)[-1]
                    for m in re.findall(r'^import\s+([\w.]+)', code, re.M)}
        local = declared_types(code) | set(CONST_RE.findall(code)) | set(FUN_RE.findall(code))
        # a generic function's own type parameters: fun <T> f(...), fun <K, V> g(...)
        for params in re.findall(r'\bfun\s*<([^>]*)>', code):
            local |= set(re.findall(r'(?:^|,)\s*(?:reified\s+)?([A-Z]\w*)', params))
        lines = sources[f].split('\n')
        for m in re.finditer(r'(?<![\w.$"@])([A-Z]\w*)\b', code):
            name = m.group(1)
            if (name in imported or name in local or name in module_types
                    or name in BUILTINS or name in ANDROID_INHERITED
                    or name in COMPOSE_SCOPE_MEMBERS or name in ('R', 'BuildConfig')):
                continue
            line = code[:m.start()].count('\n') + 1
            problems.append((f, line, name, lines[line - 1].strip()[:90]))

    seen, uniq = set(), []
    for p in problems:
        if (p[0], p[2]) in seen:
            continue
        seen.add((p[0], p[2]))
        uniq.append(p)
    print('unimported capitalised names:', len(uniq))
    for x in uniq:
        print('   %-24s %4d  %-26s %s' % x)
    return 1 if uniq else 0


if __name__ == '__main__':
    if '--selftest' in sys.argv:
        sys.exit(selftest())
    sys.exit(main())
