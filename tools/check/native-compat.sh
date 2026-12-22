#!/usr/bin/env bash
# THE OLDEST ANDROID THE APP INSTALLS ON IS THE ONE ITS NATIVE LIBRARIES MUST LOAD ON.
#
# minSdk is 24 (Android 7.0), and that number is not a preference: ONNX Runtime
# 1.32.0's own aar declares minSdkVersion 24, firebase-messaging 26.0.3 declares
# 24, and androidx.core 1.20.0, compose ui 1.13.1 and datastore-preferences 1.3.0
# all declare 24 (read out of each artifact's own AndroidManifest.xml, 2026-12-22).
# The manifest merger refuses to go below the highest of them, so 24 is the floor
# and 24 is what the app declares. Everything above 24 in the JAVA half is already
# checked twice -- lint's NewApi, and tools/check/minsdk-api.sh, which compiles the
# app against android-24's own android.jar.
#
# THE NATIVE HALF HAD NOTHING, and that is the gap this closes. A .so linked for a
# newer API level does not fail the build, does not fail lint, and does not fail
# any emulator test -- the APK ships armeabi-v7a and arm64-v8a only and every
# emulator job in build.yml runs x86_64, so the native libraries are not even
# loaded there. It fails on the owner's oldest supported phone, at
# System.loadLibrary, with UnsatisfiedLinkError and no voice at all. The same is
# true of a 4 KB page-size mistake: native-pagesize.sh checks the 16 KB side for
# 64-bit ABIs, and nothing checked that the SAME file still loads on the 4 KB
# pages an Android 7 phone has.
#
# What this reads, for every lib/*/*.so in an APK (or every .so given directly):
#
#   1. .note.android.ident NT_VERSION -- the API level the NDK LINKED the library
#      against (-DANDROID_PLATFORM, which AGP sets from minSdk). A value above
#      minSdk means the library will not load there. A value below it is fine:
#      a library built for an older API runs on a newer one.
#   2. every PT_LOAD's p_align is a power of two of at least 4096, and each
#      segment's file offset is congruent with its virtual address modulo 4096.
#      That congruence is what lets ONE file load both on a 4 KB-page Android 7
#      phone and on a 16 KB-page Android 16 one.
#   3. no DT_RELR and no DT_ANDROID_RELR: relative relocation tables are API 30+.
#      DT_ANDROID_REL (packed relocations, APS2) is API 23+ and IS expected here.
#   4. no DT_TEXTREL.
#   5. every DT_NEEDED is either another library in the same APK or one of the
#      NDK's public system libraries. A NEEDED on a platform-private library
#      (libutils, libbinder, libcutils, libbase) resolves on the build machine's
#      idea of Android and not on a phone.
#
#   tools/check/native-compat.sh EasyVoice-1066-armeabi-v7a.apk
#   tools/check/native-compat.sh app/build/outputs/apk/debug/app-debug.apk
#
# Exit status is 0 only when every library passes. It needs python3 and nothing
# from the NDK, so it runs against a release asset as well as inside CI.
set -euo pipefail

# A CHECK THAT CANNOT FAIL IS NOT A CHECK, so the check proves itself on every
# run: one library is patched three ways in a scratch copy and the check must
# reject each of them, and pass the untouched one.
#
#   tools/check/native-compat.sh --selftest EasyVoice-1066-arm64-v8a.apk
#
# The three defects are the ones this file exists for, and each is invisible to
# the build: an API level above minSdk, a NEEDED on a library that is public but
# newer than minSdk (libft2, API 26), and a relative relocation table
# (DT_ANDROID_RELR) that only API 30+ can read.
if [ "${1:-}" = "--selftest" ]; then
  src="${2:-}"
  [ -n "$src" ] && [ -e "$src" ] || { echo "usage: $0 --selftest <apk-or-.so>"; exit 2; }
  work=$(mktemp -d)
  trap 'rm -rf "$work"' EXIT
  if [ "${src##*.}" = "apk" ]; then
    unzip -o -q "$src" 'lib/*' -d "$work/x" || true
    # A library that needs liblog.so, because one of the three planted defects
    # renames that NEEDED to libft2.so (same length, public, API 26). Every one of
    # this app's own libraries needs it; the androidx one does not.
    one=""
    for f in $(find "$work/x" -name '*.so' | sort); do
      if grep -qa 'liblog\.so' "$f"; then one=$f; break; fi
    done
    [ -n "$one" ] || { echo "selftest: no library in $src needs liblog.so"; exit 2; }
  else
    one=$src
  fi
  [ -n "$one" ] || { echo "selftest: no .so found in $src"; exit 2; }

  python3 "$(dirname "$0")/native-compat-selftest.py" "$one" "$work" || exit 2

  bad=0
  if bash "$0" "$one" > "$work/good.txt" 2>&1; then
    echo "  ok    the untouched library passes"
  else
    echo "  FAIL  the untouched library does not pass"; sed -n '2,$p' "$work/good.txt"; bad=1
  fi
  for case in "api28.so:linked for API 28" "newer-needed.so:libft2.so is API 26" "relr.so:DT_RELR/DT_ANDROID_RELR present"; do
    f=${case%%:*}; want=${case#*:}
    if bash "$0" "$work/$f" > "$work/$f.txt" 2>&1; then
      echo "  FAIL  $f was accepted; the check is not catching it"; bad=1
    elif grep -qF "$want" "$work/$f.txt"; then
      echo "  ok    $f is rejected, and says why: $want"
    else
      echo "  FAIL  $f was rejected but not for the expected reason"; sed -n '2,$p' "$work/$f.txt"; bad=1
    fi
  done
  echo
  if [ "$bad" = 0 ]; then
    echo "native-compat --selftest: the check rejects all three planted defects and passes the real library"
  else
    echo "native-compat --selftest: FAILED"
  fi
  exit "$bad"
fi


target="${1:-}"
[ -n "$target" ] && [ -e "$target" ] || { echo "usage: $0 <apk-or-directory-or-.so>"; exit 2; }

root=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)
minsdk=$(grep -oE '^[[:space:]]*minSdk[[:space:]]*=[[:space:]]*[0-9]+' "$root/app/build.gradle.kts" | grep -oE '[0-9]+$')
[ -n "$minsdk" ] || { echo "could not read minSdk from app/build.gradle.kts"; exit 2; }
echo "minSdk (app/build.gradle.kts): $minsdk"

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT

