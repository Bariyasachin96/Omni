// THE okIso3 SELECTION, DUMPED FROM THE CORE (2026-12-25).
//
// familyLangForCp(cp, okIso3) is the detector's family fallback when NOTHING is
// enabled: the primary language if its ISO3 is in okIso3, else the first member
// IN FAMILY ORDER whose ISO3 is, else "". The order is proven against AutoTTS's
// own a.java by tools/verify/scriptfamily (primary AND members, iteration order,
// all 1,114,112 code points). The SELECTION over a set is proven nowhere, which
// is what this dump exists to fix.
//
// The answer depends only on the family and the set, so one line per family is
// the whole function: the sweep walks every code point and keeps the first answer
// each distinct family gives.
#include <string>
#include <cstring>
#include <cstdio>
#include <vector>
#include <map>
#include <unordered_set>
#include <stdint.h>
#include <mutex>
#include <iostream>
#include "core2.inc"

static std::string setKey(const LangFamily& f) {
    std::string k = f.primary ? f.primary : "null";
    k += '|';
    int cap = (int)(f.members.size() / 0.75) + 1; if (cap < 16) cap = 16;
    bool first = true;
    for (const auto& m : javaHashSetOrder(f.members, cap)) { if (!first) k += ','; k += m; first = false; }
    return k;
}

int main(int argc, char** argv) {
    std::unordered_set<std::string> okIso3;
    if (argc > 1 && argv[1][0]) {
        std::string s(argv[1]); size_t p = 0;
        for (;;) {
            size_t q = s.find(',', p);
            std::string one = (q == std::string::npos) ? s.substr(p) : s.substr(p, q - p);
            if (!one.empty()) okIso3.insert(one);
            if (q == std::string::npos) break;
            p = q + 1;
        }
    }
    std::map<std::string, std::string> answers;
    std::vector<std::string> order;
    long answered = 0;
    for (int cp = 0; cp <= 0x10FFFF; cp++) {
        LangFamily f = familyForCp(cp);
        const std::string k = setKey(f);
        if (answers.find(k) == answers.end()) {
            answers[k] = familyLangForCp(cp, okIso3);
            order.push_back(k);
        }
        if (!answers[k].empty()) answered++;
    }
    for (const auto& k : order) printf("%s\t%s\n", k.c_str(), answers[k].empty() ? "-" : answers[k].c_str());
    fprintf(stderr, "families %zu, code points answered %ld of %d\n", order.size(), answered, 0x110000);
    return 0;
}
