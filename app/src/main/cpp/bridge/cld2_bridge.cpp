// THE ONLY NATIVE CODE THE PORT NEEDS: CLD2, and nothing else.
//
// Everything the core used to do around CLD2 -- folding, segmenting, script
// runs, sentence naming, the hint tables, the ISO maps, the caches -- is
// Kotlin now (MixChunker.kt, FancyFold.kt, SpanNamer.kt). What cannot move is
// CLD2 itself: it is the library, it is C++, and there is no JVM detector that
// returns per-span languages with per-script hints and a reliability flag.
//
// So this file is a marshalling surface, not logic: bytes in, numbers out. Every
// function below is a straight call into CLD2's public API.
#include <jni.h>
#include <string>
#include <vector>
#include "compact_lang_det.h"
#include "encodings.h"
// DetectLanguageSummaryV2 IS NOT IN THE PUBLIC HEADER, and this file did not
// compile until 2026-12-25 because of it: "no member named
// 'DetectLanguageSummaryV2' in namespace 'CLD2'; did you mean
// 'DetectLanguageSummary'?", then "too many arguments to function call,
// expected 7, have 13". It is declared in the internal implementation header,
// which is the same one the core includes for the same call
// (tts_engine_core.cpp's include block). The public header alone is enough for
// ExtDetectLanguageSummary, LanguageCode and GetLanguageFromName; the window
// call needs this one.
#include "compact_lang_det_impl.h"

static jintArray newIntArray(JNIEnv* env, const int* values, int n) {
    jintArray arr = env->NewIntArray(n);
    if (!arr) return nullptr;
    env->SetIntArrayRegion(arr, 0, n, reinterpret_cast<const jint*>(values));
    return arr;
}

extern "C" JNIEXPORT jintArray JNICALL
Java_com_sachinbaria_easyvoice_Cld2Bridge_detect(JNIEnv* env, jclass, jbyteArray jBytes, jint jHint) {
    if (!jBytes) return nullptr;
    const jsize len = env->GetArrayLength(jBytes);
    std::vector<char> buf(static_cast<size_t>(len));
    if (len > 0) env->GetByteArrayRegion(jBytes, 0, len, reinterpret_cast<jbyte*>(buf.data()));
    if (env->ExceptionCheck()) return nullptr;
    CLD2::CLDHints hints = {nullptr, nullptr, CLD2::UNKNOWN_ENCODING,
                            jHint < 0 ? CLD2::UNKNOWN_LANGUAGE : static_cast<CLD2::Language>(jHint)};
    CLD2::Language lang3[3];
    int percent3[3];
    double score3[3];
    int textBytes = 0;
    bool reliable = false;
    CLD2::Language summary = CLD2::ExtDetectLanguageSummary(
        buf.data(), len, true, &hints, 0x4000, lang3, percent3, score3, nullptr, &textBytes, &reliable);
    int out[8];
    out[0] = static_cast<int>(summary);
    out[1] = static_cast<int>(lang3[0]);
    out[2] = static_cast<int>(lang3[1]);
    out[3] = static_cast<int>(lang3[2]);
    out[4] = percent3[0];
    out[5] = percent3[1];
    out[6] = percent3[2];
    out[7] = (reliable ? 1 : 0) | (textBytes << 1);
    return newIntArray(env, out, 8);
}

