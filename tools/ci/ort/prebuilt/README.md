# THE ONNX RUNTIME BUILD, KEPT INSTEAD OF REPEATED (2026-12-22)

`tools/ci/ort/build.sh` compiles ONNX Runtime 1.32.0 from source for
`arm64-v8a` and `armeabi-v7a` with ONNX Runtime's own build script, its own
operator reduction and this repository's flags. That build is **50 to 70
minutes**. It produces nothing that changes between two runs with the same
inputs, and until this directory existed every run whose cache key changed paid
those minutes again — and an Actions cache is scoped to a branch, so every new
branch paid them too.

The result now lives here, under a key, and `build.sh` uses it.

## What is in here

```
prebuilt/<key>/
  META                  the key, the ONNX Runtime release, NDK, CMake, minSdk,
                        when it was made and by which run
  PLAN                  the exact build.py command line it was made with
                        (`bash tools/ci/ort/build.sh --plan`, byte for byte)
  armeabi-v7a/          libonnxruntime.so and libonnxruntime4j_jni.so,
  arm64-v8a/            copied out of ONNX Runtime's own build directory
  audit/<abi>.sources   every source file that ABI's build compiled, as
                        tools/ci/ort/audit.sh read them out of its ninja file
  audit/<abi>.flags     the flags it was compiled and linked with, with counts
  audit/<abi>.log       the whole audit output from the build that made it
  MANIFEST.sha256       sha256 of every file above
```

`<key>` is `ort-<version>-ndk<ndk>-cmake<cmake>-api<api>-<12 hex>`
(`tools/ci/ort/key.sh`). The 12 hex characters are a hash of `PLAN`, which is
the whole `build.py` command line for both ABIs plus the pip pin and the sha256
of `ops.config` and `make_ops_config.py`. The key therefore changes exactly when
the libraries would change, and not when a comment in `build.sh` does.

## What `build.sh` does with it

1. Computes the key. If `prebuilt/<key>/` exists and `prebuilt.sh verify` passes
   — the directory name is the key, `META` names the key, `PLAN` is this tree's
   plan, `MANIFEST.sha256` lists every file exactly once and every sha256
   matches — it copies the two libraries per ABI out, runs
   `tools/ci/ort/audit.sh --prebuilt` on them, wraps them in the official
   package (`package_aar.py`, unchanged) and prints
   `USING THE PREBUILT IN THE REPOSITORY -- NOTHING IS BEING COMPILED` with its
   own seconds. About a minute, most of it the official AAR download.
2. Otherwise it builds from source exactly as before, prints
   `NO PREBUILT FOR THIS KEY ... BUILDING FROM SOURCE`, and writes what it built
   into `prebuilt/<key>/` with its own evidence and manifest.
3. `EV_ORT_PREBUILT=off` skips step 1 for a deliberate rebuild;
   `EV_ORT_WRITE_PREBUILT=off` stops step 2 from writing.

Every check still runs on the prebuilt path. The audit re-reads the recorded
source list and flags and re-runs every forbidden-source, area, provider and flag
check, then judges the stored libraries themselves: size, sections, stripping,
packed relocations (`SHT_ANDROID_REL/RELA`, `DT_ANDROID_REL/RELA`) and the NNAPI
export. The APK checks in `.github/workflows/build.yml` (`ort-inside.sh`,
`native-exports.sh`, `native-pagesize.sh`) never knew the difference: the APKs
carry the same bytes either way, which is the point.

## When the ONNX Runtime inputs change

A change to `ops.config`, `make_ops_config.py`, the build flags, the ONNX Runtime
release, the NDK, CMake or minSdk changes the key, so the old artifact is simply
not found and the next build is a source build again — correct, but slow, and it
leaves the repository without an artifact for the new key. To fix that
deliberately:

```bash
bash tools/ci/ort/prebuilt.sh status        # the key, and whether one exists
bash tools/ci/ort/prebuilt.sh regenerate    # the 50-70 minute build, verified
git add tools/ci/ort/prebuilt && git commit # what regenerate prints for you
```

`regenerate` builds with `EV_ORT_PREBUILT=off`, writes `prebuilt/<new key>/`,
verifies it and prints the commit command. Nothing else is needed: the next build
finds it.

In CI, the same thing without a local SDK:

```bash
touch tools/ci/ort/prebuilt/SEED && git add -A && git commit -m 'seed the prebuilt ONNX Runtime'
# dispatch the build on that branch
```

The run builds from source, times the prebuilt path in the same run, and commits
`prebuilt/<key>/` back to the branch with its own token, removing `SEED` in the
same commit so it happens once. It creates no release, no tag and no package.

## Why this is committed and not published

The repository is public, so a build product of its own build script is not a
secret, and keeping it in the branch is what makes every branch and every run
reuse it. It is not a publication: there is no release, no tag and no package
attached to it, and the source archive the build publishes excludes nothing that
compiles — the artifact is untracked when `git archive` runs, so the archive is
still the source, about 1 MB.

Each artifact is about 35 MB (the two ABIs' two libraries, unstripped as ONNX
Runtime's build leaves them; Gradle strips the JNI library at packaging), so a
regeneration adds that to history. That is the price of not compiling for an hour
on every run, and it is paid a few times a year.
