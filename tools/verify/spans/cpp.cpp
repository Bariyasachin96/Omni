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
    for(int cp=0; cp<=0x10FFFF; cp++) printf("%x\n", spanScriptSlot(cp));
    return 0;
}
