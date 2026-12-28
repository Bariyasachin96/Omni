# THE JAPANESE VOICES: WHAT IS LEFT, AND IN WHAT ORDER (2026-12-28)

Two voices - `ja_JP-hi_fi_captain-medium` and `ja_JP-kokoro-medium` - are the last two this app could
speak and does not. This is the plan for them, written down so the next person starts from the decision
and the numbers rather than from the search. Thai is not in this document; its model is 186.9 MB and it
needs a tokenizer as well, so it is a separate piece of work and not a smaller one.

**Where it stands.** `JapaneseFrontend.kt` is at the tip (f85c690): the part of Piper's
`phonemize_japanese.py` that is code - full-context labels to phones, prosody symbols and IPA - held
against Piper's own output on eight sentences (`tools/verify/japanese`, sentences=8 fails=0, pitch
accents included). Nothing under `app/src` calls it, because its input is OpenJTalk's full-context
labels and this tree has no OpenJTalk, MeCab or dictionary. 225 of 228 voices are reachable through
`PiperEngine` today; wiring the two Japanese voices before the native half exists would offer voices
that fail at speak time with `ERROR_SYNTHESIS`, which the owner's instruction forbids.

## THE DECISION ALREADY TAKEN

**Vendor Piper's `libpiper/src/japanese_phonemizer.cpp` and build OpenJTalk and MeCab for the ABIs
ourselves.** Not ayutaz/openjtalk-native's `openjtalk_native_phonemize`: that returns OpenJTalk phones
and prosody, so wrapping it means mapping its output onto Piper's phonemes and proving the two agree -
a second frontend held against the first, which is the shape of failure this project has paid for
before. Piper's C++ file is the twin of the Python frontend our Kotlin was written against and its own
header says its output must match the Python exactly, so it is the one reference, and
`tools/verify/japanese` is the proof.

**The size is the owner's decision, and it has not been given.** 23.6 MB to download, 103 MB extracted,
for two voices. Nothing native starts until he says yes.

## WHAT IT COSTS, MEASURED 2026-12-28

| Piece | Size | Licence |
| --- | --- | --- |
| OpenJTalk 1.11 | ~180 KB per ABI as a shared library | BSD |
| MeCab 0.996 | included in that figure | BSD / LGPL / GPL (tri-licensed) |
| `open_jtalk_dic_utf_8-1.11.tar.gz` | 23.6 MB compressed, 103 MB extracted | BSD (naist-jdic) |

The dictionary is the whole cost. Its four required files, measured from an installed pyopenjtalk-plus:
`sys.dic` 103,300,139 bytes, `matrix.bin` 3,792,262, `char.bin` 262,496, `unk.dic` 5,690. The `.def`
files beside them are not needed at run time. For scale: a Japanese voice's own model and config are
32.7 MB, so the dictionary is about two thirds of a voice again, and 103 MB on the phone while it is
installed.

## THE ABIs

The app ships **armeabi-v7a and arm64-v8a**, always (`app/build.gradle.kts`, `ndk.abiFilters`).
**x86_64** is built only under `-PevLatencyX86`, and the instrumented-test build uses the host ABIs. So
this is a two-ABI build for what ships, four if x86 and x86_64 are wanted for the emulator and the
latency property. The prebuilt ayutaz release covers all four, which is why its figure was quoted as
four; our own build does not have to.

## THE FILES AND WHERE THEY GO

- `app/src/main/cpp/japanese/japanese_phonemizer.cpp` and `.h`, vendored from Piper's `libpiper/src`
  at a pinned commit (the same rule the eSpeak NG sources follow: the commit in `tools/ci/espeak.sh`
  is asserted, not remembered).
- OpenJTalk and MeCab built as static libraries for each ABI, in the shape `app/src/main/cpp/CMakeLists.txt`
  already gives `espeakng` (its `add_library(espeakng STATIC ...)` block is the pattern to copy), and
  linked into the existing `easyvoicepiper` target.
- `app/src/main/cpp/piper_bridge.c` (or a `japanese_bridge.c` beside it) gains the JNI entry.
  `piper_exports.map` already exports `Java_*` and `JNI_OnLoad`, so the new symbol needs no change
  there.
