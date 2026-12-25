// THE REPLAY CHECK: the eleven span functions, run with no CLD2 in the process.
//
//   replay_check <corpus> [window]     one window, or all eleven
//
// This binary is the record build with one thing changed: the CLD2 boundary is
// replay_shim_stub.cpp, which answers out of the corpus. Everything else -- the
// core copy, the eleven functions, the order of the cases, the hint state -- is
// the same code that recorded the corpus.
//
// So if the answers come out the same, the corpus holds every CLD2 answer the
// span walk needs, and a port of those functions can be proven against it with
// no detector in the process. If they do not, the corpus is incomplete or the
// stub is wrong, and this says which function and which case.
//
// IT FAILS BY NAME. Every case's fn lines are compared one window at a time,
// and the first disagreement in a window is printed with the window's name, the
// case number and both values. A red that says "the replay failed" would send
// someone looking through 57,024 records; this does not.
#include <csignal>
#include <cstdio>
#include <cstdlib>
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
void rp_functions(const char* text, size_t len, FILE* out);
void rp_calls(FILE* out);
extern const char* rpCurrentFunction;   // set by expose.inc before each function
extern long rpCurrentCase;
}

JNIEnv* rpEnv = nullptr;   // the env expose.inc sees

namespace {

// The twelve windows, in the order the corpus writes them. A window owns the fn
// lines whose name is the window name or starts with it and a '/'.
//
// detectWindowed IS HERE BECAUSE ITS RECORDS EXIST (2026-12-25): the span walk's
// eleven functions were all this checker knew, and the moment the recorder began
// calling the windowed detector the checker refused the corpus -- "a record named
// detectWindowed belongs to no window" -- which is the guard doing its job. The
// port window that reads those records is PortCheck.kt's detectWindowLang.
const char* const kWindows[] = {
    "cld2Unit", "cld2HintedScore", "cld2Pick", "sentenceEndBetween", "nameRunAlone",
    "nameSharedSentences", "nameSpanTexts", "spanTriples", "languageSpansFlat",
    "foldAndSpansFlat", "chunksSpansFlat", "detectWindowed", "processDirect",
    "processDirectOff",
};
const int kWindowCount = (int)(sizeof(kWindows) / sizeof(kWindows[0]));

JNIEnv* env = nullptr;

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

std::vector<std::string> split(const std::string& line, char sep) {
    std::vector<std::string> out;
    std::string cur;
    for (size_t i = 0; i <= line.size(); i++) {
        if (i == line.size() || line[i] == sep) { out.push_back(cur); cur.clear(); }
        else cur += line[i];
    }
    return out;
}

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

// A DELIBERATELY BROKEN PORT CAN CRASH, and a harness that dies with it cannot
// say which window failed. The gate's first attempt at languageSpansFlat named
// a text it never named and took this binary down with a segfault; the answer is
// not to avoid breaking it that way, it is to name the function on the way out.
void onCrash(int sig) {
    const char* what = sig == SIGSEGV ? "segfault" : sig == SIGBUS ? "bus error"
                     : sig == SIGFPE ? "arithmetic fault" : "abort";
    fprintf(stderr, "CRASH %s case %ld (%s) -- the function did not answer\n",
            rpCurrentFunction, rpCurrentCase, what);
    _exit(3);
}

std::string windowOf(const std::string& fnName) {
    const size_t slash = fnName.find('/');
    return slash == std::string::npos ? fnName : fnName.substr(0, slash);
}

struct Case {
    long n = 0;
    std::string hints;
    std::string text;                 // escaped, as the corpus holds it
    std::vector<std::string> fn;      // the recorded "fn\t<name>\t<value>" lines
};

int windowIndex(const std::string& name) {
    for (int i = 0; i < kWindowCount; i++) if (name == kWindows[i]) return i;
    return -1;
}

}  // namespace

