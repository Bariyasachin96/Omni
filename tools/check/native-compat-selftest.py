#!/usr/bin/env python3
"""The three planted defects tools/check/native-compat.sh --selftest must reject.

    native-compat-selftest.py <library.so> <scratch-dir>

Writes api28.so, newer-needed.so and relr.so into the scratch directory:

  1. the API level in .note.android.ident raised to 28 (a library linked for a
     newer Android than minSdk -- it will not load on the oldest phone);
  2. liblog.so renamed to libft2.so in place, same length: a library that IS
     public but only from API 26, which is exactly what an allowlist that ignores
     the API level would wave through;
  3. the first DT_NULL in PT_DYNAMIC turned into DT_ANDROID_RELR (0x6fffe000 in
     bionic's elf.h): a relative relocation table that only API 30+ can read.

Every patch is a byte-level edit of the real library, so the check is proved
against the same bytes it runs on in CI. Exit status 2 means the fixture could
not be made (and the selftest then fails rather than passing vacuously).
"""
import struct
import sys

if len(sys.argv) != 3:
    print(__doc__)
    sys.exit(2)
one, work = sys.argv[1], sys.argv[2]
d = bytearray(open(one, "rb").read())
if d[:4] != b"\x7fELF":
    print("selftest: %s is not an ELF" % one)
    sys.exit(2)

# 1. the API level the NDK linked for, raised to 28.
a = bytearray(d)
i = a.find(b"Android\x00")
while i != -1:
    namesz, descsz, ntype = struct.unpack_from("<III", a, i - 12)
    if namesz == 8 and ntype == 1 and descsz >= 4:
        struct.pack_into("<I", a, i + namesz, 28)
        break
    i = a.find(b"Android\x00", i + 1)
else:
    print("selftest: no .note.android.ident to patch")
    sys.exit(2)
open(work + "/api28.so", "wb").write(a)

# 2. liblog.so -> libft2.so, same length, in place.
if d.find(b"liblog.so\x00") == -1:
    print("selftest: this library does not need liblog.so, so it cannot be renamed")
    sys.exit(2)
b = bytearray(d).replace(b"liblog.so\x00", b"libft2.so\x00", 1)
open(work + "/newer-needed.so", "wb").write(b)

# 3. the first DT_NULL in PT_DYNAMIC becomes DT_ANDROID_RELR.
c = bytearray(d)
is64 = c[4] == 2
if is64:
    phoff, = struct.unpack_from("<Q", c, 0x20)
    phentsize, phnum = struct.unpack_from("<HH", c, 0x36)
else:
    phoff, = struct.unpack_from("<I", c, 0x1C)
    phentsize, phnum = struct.unpack_from("<HH", c, 0x2A)
done = False
for k in range(phnum):
    o = phoff + k * phentsize
    if is64:
        ptype, _f, off, _v, _p, filesz, _m, _a = struct.unpack_from("<IIQQQQQQ", c, o)
        step, fmt = 16, "<qQ"
    else:
        ptype, off, _v, _p, filesz, _m, _f, _a = struct.unpack_from("<IIIIIIII", c, o)
        step, fmt = 8, "<iI"
    if ptype != 2:            # PT_DYNAMIC
        continue
    for q in range(off, off + filesz, step):
        tag, _val = struct.unpack_from(fmt, c, q)
        if tag == 0:
            struct.pack_into(fmt, c, q, 0x6FFFE000, 0)
            done = True
            break
    if done:
        break
if not done:
    print("selftest: no PT_DYNAMIC DT_NULL to rewrite")
    sys.exit(2)
open(work + "/relr.so", "wb").write(c)
