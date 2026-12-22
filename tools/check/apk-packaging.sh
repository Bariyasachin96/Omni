#!/usr/bin/env bash
# WHAT THE APKs AND THE PLAY BUNDLE ACTUALLY CARRY (2026-12-22).
#
# The checks beside this one each answer one question about one file:
# native-exports.sh reads the UNIVERSAL APK's JNI libraries, ort-inside.sh
# reads libonnxruntime.so in every APK, native-pagesize.sh reads the segment
# alignment of the universal and arm64 APKs, release-signature.sh reads the
# certificates. None of them answers the question a broken build asks first:
# is everything that has to be in this file actually in it?
#
# The ways that fails are all silent. A packaging exclude that is one pattern
# too wide, an assets sourceSet pointed at the wrong directory, an ABI split
# that leaves one library behind in one variant, a bundle that keeps only one
# ABI: every one of those produces a file that installs, launches, and then
# never speaks (or dies the first time a 32-bit phone opens a Piper voice).
# Gradle's own guard in app/build.gradle.kts is not enough: it checks that the
# eSpeak file EXISTS ON DISK before assets are merged, not that it survived
# into the APK.
#
# So this reads the finished files and asserts, per artifact:
#   * every ABI it claims carries the four native libraries the app loads
#     (libeasyvoice, libeasyvoicepiper, libonnxruntime, libonnxruntime4j_jni);
#   * the assets the app opens by name are inside it, and the whole-data eSpeak
#     archive of the builds before 2026-12-22 is not;
#   * a compressed library is paired with android:extractNativeLibs="true" and
#     a stored one with "false" -- deflated libraries with extractNativeLibs
#     off are never extracted and never load;
#   * a STORED 64-bit library starts on a 16 KB boundary of the file;
# and ACROSS the artifacts:
#   * each ABI split carries exactly its own ABI, and the same libraries for it
#     as the universal APK and the bundle do -- a split cannot drop anything;
#   * all three APKs and the bundle carry the same asset set.
#
# It needs no NDK and no Android SDK: zipfile and struct are enough, which is
# why it can run anywhere the APKs are (CI, or a release asset on a laptop).
#
#   tools/check/apk-packaging.sh EasyVoice-1.apk EasyVoice-1-arm64-v8a.apk \
#       EasyVoice-1-armeabi-v7a.apk --bundle EasyVoice-1.aab
set -euo pipefail

[ "$#" -gt 0 ] || { echo "usage: $0 <universal.apk> <split.apk>... [--bundle <app.aab>]" >&2; exit 2; }

python3 - "$@" <<'PY'
import os, struct, sys, zipfile

# THE FOUR LIBRARIES THE APP LOADS. Two are ours (CMakeLists.txt: add_library
# easyvoice / easyvoicepiper SHARED); two arrive with ONNX Runtime's aar and run
# the Piper voices. If one of these is missing from an APK, that ABI cannot
# speak, and nothing else in the build notices.
REQUIRED_LIBS = [
    'libeasyvoice.so',
    'libeasyvoicepiper.so',
    'libonnxruntime.so',
    'libonnxruntime4j_jni.so',
]
# THE ASSETS THE APP OPENS BY NAME (PiperEngine.kt: CORE_ASSET, CATALOG_ASSET,
# DATA_VERSION_ASSET; PiperVoices.kt: the preview sample). These are the files
# whose absence turns a Piper voice into silence at run time.
REQUIRED_ASSETS = [
    'assets/piper/espeak-ng-core.zip.xz',
    'assets/piper/espeak-languages.txt.xz',
    'assets/piper/espeak-ng-data.version',
    'assets/piper/test_sentences.tsv',
]
# The whole-data archives of the builds before 2026-12-22 must not come back
# beside the split ones: the APK would carry 4.7 MB it never needs.
FORBIDDEN_ASSETS = [
    'assets/piper/espeak-ng-data.zip.xz',
    'assets/piper/espeak-ng-data.zip',
]
# EV_APK_ASSETS audits an OLDER build against its own asset layout, e.g. the
# whole-data archive of build 1066 and earlier:
#   EV_APK_ASSETS='assets/piper/espeak-ng-data.zip.xz assets/piper/espeak-ng-data.version assets/piper/test_sentences.tsv'
if os.environ.get('EV_APK_ASSETS'):
    REQUIRED_ASSETS = os.environ['EV_APK_ASSETS'].split()
    FORBIDDEN_ASSETS = []
