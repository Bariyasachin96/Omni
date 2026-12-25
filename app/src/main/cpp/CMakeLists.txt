cmake_minimum_required(VERSION 3.18.1)
project("easyvoice_native")
# CLD2 is the only detector. CLD3, its generated protobufs and the protobuf
# runtime they needed were removed on 2026-09-02 at the owner's instruction --
# see CLAUDE.md, "CLD3 IS GONE". Do not add them back without that decision
# being reversed in writing.
# THE FULL CLD2 TABLES, NOT THE COMPACT ONES (owner, 2026-09-08).
#
# CLD2 ships two matched table sets and its own repo builds each with its own
# script -- internal/compile.sh for the compact one and internal/compile_full.sh
# for the full one. The five files below that carry a "0122" or "_32" suffix are
# compile_full.sh's set; the ones they replaced (quadchrome_16, deltaoctachrome,
# distinctoctachrome, score_quad_octa_2, cjk_delta_bi_4) were compile.sh's.
# They must be swapped as a SET -- the score table and the CJK delta table are
# built to match their quad table, so mixing them is not a supported build.
#
# Nothing else changes, and that is verified rather than hoped: both quad tables
# define exactly the same two public symbols, CLD2::kQuad_obj and
# CLD2::kQuad_obj2 (`nm -C --defined-only`), and differ only in the internal
# names of the arrays behind them. So this is a file-list change and no C++ in
# this project moves.
#
# WHAT IT BUYS, from CLD2's OWN evaluation files rather than a claim --
# docs/evaluate_cld2_small_20140122.txt and docs/evaluate_cld2_large_20140122.txt,
# same corpus, same date: the compact set scores 82 languages and the full set
# 183. The extra hundred are the ones the QUADGRAM scorer needs a bigger table
# to name -- Frisian, Breton, Corsican, Luxembourgish, Occitan, Maori, Samoan,
# Xhosa, Shona, Wolof, Kurdish, Pashto, Sindhi, Tajik, Kazakh, Uzbek, Turkmen,
# Uighur, Tatar, Bashkir, Mongolian, Sanskrit and the rest. Accuracy on the
# languages both sets already had is equal or better (Bihari's F-measure goes
# 0.7769 -> 0.8541; Arabic and Bengali reach 1.0000).
#
# It does NOT change the script-defined languages. Gujarati, Tamil, Telugu,
# Kannada, Malayalam, Punjabi, Oriya, Sinhala, Khmer, Lao, Georgian, Armenian
# and the rest are decided by their Unicode script, never by the quad table --
# CLD2's README says so and our own SCRIPT_FIXED_LANG ladder is the same rule.
# They worked before this change and are untouched by it. (They are absent from
# the small evaluation file only because that run did not cover them, which is
# what makes that file's 82 a count of quadgram-scored languages rather than of
# what the build can detect.)
#
# WHAT IT COSTS, measured by compiling both sets with these exact flags and
# reading the object sizes, not estimated from the source:
#
#     compact tables    951,416 bytes   0.91 MB per ABI
#     full tables     6,103,648 bytes   5.82 MB per ABI
#     delta          +5,152,232 bytes  +4.91 MB per ABI
#
# and the APK ships armeabi-v7a AND arm64-v8a, so that is about +9.8 MB
# uncompressed. This is the one change in the project that makes the download
# substantially bigger, and it is a deliberate owner decision that reverses the
# earlier "keep the smallest table" note. To go back, swap the five names below
# for compile.sh's and nothing else.

