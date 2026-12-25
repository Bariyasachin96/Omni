// THE FOUR SETTERS' STATE, DUMPED FROM THE CORE (2026-12-25).
//
// setReadingSettings, setLanguageHints, setIsoMap and setDetectSets are the only
// way the app tells the core what it is reading. Porting them is only worth
// anything if the port's state can be compared with the core's, so this dumps the
// core's: after each call, the state read back through the SAME accessors the
// detection path uses, in a fixed order, one line per value.
//
// The calls are fixed in this file rather than read from a case file: there are
// eight of them and each one exists to break a different behaviour --
//  1  a valid reading-settings call             the fields, in order
//  2  six codes instead of seven                THE THROW, by class and message
//  3  hints: upper case, a >7-character code,
//     an empty one                              what is KEPT and what is dropped
//  4  seventy hints                             the 64 cap
//  5  an iso map                                the map
//  6  unequal iso arrays                        the shorter length wins
//  7  detect sets                               both sets
//  8  a NULL detect set                         BOTH OR NEITHER: the old sets stay
//
// The Kotlin side runs the same eight and dumps the same lines; the comparison is
// the gate.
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
#include "fakejni.h"
// THE CORE IS INCLUDED, NOT SLICED. make_core_inc.py drops every JNIEXPORT
// function, and the four setters ARE those functions; the state they write is
// static to this translation unit, so the dump has to live in it too.
#include "../../../../app/src/main/cpp/tts_engine_core.cpp"

static fakejni::Obj* str(const std::string& s) {
    fakejni::Obj* o = fakejni::make();
    for (unsigned char c : s) o->s.push_back((char16_t)c);
    return o;
}
static jobjectArray arr(const std::vector<std::string>& v) {
    fakejni::Obj* o = fakejni::make();
    o->isArray = true;
    for (const auto& s : v) o->a.push_back(str(s));
    return (jobjectArray)o;
}
static jintArray ints(const std::vector<int>& v) {
    fakejni::Obj* o = fakejni::make();
    o->ints.assign(v.begin(), v.end());
    return (jintArray)o;
}

static void dumpReading() {
    const std::shared_ptr<const ReadingSettings> r = currentReading();
    printf("reading.latinFallback=%s\n", r->latinFallback.c_str());
    printf("reading.nonLatinFallback=%s\n", r->nonLatinFallback.c_str());
    printf("reading.mode=%s\n", r->mode.c_str());
    printf("reading.modes.numberSpecific=%s\n", r->modes.numberSpecific.c_str());
    printf("reading.modes.punctuationSpecific=%s\n", r->modes.punctuationSpecific.c_str());
    printf("reading.modes.emojiSpecific=%s\n", r->modes.emojiSpecific.c_str());
    printf("reading.neutralDefault=%s\n", r->neutralDefault.c_str());
    printf("reading.modes.numberMode=%d\n", r->modes.numberMode);
    printf("reading.modes.punctuationMode=%d\n", r->modes.punctuationMode);
    printf("reading.modes.emojiMode=%d\n", r->modes.emojiMode);
    printf("reading.modes.punctuationInFlow=%d\n", r->modes.punctuationInFlow ? 1 : 0);
    printf("reading.modes.smartNumber=%d\n", r->modes.smartNumber ? 1 : 0);
    printf("reading.modes.smartNumberGroupSize=%d\n", r->modes.smartNumberGroupSize);
    printf("reading.neutralType=%d\n", r->neutralType);
    printf("reading.disableAdvancedDetection=%d\n", r->disableAdvancedDetection ? 1 : 0);
    printf("reading.detect=%d\n", r->detect ? 1 : 0);
    printf("reading.singleStops=%d\n", r->singleStops ? 1 : 0);
}

static void dumpHints() {
    std::shared_ptr<const HintState> h;
    { std::lock_guard<std::mutex> lock(languageHintMutex); h = g_hintState; }
    printf("hints.list=%s\n", h->list.c_str());
    printf("hints.codes=%zu\n", h->codes.size());
    for (size_t i = 0; i < h->codes.size(); i++) printf("hints.code[%zu]=%s\n", i, h->codes[i].c_str());
    for (int i = 0; i < kScriptHintSlots; i++) {
        printf("hints.hint[%d]=%d\n", i, h->hint[i]);
        printf("hints.fallback[%d]=%d\n", i, h->fallback[i]);
    }
}

