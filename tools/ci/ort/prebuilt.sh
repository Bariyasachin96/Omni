#!/usr/bin/env bash
# THE ONNX RUNTIME BUILD, KEPT AND REUSED (2026-12-22).
#
#   bash tools/ci/ort/prebuilt.sh key                  the key for this tree
#   bash tools/ci/ort/prebuilt.sh status               is there one, and is it good
#   bash tools/ci/ort/prebuilt.sh verify [<dir>]       check every file against its sha256
#   bash tools/ci/ort/prebuilt.sh record <jni> <audit> file a build under its key (build.sh)
#   bash tools/ci/ort/prebuilt.sh regenerate [<repo>]  build from source, verify, print the commit
#   bash tools/ci/ort/prebuilt.sh commit-seed          CI: commit what this run built
#
# WHY. tools/ci/ort/build.sh compiles ONNX Runtime from source, which is 50 to 70
# minutes for arm64-v8a and armeabi-v7a. The libraries it produces depend only on
# the inputs tools/ci/ort/key.sh names, and those inputs change a few times a
# year, so the same hour was being paid again and again -- and the Actions cache
# that was meant to avoid it is scoped to a branch, so every new branch paid it
# too. The libraries now live in this repository under their key, and build.sh
# uses them when the key matches. Committing them is possible because the
# repository is public and a build product of its own build script is not a
# secret; it is also not a publication -- no release, no tag, no package.
#
# WHAT AN ARTIFACT IS (tools/ci/ort/prebuilt/<key>/):
#   META                the key, the ONNX Runtime release, NDK, CMake, minSdk, when
#                       and by which run it was made
#   PLAN                the exact build.py command line it was made with
#                       (`build.sh --plan`, byte for byte)
#   armeabi-v7a/        libonnxruntime.so, libonnxruntime4j_jni.so -- the two
#   arm64-v8a/          libraries build.sh copies out of ONNX Runtime's build,
#   x86_64/             one directory per ABI it built (x86_64 is the emulator's)
#   audit/<abi>.sources the source files that ABI's build compiled, as the audit
#                       read them out of its ninja file: the evidence that this is
#                       the phone-only build, re-checked on every run that reuses it
#   audit/<abi>.flags   the flags it was compiled and linked with, the same way
#   audit/<abi>.log     the whole audit output from the build that made it
#   MANIFEST.sha256     sha256 of every file above, which is what build.sh verifies
#                       before it uses any of them
#
# THE RULE THAT KEEPS IT HONEST: an artifact is written by the build that made it
# (build.sh calls `record`), never by hand, and build.sh refuses one whose files
# do not match MANIFEST.sha256 or whose PLAN is not the plan for the current key.
# A stale or edited artifact therefore cannot be used: it is rebuilt instead.
set -euo pipefail

ROOT=$(cd "$(dirname "$0")/../../.." && pwd)
PREBUILT=$ROOT/tools/ci/ort/prebuilt
MANIFEST=MANIFEST.sha256

key() { bash "$ROOT/tools/ci/ort/key.sh"; }
plan() { bash "$ROOT/tools/ci/ort/build.sh" --plan; }
dir_for() { printf '%s/%s\n' "$PREBUILT" "$(key)"; }

# Every file in <dir>, sorted, relative, one per line -- MANIFEST.sha256 itself
# is the only file it does not list, because it cannot contain its own hash.
files_in() { ( cd "$1" && find . -type f ! -name "$MANIFEST" -printf '%P\n' | LC_ALL=C sort ); }

manifest_write() {  # manifest_write <dir>
  local d=$1 f
  ( cd "$d" && files_in "$d" | while read -r f; do
      printf '%s  %s\n' "$(sha256sum "$f" | cut -d' ' -f1)" "$f"
    done > "$MANIFEST" )
}

