# The Phonon library in this tree

`app/src/main/jniLibs/arm64-v8a/libptts_ffi.so` and
`app/src/main/jniLibs/armeabi-v7a/libptts_ffi.so` are **not built here**. They come from
`gradium-ai/xn-ptts`, and this file is the only record of which build they are.

## What is in the tree

| ABI | bytes | sha256 |
|---|---|---|
| arm64-v8a (portable) | 7,807,024 | `06b6d08b06735a26fcf79016c757d8c52e36fb8038cc6f63a176b860d8314953` |
| armeabi-v7a | 4,941,492 | `d2816d411f21162fdb144a004b254a5e0f4509c43321e9859a30ac5fe78ee5b8` |

Both, read with `readelf` after they were copied in: no `.symtab` (stripped), every LOAD
segment aligned to `0x4000` (16384, what Android 15+ needs), and 23 exported `ptts_`
symbols.

The same commit with LTO also builds x86_64 at **9,593,296** bytes,
sha `4ade792495b166e5b36594ee2940668afe6227c6ed8dd41f2bfe76703fc9d3cd` (11,932,400 without it). It is not in the
tree, and the emulator jobs are the reason to add it if they ever need to hear Phonon.

There is no x86_64 library in the tree. The emulator jobs that build with
`-PevEmulatorAbis=x86_64` therefore get an APK with no Phonon in it, which is the same
state a 32-bit-less device would be in and must be handled the same way: Phonon is absent,
the app is not broken.

## Where it came from

- upstream `gradium-ai/xn-ptts`, commit `260b0dc4735c63478c48cca9e19acdf7127b4ef7`
- built by `.github/workflows/phonon-lib.yml` → `tools/ci/phonon-lib.sh`, which runs
  upstream's own `android/build.sh` and nothing else
- rustc 1.101.0 (4fe83d837 2026-12-22), cargo-ndk 4.1.2, NDK r28c
- arm64 `portable`: `ARM64_FEATURES=` (upstream's documented build that runs on any arm64
  phone; their default needs dotprod + fp16, i.e. ARMv8.2)
- **LTO on, one codegen unit**: `CARGO_PROFILE_RELEASE_LTO=true`,
  `CARGO_PROFILE_RELEASE_CODEGEN_UNITS=1`. Set from the environment only — upstream's
  `Cargo.toml` is not edited. It is worth about 2.1 MB: the same commit without it builds
  arm64 portable at 9,966,520 bytes and the 32-bit one at 6,210,796.
- rustflags for the 32-bit target, which upstream does not build at all:
  `-C strip=symbols -C link-arg=-Wl,-z,max-page-size=16384 -C target-cpu=generic`

The run that produced these bytes is `53023234271` (the LTO pass), and the job was then
changed so that LTO is the default rather than a comparison (`929186f`). A new run must
produce the same sha256s; if it does not, the pin or the toolchain moved and this table is
stale.

## What is NOT proven

**Neither library has been run on a device.** That it loads, that the engine speaks, and
that the 32-bit build works at all are open questions until someone hears it on a phone.
The 32-bit one is the less certain of the two: upstream says there is no 32-bit library and
its `build.sh` names two targets, so this third one is ours, built with cargo-ndk directly.

Nothing in the app may treat the presence of these files as proof the engine works. The
loader is expected to fail to a "Phonon is not available on this device" state, not to a
crash — that is the engine step's own requirement, and it is what makes shipping the
unproven 32-bit build safe.
