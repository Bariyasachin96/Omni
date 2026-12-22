#!/usr/bin/env bash
# THE NAME OF THE PREBUILT ONNX RUNTIME FOR THIS TREE (2026-12-22).
#
#   bash tools/ci/ort/key.sh
#
#   ort-<version>-ndk<ndk>-cmake<cmake>-api<api>-<12 hex>
#
# WHY A KEY AT ALL. tools/ci/ort/build.sh builds ONNX Runtime from source, and a
# build of it is 50 to 70 minutes for the two ABIs. The result depends on nothing
# but the inputs below, so the same inputs always produce the same libraries, and
# the libraries can be kept in the repository under a name that says which inputs
# made them (tools/ci/ort/prebuilt/<key>/, tools/ci/ort/prebuilt/README.md). A
# run whose inputs match a kept artifact copies it; a run whose inputs do not,
# builds from source and says so loudly.
#
# WHAT IS IN THE KEY, and why nothing else is:
#   * the ONNX Runtime release, the NDK, CMake and minSdk -- the catalog's and the
#     app's own values, read the same way build.sh reads them, because each of
#     them changes what the compiler is asked for;
#   * the hash of build.sh's own PLAN (`build.sh --plan`): the complete build.py
#     command line for both ABIs, every flag, every -D, the pip pin, and the
#     sha256 of ops.config and make_ops_config.py.
#
# THE PLAN RATHER THAN THE FILE is what makes this usable. Hashing build.sh
# itself would mean that fixing a typo in one of its comments throws away a
# 70-minute build; hashing the plan means only a change that can change the
# LIBRARIES does. And because the plan is printed by the same function that
# builds, there is no second copy of the flags to drift: a flag added anywhere in
# that command line lands in the key on the next run, with nothing to remember.
#
# NOT in the key, deliberately: package_aar.py and audit.sh (they package and
# check the libraries, they do not compile them), the mirror directory, and every
# path (the plan prints the SDK, NDK and CMake paths as placeholders, so a
# prebuilt made on a maintainer's machine and one made on a runner have the same
# key).
set -euo pipefail

ROOT=$(cd "$(dirname "$0")/../../.." && pwd)
PLAN=$(bash "$ROOT/tools/ci/ort/build.sh" --plan)

field() { printf '%s\n' "$PLAN" | sed -n "s/^$1=//p" | head -1; }

version=$(field onnxruntime)
ndk=$(field ndk)
cmake=$(field cmake)
api=$(field api)
[ -n "$version" ] && [ -n "$ndk" ] && [ -n "$cmake" ] && [ -n "$api" ] || {
  echo "key: build.sh --plan did not name the version, NDK, CMake and minSdk" >&2
  exit 1
}
hash=$(printf '%s\n' "$PLAN" | sha256sum | cut -c1-12)
echo "ort-$version-ndk$ndk-cmake$cmake-api$api-$hash"