int main(int argc, char** argv) {
    if (argc < 2 || argc > 3) {
        fprintf(stderr, "usage: replay_check <corpus> [window]\n");
        return 2;
    }
    const std::string only = argc == 3 ? argv[2] : "";
    if (!only.empty() && windowIndex(only) < 0) {
        fprintf(stderr, "replay_check: no such window: %s\n", only.c_str());
        return 2;
    }
    if (!Replay::load(argv[1])) {
        fprintf(stderr, "replay_check: cannot read %s\n", argv[1]);
        return 2;
    }

    // Read the recorded cases (and their fn lines) first; the replay runs after,
    // in the same order, because the core keeps state between utterances.
    std::vector<Case> cases;
    {
        std::ifstream in(argv[1]);
        std::string line;
        while (std::getline(in, line)) {
            const std::vector<std::string> f = split(line, '\t');
            if (f[0] == "case" && f.size() >= 4) {
                Case c;
                c.n = atol(f[1].c_str());
                c.hints = f[2];
                c.text = f[3];
                cases.push_back(std::move(c));
            } else if (f[0] == "fn" && !cases.empty()) {
                cases.back().fn.push_back(line);
            }
        }
    }
    if (cases.empty()) {
        fprintf(stderr, "replay_check: the corpus holds no cases\n");
        return 2;
    }

    signal(SIGSEGV, onCrash);
    signal(SIGBUS, onCrash);
    signal(SIGFPE, onCrash);
    signal(SIGABRT, onCrash);

    env = fakejni::env();
    rpEnv = env;

    long checked[kWindowCount] = {0};
    long failed[kWindowCount] = {0};
    std::string firstFail[kWindowCount];
    std::string lastHints;

    for (size_t i = 0; i < cases.size(); i++) {
        const Case& c = cases[i];
        std::vector<std::string> codes;
        {
            std::string cur;
            for (size_t k = 0; k <= c.hints.size(); k++) {
                if (k == c.hints.size() || c.hints[k] == ',') { if (!cur.empty()) codes.push_back(cur); cur.clear(); }
                else cur += c.hints[k];
            }
        }
        if (c.hints != lastHints) { useHints(codes); lastHints = c.hints; }

        rpCurrentCase = c.n;
        const std::string text = unescape(c.text);
        FILE* got = tmpfile();
        if (!got) { fprintf(stderr, "replay_check: tmpfile failed\n"); return 2; }
        Replay::clear();
        rp_functions(text.c_str(), text.size(), got);
        rewind(got);
        std::vector<std::string> mine;
        {
            char buf[8192];
            std::string cur;
            size_t n;
            while ((n = fread(buf, 1, sizeof buf, got)) > 0) {
                for (size_t k = 0; k < n; k++) {
                    if (buf[k] == '\n') { mine.push_back(cur); cur.clear(); }
                    else cur += buf[k];
                }
            }
            if (!cur.empty()) mine.push_back(cur);
        }
        fclose(got);
        fakejni::reset();

        // Compare line by line: the corpus and the replay come from the same
        // code, so the order is the same order, and a missing line is a failure
        // in its own right rather than a reason to skip ahead.
        const size_t lines = mine.size() > c.fn.size() ? mine.size() : c.fn.size();
        for (size_t k = 0; k < lines; k++) {
            const std::string want = k < c.fn.size() ? c.fn[k] : std::string();
            const std::string have = k < mine.size() ? mine[k] : std::string();
            const std::string name = windowOf(split(want.empty() ? have : want, '\t')[1]);
            const int w = windowIndex(name);
            if (w < 0) {
                fprintf(stderr, "replay_check: a record named %s belongs to no window\n", name.c_str());
                return 2;
            }
            if (!only.empty() && only != kWindows[w]) continue;
            checked[w]++;
            if (want == have) continue;
            failed[w]++;
            if (firstFail[w].empty()) {
                char b[4096];
                snprintf(b, sizeof b, "case %ld (%s):\n    want %s\n    got  %s",
                         c.n, c.hints.c_str(),
                         want.empty() ? "(no record)" : want.c_str() + (want.rfind("fn\t", 0) == 0 ? 3 : 0),
                         have.empty() ? "(no record)" : have.c_str() + (have.rfind("fn\t", 0) == 0 ? 3 : 0));
                firstFail[w] = b;
            }
        }
    }

    const long misses = Replay::missCount();
    long bad = 0;
    for (int w = 0; w < kWindowCount; w++) {
        if (!only.empty() && only != kWindows[w]) continue;
        if (!failed[w] && checked[w] > 0) {
            printf("ok    %-20s %ld records\n", kWindows[w], checked[w]);
            continue;
        }
        bad++;
        if (checked[w] == 0) {
            printf("FAIL  %-20s no records at all -- this window asserted nothing\n", kWindows[w]);
        } else {
            printf("FAIL  %-20s %ld of %ld records differ, first at %s\n",
                   kWindows[w], failed[w], checked[w], firstFail[w].c_str());
        }
    }
    if (misses) {
        bad++;
        printf("FAIL  %-20s %ld CLD2 lookups found no recorded answer -- the corpus is incomplete\n",
               "corpus", misses);
    }
    printf("%s: %ld cases, %ld CLD2 answers replayed, %ld windows\n",
           bad ? "FAILED" : "PASSED", (long)cases.size(), (long)Replay::answerCount(), (long)kWindowCount);
    return bad ? 1 : 0;
}
