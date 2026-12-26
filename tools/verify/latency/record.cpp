// THE REFERENCE ARM OF tools/verify/latency: what the C++ core answered, recorded
// while the C++ still exists (2026-12-26).
//
// This is not the harness. run.sh times OUR KOTLIN and compares it against the file
// this writes; nothing in run.sh compiles tts_engine_core.cpp or links a JVM. This
// program exists for the same reason tools/verify/oldnew/record.sh does: the moment
// the core is deleted, the answers it gave are the only thing left to hold the port
// to, so they are taken at full width now and pinned in the repository.
//
// WHAT IT RECORDS, per text, in the order the harness then replays it -- the order
// matters, because a not-sure unit is read in "the language the script was last read
// in" and that state is process-wide (oldnewreplay/DECISIONS.md, F2):
//
//   S   processDirect with detection OFF  -- the chunk list: type, lang, text
//   D   nativeFoldAndDetect once per chunk -- the per-chunk work detectLanguageRuns
//       does, which is the harness's "detect" column
//   O   processDirect with detection ON   -- the same chunks plus each one's fold and
//       span triples, which is the harness's "one call" column
//
// The same sequence runs twice: a WARM-UP pass whose answers are thrown away, then
// the recorded pass. The Kotlin side warms its JVM up the same way, and a warm-up that
// moves the detector's state has to move it on both sides or the two are running
// different programs -- so it is part of the recorded sequence, not an optimisation
// bolted onto one arm.
#include <jni.h>
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <string>
#include <vector>

extern "C" {
JNIEXPORT void JNICALL Java_com_sachinbaria_easyvoice_EasyVoiceTtsService_setReadingSettings(JNIEnv*, jclass, jobjectArray, jintArray);
JNIEXPORT void JNICALL Java_com_sachinbaria_easyvoice_EasyVoiceTtsService_setLanguageHints(JNIEnv*, jclass, jobjectArray);
JNIEXPORT void JNICALL Java_com_sachinbaria_easyvoice_EasyVoiceTtsService_setDetectSets(JNIEnv*, jclass, jobjectArray, jobjectArray);
JNIEXPORT void JNICALL Java_com_sachinbaria_easyvoice_EasyVoiceTtsService_setIsoMap(JNIEnv*, jclass, jobjectArray, jobjectArray);
JNIEXPORT jobjectArray JNICALL Java_com_sachinbaria_easyvoice_EasyVoiceTtsService_processDirect(JNIEnv*, jclass, jstring);
JNIEXPORT jobjectArray JNICALL Java_com_sachinbaria_easyvoice_EasyVoiceTtsService_nativeFoldAndDetect(JNIEnv*, jclass, jstring, jboolean);
}

static JNIEnv* env = nullptr;

static jobjectArray arr(const std::vector<std::string>& v) {
    jclass sc = env->FindClass("java/lang/String");
    jobjectArray a = env->NewObjectArray((jsize)v.size(), sc, nullptr);
    for (size_t i = 0; i < v.size(); i++)
        env->SetObjectArrayElement(a, (jsize)i, env->NewStringUTF(v[i].c_str()));
    return a;
}

// The settings, in the core's own order (evdirect.h): 7 codes, then 10 values. These
// are the settings the C++ harness measured with, unchanged, so the Kotlin number is
// taken on the same reading: mix mode, gujarati as the non-Latin fallback, advanced
// detection off, smart numbers off.
static void reading(bool detect) {
    const char* codes[7] = {"eng", "guj", "mix", "eng", "eng", "eng", "eng"};
    jint values[10] = {0, 0, 0, 1, 0, 1, 1, 1, detect ? 1 : 0, 0};
    jobjectArray c = arr(std::vector<std::string>(codes, codes + 7));
    jintArray v = env->NewIntArray(10);
    env->SetIntArrayRegion(v, 0, 10, values);
    Java_com_sachinbaria_easyvoice_EasyVoiceTtsService_setReadingSettings(env, nullptr, c, v);
    env->DeleteLocalRef(v);
    env->DeleteLocalRef(c);
}

static std::vector<std::string> strings(jobjectArray a) {
    std::vector<std::string> out;
    if (a == nullptr) return out;
    jsize n = env->GetArrayLength(a);
    for (jsize i = 0; i < n; i++) {
        jstring s = (jstring)env->GetObjectArrayElement(a, i);
        const char* c = s ? env->GetStringUTFChars(s, nullptr) : nullptr;
        out.push_back(c ? c : "");
        if (c) env->ReleaseStringUTFChars(s, c);
        if (s) env->DeleteLocalRef(s);
    }
    return out;
}

// processDirect's flat record array: a field count, then type / kind / lang / text,
// then -- with detection on -- the fold and the span triples.
static std::vector<std::string> records(const std::string& text) {
    jstring t = env->NewStringUTF(text.c_str());
    jobjectArray a = Java_com_sachinbaria_easyvoice_EasyVoiceTtsService_processDirect(env, nullptr, t);
    std::vector<std::string> out = strings(a);
    env->DeleteLocalRef(t);
    return out;
}

static std::vector<std::string> chunkTexts(const std::vector<std::string>& rec) {
    std::vector<std::string> texts;
    size_t at = 0;
    while (at < rec.size()) {
        int n = atoi(rec[at].c_str());
        if (n >= 4 && at + 4 < rec.size()) texts.push_back(rec[at + 4]);
        at += 1 + (size_t)(n > 0 ? n : 0);
    }
    return texts;
}

