// The C++ half of the mode golden: what buildMixChunks makes of a text, in the
// two configurations the app asks it for -- dual (modeInt 1) and mix (4 and 5).
// Compiled against core.inc, the slice tools/verify/make_core_inc.py cuts at
// buildMixChunks, so it is the app's own function and not a copy of it.
#include <string>
#include <cstring>
#include <cstdio>
#include <vector>
#include <unordered_map>
#include <unordered_set>
#include <stdint.h>
#include <mutex>
#include <iostream>
#include <sstream>
#include "core.inc"

static std::string esc(const std::string& s){
    std::string out;
    int i=0,n=(int)s.size();
    while(i<n){
        int len=0; int cp=utf8ToCodepoint((const unsigned char*)s.c_str()+i,len);
        if(cp=='\n') out += "\\n";
        else if(cp=='\t') out += "\\t";
        else if(cp<0x20 || cp==0x7f){ char b[16]; snprintf(b,sizeof b,"\\u%04x",cp); out+=b; }
        else out.append(s,i,len);
        i+=len;
    }
    return out;
}
static std::vector<std::string> split(const std::string& line){
    std::vector<std::string> f; size_t p=0;
    for(;;){ size_t q=line.find('\t',p); if(q==std::string::npos){ f.push_back(line.substr(p)); break;} f.push_back(line.substr(p,q-p)); p=q+1; }
    return f;
}
// One configuration: the mode name, the mode int the Kotlin side will use, and
// the neutral type the app passes for it (d0.t's n7 rule, as in the segmenter).
struct Config { const char* name; int modeInt; bool isDual; };
static const Config CONFIGS[] = { {"dual", 1, true}, {"mix", 4, false}, {"multilingual", 5, false} };

int main(){
    std::string line;
    while(std::getline(std::cin,line)){
        if(line.empty()) continue;
        auto f = split(line);
        if(f.size() < 12) continue;
        std::string id = f[0];
        ReadingModes m;
        m.numberMode      = atoi(f[1].c_str());
        m.punctuationMode = atoi(f[2].c_str());
        m.emojiMode       = atoi(f[3].c_str());
        m.punctuationInFlow = f[4]=="1";
        m.smartNumber       = f[5]=="1";
        m.smartNumberGroupSize = atoi(f[6].c_str());
        std::string dualLang = f[7], mixNonLat = f[8], deviceIso3 = f[9];
        // The hint list only feeds the smart-number keyword cache, and the slice
        // carries its declaration without the JNI half's definition, so the corpus
        // column is kept (it is the segmenter's shape) and not applied here. Nothing
        // in the segmentation depends on it.
        (void)f[10];
        std::string text = f[11];
        m.numberSpecific="N"; m.punctuationSpecific="P"; m.emojiSpecific="E";
        for (const Config& cfg : CONFIGS) {
            int neutralType = 1;
            if (cfg.modeInt == 1) { if (deviceIso3 == dualLang) neutralType = 2; }
            else { if (deviceIso3 == mixNonLat) neutralType = 2; }
            std::vector<std::string> sentences{text};
            auto chunks = buildMixChunks(sentences, "LAT", "NONLAT", m, "ND", neutralType, false, cfg.isDual);
            for (size_t i = 0; i < chunks.size(); i++) {
                printf("%s\t%s\t%d\t%d\t%s\t%s\n", id.c_str(), cfg.name, cfg.modeInt, chunks[i].type,
                       chunks[i].lang.c_str(), esc(chunks[i].text).c_str());
            }
            if (chunks.empty()) printf("%s\t%s\t%d\t-1\t\t\n", id.c_str(), cfg.name, cfg.modeInt);
        }
    }
    return 0;
}