case "$target" in
  *.apk) unzip -o -q "$target" 'lib/*' -d "$work" || true
         list=$(find "$work/lib" -name '*.so' 2>/dev/null | sort) ;;
  *.so)  list=$target ;;
  *)     list=$(find "$target" -name '*.so' 2>/dev/null | sort) ;;
esac
[ -n "$list" ] || { echo "no .so files found in $target"; exit 2; }

# THE LIBRARIES THAT EXIST ON THE OLDEST PHONE, and only those. A NEEDED that
# resolves on the build machine and not at API 24 is the same defect as a library
# linked for a newer API: it loads here and not there. So the list is the NDK's
# stable set AS IT WAS AT API 24 -- libmediandk is API 21, libcamera2ndk and
# libvulkan are 24, the rest are older -- and nothing that arrived later.
#
# libc++_shared is NOT here on purpose: it is not a platform library, it ships
# with an app that uses it. This app links the C++ runtime statically
# (-DANDROID_STL=c++_static), so a NEEDED on it would mean a library in the APK
# is missing.
public24='libc.so libm.so libdl.so liblog.so libz.so libandroid.so libjnigraphics.so libEGL.so libGLESv1_CM.so libGLESv2.so libOpenSLES.so libOpenMAXAL.so libmediandk.so libcamera2ndk.so libvulkan.so libRS.so'

# PUBLIC, BUT NEWER THAN minSdk: named with the API that introduced them, so the
# failure says why rather than calling a real platform library private.
# (libaaudio/libnativewindow/libharfbuzz_ng/libft2 are API 26, libneuralnetworks
# 27 -- read off the NDK's own stable-API table.)
newer='libaaudio.so:26 libnativewindow.so:26 libharfbuzz_ng.so:26 libft2.so:26 libneuralnetworks.so:27'

# The APK's own libraries, by file name: one may need another (the ONNX Runtime
# JNI library needs libonnxruntime.so, both shipped beside it).
shipped=$(for so in $list; do basename "$so"; done | tr '\n' ' ')