verify() {  # verify [<dir>]
  local d=${1:-$(dir_for)} k name work
  k=$(key)
  name=$(basename "$d")
  if [ ! -d "$d" ]; then
    echo "prebuilt: there is no $d" >&2
    return 1
  fi
  if [ "$name" != "$k" ]; then
    echo "prebuilt: $name is not this tree's key ($k)" >&2
    return 1
  fi
  if ! grep -qx "key=$k" "$d/META" 2>/dev/null; then
    echo "prebuilt: $d/META does not name $k" >&2
    return 1
  fi
  if ! plan | diff -q - "$d/PLAN" >/dev/null 2>&1; then
    echo "prebuilt: $d/PLAN is not the plan for this tree -- these libraries were built with other flags" >&2
    return 1
  fi
  work=$(mktemp -d)
  files_in "$d" > "$work/have"
  awk '{print $2}' "$d/$MANIFEST" | LC_ALL=C sort > "$work/listed" 2>/dev/null || : > "$work/listed"
  if ! diff -u "$work/listed" "$work/have" > "$work/diff"; then
    echo "prebuilt: $MANIFEST does not list every file exactly once:" >&2
    sed 's/^/    /' "$work/diff" >&2
    rm -rf "$work"
    return 1
  fi
  if ! ( cd "$d" && sha256sum -c --strict "$MANIFEST" ) > "$work/check" 2>&1; then
    echo "prebuilt: a file does not match its sha256:" >&2
    grep -v ': OK$' "$work/check" | sed 's/^/    /' >&2
    rm -rf "$work"
    return 1
  fi
  sed 's/^/    /' "$work/check"
  echo "prebuilt: $name verified -- $(wc -l < "$work/have") files, $(du -sb "$d" | cut -f1) bytes, every sha256 as recorded"
  rm -rf "$work"
}

status() {
  local d k
  k=$(key)
  d=$PREBUILT/$k
  echo "key   $k"
  if [ -d "$d" ]; then
    echo "dir   ${d#"$ROOT"/}"
    if verify "$d"; then :; else echo "state UNUSABLE -- build.sh will build from source"; fi
  else
    echo "dir   ${d#"$ROOT"/} (none)"
    echo "state none -- build.sh will build from source and write it"
  fi
}

# A GATING RUN ASKS BEFORE THE CLOCK STARTS (2026-12-29). build.sh builds from source when the key has no prebuilt,
# which is right on a maintainer's machine and wrong in a job that has 45 minutes: the source build is 50 to 70, so
# the run is killed mid-compile, the compile it exists to run never happens, and GitHub records the death as
# "cancelled" -- which reads as a concurrency collision and is not one. This subcommand is that question asked before
# anything expensive starts, and it answers by FAILING: no verified prebuilt for this key, here is the key, here is
# the command that makes one. It is not a skip and it does not warn and carry on, because a gate that cannot run must
# be red rather than absent - the same rule "a skip is not a pass" was written for.
require() {
  local k d
  k=$(key)
  d=$PREBUILT/$k
  if [ -d "$d" ] && verify "$d" >/dev/null 2>&1; then
    echo "prebuilt: ${d#"$ROOT"/} is present and every file matches its sha256"
    return 0
  fi
  {
    echo "prebuilt: FAILED -- there is no verified prebuilt ONNX Runtime for this key."
    echo "prebuilt: key $k"
    if [ -d "$d" ]; then
      echo "prebuilt: ${d#"$ROOT"/} exists but does not verify, so build.sh would rebuild it from source"
    else
      echo "prebuilt: ${d#"$ROOT"/} does not exist, so build.sh would build it from source"
    fi
    echo "prebuilt: that build is 50 to 70 minutes and this job's budget is 45, so it would be killed before the"
    echo "prebuilt: compile it exists to run. A gate that did not run is not a gate that passed."
    echo "prebuilt: make one and commit it:"
    echo "prebuilt:     bash tools/ci/ort/prebuilt.sh regenerate"
    echo "prebuilt: or commit tools/ci/ort/prebuilt/SEED and let the seed step in build.yml make and commit it."
  } >&2
  return 1
}

# THE ABIs A RECORDED ARTIFACT HOLDS, AND build.sh HAS THE SAME LIST (2026-12-29). A record that dropped
# one of them would make the next run's prebuilt path copy fewer libraries than the plan says it holds, so
# the lists have to agree; they cannot be shared because this file must stay runnable on its own, and the
# key already covers what the build compiled. A missing library below stops the record instead of writing
# an artifact with a hole in it.
ABIS=${EV_ORT_ABIS:-armeabi-v7a arm64-v8a x86_64}

