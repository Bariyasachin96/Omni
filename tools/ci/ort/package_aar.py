#!/usr/bin/env python3
# Make the ONNX Runtime package the app builds with from the OFFICIAL package of a
# release and the native libraries tools/ci/ort/build.sh built from the SAME release:
# every entry of the official AAR as Microsoft published it (its Java API, its
# manifest, its headers), with jni/<abi>/libonnxruntime.so and
# libonnxruntime4j_jni.so replaced by ours for the ABIs we built, and the native
# libraries of the ABIs we did not build (x86, and anything else build.sh does
# not make) left out - x86_64 IS built since 2026-12-29, for the emulator proof
# that runs the app on this runtime, so it is carried like the arm ABIs; the
# release APK still holds only armeabi-v7a and arm64-v8a, because
# app/build.gradle.kts adds x86_64 only under -PevEmulatorAbis/-PevLatencyX86.
# Written into a Maven repository layout under the official
# coordinates, beside the official POM, so Gradle takes it exactly where it would
# take the official one (settings.gradle.kts, -PevOrtRepo).
#
#   python3 -I tools/ci/ort/package_aar.py <version> <official.aar> <official.pom> <jni dir> <repo dir>
#
# <jni dir> holds <abi>/libonnxruntime.so and <abi>/libonnxruntime4j_jni.so.
# BOTH libraries are ours: the official JNI library needs
# OrtSessionOptionsAppendExecutionProvider_Nnapi, which a build without NNAPI does
# not export, and Android's linker resolves every symbol at load, so the official
# JNI library could not load beside our core (read in both files, 2026-12-10).
import os, shutil, sys, zipfile

LIBS = ('libonnxruntime.so', 'libonnxruntime4j_jni.so')


def main(version, official_aar, official_pom, jni_dir, repo):
    abis = sorted(d for d in os.listdir(jni_dir) if os.path.isdir(os.path.join(jni_dir, d)))
    if not abis:
        sys.exit('no ABI directories in ' + jni_dir)
    for abi in abis:
        for lib in LIBS:
            if not os.path.isfile(os.path.join(jni_dir, abi, lib)):
                sys.exit('missing %s/%s' % (abi, lib))
    out_dir = os.path.join(repo, 'com', 'microsoft', 'onnxruntime', 'onnxruntime-android', version)
    os.makedirs(out_dir, exist_ok=True)
    dest = os.path.join(out_dir, 'onnxruntime-android-%s.aar' % version)
    part = dest + '.part'
    replaced = set()
    with zipfile.ZipFile(official_aar) as src, zipfile.ZipFile(part, 'w', zipfile.ZIP_DEFLATED) as out:
        for info in src.infolist():
            parts = info.filename.split('/')
            if parts[0] == 'jni' and len(parts) >= 2 and parts[1]:
                abi = parts[1]
                if abi not in abis:
                    continue                      # an ABI this build does not make
                if len(parts) == 3 and parts[2]:
                    if parts[2] not in LIBS:
                        sys.exit('unexpected native library in the official package: ' + info.filename)
                    out.write(os.path.join(jni_dir, abi, parts[2]), info.filename)
                    replaced.add((abi, parts[2]))
                    continue
            out.writestr(info, src.read(info.filename))
    want = {(abi, lib) for abi in abis for lib in LIBS}
    if replaced != want:
        os.remove(part)
        sys.exit('the official package lacks %s' % sorted(want - replaced))
    os.replace(part, dest)
    shutil.copyfile(official_pom, dest[:-len('.aar')] + '.pom')
    print('wrote', dest, 'with', ', '.join(abis))


if __name__ == '__main__':
    main(*sys.argv[1:6])