fail=0
count=0
for so in $list; do
  count=$((count + 1))
  if out=$(python3 - "$so" "$minsdk" "$public24" "$shipped" "$newer" <<'PY'
import struct, sys

path, minsdk = sys.argv[1], int(sys.argv[2])
public = sys.argv[3].split() + sys.argv[4].split()
later = dict((n, int(a)) for n, a in (x.split(':') for x in sys.argv[5].split()))

d = open(path, 'rb').read()
if d[:4] != b'\x7fELF':
    print("NOT AN ELF"); sys.exit(1)
is64 = d[4] == 2
if is64:
    phoff, = struct.unpack_from('<Q', d, 0x20)
    shoff, = struct.unpack_from('<Q', d, 0x28)
    phentsize, phnum = struct.unpack_from('<HH', d, 0x36)
    shentsize, shnum = struct.unpack_from('<HH', d, 0x3a)
else:
    phoff, = struct.unpack_from('<I', d, 0x1c)
    shoff, = struct.unpack_from('<I', d, 0x20)
    phentsize, phnum = struct.unpack_from('<HH', d, 0x2a)
    shentsize, shnum = struct.unpack_from('<HH', d, 0x2e)

def phdr(i):
    o = phoff + i * phentsize
    if is64:
        return struct.unpack_from('<IIQQQQQQ', d, o)      # type flags off vaddr paddr filesz memsz align
    return struct.unpack_from('<IIIIIIII', d, o)          # type off vaddr paddr filesz memsz flags align

problems = []

# 1. the API level the NDK linked this against.
api = None
for i in range(shnum):
    o = shoff + i * shentsize
    if is64:
        _name, stype, _flags, _addr, off, size = struct.unpack_from('<IIQQQQ', d, o)
    else:
        _name, stype, _flags, _addr, off, size = struct.unpack_from('<IIIIII', d, o)
    if stype != 7:            # SHT_NOTE
        continue
    blob = d[off:off + size]
    p = 0
    while p + 12 <= len(blob):
        namesz, descsz, ntype = struct.unpack_from('<III', blob, p)
        p += 12
        name = blob[p:p + namesz].rstrip(b'\0'); p += namesz; p = (p + 3) & ~3
        desc = blob[p:p + descsz]; p += descsz; p = (p + 3) & ~3
        if name == b'Android' and ntype == 1 and descsz >= 4:
            api, = struct.unpack_from('<I', desc, 0)
if api is None:
    problems.append("no .note.android.ident: the API level it was linked for is unknown")
elif api > minsdk:
    problems.append("linked for API %d, above minSdk %d: it will not load on Android %d"
                    % (api, minsdk, minsdk))

# 2. page size: one file has to load on 4 KB and on 16 KB pages.
segments = []
for i in range(phnum):
    if is64:
        ptype, _flags, off, vaddr, _paddr, filesz, _memsz, align = phdr(i)
    else:
        ptype, off, vaddr, _paddr, filesz, _memsz, _flags, align = phdr(i)
    if ptype != 1:            # PT_LOAD
        continue
    segments.append((off, vaddr, filesz))
    if align < 4096 or (align & (align - 1)) != 0:
        problems.append("PT_LOAD p_align 0x%x is not a power of two of at least 0x1000" % align)
    if (off % 4096) != (vaddr % 4096):
        problems.append("PT_LOAD offset 0x%x and vaddr 0x%x differ modulo 0x1000: "
                        "not loadable on a 4 KB-page device" % (off, vaddr))

# 3, 4, 5. the dynamic section.
needed, tags = [], {}
for i in range(phnum):
    if is64:
        ptype, _flags, off, _vaddr, _paddr, filesz, _memsz, _align = phdr(i)
    else:
        ptype, off, _vaddr, _paddr, filesz, _memsz, _flags, _align = phdr(i)
    if ptype != 2:            # PT_DYNAMIC
        continue
    step = 16 if is64 else 8
    fmt = '<qQ' if is64 else '<iI'
    for p in range(off, off + filesz, step):
        tag, val = struct.unpack_from(fmt, d, p)
        if tag == 0:
            break
        tags.setdefault(tag, val)
        if tag == 1:          # DT_NEEDED
            needed.append(val)

def string_at(offset):
    return d[offset:d.index(b'\0', offset)].decode('latin1')

strtab = tags.get(5)          # DT_STRTAB, a virtual address
if needed and strtab is not None:
    for off, vaddr, filesz in segments:
        if vaddr <= strtab < vaddr + filesz:
            base = off + (strtab - vaddr)
            needed = [string_at(base + n) for n in needed]
            break

for n in needed:
    if n in public:
        continue
    if n in later:
        problems.append("DT_NEEDED %s is API %d, above minSdk %d: it does not exist on Android %d"
                        % (n, later[n], minsdk, minsdk))
    else:
        problems.append("DT_NEEDED %s is neither an API-%d public library nor a library in this APK"
                        % (n, minsdk))
# DT_RELR is 36 in the generic ELF headers and 0x6fffe000 in bionic's elf.h
# (DT_ANDROID_RELR, with DT_ANDROID_RELRSZ 0x6fffe001 and DT_ANDROID_RELRENT
# 0x6fffe003). Relative relocation tables are API 30+; the earlier draft of this
# check looked for 0x6fffff00, which is nothing, and would have passed exactly the
# thing it was written to catch.
if any(t in tags for t in (36, 0x6fffe000, 0x6fffe001, 0x6fffe003)):
    problems.append("DT_RELR/DT_ANDROID_RELR present: relative relocation tables are API 30+")
if 22 in tags:                # DT_TEXTREL
    problems.append("DT_TEXTREL present: the loader refuses a text relocation on a modern Android")

print("api=%s needed=%s" % (api if api is not None else '?', ','.join(needed) if needed else '-'))
for p in problems:
    print("  " + p)
sys.exit(1 if problems else 0)
PY
  ); then
    :
  else
    fail=$((fail + 1))
  fi
  printf '  %-44s %s\n' "$(basename "$so")" "$(echo "$out" | head -1)"
  if [ "$(echo "$out" | wc -l)" -gt 1 ]; then
    echo "$out" | tail -n +2
  fi
done

echo
if [ "$fail" = 0 ]; then
  echo "native-compat: all $count libraries load on API $minsdk, on 4 KB and on 16 KB pages"
else
  echo "native-compat: $fail of $count libraries FAILED (see above)"
fi
exit $fail