set(CLD2_DIR ${CMAKE_CURRENT_SOURCE_DIR}/cld2_src/internal)
add_library(easyvoice SHARED
    tts_engine_core.cpp
    # THE PORT'S NATIVE HALF, AND IT WAS NOT IN THIS LIST UNTIL 2026-12-25 (owner,
    # 249935725: "I am not talking about removing CLD2. What WE wrote in C++ - that
    # is what has to go to Kotlin"). CLD2 is the library and it stays; our
    # hand-written core becomes Kotlin; this file is the JNI boundary between the
    # two, five functions and no logic, because Kotlin cannot call C++ without JNI.
    #
    # It was written, documented, given a gate in docs/PORT_KOTLIN.md that did not
    # exist, and never listed here - so every Cld2Bridge call on a phone threw
    # UnsatisfiedLinkError, and the only thing that ever found it was the
    # detector-checks screen on the owner's phone. A source file no target lists is
    # not compiled, and nothing in this repository could see that: no harness builds
    # it, the app compile resolves Kotlin to a declaration and needs no
    # implementation behind it, and native-exports.sh only counted symbols. The
    # named assertion added to that check on the same date is what closes it.
    bridge/cld2_bridge.cpp
    ${CLD2_DIR}/cldutil.cc
    ${CLD2_DIR}/cldutil_shared.cc
    ${CLD2_DIR}/compact_lang_det.cc
    ${CLD2_DIR}/compact_lang_det_hint_code.cc
    ${CLD2_DIR}/compact_lang_det_impl.cc
    ${CLD2_DIR}/debug.cc
    ${CLD2_DIR}/fixunicodevalue.cc
    ${CLD2_DIR}/generated_entities.cc
    ${CLD2_DIR}/generated_language.cc
    ${CLD2_DIR}/generated_ulscript.cc
    ${CLD2_DIR}/getonescriptspan.cc
    ${CLD2_DIR}/lang_script.cc
    ${CLD2_DIR}/offsetmap.cc
    ${CLD2_DIR}/scoreonescriptspan.cc
    ${CLD2_DIR}/tote.cc
    ${CLD2_DIR}/utf8statetable.cc
    ${CLD2_DIR}/cld_generated_cjk_uni_prop_80.cc
    ${CLD2_DIR}/cld2_generated_cjk_compatible.cc
    ${CLD2_DIR}/cld_generated_cjk_delta_bi_32.cc
    ${CLD2_DIR}/generated_distinct_bi_0.cc
    ${CLD2_DIR}/cld2_generated_quad0122.cc
    ${CLD2_DIR}/cld2_generated_deltaocta0122.cc
    ${CLD2_DIR}/cld2_generated_distinctocta0122.cc
    ${CLD2_DIR}/cld_generated_score_quad_octa_0122.cc
)
target_include_directories(easyvoice PRIVATE ${CLD2_DIR}/../public ${CLD2_DIR})
# PROFILE-GUIDED OPTIMIZATION (owner, 2026-10-07). pgo/easyvoice.profdata is
# trained by tools/pgo/run.sh with this NDK's own clang, on the core's real JNI
# entry points over the corebytes corpus, weighted toward the mix mode a screen
# reader actually uses. Front-end (source-based) profiles are keyed by function
# name and control-flow hash, so one profile serves arm64-v8a and armeabi-v7a;
# run.sh compiles both with -Werror=profile-instr-out-of-date to prove it.
# Measured (run.sh, x86_64-android, callgrind): the core's own instructions
# -8.9% (buildMixChunks -13%, CLD2's DetectLanguageSummaryV2 -7.6%); every
# answer byte-identical to the plain build over 917,754 cases; the library
# +15 KB raw, +10 KB gzipped per ABI. After ANY change to tts_engine_core.cpp,
# run tools/pgo/run.sh --update (check-all fails on a stale profile).
set(EV_PGO_PROFILE ${CMAKE_CURRENT_SOURCE_DIR}/pgo/easyvoice.profdata)
target_compile_options(easyvoice PRIVATE "-fprofile-instr-use=${EV_PGO_PROFILE}")
target_link_options(easyvoice PRIVATE "-fprofile-instr-use=${EV_PGO_PROFILE}")
get_target_property(EV_SOURCES easyvoice SOURCES)
set_source_files_properties(${EV_SOURCES} PROPERTIES OBJECT_DEPENDS ${EV_PGO_PROFILE})
find_library(log-lib log)
target_link_libraries(easyvoice ${log-lib})
# --gc-sections is the LINKER half of -ffunction-sections/-fdata-sections in
# build.gradle.kts. Without it those two compile flags do nothing at all.
#
# --strip-all drops .symtab and .strtab. The seven JNI entry points live in
# .dynsym, which a shared library must keep to be loadable, so they survive --
# verified with `nm -D --defined-only`, all seven still exported after stripping.
#
# THERE IS NO NATIVE R8 HERE, AND THAT IS MEASURED (2026-09-09).
# The owner asked for a native equivalent of R8's shrinking. R8 works by removing
# unreachable CODE, and this library is not code:
#
#     .rodata (CLD2's tables)   6,253,216 bytes    95%
#     .text   (all our code)      110,533 bytes   1.7%
#
# Every one of those tables is reached from the detector, so there is nothing to
# garbage-collect -- and --gc-sections, the one flag that IS R8-shaped, has been
# on all along. Every remaining flag was then built and weighed; that pass is
# finished and its table lives beside cppFlags in build.gradle.kts. The total it
# can save is about 75 KB raw and 26 KB of actual download per ABI, against a
# 6.4 MB library. Do not chase them again.
#
# AND COMPRESSION CANNOT SAVE THIS EITHER, WHICH IS THE ANSWER TO "CLD2 KA
# OPTIMISATION" (owner, 2026-09-09). Measured on the real table bytes of the
# full set rather than argued:
#
#     raw                                   6,165,933
#     deflate -9   <- what the APK does     4,653,696     -25%
#     xz -9e                                4,106,444     -33%
#
# A quadgram table is a HASH table, so its bytes are close to random and the
# APK's own deflate already takes most of what there is. Storing the tables
# pre-compressed and inflating them at load would buy 547,252 bytes per ABI and
# cost 6 MB of dirty private RAM plus decompression on the path to the first
# word. Refused on the measurement, not on taste.
#
# THE SIZE IS THE DUPLICATE, NOT THE TABLE. The APK ships this library once per
# ABI, so every one of those bytes is paid twice. That is what
# `splits { abi }` in build.gradle.kts removes, and it removes nothing else --
# see the comment there, including why CLD2's own CLD2_DYNAMIC_MODE solves the
# same duplicate and lands on a worse number.
#
# AND THE TABLES ARE NOT SHRINKABLE EITHER, WHICH IS NOW MEASURED RATHER THAN
# ASSERTED (owner, 2026-12-22: "टेबल फिर क्यों हटाना है यार? फिर कोई गड़बड़ी हो
# जाएगी यार CLD2 की."). tools/verify/cld2tables/run.sh takes one table away at a
# time and diffs every field of every answer the app's own three CLD2 calls give
# over 703 texts, 4,921 detections. Measured on that date, bytes per ABI:
#
#     table removed                        bytes  texts changed  summary lang3 pct score reliable
#     delta-octa + distinct-octa       1,190,382        178/703       66    82   33  1060     21
#     CJK delta-bi + distinct-bi         131,245          0/703        0     0    0     0      0
#     the three CJK tables               133,242         57/703      270   339  235   378    205
#     the compact set (compile.sh's)   5,152,441        344/703      386   498  137  2079     38
#
# The octa pair turns French into Italian, Dutch into Afrikaans, "Battery 15%
# charge karo" from English into Javanese and a mixed Hindi/English/Gujarati
# notification into UNKNOWN. The CJK compatibility table decodes every CJK
# unigram hit; without it 谢谢 is UNKNOWN and Korean becomes Japanese. The
# compact set changes the language of 15% of detections and drops the quad
# table's recognised set from 193 lang-script pairs to 74. Only the CJK bigram
# pair alone moves nothing: it is consulted (7,641 lookups over 180 Chinese,
# Japanese and Korean lines) and never hits, a 2009 table whose hashes no
# longer match the 2014 tables around it, and 131 KB is not worth the risk that
# some text does hit it.
#
# So the 6,275,711 bytes of .rodata here stay. The other ideas, so they are not
# tried again: the indirect tables are dense (142,457 of 142,459 quad entries
# are referenced, 142,458 of them distinct); empty buckets are 2.0% of the quad
# table (5,143 of 262,144, so a sparse form saves 82 KB and needs the four-way
# lookup rewritten); and byte-plane transposition makes deflate WORSE (3,205,670
# against 3,068,538 for the quad table alone), which is why the 28% the library
# gets is what this data allows.
#
# --gc-sections pairs with the -ffunction-sections/-fdata-sections in
# build.gradle.kts; --strip-all removes .symtab and .strtab only, and every
# Java_ entry point lives in .dynsym, which a shared library must keep.
#
# --icf=safe folds identical functions whose address is never taken, so a
# function-pointer compare cannot change meaning -- that is why it is `safe`
# and not `all`, which measured only 448 bytes better and does take addresses.
# -flto (FULL LTO since 2026-11-06, was =thin) must appear at link as well as
# at compile; see the measurement table beside cppFlags in build.gradle.kts.
# -Wl,-O2 is lld's string tail merging ("abc" shares the bytes of "xabc"),
# which C++ allows for string literals: 1.9 KB on arm64, 1.3 KB on v7a.
#
# THE EXPORT LIST AND PACKED RELOCATIONS (owner, 2026-10-01). The note that
# used to sit here said --pack-dyn-relocs and --exclude-libs,ALL "measured zero".
# That was measured on a HOST link, and the shipped APK said otherwise: build
# 945's arm64 libeasyvoice.so exported 698 dynamic symbols -- almost all of the
# static libc++ the NDK links in -- and carried 3,485 relocations as plain
# 24-byte RELA. An exported symbol is a root --gc-sections must keep, so all
# that libc++ code stayed. exports.map now exports ONLY Java_* and JNI_OnLoad
# (the JNI names the VM resolves; nothing uses RegisterNatives), and
# --pack-dyn-relocs=android packs the relocations (API 23+, minSdk is 24).
# Measured on the real NDK 30 build, arm64:
#     exported symbols       698 -> 7
#     .text            171,904 -> 122,612     .eh_frame 23,940 -> 8,536
#     .so raw        6,667,704 -> 6,450,712   gzipped 4,821,154 -> 4,772,860
# .rodata (CLD2's tables) is unchanged, which is the point: nothing the
# detector reads moved. tools/check/native-exports.sh guards the count.
# Still not added: --hash-style=gnu, --as-needed, -z nostart-stop-gc.
#
# 16 KB PAGES ARE STATED, NOT INHERITED (owner, 2026-09-23). NDK r28 and later
# already align every PT_LOAD segment to 16 KB, and the shipped arm64 library was
# measured at p_align 16384 -- but that was the NDK's default doing it. Google's
# own page (developer.android.com/guide/practices/page-sizes) gives these two
# flags as the way to make it explicit, so a future NDK or toolchain change
# cannot quietly drop the app back to 4 KB and into compatibility mode on a
# 16 KB device. On the 32-bit ABI they cost nothing but a little padding.
# tools/check/native-pagesize.sh verifies the built APK.
target_link_options(easyvoice PRIVATE
    "-Wl,--gc-sections" "-Wl,--strip-all" "-Wl,--icf=safe" "-flto" "-Wl,-O2"
    "-Wl,-z,max-page-size=16384" "-Wl,-z,common-page-size=16384"
    "-Wl,--version-script=${CMAKE_CURRENT_SOURCE_DIR}/exports.map"
    "-Wl,--exclude-libs,ALL" "-Wl,--pack-dyn-relocs=android")