ABIS = ('arm64-v8a', 'armeabi-v7a')
SIXTYFOUR = ('arm64-v8a', 'x86_64')


def elf_aligns(data):
    """Every PT_LOAD p_align of an ELF file, in file order."""
    if data[:4] != b'\x7fELF':
        return None
    if data[4] == 2:
        phoff = struct.unpack_from('<Q', data, 0x20)[0]
        phentsize, phnum = struct.unpack_from('<HH', data, 0x36)
        off_align, fmt = 0x30, '<Q'
    else:
        phoff = struct.unpack_from('<I', data, 0x1c)[0]
        phentsize, phnum = struct.unpack_from('<HH', data, 0x2a)
        off_align, fmt = 0x1c, '<I'
    out = []
    for i in range(phnum):
        off = phoff + i * phentsize
        if struct.unpack_from('<I', data, off)[0] == 1:
            out.append(struct.unpack_from(fmt, data, off + off_align)[0])
    return out


def axml_extract_native_libs(apk):
    """android:extractNativeLibs out of a binary AndroidManifest.xml."""
    d = apk.read('AndroidManifest.xml')
    if struct.unpack_from('<H', d, 0)[0] != 0x0003:
        return None
    # string pool
    strings, pos = None, 8
    while pos < len(d):
        ctype, hsize, csize = struct.unpack_from('<HHI', d, pos)
        if ctype == 0x0001:
            count, _sc, flags, sstart, _st = struct.unpack_from('<IIIII', d, pos + 8)
            utf8 = (flags & (1 << 8)) != 0
            offs = struct.unpack_from('<%dI' % count, d, pos + hsize)
            base, strings = pos + sstart, []
            for o in offs:
                p = base + o
                if utf8:
                    n = d[p]; p += 1
                    if n & 0x80: p += 1
                    n = d[p]; p += 1
                    if n & 0x80:
                        n = ((n & 0x7f) << 8) | d[p]; p += 1
                    strings.append(d[p:p + n].decode('utf-8', 'replace'))
                else:
                    n = struct.unpack_from('<H', d, p)[0]; p += 2
                    if n & 0x8000:
                        n = ((n & 0x7fff) << 16) | struct.unpack_from('<H', d, p)[0]; p += 2
                    strings.append(d[p:p + n * 2].decode('utf-16-le', 'replace'))
            break
        pos += csize
    if strings is None:
        return None
    pos = 8
    while pos < len(d):
        ctype, hsize, csize = struct.unpack_from('<HHI', d, pos)
        if csize == 0:
            break
        if ctype == 0x0102:                      # START_TAG
            name = struct.unpack_from('<I', d, pos + hsize + 4)[0]
            astart, asize, acount = struct.unpack_from('<HHH', d, pos + hsize + 8)
            tag = strings[name] if name < len(strings) else ''
            if tag == 'application':
                for i in range(acount):
                    o = pos + hsize + astart + i * asize
                    _ns, an, _raw, _vs, _r0, dtype, data = struct.unpack_from('<IIIHBBI', d, o)
                    key = strings[an] if an < len(strings) else ''
                    if key == 'extractNativeLibs':
                        return bool(data) if dtype == 0x12 else data
        pos += csize
    return None


def entry_data_offset(apk_path, info):
    with open(apk_path, 'rb') as f:
        f.seek(info.header_offset)
        h = f.read(30)
        fn_len, extra_len = struct.unpack_from('<HH', h, 26)
    return info.header_offset + 30 + fn_len + extra_len