// CLD2's own reading of one 64-character window (detectWindowLang): a DIFFERENT
// entry from detect above -- DetectLanguageSummaryV2, an empty tld hint rather
// than a null one, encoding 0 (ISO_8859_1, not UNKNOWN_ENCODING), is_plain_text
// false, plus_one UNKNOWN. The port reads it through this, and the replay
// corpus's shape-2 answers are the same call.
extern "C" JNIEXPORT jintArray JNICALL
Java_com_sachinbaria_easyvoice_Cld2Bridge_detectWindowNative(JNIEnv* env, jobject, jbyteArray jBytes) {
    if (!jBytes) return nullptr;
    const jsize len = env->GetArrayLength(jBytes);
    std::vector<char> buf(static_cast<size_t>(len));
    if (len > 0) env->GetByteArrayRegion(jBytes, 0, len, reinterpret_cast<jbyte*>(buf.data()));
    if (env->ExceptionCheck()) return nullptr;
    CLD2::CLDHints hints = {nullptr, "", 0, CLD2::UNKNOWN_LANGUAGE};
    CLD2::Language lang3[3];
    int percent3[3];
    double score3[3];
    int textBytes = 0;
    bool reliable = false;
    CLD2::DetectLanguageSummaryV2(buf.data(), len, false, &hints, true, 0x4000,
                                  CLD2::UNKNOWN_LANGUAGE, lang3, percent3, score3, nullptr,
                                  &textBytes, &reliable);
    int out[8];
    out[0] = static_cast<int>(lang3[0]);
    out[1] = static_cast<int>(lang3[0]);
    out[2] = static_cast<int>(lang3[1]);
    out[3] = static_cast<int>(lang3[2]);
    out[4] = percent3[0];
    out[5] = percent3[1];
    out[6] = percent3[2];
    out[7] = (reliable ? 1 : 0) | (textBytes << 1);
    return newIntArray(env, out, 8);
}

// CLD2's own score for these bytes read as `lang`: the text is TOLD it is that
// language (its language hint) and CLD2 says how well the text fits that
// language's tables. 0 when even then it names another language. The
// Hindi/Marathi/Nepali tiebreak asks for it; see cld2HintedScore in the core.
extern "C" JNIEXPORT jdouble JNICALL
// The second parameter is jobject, not jclass: hintedScoreNative is an instance
// method of the Kotlin object, so the JVM passes the instance. (detect,
// languageCode and languageFromCode above say jclass and work, because nothing
// reads the parameter -- but a declaration that lies about what it holds is one
// someone will later write code against.)
Java_com_sachinbaria_easyvoice_Cld2Bridge_hintedScoreNative(JNIEnv* env, jobject, jbyteArray jBytes, jint jLang) {
    if (!jBytes) return 0.0;
    const jsize len = env->GetArrayLength(jBytes);
    std::vector<char> buf(static_cast<size_t>(len));
    if (len > 0) env->GetByteArrayRegion(jBytes, 0, len, reinterpret_cast<jbyte*>(buf.data()));
    if (env->ExceptionCheck()) return 0.0;
    const CLD2::Language lang = static_cast<CLD2::Language>(jLang);
    CLD2::CLDHints hints = {nullptr, nullptr, CLD2::UNKNOWN_ENCODING, lang};
    CLD2::Language lang3[3];
    int percent3[3];
    double score3[3];
    int textBytes = 0;
    bool reliable = false;
    const CLD2::Language summary = CLD2::ExtDetectLanguageSummary(
        buf.data(), len, true, &hints, 0x4000, lang3, percent3, score3, nullptr, &textBytes, &reliable);
    return summary == lang ? score3[0] : 0.0;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_sachinbaria_easyvoice_Cld2Bridge_languageCode(JNIEnv* env, jclass, jint lang) {
    const char* code = CLD2::LanguageCode(static_cast<CLD2::Language>(lang));
    return env->NewStringUTF(code ? code : "");
}

extern "C" JNIEXPORT jint JNICALL
Java_com_sachinbaria_easyvoice_Cld2Bridge_languageFromCode(JNIEnv* env, jclass, jstring jCode) {
    if (!jCode) return static_cast<jint>(CLD2::UNKNOWN_LANGUAGE);
    const char* chars = env->GetStringUTFChars(jCode, nullptr);
    if (!chars) return static_cast<jint>(CLD2::UNKNOWN_LANGUAGE);
    CLD2::Language lang = CLD2::GetLanguageFromName(chars);
    env->ReleaseStringUTFChars(jCode, chars);
    return static_cast<jint>(lang);
}