set_target_properties(easyvoice PROPERTIES
    LINK_DEPENDS "${CMAKE_CURRENT_SOURCE_DIR}/exports.map")

# ---------------------------------------------------------------------------
# THE INBUILT PIPER VOICES: eSpeak NG + its JNI bridge (owner, 2026-11-25).
#
# A SEPARATE library, libeasyvoicepiper.so. The detector core above is
# untouched: its PGO profile, its export list and every harness that links it
# stay exactly as they were, and this library is loaded only the first time a
# Piper voice speaks, not at every process start.
#
# eSpeak NG is fetched by tools/ci/espeak.sh at the commit Piper's own build
# pins, and built here from an explicit source list -- the one its
# src/libespeak-ng/CMakeLists.txt and src/ucd-tools/CMakeLists.txt give, with
# the optional parts off exactly as piper1-gpl builds it (no async, MBROLA,
# Klatt, speech-player, sonic or pcaudio: Piper takes only phonemes from it, no
# audio). Not add_subdirectory(): eSpeak's own CMake FetchContent()s libsonic
# from GitHub at configure time whenever it finds none, and adds a CLI, docs and
# packaging this app has no use for.
set(ESPEAK_DIR ${CMAKE_CURRENT_SOURCE_DIR}/espeak_src)
if(NOT EXISTS ${ESPEAK_DIR}/src/libespeak-ng/speech.c)
    message(FATAL_ERROR "eSpeak NG is missing from ${ESPEAK_DIR}: run tools/ci/espeak.sh")
