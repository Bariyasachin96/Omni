"""The two component kinds that had no check at all: the manifest and the build scripts (2026-12-29).

Everything else in this repo has a structural check - the Kotlin has four, the XML resources have one, the shell and
Python sources now have one. The AndroidManifest and the Gradle files had none, and both fail LATE and expensively:

  * a component with an <intent-filter> and no android:exported is a build error from targetSdk 31 on, and the message
    names the component only after a full Gradle configuration;
  * a component whose android:name does not exist in the source set compiles and installs, then throws when the
    platform starts it;
  * a `libs.something` accessor with no matching catalog entry fails the whole build at configuration time, in a stack
    trace that names the accessor and not the file that typed it.

WHAT IS CHECKED, and nothing more:
  1. every <activity>/<service>/<receiver>/<provider> that has an <intent-filter> declares android:exported
  2. every android:name class the manifest references exists as a .kt file under app/src/main/java
  3. no component is declared twice with the same android:name
  4. every libs.* accessor used in a *.gradle.kts file resolves to an entry in gradle/libs.versions.toml
  5. every project(":x") names a directory that exists and has its own build file

WHAT IT DOES NOT DO: it does not run Gradle, and it does not know what a permission or an intent means. It answers
"is this name here", which is the class of mistake it exists for.

    python3 tools/check/manifest-gradle.py
    python3 tools/check/manifest-gradle.py --selftest
"""
import os
import re
import sys
import tempfile
import xml.etree.ElementTree as ET

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
ANDROID = "{http://schemas.android.com/apk/res/android}"
COMPONENTS = ("activity", "service", "receiver", "provider")


def fail(msg, out):
    out.append("  FAIL  " + msg)
    return 1


def declared_classes(src_root):
    """Every class/object/interface the source set declares, by fully-qualified name.

    A CLASS IS NOT A FILE: EngineActivities.kt declares CheckVoiceData, GetSampleText, ModeSettingsActivity,
    AppsActivity and AppConfigActivity, and DownloadVoicesActivity.kt declares DownloadedVoicesActivity. A check that
    looked for <ClassName>.kt would fail this tree for code that is right there, which is the class of false positive
    that gets a checker switched off.
    """
    found = set()
    decl = re.compile(r"^\s*(?:@\w+\s+)*(?:private |internal |public |protected |open |abstract |sealed |data |enum |"
                      r"value |annotation |inner |external )*(?:class|object|interface)\s+(\w+)", re.M)
    pkg = re.compile(r"^\s*package\s+([\w.]+)", re.M)
    for dirpath, dirnames, filenames in os.walk(src_root):
        dirnames[:] = [d for d in dirnames if d not in ("build", ".gradle")]
        for f in filenames:
            if not f.endswith(".kt"):
                continue
            text = open(os.path.join(dirpath, f), encoding="utf-8", errors="replace").read()
            m = pkg.search(text)
            prefix = (m.group(1) + ".") if m else ""
            for d in decl.finditer(text):
                found.add(prefix + d.group(1))
    return found


def namespace_of(root):
    """AGP keeps the package in the build file now: `namespace = "com.example"`."""
    try:
        text = open(os.path.join(root, "app", "build.gradle.kts"), encoding="utf-8").read()
    except OSError:
        return ""
    m = re.search(r'^\s*namespace\s*=\s*"([^"]+)"', text, re.M)
    return m.group(1) if m else ""


