// RECORDS THE REFERENCE: what the C++ core in this tree answers for each text of a corpus.
//
//   bash tools/verify/autottslog/record.sh      builds this and writes corpus/stress.core.tsv
//
// THIS IS THE ONLY C++ LEFT IN tools/verify/autottslog, AND run.sh COMPILES NONE OF IT (2026-12-26).
// The harness tests the Kotlin port; the core was only the vehicle that got the harness onto the same
// code path. Deleting the core would have deleted the harness's oracle with it, so the oracle is taken
// first, at full width, and committed - the same move oldnewreplay and portreplay make. corpus/MANIFEST
// says which commit it came from and carries the hashes.
//
// THE PATH IS THE OLD HARNESS'S, MOVED, NOT REWRITTEN. This is main.cpp's ours(): processDirect with the
// settings below, then nativeFoldAndDetect on every type 0/1/2 chunk, then languageForDetectedRun's rule
// - the same three steps in the same order, so what is pinned here is what the harness used to compare.
// A recorder that took a different path would pin an answer nothing ever checked.
#include <jni.h>
#include <cstdint>
#include <cstdio>
#include <algorithm>
#include <cstring>
#include <fstream>
#include <string>
#include <vector>
#include "../evdirect.h"   // processDirect = setReadingSettings + processDirect(text), 2026-11-20

extern "C" {
JNIEXPORT void JNICALL Java_com_sachinbaria_easyvoice_EasyVoiceTtsService_setLanguageHints(JNIEnv*, jclass, jobjectArray);
JNIEXPORT void JNICALL Java_com_sachinbaria_easyvoice_EasyVoiceTtsService_setDetectSets(JNIEnv*, jclass, jobjectArray, jobjectArray);
JNIEXPORT jobjectArray JNICALL Java_com_sachinbaria_easyvoice_EasyVoiceTtsService_nativeFoldAndDetect(JNIEnv*, jclass, jstring, jboolean);
}

static JNIEnv* env = nullptr;
// Real UTF-8 <-> Java strings. NewStringUTF/GetStringUTFChars speak MODIFIED UTF-8, which mangles an
// emoji; the app hands the core real Java Strings, so the recorder must too.
static jstring J(const std::string& s){
    std::u16string u;
    for (size_t i = 0; i < s.size();) {
        unsigned char c = s[i]; unsigned cp; int n;
        if (c < 0x80) { cp = c; n = 1; } else if ((c >> 5) == 6) { cp = c & 31; n = 2; }
        else if ((c >> 4) == 14) { cp = c & 15; n = 3; } else { cp = c & 7; n = 4; }
        for (int k = 1; k < n && i + k < s.size(); k++) cp = (cp << 6) | (s[i + k] & 63);
        i += n;
        if (cp >= 0x10000) { cp -= 0x10000; u += char16_t(0xD800 + (cp >> 10)); u += char16_t(0xDC00 + (cp & 1023)); }
        else u += char16_t(cp);
    }
    return env->NewString((const jchar*)u.data(), (jsize)u.size());
}
static std::string S(jstring s){
    if (!s) return "";
    jsize n = env->GetStringLength(s);
    const jchar* c = env->GetStringChars(s, nullptr);
    std::string o;
    for (jsize i = 0; i < n; i++) {
        unsigned cp = c[i];
        if (cp >= 0xD800 && cp < 0xDC00 && i + 1 < n) { cp = 0x10000 + ((cp - 0xD800) << 10) + (c[++i] - 0xDC00); }
        if (cp < 0x80) o += char(cp);
        else if (cp < 0x800) { o += char(0xC0 | cp >> 6); o += char(0x80 | (cp & 63)); }
        else if (cp < 0x10000) { o += char(0xE0 | cp >> 12); o += char(0x80 | ((cp >> 6) & 63)); o += char(0x80 | (cp & 63)); }
        else { o += char(0xF0 | cp >> 18); o += char(0x80 | ((cp >> 12) & 63)); o += char(0x80 | ((cp >> 6) & 63)); o += char(0x80 | (cp & 63)); }
    }
    env->ReleaseStringChars(s, c);
    return o;
}
static jobjectArray arr(const std::vector<std::string>& v){
    jobjectArray a = env->NewObjectArray((jsize)v.size(), env->FindClass("java/lang/String"), nullptr);
    for (size_t i = 0; i < v.size(); i++) env->SetObjectArrayElement(a, (jsize)i, J(v[i]));
    return a;
}
static std::string unesc(const std::string& s){
    std::string o;
    for (size_t i = 0; i < s.size(); i++) {
        if (s[i] == '\\' && i + 1 < s.size()) {
            char n = s[++i];
            o += n == 't' ? '\t' : n == 'n' ? '\n' : n == '0' ? '\0' : n;
        } else o += s[i];
    }
    return o;
}
// The corpus's own escaping: \\ \t \n \0. Same characters the reader in Check.kt undoes.
static std::string esc(const std::string& s){
    std::string o;
    for (char c : s) {
        if (c == '\\') o += "\\\\";
        else if (c == '\t') o += "\\t";
        else if (c == '\n') o += "\\n";
        else if (c == '\0') o += "\\0";
        else o += c;
    }
    return o;
}
// processDirect's answer: per record, a field count, then the fields (type, kind, lang, text and, for a
// detected chunk, its fold and spans).
static std::vector<std::vector<std::string>> records(jobjectArray a){
    std::vector<std::vector<std::string>> out;
    jsize total = a ? env->GetArrayLength(a) : 0;
    for (jsize at = 0; at < total;) {
        int n = atoi(S((jstring)env->GetObjectArrayElement(a, at)).c_str());
        if (n < 0 || at + 1 + n > total) break;
        std::vector<std::string> f;
        for (int k = 1; k <= n; k++) f.push_back(S((jstring)env->GetObjectArrayElement(a, at + k)));
        out.push_back(f);
        at += 1 + n;
    }
    return out;
}
struct Chunk { std::string lang, text; };

