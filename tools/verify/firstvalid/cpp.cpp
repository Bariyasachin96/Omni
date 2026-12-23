// The core's firstValidCodePointU16, over the same corpus the Kotlin side reads:
// one line per case, the code point in hex or -1.
#include <string>
#include <cstdio>
#include <vector>
#include <unordered_map>
#include <unordered_set>
#include <stdint.h>
#include <mutex>
#include <iostream>
#include "core.inc"
int main(){
    std::string line; char buf[64];
    while(std::getline(std::cin, line)){
        std::u16string t; size_t i=0;
        while(i<line.size()){
            unsigned int cp = (unsigned char)line[i];
            if(cp<0x80){ i++; } else if((cp>>5)==6){ cp=((cp&0x1F)<<6)|((unsigned char)line[i+1]&0x3F); i+=2; }
            else if((cp>>4)==14){ cp=((cp&0xF)<<12)|(((unsigned char)line[i+1]&0x3F)<<6)|((unsigned char)line[i+2]&0x3F); i+=3; }
            else { cp=((cp&0x7)<<18)|(((unsigned char)line[i+1]&0x3F)<<12)|(((unsigned char)line[i+2]&0x3F)<<6)|((unsigned char)line[i+3]&0x3F); i+=4; }
            if(cp>=0x10000){ cp-=0x10000; t.push_back((char16_t)(0xD800+(cp>>10))); t.push_back((char16_t)(0xDC00+(cp&0x3FF))); }
            else t.push_back((char16_t)cp);
        }
        std::vector<jchar> u(t.begin(), t.end());
        snprintf(buf,sizeof buf,"%x", firstValidCodePointU16(u.data(), (int)u.size()));
        printf("%s\n", buf);
    }
    return 0;
}
