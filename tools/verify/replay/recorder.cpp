// THE RECORDER: the corpus tools/verify/replay/replay_check replays.
//
//   recorder <cases.tsv> <header.txt>  >  replay.corpus
//
// For every case it sets the language hints the way the service does (the
// core's real JNI setters, around tools/pgo/fakejni.h, so no JVM is needed),
// runs the eleven span functions over the text, and writes down:
//
//   fn    what each function answered, one line per function
//   call  every CLD2 answer that run asked for: the exact bytes, the hint, and
//         all four fields the app reads (summary, language3, percent3,
//         normalized_score3, text_bytes, is_reliable)
//
// The `call` lines are the corpus proper. The `fn` lines are what a replay has
// to reproduce from them, and what the windows assert.
//
// NOTHING HERE IS TIMED OR ORDERED BY ANYTHING BUT THE CASE FILE. Two runs of
// this binary over the same cases must produce the same bytes, and record.sh
// proves it by recording twice and diffing rather than asserting it here.
#include <cstdio>
#include <cstring>
#include <fstream>
#include <map>
#include <string>
#include <vector>

#include "fakejni.h"
#include "replay_shim.h"

extern "C" {
JNIEXPORT void JNICALL Java_com_sachinbaria_easyvoice_EasyVoiceTtsService_setLanguageHints(JNIEnv*, jclass, jobjectArray);
JNIEXPORT void JNICALL Java_com_sachinbaria_easyvoice_EasyVoiceTtsService_setDetectSets(JNIEnv*, jclass, jobjectArray, jobjectArray);

// Appended to the core copy by record.sh (expose.inc).
void rp_functions(const char* text, size_t len, FILE* out);
void rp_calls(FILE* out);
}

namespace {

JNIEnv* env = nullptr;

// The app's own iso2 -> iso3 for the codes the case file uses. setDetectSets
// takes iso3 and setLanguageHints iso2 (pushLanguageSets' split); a code with
// no entry here is still set as a hint, it just cannot be in the detect set.
const std::map<std::string, std::string> kIso3 = {
    {"hi", "hin"}, {"en", "eng"}, {"gu", "guj"}, {"mr", "mar"},
    {"ur", "urd"}, {"ar", "ara"}, {"ru", "rus"},
};

jstring J(const std::string& s) { return env->NewStringUTF(s.c_str()); }

jobjectArray arr(const std::vector<std::string>& v) {
    jobjectArray a = env->NewObjectArray((jsize)v.size(), env->FindClass("java/lang/String"), nullptr);
    for (size_t i = 0; i < v.size(); i++) env->SetObjectArrayElement(a, (jsize)i, J(v[i]));
    return a;
}

void useHints(const std::vector<std::string>& codes) {
    std::vector<std::string> iso3;
    for (size_t i = 0; i < codes.size(); i++) {
        auto it = kIso3.find(codes[i]);
        if (it != kIso3.end()) iso3.push_back(it->second);
    }
    Java_com_sachinbaria_easyvoice_EasyVoiceTtsService_setDetectSets(env, nullptr, arr(iso3), arr(codes));
    Java_com_sachinbaria_easyvoice_EasyVoiceTtsService_setLanguageHints(env, nullptr, arr(codes));
}

// cases.tsv's escaping, undone. A case is one line, so the text is escaped on
// the way in and restored here.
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

// Every language the run named, so the stub build never needs CLD2's name
// table. Collected from the answers themselves, not from a list.
std::map<int, std::string> languages;

void noteLanguage(int lang) {
    if (languages.count(lang)) return;
    const char* code = Replay::LanguageCode(lang);
    languages[lang] = code ? std::string(code) : std::string("-");
}

}  // namespace

// THE JNIEnv THE CORE TRANSLATION UNIT CAN SEE (2026-12-25). expose.inc is
// appended to the core copy, so it lives in the core's translation unit and has
// no env of its own; processDirect takes a jstring, so the processDirect window
// cannot be recorded without one. recorder.cpp is the only place that builds a
// fake env, so it publishes it here.
JNIEnv* rpEnv = nullptr;

int main(int argc, char** argv) {
    if (argc != 3) {
        fprintf(stderr, "usage: recorder <cases.tsv> <header.txt> > corpus\n");
        return 2;
    }
    env = fakejni::env();
    rpEnv = env;

    std::ifstream header(argv[2]);
    if (!header) { fprintf(stderr, "recorder: cannot read %s\n", argv[2]); return 2; }
    std::ifstream cases(argv[1]);
    if (!cases) { fprintf(stderr, "recorder: cannot read %s\n", argv[1]); return 2; }

    // The cases are run first and their output held, because the header has to
    // name every language the run used and that is only known at the end.
    std::string body;
    FILE* bodyOut = tmpfile();
    if (!bodyOut) { fprintf(stderr, "recorder: tmpfile failed\n"); return 2; }

    std::string line;
    long n = 0;
    long calls = 0;
    std::string lastHints;
    while (std::getline(cases, line)) {
        if (line.empty()) continue;
        const size_t tab = line.find('\t');
        if (tab == std::string::npos) { fprintf(stderr, "recorder: bad case line %ld\n", n + 1); return 2; }
        const std::string hintSet = line.substr(0, tab);
        const std::string text = unescape(line.substr(tab + 1));

        std::vector<std::string> codes;
        {
            std::string c;
            for (size_t i = 0; i <= hintSet.size(); i++) {
                if (i == hintSet.size() || hintSet[i] == ',') { if (!c.empty()) codes.push_back(c); c.clear(); }
                else c += hintSet[i];
            }
        }
        if (hintSet != lastHints) { useHints(codes); lastHints = hintSet; }

        Replay::clear();
        fprintf(bodyOut, "case\t%ld\t%s\t%s\n", n, hintSet.c_str(), line.substr(tab + 1).c_str());
        rp_functions(text.c_str(), text.size(), bodyOut);
        const size_t before = Replay::calls.size();
        rp_calls(bodyOut);
        (void)before;
        for (size_t i = 0; i < Replay::calls.size(); i++) {
            const Replay::Call& c = Replay::calls[i];
            noteLanguage(c.summary);
            noteLanguage(c.lang3[0]);
            noteLanguage(c.lang3[1]);
            noteLanguage(c.lang3[2]);
            noteLanguage(c.hint);
            calls++;
        }
        n++;
        fakejni::reset();
    }

    // ---- the corpus itself -------------------------------------------------
    std::string h;
    {
        char buf[4096];
        while (header.getline(buf, sizeof buf)) printf("%s\n", buf);
    }
    for (auto& kv : languages) printf("@lang\t%d\t%s\n", kv.first, kv.second.c_str());
    printf("@cases\t%ld\n", n);
    printf("@calls\t%ld\n", calls);

    rewind(bodyOut);
    char buf[8192];
    size_t got;
    while ((got = fread(buf, 1, sizeof buf, bodyOut)) > 0) fwrite(buf, 1, got, stdout);
    fclose(bodyOut);
    return 0;
}