class Artifact:
    def __init__(self, path, kind):
        self.path, self.kind = path, kind
        self.z = zipfile.ZipFile(path)
        self.names = self.z.namelist()
        prefix = 'base/' if kind == 'bundle' else ''
        self.libs = {}      # abi -> {name: ZipInfo}
        for i in self.z.infolist():
            n = i.filename
            if not n.startswith(prefix + 'lib/'):
                continue
            parts = n[len(prefix):].split('/')
            if len(parts) == 3 and parts[2].endswith('.so'):
                self.libs.setdefault(parts[1], {})[parts[2]] = i
        self.assets = {n[len(prefix):] for n in self.names
                       if n.startswith(prefix + 'assets/')}
        self.piper = {x for x in self.assets if x.startswith('assets/piper/')}
        self.extract = None
        if kind == 'apk':
            self.extract = axml_extract_native_libs(self.z)


problems = []
notes = []


def fail(msg):
    problems.append(msg)
    print('  FAIL ' + msg)


def ok(msg):
    print('  ok   ' + msg)


def check_artifact(a):
    label = a.path.split('/')[-1]
    print('== %s' % label)
    if not a.libs:
        fail('%s carries no lib/<abi>/ libraries at all' % label)
        return
    for abi in sorted(a.libs):
        if abi not in ABIS:
            fail('%s carries an unexpected ABI directory lib/%s' % (label, abi))
        have = a.libs[abi]
        missing = [l for l in REQUIRED_LIBS if l not in have]
        if missing:
            fail('%s lib/%s is missing %s' % (label, abi, ', '.join(missing)))
        else:
            ok('%s lib/%s has all %d required libraries' % (label, abi, len(REQUIRED_LIBS)))
        stored = [n for n, i in have.items() if i.compress_type == zipfile.ZIP_STORED]
        if a.kind == 'apk':
            if stored and a.extract is True:
                fail('%s stores %d libraries uncompressed but the manifest still asks '
                     'Android to extract them (extractNativeLibs=true)' % (label, len(stored)))
            if not stored and a.extract is False:
                fail('%s compresses its libraries but the manifest sets '
                     'extractNativeLibs=false: nothing would ever extract them' % label)
            if stored and a.extract is None:
                fail('%s stores libraries uncompressed but has no extractNativeLibs '
                     'attribute (AGP must write one)' % label)
        for name in sorted(stored):
            if abi in SIXTYFOUR:
                off = entry_data_offset(a.path, have[name])
                if off % 16384:
                    fail('%s lib/%s/%s is stored at offset %d, not a 16 KB boundary'
                         % (label, abi, name, off))
    if a.kind == 'apk' and a.extract is not None:
        ok('%s extractNativeLibs=%s' % (label, str(a.extract).lower()))
    # assets
    for want in REQUIRED_ASSETS:
        if want not in a.assets:
            fail('%s is missing %s' % (label, want))
    for bad in FORBIDDEN_ASSETS:
        if bad in a.assets:
            fail('%s carries %s, the whole-data archive nothing reads' % (label, bad))
    got = sorted(x for x in a.assets if x.startswith('assets/piper/'))
    if all(w in a.assets for w in REQUIRED_ASSETS):
        ok('%s carries the %d assets the app opens by name' % (label, len(REQUIRED_ASSETS)))
    extra = [x for x in got if x not in REQUIRED_ASSETS]
    if extra:
        notes.append('%s also carries %s' % (label, ', '.join(extra)))
    print('     assets: %s' % (', '.join(got) if got else 'none'))


