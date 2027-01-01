#!/usr/bin/env bash
# PHONON'S LIBRARY IS IN EVERY PUBLISHED ARTIFACT, AND THE EMULATOR'S IS IN NONE OF THEM.
#
#   tools/check/phonon-abis.sh EasyVoice-1.apk EasyVoice-1-arm64-v8a.apk --bundle EasyVoice-1.aab
#   tools/check/phonon-abis.sh --emulator app-debug.apk
#   tools/check/phonon-abis.sh --selftest
#
# WHY (2027-01-01). libptts_ffi.so is what makes a Phonon voice speak, and an APK that ships without it does not
# fail to build, does not fail to install, and does not crash: it opens, lists the voices, and says "Phonon is not
# available on this device" when one is chosen. That is the right behaviour when the ABI is not supported, and it
# is also what a packaging mistake looks like, so the two have to be told apart by reading the finished file.
#
# THE OTHER DIRECTION IS THE ONE THAT COSTS THE OWNER BYTES. CI's emulators are x86_64, so an emulator job needs an
# x86_64 copy of the library (app/src/emulatorX86/jniLibs, added only when -PevEmulatorAbis is passed). That copy is
# 9,593,328 bytes and the owner's rule is about the file he downloads, so it must never reach a published APK, the
# arm64 split, or the Play bundle. A source-set mistake would put it there silently; this reads the artifacts.
#
# WHAT IT ASSERTS
#   default (a published artifact): arm64-v8a and armeabi-v7a each carry libptts_ffi.so, and NO x86_64 entry exists
#   --emulator:                     x86_64 carries libptts_ffi.so (that is the whole point of that build)
#
# A CHECK THAT CANNOT SEE IS A FAILURE. An artifact that is not a readable zip, or that has no lib/ entries at all,
# exits non-zero rather than reporting ok: an unreadable artifact leaves the claim unproven.
set -euo pipefail

mode=published
selftest=0
args=()
for a in "$@"; do
  case "$a" in
    --emulator) mode=emulator ;;
    --selftest) selftest=1 ;;
    --bundle) ;;
    -*) echo "usage: $0 [--emulator] <artifact>... | --selftest" >&2; exit 2 ;;
    *) args+=("$a") ;;
  esac
done

read_artifacts() {
  python3 - "$mode" "$@" <<'PY'
import re, sys, zipfile

mode = sys.argv[1]
paths = [p for p in sys.argv[2:] if p]
LIB = "libptts_ffi.so"
# lib/<abi>/<file> in an APK, base/lib/<abi>/<file> in a bundle.
BUNDLE_LIB = re.compile(r"^(?:[^/]+/)?lib/([^/]+)/([^/]+\.so)$")
problems = []
notes = []

for path in paths:
    try:
        z = zipfile.ZipFile(path)
    except Exception as exc:  # not a zip, or not readable: unproven, not ok
        print("  %s: cannot be read as an artifact (%s)" % (path, exc))
        problems.append("%s is not a readable artifact" % path)
        continue
    names = z.namelist()
    # AN APP BUNDLE KEEPS THE SAME LIBRARIES ONE LEVEL DOWN (2027-01-01): a bundle stores them under base/lib/<abi>/, so a
    # check that only knew the APK's lib/ read a perfectly good bundle as "nothing to read" and failed the build. Both
    # shapes are read, and the ABI is the segment before the file in either.
    libs = [n for n in names if BUNDLE_LIB.match(n)]
    if not libs:
        print("  %s: no lib/<abi>/*.so entries at all -- nothing to read, so nothing is proven" % path)
        problems.append("%s carries no lib/ entries" % path)
        continue
    abis = sorted({BUNDLE_LIB.match(n).group(1) for n in libs})
    has = {abi: any(BUNDLE_LIB.match(n).group(1) == abi and BUNDLE_LIB.match(n).group(2) == LIB for n in libs)
           for abi in abis}
    notes.append("%s: ABIs %s; %s %s" % (path, ", ".join(abis), LIB,
                                         ", ".join("%s=%s" % (a, "yes" if has.get(a) else "no")
                                                   for a in ("arm64-v8a", "armeabi-v7a", "x86_64"))))
    if mode == "published":
        for abi in ("arm64-v8a", "armeabi-v7a"):
            if abi in abis and not has.get(abi):
                print("  %s: ships %s but no lib/%s/%s -- that device has no Phonon at all" % (path, abi, abi, LIB))
                problems.append("%s ships %s without %s" % (path, abi, LIB))
        if "x86_64" in abis:
            print("  %s: carries an x86_64 ABI -- the emulator-only library is in a published artifact" % path)
            problems.append("%s carries an x86_64 ABI" % path)
    else:
        if not has.get("x86_64"):
            print("  %s: this is an emulator build but carries no lib/x86_64/%s" % (path, LIB))
            problems.append("%s carries no lib/x86_64/%s" % (path, LIB))

for n in notes:
    print("  " + n)
# THE LAST LINE NAMES WHAT IS WRONG (2027-01-01). CI publishes only this line, through annotate.sh, and the lines
# above it need admin to read; a red that says "1 problem(s)" costs someone a reproduction of the whole job.
if problems:
    print("phonon-abis: %d problem(s): %s" % (len(problems), "; ".join(problems)))
    sys.exit(1)
print("phonon-abis: %s ok on %d artifact(s)" % (mode, len(paths)))
PY
}

