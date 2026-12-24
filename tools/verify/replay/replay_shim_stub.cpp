// THE STUB BUILD of the CLD2 boundary: answer from the corpus, with no CLD2.
//
// Nothing from libcld2 is linked beside this file -- not the detector, not the
// generated tables, not the language-code name table. The answers come out of
// the corpus that record.sh wrote, keyed by the exact bytes and hint the core
// asks with, and the names come out of the corpus header.
//
// A lookup that misses is not papered over with a default answer: it is counted
// and reported, because a miss means the corpus does not hold something the
// span walk needs, and a replay that quietly invents UNKNOWN for it would prove
// nothing while looking green.
#include "replay_shim.h"

#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <map>
#include <string>
#include <vector>

namespace Replay {

std::vector<Call> calls;   // the record build's log; unused here
void clear() {}

namespace {

std::vector<Call> table;
std::map<std::string, size_t> index;
std::map<int, std::string> codes;
std::map<std::string, int> byCode;
long misses = 0;

std::string unescape(const std::string& in) {
    std::string t;
    for (size_t k = 0; k < in.size(); k++) {
        if (in[k] == '\\' && k + 1 < in.size()) {
            const char c = in[++k];
            if (c == 'n') t += '\n';
            else if (c == 't') t += '\t';
            else if (c == 'r') t += '\r';
            else if (c == '\\') t += '\\';
            else if (c == 'x' && k + 2 < in.size()) {
                t += (char)strtol(in.substr(k + 1, 2).c_str(), nullptr, 16);
                k += 2;
            } else { t += '\\'; t += c; }
        } else {
            t += in[k];
        }
    }
    return t;
}

std::string key(int shape, int hint, const std::string& bytes) {
    std::string k;
    k.reserve(bytes.size() + 8);
    k += std::to_string(shape);
    k += '\x01';
    k += std::to_string(hint);
    k += '\x01';
    k += bytes;
    return k;
}

std::vector<std::string> split(const std::string& line, char sep) {
    std::vector<std::string> out;
    std::string cur;
    for (size_t i = 0; i <= line.size(); i++) {
        if (i == line.size() || line[i] == sep) { out.push_back(cur); cur.clear(); }
        else cur += line[i];
    }
    return out;
}

}  // namespace

bool load(const char* path) {
    std::ifstream in(path);
    if (!in) return false;
    std::string line;
    while (std::getline(in, line)) {
        const std::vector<std::string> f = split(line, '\t');
        if (f.empty()) continue;
        if (f[0] == "@lang" && f.size() >= 3) {
            codes[atoi(f[1].c_str())] = f[2];
            byCode[f[2]] = atoi(f[1].c_str());
        } else if (f[0] == "call" && f.size() >= 10) {
            Call c;
            c.shape = atoi(f[1].c_str());
            c.hint = atoi(f[2].c_str());
            c.bytes = unescape(f[3]);
            c.summary = byCode.count(f[4]) ? byCode[f[4]] : (int)CLD2::UNKNOWN_LANGUAGE;
            const std::vector<std::string> l3 = split(f[5], ',');
            const std::vector<std::string> p3 = split(f[6], ',');
            const std::vector<std::string> s3 = split(f[7], ',');
            for (int i = 0; i < 3; i++) {
                c.lang3[i] = (i < (int)l3.size() && byCode.count(l3[i])) ? byCode[l3[i]] : (int)CLD2::UNKNOWN_LANGUAGE;
                c.percent3[i] = i < (int)p3.size() ? atoi(p3[i].c_str()) : 0;
                c.score3[i] = i < (int)s3.size() ? atof(s3[i].c_str()) : 0.0;
            }
            c.textBytes = atoi(f[8].c_str());
            c.reliable = atoi(f[9].c_str()) != 0;
            index[key(c.shape, c.hint, c.bytes)] = table.size();
            table.push_back(std::move(c));
        }
    }
    return true;
}

long missCount() { return misses; }

long answerCount() { return (long)table.size(); }

void reportMisses(FILE* out) {
    if (!misses) return;
    fprintf(out, "misses\t%ld\n", misses);
}

const char* LanguageCode(int lang) {
    static const char* unknown = "un";
    auto it = codes.find(lang);
    return it == codes.end() ? unknown : it->second.c_str();
}

int LanguageFromCode(const char* code) {
    if (!code || !*code) return (int)CLD2::UNKNOWN_LANGUAGE;
    auto it = byCode.find(code);
    return it == byCode.end() ? (int)CLD2::UNKNOWN_LANGUAGE : it->second;
}

CLD2::Language ExtDetectLanguageSummary(
    const char* buffer, int buffer_length, bool /*is_plain_text*/,
    const CLD2::CLDHints* cld_hints, int /*flags*/,
    CLD2::Language* language3, int* percent3, double* normalized_score3,
    CLD2::ResultChunkVector* /*resultchunkvector*/, int* text_bytes, bool* is_reliable) {
    const int hint = cld_hints ? (int)cld_hints->language_hint : (int)CLD2::UNKNOWN_LANGUAGE;
    const std::string bytes(buffer, (size_t)buffer_length);
    auto it = index.find(key(1, hint, bytes));
    if (it == index.end()) {
        misses++;
        for (int i = 0; i < 3; i++) { language3[i] = CLD2::UNKNOWN_LANGUAGE; percent3[i] = 0; normalized_score3[i] = 0.0; }
        *text_bytes = 0;
        *is_reliable = false;
        return CLD2::UNKNOWN_LANGUAGE;
    }
    const Call& c = table[it->second];
    for (int i = 0; i < 3; i++) {
        language3[i] = (CLD2::Language)c.lang3[i];
        percent3[i] = c.percent3[i];
        normalized_score3[i] = c.score3[i];
    }
    *text_bytes = c.textBytes;
    *is_reliable = c.reliable;
    return (CLD2::Language)c.summary;
}

CLD2::Language DetectLanguageSummaryV2(
    const char* buffer, int buffer_length, bool /*is_plain_text*/,
    const CLD2::CLDHints* /*cld_hints*/, bool /*allow_extended_lang*/, int /*flags*/,
    CLD2::Language plus_one, CLD2::Language* language3, int* percent3,
    double* normalized_score3, CLD2::ResultChunkVector* /*resultchunkvector*/,
    int* text_bytes, bool* is_reliable) {
    const std::string bytes(buffer, (size_t)buffer_length);
    auto it = index.find(key(2, (int)plus_one, bytes));
    if (it == index.end()) {
        misses++;
        for (int i = 0; i < 3; i++) { language3[i] = CLD2::UNKNOWN_LANGUAGE; percent3[i] = 0; normalized_score3[i] = 0.0; }
        *text_bytes = 0;
        *is_reliable = false;
        return CLD2::UNKNOWN_LANGUAGE;
    }
    const Call& c = table[it->second];
    for (int i = 0; i < 3; i++) {
        language3[i] = (CLD2::Language)c.lang3[i];
        percent3[i] = c.percent3[i];
        normalized_score3[i] = c.score3[i];
    }
    *text_bytes = c.textBytes;
    *is_reliable = c.reliable;
    return (CLD2::Language)c.summary;
}

}  // namespace Replay
