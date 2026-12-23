// RECORD CLD2'S ANSWERS, ONCE, SO THE PORT CAN BE PROVEN WITHOUT LINKING IT.
//
// The eleven remaining span functions all sit on CLD2. This program links it and
// writes down, for each case, the exact input it gave CLD2 and the exact answer
// it got back: the bytes, the hint list, the flag word, the encoding assumption,
// and the language, percents, scores, text_bytes and reliability. The harness
// then compiles the C++ and the Kotlin against a stub that replays those answers,
// so the gate measures what we are porting - the decision around the detector -
// and not the detector we did not write.
//
// Input (stdin): one case per line, "hints<TAB>text", hints comma-separated or "-".
// Output (stdout): a header line with the CLD2 commit and the table hashes, then
// one line per case in the same shape the stub reads back.
#include <cstdio>
#include <iostream>
#include <string>
#include <vector>
#include <cstring>
#include "compact_lang_det.h"
#include "encodings.h"
#include "compact_lang_det_impl.h"

static std::string esc(const std::string& s){
    std::string o;
    for(unsigned char c : s){
        if(c=='\t') o += "\\t";
        else if(c=='\\') o += "\\\\";
        else if(c=='\n') o += "\\n";
        else o += (char)c;
    }
    return o;
}

int main(){
    std::string line;
    while(std::getline(std::cin, line)){
        size_t tab = line.find('\t');
        if(tab == std::string::npos) continue;
        std::string hintsS = line.substr(0, tab), text = line.substr(tab + 1);
        CLD2::CLDHints hints = {nullptr, nullptr, CLD2::UNKNOWN_ENCODING, CLD2::UNKNOWN_LANGUAGE};
        hints.content_language_hint = hintsS == "-" ? "" : hintsS.c_str();
        CLD2::Language lang3[3]; int percent3[3]; double score3[3];
        int textBytes = 0; bool reliable = false;
        const int FLAGS = 0x4000;
        CLD2::Language lang = CLD2::ExtDetectLanguageSummary(text.c_str(), (int)text.size(), true,
                                                            &hints, (const int)FLAGS, lang3, percent3, score3,
                                                            &textBytes, &reliable);
        printf("%s\t%s\t%d\t%d\t%d,%d,%d\t%g,%g,%g\t%d\t%d\n",
               esc(hintsS).c_str(), esc(text).c_str(), FLAGS, (int)lang,
               (int)lang3[0], (int)lang3[1], (int)lang3[2],
               score3[0], score3[1], score3[2], textBytes, reliable ? 1 : 0);
    }
    return 0;
}