if [ "$selftest" = 1 ]; then
  tmp=$(mktemp -d)
  trap 'rm -rf "$tmp"' EXIT
  python3 - "$tmp" <<'PY'
import sys, zipfile, os
tmp = sys.argv[1]
def mk(name, entries):
    with zipfile.ZipFile(os.path.join(tmp, name), "w") as z:
        for e in entries:
            z.writestr(e, b"\x7fELF")
mk("good.apk", ["lib/arm64-v8a/libptts_ffi.so", "lib/armeabi-v7a/libptts_ffi.so"])
mk("missing-v7a.apk", ["lib/arm64-v8a/libptts_ffi.so", "lib/armeabi-v7a/libeasyvoice.so"])
mk("leaked.apk", ["lib/arm64-v8a/libptts_ffi.so", "lib/armeabi-v7a/libptts_ffi.so",
                  "lib/x86_64/libptts_ffi.so"])
mk("emulator.apk", ["lib/arm64-v8a/libptts_ffi.so", "lib/armeabi-v7a/libptts_ffi.so",
                    "lib/x86_64/libptts_ffi.so"])
mk("nolibs.apk", ["classes.dex"])
# THE BUNDLE'S OWN SHAPE (2027-01-01): the same two libraries under base/lib/. The build that found this had a green
# bundle and a red check.
mk("good.aab", ["base/lib/arm64-v8a/libptts_ffi.so", "base/lib/armeabi-v7a/libptts_ffi.so"])
open(os.path.join(tmp, "notazip.apk"), "wb").write(b"not a zip")
PY
  rc=0
  ok() { if ! read_artifacts "$1" >/dev/null 2>&1; then echo "  FAIL  $2"; rc=1; fi; }
  bad() { if read_artifacts "$1" >/dev/null 2>&1; then echo "  FAIL  $2"; rc=1; fi; }
  ok "$tmp/good.apk" "an artifact carrying the library for both shipped ABIs was rejected"
  ok "$tmp/good.aab" "a bundle carrying the library under base/lib/ was rejected"
  bad "$tmp/missing-v7a.apk" "an artifact shipping armeabi-v7a without the library was accepted"
  bad "$tmp/leaked.apk" "an artifact carrying the emulator's x86_64 library was accepted as published"
  bad "$tmp/nolibs.apk" "an artifact with no lib/ entries was accepted"
  bad "$tmp/notazip.apk" "an unreadable artifact was accepted"
  mode=emulator
  ok "$tmp/emulator.apk" "an emulator build carrying the x86_64 library was rejected"
  bad "$tmp/good.apk" "an emulator build without the x86_64 library was accepted"
  mode=published
  if [ "$rc" = 0 ]; then
    echo "  ok    the selftest: a good artifact passes, and a missing library, a leaked x86_64 entry, no lib/ at"
    echo "        all, an unreadable file, and an emulator build in either direction are all caught"
  fi
  exit "$rc"
fi

[ "${#args[@]}" -gt 0 ] || { echo "usage: $0 [--emulator] <artifact>... | --selftest" >&2; exit 2; }
read_artifacts "${args[@]}"