static std::vector<std::string> foldAndDetect(const std::string& chunk) {
    jstring t = env->NewStringUTF(chunk.c_str());
    jobjectArray a = Java_com_sachinbaria_easyvoice_EasyVoiceTtsService_nativeFoldAndDetect(env, nullptr, t, JNI_FALSE);
    std::vector<std::string> out = strings(a);
    env->DeleteLocalRef(t);
    return out;
}

// ONE FIELD PER LINE, because a field can hold any text at all and a separator would
// have to be escaped (the packed string this replaced carried U+001D/001E/001F and an
// unescaped U+001E once cost the rest of an utterance). A count precedes the fields, so
// a field that somehow held a newline would break the counts and be caught rather than
// silently shift every line after it.
static void emit(const char* kind, int paragraphs, const std::vector<std::string>& fields) {
    printf("%s\t%d\t%zu\n", kind, paragraphs, fields.size());
    for (const std::string& f : fields) {
        if (f.find('\n') != std::string::npos) {
            fprintf(stderr, "record: a %s field holds a newline, which this format cannot carry\n", kind);
            exit(1);
        }
        printf("%s\n", f.c_str());
    }
}

// UTF-16 units, which is what the Kotlin side's String.length answers. A code point
// above the BMP is two of them; the old table's "chars" column was UTF-8 BYTES, and
// both are recorded so a reader can see which number they are looking at.
static size_t unitsOf(const std::string& utf8) {
    size_t units = 0;
    for (size_t i = 0; i < utf8.size();) {
        unsigned char c = (unsigned char)utf8[i];
        int len = c < 0x80 ? 1 : (c >> 5) == 0x6 ? 2 : (c >> 4) == 0xE ? 3 : 4;
        units += (len == 4) ? 2 : 1;
        i += (size_t)len;
    }
    return units;
}

static std::string buildText(const std::vector<std::string>& paragraphs, int n) {
    std::string t;
    for (int i = 0; i < n; i++) {
        t += paragraphs[(size_t)i % paragraphs.size()];
        t += "\n\n";
    }
    return t;
}

int main(int argc, char** argv) {
    if (argc < 2) { fprintf(stderr, "usage: record <texts.txt>\n"); return 2; }
    std::vector<std::string> paragraphs;
    {
        std::ifstream in(argv[1]);
        if (!in) { fprintf(stderr, "record: no texts file at %s\n", argv[1]); return 2; }
        std::string line;
        while (std::getline(in, line)) {
            if (line.empty() || line[0] == '#') continue;
            paragraphs.push_back(line);
        }
    }
    if (paragraphs.empty()) { fprintf(stderr, "record: %s holds no paragraphs\n", argv[1]); return 2; }

    JavaVMInitArgs a;
    a.version = JNI_VERSION_1_8;
    a.nOptions = 0;
    a.options = nullptr;
    a.ignoreUnrecognized = JNI_TRUE;
    JavaVM* vm = nullptr;
    if (JNI_CreateJavaVM(&vm, (void**)&env, &a) != JNI_OK) { printf("no JVM\n"); return 2; }

    // The setters, published ONCE, before any text: a new hint state clears the
    // script context, so publishing them per text would make every text start from
    // empty and read a not-sure unit differently (DECISIONS.md F2).
    {
        const char* hints[4] = {"en", "gu", "hi", "mr"};
        Java_com_sachinbaria_easyvoice_EasyVoiceTtsService_setLanguageHints(env, nullptr,
            arr(std::vector<std::string>(hints, hints + 4)));
        const char* ok[4] = {"eng", "guj", "hin", "mar"};
        Java_com_sachinbaria_easyvoice_EasyVoiceTtsService_setDetectSets(env, nullptr,
            arr(std::vector<std::string>(ok, ok + 4)),
            arr(std::vector<std::string>(hints, hints + 4)));
        const char* pairs[][2] = {{"hi","hin"},{"en","eng"},{"gu","guj"},{"mr","mar"},
                                  {"ru","rus"},{"uk","ukr"},{"ar","ara"},{"ur","urd"},
                                  {"fa","fas"},{"zh","zho"},{"ja","jpn"},{"ko","kor"},
                                  {"th","tha"},{"ta","tam"},{"bn","ben"},{"ne","nep"}};
        std::vector<std::string> from, to;
        for (auto& pr : pairs) { from.push_back(pr[0]); to.push_back(pr[1]); }
        Java_com_sachinbaria_easyvoice_EasyVoiceTtsService_setIsoMap(env, nullptr, arr(from), arr(to));
    }

    const int sizes[] = {1, 2, 3, 5, 10, 20, 30, 60};
    // PASS 0 IS THE WARM-UP AND ITS ANSWERS ARE NOT WRITTEN. The Kotlin side runs the
    // same pass, so the state the recorded pass starts from is the same on both sides.
    for (int pass = 0; pass < 2; pass++) {
        for (int p : sizes) {
            env->PushLocalFrame(4096);
            const std::string text = buildText(paragraphs, p);
            reading(false);
            const std::vector<std::string> seg = records(text);
            std::vector<std::string> det;
            for (const std::string& c : chunkTexts(seg)) {
                if (c.empty()) continue;
                for (const std::string& f : foldAndDetect(c)) det.push_back(f);
            }
            reading(true);
            const std::vector<std::string> one = records(text);
            if (pass == 1) {
                printf("T\t%d\t%zu\t%zu\t%zu\n", p, text.size(), unitsOf(text), chunkTexts(seg).size());
                emit("S", p, seg);
                emit("D", p, det);
                emit("O", p, one);
            }
            env->PopLocalFrame(nullptr);
        }
    }
    fflush(stdout);
    vm->DestroyJavaVM();
    return 0;
}
