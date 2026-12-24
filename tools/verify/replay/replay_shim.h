// THE CLD2 BOUNDARY, RECORDED AND REPLAYED.
//
// The eleven span functions in app/src/main/cpp/tts_engine_core.cpp are the
// last thing standing between the app and a Kotlin detector, and every one of
// them reaches CLD2. That makes them unprovable in Kotlin by ordinary means:
// there is nothing to compare against on a JVM.
//
// So the boundary itself is recorded. record.sh compiles a COPY of the core in
// which the four CLD2 entry points below are renamed to Replay::, and the
// shim behind them does one of two things:
//
//   record build (replay_shim_record.cpp)
//       calls CLD2, and writes down every (bytes, hint) -> answer the run asked
//       for. That is the corpus.
//
//   stub build (replay_shim_stub.cpp)
//       answers from the corpus instead, with no CLD2 linked into the process
//       at all -- not the detector, not the tables, not even the language-code
//       name table, which is recorded in the corpus header.
//
// The same core code runs in both, so if the stub build reproduces the record
// build's answers byte for byte, the corpus holds every answer the span walk
// needs. That is what makes a Kotlin port provable: it can be run against the
// same recorded answers with no CLD2 in the process.
//
// LanguageCode/LanguageFromCode are here for the same reason. They are the only
// other CLD2 functions the span path calls, they are pure name lookups, and
// leaving them to the real library would put libcld2 in the stub build.
#pragma once

#include <string>
#include <vector>

#include "compact_lang_det.h"
#include "compact_lang_det_impl.h"

namespace Replay {

// One answer CLD2 gave, exactly as the app read it.
struct Call {
    int shape = 0;            // 1 = ExtDetectLanguageSummary, 2 = DetectLanguageSummaryV2
    int hint = 0;             // the language hint, as a CLD2::Language
    std::string bytes;        // the exact bytes CLD2 was given
    int summary = 0;
    int lang3[3] = {0, 0, 0};
    int percent3[3] = {0, 0, 0};
    double score3[3] = {0, 0, 0};
    int textBytes = 0;
    bool reliable = false;
};

// The record build's log. Cleared per case by the driver.
extern std::vector<Call> calls;
void clear();

// The language-code name table. The record build forwards to CLD2 and the
// driver writes every pair it saw into the corpus; the stub build reads them
// back, so it never needs the library.
const char* LanguageCode(int lang);
int LanguageFromCode(const char* code);

CLD2::Language ExtDetectLanguageSummary(
    const char* buffer, int buffer_length, bool is_plain_text,
    const CLD2::CLDHints* cld_hints, int flags,
    CLD2::Language* language3, int* percent3, double* normalized_score3,
    CLD2::ResultChunkVector* resultchunkvector, int* text_bytes, bool* is_reliable);

CLD2::Language DetectLanguageSummaryV2(
    const char* buffer, int buffer_length, bool is_plain_text,
    const CLD2::CLDHints* cld_hints, bool allow_extended_lang, int flags,
    CLD2::Language plus_one, CLD2::Language* language3, int* percent3,
    double* normalized_score3, CLD2::ResultChunkVector* resultchunkvector,
    int* text_bytes, bool* is_reliable);

// ---- the stub build only -------------------------------------------------
// Load the corpus this build answers from, and the count of lookups it could
// not answer. A miss is a hole in the corpus, not a default: replay_check
// reports it and fails.
bool load(const char* path);
long missCount();
long answerCount();

}  // namespace Replay
