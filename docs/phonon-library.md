# The Phonon library in this tree

`app/src/main/jniLibs/arm64-v8a/libptts_ffi.so` and
`app/src/main/jniLibs/armeabi-v7a/libptts_ffi.so` are **not built here**. They come from
`gradium-ai/xn-ptts`, and this file is the only record of which build they are.

## What is in the tree

| ABI | bytes | sha256 |
|---|---|---|
| arm64-v8a (portable) | 7,806,704 | `1536ddb66b74aa2b64bdd2e6830e4dfc7b69fc3d62530f91d8f0177bae5b9df2` |
| armeabi-v7a | 4,941,700 | `a6e9191da7a49c29708edc4d3c573ad8633675e153079ab47bee882f05a03792` |

**THESE ARE THE PATCHED BYTES (2027-01-01).** The library that was here before this had no `model.q4k.gguf` entry in
`ptts-ffi/src/cpu.rs`, because upstream's weight list does not carry one - so the app's "low" quality would have been
refused by the C API while the catalogue offered it. The two files above are from run `53034702792` on `8621ec0`,
the first run that applied `tools/ci/phonon-q4k.patch` (`upstream_patch_q4k=2` in the job's own record), and the
bytes moved by exactly that change: arm64 portable 7,807,024 -> 7,806,704, armeabi-v7a 4,941,492 -> 4,941,700. A
second run on `cd0a0b0` produced the same two sha256s, so the build is reproducible and the difference is the patch,
not the toolchain.

Both, read with `readelf` after they were copied in: no `.symtab` (stripped), every LOAD
segment aligned to `0x4000` (16384, what Android 15+ needs), and 23 exported `ptts_`
symbols.

The same commit with LTO also builds x86_64 at **9,593,328** bytes,
sha `b2d6c8497da5701b110c3ac5a99f2a2c253916477733f8c7d7b9d72dece02018` (11,932,400 without it, and the unpatched
library was 9,593,296 at `4ade7924`). It is not in the
tree, and the emulator jobs are the reason to add it if they ever need to hear Phonon.

**NO x86_64 LIBRARY IN THE SHIPPING BUILD** (2027-01-01). The emulator jobs that build with
`-PevEmulatorAbis=x86_64` get an APK with no Phonon in it unless one is provided, which is the same state a
device with an unsupported ABI is in and must be handled the same way: Phonon is absent, the app is not broken.

That made every quality tier unprovable in CI, so the x86_64 library is now in the tree -- **out of the shipping
APK**. It lives at `app/src/emulatorX86/jniLibs/x86_64/libptts_ffi.so` (9,593,328 bytes,
`b2d6c8497da5701b110c3ac5a99f2a2c253916477733f8c7d7b9d72dece02018`, the same run as the two above), and
`app/build.gradle.kts` adds that directory to the main source set **only** when `-PevEmulatorAbis` is passed. No
release step passes it. `tools/check/phonon-abis.sh` reads the published APKs and the bundle on every build and
fails if an x86_64 entry reached any of them, or if a shipped ABI is missing the library; its `--emulator` mode
asserts the opposite for an emulator build, and its `--selftest` covers both directions plus an unreadable file.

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

The run that produced these bytes is `53034702792` (the LTO pass with the q4k patch; the LTO pass itself was
`53023234271`), and the job was then changed so that LTO is the default rather than a comparison (`929186f`). A new run must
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

## What was measured about voices (2027-01-01)

Run `53044623807`, on the x86_64 emulator the tier job boots, against `gradium/phonon-31m-en` and two voices taken
from `gradium/phonon-voices` by the ids in its own `voices.jsonl`:

- `voices/[]` before anything was added: 31m-en ships no voices of its own.
- **Zoey** (en-us, `NbpkqMVS3CJeq2j8`) was added by `ptts_add_voice` and **spoke**: 72,960 samples (3.04 s at
  24 kHz), peak 0.457.
- **Noémie** (fr-fr, `FXxJ9mANRq6BCTX5`) was **accepted** by the same checkpoint.

**A VOICE FILE IS NOT LOCKED TO ONE MODEL SIZE.** `ptts.h` says a voice made for another model is refused, and the
library did not refuse a French voice on an English checkpoint. What that settles is the licence question: the 65
French, German, Spanish and Portuguese voices in `gradium/phonon-voices` (an Apache-2.0 repository) can run on the
Apache-2.0 31M checkpoint instead of the CC BY-NC 4.0 40m family. What it does NOT settle is quality: whether a
French voice speaks good French on an English model is a listening judgement, and the library will take any voice
that fits the shape.

The 58 voices the voices README assigns to "the Phonon 40m model of their language" (it 6, ar 6, hi 6, sv 6, ko 6,
pl 6, nl 6, fi 5, no 5, ja 6) are in the same position - they load, and their intended model is the non-commercial
one, which is a decision that is still open. The licence filter in `tools/ci/phonon-catalogue.py` has not been
changed: it ships English and holds the 40m family back.

## What was measured about the three tiers (2027-01-01)

Run `53041301638`, x86_64 emulator (Android 34, and it needs KVM to boot at all - the job's first run failed with
`-accel off` and "Timeout waiting for emulator to boot"), `gradium/phonon-31m-en`, one
checkpoint folder per tier - `config.json`, `tokenizer.json` and exactly ONE weight file - loaded with the app's own
`PhononTTS.load` and spoken through `PhononTTS.speak`:

| tier | file | bytes | samples | ttfa | total | peak |
|---|---|---|---|---|---|---|
| low | `model.q4k.gguf` | 55,075,168 | 161,280 | 1,430 ms | 11,740 ms | 0.344 |
| medium | `model.q8.gguf` | 64,512,352 | 161,280 | 409 ms | 5,964 ms | 0.446 |
| high | `model.safetensors` | 102,823,920 | 161,280 | 141 ms | 3,057 ms | 0.464 |

161,280 samples is 6.72 s at 24 kHz, the same in all three (one sentence), and every tier's peak is well clear of
zero - the audio is not silence. **q4k is about four times slower than f32 on the same sentence**, which is the
dequantisation cost and is the honest number to quote when the screen offers "low".

What this proves: the q4k entry in `ptts-ffi`'s weight list works. Without it the low folder is refused outright
("no weights in ...; expected one of model.q8.gguf, model.safetensors"), and with it the folder loads and speaks.
What it does NOT prove: anything about the 40m family (gated on the Hub, and this ran on 31m-en), and nothing about
any phone - an emulator is not his device, and his arm64 build is the run that counts.

The job that produces this is `.github/workflows/phonon-tiers.yml` and `tools/ci/phonon-tiers.sh`; it boots the
emulator with KVM, runs `PhononTierTest` and `PhononVoiceTest` in one instrument, and needs
`-PevEmulatorAbis=x86_64` because the shipping APK has no x86_64 library by design.
