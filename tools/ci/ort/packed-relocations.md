# Packed relocations in the ONNX Runtime libraries

**The flag is owned by `instinct/ort-phone-only`.** That branch's
`tools/ci/ort/build.sh` carries
`"CMAKE_SHARED_LINKER_FLAGS_INIT=-Wl,-O2 -Wl,--pack-dyn-relocs=android"`.
Do not add a second copy of `--pack-dyn-relocs=android` here or anywhere else:
two copies cannot save twice, and a plain `CMAKE_SHARED_LINKER_FLAGS` would
replace the NDK's own value instead of adding to it.

## What it buys, measured (2026-12-22)

ONNX Runtime 1.32.0, NDK 30.0.16248370, CMake 4.1.2. Before: build-1066, the
release published from `claude/yaml-file-nk3czh`. After: the same release built
with the flag (runs 1075 and 1092 of `instinct/ort-link-packaging`; both produced
byte-identical libraries).

| ABI | section | before | after | in the APK |
| --- | --- | --- | --- | --- |
| arm64-v8a | `.rela.dyn`, RELA -> `SHT_ANDROID_RELA` | 1,039,344 bytes, 43,293 `R_AARCH64_RELATIVE` | 145,073 bytes, 43,306 relocations, APS2 | -92,293 |
| armeabi-v7a | `.rel.dyn`, REL -> `SHT_ANDROID_REL` | 334,384 bytes, 41,786 `R_ARM_RELATIVE` | 23,799 bytes, 41,798 relocations, APS2 | -49,816 |

The libraries themselves: arm64-v8a `libonnxruntime.so` 19,627,088 ->
18,732,744 bytes; armeabi-v7a 13,331,828 -> 13,021,168. The APKs:
arm64 19,108,301 -> 19,026,381, armeabi-v7a 18,391,511 -> 18,350,551,
universal 30,409,578 -> 30,274,410.

## Why `_INIT` and not the plain variable

`tools/ci_build/build.py` sets its own Linux linker flags only inside
`if (args.use_binskim_compliant_compile_flags or args.enable_address_sanitizer)
and not args.android:` (v1.32.0, line 1283), so an Android build gets none of
them and there is no `CMAKE_SHARED_LINKER_FLAGS_INIT` to collide with. Setting
`CMAKE_SHARED_LINKER_FLAGS` instead does work, but it replaces the value the NDK
toolchain put in `_INIT`, which costs the `.note.gnu.build-id` note (36 bytes)
that `--build-id` writes. The `_INIT` form appends to the NDK's value and keeps
it.

## How to verify it on any build

```sh
unzip -p app-arm64-v8a-release.apk lib/arm64-v8a/libonnxruntime.so > /tmp/lib.so
readelf -dW /tmp/lib.so | grep -E '6000001[012]'
#   0x60000011 ... 0x...   SHT_ANDROID_RELA (64-bit)
#   0x60000010 ... 0x...   SHT_ANDROID_REL  (32-bit)
readelf -SW /tmp/lib.so | grep -E '\.rela?\.dyn'
#   size in the tens of KB, not hundreds; type LOOS+0x2 / LOOS+0x1
```

The packed stream starts with the ASCII `APS2`, then the relocation count as
SLEB128, and that count must match the old `RELACOUNT`/`RELCOUNT` (43,293 for
arm64-v8a, 41,786 for armeabi-v7a). Nothing else changes: the loader applies the
same relocations to the same addresses, bionic has decoded APS2 since API 23 and
`minSdk` here is 24, and the app's own `libeasyvoice.so` and
`libeasyvoicepiper.so` have shipped packed since 2026-10-01.

## Two things not to conclude from it

- The core's `.text` came out 88 bytes larger than build-1066's
  (14,422,564 -> 14,422,652) with `.rodata`, `.dynstr`, `.got` and `.comment`
  byte-identical. Two separate full-LTO builds of the same commit are not
  bit-identical in the large core (the small `libonnxruntime4j_jni.so` came out
  byte-identical), and a relocation-encoding flag cannot change code generation.
- The `.so` entries are already Zopfli'd (7,143,028 stored where zlib -9 gives
  7,382,061), so recompressing them saves nothing and is not worth proposing.