static void dumpIsoMap() {
    IsoMapPtr m; { std::lock_guard<std::mutex> lock(g_iso2to3Mutex); m = g_iso2to3; }
    std::vector<std::pair<std::string, std::string>> rows(m->begin(), m->end());
    std::sort(rows.begin(), rows.end());
    printf("iso.size=%zu\n", rows.size());
    for (const auto& r : rows) printf("iso[%s]=%s\n", r.first.c_str(), r.second.c_str());
}

static void dumpDetectSets() {
    LangSetPtr ok, en;
    { std::lock_guard<std::mutex> lock(detectSetMutex); ok = detectOkIso3Set; en = enabledLangSet; }
    std::vector<std::string> a(ok->begin(), ok->end()); std::sort(a.begin(), a.end());
    std::vector<std::string> b(en->begin(), en->end()); std::sort(b.begin(), b.end());
    printf("detect.ok=%zu", a.size()); for (const auto& s : a) printf(" %s", s.c_str()); printf("\n");
    printf("detect.enabled=%zu", b.size()); for (const auto& s : b) printf(" %s", s.c_str()); printf("\n");
}

static void dumpThrow() {
    if (fakejni::thrownClass.empty()) printf("throw=none\n");
    else printf("throw=%s|%s\n", fakejni::thrownClass.c_str(), fakejni::thrownMessage.c_str());
}

int main() {
    JNIEnv* env = fakejni::env();

    printf("== 1 valid reading settings\n");
    Java_com_sachinbaria_easyvoice_EasyVoiceTtsService_setReadingSettings(env, nullptr,
        arr({"en-IN", "hi-IN", "mix", "num", "punct", "emoji", "neutral"}),
        ints({1, 2, 3, 1, 1, 3, 4, 1, 1, 0}));
    dumpThrow(); dumpReading();
    env->ExceptionClear(); fakejni::reset();

    printf("== 2 six codes instead of seven\n");
    Java_com_sachinbaria_easyvoice_EasyVoiceTtsService_setReadingSettings(env, nullptr,
        arr({"en-IN", "hi-IN", "mix", "num", "punct", "emoji"}),
        ints({1, 2, 3, 1, 1, 3, 4, 1, 1, 0}));
    dumpThrow(); dumpReading();
    env->ExceptionClear(); fakejni::reset();

    printf("== 3 hints: case, a long code, an empty one\n");
    Java_com_sachinbaria_easyvoice_EasyVoiceTtsService_setLanguageHints(env, nullptr,
        arr({"HI", "en", "toolongcode", "", "Mr"}));
    dumpThrow(); dumpHints();
    env->ExceptionClear(); fakejni::reset();

    printf("== 4 seventy hints\n");
    {
        std::vector<std::string> many;
        for (int i = 0; i < 70; i++) many.push_back("c" + std::to_string(i));
        Java_com_sachinbaria_easyvoice_EasyVoiceTtsService_setLanguageHints(env, nullptr, arr(many));
    }
    dumpThrow(); dumpHints();
    env->ExceptionClear(); fakejni::reset();

    printf("== 5 iso map\n");
    Java_com_sachinbaria_easyvoice_EasyVoiceTtsService_setIsoMap(env, nullptr,
        arr({"hi", "en", "mr"}), arr({"hin", "eng", "mar"}));
    dumpThrow(); dumpIsoMap();
    env->ExceptionClear(); fakejni::reset();

    printf("== 6 unequal iso arrays\n");
    Java_com_sachinbaria_easyvoice_EasyVoiceTtsService_setIsoMap(env, nullptr,
        arr({"hi", "en", "mr"}), arr({"hin", "eng"}));
    dumpThrow(); dumpIsoMap();
    env->ExceptionClear(); fakejni::reset();

    printf("== 7 detect sets\n");
    Java_com_sachinbaria_easyvoice_EasyVoiceTtsService_setDetectSets(env, nullptr,
        arr({"hin", "eng"}), arr({"hi", "en"}));
    dumpThrow(); dumpDetectSets();
    env->ExceptionClear(); fakejni::reset();

    printf("== 8 a NULL detect set\n");
    Java_com_sachinbaria_easyvoice_EasyVoiceTtsService_setDetectSets(env, nullptr,
        (jobjectArray) nullptr, arr({"mr"}));
    dumpThrow(); dumpDetectSets();
    env->ExceptionClear(); fakejni::reset();
    return 0;
}