endif()
set(ESPEAK_LIB_DIR ${ESPEAK_DIR}/src/libespeak-ng)
set(ESPEAK_UCD_DIR ${ESPEAK_DIR}/src/ucd-tools/src)
# config.h as eSpeak's config.h.in makes it, for bionic: mkstemp, <sys/endian.h>
# and iswblank exist; no NetBSD tool config; optreset is only used by the CLI.
# file(CONFIGURE) writes it only when it changes, so a re-configure does not
# rebuild eSpeak.
set(ESPEAK_CONFIG_DIR ${CMAKE_CURRENT_BINARY_DIR}/espeak_config)
file(CONFIGURE OUTPUT ${ESPEAK_CONFIG_DIR}/config.h CONTENT
"#define HAVE_MKSTEMP 1
#define HAVE_NBTOOL_CONFIG_H 0
#define HAVE_DECL_OPTRESET 0
#define HAVE_SYS_ENDIAN_H 1
#define HAVE_ISWBLANK 1
#define USE_ASYNC 0
#define USE_KLATT 0
#define USE_LIBPCAUDIO 0
#define USE_LIBSONIC 0
#define USE_MBROLA 0
#define USE_SPEECHPLAYER 0
#define PACKAGE_VERSION \"1.52.0.1\"
")
add_library(espeakng STATIC
    ${ESPEAK_LIB_DIR}/common.c
    ${ESPEAK_LIB_DIR}/mnemonics.c
    ${ESPEAK_LIB_DIR}/error.c
    ${ESPEAK_LIB_DIR}/ieee80.c
    ${ESPEAK_LIB_DIR}/compiledata.c
    ${ESPEAK_LIB_DIR}/compiledict.c
    ${ESPEAK_LIB_DIR}/dictionary.c
    ${ESPEAK_LIB_DIR}/encoding.c
    ${ESPEAK_LIB_DIR}/intonation.c
    ${ESPEAK_LIB_DIR}/langopts.c
    ${ESPEAK_LIB_DIR}/numbers.c
    ${ESPEAK_LIB_DIR}/phoneme.c
    ${ESPEAK_LIB_DIR}/phonemelist.c
    ${ESPEAK_LIB_DIR}/readclause.c
    ${ESPEAK_LIB_DIR}/setlengths.c
    ${ESPEAK_LIB_DIR}/soundicon.c
    ${ESPEAK_LIB_DIR}/spect.c
    ${ESPEAK_LIB_DIR}/ssml.c
    ${ESPEAK_LIB_DIR}/synthdata.c
    ${ESPEAK_LIB_DIR}/synthesize.c
    ${ESPEAK_LIB_DIR}/tr_languages.c
    ${ESPEAK_LIB_DIR}/translate.c
    ${ESPEAK_LIB_DIR}/translateword.c
    ${ESPEAK_LIB_DIR}/voices.c
    ${ESPEAK_LIB_DIR}/wavegen.c
    ${ESPEAK_LIB_DIR}/speech.c
    ${ESPEAK_LIB_DIR}/espeak_api.c
    ${ESPEAK_UCD_DIR}/case.c
    ${ESPEAK_UCD_DIR}/categories.c
    ${ESPEAK_UCD_DIR}/ctype.c
    ${ESPEAK_UCD_DIR}/proplist.c
    ${ESPEAK_UCD_DIR}/scripts.c
    ${ESPEAK_UCD_DIR}/tostring.c
)
set_target_properties(espeakng PROPERTIES POSITION_INDEPENDENT_CODE ON)
target_include_directories(espeakng PRIVATE
    ${ESPEAK_CONFIG_DIR} ${ESPEAK_DIR}/src/include ${ESPEAK_DIR}/src/include/compat ${ESPEAK_UCD_DIR}/include)
# The app's C flags carry no -O (build.gradle.kts sets the RelWithDebInfo/Release
# C flags to -DNDEBUG alone, for the core's sake), so eSpeak states its own.
# -fwrapv is eSpeak's own flag; N_PATH_HOME sizes its data-path buffer (as
# piper1-gpl passes it), and PATH_ESPEAK_DATA is never read: the bridge always
# names the directory. -w: third-party warnings are not ours to fix.
target_compile_definitions(espeakng PRIVATE
    LIBESPEAK_NG_EXPORT=1 N_PATH_HOME=512 "PATH_ESPEAK_DATA=\"/nonexistent\"")
#
# SMALLER WITHOUT BEING SLOWER (2026-12-17, the goal's "file size bhi kam ho"
# beside the owner's "latency bilkul nahin"). Full LTO and identical-code
# folding over the whole library, -O2 for the files a Piper voice's speech runs
# through, -Oz for the rest. Measured with the NDK's clang and the toolchain's own
# flags (read from this build's compile_commands.json): libeasyvoicepiper.so
# arm64 299,424 -> 279,904 bytes, armeabi-v7a 242,176 -> 228,800. -Oz on
# everything gave 242,304 / 199,796, but eSpeak then phonemized 6-14% slower; the
# hot list below came from callgrind over Piper's own test sentences in 40
# languages (MatchRule, utf8_in2, LoadDictionary, TranslateClauseWithTerminator,
# InterpretPhoneme, IsLetterGroup ... are all in it), and with it the phonemizing
# and the one-time dictionary compile both run as fast as before (x86_64 and i686
# static bionic builds, minimum of three interleaved runs). The phonemes of every
# test sentence and all 118 compiled dictionaries are byte for byte the same
# (tools/verify/espeakcompile builds with exactly these per-file options).
set(ESPEAK_SIZE_FIRST
    ${ESPEAK_LIB_DIR}/mnemonics.c
    ${ESPEAK_LIB_DIR}/error.c
    ${ESPEAK_LIB_DIR}/ieee80.c
    ${ESPEAK_LIB_DIR}/compiledata.c
    ${ESPEAK_LIB_DIR}/compiledict.c
    ${ESPEAK_LIB_DIR}/intonation.c
    ${ESPEAK_LIB_DIR}/langopts.c
    ${ESPEAK_LIB_DIR}/phoneme.c
    ${ESPEAK_LIB_DIR}/setlengths.c
    ${ESPEAK_LIB_DIR}/soundicon.c
    ${ESPEAK_LIB_DIR}/spect.c
    ${ESPEAK_LIB_DIR}/ssml.c
    ${ESPEAK_LIB_DIR}/synthesize.c
    ${ESPEAK_LIB_DIR}/tr_languages.c
    ${ESPEAK_LIB_DIR}/wavegen.c
    ${ESPEAK_LIB_DIR}/speech.c
    ${ESPEAK_LIB_DIR}/espeak_api.c
    ${ESPEAK_UCD_DIR}/tostring.c
)
target_compile_options(espeakng PRIVATE
    -O2 -flto -g0 -fwrapv -fvisibility=hidden -ffunction-sections -fdata-sections -w)
set_source_files_properties(${ESPEAK_SIZE_FIRST} PROPERTIES COMPILE_OPTIONS "-Oz")

add_library(easyvoicepiper SHARED piper_bridge.c)
target_include_directories(easyvoicepiper PRIVATE ${ESPEAK_DIR}/src/include)
target_compile_definitions(easyvoicepiper PRIVATE LIBESPEAK_NG_EXPORT=1)
target_compile_options(easyvoicepiper PRIVATE -Oz -flto -g0 -fvisibility=hidden -ffunction-sections -fdata-sections)
target_link_libraries(easyvoicepiper espeakng ${log-lib} m)
# The core's link rules, for the same reasons (see the long note above): only
# the JNI names exported, the static eSpeak kept local, 16 KB pages stated.
target_link_options(easyvoicepiper PRIVATE
    "-Wl,--gc-sections" "-Wl,--strip-all" "-Wl,--icf=safe" "-flto" "-Wl,-O2"
    "-Wl,-z,max-page-size=16384" "-Wl,-z,common-page-size=16384"
    "-Wl,--version-script=${CMAKE_CURRENT_SOURCE_DIR}/piper_exports.map"
    "-Wl,--exclude-libs,ALL" "-Wl,--pack-dyn-relocs=android")
set_target_properties(easyvoicepiper PROPERTIES
    LINK_DEPENDS "${CMAKE_CURRENT_SOURCE_DIR}/piper_exports.map")
