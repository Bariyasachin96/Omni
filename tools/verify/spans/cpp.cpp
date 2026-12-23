#include <cstdio>   // before the CLD2 headers: they use FILE* without including it
#include <string>
#include <cstdio>
#include <vector>
#include <unordered_map>
#include <unordered_set>
#include <stdint.h>
#include <mutex>
#include <iostream>
#include "compact_lang_det.h"
#include "compact_lang_det_impl.h"
#include "core.inc"
// One line per run: "slot<TAB>run text". The core's offsets are bytes and the
// Kotlin's are UTF-16 units, so the comparison is on what the run IS, not where.
int main(){
    std::string line;
    while(std::getline(std::cin, line)){
        std::vector<ScriptRun> runs;
        scanScriptRuns(line, runs);
        printf("%zu", runs.size());
        for(auto& r : runs) printf("\t%d:%s", r.script, line.substr(r.offset, r.bytes).c_str());
        printf("\n");
    }
    return 0;
}
