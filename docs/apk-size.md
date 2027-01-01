# What the APK weighs, and what a change to it cost

The owner keeps the download small on purpose, so a size change is a fact to record, not a side effect to notice later.
Every figure here is a byte count from a finished, zopfli-recompressed APK in the build job's artifact - never a
projection.

## 2027-01-01 - Phonon removed from the app (33664e0)

The owner installed 1450, chose a Phonon voice and heard nothing. His instruction: Phonon comes out of the application
entirely, the voices and models stay in our repository untouched, and a standalone app is built separately to make
Phonon actually speak.

| file | before (1450) | after (1451) | saved |
| --- | --- | --- | --- |
| `EasyVoice-arm64-v8a.apk` | 16,670,859 | 13,528,883 | 3,141,976 (18.8%) |
| `EasyVoice-armeabi-v7a.apk` | 15,638,681 | 12,988,221 | 2,650,460 (16.9%) |
| `EasyVoice.apk` (universal) | 28,811,971 | 23,142,608 | 5,669,363 (19.7%) |

arm64 sha256 after the removal: `53b9be448f7cfad9f6d1c9889079597bc2f00d4f10998975ea293d21e778dbef`.

What left the APK: `libptts_ffi.so` for arm64-v8a and armeabi-v7a, JNA's `libjnidispatch.so` for each ABI (the aar
dependency), and `assets/phonon/voices.json` (105,613 bytes). The catalogue itself is not lost: it lives at
`phonon/catalogue/voices.json` in the repository, out of the build that can no longer read it.

Nothing was stripped, excluded or dropped to make these numbers: the only size step in the build is the zopfli
recompress, which is applied to both sides of this table. The 1451 build's own checks confirm every library and asset
the app opens by name is still in every published file.
