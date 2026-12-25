// FUZZING THE NATIVE CORE (2026-12-11, the owner's whole-app sweep: "Kuchh Bhi bag
// Mile"). Random text of every kind a screen reader can send -- every script the
// core names, emoji sequences, combining marks, bidi and zero-width controls,
// lone surrogates, U+0000 and other controls, maths and fullwidth letters, any
// code point at all, short labels and runs to the 4000-unit ceiling -- under
// random enabled languages, hints and reading settings, through the core's REAL
// JNI entry points (tools/pgo/driver.cpp's helpers over fakejni.h), built with
// AddressSanitizer + UBSan by run.sh. Beside the sanitizers it checks what the
// Kotlin side relies on:
//   * every string the core hands to NewStringUTF is Modified UTF-8 as ART's
//     CheckJNI reads it (check_jni.cc CheckUtfBytes): no stray continuation
//     byte, no 0xF8+ start, every continuation byte where one must be;
//   * processDirect's answer is whole records (a count n >= 4, then n fields:
//     type 0..5, the retired "0", the language, the text, and the fold plus
//     language/latin/text triples when there are more) -- Kotlin's forEachRecord
//     stops at the first broken record, so a broken one would silence the rest;
//   * nativeFoldAndDetect's answer is the fold and whole triples;
//   * no JNI exception is left pending, and no call takes longer than 250 ms.
//   fuzz <iterations> <seed>
#define main pgo_driver_main
#include "driver.cpp"
#undef main
#include <chrono>
#include <functional>
#include <random>

static std::mt19937_64 rng;
static long bad = 0, utfBad = 0, records = 0, spans = 0, slow = 0;
static double worstMs = 0;
static std::string worstWhat;
static unsigned R(unsigned n) { return (unsigned)(rng() % n); }

static void put(std::u16string& u, unsigned cp) {
    if (cp >= 0x10000) { cp -= 0x10000; u += char16_t(0xD800 + (cp >> 10)); u += char16_t(0xDC00 + (cp & 1023)); }
    else u += char16_t(cp);
}
static void range(std::u16string& u, unsigned lo, unsigned hi, int n) { for (int i = 0; i < n; i++) put(u, lo + R(hi - lo + 1)); }
static void any(std::u16string& u, std::initializer_list<unsigned> cps, int n) {
    std::vector<unsigned> v(cps); for (int i = 0; i < n; i++) put(u, v[R((unsigned)v.size())]);
}