record() {  # record <jni dir> <audit dir>
  local jni=${1:?usage: prebuilt.sh record <jni dir> <audit dir>}
  local audit=${2:?usage: prebuilt.sh record <jni dir> <audit dir>}
  local d k abi f
  k=$(key)
  d=$PREBUILT/$k
  for abi in $ABIS; do
    for f in libonnxruntime.so libonnxruntime4j_jni.so; do
      [ -f "$jni/$abi/$f" ] || { echo "record: $jni/$abi/$f is missing -- not writing an artifact" >&2; return 1; }
    done
    for f in sources flags log; do
      [ -f "$audit/$abi.$f" ] || { echo "record: $audit/$abi.$f is missing -- not writing an artifact" >&2; return 1; }
    done
  done
  rm -rf "$d"
  mkdir -p "$d/audit"
  for abi in $ABIS; do
    mkdir -p "$d/$abi"
    cp "$jni/$abi/libonnxruntime.so" "$jni/$abi/libonnxruntime4j_jni.so" "$d/$abi/"
    cp "$audit/$abi.sources" "$audit/$abi.flags" "$audit/$abi.log" "$d/audit/"
  done
  plan > "$d/PLAN"
  {
    echo "key=$k"
    echo "built=$(date -u +%Y-%m-%dT%H:%M:%SZ)"
    if [ -n "${GITHUB_RUN_ID:-}" ] && [ -n "${GITHUB_REPOSITORY:-}" ]; then
      echo "run=https://github.com/$GITHUB_REPOSITORY/actions/runs/$GITHUB_RUN_ID"
    else
      echo "run=local"
    fi
    grep -E '^(onnxruntime|ndk|cmake|api)=' "$d/PLAN"
  } > "$d/META"
  manifest_write "$d"
  verify "$d"
  echo "prebuilt: wrote ${d#"$ROOT"/}"
  echo "prebuilt: commit it:"
  echo "    git add tools/ci/ort/prebuilt && git commit -m 'the prebuilt ONNX Runtime for $k'"
}

regenerate() {  # regenerate [<maven repo dir>]
  local repo=${1:-${TMPDIR:-/tmp}/ort-prebuilt-regenerate/ort-repo}
  local d k
  k=$(key)
  d=$PREBUILT/$k
  echo "== regenerating the prebuilt ONNX Runtime for $k"
  echo "   (this is the 50-70 minute build, on purpose: the inputs changed, or someone asked for it)"
  EV_ORT_PREBUILT=off EV_ORT_WRITE_PREBUILT=on bash "$ROOT/tools/ci/ort/build.sh" "$repo"
  verify "$d"
  echo
  echo "== done: ${d#"$ROOT"/} is verified. Commit it, and every build with these inputs reuses it:"
  echo "    git add tools/ci/ort/prebuilt && git commit -m 'the prebuilt ONNX Runtime for $k'"
}

commit_seed() {
  local d k
  k=$(key)
  d=$PREBUILT/$k
  if [ ! -f "$PREBUILT/SEED" ]; then
    # Every build runs this step (the workflow cannot ask it whether SEED is
    # there without a guess), and almost every build has nothing to seed.
    echo "commit-seed: no ${PREBUILT#"$ROOT"/}/SEED -- this run was not asked to seed anything"
    return 0
  fi
  : "${GITHUB_REF_NAME:?commit-seed runs in CI, where the branch is known}"
  verify "$d"
  rm -f "$PREBUILT/SEED"
  git -C "$ROOT" add -A tools/ci/ort/prebuilt
  git -C "$ROOT" -c user.name='github-actions[bot]' \
    -c user.email='41898282+github-actions[bot]@users.noreply.github.com' \
    commit -q -m "the prebuilt ONNX Runtime for $k, made and verified by run ${GITHUB_RUN_ID:-unknown}" \
    -m "tools/ci/ort/prebuilt/$k holds the two libraries build.sh makes for each ABI, the audit's
own evidence beside them, and the sha256 of every file. Committed by the run that built it
(tools/ci/ort/prebuilt/README.md), so every later run with these inputs reuses it instead of
compiling for an hour. Nothing was released, tagged or published."
  echo "prebuilt: committed $(git -C "$ROOT" rev-parse --short HEAD)"
  git -C "$ROOT" push origin "HEAD:$GITHUB_REF_NAME"
  echo "prebuilt: pushed to $GITHUB_REF_NAME"
}

case "${1:-}" in
  key)         key ;;
  dir)         dir_for ;;
  status)      status ;;
  require)     require ;;
  verify)      shift; verify "${1:-}" ;;
  record)      shift; record "$@" ;;
  regenerate)  shift; regenerate "${1:-}" ;;
  commit-seed) commit_seed ;;
  *)
    sed -n '2,12p' "$0" | sed 's/^# \{0,1\}//' >&2
    exit 2
    ;;
esac
