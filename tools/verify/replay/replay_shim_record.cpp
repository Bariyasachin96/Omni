// THE RECORD BUILD of the CLD2 boundary: forward to CLD2, write the answer down.
//
// Linked into tools/verify/replay/record.sh's recorder, beside the real library.
// Nothing here is clever: every call is forwarded unchanged, and the answer is
// logged with the exact bytes and hint that produced it, because that pair is
// the whole key a replay needs.
#include <cstring>
#include "replay_shim.h"

namespace Replay {

std::vector<Call> calls;

void clear() { calls.clear(); }

const char* LanguageCode(int lang) {
    return CLD2::LanguageCode((CLD2::Language)lang);
}

int LanguageFromCode(const char* code) {
    // CLD2 has no public code -> Language lookup in this fork, and inventing a
    // private table here would be a second source of truth for a name table
    // that already exists. Scanning the enum's own names is exact and is the
    // same data the corpus header records.
    if (!code || !*code) return (int)CLD2::UNKNOWN_LANGUAGE;
    for (int lang = 0; lang < (int)CLD2::NUM_LANGUAGES; lang++) {
        const char* name = CLD2::LanguageCode((CLD2::Language)lang);
        if (name && strcmp(name, code) == 0) return lang;
    }
    return (int)CLD2::UNKNOWN_LANGUAGE;
}

CLD2::Language ExtDetectLanguageSummary(
    const char* buffer, int buffer_length, bool is_plain_text,
    const CLD2::CLDHints* cld_hints, int flags,
    CLD2::Language* language3, int* percent3, double* normalized_score3,
    CLD2::ResultChunkVector* resultchunkvector, int* text_bytes, bool* is_reliable) {
    const CLD2::Language summary = CLD2::ExtDetectLanguageSummary(
        buffer, buffer_length, is_plain_text, cld_hints, flags,
        language3, percent3, normalized_score3, resultchunkvector, text_bytes, is_reliable);
    Call c;
    c.shape = 1;
    c.hint = cld_hints ? (int)cld_hints->language_hint : (int)CLD2::UNKNOWN_LANGUAGE;
    c.bytes.assign(buffer, (size_t)buffer_length);
    c.summary = (int)summary;
    for (int i = 0; i < 3; i++) {
        c.lang3[i] = (int)language3[i];
        c.percent3[i] = percent3[i];
        c.score3[i] = normalized_score3[i];
    }
    c.textBytes = *text_bytes;
    c.reliable = *is_reliable;
    calls.push_back(std::move(c));
    return summary;
}

CLD2::Language DetectLanguageSummaryV2(
    const char* buffer, int buffer_length, bool is_plain_text,
    const CLD2::CLDHints* cld_hints, bool allow_extended_lang, int flags,
    CLD2::Language plus_one, CLD2::Language* language3, int* percent3,
    double* normalized_score3, CLD2::ResultChunkVector* resultchunkvector,
    int* text_bytes, bool* is_reliable) {
    const CLD2::Language summary = CLD2::DetectLanguageSummaryV2(
        buffer, buffer_length, is_plain_text, cld_hints, allow_extended_lang, flags,
        plus_one, language3, percent3, normalized_score3, resultchunkvector,
        text_bytes, is_reliable);
    Call c;
    c.shape = 2;
    c.hint = (int)plus_one;
    c.bytes.assign(buffer, (size_t)buffer_length);
    c.summary = (int)summary;
    for (int i = 0; i < 3; i++) {
        c.lang3[i] = (int)language3[i];
        c.percent3[i] = percent3[i];
        c.score3[i] = normalized_score3[i];
    }
    c.textBytes = *text_bytes;
    c.reliable = *is_reliable;
    calls.push_back(std::move(c));
    return summary;
}

}  // namespace Replay