static void piece(std::u16string& u) {
    int n = 1 + (int)R(8);
    switch (R(26)) {
        case 0: range(u, 'a', 'z', n); break;
        case 1: range(u, 'A', 'Z', n); break;
        case 2: { const char* s[] = {"10:23", "1,234.56", "+91 98765 43210", "99%", "3/4", "2026-12-11", "1st", "00:00:59", "12345678901234567890", "-7", "1.", ".5"};
                  for (const char* c = s[R(12)]; *c; c++) u += char16_t(*c); } break;
        case 3: any(u, {'.', ',', '!', '?', ';', ':', '-', '(', ')', '"', '\'', '/', '\\', '@', '#', '*', '&', '%', '$', '+', '=', '<', '>', '[', ']', '{', '}', '|', '~', '^', '`', '_'}, n); break;
        case 4: any(u, {' ', '\t', '\n', '\r', 0xA0, 0x2007, 0x202F, 0xFEFF, 0x1C, 0x1D, 0x1E, 0x1F, 0x3000, 0x2028, 0x2029, 0x0B, 0x0C, 0x85}, n); break;
        case 5: range(u, 0x0900, 0x097F, n); break;                       // Devanagari, marks, danda
        case 6: range(u, 0x0A80, 0x0AFF, n); break;                       // Gujarati
        case 7: range(u, 0x0980, 0x09FF, n); break;                       // Bengali, Assamese
        case 8: range(u, 0x0600, 0x06FF, n); break;                       // Arabic, Urdu, harakat, digits
        case 9: range(u, 0x0590, 0x05FF, n); break;                       // Hebrew
        case 10: range(u, 0x0400, 0x04FF, n); break;                      // Cyrillic
        case 11: range(u, 0x0370, 0x03FF, n); break;                      // Greek
        case 12: if (R(2)) range(u, 0x4E00, 0x9FFF, n); else range(u, 0x3000, 0x30FF, n); break;   // Han, kana, CJK punctuation
        case 13: range(u, 0xAC00, 0xD7A3, n); break;                      // Hangul
        case 14: { unsigned b[] = {0x0E00, 0x0E80, 0x1780, 0x1000}; unsigned s = b[R(4)]; range(u, s, s + 0x7F, n); } break;  // Thai, Lao, Khmer, Myanmar
        case 15: { unsigned b[] = {0x0B80, 0x0C00, 0x0C80, 0x0D00, 0x0A00, 0x0B00, 0x0D80}; unsigned s = b[R(7)]; range(u, s, s + 0x7F, n); } break;
        case 16: for (int i = 0; i < n; i++) {                            // emoji and their sequences
                     switch (R(6)) {
                         case 0: put(u, 0x1F300 + R(0x700)); break;
                         case 1: put(u, 0x1F600 + R(0x50)); put(u, 0x1F3FB + R(5)); break;
                         case 2: put(u, 0x1F468); put(u, 0x200D); put(u, 0x1F469); put(u, 0x200D); put(u, 0x1F467); break;
                         case 3: put(u, '0' + R(10)); put(u, 0xFE0F); put(u, 0x20E3); break;
                         case 4: put(u, 0x1F1E6 + R(26)); put(u, 0x1F1E6 + R(26)); break;
                         default: put(u, 0x1F3F4); for (int k = 0; k < 5; k++) put(u, 0xE0061 + R(26)); put(u, 0xE007F); break;
                     } } break;
        case 17: { unsigned b[] = {0x0300, 0x1AB0, 0x20D0, 0x0951}; unsigned s = b[R(4)]; range(u, s, s + 0x2F, n); } break;   // marks alone
        case 18: any(u, {0x200E, 0x200F, 0x202A, 0x202B, 0x202C, 0x202D, 0x202E, 0x2066, 0x2067, 0x2068, 0x2069, 0x061C}, n); break;
        case 19: any(u, {0x200B, 0x200C, 0x200D, 0x2060, 0xFEFF, 0xFE0F, 0xFE0E}, n); break;
        case 20: for (int i = 0; i < n; i++) u += char16_t(0xD800 + R(0x800)); break;   // lone surrogates
        case 21: any(u, {0x0, 0x1, 0x7, 0x8, 0x1B, 0x7F, 0x80, 0x9F, 0xAD}, n); break;    // U+0000, controls, soft hyphen
        case 22: if (R(2)) range(u, 0x1D400, 0x1D7FF, n); else range(u, 0xFF01, 0xFF5E, n); break;   // maths, fullwidth
        case 23: range(u, 0x2460, 0x24FF, n); break;                      // circled, enclosed
        case 24: for (int i = 0; i < n; i++) u += char16_t(R(0x10000)); break;    // any BMP unit
        default: range(u, 0x10000, 0x10FFFF, n); break;                   // any supplementary code point
    }
}
static std::u16string text() {
    std::u16string u;
    switch (R(10)) {
        case 0: break;                                                    // empty
        case 1: piece(u); break;                                          // one label
        case 2: { std::u16string p; piece(p); while (u.size() + p.size() <= 4000) u += p; } break;   // one kind to the ceiling
        default: { int pieces = 1 + (int)R(R(2) ? 12 : 120); for (int i = 0; i < pieces && u.size() < 4000; i++) piece(u); }
    }
    if (u.size() > 4000) u.resize(4000);
    return u;
}

// ART's CheckJNI reading of a Modified UTF-8 string.
static bool artUtf(const char* s) {
    const unsigned char* p = (const unsigned char*)s;
    while (*p) {
        unsigned char c = *p++;
        int more = 0;
        switch (c >> 4) {
            case 0x8: case 0x9: case 0xA: case 0xB: return false;
            case 0xF: if (c & 0x08) return false; more = 3; break;
            case 0xE: more = 2; break;
            case 0xC: case 0xD: more = 1; break;
            default: break;
        }
        for (int k = 0; k < more; k++) { if ((*p & 0xC0) != 0x80) return false; p++; }
    }
    return true;
}
static jstring (JNICALL *realNewStringUTF)(JNIEnv*, const char*);
static jstring JNICALL checkedNewStringUTF(JNIEnv* e, const char* c) {
    if (c && !artUtf(c)) { if (utfBad++ < 5) fprintf(stderr, "NOT MODIFIED UTF-8 handed to NewStringUTF\n"); }
    return realNewStringUTF(e, c);
}