def main():
    args = sys.argv[1:]
    apks, bundle = [], None
    i = 0
    while i < len(args):
        if args[i] == '--bundle':
            bundle = args[i + 1]; i += 2
        else:
            apks.append(args[i]); i += 1
    if not apks:
        print('usage: apk-packaging.sh <universal.apk> <split.apk>... [--bundle <aab>]')
        return 2
    arts = [Artifact(p, 'apk') for p in apks]
    if bundle:
        arts.append(Artifact(bundle, 'bundle'))
    for a in arts:
        check_artifact(a)

    # ACROSS THE ARTIFACTS -----------------------------------------------------
    print('== consistency')
    all_abis = set()
    for a in arts:
        all_abis |= set(a.libs)
    # EVERY ARTIFACT THAT IS SUPPOSED TO CARRY AN ABI MUST CARRY IT. The bundle
    # is multi-ABI by construction -- the build turns ABI splits OFF for it, so
    # Play gets one bundle for every phone -- and a universal APK is the same.
    # Both are therefore required to hold every ABI in ABIS. The first version
    # of this check only asked that of artifacts that ALREADY had two ABIs, so a
    # bundle that quietly kept one ABI passed the very step it was named for
    # (found in review, 2026-12-22); the requirement is now explicit, and the
    # APK set must cover every ABI too, so a missing split APK is caught as well.
    apk_abis = set()
    for a in arts:
        if a.kind == 'apk':
            apk_abis |= set(a.libs)
    if apk_abis != set(ABIS):
        fail('the APKs cover %s, not %s' % (sorted(apk_abis) or 'no ABI at all', sorted(ABIS)))
    # THE FIRST APK ON THE COMMAND LINE IS THE UNIVERSAL ONE (that is the order
    # build.yml passes them in), so it must carry every ABI whatever it happens
    # to hold: a universal APK that lost an ABI still looks like a single-ABI
    # artifact, and only naming it as the universal can tell the two apart.
    universal = next((a for a in arts if a.kind == 'apk'), None)
    for a in arts:
        want = set(ABIS) if (a.kind == 'bundle' or a is universal) else set(a.libs)
        for abi in sorted(want - set(a.libs)):
            fail('%s must carry lib/%s and does not%s'
                 % (a.path.split('/')[-1], abi,
                    ' (it is the universal APK)' if a is universal else ''))
    for abi in sorted(all_abis):
        ref = None
        for a in arts:
            if abi not in a.libs:
                continue
            have = set(a.libs[abi])
            if ref is None:
                ref = have
                continue
            if have != ref:
                fail('lib/%s differs in %s: %s'
                     % (abi, a.path.split('/')[-1],
                        ('missing ' + ', '.join(sorted(ref - have))) if ref - have else
                        ('extra ' + ', '.join(sorted(have - ref)))))
        if ref is not None:
            ok('lib/%s is the same set of %d libraries in every artifact'
               % (abi, len(ref)))
    # one ABI per split APK
    for a in arts:
        if a.kind == 'apk' and len(a.libs) == 1 and len(arts) > 2:
            ok('%s is a single-ABI split (%s)' % (a.path.split('/')[-1], list(a.libs)[0]))
    asset_sets = {a.path.split('/')[-1]: a.piper for a in arts}
    ref_name = next(iter(asset_sets))
    for name, s in asset_sets.items():
        if s != asset_sets[ref_name]:
            only_ref = asset_sets[ref_name] - s
            only_me = s - asset_sets[ref_name]
            fail('%s carries a different asset set from %s (missing: %s; extra: %s)'
                 % (name, ref_name, ', '.join(sorted(only_ref)) or '-',
                    ', '.join(sorted(only_me)) or '-'))
    if all(s == asset_sets[ref_name] for s in asset_sets.values()):
        ok('every artifact carries the same %d piper assets' % len(asset_sets[ref_name]))

    for n in notes:
        print('  note ' + n)
    print()
    if problems:
        print('apk-packaging: %d problem(s)' % len(problems))
        return 1
    print('apk-packaging: %d artifact(s) carry every library and asset they need'
          % len(arts))
    return 0


sys.exit(main())
PY