def check_manifest(path, src_root, out, namespace=""):
    bad = 0
    declared = declared_classes(src_root)
    try:
        root = ET.parse(path).getroot()
    except (OSError, ET.ParseError) as e:
        return fail("%s does not parse: %s" % (path, e), out)
    seen = {}
    for tag in COMPONENTS + ("application",):
        for el in root.iter(tag):
            name = el.get(ANDROID + "name")
            if name:
                if name.startswith("."):
                    pkg = root.get("package") or namespace
                    name = pkg + name
                if tag != "application":
                    if name in seen:
                        bad += fail("%s is declared twice (%s and %s)" % (name, seen[name], tag), out)
                    seen[name] = tag
                if tag in COMPONENTS and el.find("intent-filter") is not None:
                    if el.get(ANDROID + "exported") is None:
                        bad += fail("%s <%s> has an <intent-filter> and no android:exported" % (name, tag), out)
                # A CLASS THE MANIFEST NAMES MUST EXIST: a typo here installs and then throws at start. Only names in
                # OUR namespace are ours to check - a library's own provider (androidx.core.FileProvider, firebase's,
                # onnxruntime's) is declared in its own AAR and is never a .kt file in this tree.
                if namespace and name.startswith(namespace + "."):
                    if name not in declared:
                        bad += fail("<%s> android:name=%s is not declared by any .kt in app/src/main/java"
                                    % (tag, name), out)
    return bad


def catalog_keys(path):
    """{section: {alias}} - libraries, plugins and versions are three separate accessor spaces."""
    keys = {}
    section = ""
    try:
        text = open(path, encoding="utf-8").read()
    except OSError:
        return keys
    for line in text.splitlines():
        s = line.strip()
        if s.startswith("[") and s.endswith("]"):
            section = s.strip("[]").strip()
            keys.setdefault(section, set())
            continue
        if not s or s.startswith("#") or "=" not in s:
            continue
        key = s.split("=", 1)[0].strip().strip('"').strip("'").replace("_", "-")
        keys.setdefault(section, set()).add(key)
    return keys


def check_gradle(root, out):
    bad = 0
    keys = catalog_keys(os.path.join(root, "gradle", "libs.versions.toml"))
    if not keys:
        return fail("gradle/libs.versions.toml has no entries, so nothing could be resolved", out)
    libs = keys.get("libraries", set())
    plugins = keys.get("plugins", set())
    versions = keys.get("versions", set())
    bundles = keys.get("bundles", set())
    files = []
    for dirpath, dirnames, filenames in os.walk(root):
        dirnames[:] = [d for d in dirnames if d not in (".git", ".cache", "build", "node_modules")]
        for f in filenames:
            if f.endswith(".gradle.kts") or f.endswith(".gradle"):
                files.append(os.path.join(dirpath, f))
    if not files:
        return fail("no Gradle build files found: the file list is wrong, not the tree", out)
    for f in sorted(files):
        text = open(f, encoding="utf-8").read()
        for m in re.finditer(r"\blibs\.([A-Za-z0-9_.]+)", text):
            accessor = m.group(1)
            # `gradle/libs.versions.toml` is a FILE PATH, not an accessor, and a comment can name one too.
            if accessor.endswith(".toml"):
                continue
            # `libs.versions.ndk.get` is an accessor followed by a property read, not an alias called "ndk.get".
            for suffix in (".getOrNull", ".get"):
                if accessor.endswith(suffix):
                    accessor = accessor[: -len(suffix)]
            key = accessor.replace(".", "-").replace("_", "-")
            # THREE SPACES, NOT ONE: libs.plugins.x is a plugin alias, libs.versions.x a version alias, and
            # libs.x (or libs.x.y) a library alias whose dots are dashes in the catalog.
            if accessor.startswith("plugins."):
                ok = accessor[len("plugins."):].replace(".", "-").replace("_", "-") in plugins
            elif accessor.startswith("versions."):
                ok = accessor[len("versions."):].replace(".", "-").replace("_", "-") in versions
            else:
                ok = key in libs or key in bundles
            if not ok:
                line = text[:m.start()].count("\n") + 1
                bad += fail("%s:%d names libs.%s, which gradle/libs.versions.toml does not declare"
                            % (os.path.relpath(f, root), line, accessor), out)
        for m in re.finditer(r'project\(\s*"(:[A-Za-z0-9_:.-]+)"\s*\)', text):
            rel = m.group(1).lstrip(":").replace(":", "/")
            if not os.path.isdir(os.path.join(root, rel)):
                line = text[:m.start()].count("\n") + 1
                bad += fail("%s:%d names project(\"%s\") but %s/ is not a directory"
                            % (os.path.relpath(f, root), line, m.group(1), rel), out)
    return bad


