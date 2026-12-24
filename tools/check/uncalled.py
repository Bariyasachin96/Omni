#!/usr/bin/env python3
"""REPORT the functions nothing in this tree calls. Not a gate.

    python3 tools/check/uncalled.py [--quiet-empty]

WHY IT IS A REPORT AND NOT A CHECK (2026-12-24). This sees NAMES, not resolution: it asks whether a declared
function's name appears anywhere but its own declaration. That is enough to catch a whole object nothing can
reach - it found HebrewFrontend, added in 89801fa2 with no caller in the tree - and it is not enough to be a
gate, because four things are invisible to it:

  * reflection and JNI: a name looked up by string, or called from C++;
  * XML and manifest references (a View's android:onClick, a service name);
  * anything reached only from a harness, a script or a Gradle task outside the sources scanned here;
  * a member called through a receiver whose name differs from the declaration's.

A gate built on this would be a checker that guesses, and the repo already knows what that costs. As a report
it says "look here" on the commit that adds the thing, which is worth more than a red that cries wolf.

WHAT COUNTS AS A CALLER. app/ and sender/, main sources AND test sources (app/src/test, app/src/androidTest):
a function only a test calls is used, and counting it keeps the list short enough to read. Comments are
stripped before counting, so a name mentioned only in prose is not a caller.

IT PRINTS EVEN WHEN THE LIST IS EMPTY, with the counts and these exclusions, because a report that goes quiet
when it finds nothing teaches nobody anything.
"""
import glob
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
# CANDIDATES come from the app's own sources; CALLERS are counted there AND in the test sources, so a function
# only a test calls is not reported. Test methods themselves are never candidates: JUnit calls them by
# annotation, so every one of them would be a hit and the report would be a list of test names.
CANDIDATES = ["app/src/main/java", "sender/src/main/java"]
CALLERS = CANDIDATES + ["app/src/test/java", "app/src/androidTest/java", "sender/src/test/java"]
DECL = re.compile(r"^\s*(?:(private|internal|public|protected)\s+)?"
                  r"(?:suspend\s+|inline\s+|operator\s+|tailrec\s+|infix\s+)*"
                  r"fun\s+(?:<[^>]*>\s*)?(?:[\w.]+\.)?(\w+)\s*\(", re.M)


def stripped(path):
    text = open(path, encoding="utf-8").read()
    text = re.sub(r"/\*.*?\*/", "", text, flags=re.S)
    return re.sub(r"//.*", "", text)


def main():
    cand_files = []
    for base in CANDIDATES:
        cand_files += glob.glob(os.path.join(ROOT, base, "**", "*.kt"), recursive=True)
    call_files = []
    for base in CALLERS:
        call_files += glob.glob(os.path.join(ROOT, base, "**", "*.kt"), recursive=True)
    if not cand_files or not call_files:
        print("uncalled: NO SOURCES FOUND under " + ", ".join(CALLERS) + " - this report saw nothing")
        return 0
    clean = {f: stripped(f) for f in cand_files}
    everything = "\n".join(stripped(f) for f in call_files)
    declarations = []
    for path, text in clean.items():
        for m in DECL.finditer(text):
            line_start = text.rfind("\n", 0, m.start()) + 1
            line = text[line_start:text.find("\n", m.start())]
            if "override " in line:      # an implementation is called through its interface
                continue
            declarations.append((os.path.relpath(path, ROOT), m.group(2), m.group(1) or "public"))
    uncalled = []
    for path, name, vis in declarations:
        if len(re.findall(r"\b" + re.escape(name) + r"\b", everything)) <= 1:
            uncalled.append((path, name, vis))
    seen = set()
    rows = []
    for path, name, vis in sorted(uncalled):
        if (path, name) in seen:
            continue
        seen.add((path, name))
        rows.append("  %-58s %-26s %s" % (path, name, vis))
    print("uncalled: %d function declarations in %d main-source files; %d have no mention anywhere but their own "
          "declaration" % (len(declarations), len(cand_files), len(rows)))
    print("uncalled: callers counted in app/ and sender/, main AND test sources; comments stripped.")
    print("uncalled: INVISIBLE to this report - reflection, JNI and C++, XML and manifest references, harnesses "
          "and scripts, and a member called through a receiver. Read a hit as 'look here', not 'delete this'.")
    if rows:
        print("\n".join(rows))
    else:
        print("  (none)")
    # WHOLE OBJECTS NOTHING NAMES (2026-12-24). A Kotlin `object` is a singleton: no framework constructs it, so
    # its name appearing nowhere else means nothing can reach any of its members - which is how HebrewFrontend,
    # an entire Hebrew frontend, sat in the tree with one unreachable function inside it. Classes are left out on
    # purpose: Activities, Services and Views are named in the manifest or inflated from XML, and a list that
    # reports those is a list nobody reads.
    obj_re = re.compile(r"^\s*(?:internal\s+|private\s+)?object\s+(\w+)", re.M)
    objects = []
    for path, text in clean.items():
        for m in obj_re.finditer(text):
            name = m.group(1)
            if len(re.findall(r"\b" + re.escape(name) + r"\b", everything)) <= 1:
                objects.append("  %-58s %s" % (os.path.relpath(path, ROOT), name))
    print("uncalled: %d objects nothing names%s" % (len(objects), "" if objects else " (none)"))
    if objects:
        print("\n".join(sorted(set(objects))))
    return 0


if __name__ == "__main__":
    sys.exit(main())