static std::vector<std::string> strings(jobjectArray a) {
    std::vector<std::string> v; jsize n = env->GetArrayLength(a);
    for (jsize i = 0; i < n; i++) v.push_back(fakejni::text((jstring)env->GetObjectArrayElement(a, i)));
    return v;
}
static bool intOf(const std::string& s, long& out) {
    if (s.empty() || s.size() > 9) return false;
    for (char c : s) if (c < '0' || c > '9') return false;
    out = strtol(s.c_str(), nullptr, 10); return true;
}
static void fail(const char* what, const std::u16string& t) {
    if (bad++ < 8) {
        fprintf(stderr, "BROKEN ANSWER (%s) for a text of %zu units:", what, t.size());
        for (size_t i = 0; i < t.size() && i < 40; i++) fprintf(stderr, " %04X", (unsigned)t[i]);
        fprintf(stderr, "\n");
    }
}
static void checkDirect(jobjectArray a, const std::u16string& t) {
    if (!a) { fail("processDirect null", t); return; }
    auto v = strings(a);
    size_t at = 0;
    while (at < v.size()) {
        long n, type;
        if (!intOf(v[at], n) || n < 4 || at + 1 + n > v.size()) { fail("record count", t); return; }
        if (!intOf(v[at + 1], type) || type > 5) { fail("record type", t); return; }
        if (v[at + 2] != "0") { fail("kind field", t); return; }
        if (n > 4 && (n - 5) % 3 != 0) { fail("record spans", t); return; }
        records++; spans += n > 4 ? (n - 5) / 3 : 0;
        at += 1 + n;
    }
}
static void timed(const char* what, const std::function<void()>& f) {
    auto t0 = std::chrono::steady_clock::now();
    f();
    double ms = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count();
    if (ms > worstMs) { worstMs = ms; worstWhat = what; }
    if (ms > 250) slow++;
}

int main(int argc, char** argv) {
    long iterations = argc > 1 ? atol(argv[1]) : 20000;
    rng.seed(argc > 2 ? strtoull(argv[2], nullptr, 10) : 20261211);
    env = fakejni::env();
    JNINativeInterface_* table = const_cast<JNINativeInterface_*>(env->functions);
    realNewStringUTF = table->NewStringUTF;
    table->NewStringUTF = checkedNewStringUTF;
    const std::vector<std::string> pool = {"hi", "en", "gu", "mr", "ne", "bn", "as", "ta", "te", "ar", "ur", "fa", "ps", "ru", "uk", "bg",
        "sr", "zh", "ja", "ko", "th", "es", "fr", "de", "pt", "it", "id", "ms", "jv", "fil", "nb", "sat", "mni", "x", "", "toolongcode", "zz"};
    for (long it = 0; it < iterations; it++) {
        if (it % 50 == 0) {
            if (R(3)) useSet(SETS[R((unsigned)SETS.size())]);
            else { std::vector<std::string> s; int k = (int)R(9); for (int i = 0; i < k; i++) s.push_back(pool[R((unsigned)pool.size())]); useSet(s); }
            fakejni::reset();
        }
        std::u16string t = text();
        bool dual = R(4) == 0;
        int m[3] = {(int)R(4), (int)R(4), (int)R(4)};
        bool quick = !dual && R(4) == 0;
        int sm = (int)R(4); bool flow = R(2); int nt = 1 + (int)R(2);
        jstring js = U(t);
        timed("processDirect", [&] { checkDirect(direct(js, dual, m, quick, sm, flow, nt), t); });
        timed("detectWindowOrSpans", [&] { if (!autoMode(js, R(2), quick)) fail("detectWindowOrSpans null", t); });
        timed("nativeFoldAndDetect", [&] {
            jobjectArray f = fold(js, quick);
            if (!f) { fail("fold null", t); return; }
            jsize n = env->GetArrayLength(f);
            if (n < 1 || (n - 1) % 3 != 0) fail("fold triples", t);
        });
        if (env->ExceptionCheck()) { fail("exception pending", t); env->ExceptionClear(); }
        fakejni::reset();
    }
    printf("fuzz: %ld texts, %ld records (%ld detected spans); broken answers %ld, strings not Modified UTF-8 %ld, calls over 250 ms %ld (slowest %.1f ms, %s)\n",
           iterations, records, spans, bad, utfBad, slow, worstMs, worstWhat.c_str());
    bool ok = bad == 0 && utfBad == 0 && slow == 0 && records > 0;
    // WHAT WAS FUZZED, IN FIGURES, AS THE LAST LINE (2026-12-25). The run ended on the word ALL PASS or FAILED, so a red
    // run's annotation carried a word and no figure, and a green could not be told from a run that fuzzed nothing - which
    // is why records > 0 is already part of ok, and why `records` is a figure here rather than a sentence.
    printf("HARNESS VERDICT: %s fuzzcore texts=%ld records=%ld detected=%ld broken=%ld utf8=%ld slow=%ld\n",
           ok ? "PASS" : "FAIL", iterations, records, spans, bad, utfBad, slow);
    return ok ? 0 : 1;
}