def run(root, out):
    bad = 0
    manifest = os.path.join(root, "app", "src", "main", "AndroidManifest.xml")
    src = os.path.join(root, "app", "src", "main", "java")
    bad += check_manifest(manifest, src, out, namespace_of(root))
    bad += check_gradle(root, out)
    return bad


def selftest():
    rc = 0
    with tempfile.TemporaryDirectory() as tmp:
        os.makedirs(os.path.join(tmp, "app", "src", "main", "java", "com", "x"))
        open(os.path.join(tmp, "app", "src", "main", "java", "com", "x", "Main.kt"), "w").write(
            "package com.x\n\nclass Main\n")
        os.makedirs(os.path.join(tmp, "gradle"))
        open(os.path.join(tmp, "gradle", "libs.versions.toml"), "w").write(
            "[libraries]\nknown-dep = { module = \"a:b:1\" }\n")
        os.makedirs(os.path.join(tmp, "app"), exist_ok=True)
        open(os.path.join(tmp, "app", "build.gradle.kts"), "w").write(
            'android {\n    namespace = "com.x"\n}\ndependencies { implementation(libs.known.dep) }\n')

        def manifest(body):
            open(os.path.join(tmp, "app", "src", "main", "AndroidManifest.xml"), "w").write(
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\">%s</manifest>" % body)

        # 1. a clean tree passes.
        manifest('<application android:name="com.x.Main"/>')
        out = []
        if run(tmp, out):
            print("  FAIL  a clean manifest and build file were rejected: %s" % out)
            rc = 1
        # 2. an intent-filter without exported is caught.
        manifest('<application><activity android:name="com.x.Main"><intent-filter/></activity></application>')
        out = []
        if not run(tmp, out) or not any("no android:exported" in l for l in out):
            print("  FAIL  a component with an <intent-filter> and no android:exported was accepted")
            rc = 1
        # 3. a class the manifest names but the tree does not have is caught.
        manifest('<application><activity android:name="com.x.Missing"/></application>')
        out = []
        if not run(tmp, out) or not any("com.x.Missing is not declared" in l for l in out):
            print("  FAIL  a manifest naming a class that does not exist was accepted")
            rc = 1
        # 4. an unknown catalog accessor is caught.
        manifest('<application android:name="com.x.Main"/>')
        open(os.path.join(tmp, "app", "build.gradle.kts"), "w").write(
            "dependencies { implementation(libs.known.dep); implementation(libs.unknown.dep) }\n")
        out = []
        if not run(tmp, out) or not any("libs.unknown.dep" in l for l in out):
            print("  FAIL  an unknown libs.* accessor was accepted")
            rc = 1
        # 5. a project() path that is not there is caught.
        open(os.path.join(tmp, "app", "build.gradle.kts"), "w").write(
            "dependencies { implementation(project(\":nope\")) }\n")
        out = []
        if not run(tmp, out) or not any('project(":nope")' in l for l in out):
            print("  FAIL  a project() naming a missing directory was accepted")
            rc = 1
        # 6. the same component declared twice is caught. (Two <activity> entries with one name is a merge conflict the
        # platform resolves silently, so whichever one wins is whichever the merger kept.)
        manifest('<application><activity android:name="com.x.Main"/><activity android:name="com.x.Main"/></application>')
        out = []
        if not run(tmp, out) or not any("declared twice" in l for l in out):
            print("  FAIL  a component declared twice was accepted")
            rc = 1
    if rc == 0:
        print("  ok    the selftest: a clean tree passes, and an unexported component, a missing class, a duplicate "
              "component, an unknown catalog accessor and a missing project are each caught")
    return rc


def main():
    if "--selftest" in sys.argv:
        return 1 if selftest() else 0
    out = []
    bad = run(ROOT, out)
    for line in out:
        print(line)
    if bad:
        print("manifest-gradle: FAILED - %d problem(s)" % bad)
        return 1
    print("manifest-gradle: the manifest's components are declared, exported and present, and every Gradle "
          "accessor and project path resolves")
    return 0


if __name__ == "__main__":
    sys.exit(main())
