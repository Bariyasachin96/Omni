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

# The libraries that are part of Android itself, from the NDK's stable API set:
# the C/C++ runtime, the log, the graphics and audio stacks and the Java/native
# bridges. Anything else has to be a library the APK itself ships.
public='libc.so libm.so libdl.so liblog.so libz.so libandroid.so libjnigraphics.so libEGL.so libGLESv2.so libGLESv1_CM.so libOpenSLES.so libOpenMAXAL.so libmediandk.so libcamera2ndk.so libvulkan.so libnativewindow.so libaaudio.so libneuralnetworks.so libstdc++.so libc++_shared.so libc++_static.so libc++abi.so libharfbuzz_ng.so libft2.so libpng.so'

# The APK's own libraries, by file name: one may need another (the ONNX Runtime
# JNI library needs libonnxruntime.so, both shipped beside it).
shipped=$(for so in $list; do basename "$so"; done | tr '\n' ' ')

fail=0
count=0
for so in $list; do
  count=$((count + 1))
  if out=$(python3 - "$so" "$minsdk" "$public" "$shipped" <<'PY'
import struct, sys

path, minsdk = sys.argv[1], int(sys.argv[2])
public = sys.argv[3].split() + sys.argv[4].split()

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
    if n not in public:
        problems.append("DT_NEEDED %s is neither an NDK public library nor a library in this APK" % n)
if any(t in tags for t in (0x24, 0x6fffff00, 0x6fffff01)):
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