// ART, unlike HotSpot, reads and writes a supplementary character (every emoji) as a real 4-byte UTF-8
// sequence in NewStringUTF / GetStringUTF*. The core is written for ART, so under HotSpot every emoji
// came back mangled and the span cut short. These three stand in for ART's behaviour.
static JNINativeInterface_ artFns;
static jstring JNICALL artNewStringUTF(JNIEnv*, const char* c){ return J(c ? c : ""); }
static jsize JNICALL artUTFLength(JNIEnv*, jstring s){ return (jsize)S(s).size(); }
static void JNICALL artUTFRegion(JNIEnv*, jstring s, jsize start, jsize len, char* buf){
    jsize n = env->GetStringLength(s);
    const jchar* c = env->GetStringChars(s, nullptr);
    jstring part = env->NewString(c + start, std::min(len, n - start));
    env->ReleaseStringChars(s, c);
    std::string o = S(part);
    memcpy(buf, o.data(), o.size()); buf[o.size()] = 0;
}

static std::string resolve(const std::string& lang, bool latin){
    // languageForDetectedRun with only eng and guj configured
    std::string byScript = latin ? "eng" : "guj";
    if (lang == "en") return "eng";
    if (lang == "gu") return "guj";
    if (lang == "hi") return "hin";
    return byScript;
}

// The log's own settings: mixed mode (Latin eng, non-Latin guj), `updateLanguage2LetterCodes
// [hi, en, gu]` for the enabled set, and smart number reading at group size 2 ("83201" is spoken
// "83 20 1"). Every other detected language has no engine and falls back by script. The iso map is
// left empty because main.cpp never published one, and Check.kt leaves it empty for the same reason:
// a reference and a run under different settings are two different programs.
static bool smart = true; static int group = 2;
static std::vector<Chunk> ours(const std::string& text){
    std::vector<Chunk> out;
    auto recs = records(evDirect(
        env, nullptr, J(text), J("eng"), J("guj"), J("mix"),
        0, J(""), 0, J(""), 0, J(""), JNI_TRUE, smart ? JNI_TRUE : JNI_FALSE, group, J("eng"), 1, JNI_FALSE, JNI_FALSE, JNI_FALSE));
    for (auto& one : recs) {
        if (one.size() < 4) continue;
        int type = atoi(one[0].c_str());
        const std::string& t = one[3];
        if (type >= 3) { out.push_back({one[2], t}); continue; }
        jobjectArray got = Java_com_sachinbaria_easyvoice_EasyVoiceTtsService_nativeFoldAndDetect(env, nullptr, J(t), JNI_FALSE);
        jsize n = got ? env->GetArrayLength(got) : 0;
        for (jsize i = 1; i + 2 < n; i += 3) {
            std::string l = S((jstring)env->GetObjectArrayElement(got, i));
            bool latin = S((jstring)env->GetObjectArrayElement(got, i + 1)) == "1";
            out.push_back({resolve(l, latin), S((jstring)env->GetObjectArrayElement(got, i + 2))});
        }
    }
    return out;
}

// One text per line; `# ` starts a comment and blank lines are skipped, exactly as stress.txt is read
// by every other harness that uses it.
int main(int argc, char** argv){
    if (argc < 2) { fprintf(stderr, "usage: record <texts-file>\n"); return 2; }
    JavaVM* vm; JavaVMInitArgs a{}; a.version = JNI_VERSION_1_8;
    JNI_CreateJavaVM(&vm, (void**)&env, &a);
    artFns = *env->functions;
    artFns.NewStringUTF = artNewStringUTF;
    artFns.GetStringUTFLength = artUTFLength;
    artFns.GetStringUTFRegion = artUTFRegion;
    env->functions = &artFns;
    Java_com_sachinbaria_easyvoice_EasyVoiceTtsService_setDetectSets(env, nullptr, arr({"hin","eng","guj"}), arr({"hi","en","gu"}));
    Java_com_sachinbaria_easyvoice_EasyVoiceTtsService_setLanguageHints(env, nullptr, arr({"hi","en","gu"}));
    std::ifstream in(argv[1]);
    if (!in) { fprintf(stderr, "record: cannot read %s\n", argv[1]); return 2; }
    std::string line;
    while (std::getline(in, line)) {
        if (line.empty() || line.rfind("# ", 0) == 0) continue;
        std::string text = unesc(line);
        printf("T\t%s\n", esc(text).c_str());
        for (auto& c : ours(text)) printf("C\t%s\t%s\n", c.lang.c_str(), esc(c.text).c_str());
    }
    return 0;
}
