// THE FILTERED SELECTION, DUMPED FROM THE CORE (2026-12-25).
//
// familyLangForCpFiltered(cp, enabled) is the family fallback the app actually
// runs: with at least one language enabled -- the normal case -- detectWindowed
// asks it, and the answer is the family's primary when it is enabled, else the
// first enabled member in family order, else "". It is GATED as well as selected:
// eighteen script-family gates decide whether a code point may answer at all, so a
// family string that is right under a gate that is wrong still reads the wrong
// voice.
//
// The ok3 shape beside it is dumped by select.cpp. This one was proven nowhere:
// the app reaches it whenever any language is enabled, and familyselect's ok3 half
// goes green without touching it.
//
// THE ANSWER IS NOT A FUNCTION OF THE FAMILY. familyLangForCpFiltered dispatches on
// uniValue(kUniFamilyScript, ...), a different table from familyForCp's, and its
// branches are code-point ranges inside that: U+20 and U+212A share the family key
// "zz|zz" and answer "" and "en" for the same set. So this dumps RUNS -- one line
// per maximal run of code points that answer the same thing -- and every one of the
// 1,114,112 code points is in exactly one run. A family-keyed dump would have had to
// guess which answer to keep.
#include <string>
#include <cstring>
#include <cstdio>
#include <vector>
#include <map>
#include <set>
#include <unordered_set>
#include <stdint.h>
#include <mutex>
#include <iostream>
#include "core2.inc"

int main(int argc, char** argv) {
    std::unordered_set<std::string> enabled;
    if (argc > 1 && argv[1][0]) {
        std::string s(argv[1]); size_t p = 0;
        for (;;) {
            size_t q = s.find(',', p);
            std::string one = (q == std::string::npos) ? s.substr(p) : s.substr(p, q - p);
            if (!one.empty()) enabled.insert(one);
            if (q == std::string::npos) break;
            p = q + 1;
        }
    }
    std::string cur;
    int start = 0;
    long answered = 0, runs = 0;
    for (int cp = 0; cp <= 0x10FFFF; cp++) {
        const std::string a = familyLangForCpFiltered(cp, enabled);
        if (cp == 0) { cur = a; start = 0; }
        else if (a != cur) {
            printf("%X\t%X\t%s\n", start, cp - 1, cur.empty() ? "-" : cur.c_str());
            runs++;
            cur = a; start = cp;
        }
        if (!a.empty()) answered++;
    }
    printf("%X\t%X\t%s\n", start, 0x10FFFF, cur.empty() ? "-" : cur.c_str());
    runs++;
    fprintf(stderr, "runs %ld, code points answered %ld of %d\n", runs, answered, 0x110000);
    return 0;
}