- The dictionary, on the phone, at `filesDir/piper/openjtalk-dic/`, fetched and unpacked with the
  voice exactly as Nakdimon is (`Nakdimon.kt`, `PiperVoices.finishInstall`): a pinned sha256 and size,
  a `.part` renamed into place, the voice's marker written only after it is there, and the folder
  deleted with the last Japanese voice.

## THE JNI SIGNATURE

Mirror `espeakPhonemes` exactly, because the two are called on the same path and a second convention
is a second thing to get wrong: byte arrays in and out (JNI's modified UTF-8 is not what these strings
are), `0x1E` between sentences and `0x1F` between fields, as `piper_bridge.c` already does.

```kotlin
// PiperEngine.kt, beside the eSpeak entries
@JvmStatic external fun japaneseLabels(text: ByteArray, dictDir: ByteArray): ByteArray?
```

```c
// the bridge
JNIEXPORT jbyteArray JNICALL
Java_com_sachinbaria_easyvoice_PiperNative_japaneseLabels(
    JNIEnv *env, jclass cls, jbyteArray text, jbyteArray dict_dir);
```

One call per chunk: the text in, the sentences' labels out (`0x1E` between sentences, `0x1F` between
that sentence's labels), which `JapaneseFrontend.phonemes(labels)` already takes sentence by sentence.
The dictionary path is passed on every call rather than cached in the bridge, so the bridge holds no
state that a reinstall could make stale; OpenJTalk's own handle is created once per process and reused,
because initialising MeCab parses 103 MB of dictionary.

## WHAT THE DEVICE RUN HAS TO SHOW

Not "it speaks". Each of these, in this order, or the piece is not done:

1. Both voices appear in the list and their download says 32.7 MB + 23.6 MB, not 32.7 MB.
2. The download completes and the dictionary's four files are on disk at the expected path, with the
   sizes above.
3. A fixed sentence - one of the eight in `tools/verify/japanese/texts.py` - produces the SAME label
   stream on the phone as `pyopenjtalk` produces on the host for it. That is the check that the native
   build is the same OpenJTalk and not a near-miss: labels are text, so this is an exact comparison,
   not a listen.
4. The phonemes the app logs for that sentence are the ones `expected.tsv` holds, pitch accents
   included.
5. Audio comes out, and its length is in the range the same sentence gives on the host (a Japanese
   sentence that produces silence, or a fraction of the expected duration, is the failure that a
   phoneme comparison cannot see).
6. A kanji-bearing sentence and a katakana one, because a frontend that only handles kana would pass
   3-5 on a kana sentence and fail on 今日.
7. Deleting the voice removes the dictionary folder with it.

## ORDER OF WORK

1. Build OpenJTalk and MeCab for armeabi-v7a and arm64-v8a (NDK + CMake, the Docker route ayutaz's
   repository documents is the quickest way to a first .so).
2. Vendor `japanese_phonemizer.cpp`, add the JNI entry, and prove the labels on the host against
   `pyopenjtalk` before any phone is involved - the same shape `tools/verify/hebrew` used.
3. The dictionary's download and unpack in `PiperVoices`, with its own pinned hash.
4. The three-line wiring that is already cut: `"japanese"` into `SPOKEN_PHONEME_TYPES`, `"ja"` out of
   `OTHER_PHONEMIZER_FAMILIES`, and the `config.phonemeType == "japanese"` branch in
   `PiperEngine.phonemize`.
5. The device run above, then `tools/verify/voicecatalogue/parse.sh` reading 227 offered and
   `Driver.kt`'s unspeakable list naming only `th_TH-tsync2-medium`.

## WHAT WOULD MAKE THIS WRONG

- Shipping the voices before the dictionary can be fetched: a voice that downloads and then fails is
  worse than one that is not offered.
- Wrapping ayutaz's phonemize API and calling the mapping "the same": two frontends, one harness, and
  no way to tell which one is wrong.
- Trusting the label comparison alone: it proves the frontend, not the audio. Step 5 exists for that.
- Letting the dictionary live inside a voice's folder: it is a frontend, shared by every Japanese voice,
  and the second voice would download 103 MB again.
