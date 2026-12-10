#!/usr/bin/env python3
# ONLY for building ONNX Runtime where GitHub's archive downloads are refused (a
# Claude Code session: codeload.github.com answers 403 there, while git reads of
# public repositories are served). CI does not use this: its runners download the
# archives as ONNX Runtime's CMake asks.
#
#   python3 -I tools/ci/ort/mirror_deps.py <onnxruntime source> <mirror dir>
#   ORT_DEPS_MIRROR=<mirror dir> bash tools/ci/ort/build.sh <repo dir>
#
# ONNX Runtime's own mirror option (build.py --cmake_deps_mirror_dir) looks for each
# dependency at <mirror>/<its URL without https://>; when that path exists, CMake's
# download step takes it instead (a local DIRECTORY is copied as the source). For
# every GitHub /archive/ URL in the source's cmake/deps.txt this clones the same
# ref -- the tag or commit the URL names -- into that path. Release assets
# (github.com/.../releases/download/...) are not archives and download as usual.
import os, re, subprocess, sys

# The dependencies ONNX Runtime's Android CPU build fetches as GitHub archives (its
# configure step's "Fetch ..." lines, 1.32.0, 2026-12-10). A dependency a later
# release adds shows up as that step's 403; name it here.
NEEDED = {'abseil_cpp', 'date', 'eigen', 'flatbuffers', 'json', 'microsoft_gsl', 'mp11', 'onnx',
          'pytorch_cpuinfo', 're2', 'safeint', 'kleidiai', 'cpp_client_telemetry'}
ARCHIVE = re.compile(r'https://github\.com/([^/]+)/([^/]+)/archive/(?:refs/tags/)?(.+?)(?:/[^/]+)?\.(?:zip|tar\.gz)$')


def main(ort_root, mirror):
    for line in open(os.path.join(ort_root, 'cmake', 'deps.txt'), encoding='utf-8'):
        if line.startswith('#') or ';' not in line:
            continue
        name, url = line.strip().split(';')[:2]
        m = ARCHIVE.match(url)
        if name not in NEEDED or not m:
            continue
        owner, repo, ref = m.groups()
        dest = os.path.join(mirror, url[len('https://'):])
        if os.path.isdir(os.path.join(dest, '.git')):
            continue
        os.makedirs(dest, exist_ok=True)

        def git(*args):
            subprocess.run(('git',) + args, cwd=dest, check=True)

        git('init', '-q')
        git('remote', 'add', 'origin', 'https://github.com/%s/%s' % (owner, repo))
        is_commit = re.fullmatch(r'[0-9a-f]{40}', ref) is not None
        git('fetch', '-q', '--depth', '1', 'origin', ref if is_commit else 'refs/tags/' + ref)
        git('checkout', '-q', 'FETCH_HEAD')
        print('mirrored', name, owner + '/' + repo, ref)


if __name__ == '__main__':
    main(sys.argv[1], sys.argv[2])
